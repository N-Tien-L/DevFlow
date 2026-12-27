import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../types/board';
import { exchangeHandoff, forgotPassword, login, register, resendVerification } from './authApi';
import { AuthErrorCode, problemCode } from './problemDetail';

function problemResponse(status: number, code: string, detail: string) {
  return new Response(
    JSON.stringify({ type: 'about:blank', status, code, detail }),
    { status, headers: { 'Content-Type': 'application/problem+json' } },
  );
}

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('T-085 5.1 restricted auth and closed route contracts', () => {
  it('surfaces RFC 7807 denial when closed public registration/recovery routes return 404 or 403', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(
      problemResponse(404, 'ROUTE_CLOSED', 'Route is closed in restricted profile'),
    ));

    const regErr = await register({ email: 'new@devflow.io', password: 'StrongP4ssword!', turnstileToken: 'tt' })
      .catch((e: unknown) => e);
    expect(regErr).toBeInstanceOf(ApiError);
    expect((regErr as ApiError).status).toBe(404);
    expect(problemCode(regErr)).toBe('ROUTE_CLOSED');

    const forgotErr = await forgotPassword('new@devflow.io', 'tt').catch((e: unknown) => e);
    expect(forgotErr).toBeInstanceOf(ApiError);
    expect((forgotErr as ApiError).status).toBe(404);

    const resendErr = await resendVerification('new@devflow.io').catch((e: unknown) => e);
    expect(resendErr).toBeInstanceOf(ApiError);
    expect((resendErr as ApiError).status).toBe(404);
  });

  it('surfaces OAUTH_HANDOFF_INVALID on replayed or cross-channel OAuth handoff exchange', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(
      problemResponse(400, 'OAUTH_HANDOFF_INVALID', 'Handoff code is invalid or already consumed'),
    ));

    const err = await exchangeHandoff('replayed-code').catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect((err as ApiError).status).toBe(400);
    expect(problemCode(err)).toBe(AuthErrorCode.OAuthHandoffInvalid);
  });

  it('surfaces GITHUB_ACCOUNT_LINK_REQUIRED when unprebound OAuth provisioning is refused', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(
      problemResponse(403, 'GITHUB_ACCOUNT_LINK_REQUIRED', 'Prebound identity required in restricted profile'),
    ));

    const err = await exchangeHandoff('unprebound-code').catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect((err as ApiError).status).toBe(403);
    expect(problemCode(err)).toBe(AuthErrorCode.GitHubAccountLinkRequired);
  });

  it('surfaces INVALID_TOKEN when a revoked session or wrong credential type is rejected', async () => {
    vi.stubGlobal('fetch', vi.fn<typeof fetch>().mockResolvedValue(
      problemResponse(401, 'INVALID_TOKEN', 'Credentials rejected for this transport'),
    ));

    const err = await login('member@devflow.io', 'StrongP4ssword!').catch((e: unknown) => e);
    expect(err).toBeInstanceOf(ApiError);
    expect((err as ApiError).status).toBe(401);
    expect(problemCode(err)).toBe('INVALID_TOKEN');
  });
});
