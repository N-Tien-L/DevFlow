import { useEffect, useLayoutEffect, useRef, useState, type FormEvent } from 'react';
import { verifyMfaChallenge, type MfaChallenge, type MfaFactor } from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import { KeyIcon, ShieldCheckIcon } from '../common/Icons';
import { AuthLayout } from './AuthLayout';
import { SubmitButton, TextField, linkClass } from './FormControls';
import { translate } from '../../i18n/translate';
import { useI18n } from '../../i18n/I18nProvider';
import { useMessage, type Message } from '../../i18n/useMessage';

export function MfaChallengeForm({ challenge, onComplete, onRestart }: {
  challenge: MfaChallenge;
  onComplete?: () => void;
  onRestart: (message?: Message) => void;
}) {
  const { t } = useI18n();
  const { completeOAuthLogin } = useAuth();
  const [factor, setFactor] = useState<MfaFactor>('TOTP');
  const [code, setCode] = useState('');
  const [error, setError] = useMessage();
  const [busy, setBusy] = useState(false);
  const request = useRef<AbortController | null>(null);
  const input = useRef<HTMLInputElement>(null);
  const wait = useCountdown();
  const { deadline } = challenge;
  const recovery = factor === 'RECOVERY_CODE';

  useLayoutEffect(() => () => request.current?.abort(), []);
  useEffect(() => {
    const timeout = window.setTimeout(() => {
      if (!request.current) onRestart(() => translate('mfaChallenge.expired'));
    }, Math.max(0, deadline - performance.now()));
    return () => window.clearTimeout(timeout);
  }, [deadline, onRestart]);
  useEffect(() => { input.current?.focus(); }, [factor]);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (request.current || wait.active) return;
    if (performance.now() >= deadline) {
      onRestart(() => translate('mfaChallenge.expired'));
      return;
    }
    const submittedCode = code.trim();
    if (recovery ? !submittedCode : !/^\d{6}$/.test(submittedCode)) {
      setError(() => translate(recovery ? 'mfaChallenge.needRecovery' : 'mfaChallenge.needCode'));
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
        onRestart(() => translate('mfaChallenge.expired'));
      } else if (kind === AuthErrorCode.InvalidMfaCode) {
        setError(() => translate('mfaChallenge.wrongCode'));
        input.current?.focus();
      } else if ((status === 503 && kind === AuthErrorCode.DatabaseBusy)
        || (status === 429 && kind === AuthErrorCode.RateLimitExceeded)) {
        wait.start(retryAfterSeconds(reason) ?? 30);
        setError(() => authErrorMessage(reason));
      } else if (kind === AuthErrorCode.MfaUnavailable) {
        setError(() => authErrorMessage(reason));
      } else if (status < 300 || status === 401 || status >= 500) {
        onRestart(() => translate('mfaChallenge.unknownResult'));
      } else {
        setError(() => translate('mfaChallenge.failed'));
      }
    } finally {
      if (!abort.signal.aborted) {
        request.current = null;
        setBusy(false);
      }
    }
  }

  return (
    <AuthLayout
      icon={recovery ? <KeyIcon /> : <ShieldCheckIcon />}
      title={t('mfaChallenge.title')}
      description={recovery ? t('mfaChallenge.recoveryIntro') : t('mfaChallenge.appIntro')}
      footer={(
        <button type="button" className={linkClass} onClick={() => {
          request.current?.abort();
          onRestart();
        }}>
          {t('mfaChallenge.back')}
        </button>
      )}
    >
      <form className="space-y-4" onSubmit={submit} noValidate>
        <TextField
          label={recovery ? t('mfaChallenge.recoveryLabel') : t('mfaChallenge.appLabel')}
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
        <SubmitButton busy={busy} busyLabel={t('mfaChallenge.verifying')} disabled={wait.active}>
          {wait.active ? t('mfaChallenge.retryIn', { remaining: wait.remaining }) : t('mfaChallenge.verify')}
        </SubmitButton>
        <button type="button" className={linkClass} disabled={busy} onClick={() => {
          setFactor(recovery ? 'TOTP' : 'RECOVERY_CODE');
          setCode('');
          setError(null);
        }}>
          {recovery ? t('mfaChallenge.useApp') : t('mfaChallenge.useRecovery')}
        </button>
      </form>
    </AuthLayout>
  );
}
