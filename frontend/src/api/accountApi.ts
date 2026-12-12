import type { ApiRequest } from './boardApi';

// Authenticated calls about the signed-in account; they go through AuthProvider.request.

/** Proof of identity for an erasure: the password, or the single-use token from a GitHub re-auth. Exactly one. */
export type DeleteAccountCredential = { password: string } | { reauthToken: string };

/**
 * Permanently erases the caller's account (T-009, T-049). The password is sent as typed, because the server
 * re-checks it. Answers 204; 403 `REAUTHENTICATION_FAILED` for a wrong password or a bad/expired token; 409
 * `WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED` while the caller still owns workspaces with other members.
 */
export function deleteAccount(request: ApiRequest, credential: DeleteAccountCredential, signal?: AbortSignal) {
  // Built key by key: the server rejects a body carrying both, so nothing extra may ride along.
  const body = 'reauthToken' in credential ? { reauthToken: credential.reauthToken } : { password: credential.password };
  return request<void>('/api/v1/auth/me', {
    method: 'DELETE',
    body: JSON.stringify(body),
    signal,
  });
}
