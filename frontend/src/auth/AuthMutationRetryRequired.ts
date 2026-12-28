import { AuthErrorCode } from '../api/problemDetail';
import { ApiError } from '../types/board';
import { translate as t } from '../i18n/translate';

/** The auth filter rejected the mutation before dispatch and the access token was renewed. */
export class AuthMutationRetryRequired extends ApiError {
  constructor() {
    super(t('authSession.refreshedRetry'), 401, {
      status: 401, code: AuthErrorCode.AuthenticationRequired,
    });
  }
}
