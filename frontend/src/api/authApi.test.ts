import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../types/board';
import {
  createWorkspaceInvitation,
  exchangeHandoff,
  forgotPassword,
  getProviders,
  getSignInMethods,
  login,
  register,
  resendVerification,
  resetPassword,
  startGitHub,
  startGitHubFlow,
  unlinkGitHub,
  verifyEmail,
} from './authApi';
import { AuthErrorCode, problemCode } from './problemDetail';

function jsonResponse(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } });
}

function mockFetch(response: Response) {
  const fetchMock = vi.fn<typeof fetch>().mockResolvedValue(response);
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

function sentRequest(fetchMock: ReturnType<typeof mockFetch>) {
  const [path, init] = fetchMock.mock.calls[0];
  return { path, init: init as RequestInit, body: JSON.parse(String(init?.body)) as Record<string, unknown> };
}

/** Headers arrive at once, the body never does; like real fetch, aborting the request signal errors the body. */
function stalledBodyFetch() {
  return vi.fn<typeof fetch>().mockImplementation(async (_input, init) => {
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        init?.signal?.addEventListener('abort', () => controller.error(new DOMException('aborted', 'AbortError')), { once: true });
      },
    });
    return new Response(stream, { status: 200, headers: { 'Content-Type': 'application/json' } });
  });
}

afterEach(() => {
  vi.useRealTimers();
  vi.unstubAllGlobals();
});

describe('public auth API', () => {
  it('posts a normalised registration without an Authorization header', async () => {
    const fetchMock = mockFetch(jsonResponse(201, { email: 'a@b.dev', status: 'PENDING_VERIFICATION', message: 'ok' }));
    await register({ email: '  A@B.dev ', password: 'Secret123', turnstileToken: 'tt' });
    const { path, init, body } = sentRequest(fetchMock);
    expect(path).toBe('/api/v1/auth/register');
    expect(init.method).toBe('POST');
    expect(new Headers(init.headers).has('Authorization')).toBe(false);
    expect(body).toEqual({ email: 'a@b.dev', password: 'Secret123', turnstileToken: 'tt' });
  });

  it('trims optional fullName when provided on registration', async () => {
    const fetchMock = mockFetch(jsonResponse(201, { email: 'a@b.dev', status: 'PENDING_VERIFICATION', message: 'ok' }));
    await register({ email: '  A@B.dev ', password: 'Secret123', fullName: '  An Lê ', turnstileToken: 'tt' });
    const { body } = sentRequest(fetchMock);
    expect(body).toEqual({ email: 'a@b.dev', password: 'Secret123', fullName: 'An Lê', turnstileToken: 'tt' });
  });

  it('sends verify-email, resend-verification and login bodies', async () => {
    let fetchMock = mockFetch(jsonResponse(200, { message: 'verified' }));
    await expect(verifyEmail(' tok ', 'OwnerPass123')).resolves.toEqual({ message: 'verified' });
    expect(sentRequest(fetchMock)).toMatchObject({ path: '/api/v1/auth/verify-email', body: { token: 'tok', newPassword: 'OwnerPass123' } });

    fetchMock = mockFetch(jsonResponse(202, { message: 'sent' }));
    await resendVerification('X@Y.dev');
    expect(sentRequest(fetchMock)).toMatchObject({ path: '/api/v1/auth/resend-verification', body: { email: 'x@y.dev' } });

    fetchMock = mockFetch(jsonResponse(200, { accessToken: 'a', refreshToken: 'r', tokenType: 'Bearer', expiresIn: 900, user: {} }));
    await login('X@Y.dev', 'pw');
    expect(sentRequest(fetchMock)).toMatchObject({ path: '/api/v1/auth/login', body: { email: 'x@y.dev', password: 'pw' } });
  });

  it('names the language of the page in every request that sends an email', async () => {
    vi.stubGlobal('document', { documentElement: { lang: 'en' } });
    for (const send of [
      () => register({ email: 'a@b.dev', password: 'Secret123' }),
      () => resendVerification('a@b.dev'),
      () => forgotPassword('a@b.dev', null),
    ]) {
      const fetchMock = mockFetch(jsonResponse(202, { message: 'ok' }));
      await send();
      expect(sentRequest(fetchMock).body.language).toBe('en');
    }
  });

  it('sends forgot-password with a normalised email and reset-password with the password as typed', async () => {
    let fetchMock = mockFetch(jsonResponse(202, { message: 'If an account exists...' }));
    await forgotPassword('  An@DevFlow.dev ', 'tt');
    expect(sentRequest(fetchMock)).toMatchObject({ path: '/api/v1/auth/forgot-password', body: { email: 'an@devflow.dev', turnstileToken: 'tt' } });

    fetchMock = mockFetch(jsonResponse(202, { message: 'If an account exists...' }));
    await forgotPassword('an@devflow.dev', null);
    expect(sentRequest(fetchMock).body).toEqual({ email: 'an@devflow.dev', turnstileToken: null });

    fetchMock = mockFetch(jsonResponse(200, { message: 'reset' }));
    await resetPassword('tok', ' Mật khẩu1 ');
    const { path, init, body } = sentRequest(fetchMock);
    expect(path).toBe('/api/v1/auth/reset-password');
    expect(new Headers(init.headers).has('Authorization')).toBe(false);
    expect(body).toEqual({ token: 'tok', newPassword: ' Mật khẩu1 ' });
  });

  it('names the language of the page in requests that send an email', async () => {
    vi.stubGlobal('document', { documentElement: { lang: 'en' } });
    const fetchMock = mockFetch(jsonResponse(200, { message: 'reset' }));
    await resetPassword('tok', 'NewSecret1');
    expect(sentRequest(fetchMock).body).toMatchObject({ language: 'en' });

    const request = vi.fn().mockResolvedValue({});
    await createWorkspaceInvitation(request as never, 'ws-1', ' a@b.dev ', 'MEMBER');
    expect(JSON.parse(request.mock.calls[0][1].body)).toEqual({ email: 'a@b.dev', role: 'MEMBER', language: 'en' });
  });

  it('marks a 2xx reset whose body cannot be read as uncertain, but not an ordinary error', async () => {
    mockFetch(new Response('<html>portal</html>', { status: 200, headers: { 'Content-Type': 'text/html' } }));
    let reason = await resetPassword('tok', 'NewSecret1').catch((error: unknown) => error);
    expect(reason).toBeInstanceOf(ApiError);
    expect(reason).toMatchObject({ status: 200, uncertain: true });

    mockFetch(new Response('{"message":', { status: 200, headers: { 'Content-Type': 'application/json' } }));
    reason = await resetPassword('tok', 'NewSecret1').catch((error: unknown) => error);
    expect(reason).toMatchObject({ status: 200, uncertain: true });

    mockFetch(jsonResponse(400, { status: 400, code: 'RESET_TOKEN_INVALID' }));
    reason = await resetPassword('tok', 'NewSecret1').catch((error: unknown) => error);
    expect(reason).toMatchObject({ status: 400, uncertain: false });
    expect(problemCode(reason)).toBe(AuthErrorCode.ResetTokenInvalid);
  });

  it('surfaces EMAIL_NOT_VERIFIED from login as an ApiError', async () => {
    mockFetch(jsonResponse(403, { status: 403, detail: 'Email address has not been verified', code: 'EMAIL_NOT_VERIFIED' }));
    const reason = await login('a@b.dev', 'pw').catch((error: unknown) => error);
    expect(reason).toBeInstanceOf(ApiError);
    expect((reason as ApiError).status).toBe(403);
    expect(problemCode(reason)).toBe(AuthErrorCode.EmailNotVerified);
  });

  it('maps a network failure to status 0', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockRejectedValue(new TypeError('Failed to fetch')));
    const reason = await resendVerification('a@b.dev').catch((error: unknown) => error);
    expect((reason as ApiError).status).toBe(0);
  });

  it('times out when the body stalls after the headers', async () => {
    vi.useFakeTimers();
    vi.stubGlobal('fetch', stalledBodyFetch());
    const outcome = login('a@b.dev', 'pw').catch((error: unknown) => error);
    await vi.advanceTimersByTimeAsync(9_999);
    let settled = false;
    void outcome.then(() => { settled = true; });
    await Promise.resolve();
    expect(settled).toBe(false);
    await vi.advanceTimersByTimeAsync(1);
    const reason = await outcome;
    expect(reason).toBeInstanceOf(ApiError);
    expect((reason as ApiError).status).toBe(0);
  });

  it('honours a caller abort that arrives after the headers', async () => {
    vi.stubGlobal('fetch', stalledBodyFetch());
    const controller = new AbortController();
    const outcome = verifyEmail('tok', 'OwnerPass123', controller.signal).catch((error: unknown) => error);
    await new Promise((resolve) => setTimeout(resolve, 0));
    controller.abort();
    expect(await outcome).toMatchObject({ name: 'AbortError' });
  });

  it('keeps the rate-limit code and Retry-After when the 429 body is empty', async () => {
    mockFetch(new Response('', { status: 429, headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '60' } }));
    const reason = await resendVerification('a@b.dev').catch((error: unknown) => error);
    expect((reason as ApiError).status).toBe(429);
    expect(problemCode(reason)).toBe(AuthErrorCode.RateLimitExceeded);
    expect((reason as ApiError).problem?.retryAfterSeconds).toBe(60);
  });

  it('rethrows a caller abort instead of reporting a network error', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockRejectedValue(new DOMException('aborted', 'AbortError')));
    const controller = new AbortController();
    controller.abort();
    await expect(verifyEmail('tok', 'OwnerPass123', controller.signal)).rejects.toMatchObject({ name: 'AbortError' });
  });
});

describe('GitHub sign-in API', () => {
  it('reads the providers with a GET and no body', async () => {
    const fetchMock = mockFetch(jsonResponse(200, { github: { enabled: true } }));
    await expect(getProviders()).resolves.toEqual({ github: { enabled: true } });
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/v1/auth/providers');
    expect(init?.method).toBe('GET');
    expect(init?.body).toBeUndefined();
    expect(new Headers(init?.headers).has('Authorization')).toBe(false);
  });

  it('starts sign-in with a bodiless POST and returns the authorization URL', async () => {
    const fetchMock = mockFetch(jsonResponse(200, { authorizationUrl: 'https://github.com/login/oauth/authorize?x=1' }));
    await expect(startGitHub()).resolves.toEqual({ authorizationUrl: 'https://github.com/login/oauth/authorize?x=1' });
    const [path, init] = fetchMock.mock.calls[0];
    expect(path).toBe('/api/v1/auth/oauth/github/authorize');
    expect(init?.method).toBe('POST');
    expect(init?.body).toBeUndefined();
    expect(init?.credentials).toBe('same-origin');
  });

  it('surfaces the ProblemDetail code when the start is rate limited or the flag is off', async () => {
    mockFetch(jsonResponse(429, { status: 429, code: 'RATE_LIMIT_EXCEEDED' }, { 'Retry-After': '12' }));
    const limited = await startGitHub().catch((reason: unknown) => reason);
    expect(limited).toBeInstanceOf(ApiError);
    expect(problemCode(limited)).toBe(AuthErrorCode.RateLimitExceeded);
    expect((limited as ApiError).problem?.retryAfterSeconds).toBe(12);

    mockFetch(jsonResponse(404, { status: 404 }));
    const off = await startGitHub().catch((reason: unknown) => reason);
    expect((off as ApiError).status).toBe(404);
  });

  it('exchanges the handoff code and returns the session payload', async () => {
    const auth = { accessToken: 'a', refreshToken: 'r', tokenType: 'Bearer', expiresIn: 900, user: { id: 'u1' } };
    const fetchMock = mockFetch(jsonResponse(200, auth));
    await expect(exchangeHandoff('handoff-code')).resolves.toEqual(auth);
    expect(sentRequest(fetchMock)).toMatchObject({ path: '/api/v1/auth/oauth/exchange', body: { code: 'handoff-code' } });
    // The SameSite=Strict handoff cookie must travel with the exchange.
    expect(sentRequest(fetchMock).init.credentials).toBe('same-origin');
  });

  it('maps an invalid handoff to OAUTH_HANDOFF_INVALID', async () => {
    mockFetch(jsonResponse(400, { status: 400, code: 'OAUTH_HANDOFF_INVALID' }));
    const failure = await exchangeHandoff('used').catch((reason: unknown) => reason);
    expect(problemCode(failure)).toBe(AuthErrorCode.OAuthHandoffInvalid);
  });

  it('aborts an exchange when the caller cancels', async () => {
    mockFetch(jsonResponse(200, {}));
    const controller = new AbortController();
    controller.abort();
    await expect(exchangeHandoff('c', controller.signal)).rejects.toMatchObject({ name: 'AbortError' });
  });
});

describe('signed-in GitHub identity API', () => {
  const request = vi.fn();
  afterEach(() => request.mockReset());

  it('reads sign-in methods through the authenticated request, passing the signal', async () => {
    const methods = { hasPassword: false, github: { login: null, linkedAt: '2026-01-01T00:00:00Z' } };
    request.mockResolvedValue(methods);
    const controller = new AbortController();
    await expect(getSignInMethods(request, controller.signal)).resolves.toEqual(methods);
    expect(request).toHaveBeenCalledWith('/api/v1/auth/me/sign-in-methods', { signal: controller.signal });
  });

  it.each(['link', 'reauth'] as const)('starts the %s flow with a bodiless POST', async (intent) => {
    request.mockResolvedValue({ authorizationUrl: 'https://github.com/x' });
    const controller = new AbortController();
    await startGitHubFlow(request, intent, controller.signal);
    expect(request).toHaveBeenCalledWith(`/api/v1/auth/oauth/github/${intent}`, { method: 'POST', signal: controller.signal });
  });

  it('unlinks with DELETE and lets the ProblemDetail code through', async () => {
    request.mockResolvedValueOnce(undefined);
    await unlinkGitHub(request);
    expect(request).toHaveBeenCalledWith('/api/v1/auth/identities/github', { method: 'DELETE', signal: undefined });

    request.mockRejectedValueOnce(new ApiError('conflict', 409, { status: 409, code: 'LAST_SIGN_IN_METHOD' }));
    const failure = await unlinkGitHub(request).catch((reason: unknown) => reason);
    expect(problemCode(failure)).toBe(AuthErrorCode.LastSignInMethod);
  });
});
