import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import type { PropsWithChildren } from 'react';
import { login, refreshTokens } from '../api/authApi';
import { readJsonResponse } from '../api/problemDetail';
import { clearTaskPullRequests } from '../stores/taskPullRequestCache';
import { ApiError, type AuthResponse, type UserSummary } from '../types/board';
import type { ApiRequestInit } from '../api/boardApi';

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

interface AuthContextValue {
  user: UserSummary | null;
  ready: boolean;
  sessionGeneration: number;
  sessionEnd: SessionEnd;
  signIn(email: string, password: string): Promise<void>;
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
const UNAUTHORIZED = Symbol('unauthorized');
const AuthContext = createContext<AuthContextValue | null>(null);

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

  useEffect(() => {
    sessionRef.current = session;
    if (session) sessionStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    else sessionStorage.removeItem(STORAGE_KEY);
  }, [session]);

  const applySession = useCallback((next: Session | null, replaceSession = false, end: SessionEnd = null) => {
    const previous = sessionRef.current;
    if (previous && !next) setSessionEnd(end);
    else if (next && replaceSession) setSessionEnd(null);
    if (replaceSession || Boolean(previous) !== Boolean(next) || previous?.user.id !== next?.user.id) {
      clearTaskPullRequests();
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
        throw new ApiError('Không thể làm mới phiên do lỗi kết nối. Hãy thử lại khi mạng ổn định.', 0);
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
    if (!current) throw new ApiError('Phiên đăng nhập đã hết. Vui lòng đăng nhập lại.', 401);
    const generation = sessionGenerationRef.current;
    const expiresAt = accessTokenExpiresAt(current.accessToken);
    if (expiresAt === null || expiresAt - Date.now() > minValidityMs) return current.accessToken;

    const refreshed = await refreshSession();
    if (signal?.aborted) throw new DOMException('Token request was cancelled.', 'AbortError');
    if (generation !== sessionGenerationRef.current) throw new ApiError('Phiên đăng nhập đã thay đổi.', 401);
    if (!refreshed) throw new ApiError('Phiên đăng nhập đã hết. Vui lòng đăng nhập lại.', 401);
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

  const signIn = useCallback(async (email: string, password: string) => {
    const payload = await login(email, password);
    applySession({ accessToken: payload.accessToken, refreshToken: payload.refreshToken, user: payload.user }, true);
  }, [applySession]);

  const completeOAuthLogin = useCallback((payload: AuthResponse) => {
    applySession({ accessToken: payload.accessToken, refreshToken: payload.refreshToken, user: payload.user }, true);
  }, [applySession]);

  const signOut = useCallback(() => applySession(null, true, 'signedOut'), [applySession]);
  const endDeletedAccountSession = useCallback(() => applySession(null, true, 'accountDeleted'), [applySession]);
  const endUnlinkedSession = useCallback(() => applySession(null, true, 'githubUnlinked'), [applySession]);

  const request = useCallback(async <T,>(path: string, init: ApiRequestInit = {}): Promise<T> => {
    let current = sessionRef.current;
    if (!current) throw new ApiError('Phiên đăng nhập đã hết. Vui lòng đăng nhập lại.', 401);
    const generation = sessionGenerationRef.current;
    // Per-call override for the two AI endpoints (T-060 D4). Every other caller keeps REQUEST_TIMEOUT_MS.
    const { timeoutMs, ...fetchInit } = init;
    const timeoutForCall = timeoutMs ?? REQUEST_TIMEOUT_MS;
    const method = (init.method ?? 'GET').toUpperCase();
    const mutation = method !== 'GET';
    // One attempt = fetch + body read under the same timeout and caller signal, so a server that sends
    // headers and then stalls still times out. A 401 body is discarded and reported as UNAUTHORIZED.
    const attempt = async (accessToken: string): Promise<{ value: T } | typeof UNAUTHORIZED> => {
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
          throw new ApiError(timedOut ? 'Máy chủ phản hồi quá lâu. Trạng thái lưu có thể chưa xác định.' : 'Không kết nối được máy chủ. Trạng thái lưu có thể chưa xác định.', 0, undefined, mutation);
        }
        if (response.status === 401) {
          void response.body?.cancel().catch(() => undefined);
          return UNAUTHORIZED;
        }
        try {
          return { value: await readJsonResponse<T>(response, mutation && (response.ok || response.status >= 500)) };
        } catch (reason) {
          // The server answered, so a mutation may already be applied; the body just never arrived in full.
          if (timedOut) throw new ApiError('Máy chủ phản hồi quá lâu. Trạng thái lưu có thể chưa xác định.', 0, undefined, mutation);
          if (fetchInit.signal?.aborted) throw new ApiError('Yêu cầu đã bị hủy.', 0, undefined, mutation);
          throw reason;
        }
      } finally {
        clearTimeout(timeout);
        fetchInit.signal?.removeEventListener('abort', onCallerAbort);
      }
    };

    const first = await attempt(current.accessToken);
    if (first !== UNAUTHORIZED) return first.value;
    if (generation !== sessionGenerationRef.current) {
      throw new ApiError('Phiên đăng nhập đã thay đổi. Hãy tải lại dữ liệu trước khi tiếp tục.', 401, undefined, mutation);
    }
    if (mutation) {
      await refreshSession();
      throw new ApiError('Phiên đăng nhập hết hạn. Hãy kiểm tra board rồi thử lại thao tác.', 401, undefined, true);
    }
    current = await refreshSession();
    if (!current || generation !== sessionGenerationRef.current) throw new ApiError('Phiên đăng nhập đã hết. Vui lòng đăng nhập lại.', 401);
    const retried = await attempt(current.accessToken);
    if (retried === UNAUTHORIZED) throw new ApiError('Phiên đăng nhập đã hết. Vui lòng đăng nhập lại.', 401);
    return retried.value;
  }, [refreshSession]);

  const value = useMemo(() => ({ user: session?.user ?? null, ready, sessionGeneration, sessionEnd, signIn, completeOAuthLogin, signOut, endDeletedAccountSession, endUnlinkedSession, getValidAccessToken, request }), [session, ready, sessionGeneration, sessionEnd, signIn, completeOAuthLogin, signOut, endDeletedAccountSession, endUnlinkedSession, getValidAccessToken, request]);
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth() {
  const context = useContext(AuthContext);
  if (!context) throw new Error('useAuth must be used within AuthProvider');
  return context;
}
