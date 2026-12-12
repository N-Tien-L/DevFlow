import { AuthErrorCode } from '../api/problemDetail';
import { ApiError } from '../types/board';

const FALLBACK = 'Đã có lỗi xảy ra. Vui lòng thử lại.';

/** User-facing Vietnamese copy for auth failures; the server's English `detail` is never shown for known codes. */
export function authErrorMessage(reason: unknown, fallback = FALLBACK): string {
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
  }
  if (reason.status === 0) return reason.message;
  if (reason.status === 409) return 'Email này đã được đăng ký. Hãy đăng nhập thay vì tạo tài khoản mới.';
  if (reason.status === 400 && problem?.errors) return 'Vui lòng kiểm tra lại các trường được đánh dấu.';
  if (reason.status >= 500) return 'Máy chủ đang gặp sự cố. Vui lòng thử lại sau.';
  return fallback;
}

/**
 * Message for an error code that arrives as `?error=<CODE>` after a redirect (no response to wrap).
 * Unknown codes get the generic message, so a crafted link cannot put arbitrary text on the page.
 */
export function errorCodeMessage(code: string, fallback = FALLBACK): string {
  return authErrorMessage(new ApiError('', 400, { status: 400, code }), fallback);
}
