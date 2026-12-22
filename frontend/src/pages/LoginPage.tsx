import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import type { MfaChallenge } from '../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { RecoveryCodes } from '../components/account/RecoveryCodes';
import { useAccountSecurity, useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { returnToFromSearch } from '../auth/returnTo';
import { emailFromState, loginNoticeFromState } from '../auth/routerState';
import { EMAIL_MAX_LENGTH, validateLogin, type FieldErrors } from '../auth/validation';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, PasswordField, SubmitButton, TextField, linkClass } from '../components/auth/FormControls';
import { GitHubSignIn } from '../components/auth/GitHubSignIn';
import { MfaChallengeForm } from '../components/auth/MfaChallengeForm';
import { TurnstileField } from '../components/auth/TurnstileField';
import { useTurnstile } from '../hooks/useTurnstile';
import { ResendVerification } from '../components/auth/ResendVerification';
import { LockIcon } from '../components/common/Icons';
import { useCountdown } from '../hooks/useCountdown';
import { usePageLifecycle } from '../hooks/usePageLifecycle';
import { useUrlErrorMessage } from '../hooks/useUrlErrorCode';
import { ApiError } from '../types/board';

type LoginField = 'email' | 'password';

export default function LoginPage() {
  const { mfaEnrollmentResult, dismissMfaEnrollment } = useAccountSecurity();
  const [challenge, setChallenge] = useState<MfaChallenge | null>(null);
  const [restartMessage, setRestartMessage] = useState<string>();
  const restart = useCallback((message?: string) => {
    setChallenge(null);
    setRestartMessage(message);
  }, []);
  usePageLifecycle(() => {
    setChallenge(null);
  });

  if (mfaEnrollmentResult && mfaEnrollmentResult !== 'responseLost') {
    return (
      <AuthLayout title="Đã bật xác minh hai bước">
        <RecoveryCodes codes={mfaEnrollmentResult.recoveryCodes} onDone={dismissMfaEnrollment} />
      </AuthLayout>
    );
  }
  if (challenge) return <MfaChallengeForm challenge={challenge} onRestart={restart} />;
  return (
    <PasswordLoginForm
      onChallenge={setChallenge}
      restartMessage={restartMessage}
      enrollmentInterrupted={mfaEnrollmentResult === 'responseLost'}
    />
  );
}

function PasswordLoginForm({ onChallenge, restartMessage, enrollmentInterrupted }: {
  onChallenge: (challenge: MfaChallenge) => void;
  restartMessage?: string;
  enrollmentInterrupted: boolean;
}) {
  const { signIn, sessionEnd } = useAuth();
  const location = useLocation();
  // Handed over through router state ("check your inbox", forgot password); never storage or the URL.
  const [email, setEmail] = useState(() => emailFromState(location.state));
  const [notice] = useState(() => loginNoticeFromState(location.state));
  const [password, setPassword] = useState('');
  const [submitted, setSubmitted] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(restartMessage ?? null);
  const [unverifiedEmail, setUnverifiedEmail] = useState<string | null>(null);
  const wait = useCountdown();
  const turnstile = useTurnstile('login');
  const request = useRef<AbortController | null>(null);
  useEffect(() => () => request.current?.abort(), []);
  usePageLifecycle(() => {
    request.current?.abort();
    request.current = null;
    setPassword('');
    setSubmitted(false);
    setBusy(false);
    turnstile.reset();
  });
  const urlError = useUrlErrorMessage();
  const inputs = useRef<Partial<Record<LoginField, HTMLInputElement | null>>>({});

  const clientErrors: FieldErrors<LoginField> = submitted ? validateLogin({ email, password }) : {};

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (request.current || wait.active) return;
    setSubmitted(true);
    const errors = validateLogin({ email, password });
    const firstInvalid = (['email', 'password'] as const).find((field) => errors[field]);
    if (firstInvalid) {
      inputs.current[firstInvalid]?.focus();
      return;
    }
    if (!turnstile.satisfied) {
      setError(turnstile.status === 'misconfigured'
        ? 'Không thể tải bước kiểm tra bảo mật. Vui lòng thử lại sau.'
        : 'Vui lòng hoàn tất bước kiểm tra bảo mật.');
      return;
    }
    const abort = new AbortController();
    request.current = abort;
    setBusy(true);
    setError(null);
    setUnverifiedEmail(null);
    try {
      const result = await signIn(email, password, turnstile.token, abort.signal);
      if (result && !abort.signal.aborted) {
        setPassword('');
        onChallenge(result);
      }
    } catch (reason) {
      if (abort.signal.aborted) return;
      const code = problemCode(reason);
      if (code === AuthErrorCode.EmailNotVerified) {
        setUnverifiedEmail(email.trim().toLowerCase());
      } else {
        if (code === AuthErrorCode.RateLimitExceeded || code === AuthErrorCode.DatabaseBusy) wait.start(retryAfterSeconds(reason) ?? 30);
        setError(reason instanceof ApiError && reason.status === 401 && !code
          ? 'Email hoặc mật khẩu không đúng.'
          : authErrorMessage(reason, 'Đăng nhập thất bại. Vui lòng thử lại.'));
      }
    } finally {
      if (!abort.signal.aborted) {
        request.current = null;
        setBusy(false);
        turnstile.reset();
      }
    }
  }

  return (
    <AuthLayout
      illustrated
      title="Đăng nhập"
      description={<>Chưa có tài khoản? <Link className={linkClass} to="/register">Tạo tài khoản mới</Link></>}
    >
      {notice === 'passwordReset' && (
        <FormAlert tone="success" className="mb-5">
          Mật khẩu đã được đặt lại. Mọi phiên đăng nhập cũ đã bị đăng xuất; hãy đăng nhập bằng mật khẩu mới.
        </FormAlert>
      )}
      {enrollmentInterrupted && (
        <FormAlert tone="warning" className="mb-5">
          Chưa nhận được kết quả thiết lập. Nếu đã bật xác minh hai bước, hãy đăng nhập bằng ứng dụng xác thực rồi tạo bộ mã khôi phục mới trong trang Tài khoản.
        </FormAlert>
      )}
      {sessionEnd === 'accountDeleted' && (
        <FormAlert tone="success" className="mb-5">
          Tài khoản của bạn đã được xoá vĩnh viễn. Mọi phiên đăng nhập đã bị đăng xuất. Cảm ơn bạn đã dùng DevFlow.
        </FormAlert>
      )}
      {sessionEnd === 'expired' && notice !== 'passwordReset' && (
        <FormAlert tone="warning" className="mb-5">
          Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại để tiếp tục công việc.
        </FormAlert>
      )}

      {sessionEnd === 'githubUnlinked' && (
        <FormAlert tone="info" className="mb-5">
          Đã huỷ liên kết GitHub. Mọi phiên đăng nhập cũ đã bị đăng xuất; hãy đăng nhập lại bằng mật khẩu.
        </FormAlert>
      )}
      {urlError && <FormAlert tone="error" className="mb-5">{urlError}</FormAlert>}

      <GitHubSignIn returnTo={returnToFromSearch(location.search)} />

      <form className="space-y-4" onSubmit={handleSubmit} noValidate>
        <TextField
          label="Email"
          type="email"
          placeholder="ban@congty.vn"
          inputMode="email"
          autoComplete="username"
          autoCapitalize="none"
          spellCheck={false}
          maxLength={EMAIL_MAX_LENGTH}
          value={email}
          inputRef={(element) => { inputs.current.email = element; }}
          error={clientErrors.email}
          onChange={(event) => setEmail(event.target.value)}
          required
        />
        <PasswordField
          label="Mật khẩu"
          placeholder="Nhập mật khẩu của bạn"
          autoComplete="current-password"
          value={password}
          inputRef={(element) => { inputs.current.password = element; }}
          error={clientErrors.password}
          onChange={(event) => setPassword(event.target.value)}
          required
        />
        <div className="flex justify-end">
          <Link className={`${linkClass} text-sm`} to="/forgot-password" state={{ email: email.trim().toLowerCase() }}>
            Quên mật khẩu?
          </Link>
        </div>

        <TurnstileField turnstile={turnstile} />
        {error && <FormAlert tone="error">{error}</FormAlert>}

        <SubmitButton busy={busy} busyLabel="Đang đăng nhập…" disabled={wait.active}>
          {wait.active ? `Thử lại sau ${wait.remaining} giây` : 'Đăng nhập'}
        </SubmitButton>
      </form>

      {unverifiedEmail && (
        <div className="mt-5 space-y-3 border-t border-slate-200/80 pt-5 dark:border-slate-800">
          <FormAlert tone="warning">
            Email <strong className="break-all font-semibold">{unverifiedEmail}</strong> chưa được xác minh. Hãy mở liên kết trong hộp thư, hoặc gửi lại email xác minh.
          </FormAlert>
          <ResendVerification key={unverifiedEmail} email={unverifiedEmail} />
        </div>
      )}

      <p className="mt-5 flex items-start gap-2 text-xs leading-5 text-[var(--df-ink-muted)]">
        <LockIcon className="mt-0.5 size-3.5 shrink-0" />
        <span>Phiên đăng nhập được lưu trong tab hiện tại và tự động xóa khi đăng xuất.</span>
      </p>
    </AuthLayout>
  );
}
