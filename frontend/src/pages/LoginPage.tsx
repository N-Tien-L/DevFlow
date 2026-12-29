import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import type { MfaChallenge } from '../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { RecoveryCodes } from '../components/account/RecoveryCodes';
import { useAccountSecurity, useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { returnToFromSearch } from '../auth/returnTo';
import { useHandedEmail, loginNoticeFromState } from '../auth/routerState';
import { EMAIL_MAX_LENGTH, validateLogin, type FieldErrors } from '../auth/validation';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, PasswordField, SubmitButton, TextField, linkClass } from '../components/auth/FormControls';
import { GitHubSignIn } from '../components/auth/GitHubSignIn';
import { MfaChallengeForm } from '../components/auth/MfaChallengeForm';
import { TurnstileField } from '../components/auth/TurnstileField';
import { useTurnstile } from '../hooks/useTurnstile';
import { ResendVerification } from '../components/auth/ResendVerification';
import { ArrowRightIcon, KeyIcon, LockIcon, ShieldCheckIcon } from '../components/common/Icons';
import { useCountdown } from '../hooks/useCountdown';
import { usePageLifecycle } from '../hooks/usePageLifecycle';
import { useUrlErrorMessage } from '../hooks/useUrlErrorCode';
import { ApiError } from '../types/board';
import { useI18n } from '../i18n/I18nProvider';
import { translate } from '../i18n/translate';
import { useMessage, type Message } from '../i18n/useMessage';

type LoginField = 'email' | 'password';

export default function LoginPage() {
  const { t } = useI18n();
  const { mfaEnrollmentResult, dismissMfaEnrollment } = useAccountSecurity();
  const [challenge, setChallenge] = useState<MfaChallenge | null>(null);
  const [restartReason, setRestartReason] = useState<{ message?: Message }>({});
  const restart = useCallback((message?: Message) => {
    setChallenge(null);
    setRestartReason({ message });
  }, []);
  usePageLifecycle(() => {
    setChallenge(null);
  });

  if (mfaEnrollmentResult && mfaEnrollmentResult !== 'responseLost') {
    return (
      <AuthLayout icon={<ShieldCheckIcon />} title={t('login.mfaEnabled')}>
        <RecoveryCodes codes={mfaEnrollmentResult.recoveryCodes} onDone={dismissMfaEnrollment} />
      </AuthLayout>
    );
  }
  if (challenge) return <MfaChallengeForm challenge={challenge} onRestart={restart} />;
  return (
    <PasswordLoginForm
      onChallenge={setChallenge}
      restartMessage={restartReason.message}
      enrollmentInterrupted={mfaEnrollmentResult === 'responseLost'}
    />
  );
}

function PasswordLoginForm({ onChallenge, restartMessage, enrollmentInterrupted }: {
  onChallenge: (challenge: MfaChallenge) => void;
  restartMessage?: Message;
  enrollmentInterrupted: boolean;
}) {
  const { t } = useI18n();
  const { signIn, sessionEnd } = useAuth();
  const location = useLocation();
  // Handed over through router state ("check your inbox", forgot password); never storage or the URL.
  const handedEmail = useHandedEmail();
  const [email, setEmail] = useState(handedEmail);
  const [notice] = useState(() => loginNoticeFromState(location.state));
  const [password, setPassword] = useState('');
  const [submitted, setSubmitted] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useMessage(restartMessage);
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
        ? () => translate('login.botLoadFailed')
        : () => translate('login.completeCheck'));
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
          ? () => translate('login.badCredentials')
          : () => authErrorMessage(reason, translate('login.failed')));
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
      icon={<KeyIcon />}
      title={t('login.title')}
      description={t('login.subtitle')}
      footer={<>{t('login.noAccount')}{' '}<Link className={linkClass} to="/register">{t('invite.createAccount')}</Link></>}
    >
      {notice === 'passwordReset' && (
        <FormAlert tone="success" className="mb-5">
          {t('login.passwordReset')}
        </FormAlert>
      )}
      {enrollmentInterrupted && (
        <FormAlert tone="warning" className="mb-5">
          {t('login.setupUnknown')}
        </FormAlert>
      )}
      {sessionEnd === 'accountDeleted' && (
        <FormAlert tone="success" className="mb-5">
          {t('login.accountDeleted')}
        </FormAlert>
      )}
      {sessionEnd === 'expired' && notice !== 'passwordReset' && (
        <FormAlert tone="warning" className="mb-5">
          {t('login.sessionExpired')}
        </FormAlert>
      )}

      {sessionEnd === 'githubUnlinked' && (
        <FormAlert tone="info" className="mb-5">
          {t('login.githubUnlinked')}
        </FormAlert>
      )}
      {urlError && <FormAlert tone="error" className="mb-5">{urlError}</FormAlert>}

      <GitHubSignIn returnTo={returnToFromSearch(location.search)} />

      <form className="space-y-4" onSubmit={handleSubmit} noValidate>
        <TextField
          label={t('register.workEmail')}
          type="email"
          placeholder={t('auth.emailExample')}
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
          label={t('login.password')}
          aside={(
            <Link className={`${linkClass} text-sm`} to="/forgot-password" state={{ email: email.trim().toLowerCase() }}>
              {t('login.forgot')}
            </Link>
          )}
          placeholder={t('login.passwordPlaceholder')}
          autoComplete="current-password"
          value={password}
          inputRef={(element) => { inputs.current.password = element; }}
          error={clientErrors.password}
          onChange={(event) => setPassword(event.target.value)}
          required
        />
        <TurnstileField turnstile={turnstile} />
        {error && <FormAlert tone="error">{error}</FormAlert>}

        <SubmitButton busy={busy} busyLabel={t('login.signingIn')} disabled={wait.active}>
          {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : <>{t('verifyEmail.signIn')}<ArrowRightIcon className="size-4" /></>}
        </SubmitButton>
      </form>

      {unverifiedEmail && (
        <div className="mt-5 space-y-3 border-t border-[var(--df-border)] pt-5">
          <FormAlert tone="warning">
            Email <strong className="break-all font-semibold">{unverifiedEmail}</strong>{' '}{t('login.unverified')}
          </FormAlert>
          <ResendVerification key={unverifiedEmail} email={unverifiedEmail} />
        </div>
      )}

      <p className="mt-5 flex items-start gap-2 text-xs leading-5 text-[var(--df-ink-muted)]">
        <LockIcon className="mt-0.5 size-3.5 shrink-0" />
        <span>{t('login.tabNote')}</span>
      </p>
    </AuthLayout>
  );
}
