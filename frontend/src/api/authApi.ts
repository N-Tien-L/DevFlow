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

function normaliseEmail(email: string) {
  return email.trim().toLowerCase();
}

function cancelled(signal: AbortSignal) {
  return signal.reason ?? new DOMException('Request was cancelled.', 'AbortError');
}

async function sendPublic<T>(method: 'GET' | 'POST', path: string, body: unknown, signal?: AbortSignal): Promise<T> {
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
    return await readJsonResponse<T>(response);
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

export function register(request: RegisterRequest, signal?: AbortSignal) {
  const fullName = request.fullName?.trim();
  return postPublic<RegisterResponse>('/api/v1/auth/register', {
    email: normaliseEmail(request.email),
    password: request.password,
    ...(fullName ? { fullName } : {}),
    turnstileToken: request.turnstileToken || null,
  }, signal);
}

export function verifyEmail(token: string, newPassword: string, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/verify-email', { token: token.trim(), newPassword }, signal);
}

export function resendVerification(email: string, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/resend-verification', { email: normaliseEmail(email) }, signal);
}

export function forgotPassword(email: string, turnstileToken: string | null, signal?: AbortSignal) {
  return postPublic<MessageResponse>('/api/v1/auth/forgot-password', {
    email: normaliseEmail(email),
    turnstileToken: turnstileToken || null,
  }, signal);
}

/** The password is sent as typed: the server neither trims nor normalises it. */
export async function resetPassword(token: string, newPassword: string, signal?: AbortSignal) {
  try {
    return await postPublic<MessageResponse>('/api/v1/auth/reset-password', { token, newPassword }, signal);
  } catch (reason) {
    // A 2xx whose body is not the expected JSON (truncated response, proxy or captive portal page) proves
    // nothing either way: the password may or may not have changed, and the token may already be spent.
    if (reason instanceof ApiError && reason.status >= 200 && reason.status < 300) {
      throw new ApiError(reason.message, reason.status, reason.problem, true);
    }
    throw reason;
  }
}

export function login(email: string, password: string, signal?: AbortSignal) {
  return postPublic<AuthResponse>('/api/v1/auth/login', { email: normaliseEmail(email), password }, signal);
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
  return postPublic<AuthResponse>('/api/v1/auth/oauth/exchange', { code }, signal);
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
    body: JSON.stringify({ email: email.trim(), role }),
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
