import { readJsonResponse } from './problemDetail';
import { ApiError, type AuthResponse } from '../types/board';
import type {
  GitHubSessionIntent,
  MessageResponse,
  OAuthStartResponse,
  ProvidersResponse,
  RegisterRequest,
  RegisterResponse,
  SignInMethodsResponse,
  WorkspaceInvitationSummary,
  PersonalAccessTokenSummary,
  CreatedPersonalAccessTokenResponse,
} from '../types/auth';
import type { ApiRequest } from './boardApi';

// Unauthenticated auth endpoints. They never carry a Bearer token; authenticated calls go through AuthProvider.request.

const REQUEST_TIMEOUT_MS = 10_000;
const CHALLENGE_LIFETIME_MS = 5 * 60_000;
const ENROLLMENT_LIFETIME_MS = 10 * 60_000;

function responseClock(headers: Headers) {
  const date = headers.get('Date');
  const parsed = date ? Date.parse(date) : NaN;
  return {
    wallTime: Number.isFinite(parsed) ? parsed : Date.now(),
    receivedAt: performance.now(),
  };
}

function deadlineFor(expiresAt: string, clock: ReturnType<typeof responseClock>, lifetime: number) {
  // Bound the local timer when Date is absent or the clocks disagree. The server enforces expiry.
  const remaining = Math.max(0, Math.min(lifetime, Date.parse(expiresAt) - clock.wallTime));
  return clock.receivedAt + remaining;
}

export interface MfaChallenge {
  code: 'MFA_REQUIRED';
  challenge: string;
  expiresAt: string;
  deadline: number;
}

export type SignInResponse = AuthResponse | MfaChallenge;
export type MfaFactor = 'TOTP' | 'RECOVERY_CODE';

export function isMfaChallenge(response: SignInResponse): response is MfaChallenge {
  return 'code' in response && response.code === 'MFA_REQUIRED';
}

function isTokenResponse(value: unknown): value is AuthResponse {
  return typeof value === 'object' && value !== null
    && 'accessToken' in value && typeof value.accessToken === 'string' && Boolean(value.accessToken)
    && 'refreshToken' in value && typeof value.refreshToken === 'string' && Boolean(value.refreshToken)
    && 'user' in value && typeof value.user === 'object' && value.user !== null;
}

async function readTokens(response: Response): Promise<AuthResponse> {
  const value = await readJsonResponse<unknown>(response);
  if (response.status === 200 && isTokenResponse(value)) return value;
  throw new ApiError('Không đọc được phản hồi đăng nhập.', response.status);
}

async function readSignIn(response: Response): Promise<SignInResponse> {
  if (response.status !== 202) return readTokens(response);
  const clock = responseClock(response.headers);
  const value = await readJsonResponse<unknown>(response);
  if (typeof value === 'object' && value !== null
    && 'code' in value && value.code === 'MFA_REQUIRED'
    && 'challenge' in value && typeof value.challenge === 'string' && value.challenge.length > 0
    && 'expiresAt' in value && typeof value.expiresAt === 'string' && Number.isFinite(Date.parse(value.expiresAt))) {
    return {
      code: 'MFA_REQUIRED', challenge: value.challenge, expiresAt: value.expiresAt,
      deadline: deadlineFor(value.expiresAt, clock, CHALLENGE_LIFETIME_MS),
    };
  }
  throw new ApiError('Không đọc được phản hồi đăng nhập.', response.status);
}

function normaliseEmail(email: string) {
  return email.trim().toLowerCase();
}

function cancelled(signal: AbortSignal) {
  return signal.reason ?? new DOMException('Request was cancelled.', 'AbortError');
}

async function sendPublic<T>(method: 'GET' | 'POST', path: string, body: unknown, signal?: AbortSignal, read: (response: Response) => Promise<T> = readJsonResponse<T>): Promise<T> {
  if (signal?.aborted) throw cancelled(signal);
  const controller = new AbortController();
  let timedOut = false;
  const timeout = setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, REQUEST_TIMEOUT_MS);
  const onCallerAbort = () => controller.abort(signal?.reason);
  signal?.addEventListener('abort', onCallerAbort, { once: true });
  // The timer and caller signal stay armed until the body is read: a server that sends headers and then
  // stalls must still time out, or login/refresh (and the single-flight refresh promise) would hang.
  try {
    const headers: Record<string, string> = { Accept: 'application/json, application/problem+json' };
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const response = await fetch(path, {
      method,
      headers,
      body: body === undefined ? undefined : JSON.stringify(body),
      credentials: 'same-origin',
      signal: controller.signal,
    });
    return await read(response);
  } catch (reason) {
    if (timedOut) throw new ApiError('Máy chủ phản hồi quá lâu. Vui lòng thử lại.', 0);
    if (signal?.aborted) throw cancelled(signal);
    if (reason instanceof ApiError) throw reason;
    throw new ApiError('Không kết nối được máy chủ. Vui lòng kiểm tra mạng rồi thử lại.', 0);
  } finally {
    clearTimeout(timeout);
    signal?.removeEventListener('abort', onCallerAbort);
  }
}

function postPublic<T>(path: string, body: unknown, signal?: AbortSignal): Promise<T> {
  return sendPublic<T>('POST', path, body, signal);
}

/** The language of this page, for the email that the server sends. */
function emailLanguage() {
  return typeof document === 'undefined' ? undefined : document.documentElement.lang || undefined;
}

export function register(request: RegisterRequest, signal?: AbortSignal) {
  const fullName = request.fullName?.trim();
  return postPublic<RegisterResponse>('/api/v1/auth/register', {
    email: normaliseEmail(request.email),
    password: request.password,
    ...(fullName ? { fullName } : {}),
    turnstileToken: request.turnstileToken || null,
    language: emailLanguage(),
  }, signal);
}

export function verifyEmail(token: string, newPassword: string, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/verify-email', { token: token.trim(), newPassword }, signal);
}

export function resendVerification(email: string, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/resend-verification', {
    email: normaliseEmail(email),
    language: emailLanguage(),
  }, signal);
}

export function forgotPassword(email: string, turnstileToken: string | null, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/forgot-password', {
    email: normaliseEmail(email),
    turnstileToken: turnstileToken || null,
    language: emailLanguage(),
  }, signal);
}

/** The password is sent as typed: the server neither trims nor normalises it. */
export async function resetPassword(token: string, newPassword: string, signal?: AbortSignal) {
  try {
    return await postPublic<MessageResponse>('/api/v1/auth/reset-password', {
      token, newPassword, language: emailLanguage(),
    }, signal);
  } catch (reason) {
    // A 2xx whose body is not the expected JSON (truncated response, proxy or captive portal page) proves
    // nothing either way: the password may or may not have changed, and the token may already be spent.
    if (reason instanceof ApiError && reason.status >= 200 && reason.status < 300) {
      throw new ApiError(reason.message, reason.status, reason.problem, true);
    }
    throw reason;
  }
}

export function login(email: string, password: string, signal?: AbortSignal, turnstileToken?: string | null) {
  return sendPublic('POST', '/api/v1/auth/login', {
    email: normaliseEmail(email), password, ...(turnstileToken ? { turnstileToken } : {}),
  }, signal, readSignIn);
}

export function verifyMfaChallenge(challenge: string, factor: MfaFactor, code: string, signal?: AbortSignal) {
  return sendPublic('POST', '/api/v1/auth/mfa/challenge/verify', { challenge, factor, code }, signal, readTokens);
}

export function refreshTokens(refreshToken: string, signal?: AbortSignal) {
  return postPublic<AuthResponse>('/api/v1/auth/refresh', { refreshToken }, signal);
}

// GitHub sign-in (T-049). Every /oauth/** endpoint answers 404 while the server flag is off.

/** Which sign-in providers the server offers; `/providers` answers even when GitHub is disabled. */
export function getProviders(signal?: AbortSignal) {
  return sendPublic<ProvidersResponse>('GET', '/api/v1/auth/providers', undefined, signal);
}

/** Starts GitHub sign-in or sign-up. The response also sets the HttpOnly binding cookie for the callback. */
export function startGitHub(signal?: AbortSignal) {
  return postPublic<OAuthStartResponse>('/api/v1/auth/oauth/github/authorize', undefined, signal);
}

/** Trades the single-use handoff code from the callback fragment for a session (same body as a password login). */
export function exchangeHandoff(code: string, signal?: AbortSignal) {
  return sendPublic('POST', '/api/v1/auth/oauth/exchange', { code }, signal, readSignIn);
}

// Signed-in calls take AuthProvider.request, which adds and renews the Bearer token.

/** Starts linking GitHub (`link`) or re-confirming with it before account deletion (`reauth`). */
export function startGitHubFlow(request: ApiRequest, intent: GitHubSessionIntent, signal?: AbortSignal) {
  return request<OAuthStartResponse>(`/api/v1/auth/oauth/github/${intent}`, { method: 'POST', signal });
}

export function getSignInMethods(request: ApiRequest, signal?: AbortSignal) {
  return request<SignInMethodsResponse>('/api/v1/auth/me/sign-in-methods', { signal });
}

/** 204. 409 `LAST_SIGN_IN_METHOD` without a password; 404 `GITHUB_NOT_LINKED`. Revokes every token of the user. */
export function unlinkGitHub(request: ApiRequest, signal?: AbortSignal) {
  return request<void>('/api/v1/auth/identities/github', { method: 'DELETE', signal });
}

export function listWorkspaceInvitations(request: ApiRequest, workspaceId: string, signal?: AbortSignal) {
  return request<WorkspaceInvitationSummary[]>(`/api/v1/auth/workspaces/${workspaceId}/invitations`, { signal });
}

export function createWorkspaceInvitation(
  request: ApiRequest,
  workspaceId: string,
  email: string,
  role: 'MEMBER' | 'ADMIN',
  signal?: AbortSignal,
) {
  return request<WorkspaceInvitationSummary>(`/api/v1/auth/workspaces/${workspaceId}/invitations`, {
    method: 'POST',
    body: JSON.stringify({ email: email.trim(), role, language: emailLanguage() }),
    signal,
  });
}

export function revokeWorkspaceInvitation(request: ApiRequest, workspaceId: string, invitationId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/auth/workspaces/${workspaceId}/invitations/${invitationId}`, {
    method: 'DELETE',
    signal,
  });
}

export function updateWorkspaceMemberRole(
  request: ApiRequest,
  workspaceId: string,
  memberId: string,
  role: 'MEMBER' | 'ADMIN',
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/auth/workspaces/${workspaceId}/members/${memberId}/role`, {
    method: 'PATCH',
    body: JSON.stringify({ role }),
    signal,
  });
}

export function removeWorkspaceMember(request: ApiRequest, workspaceId: string, memberId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/auth/workspaces/${workspaceId}/members/${memberId}`, {
    method: 'DELETE',
    signal,
  });
}

export function transferWorkspaceOwnership(
  request: ApiRequest,
  workspaceId: string,
  newOwnerId: string,
  signal?: AbortSignal,
) {
  return request<unknown>(`/api/v1/auth/workspaces/${workspaceId}/transfer-ownership`, {
    method: 'POST',
    body: JSON.stringify({ newOwnerId }),
    signal,
  });
}

export function listPersonalAccessTokens(request: ApiRequest, signal?: AbortSignal) {
  return request<PersonalAccessTokenSummary[]>('/api/v1/auth/tokens', { signal });
}

export function createPersonalAccessToken(
  request: ApiRequest,
  name: string,
  expiresInDays: number | null,
  signal?: AbortSignal,
) {
  return request<CreatedPersonalAccessTokenResponse>('/api/v1/auth/tokens', {
    method: 'POST',
    body: JSON.stringify({ name: name.trim(), ...(expiresInDays === null ? {} : { expiresInDays }) }),
    signal,
  });
}

export function revokePersonalAccessToken(request: ApiRequest, tokenId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/auth/tokens/${tokenId}`, { method: 'DELETE', signal });
}

const MFA_SETTINGS = '/api/v1/auth/me/mfa';
const BROWSER_SESSIONS = '/api/v1/auth/me/sessions';

export interface MfaSettings {
  enabled: boolean;
  unusedRecoveryCodes: number;
}

export interface MfaEnrollment {
  enrollmentId: string;
  expiresAt: string;
  manualKey: string;
  provisioningUri: string;
  deadline: number;
}

export interface BrowserSessionsPage {
  sessions: {
    sessionId: string;
    startedAt: string;
    lastIssuedAt: string;
    deviceLabel: string | null;
    current: boolean | null;
  }[];
  nextCursor: string | null;
}

export function getMfaSettings(request: ApiRequest, signal: AbortSignal) {
  return request<MfaSettings>(MFA_SETTINGS, { signal });
}

export function startMfaGitHubEnrollment(request: ApiRequest, signal: AbortSignal) {
  return request<OAuthStartResponse>(`${MFA_SETTINGS}/enrollment/github/authorize`, {
    method: 'POST', signal, manualAuthRetry: true,
  });
}

export async function startMfaEnrollment(request: ApiRequest, password: string | null, signal: AbortSignal) {
  let clock: ReturnType<typeof responseClock> | undefined;
  const enrollment = await request<Omit<MfaEnrollment, 'deadline'>>(`${MFA_SETTINGS}/enrollment`, {
    method: 'POST', body: JSON.stringify(password === null ? {} : { password }), signal,
    manualAuthRetry: true,
    onResponseHeaders: (headers) => { clock = responseClock(headers); },
  });
  if (!enrollment?.enrollmentId || !enrollment.manualKey || !enrollment.provisioningUri?.startsWith('otpauth://totp/')
    || !Number.isFinite(Date.parse(enrollment.expiresAt))) {
    throw new ApiError('Không đọc được thông tin thiết lập.', 200, undefined, true);
  }
  return { ...enrollment, deadline: deadlineFor(enrollment.expiresAt, clock ?? responseClock(new Headers()), ENROLLMENT_LIFETIME_MS) };
}

async function requestRecoveryCodes(request: ApiRequest, path: string, proof: object, signal: AbortSignal) {
  const result = await request<{ recoveryCodes: string[] }>(`${MFA_SETTINGS}/${path}`, {
    method: 'POST', body: JSON.stringify(proof), signal, manualAuthRetry: true,
  });
  if (!Array.isArray(result?.recoveryCodes) || !result.recoveryCodes.length
    || result.recoveryCodes.some((code) => typeof code !== 'string' || !code)) {
    throw new ApiError('Không đọc được bộ mã khôi phục.', 200, undefined, true);
  }
  return result.recoveryCodes;
}

export function confirmMfaEnrollment(request: ApiRequest, enrollmentId: string, code: string, signal: AbortSignal) {
  return requestRecoveryCodes(request, 'enrollment/confirm', { enrollmentId, code }, signal);
}

export function replaceMfaRecoveryCodes(request: ApiRequest, code: string, signal: AbortSignal) {
  return requestRecoveryCodes(request, 'recovery-codes/replace', { code }, signal);
}

export async function listBrowserSessions(request: ApiRequest, cursor: string | null, signal: AbortSignal) {
  const search = cursor ? `?cursor=${encodeURIComponent(cursor)}` : '';
  const page = await request<BrowserSessionsPage>(`${BROWSER_SESSIONS}${search}`, { signal });
  if (!Array.isArray(page?.sessions) || (typeof page.nextCursor !== 'string' && page.nextCursor !== null)) {
    throw new ApiError('Không đọc được danh sách phiên đăng nhập.', 200);
  }
  return page;
}

export function revokeBrowserSession(request: ApiRequest, sessionId: string, signal: AbortSignal) {
  return request<void>(`${BROWSER_SESSIONS}/${encodeURIComponent(sessionId)}`, { method: 'DELETE', signal, manualAuthRetry: true });
}
