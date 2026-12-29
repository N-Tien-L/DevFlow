import { describe, expect, it, vi } from 'vitest';
import { ApiError } from '../types/board';
import { deleteAccount } from './accountApi';
import { AuthErrorCode, problemCode } from './problemDetail';

const sentBody = (request: ReturnType<typeof vi.fn>) => JSON.parse(String(request.mock.calls[0][1].body)) as unknown;

describe('deleteAccount', () => {
  it('sends only the password for a password credential', async () => {
    const request = vi.fn().mockResolvedValue(undefined);
    await deleteAccount(request, { password: ' as typed ' });
    expect(request.mock.calls[0][0]).toBe('/api/v1/auth/me');
    expect(request.mock.calls[0][1].method).toBe('DELETE');
    expect(sentBody(request)).toEqual({ password: ' as typed ' });
  });

  it('sends only the reauthToken for a GitHub re-auth credential', async () => {
    const request = vi.fn().mockResolvedValue(undefined);
    await deleteAccount(request, { reauthToken: 'tok-1' });
    expect(sentBody(request)).toEqual({ reauthToken: 'tok-1' });
  });

  it('never sends both, even if a caller passes extra keys', async () => {
    const request = vi.fn().mockResolvedValue(undefined);
    await deleteAccount(request, { reauthToken: 'tok-1', password: 'x' } as never);
    expect(sentBody(request)).toEqual({ reauthToken: 'tok-1' });
  });

  it('passes the abort signal on', async () => {
    const request = vi.fn().mockResolvedValue(undefined);
    const controller = new AbortController();
    await deleteAccount(request, { reauthToken: 't' }, controller.signal);
    expect(request.mock.calls[0][1].signal).toBe(controller.signal);
  });

  it('keeps the REAUTHENTICATION_FAILED code of a rejected token', async () => {
    const request = vi.fn().mockRejectedValue(new ApiError('no', 403, { status: 403, code: 'REAUTHENTICATION_FAILED' }));
    const failure = await deleteAccount(request, { reauthToken: 'expired' }).catch((reason: unknown) => reason);
    expect(problemCode(failure)).toBe(AuthErrorCode.ReauthenticationFailed);
  });
});
