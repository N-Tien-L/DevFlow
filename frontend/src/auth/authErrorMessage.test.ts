import { describe, expect, it } from 'vitest';
import { ApiError } from '../types/board';
import { authErrorMessage, errorCodeMessage } from './authErrorMessage';

describe('authErrorMessage', () => {
  it('uses Vietnamese copy for known codes instead of the server detail', () => {
    const error = new ApiError('Email address has not been verified', 403, { status: 403, code: 'EMAIL_NOT_VERIFIED' });
    expect(authErrorMessage(error)).toMatch(/^Email chưa được xác minh/);
  });

  it('includes the wait time for rate limiting', () => {
    const error = new ApiError('Too many', 429, { status: 429, code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 17 });
    expect(authErrorMessage(error)).toContain('17 giây');
  });

  it('has copy for the password reset token codes', () => {
    expect(authErrorMessage(new ApiError('x', 400, { status: 400, code: 'RESET_TOKEN_INVALID' }))).toMatch(/không hợp lệ/);
    expect(authErrorMessage(new ApiError('x', 410, { status: 410, code: 'RESET_TOKEN_EXPIRED' }))).toMatch(/hết hạn/);
  });

  it('covers 409, network and unknown failures', () => {
    expect(authErrorMessage(new ApiError('exists', 409, { status: 409 }))).toMatch(/đã được đăng ký/);
    expect(authErrorMessage(new ApiError('Không kết nối được máy chủ.', 0))).toBe('Không kết nối được máy chủ.');
    expect(authErrorMessage(new Error('boom'), 'fallback')).toBe('fallback');
  });
});

describe('errorCodeMessage (codes arriving as ?error=)', () => {
  it.each([
    'OAUTH_STATE_INVALID', 'OAUTH_CANCELLED', 'OAUTH_PROVIDER_UNAVAILABLE', 'OAUTH_HANDOFF_INVALID',
    'GITHUB_EMAIL_UNVERIFIED', 'EMAIL_DOMAIN_REJECTED', 'GITHUB_ACCOUNT_LINK_REQUIRED', 'GITHUB_IDENTITY_IN_USE',
    'GITHUB_ALREADY_LINKED', 'GITHUB_NOT_LINKED', 'LAST_SIGN_IN_METHOD', 'REAUTHENTICATION_FAILED',
    'PASSWORD_REAUTH_REQUIRED',
  ])('has dedicated copy for %s', (code) => {
    const message = errorCodeMessage(code);
    expect(message).not.toBe(errorCodeMessage('SOMETHING_UNKNOWN'));
    expect(message).not.toContain(code);
  });

  it('falls back to the generic message for an unknown code', () => {
    expect(errorCodeMessage('SOMETHING_UNKNOWN')).toBe('Đã có lỗi xảy ra. Vui lòng thử lại.');
  });
});
