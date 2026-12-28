import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { register } from '../api/authApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { authErrorMessage } from '../auth/authErrorMessage';
import { returnToFromSearch } from '../auth/returnTo';
import {
  EMAIL_MAX_LENGTH,
  PASSWORD_MAX_LENGTH,
  validateRegistration,
  type RegisterField,
} from '../auth/validation';
import { ArrowRightIcon, MailIcon, UserPlusIcon } from '../components/common/Icons';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, PasswordField, SecondaryButton, SubmitButton, TextField, linkClass } from '../components/auth/FormControls';
import { GitHubSignIn } from '../components/auth/GitHubSignIn';
import { PasswordChecklist } from '../components/auth/PasswordChecklist';
import { ResendVerification } from '../components/auth/ResendVerification';
import { TurnstileField } from '../components/auth/TurnstileField';
import { useCountdown } from '../hooks/useCountdown';
import { useTurnstile } from '../hooks/useTurnstile';
import { useUrlErrorMessage } from '../hooks/useUrlErrorCode';
import type { RegisterResponse } from '../types/auth';
import { useI18n } from '../i18n/I18nProvider';
import { translate } from '../i18n/translate';
import type { Message } from '../i18n/useMessage';

type Values = Record<RegisterField, string>;

const FIELD_ORDER: RegisterField[] = ['email', 'password'];
const EMPTY: Values = { email: '', password: '' };

type ServerErrors = Partial<Record<RegisterField, Message>>;

interface FormFailure {
  message: Message;
}

function serverFieldErrors(reason: unknown, values: Values): ServerErrors {
  const code = problemCode(reason);
  const raw = fieldErrors(reason);
  const errors: ServerErrors = {};
  for (const field of FIELD_ORDER) {
    if (!raw[field]) continue;
    // Server messages are English; prefer our Vietnamese copy for the same rule.
    errors[field] = field === 'email' && (code === AuthErrorCode.DisposableEmail || code === AuthErrorCode.EmailDomainUndeliverable)
      ? () => authErrorMessage(reason)
      : () => validateRegistration(values)[field] ?? translate('register.invalidValue');
  }
  return errors;
}

function RegisterForm({ onRegistered }: { onRegistered(response: RegisterResponse): void }) {
  const { t } = useI18n();
  const [values, setValues] = useState<Values>(EMPTY);
  const [touched, setTouched] = useState<Partial<Record<RegisterField, boolean>>>({});
  const [submitted, setSubmitted] = useState(false);
  const [serverErrors, setServerErrors] = useState<ServerErrors>({});
  const [failure, setFailure] = useState<FormFailure | null>(null);
  // `missing` hides itself once the widget produces a token; server rejections stay until the next submit.
  const [botMessage, setBotMessage] = useState<{ text: Message; missing?: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  const wait = useCountdown();
  const turnstile = useTurnstile('register');
  const inputs = useRef<Partial<Record<RegisterField, HTMLInputElement | null>>>({});

  const clientErrors = validateRegistration(values);
  const visibleError = (field: RegisterField) => serverErrors[field]?.() ?? ((submitted || touched[field]) ? clientErrors[field] : undefined);

  function update(field: RegisterField, value: string) {
    setValues((current) => ({ ...current, [field]: value }));
    setServerErrors((current) => ({ ...current, [field]: undefined }));
  }

  function focusFirst(errors: Partial<Record<RegisterField, unknown>>) {
    const field = FIELD_ORDER.find((name) => errors[name]);
    if (field) inputs.current[field]?.focus();
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (busy || wait.active) return;
    setSubmitted(true);
    setFailure(null);
    setBotMessage(null);
    if (Object.keys(clientErrors).length > 0) {
      focusFirst(clientErrors);
      return;
    }
    if (!turnstile.satisfied) {
      setBotMessage(turnstile.status === 'misconfigured'
        ? { text: () => translate('register.noBotConfig') }
        : { text: () => translate('forgot.completeCheck'), missing: true });
      return;
    }
    setBusy(true);
    try {
      const response = await register({ ...values, turnstileToken: turnstile.token });
      onRegistered(response);
    } catch (reason) {
      const code = problemCode(reason);
      const fieldMessages = serverFieldErrors(reason, values);
      if (Object.keys(fieldMessages).length > 0) {
        setServerErrors(fieldMessages);
        focusFirst(fieldMessages);
      } else if (code === AuthErrorCode.BotChallengeFailed) {
        setBotMessage({ text: () => authErrorMessage(reason) });
      } else {
        if (code === AuthErrorCode.DatabaseBusy || code === AuthErrorCode.RateLimitExceeded || code === AuthErrorCode.BotProtectionUnavailable) {
          wait.start(retryAfterSeconds(reason) ?? 30);
        }
        setFailure({ message: () => authErrorMessage(reason, translate('register.failed')) });
      }
    } finally {
      setBusy(false);
      // Turnstile tokens are single-use: always request a fresh one after a submit.
      turnstile.reset();
    }
  }

  const bindRef = (field: RegisterField) => (element: HTMLInputElement | null) => { inputs.current[field] = element; };
  const blur = (field: RegisterField) => () => setTouched((current) => ({ ...current, [field]: true }));

  return (
    <form className="space-y-4" onSubmit={handleSubmit} noValidate>
      <TextField
        label={t('register.workEmail')}
        type="email"
        placeholder={t('register.emailExample')}
        inputMode="email"
        autoComplete="email"
        autoCapitalize="none"
        spellCheck={false}
        maxLength={EMAIL_MAX_LENGTH}
        value={values.email}
        inputRef={bindRef('email')}
        error={visibleError('email')}
        onBlur={blur('email')}
        onChange={(event) => update('email', event.target.value)}
        required
      />
      <PasswordField
        label={t('login.password')}
        placeholder={t('register.strongPassword')}
        autoComplete="new-password"
        maxLength={PASSWORD_MAX_LENGTH}
        value={values.password}
        inputRef={bindRef('password')}
        error={visibleError('password')}
        hint={<PasswordChecklist password={values.password} />}
        onBlur={blur('password')}
        onChange={(event) => update('password', event.target.value)}
        required
      />

      <TurnstileField turnstile={turnstile} />
      {botMessage && !(botMessage.missing && turnstile.satisfied) && <FormAlert tone="error">{botMessage.text()}</FormAlert>}

      {failure && (
        <FormAlert tone="error">{failure.message()}</FormAlert>
      )}

      <SubmitButton busy={busy} busyLabel={t('register.creating')} disabled={wait.active || turnstile.status === 'misconfigured'}>
        {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : <>{t('register.submit')}<ArrowRightIcon className="size-4" /></>}
      </SubmitButton>
    </form>
  );
}

export default function RegisterPage() {
  const { t } = useI18n();
  const [registered, setRegistered] = useState<RegisterResponse | null>(null);
  const [formKey, setFormKey] = useState(0);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const location = useLocation();
  const urlError = useUrlErrorMessage();

  useEffect(() => {
    headingRef.current?.focus();
  }, [registered]);

  if (registered) {
    return (
      <AuthLayout
        headingRef={headingRef}
        icon={<MailIcon />}
        title={t('forgot.checkInbox')}
        description={<>{t('register.sentStart')}{' '}<strong className="break-all font-semibold text-[var(--df-ink)]">{registered.email}</strong>{t('register.sentEnd')}</>}
        footer={(
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span>{t('register.verified')}</span>
            <Link className={linkClass} to="/login" state={{ email: registered.email }}>{t('register.signInNow')}</Link>
          </div>
        )}
      >
        <div className="space-y-4">
          <FormAlert tone="info">
            {t('register.noEmail')}
          </FormAlert>
          <ResendVerification email={registered.email} />
          <SecondaryButton className="w-full" onClick={() => { setRegistered(null); setFormKey((value) => value + 1); }}>
            {t('register.otherEmail')}
          </SecondaryButton>
        </div>
      </AuthLayout>
    );
  }

  return (
    <AuthLayout
      illustrated
      headingRef={headingRef}
      icon={<UserPlusIcon />}
      title={t('register.submit')}
      description={t('register.subtitle')}
      footer={<>{t('register.haveAccount')}{' '}<Link className={linkClass} to="/login">{t('verifyEmail.signIn')}</Link></>}
    >
      {urlError && <FormAlert tone="error" className="mb-5">{urlError}</FormAlert>}
      <GitHubSignIn returnTo={returnToFromSearch(location.search)} />
      <RegisterForm key={formKey} onRegistered={setRegistered} />
    </AuthLayout>
  );
}
