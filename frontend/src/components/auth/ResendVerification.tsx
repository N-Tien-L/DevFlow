import { useState } from 'react';
import { resendVerification } from '../../api/authApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { validateEmail } from '../../auth/validation';
import { useCountdown } from '../../hooks/useCountdown';
import { LoadingSpinner } from '../common/UiPrimitives';
import { FormAlert, SecondaryButton, TextField } from './FormControls';
import { useI18n } from '../../i18n/I18nProvider';
import { translate } from '../../i18n/translate';
import { useMessage, type Message } from '../../i18n/useMessage';

// Client-side pause between resends; the server enforces its own rate limit and answers 429 with Retry-After.
const RESEND_COOLDOWN_SECONDS = 60;

interface ResendVerificationProps {
  /** Known address (after register or a blocked login). When absent the user types it. */
  email?: string;
}

export function ResendVerification({ email: knownEmail }: ResendVerificationProps) {
  const { t } = useI18n();
  const [email, setEmail] = useState(knownEmail ?? '');
  const [busy, setBusy] = useState(false);
  const [fieldError, setFieldError] = useMessage();
  const [result, setResult] = useState<{ tone: 'success' | 'error'; message: Message } | null>(null);
  const cooldown = useCountdown();

  async function handleResend() {
    const target = knownEmail ?? email;
    const invalid = validateEmail(target);
    setFieldError(invalid ? () => validateEmail(target) ?? '' : null);
    if (invalid) return;
    setBusy(true);
    setResult(null);
    try {
      await resendVerification(target);
      // 202 never reveals whether the address is registered, so the copy stays neutral.
      setResult({
        tone: 'success',
        message: () => translate('resend.sent'),
      });
      cooldown.start(RESEND_COOLDOWN_SECONDS);
    } catch (reason) {
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) {
        cooldown.start(retryAfterSeconds(reason) ?? RESEND_COOLDOWN_SECONDS);
      }
      setResult({
        tone: 'error',
        message: () => authErrorMessage(reason, translate('resend.failed')),
      });
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="space-y-3">
      {!knownEmail && (
        <TextField
          label={t('resend.emailLabel')}
          type="email"
          placeholder={t('auth.emailExample')}
          autoComplete="email"
          inputMode="email"
          maxLength={254}
          value={email}
          error={fieldError ?? undefined}
          onChange={(event) => setEmail(event.target.value)}
        />
      )}
      <SecondaryButton className="w-full" disabled={busy || cooldown.active} onClick={() => void handleResend()}>
        {busy && <LoadingSpinner className="size-4 text-indigo-600" />}
        <span>{busy ? t('resend.sending') : cooldown.active ? t('resend.cooldown', { remaining: cooldown.remaining }) : t('resend.submit')}</span>
      </SecondaryButton>
      {result && <FormAlert tone={result.tone}>{result.message()}</FormAlert>}
    </div>
  );
}
