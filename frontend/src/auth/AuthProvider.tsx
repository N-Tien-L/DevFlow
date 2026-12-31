import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import type { PropsWithChildren } from 'react';
import { getMfaSettings, isMfaChallenge, login, refreshTokens, type MfaChallenge, type MfaSettings } from '../api/authApi';
import { AuthErrorCode, problemCode, readJsonResponse, sessionProblemCode } from '../api/problemDetail';
import { usePageLifecycle } from '../hooks/usePageLifecycle';
import { forgetDeletedBoard } from '../board/deletedBoardNotice';
import { clearTaskPullRequests } from '../stores/taskPullRequestCache';
import { useAssistantStore } from '../stores/assistantStore';
import { ApiError, type AuthResponse, type UserSummary } from '../types/board';
import type { ApiRequest, ApiRequestInit } from '../api/boardApi';
import { AuthMutationRetryRequired } from './AuthMutationRetryRequired';
import { translate } from '../i18n/translate';

interface Session {
  accessToken: string;
  refreshToken: string;
  user: UserSummary;
}

/**
 * Why the last session ended: `expired` when the server rejected the refresh token, `signedOut` when the user
 * chose to, `accountDeleted` after the user erased their account, `githubUnlinked` after they unlinked GitHub
 * (the server revoked every token).
 */
export type SessionEnd = 'expired' | 'signedOut' | 'accountDeleted' | 'githubUnlinked' | null;

type MfaEnrollmentResult = { recoveryCodes: readonly string[] } | 'responseLost' | null;

interface AccountSecurityContextValue {
  mfaEnrollmentResult: MfaEnrollmentResult;
  finishMfaEnrollment(recoveryCodes: string[] | 'responseLost'): void;
  dismissMfaEnrollment(): void;
  isCurrentBrowserSession(sessionId: string): boolean;
  checkMfaEnrollment(signal: AbortSignal): Promise<MfaSettings>;
}

interface AuthContextValue {
  user: UserSummary | null;
  ready: boolean;
  sessionGeneration: number;
  sessionEnd: SessionEnd;
  signIn(email: string, password: string, turnstileToken?: string | null, signal?: AbortSignal): Promise<MfaChallenge | null>;
  /** Stores the session a GitHub sign-in produced (the exchanged handoff), exactly like a password sign-in. */
  completeOAuthLogin(payload: AuthResponse): void;
  signOut(): void;
  /** Drops the session of an account the server has just erased; the login page then says so. */
  endDeletedAccountSession(): void;
  /** Drops the session after GitHub was unlinked, which revoked every token; the login page then says so. */
  endUnlinkedSession(): void;
  getValidAccessToken(options?: { minValidityMs?: number; signal?: AbortSignal }): Promise<string>;
  request<T>(path: string, init?: ApiRequestInit): Promise<T>;
}

const STORAGE_KEY = 'devflow.session.v1';
const TAB_CHANNEL_NAME = 'devflow-session';
const DUPLICATE_PROBE_TIMEOUT_MS = 500;
const REQUEST_TIMEOUT_MS = 10_000;
const AUTH_PROOF_ERRORS: ReadonlySet<string> = new Set([
  AuthErrorCode.InvalidMfaCode,
  AuthErrorCode.MfaChallengeInvalid,
  AuthErrorCode.InvalidCredentials,
  AuthErrorCode.ReauthenticationFailed,
  AuthErrorCode.OAuthStateInvalid,
]);
const AuthContext = createContext<AuthContextValue | null>(null);
const AccountSecurityContext = createContext<AccountSecurityContextValue | null>(null);

type TabChannelMessage = { type: 'probe' | 'held' | 'forked'; jti: string };

function decodeJwtPayload(token: string): Record<string, unknown> | null {
  try {
    const payload = token.split('.')[1];
    if (!payload) return null;
    const claims: unknown = JSON.parse(atob(payload.replace(/-/g, '+').replace(/_/g, '/')));
    return typeof claims === 'object' && claims !== null ? claims as Record<string, unknown> : null;
  } catch {
    return null;
  }
}

function readRefreshTokenJti(token: string): string | null {
  const claims = decodeJwtPayload(token);
  return claims && typeof claims.jti === 'string' && claims.jti.length > 0 ? claims.jti : null;
}

function readSession(): Session | null {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const value: unknown = JSON.parse(raw);
    if (
      typeof value !== 'object' || value === null ||
      !('accessToken' in value) || typeof value.accessToken !== 'string' ||
      !('refreshToken' in value) || typeof value.refreshToken !== 'string' ||
      !('user' in value) || typeof value.user !== 'object' || value.user === null
    ) return null;
    return value as Session;
  } catch {
    return null;
  }
}

function accessTokenExpiresAt(token: string): number | null {
  const claims = decodeJwtPayload(token);
  return claims && typeof claims.exp === 'number' ? claims.exp * 1000 : null;
}

export function AuthProvider({ children }: PropsWithChildren) {
  const [session, setSession] = useState<Session | null>(() => readSession());
  const [ready, setReady] = useState(false);
  const sessionRef = useRef(session);
  const refreshPromise = useRef<Promise<Session | null> | null>(null);
  const sessionGenerationRef = useRef(0);
  const [sessionGeneration, setSessionGeneration] = useState(0);
  const [sessionEnd, setSessionEnd] = useState<SessionEnd>(null);
  const [mfaEnrollmentResult, setMfaEnrollmentResult] = useState<MfaEnrollmentResult>(null);

  usePageLifecycle(() => {
    setMfaEnrollmentResult((result) => result === 'responseLost' ? result : null);
  });

  useEffect(() => {
    sessionRef.current = session;
    if (session) sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    else sessionStorage.removeItem(STORAGE_KEY);
  }, [session]);

  const applySession = useCallback((next: Session | null, replaceSession = false, end: SessionEnd = null) => {
    const previous = sessionRef.current;
    if (previous && !next) setSessionEnd(end);
    else if (next && replaceSession) {
      setSessionEnd(null);
      setMfaEnrollmentResult(null);
    }
    if (replaceSession || Boolean(previous) !== Boolean(next) || previous?.user.id !== next?.user.id) {
      clearTaskPullRequests();
      useAssistantStore.getState().reset();
      forgetDeletedBoard();
      sessionGenerationRef.current += 1;
      setSessionGeneration(sessionGenerationRef.current);
    }
    sessionRef.current = next;
    setSession(next);
    if (next) sessionStorage.setItem(STORAGE_KEY, JSON.stringify(next));
    else sessionStorage.removeItem(STORAGE_KEY);
  }, []);

  const mounted = useRef(false);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; };
  }, []);

  const refreshSession = useCallback((): Promise<Session | null> => {
    const current = sessionRef.current;
    if (!current) return Promise.resolve(null);
    if (refreshPromise.current) return refreshPromise.current;
    const generation = sessionGenerationRef.current;
    const refresh = (async () => {
      try {
        const payload = await refreshTokens(current.refreshToken);
        if (!mounted.current || generation !== sessionGenerationRef.current || sessionRef.current?.refreshToken !== current.refreshToken) {
          return sessionRef.current;
        }
        const next = { accessToken: payload.accessToken, refreshToken: payload.refreshToken, user: payload.user };
        applySession(next);
        return next;
      } catch (reason) {
        if (!mounted.current || generation !== sessionGenerationRef.current || sessionRef.current?.refreshToken !== current.refreshToken) return sessionRef.current;
        if (reason instanceof ApiError && reason.status >= 400 && reason.status < 500 && reason.status !== 429) {
          applySession(null, false, 'expired');
          return null;
        }
        if (reason instanceof ApiError && reason.status !== 0) throw reason;
        throw new ApiError(translate('authSession.refreshNetwork'), 0);
      } finally {
        if (refreshPromise.current === refresh) refreshPromise.current = null;
      }
    })();
    refreshPromise.current = refresh;
    return refresh;
  }, [applySession]);

  const getValidAccessToken = useCallback(async ({ minValidityMs = 30_000, signal }: { minValidityMs?: number; signal?: AbortSignal } = {}) => {
    if (signal?.aborted) throw new DOMException('Token request was cancelled.', 'AbortError');
    const current = sessionRef.current;
    if (!current) throw new ApiError(translate('authSession.ended'), 401);
    const generation = sessionGenerationRef.current;
    const expiresAt = accessTokenExpiresAt(current.accessToken);
    if (expiresAt === null || expiresAt - Date.now() > minValidityMs) return current.accessToken;

    const refreshed = await refreshSession();
    if (signal?.aborted) throw new DOMException('Token request was cancelled.', 'AbortError');
    if (generation !== sessionGenerationRef.current) throw new ApiError(translate('authSession.changed'), 401);
    if (!refreshed) throw new ApiError(translate('authSession.ended'), 401);
    return refreshed.accessToken;
  }, [refreshSession]);

  useEffect(() => {
    if (typeof BroadcastChannel !== 'function') return undefined;
    const initial = sessionRef.current;
    const initialJti = initial ? readRefreshTokenJti(initial.refreshToken) : null;
    // Keep listening even when sign-in happens after mount.

    const channel = new BroadcastChannel(TAB_CHANNEL_NAME);
    let disposed = false;
    let waitingForProbe = initialJti !== null;
    const probeTimer = setTimeout(() => {
      waitingForProbe = false;
    }, DUPLICATE_PROBE_TIMEOUT_MS);

    let retryTimer: ReturnType<typeof setTimeout> | undefined;
    let splitting = false;
    function split(jti: string, announce: boolean) {
      if (splitting) return;
      splitting = true;
      const deadline = Date.now() + 30_000;
      const attempt = async () => {
        const current = sessionRef.current;
        if (disposed || !current || readRefreshTokenJti(current.refreshToken) !== jti || Date.now() >= deadline) {
          splitting = false;
          return;
        }
        try {
          const next = await refreshSession();
          if (announce && !disposed && next && next.user.id === current.user.id && readRefreshTokenJti(next.refreshToken) !== jti) {
            channel.postMessage({ type: 'forked', jti } satisfies TabChannelMessage);
          }
        } catch (error) {
          if (!disposed && error instanceof ApiError && (!error.status || error.status === 429 || error.status >= 500)) {
            const delay = Math.max(1, error.problem?.retryAfterSeconds ?? 1) * 1000;
            if (Date.now() + delay < deadline) {
              retryTimer = setTimeout(() => void attempt(), delay);
              return;
            }
          }
        }
        splitting = false;
      };
      void attempt();
    }

    channel.onmessage = (event: MessageEvent<unknown>) => {
      const data = event.data;
      if (typeof data !== 'object' || data === null) return;
      const { type, jti } = data as Partial<TabChannelMessage>;
      if (typeof jti !== 'string' || jti.length === 0) return;

      const current = sessionRef.current;
      const currentJti = current ? readRefreshTokenJti(current.refreshToken) : null;
      if (!currentJti || currentJti !== jti) return;

      if (type === 'probe') {
        channel.postMessage({ type: 'held', jti } satisfies TabChannelMessage);
      } else if (type === 'held' && waitingForProbe) {
        waitingForProbe = false;
        clearTimeout(probeTimer);
        split(jti, true);
      } else if (type === 'forked') {
        waitingForProbe = false;
        clearTimeout(probeTimer);
        split(jti, false);
      }
    };

    if (initialJti) channel.postMessage({ type: 'probe', jti: initialJti } satisfies TabChannelMessage);

    return () => {
      disposed = true;
      clearTimeout(probeTimer);
      clearTimeout(retryTimer);
      channel.close();
    };
  }, [refreshSession]);

  useEffect(() => {
    let active = true;
    const verify = async () => {
      const current = sessionRef.current;
      const generation = sessionGenerationRef.current;
      if (!current) {
        if (active) setReady(true);
        return;
      }
      try {
        const response = await fetch('/api/v1/auth/me', { headers: { Authorization: `Bearer ${current.accessToken}` } });
        if (!active || generation !== sessionGenerationRef.current || sessionRef.current?.refreshToken !== current.refreshToken) return;
        if (response.ok) {
          const user = await response.json() as UserSummary;
          if (!active || generation !== sessionGenerationRef.current || sessionRef.current?.refreshToken !== current.refreshToken) return;
          applySession({ ...current, user });
        } else if (response.status === 401) {
          await refreshSession();
        } else if (response.status >= 400 && response.status < 500 && response.status !== 429) {
          applySession(null, false, 'expired');
        }
        // 429 and 5xx keep the session: the account is still valid, the server is just unavailable.
      } catch {
        // Keep the existing session during a temporary network outage.
      } finally {
        if (active) setReady(true);
      }
    };
    void verify();
    return () => { active = false; };
  }, [applySession, refreshSession]);

  const signIn = useCallback(async (email: string, password: string, turnstileToken?: string | null, signal?: AbortSignal) => {
    const generation = sessionGenerationRef.current;
    const payload = await login(email, password, signal, turnstileToken);
    if (signal?.aborted || generation !== sessionGenerationRef.current) throw new DOMException('Sign-in was cancelled.', 'AbortError');
    if (isMfaChallenge(payload)) return payload;
    applySession({ accessToken: payload.accessToken, refreshToken: payload.refreshToken, user: payload.user }, true);
    return null;
  }, [applySession]);

  const completeOAuthLogin = useCallback((payload: AuthResponse) => {
    applySession({ accessToken: payload.accessToken, refreshToken: payload.refreshToken, user: payload.user }, true);
  }, [applySession]);

  const finishMfaEnrollment = useCallback((recoveryCodes: string[] | 'responseLost') => {
    if (!sessionRef.current) return;
    setMfaEnrollmentResult(recoveryCodes === 'responseLost' ? recoveryCodes : { recoveryCodes });
    applySession(null, true, 'signedOut');
  }, [applySession]);
  const dismissMfaEnrollment = useCallback(() => setMfaEnrollmentResult(null), []);
  const isCurrentBrowserSession = useCallback((sessionId: string) => {
    const accessToken = sessionRef.current?.accessToken;
    return Boolean(accessToken && decodeJwtPayload(accessToken)?.sid === sessionId);
  }, []);

  const signOut = useCallback(() => applySession(null, true, 'signedOut'), [applySession]);
  const endDeletedAccountSession = useCallback(() => applySession(null, true, 'accountDeleted'), [applySession]);
  const endUnlinkedSession = useCallback(() => applySession(null, true, 'githubUnlinked'), [applySession]);

  const sendRequest = useCallback(async <T,>(path: string, init: ApiRequestInit = {}, allowRefresh = true): Promise<T> => {
    let current = sessionRef.current;
    if (!current) throw new ApiError(translate('authSession.ended'), 401);
    const generation = sessionGenerationRef.current;
    // Per-call override for the two AI endpoints (T-060 D4). Every other caller keeps REQUEST_TIMEOUT_MS.
    const { timeoutMs, manualAuthRetry, onResponseHeaders, ...fetchInit } = init;
    const timeoutForCall = timeoutMs ?? REQUEST_TIMEOUT_MS;
    const method = (init.method ?? 'GET').toUpperCase();
    const mutation = method !== 'GET';
    const timeoutMessage = () => translate(mutation ? 'authSession.timeout' : 'authSession.timeoutRead');
    // One attempt = fetch + body read under the same timeout and caller signal, so a server that sends
    // headers and then stalls still times out. Only access-token failures trigger ordinary renewal.
    const attempt = async (accessToken: string): Promise<{ value: T } | { unauthorized: string | undefined }> => {
      const headers = new Headers(fetchInit.headers);
      headers.set('Authorization', `Bearer ${accessToken}`);
      if (fetchInit.body && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json');
      const controller = new AbortController();
      let timedOut = false;
      const timeout = setTimeout(() => {
        timedOut = true;
        controller.abort();
      }, timeoutForCall);
      const onCallerAbort = () => controller.abort(fetchInit.signal?.reason);
      fetchInit.signal?.addEventListener('abort', onCallerAbort, { once: true });
      if (fetchInit.signal?.aborted) onCallerAbort();
      try {
        let response: Response;
        try {
          response = await fetch(path, { ...fetchInit, headers, signal: controller.signal });
        } catch {
          throw new ApiError(timedOut ? timeoutMessage() : translate(mutation ? 'authSession.offline' : 'authSession.offlineRead'), 0, undefined, mutation);
        }
        try {
          if (response.ok) onResponseHeaders?.(response.headers);
          return { value: await readJsonResponse<T>(response, mutation && (response.ok || response.status >= 500)) };
        } catch (reason) {
          // The server answered, so a mutation may already be applied; the body just never arrived in full.
          if (timedOut) throw new ApiError(timeoutMessage(), 0, undefined, mutation);
          if (fetchInit.signal?.aborted) throw new ApiError(translate('authSession.cancelled'), 0, undefined, mutation);
          const code = sessionProblemCode(problemCode(reason));
          if (response.status === 401 && code === AuthErrorCode.SessionInactive) {
            if (generation === sessionGenerationRef.current) applySession(null, false, 'expired');
          } else if (response.status === 401 && !AUTH_PROOF_ERRORS.has(code ?? '')) {
            if (mutation && manualAuthRetry && code !== AuthErrorCode.AuthenticationRequired && reason instanceof ApiError) {
              throw new ApiError(reason.message, reason.status, reason.problem, true);
            }
            return { unauthorized: code };
          }
          throw reason;
        }
      } finally {
        clearTimeout(timeout);
        fetchInit.signal?.removeEventListener('abort', onCallerAbort);
      }
    };

    const resultForCurrentSession = (value: T) => {
      if (generation !== sessionGenerationRef.current) {
        throw new ApiError(translate('authSession.changedReload'), 401, undefined, mutation);
      }
      return value;
    };

    let first;
    try {
      first = await attempt(current.accessToken);
    } catch (reason) {
      if (!allowRefresh || !(reason instanceof ApiError) || reason.status !== 409 || problemCode(reason) !== AuthErrorCode.SessionRefreshRequired
        || generation !== sessionGenerationRef.current || decodeJwtPayload(current.accessToken)?.sid || fetchInit.signal?.aborted) throw reason;

      const existing = sessionRef.current;
      const upgraded = existing && decodeJwtPayload(existing.accessToken)?.sid ? existing : await refreshSession();
      if (!upgraded || upgraded.user.id !== current.user.id || !decodeJwtPayload(upgraded.accessToken)?.sid
        || generation !== sessionGenerationRef.current || fetchInit.signal?.aborted) throw reason;
      const retried = await attempt(upgraded.accessToken);
      if ('unauthorized' in retried) throw new ApiError(translate('authSession.ended'), 401);
      return resultForCurrentSession(retried.value);
    }
    if ('value' in first) return resultForCurrentSession(first.value);
    if (!allowRefresh) throw new ApiError(translate('authSession.ended'), 401);
    if (generation !== sessionGenerationRef.current) {
      throw new ApiError(translate('authSession.changedBeforeContinue'), 401, undefined, mutation);
    }
    if (fetchInit.signal?.aborted) throw new ApiError(translate('authSession.cancelled'), 0, undefined, mutation);
    if (mutation) {
      const latest = sessionRef.current;
      const renewed = latest && latest.accessToken !== current.accessToken ? latest : await refreshSession();
      if (manualAuthRetry && first.unauthorized === AuthErrorCode.AuthenticationRequired) {
        if (renewed && generation === sessionGenerationRef.current && !fetchInit.signal?.aborted) {
          throw new AuthMutationRetryRequired();
        }
        throw new ApiError(translate('authSession.ended'), 401);
      }
      throw new ApiError(translate('authSession.expiredCheckBoard'), 401, undefined, true);
    }
    current = await refreshSession();
    if (!current || generation !== sessionGenerationRef.current) throw new ApiError(translate('authSession.ended'), 401);
    const retried = await attempt(current.accessToken);
    if ('unauthorized' in retried) throw new ApiError(translate('authSession.ended'), 401);
    return resultForCurrentSession(retried.value);
  }, [applySession, refreshSession]);

  const request: ApiRequest = sendRequest;
  // A successful enrollment can invalidate the caller before its response reaches the browser.
  const checkMfaEnrollment = useCallback((signal: AbortSignal) =>
    getMfaSettings((path, init) => sendRequest(path, init, false), signal), [sendRequest]);
  const accountSecurity = useMemo(() => ({
    mfaEnrollmentResult, finishMfaEnrollment, dismissMfaEnrollment, isCurrentBrowserSession, checkMfaEnrollment,
  }), [mfaEnrollmentResult, finishMfaEnrollment, dismissMfaEnrollment, isCurrentBrowserSession, checkMfaEnrollment]);
  const value = useMemo(() => ({
    user: session?.user ?? null, ready, sessionGeneration, sessionEnd, signIn, completeOAuthLogin,
    signOut, endDeletedAccountSession, endUnlinkedSession, getValidAccessToken, request,
  }), [session, ready, sessionGeneration, sessionEnd, signIn, completeOAuthLogin, signOut, endDeletedAccountSession, endUnlinkedSession, getValidAccessToken, request]);
  return (
    <AuthContext.Provider value={value}>
      <AccountSecurityContext.Provider value={accountSecurity}>{children}</AccountSecurityContext.Provider>
    </AuthContext.Provider>
  );
}

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used within AuthProvider');
  return context;
}

export function useAccountSecurity() {
  const context = useContext(AccountSecurityContext);
  if (!context) throw new Error('useAccountSecurity must be used within AuthProvider');
  return context;
}
