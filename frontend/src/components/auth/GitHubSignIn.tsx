import { useEffect, useRef, useState } from 'react';
import { startGitHub } from '../../api/authApi';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { storeOAuthReturnTo } from '../../auth/returnTo';
import { useGitHubProvider } from '../../hooks/useGitHubProvider';
import { GitHubIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { FormAlert } from './FormControls';

/**
 * "Continue with GitHub" above the email form, plus its divider. Renders nothing unless the server reports
 * GitHub as enabled, so a disabled flag or a failed check leaves the plain form. Starting the flow remembers
 * `returnTo` in this tab, then leaves for GitHub; the callback page picks the destination up again.
 */
export function GitHubSignIn({ returnTo }: { returnTo: string }) {
  const enabled = useGitHubProvider();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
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
      setError(authErrorMessage(reason, 'Không bắt đầu được đăng nhập GitHub. Vui lòng thử lại.'));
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
        className="inline-flex min-h-11 w-full items-center justify-center gap-2.5 rounded-xl bg-slate-900 px-4 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:bg-slate-800 focus:outline-none focus-visible:ring-4 focus-visible:ring-slate-500/30 disabled:cursor-not-allowed disabled:opacity-60 dark:bg-white dark:text-slate-900 dark:hover:bg-slate-200"
      >
        {busy ? <LoadingSpinner className="size-4" /> : <GitHubIcon className="size-5" />}
        <span>Continue with GitHub</span>
      </button>
      {error && <FormAlert tone="error">{error}</FormAlert>}
      <div className="flex items-center gap-3 text-xs font-medium uppercase tracking-wide text-slate-500 dark:text-slate-400" role="separator">
        <span className="h-px flex-1 bg-slate-200 dark:bg-slate-800" />
        <span>hoặc dùng email</span>
        <span className="h-px flex-1 bg-slate-200 dark:bg-slate-800" />
      </div>
    </div>
  );
}
