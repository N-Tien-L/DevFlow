import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import {
  confirmMfaEnrollment, getMfaSettings, replaceMfaRecoveryCodes, startMfaEnrollment, startMfaGitHubEnrollment,
  type MfaEnrollment, type MfaSettings,
} from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { AuthMutationRetryRequired } from '../../auth/AuthMutationRetryRequired';
import { useAccountSecurity, useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { useCountdown } from '../../hooks/useCountdown';
import { usePageLifecycle } from '../../hooks/usePageLifecycle';
import type { SignInMethodsState } from '../../hooks/useSignInMethods';
import { ApiError } from '../../types/board';
import { FormAlert, PasswordField, SecondaryButton, SubmitButton, TextField } from '../auth/FormControls';
import { RecoveryCodes } from './RecoveryCodes';

type Action = 'setup' | 'github' | 'confirm' | 'replace' | 'status';

const SETUP_EXPIRED = 'Thiết lập đã hết hạn. Vui lòng bắt đầu lại.';
const CODE_LABEL = 'Mã từ ứng dụng xác thực';

function isRetryable(reason: unknown) {
  const kind = problemCode(reason);
  return reason instanceof ApiError && (
    (reason.status === 429 && kind === AuthErrorCode.RateLimitExceeded)
    || (reason.status === 503 && kind === AuthErrorCode.DatabaseBusy)
  );
}

export function MfaSettingsSection({ methods, githubReturn }: {
  methods: SignInMethodsState;
  githubReturn: boolean;
}) {
  const { request } = useAuth();
  const { finishMfaEnrollment, checkMfaEnrollment } = useAccountSecurity();
  const [settings, setSettings] = useState<MfaSettings | null>(null);
  const [enrollment, setEnrollment] = useState<MfaEnrollment | null>(null);
  const [codes, setCodes] = useState<readonly string[] | null>(null);
  const [password, setPassword] = useState('');
  const [code, setCode] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(true);
  const [githubProof, setGitHubProof] = useState(githubReturn);
  const [confirmationUnknown, setConfirmationUnknown] = useState(false);
  const operation = useRef<{ action: Action; abort: AbortController } | null>(null);
  const reloadOnRestore = useRef(false);
  const codeInput = useRef<HTMLInputElement>(null);
  const { active: coolingDown, remaining, start: startWait } = useCountdown();

  const reconcile = useCallback(async (isConfirmation: boolean, signal: AbortSignal) => {
    try {
      const current = await (isConfirmation ? checkMfaEnrollment(signal) : getMfaSettings(request, signal));
      if (signal.aborted) return;
      if (isConfirmation && current.enabled) {
        finishMfaEnrollment('responseLost');
        return;
      }
      setSettings(current);
      setConfirmationUnknown(false);
      if (isConfirmation) setError('Chưa bật xác minh hai bước. Vui lòng bắt đầu thiết lập lại.');
    } catch (reason) {
      if (signal.aborted) return;
      if (isConfirmation && reason instanceof ApiError && reason.status === 401) {
        finishMfaEnrollment('responseLost');
        return;
      }
      if (isRetryable(reason)) startWait(retryAfterSeconds(reason) ?? 30);
      setError(isConfirmation
        ? 'Chưa xác định được trạng thái thiết lập. Vui lòng kiểm tra lại trạng thái.'
        : authErrorMessage(reason, 'Không tải được cài đặt xác minh hai bước.'));
    }
  }, [checkMfaEnrollment, finishMfaEnrollment, request, startWait]);

  const readStatus = useCallback((isConfirmation: boolean) => {
    const abort = new AbortController();
    operation.current = { action: 'status', abort };
    void reconcile(isConfirmation, abort.signal).finally(() => {
      if (!abort.signal.aborted) {
        operation.current = null;
        setBusy(false);
      }
    });
  }, [reconcile]);

  useEffect(() => {
    readStatus(false);
    return () => operation.current?.abort.abort();
  }, [readStatus]);

  usePageLifecycle(() => {
    if (operation.current) {
      if (operation.current.action === 'confirm') setConfirmationUnknown(true);
      operation.current.abort.abort();
      operation.current = null;
      reloadOnRestore.current = true;
    }
    setEnrollment(null);
    setCodes(null);
    setPassword('');
    setCode('');
    setGitHubProof(false);
  }, () => {
    if (!reloadOnRestore.current) return;
    reloadOnRestore.current = false;
    setSettings(null);
    readStatus(confirmationUnknown);
  });

  useEffect(() => {
    if (!enrollment) return;
    codeInput.current?.focus();
    const timer = window.setTimeout(() => {
      if (operation.current) return;
      setEnrollment(null);
      setCode('');
      setError(SETUP_EXPIRED);
    }, Math.max(0, enrollment.deadline - performance.now()));
    return () => window.clearTimeout(timer);
  }, [enrollment]);

  async function run(action: Action) {
    if (busy || coolingDown || operation.current) return;
    if (action === 'confirm' && enrollment && performance.now() >= enrollment.deadline) {
      setEnrollment(null);
      setCode('');
      setError(SETUP_EXPIRED);
      return;
    }
    const submittedCode = code.trim();
    if ((action === 'confirm' || action === 'replace') && !/^\d{6}$/.test(submittedCode)) {
      setError('Vui lòng nhập mã gồm 6 chữ số.');
      codeInput.current?.focus();
      return;
    }
    const abort = new AbortController();
    operation.current = { action, abort };
    setBusy(true);
    setError(null);
    setCode('');
    setPassword('');

    try {
      switch (action) {
        case 'github': {
          const result = await startMfaGitHubEnrollment(request, abort.signal);
          if (!abort.signal.aborted) redirectToProvider(result.authorizationUrl);
          break;
        }
        case 'setup': {
          const result = await startMfaEnrollment(request, githubProof ? null : password, abort.signal);
          if (abort.signal.aborted) return;
          setGitHubProof(false);
          if (performance.now() >= result.deadline) setError(SETUP_EXPIRED);
          else setEnrollment(result);
          break;
        }
        case 'confirm': {
          if (!enrollment) return;
          const batch = await confirmMfaEnrollment(request, enrollment.enrollmentId, submittedCode, abort.signal);
          if (abort.signal.aborted) return;
          setEnrollment(null);
          finishMfaEnrollment(batch);
          break;
        }
        case 'replace': {
          const batch = await replaceMfaRecoveryCodes(request, submittedCode, abort.signal);
          if (abort.signal.aborted) return;
          setSettings({ enabled: true, unusedRecoveryCodes: batch.length });
          setCodes(batch);
          break;
        }
        case 'status':
          await reconcile(confirmationUnknown, abort.signal);
          break;
      }
    } catch (reason) {
      if (abort.signal.aborted) return;
      const kind = problemCode(reason);
      const retryable = isRetryable(reason);
      const renewed = reason instanceof AuthMutationRetryRequired;
      const unavailable = reason instanceof ApiError && reason.status === 503 && kind === AuthErrorCode.MfaUnavailable;
      const uncertain = reason instanceof ApiError && reason.uncertain && !retryable && !unavailable;
      if (action === 'setup' && githubProof && !retryable && !renewed && !unavailable) setGitHubProof(false);
      if (retryable) startWait(retryAfterSeconds(reason) ?? 30);

      if (action === 'confirm' && enrollment && performance.now() >= enrollment.deadline && !uncertain) {
        setEnrollment(null);
        setError(SETUP_EXPIRED);
      } else if (renewed) {
        if (action === 'confirm' || action === 'replace') setCode(submittedCode);
        if (action === 'setup' && !githubProof) setPassword(password);
        setError(authErrorMessage(reason));
      } else if (kind === AuthErrorCode.InvalidMfaCode) {
        setError('Mã không đúng hoặc đã được sử dụng. Hãy nhập mã mới.');
        codeInput.current?.focus();
      } else if (kind === AuthErrorCode.MfaEnrollmentInvalid) {
        setEnrollment(null);
        setError(SETUP_EXPIRED);
      } else if (kind === AuthErrorCode.MfaAlreadyEnabled) {
        setEnrollment(null);
        await reconcile(false, abort.signal);
      } else if (retryable || unavailable) {
        setError(authErrorMessage(reason));
      } else if (uncertain && (action === 'confirm' || action === 'replace')) {
        if (action === 'confirm') {
          setEnrollment(null);
          setConfirmationUnknown(true);
          await reconcile(true, abort.signal);
        } else {
          setSettings(null);
          setError('Chưa nhận được bộ mã mới. Hãy dùng mã xác thực mới để tạo lại bộ mã khôi phục.');
          await reconcile(false, abort.signal);
        }
      } else if (uncertain && action === 'setup') {
        setSettings(null);
        setError(githubProof
          ? 'Chưa xác định được kết quả thiết lập. Vui lòng xác nhận lại bằng GitHub.'
          : 'Chưa xác định được kết quả thiết lập. Vui lòng bắt đầu thiết lập lại.');
        await reconcile(false, abort.signal);
      } else if (kind === AuthErrorCode.InvalidCredentials) {
        setError('Mật khẩu không đúng.');
      } else {
        setError(authErrorMessage(reason, 'Không thể hoàn tất thao tác xác minh hai bước.'));
      }
    } finally {
      if (!abort.signal.aborted) {
        operation.current = null;
        setBusy(false);
      }
    }
  }

  function submit(action: Action) {
    return (event: FormEvent<HTMLFormElement>) => {
      event.preventDefault();
      void run(action);
    };
  }

  const hasPassword = methods.status === 'ready' && methods.methods.hasPassword;
  const githubOnly = methods.status === 'ready' && !hasPassword && Boolean(methods.methods.github);
  const blocked = busy || coolingDown;
  const totpField = (
    <TextField
      label={CODE_LABEL}
      inputRef={(element) => { codeInput.current = element; }}
      inputMode="numeric"
      autoComplete="one-time-code"
      maxLength={6}
      value={code}
      onChange={(event) => { setCode(event.target.value); setError(null); }}
      readOnly={busy}
      required
    />
  );

  return (
    <section aria-labelledby="account-mfa-heading" className="space-y-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <h2 id="account-mfa-heading" className="text-base font-bold text-[var(--df-ink)]">Xác minh hai bước</h2>
      {error && <FormAlert tone="error">{error}</FormAlert>}
      {coolingDown && <p role="status" className="text-sm">Thử lại sau {remaining} giây.</p>}
      {!settings || confirmationUnknown ? (
        busy
          ? <p role="status" className="text-sm">Đang kiểm tra trạng thái…</p>
          : <SecondaryButton disabled={blocked} onClick={() => void run('status')}>Kiểm tra lại trạng thái</SecondaryButton>
      ) : codes ? (
        <RecoveryCodes codes={codes} onDone={() => setCodes(null)} />
      ) : settings.enabled ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('replace')}>
          <p className="text-sm">Đã bật · Còn {settings.unusedRecoveryCodes} mã khôi phục.</p>
          <p className="text-sm text-[var(--df-ink-muted)]">Tạo bộ mới sẽ vô hiệu hóa toàn bộ mã khôi phục cũ.</p>
          {totpField}
          <SubmitButton busy={busy} busyLabel="Đang tạo mã…" disabled={blocked}>Tạo bộ mã khôi phục mới</SubmitButton>
        </form>
      ) : enrollment ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('confirm')}>
          <p className="text-sm">Quét mã QR bằng ứng dụng xác thực, hoặc nhập khóa thiết lập thủ công.</p>
          <QRCodeSVG value={enrollment.provisioningUri} title="Mã QR thiết lập ứng dụng xác thực" size={176} marginSize={4} role="img" />
          <p className="text-sm">Khóa thiết lập <code className="break-all select-all">{enrollment.manualKey}</code></p>
          <p className="text-sm text-[var(--df-ink-muted)]">Bạn sẽ cần đăng nhập lại sau khi lưu mã khôi phục.</p>
          {totpField}
          <SubmitButton busy={busy} busyLabel="Đang xác minh…" disabled={blocked}>Bật xác minh hai bước</SubmitButton>
          <SecondaryButton type="button" disabled={busy} onClick={() => {
            setEnrollment(null);
            setCode('');
            setError(null);
          }}>Hủy thiết lập</SecondaryButton>
        </form>
      ) : githubProof ? (
        <SecondaryButton disabled={blocked} onClick={() => void run('setup')}>Tiếp tục thiết lập sau khi xác nhận GitHub</SecondaryButton>
      ) : hasPassword ? (
        <form className="max-w-lg space-y-3" onSubmit={submit('setup')}>
          <p className="text-sm">Xác nhận mật khẩu để thiết lập ứng dụng xác thực.</p>
          <PasswordField
            label="Mật khẩu hiện tại"
            autoComplete="current-password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            readOnly={busy}
            required
          />
          <SubmitButton busy={busy} busyLabel="Đang chuẩn bị…" disabled={blocked}>Thiết lập xác minh hai bước</SubmitButton>
        </form>
      ) : githubOnly ? (
        <SecondaryButton disabled={blocked} onClick={() => void run('github')}>Xác nhận bằng GitHub</SecondaryButton>
      ) : (
        <p className="text-sm text-[var(--df-ink-muted)]">
          {methods.status === 'loading' ? 'Đang tải phương thức đăng nhập…' : 'Chưa tải được phương thức đăng nhập để bắt đầu thiết lập.'}
        </p>
      )}
    </section>
  );
}
