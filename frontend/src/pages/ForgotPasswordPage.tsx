import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { forgotPassword } from '../api/authApi';
import { authErrorMessage } from '../auth/authErrorMessage';
import { forgotPasswordFailure } from '../auth/passwordReset';
import { emailFromState } from '../auth/routerState';
import { EMAIL_MAX_LENGTH, validateForgotPassword } from '../auth/validation';
import { ArrowRightIcon, MailIcon } from '../components/common/Icons';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, SecondaryButton, SubmitButton, TextField, linkClass } from '../components/auth/FormControls';
import { TurnstileField } from '../components/auth/TurnstileField';
import { useCountdown } from '../hooks/useCountdown';
import { useTurnstile } from '../hooks/useTurnstile';
import { useI18n } from '../i18n/I18nProvider';
import { translate } from '../i18n/translate';
import { useMessage, type Message } from '../i18n/useMessage';

function ForgotPasswordForm({ initialEmail, onSent }: { initialEmail: string; onSent(email: string): void }) {
  const { t } = useI18n();
  const [email, setEmail] = useState(initialEmail);
  const [touched, setTouched] = useState(false);
  const [submitted, setSubmitted] = useState(false);
  const [serverEmailError, setServerEmailError] = useMessage();
  // `missing` hides itself once the widget produces a token; server rejections stay until the next submit.
  const [botMessage, setBotMessage] = useState<{ text: Message; missing?: boolean } | null>(null);
  const [error, setError] = useMessage();
  const [busy, setBusy] = useState(false);
  const wait = useCountdown();
  const turnstile = useTurnstile('forgot_password');
  const emailRef = useRef<HTMLInputElement>(null);

  const clientError = validateForgotPassword({ email }).email;
  const visibleError = serverEmailError ?? ((submitted || touched) ? clientError : undefined);

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || wait.active) return;
    setSubmitted(true);
    setError(null);
    setBotMessage(null);
    if (clientError) {
      emailRef.current?.focus();
      return;
    }
    if (!turnstile.satisfied) {
      setBotMessage(turnstile.status === 'misconfigured'
        ? { text: () => translate('forgot.noBotConfig') }
        : { text: () => translate('forgot.completeCheck'), missing: true });
      return;
    }
    setBusy(true);
    try {
      await forgotPassword(email, turnstile.token);
      onSent(email.trim().toLowerCase());
    } catch (reason) {
      const failure = forgotPasswordFailure(reason);
      switch (failure.kind) {
        case 'email':
          setServerEmailError(() => translate('forgot.emailFormat'));
          emailRef.current?.focus();
          break;
        case 'botChallenge':
          setBotMessage({ text: () => translate('forgot.botFailed') });
          break;
        case 'wait':
          wait.start(failure.retryAfterSeconds);
          setError(() => authErrorMessage(reason));
          break;
        case 'failed':
          setError(() => authErrorMessage(reason, translate('forgot.failed')));
          break;
      }
    } finally {
      setBusy(false);
      // Turnstile tokens are single-use: always request a fresh one after a submit.
      turnstile.reset();
    }
  }

  return (
    <form className="space-y-4" onSubmit={handleSubmit} noValidate>
      <TextField
        label={t('forgot.emailLabel')}
        type="email"
        placeholder={t('auth.emailExample')}
        inputMode="email"
        autoComplete="email"
        autoCapitalize="none"
        spellCheck={false}
        maxLength={EMAIL_MAX_LENGTH}
        value={email}
        inputRef={emailRef}
        error={visibleError}
        onBlur={() => setTouched(true)}
        onChange={(event) => {
          setEmail(event.target.value);
          setServerEmailError(null);
        }}
        required
      />

      <TurnstileField turnstile={turnstile} />
      {botMessage && !(botMessage.missing && turnstile.satisfied) && <FormAlert tone="error">{botMessage.text()}</FormAlert>}

      {error && <FormAlert tone="error">{error}</FormAlert>}

      <SubmitButton busy={busy} busyLabel={t('forgot.sending')} disabled={wait.active || turnstile.status === 'misconfigured'}>
        {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : <>{t('forgot.submit')}<ArrowRightIcon className="size-4" /></>}
      </SubmitButton>
    </form>
  );
}

export default function ForgotPasswordPage() {
  const { t } = useI18n();
  const location = useLocation();
  const [sentTo, setSentTo] = useState<string | null>(null);
  const [lastEmail, setLastEmail] = useState(() => emailFromState(location.state));
  const [formKey, setFormKey] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    headingRef.current?.focus();
  }, [sentTo]);

  const backToLogin = <Link className={linkClass} to="/login" state={{ email: sentTo ?? lastEmail }}>{t('forgot.back')}</Link>;

  if (sentTo) {
    return (
      <AuthLayout
        headingRef={headingRef}
        icon={<MailIcon />}
        title={t('forgot.checkInbox')}
        // Identical whether or not the address has an account: the page must not reveal which emails are registered.
        description={<>{t('forgot.sentStart')}{' '}<strong className="break-all font-semibold text-[var(--df-ink)]">{sentTo}</strong>{' '}{t('forgot.sentEnd')}</>}
        footer={backToLogin}
      >
        <div className="space-y-4">
          <FormAlert tone="info">
            {t('forgot.sentNote')}
          </FormAlert>
          <SecondaryButton className="w-full" onClick={() => { setSentTo(null); setFormKey((value) => value + 1); }}>
            {t('forgot.again')}
          </SecondaryButton>
        </div>
      </AuthLayout>
    );
  }

  return (
    <AuthLayout
      headingRef={headingRef}
      icon={<MailIcon />}
      title={t('forgot.title')}
      description={t('forgot.subtitle')}
      footer={(
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span>{t('forgot.remember')}</span>
          {backToLogin}
        </div>
      )}
    >
      <ForgotPasswordForm
        key={formKey}
        initialEmail={lastEmail}
        onSent={(email) => {
          setLastEmail(email);
          setSentTo(email);
        }}
      />
    </AuthLayout>
  );
}
