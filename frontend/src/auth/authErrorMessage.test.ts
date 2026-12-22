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

  it('reports the database retry delay', () => {
    expect(authErrorMessage(new ApiError('busy', 503, { status: 503, code: 'DATABASE_BUSY', retryAfterSeconds: 7 }))).toContain('7 giây');
  });

  it('covers network, unknown failures and new auth error codes', () => {
    expect(authErrorMessage(new ApiError('x', 401, { status: 401, code: 'INVALID_CREDENTIALS' }))).toMatch(/Email hoặc mật khẩu/);
    expect(authErrorMessage(new ApiError('x', 401, { status: 401, code: 'INVALID_TOKEN' }))).toMatch(/hết hạn/);
    expect(authErrorMessage(new ApiError('x', 403, { status: 403, code: 'ACCESS_DENIED' }))).toMatch(/không có quyền/);
    expect(authErrorMessage(new ApiError('x', 400, { status: 400, code: 'INVALID_PARAMETER' }))).toMatch(/không hợp lệ/);
    expect(authErrorMessage(new ApiError('x', 400, { status: 400, code: 'MALFORMED_REQUEST' }))).toMatch(/không hợp lệ/);
    expect(authErrorMessage(new ApiError('x', 404, { status: 404, code: 'WORKSPACE_NOT_FOUND' }))).toMatch(/Không tìm thấy/);
    expect(authErrorMessage(new ApiError('x', 404, { status: 404, code: 'ACCESS_TOKEN_NOT_FOUND' }))).toMatch(/Không tìm thấy/);
    expect(authErrorMessage(new ApiError('x', 404, { status: 404, code: 'INVITATION_NOT_FOUND' }))).toMatch(/Không tìm thấy/);
    expect(authErrorMessage(new ApiError('x', 404, { status: 404, code: 'USER_NOT_FOUND' }))).toMatch(/Không tìm thấy/);
    expect(authErrorMessage(new ApiError('x', 500, { status: 500, code: 'INTERNAL_ERROR' }))).toMatch(/Máy chủ/);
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
