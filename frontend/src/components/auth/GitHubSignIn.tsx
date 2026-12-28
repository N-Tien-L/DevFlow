import { useEffect, useRef, useState } from 'react';
import { startGitHub } from '../../api/authApi';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { storeOAuthReturnTo } from '../../auth/returnTo';
import { useGitHubProvider } from '../../hooks/useGitHubProvider';
import { GitHubIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { FormAlert, secondaryLinkClass } from './FormControls';
import { useI18n } from '../../i18n/I18nProvider';
import { translate } from '../../i18n/translate';
import { useMessage } from '../../i18n/useMessage';

/**
 * "Continue with GitHub" above the email form, plus its divider. Renders nothing unless the server reports
 * GitHub as enabled, so a disabled flag or a failed check leaves the plain form. Starting the flow remembers
 * `returnTo` in this tab, then leaves for GitHub; the callback page picks the destination up again.
 */
export function GitHubSignIn({ returnTo }: { returnTo: string }) {
  const { t } = useI18n();
  const enabled = useGitHubProvider();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useMessage();
  const pending = useRef<AbortController | null>(null);

  useEffect(() => () => pending.current?.abort(), []);

  if (!enabled) return null;

  async function handleClick() {
    if (busy) return;
    setBusy(true);
    setError(null);
    const controller = new AbortController();
    pending.current = controller;
    try {
      const { authorizationUrl } = await startGitHub(controller.signal);
      if (controller.signal.aborted) return;
      storeOAuthReturnTo(returnTo);
      redirectToProvider(authorizationUrl);
      // The page is being replaced; keep the button busy so a second click cannot start another flow.
    } catch (reason) {
      if (controller.signal.aborted) return;
      setError(() => authErrorMessage(reason, translate('github.startFailed')));
      setBusy(false);
    }
  }

  return (
    <div className="mb-5 space-y-3">
      <button
        type="button"
        onClick={handleClick}
        disabled={busy}
        aria-busy={busy || undefined}
        className={secondaryLinkClass}
      >
        {busy ? <LoadingSpinner className="size-4" /> : <GitHubIcon className="size-5" />}
        <span>{t('github.continue')}</span>
      </button>
      {error && <FormAlert tone="error">{error}</FormAlert>}
      <div className="flex items-center gap-3 text-xs font-medium text-[var(--df-ink-muted)]" role="separator">
        <span className="h-px flex-1 bg-[var(--df-border)]" />
        <span>{t('github.orEmail')}</span>
        <span className="h-px flex-1 bg-[var(--df-border)]" />
      </div>
    </div>
  );
}
