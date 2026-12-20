import { AuthErrorCode } from '../api/problemDetail';
import { ApiError } from '../types/board';

/** The auth filter rejected the mutation before dispatch and the access token was renewed. */
export class AuthMutationRetryRequired extends ApiError {
  constructor() {
    super('Phiên đăng nhập đã được làm mới. Vui lòng thử lại thao tác.', 401, {
      status: 401, code: AuthErrorCode.AuthenticationRequired,
    });
  }
}
