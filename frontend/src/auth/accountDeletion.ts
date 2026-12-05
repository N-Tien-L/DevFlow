import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { ApiError, type OwnershipBlockingWorkspace } from '../types/board';

// Default wait when a 429 arrives without Retry-After.
const DEFAULT_RATE_LIMIT_WAIT_SECONDS = 60;

export type AccountDeletionFailure =
  /** The re-entered password is wrong (403) or was rejected as a field (400). Nothing was deleted. */
  | { kind: 'password' }
  /** The caller still owns workspaces with other members (409); each has to be handed over first. */
  | { kind: 'ownership'; workspaces: OwnershipBlockingWorkspace[] }
  | { kind: 'rateLimited'; retryAfterSeconds: number }
  /** The server answered 401: the session ended, so the request was not processed. */
  | { kind: 'sessionExpired' }
  /** No definite answer (network, timeout, 5xx): the account may already be gone. */
  | { kind: 'uncertain' }
  | { kind: 'failed' };

/** Maps a failed account deletion to what the dialog shows. Branches on codes, never on message text. */
export function accountDeletionFailure(reason: unknown): AccountDeletionFailure {
  const code = problemCode(reason);
  const status = reason instanceof ApiError ? reason.status : -1;
  if (code === AuthErrorCode.ReauthenticationFailed) return { kind: 'password' };
  if (code === AuthErrorCode.WorkspaceOwnershipTransferRequired) {
    const workspaces = reason instanceof ApiError ? reason.problem?.workspaces ?? [] : [];
    return { kind: 'ownership', workspaces };
  }
  if (code === AuthErrorCode.RateLimitExceeded) {
    return { kind: 'rateLimited', retryAfterSeconds: retryAfterSeconds(reason) ?? DEFAULT_RATE_LIMIT_WAIT_SECONDS };
  }
  if (fieldErrors(reason).password) return { kind: 'password' };
  // Checked before `uncertain`: AuthProvider marks every failed mutation uncertain, but a 401 was not processed.
  if (status === 401) return { kind: 'sessionExpired' };
  if (reason instanceof ApiError && (reason.uncertain || status === 0 || status >= 500)) return { kind: 'uncertain' };
  return { kind: 'failed' };
}
