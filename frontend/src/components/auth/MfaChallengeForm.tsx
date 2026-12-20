import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react';
import { verifyMfaChallenge, type MfaChallenge, type MfaFactor } from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import { AuthLayout } from './AuthLayout';
import { SubmitButton, TextField, linkClass } from './FormControls';

const EXPIRED = 'Yêu cầu xác minh đã hết hạn hoặc đã được sử dụng. Vui lòng đăng nhập lại.';

export function MfaChallengeForm({ challenge, onComplete, onRestart }: {
  challenge: MfaChallenge;
  onComplete?: () => void;
  onRestart: (message?: string) => void;
}) {
  const { completeOAuthLogin } = useAuth();
  const [factor, setFactor] = useState<MfaFactor>('TOTP');
  const [code, setCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const request = useRef<AbortController | null>(null);
  const input = useRef<HTMLInputElement>(null);
  const wait = useCountdown();
  const { deadline } = challenge;
  const recovery = factor === 'RECOVERY_CODE';

  useLayoutEffect(() => () => request.current?.abort(), []);
  useEffect(() => {
    const timeout = window.setTimeout(() => {
      if (!request.current) onRestart(EXPIRED);
    }, Math.max(0, deadline - performance.now()));
    return () => window.clearTimeout(timeout);
  }, [deadline, onRestart]);
  useEffect(() => { input.current?.focus(); }, [factor]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (request.current || wait.active) return;
    if (performance.now() >= deadline) {
      onRestart(EXPIRED);
      return;
    }
    const submittedCode = code.trim();
    if (recovery ? !submittedCode : !/^\d{6}$/.test(submittedCode)) {
      setError(recovery ? 'Vui lòng nhập mã khôi phục.' : 'Vui lòng nhập mã gồm 6 chữ số.');
      input.current?.focus();
      return;
    }
    const abort = new AbortController();
    request.current = abort;
    setBusy(true);
    setCode('');
    setError(null);
    try {
      const session = await verifyMfaChallenge(challenge.challenge, factor, submittedCode, abort.signal);
      if (abort.signal.aborted) return;
      completeOAuthLogin(session);
      onComplete?.();
    } catch (reason) {
      if (abort.signal.aborted) return;
      const kind = problemCode(reason);
      const status = reason instanceof ApiError ? reason.status : 0;
      if (kind === AuthErrorCode.MfaChallengeInvalid || performance.now() >= deadline) {
        onRestart(EXPIRED);
      } else if (kind === AuthErrorCode.InvalidMfaCode) {
        setError('Mã không đúng hoặc đã được sử dụng. Hãy nhập mã mới.');
        input.current?.focus();
      } else if ((status === 503 && kind === AuthErrorCode.DatabaseBusy)
        || (status === 429 && kind === AuthErrorCode.RateLimitExceeded)) {
        wait.start(retryAfterSeconds(reason) ?? 30);
        setError(authErrorMessage(reason));
      } else if (kind === AuthErrorCode.MfaUnavailable) {
        setError(authErrorMessage(reason));
      } else if (status < 300 || status === 401 || status >= 500) {
        onRestart('Không xác định được kết quả xác minh. Vui lòng đăng nhập lại.');
      } else {
        setError('Không thể xác minh mã. Vui lòng thử lại.');
      }
    } finally {
      if (!abort.signal.aborted) {
        request.current = null;
        setBusy(false);
      }
    }
  }

  return (
    <AuthLayout title="Xác minh hai bước">
      <form className="space-y-4" onSubmit={submit} noValidate>
        <TextField
          label={recovery ? 'Mã khôi phục' : 'Mã từ ứng dụng xác thực'}
          inputRef={(element) => { input.current = element; }}
          autoComplete={recovery ? 'off' : 'one-time-code'}
          autoCapitalize="none"
          inputMode={recovery ? 'text' : 'numeric'}
          spellCheck={false}
          maxLength={recovery ? 32 : 6}
          value={code}
          onChange={(event) => { setCode(event.target.value); setError(null); }}
          error={error ?? undefined}
          readOnly={busy}
          required
        />
        <SubmitButton busy={busy} busyLabel="Đang xác minh…" disabled={wait.active}>
          {wait.active ? `Thử lại sau ${wait.remaining} giây` : 'Xác minh'}
        </SubmitButton>
        <button type="button" className={linkClass} disabled={busy} onClick={() => {
          setFactor(recovery ? 'TOTP' : 'RECOVERY_CODE');
          setCode('');
          setError(null);
        }}>
          {recovery ? 'Dùng mã từ ứng dụng xác thực' : 'Dùng mã khôi phục'}
        </button>
        <button type="button" className={`${linkClass} block`} onClick={() => {
          request.current?.abort();
          onRestart();
        }}>
          Quay lại đăng nhập
        </button>
      </form>
    </AuthLayout>
  );
}
