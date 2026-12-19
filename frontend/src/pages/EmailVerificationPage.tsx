import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { verifyEmail } from '../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { removeTokenFromAddressBar } from '../auth/urlToken';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, SecondaryButton, linkClass, primaryLinkClass } from '../components/auth/FormControls';
import { ResendVerification } from '../components/auth/ResendVerification';
import { LoadingSpinner } from '../components/common/UiPrimitives';
import { useCountdown } from '../hooks/useCountdown';
import { validateNewPassword } from '../auth/validation';
import { ApiError } from '../types/board';

type Outcome =
  | { kind: 'setup' }
  | { kind: 'verifying' }
  | { kind: 'verified' }
  | { kind: 'expired' }
  | { kind: 'invalid' }
  | { kind: 'retryable'; message: string };

function outcomeOf(reason: unknown): Outcome {
  const code = problemCode(reason);
  const status = reason instanceof ApiError ? reason.status : 0;
  if (code === AuthErrorCode.VerificationTokenExpired || status === 410) return { kind: 'expired' };
  if (code === AuthErrorCode.VerificationTokenInvalid || status === 400) return { kind: 'invalid' };
  return { kind: 'retryable', message: authErrorMessage(reason, 'Chưa xác minh được email. Vui lòng thử lại.') };
}

const titles: Record<Outcome['kind'], string> = {
  setup: 'Đặt mật khẩu để xác minh email',
  verifying: 'Đang xác minh email',
  verified: 'Email đã được xác minh',
  expired: 'Liên kết đã hết hạn',
  invalid: 'Liên kết không hợp lệ',
  retryable: 'Chưa xác minh được',
};

export default function EmailVerificationPage() {
  const { user } = useAuth();
  // Read once, then keep only in memory: the token is a one-time credential.
  const [token] = useState(() => new URLSearchParams(window.location.search).get('token')?.trim() || null);
  const [outcome, setOutcome] = useState<Outcome>(() => token ? { kind: 'setup' } : { kind: 'invalid' });
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const controller = useRef<AbortController | null>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const wait = useCountdown();
  const startWait = wait.start;

  useEffect(() => {
    // Remove the token from the address bar and history so it is not bookmarked, shared or leaked by Referer.
    removeTokenFromAddressBar();
    return () => controller.current?.abort();
  }, []);

  async function submit() {
    if (!token || controller.current) return;
    const validation = validateNewPassword(password);
    if (validation) {
      setError(validation);
      return;
    }
    const request = new AbortController();
    controller.current = request;
    setOutcome({ kind: 'verifying' });
    try {
      await verifyEmail(token, password, request.signal);
      if (!request.signal.aborted) setOutcome({ kind: 'verified' });
    } catch (reason) {
      if (request.signal.aborted) return;
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) startWait(retryAfterSeconds(reason) ?? 30);
      setOutcome(outcomeOf(reason));
    } finally {
      controller.current = null;
      setPassword('');
    }
  }

  useEffect(() => {
    if (outcome.kind !== 'verifying') headingRef.current?.focus();
  }, [outcome.kind]);

  const loginLink = user
    ? <Link className={primaryLinkClass} to="/workspaces">Mở DevFlow</Link>
    : <Link className={primaryLinkClass} to="/login">Đăng nhập</Link>;

  return (
    <AuthLayout
      headingRef={headingRef}
      title={titles[outcome.kind]}
      footer={outcome.kind === 'verified' ? undefined : (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span>Đã xác minh trước đó?</span>
          <Link className={linkClass} to="/login">Đăng nhập</Link>
        </div>
      )}
    >
      {outcome.kind === 'setup' && (
        <form className="space-y-4" onSubmit={event => { event.preventDefault(); void submit(); }}>
          <label className="block text-sm">
            Mật khẩu đăng nhập mới
            <input required type="password" autoComplete="new-password" value={password}
              onChange={event => { setPassword(event.target.value); setError(''); }}
              className="mt-2 w-full rounded-xl border border-slate-300 px-3 py-2 dark:border-slate-700" />
          </label>
          <p className="text-sm">Mật khẩu này sẽ thay thế mật khẩu đã nhập khi đăng ký. Dùng ít nhất 8 ký tự, gồm chữ hoa, chữ thường và số.</p>
          {error && <FormAlert tone="error">{error}</FormAlert>}
          <button type="submit" className={primaryLinkClass}>Xác minh và đặt mật khẩu</button>
        </form>
      )}

      {outcome.kind === 'verifying' && (
        <div className="flex items-center gap-3 rounded-xl border border-slate-200/80 bg-slate-50/75 px-4 py-4 text-sm text-slate-700 dark:border-slate-800 dark:bg-slate-950/60 dark:text-slate-300" role="status">
          <LoadingSpinner className="size-5 shrink-0 text-indigo-600 dark:text-indigo-400" />
          <span>Đang kiểm tra liên kết xác minh…</span>
        </div>
      )}

      {outcome.kind === 'verified' && (
        <div className="space-y-4">
          <FormAlert tone="success">Tài khoản đã được kích hoạt. Bạn có thể đăng nhập ngay bây giờ.</FormAlert>
          {loginLink}
        </div>
      )}

      {outcome.kind === 'expired' && (
        <div className="space-y-4">
          <FormAlert tone="warning">Liên kết xác minh đã hết hạn. Nhập email đăng ký để nhận liên kết mới.</FormAlert>
          <ResendVerification />
        </div>
      )}

      {outcome.kind === 'invalid' && (
        <div className="space-y-4">
          <FormAlert tone="error">
            Liên kết xác minh không hợp lệ hoặc đã được sử dụng. Hãy mở đúng liên kết mới nhất trong email, hoặc gửi lại email xác minh.
          </FormAlert>
          <ResendVerification />
        </div>
      )}

      {outcome.kind === 'retryable' && (
        <div className="space-y-4">
          <FormAlert tone="error">{outcome.message}</FormAlert>
          <SecondaryButton className="w-full" disabled={wait.active} onClick={() => setOutcome({ kind: 'setup' })}>
            {wait.active ? `Thử lại sau ${wait.remaining} giây` : 'Thử lại'}
          </SecondaryButton>
        </div>
      )}
    </AuthLayout>
  );
}
