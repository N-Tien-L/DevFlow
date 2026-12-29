import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { verifyEmail } from '../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { authErrorMessage } from '../auth/authErrorMessage';
import { removeTokenFromAddressBar } from '../auth/urlToken';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, PasswordField, SecondaryButton, linkClass, primaryLinkClass } from '../components/auth/FormControls';
import { PasswordChecklist } from '../components/auth/PasswordChecklist';
import { ResendVerification } from '../components/auth/ResendVerification';
import { MailIcon } from '../components/common/Icons';
import { LoadingSpinner } from '../components/common/UiPrimitives';
import { useCountdown } from '../hooks/useCountdown';
import { validateNewPassword } from '../auth/validation';
import { ApiError } from '../types/board';
import { translate } from '../i18n/translate';
import { useMessage, type Message } from '../i18n/useMessage';
import { useI18n, type MessageKey } from '../i18n/I18nProvider';

type Outcome =
  | { kind: 'setup' }
  | { kind: 'verifying' }
  | { kind: 'verified' }
  | { kind: 'expired' }
  | { kind: 'invalid' }
  | { kind: 'retryable'; message: Message };

function outcomeOf(reason: unknown): Outcome {
  const code = problemCode(reason);
  const status = reason instanceof ApiError ? reason.status : 0;
  if (code === AuthErrorCode.VerificationTokenExpired || status === 410) return { kind: 'expired' };
  if (code === AuthErrorCode.VerificationTokenInvalid || status === 400) return { kind: 'invalid' };
  return { kind: 'retryable', message: () => authErrorMessage(reason, translate('verifyEmail.failed')) };
}

const titles: Record<Outcome['kind'], MessageKey> = {
  setup: 'verifyEmail.titleSetPassword',
  verifying: 'verifyEmail.titleVerifying',
  verified: 'verifyEmail.titleDone',
  expired: 'verifyEmail.titleExpired',
  invalid: 'verifyEmail.titleInvalid',
  retryable: 'verifyEmail.titleFailed',
};

export default function EmailVerificationPage() {
  const { t } = useI18n();
  const { user } = useAuth();
  // Read once, then keep only in memory: the token is a one-time credential.
  const [token] = useState(() => new URLSearchParams(window.location.search).get('token')?.trim() || null);
  const [outcome, setOutcome] = useState<Outcome>(() => token ? { kind: 'setup' } : { kind: 'invalid' });
  const [password, setPassword] = useState('');
  const [error, setError] = useMessage();
  const controller = useRef<AbortController | null>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);
  const passwordRef = useRef<HTMLInputElement>(null);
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
      setError(() => validateNewPassword(password) ?? '');
      passwordRef.current?.focus();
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
    ? <Link className={primaryLinkClass} to="/workspaces">{t('verifyEmail.openApp')}</Link>
    : <Link className={primaryLinkClass} to="/login">{t('verifyEmail.signIn')}</Link>;

  return (
    <AuthLayout
      headingRef={headingRef}
      icon={<MailIcon />}
      description={outcome.kind === 'setup' ? t('verifyEmail.setupIntro') : undefined}
      title={t(titles[outcome.kind])}
      footer={outcome.kind === 'verified' ? undefined : (
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span>{t('verifyEmail.alreadyVerified')}</span>
          <Link className={linkClass} to="/login">{t('verifyEmail.signIn')}</Link>
        </div>
      )}
    >
      {outcome.kind === 'setup' && (
        <form className="space-y-4" onSubmit={event => { event.preventDefault(); void submit(); }}>
          <PasswordField
            label={t('verifyEmail.newPassword')}
            placeholder={t('reset.newPlaceholder')}
            autoComplete="new-password"
            value={password}
            error={error || undefined}
            inputRef={passwordRef}
            hint={<PasswordChecklist password={password} />}
            onChange={(event) => { setPassword(event.target.value); setError(null); }}
            required
          />
          <button type="submit" className={primaryLinkClass}>{t('verifyEmail.submit')}</button>
        </form>
      )}

      {outcome.kind === 'verifying' && (
        <div className="flex items-center gap-3 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-4 py-4 text-sm" role="status">
          <LoadingSpinner className="size-5 shrink-0 text-indigo-600 dark:text-indigo-400" />
          <span>{t('verifyEmail.checking')}</span>
        </div>
      )}

      {outcome.kind === 'verified' && (
        <div className="space-y-4">
          <FormAlert tone="success">{t('verifyEmail.activated')}</FormAlert>
          {loginLink}
        </div>
      )}

      {outcome.kind === 'expired' && (
        <div className="space-y-4">
          <FormAlert tone="warning">{t('verifyEmail.expiredBody')}</FormAlert>
          <ResendVerification />
        </div>
      )}

      {outcome.kind === 'invalid' && (
        <div className="space-y-4">
          <FormAlert tone="error">
            {t('verifyEmail.invalidBody')}
          </FormAlert>
          <ResendVerification />
        </div>
      )}

      {outcome.kind === 'retryable' && (
        <div className="space-y-4">
          <FormAlert tone="error">{outcome.message()}</FormAlert>
          <SecondaryButton className="w-full" disabled={wait.active} onClick={() => setOutcome({ kind: 'setup' })}>
            {wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : t('common.retry')}
          </SecondaryButton>
        </div>
      )}
    </AuthLayout>
  );
}
