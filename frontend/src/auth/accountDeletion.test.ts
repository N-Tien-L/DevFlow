import { describe, expect, it } from 'vitest';
import { parseProblemDetail } from '../api/problemDetail';
import { ApiError } from '../types/board';
import { accountDeletionFailure } from './accountDeletion';

function failure(status: number, body: Record<string, unknown> = {}, headers?: Record<string, string>, uncertain = false) {
  return new ApiError('failed', status, parseProblemDetail({ status, ...body }, status, new Headers(headers)), uncertain);
}

describe('accountDeletionFailure', () => {
  it('treats a rejected re-authentication or a rejected password field as a wrong password', () => {
    expect(accountDeletionFailure(failure(403, { code: 'REAUTHENTICATION_FAILED' }))).toEqual({ kind: 'password' });
    expect(accountDeletionFailure(failure(400, { errors: { password: 'Password is required' } }))).toEqual({ kind: 'password' });
  });

  it('lists the workspaces whose ownership has to be handed over first', () => {
    const reason = failure(409, {
      code: 'WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED',
      workspaces: [{ id: 'w1', name: 'Team A', otherMembers: 3 }],
    });
    expect(accountDeletionFailure(reason)).toEqual({
      kind: 'ownership',
      workspaces: [{ id: 'w1', name: 'Team A', otherMembers: 3 }],
    });
    // A conflict whose list did not survive parsing still explains what to do.
    expect(accountDeletionFailure(failure(409, { code: 'WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED' }))).toEqual({
      kind: 'ownership',
      workspaces: [],
    });
  });

  it('waits out the rate limit, with a default when Retry-After is missing', () => {
    expect(accountDeletionFailure(failure(429, {}, { 'Retry-After': '42' }))).toEqual({ kind: 'rateLimited', retryAfterSeconds: 42 });
    expect(accountDeletionFailure(failure(429))).toEqual({ kind: 'rateLimited', retryAfterSeconds: 60 });
  });

  it('asks to sign in again when the session has ended', () => {
    expect(accountDeletionFailure(new ApiError('expired', 401, undefined, true))).toEqual({ kind: 'sessionExpired' });
  });

  it('reports an unknown outcome when the server may already have deleted the account', () => {
    expect(accountDeletionFailure(new ApiError('offline', 0, undefined, true))).toEqual({ kind: 'uncertain' });
    expect(accountDeletionFailure(failure(503, {}, {}, true))).toEqual({ kind: 'uncertain' });
  });

  it('falls back to a generic failure', () => {
    expect(accountDeletionFailure(failure(403, { code: 'SOMETHING_ELSE' }))).toEqual({ kind: 'failed' });
    expect(accountDeletionFailure(new Error('boom'))).toEqual({ kind: 'failed' });
  });
});
