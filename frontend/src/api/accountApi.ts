import type { ApiRequest } from './boardApi';

// Authenticated calls about the signed-in account; they go through AuthProvider.request.

/**
 * Permanently erases the caller's account (T-009). The current password is sent as typed, because the server
 * re-checks it. Answers 204; 403 `REAUTHENTICATION_FAILED` for a wrong password; 409
 * `WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED` while the caller still owns workspaces with other members.
 */
export function deleteAccount(request: ApiRequest, password: string, signal?: AbortSignal) {
  return request<void>('/api/v1/auth/me', {
    method: 'DELETE',
    body: JSON.stringify({ password }),
    signal,
  });
}
