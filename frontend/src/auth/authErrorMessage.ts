import { AuthErrorCode } from '../api/problemDetail';
import { ApiError } from '../types/board';
import { AuthMutationRetryRequired } from './AuthMutationRetryRequired';
import { AuthRequestFailed } from './AuthRequestFailed';
import { translate as t } from '../i18n/translate';

const fallbackMessage = () => t('authError.generic');

/** User-facing copy for auth failures; the server's English `detail` is never shown for known codes. */
export function authErrorMessage(reason: unknown, fallback = fallbackMessage()): string {
  if (reason instanceof AuthMutationRetryRequired) return reason.message;
  if (reason instanceof AuthRequestFailed) return t(reason.messageKey);
  if (!(reason instanceof ApiError)) return fallback;
  const problem = reason.problem;
  switch (problem?.code) {
    case AuthErrorCode.EmailNotVerified:
      return t('authError.emailNotVerified');
    case AuthErrorCode.BotChallengeFailed:
      return t('authError.botFailed');
    case AuthErrorCode.BotProtectionUnavailable:
      return t('authError.botUnavailable');
    case AuthErrorCode.DisposableEmail:
      return t('authError.disposableEmail');
    case AuthErrorCode.EmailDomainUndeliverable:
      return t('authError.undeliverable');
    case AuthErrorCode.VerificationTokenInvalid:
      return t('authError.verifyInvalid');
    case AuthErrorCode.VerificationTokenExpired:
      return t('authError.verifyExpired');
    case AuthErrorCode.ResetTokenInvalid:
      return t('authError.resetInvalid');
    case AuthErrorCode.ResetTokenExpired:
      return t('authError.resetExpired');
    case AuthErrorCode.DatabaseBusy:
      return problem.retryAfterSeconds
        ? t('authError.busyRetry', { retryAfterSeconds: problem.retryAfterSeconds })
        : t('authError.busy');
    case AuthErrorCode.RateLimitExceeded: {
      const seconds = problem.retryAfterSeconds;
      return seconds ? t('authError.rateRetry', { seconds }) : t('authError.rate');
    }
    case AuthErrorCode.AuthenticationRequired:
      return t('authError.sessionExpired');
    case AuthErrorCode.OAuthStateInvalid:
      return t('authError.oauthState');
    case AuthErrorCode.OAuthCancelled:
      return t('authError.oauthCancelled');
    case AuthErrorCode.OAuthProviderUnavailable:
      return t('authError.oauthUnavailable');
    case AuthErrorCode.OAuthHandoffInvalid:
      return t('authError.handoffInvalid');
    case AuthErrorCode.GitHubEmailUnverified:
      return t('authError.githubUnverified');
    case AuthErrorCode.EmailDomainRejected:
      return t('authError.githubDomain');
    case AuthErrorCode.GitHubAccountLinkRequired:
      return t('authError.linkRequired');
    case AuthErrorCode.GitHubIdentityInUse:
      return t('authError.identityInUse');
    case AuthErrorCode.GitHubAlreadyLinked:
      return t('authError.alreadyLinked');
    case AuthErrorCode.GitHubNotLinked:
      return t('authError.notLinked');
    case AuthErrorCode.LastSignInMethod:
      return t('authError.lastMethod');
    case AuthErrorCode.ReauthenticationFailed:
      return t('authError.reauthFailed');
    case AuthErrorCode.PasswordReauthRequired:
      return t('authError.passwordReauth');
    case AuthErrorCode.MfaChallengeInvalid:
      return t('authError.mfaChallenge');
    case AuthErrorCode.MfaUnavailable:
      return t('authError.mfaUnavailable');
    case AuthErrorCode.InvalidCredentials:
      return t('authError.credentials');
    case AuthErrorCode.InvalidToken:
      return t('authError.sessionExpired');
    case AuthErrorCode.AccessDenied:
      return t('authError.accessDenied');
    case AuthErrorCode.InvalidParameter:
    case AuthErrorCode.MalformedRequest:
      return t('authError.invalidData');
    case AuthErrorCode.WorkspaceNotFound:
    case AuthErrorCode.WorkspaceMemberNotFound:
    case AuthErrorCode.AccessTokenNotFound:
    case AuthErrorCode.InvitationNotFound:
    case AuthErrorCode.UserNotFound:
      return t('authError.notFound');
    case AuthErrorCode.InternalError:
      return t('authError.server');
  }
  if (reason.status === 0) return reason.message;
  if (reason.status === 400 && problem?.errors) return t('authError.checkFields');
  if (reason.status >= 500) return t('authError.server');
  return fallback;
}

/** Safe status- and code-aware messages for workspace administration, not account registration. */
export function workspaceManagementErrorMessage(reason: unknown, fallback = fallbackMessage()): string {
  if (!(reason instanceof ApiError)) return fallback;
  const code = reason.problem?.code;
  if (code === AuthErrorCode.RateLimitExceeded || reason.status === 429) {
    return t('wsError.rate');
  }
  if (reason.status === 0) return t('wsError.offline');
  if (reason.status === 401) return authErrorMessage(reason, fallback);
  if (reason.status === 403 || code === 'WORKSPACE_PERMISSION_DENIED') {
    return t('wsError.forbidden');
  }
  if (reason.status === 404) return t('wsError.gone');
  if (reason.status === 409) {
    switch (code) {
      case 'INVITATION_ALREADY_PENDING':
        return t('wsError.invitePending');
      case 'INVITATION_LIMIT_REACHED':
        return t('wsError.inviteLimit');
      case 'WORKSPACE_OWNER_ROLE_IMMUTABLE':
        return t('wsError.ownerRole');
      case 'WORKSPACE_OWNER_REMOVAL_FORBIDDEN':
        return t('wsError.ownerRemove');
      default:
        return t('wsError.conflict');
    }
  }
  if (reason.status === 400 && reason.problem?.errors) return t('wsError.checkInput');
  if (reason.status >= 500) return t('wsError.server');
  return fallback;
}

/** Safe status- and code-aware messages for PAT lifecycle operations. */
export function personalAccessTokenErrorMessage(reason: unknown, fallback = fallbackMessage()): string {
  if (!(reason instanceof ApiError)) return fallback;
  if (reason.problem?.code === AuthErrorCode.RateLimitExceeded || reason.status === 429) {
    return t('patError.rate');
  }
  if (reason.status === 0) return t('patError.offline');
  if (reason.status === 401) return authErrorMessage(reason, fallback);
  if (reason.status === 403) return t('patError.forbidden');
  if (reason.status === 404) return t('patError.gone');
  if (reason.status === 409 && reason.problem?.code === 'TOKEN_LIMIT_REACHED') {
    return t('patError.limit');
  }
  if (reason.status === 409) return t('patError.conflict');
  if (reason.status === 400 && reason.problem?.errors) return t('patError.checkInput');
  if (reason.status >= 500) return t('patError.server');
  return fallback;
}

/**
 * Message for an error code that arrives as `?error=<CODE>` after a redirect (no response to wrap).
 * Unknown codes get the generic message, so a crafted link cannot put arbitrary text on the page.
 */
export function errorCodeMessage(code: string, fallback = fallbackMessage()): string {
  return authErrorMessage(new ApiError('', 400, { status: 400, code }), fallback);
}
