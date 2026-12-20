import { AuthErrorCode } from '../api/problemDetail';
import { ApiError } from '../types/board';
import { AuthMutationRetryRequired } from './AuthMutationRetryRequired';

const FALLBACK = 'Đã có lỗi xảy ra. Vui lòng thử lại.';

/** User-facing Vietnamese copy for auth failures; the server's English `detail` is never shown for known codes. */
export function authErrorMessage(reason: unknown, fallback = FALLBACK): string {
  if (reason instanceof AuthMutationRetryRequired) return reason.message;
  if (!(reason instanceof ApiError)) return fallback;
  const problem = reason.problem;
  switch (problem?.code) {
    case AuthErrorCode.EmailNotVerified:
      return 'Email chưa được xác minh. Hãy mở liên kết trong hộp thư hoặc gửi lại email xác minh.';
    case AuthErrorCode.BotChallengeFailed:
      return 'Không xác minh được bạn là người thật. Vui lòng thực hiện lại bước kiểm tra bảo mật.';
    case AuthErrorCode.BotProtectionUnavailable:
      return 'Dịch vụ kiểm tra bảo mật đang tạm thời không khả dụng. Vui lòng thử lại sau ít phút.';
    case AuthErrorCode.DisposableEmail:
      return 'Không chấp nhận địa chỉ email dùng một lần. Hãy dùng email cá nhân hoặc công việc.';
    case AuthErrorCode.EmailDomainUndeliverable:
      return 'Tên miền email này không nhận được thư. Hãy kiểm tra lại địa chỉ email.';
    case AuthErrorCode.VerificationTokenInvalid:
      return 'Liên kết xác minh không hợp lệ hoặc đã được sử dụng.';
    case AuthErrorCode.VerificationTokenExpired:
      return 'Liên kết xác minh đã hết hạn. Hãy gửi lại email xác minh.';
    case AuthErrorCode.ResetTokenInvalid:
      return 'Liên kết đặt lại mật khẩu không hợp lệ hoặc đã được sử dụng. Hãy yêu cầu liên kết mới.';
    case AuthErrorCode.ResetTokenExpired:
      return 'Liên kết đặt lại mật khẩu đã hết hạn. Hãy yêu cầu liên kết mới.';
    case AuthErrorCode.DatabaseBusy:
      return problem.retryAfterSeconds
        ? `Máy chủ đang bận. Vui lòng thử lại sau ${problem.retryAfterSeconds} giây.`
        : 'Máy chủ đang bận. Vui lòng thử lại sau.';
    case AuthErrorCode.RateLimitExceeded: {
      const seconds = problem.retryAfterSeconds;
      return seconds ? `Bạn thử quá nhiều lần. Vui lòng đợi ${seconds} giây rồi thử lại.` : 'Bạn thử quá nhiều lần. Vui lòng đợi một lát rồi thử lại.';
    }
    case AuthErrorCode.AuthenticationRequired:
      return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    case AuthErrorCode.OAuthStateInvalid:
      return 'Phiên đăng nhập GitHub không hợp lệ hoặc đã hết hạn. Vui lòng thử lại.';
    case AuthErrorCode.OAuthCancelled:
      return 'Bạn đã huỷ đăng nhập GitHub. Hãy thử lại nếu muốn tiếp tục.';
    case AuthErrorCode.OAuthProviderUnavailable:
      return 'Không kết nối được GitHub lúc này. Vui lòng thử lại sau ít phút.';
    case AuthErrorCode.OAuthHandoffInvalid:
      return 'Phiên đăng nhập GitHub đã hết hạn hoặc đã được sử dụng. Vui lòng đăng nhập lại.';
    case AuthErrorCode.GitHubEmailUnverified:
      return 'GitHub chưa có email nào được xác minh. Hãy xác minh email trên GitHub rồi thử lại.';
    case AuthErrorCode.EmailDomainRejected:
      return 'Tên miền email GitHub của bạn không được chấp nhận. Hãy dùng email cá nhân hoặc công việc.';
    case AuthErrorCode.GitHubAccountLinkRequired:
      return 'Email GitHub này đã có tài khoản DevFlow. Hãy đăng nhập bằng mật khẩu, rồi liên kết GitHub trong trang Tài khoản.';
    case AuthErrorCode.GitHubIdentityInUse:
      return 'Tài khoản GitHub này đã được liên kết với một tài khoản DevFlow khác.';
    case AuthErrorCode.GitHubAlreadyLinked:
      return 'Tài khoản của bạn đã liên kết với GitHub.';
    case AuthErrorCode.GitHubNotLinked:
      return 'Tài khoản của bạn chưa liên kết với GitHub.';
    case AuthErrorCode.LastSignInMethod:
      return 'Đây là cách đăng nhập duy nhất của bạn nên không thể huỷ liên kết. Hãy đặt mật khẩu trước.';
    case AuthErrorCode.ReauthenticationFailed:
      return 'Xác nhận danh tính không thành công hoặc đã hết hạn. Vui lòng thử lại.';
    case AuthErrorCode.PasswordReauthRequired:
      return 'Tài khoản của bạn đã có mật khẩu. Hãy tải lại trang và xác nhận bằng mật khẩu.';
    case AuthErrorCode.MfaChallengeInvalid:
      return 'Yêu cầu xác minh hai bước không còn hiệu lực. Vui lòng đăng nhập lại.';
    case AuthErrorCode.MfaUnavailable:
      return 'Dịch vụ xác minh hai bước đang tạm thời không khả dụng. Vui lòng thử lại sau.';
    case AuthErrorCode.InvalidCredentials:
      return 'Email hoặc mật khẩu không đúng.';
    case AuthErrorCode.InvalidToken:
      return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    case AuthErrorCode.AccessDenied:
      return 'Bạn không có quyền thực hiện thao tác này.';
    case AuthErrorCode.InvalidParameter:
    case AuthErrorCode.MalformedRequest:
      return 'Dữ liệu gửi lên không hợp lệ. Vui lòng thử lại.';
    case AuthErrorCode.WorkspaceNotFound:
    case AuthErrorCode.WorkspaceMemberNotFound:
    case AuthErrorCode.AccessTokenNotFound:
    case AuthErrorCode.InvitationNotFound:
    case AuthErrorCode.UserNotFound:
      return 'Không tìm thấy dữ liệu được yêu cầu.';
    case AuthErrorCode.InternalError:
      return 'Máy chủ đang gặp sự cố. Vui lòng thử lại sau.';
  }
  if (reason.status === 0) return reason.message;
  if (reason.status === 400 && problem?.errors) return 'Vui lòng kiểm tra lại các trường được đánh dấu.';
  if (reason.status >= 500) return 'Máy chủ đang gặp sự cố. Vui lòng thử lại sau.';
  return fallback;
}

/** Safe status- and code-aware messages for workspace administration, not account registration. */
export function workspaceManagementErrorMessage(reason: unknown, fallback = FALLBACK): string {
  if (!(reason instanceof ApiError)) return fallback;
  const code = reason.problem?.code;
  if (code === AuthErrorCode.RateLimitExceeded || reason.status === 429) {
    return 'Bạn thực hiện quá nhiều thao tác. Vui lòng đợi rồi thử lại.';
  }
  if (reason.status === 0) return 'Không kết nối được máy chủ. Dữ liệu hiện tại vẫn được giữ; vui lòng thử lại.';
  if (reason.status === 401) return authErrorMessage(reason, fallback);
  if (reason.status === 403 || code === 'WORKSPACE_PERMISSION_DENIED') {
    return 'Bạn không còn quyền thực hiện thao tác này. Hãy tải lại quyền thành viên.';
  }
  if (reason.status === 404) return 'Workspace hoặc mục cần quản lý không còn tồn tại.';
  if (reason.status === 409) {
    switch (code) {
      case 'INVITATION_ALREADY_PENDING':
        return 'Địa chỉ email này đã có lời mời đang chờ.';
      case 'INVITATION_LIMIT_REACHED':
        return 'Workspace đã đạt giới hạn lời mời đang chờ. Hãy thu hồi hoặc chờ một lời mời hết hạn rồi thử lại.';
      case 'WORKSPACE_OWNER_ROLE_IMMUTABLE':
        return 'Không thể đổi vai trò owner. Hãy chuyển quyền sở hữu trước.';
      case 'WORKSPACE_OWNER_REMOVAL_FORBIDDEN':
        return 'Không thể xoá owner khỏi workspace.';
      default:
        return 'Dữ liệu workspace vừa thay đổi. Hãy tải lại rồi thử lại.';
    }
  }
  if (reason.status === 400 && reason.problem?.errors) return 'Vui lòng kiểm tra lại thông tin đã nhập.';
  if (reason.status >= 500) return 'Máy chủ đang gặp sự cố. Dữ liệu hiện tại vẫn được giữ; vui lòng thử lại sau.';
  return fallback;
}

/** Safe status- and code-aware messages for PAT lifecycle operations. */
export function personalAccessTokenErrorMessage(reason: unknown, fallback = FALLBACK): string {
  if (!(reason instanceof ApiError)) return fallback;
  if (reason.problem?.code === AuthErrorCode.RateLimitExceeded || reason.status === 429) {
    return 'Bạn thực hiện quá nhiều thao tác token. Vui lòng đợi rồi thử lại.';
  }
  if (reason.status === 0) return 'Không kết nối được máy chủ. Hãy thử lại; token mới chỉ hiện sau phản hồi thành công.';
  if (reason.status === 401) return authErrorMessage(reason, fallback);
  if (reason.status === 403) return 'Phiên này không được phép quản lý personal access token.';
  if (reason.status === 404) return 'Token không còn tồn tại hoặc không thuộc tài khoản hiện tại.';
  if (reason.status === 409 && reason.problem?.code === 'TOKEN_LIMIT_REACHED') {
    return 'Đã đạt giới hạn token đang hoạt động. Hãy thu hồi token cũ rồi thử lại.';
  }
  if (reason.status === 409) return 'Trạng thái token vừa thay đổi. Hãy tải lại danh sách rồi thử lại.';
  if (reason.status === 400 && reason.problem?.errors) return 'Vui lòng kiểm tra tên và thời hạn token.';
  if (reason.status >= 500) return 'Máy chủ đang gặp sự cố. Danh sách token hiện tại được giữ nguyên.';
  return fallback;
}

/**
 * Message for an error code that arrives as `?error=<CODE>` after a redirect (no response to wrap).
 * Unknown codes get the generic message, so a crafted link cannot put arbitrary text on the page.
 */
export function errorCodeMessage(code: string, fallback = FALLBACK): string {
  return authErrorMessage(new ApiError('', 400, { status: 400, code }), fallback);
}
