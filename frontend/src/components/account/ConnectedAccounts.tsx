import { useEffect, useRef, useState } from 'react';
import { startGitHubFlow, unlinkGitHub } from '../../api/authApi';
import { AuthErrorCode, problemCode } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { authErrorMessage } from '../../auth/authErrorMessage';
import { redirectToProvider } from '../../auth/oauthUrl';
import { useGitHubProvider } from '../../hooks/useGitHubProvider';
import type { SignInMethodsState } from '../../hooks/useSignInMethods';
import { FormAlert, SecondaryButton } from '../auth/FormControls';
import { GitHubIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

interface ConnectedAccountsProps {
  methods: SignInMethodsState;
  onReload(): void;
  /** Called after GitHub was unlinked; the server has revoked every token, so the caller ends the session. */
  onUnlinked(): void;
}

/** "Connected accounts": link GitHub, or unlink it while a password remains as another way in. */
export function ConnectedAccounts({ methods, onReload, onUnlinked }: ConnectedAccountsProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const githubEnabled = useGitHubProvider();
  const [busy, setBusy] = useState<'link' | 'unlink' | null>(null);
  const [confirming, setConfirming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const pending = useRef<AbortController | null>(null);
  // Set once the browser is leaving for GitHub: the link button stays busy so a second click cannot start
  // another flow (which would overwrite the first flow's binding cookie).
  const leaving = useRef(false);

  useEffect(() => () => pending.current?.abort(), []);

  async function run(kind: 'link' | 'unlink', action: (signal: AbortSignal) => Promise<void>) {
    if (busy) return;
    setBusy(kind);
    setError(null);
    const controller = new AbortController();
    pending.current = controller;
    try {
      await action(controller.signal);
    } catch (reason) {
      if (controller.signal.aborted) return;
      const code = problemCode(reason);
      setError(authErrorMessage(reason, kind === 'link' ? t('connected.linkFailed') : t('connected.unlinkFailed')));
      // The picture on screen was stale: another tab linked or unlinked in the meantime.
      if (code === AuthErrorCode.GitHubAlreadyLinked || code === AuthErrorCode.GitHubNotLinked || code === AuthErrorCode.LastSignInMethod) {
        setConfirming(false);
        onReload();
      }
    } finally {
      if (pending.current === controller) pending.current = null;
      if (!controller.signal.aborted && !leaving.current) setBusy(null);
    }
  }

  const link = () => run('link', async (signal) => {
    const { authorizationUrl } = await startGitHubFlow(request, 'link', signal);
    if (signal.aborted) return;
    redirectToProvider(authorizationUrl);
    leaving.current = true;
  });

  const unlink = () => run('unlink', async (signal) => {
    await unlinkGitHub(request, signal);
    if (!signal.aborted) onUnlinked();
  });

  const loaded = methods.status === 'ready' ? methods.methods : null;
  // GitHub sign-in switched off: offer nothing new, but a link made earlier can still be seen and removed.
  if (!githubEnabled && !loaded?.github) return null;

  return (
    <section aria-labelledby="account-connected-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <h2 id="account-connected-heading" className="text-base font-bold text-[var(--df-ink)]">
        {t('connected.title')}
      </h2>
      <div className="mt-4 space-y-3">
        {methods.status === 'loading' && (
          <div className="flex items-center gap-2 text-sm text-slate-600 dark:text-slate-400" role="status">
            <LoadingSpinner className="size-4 text-indigo-600 dark:text-indigo-400" />
            <span>{t('connected.loading')}</span>
          </div>
        )}
        {methods.status === 'error' && (
          <FormAlert tone="error">
            <p>{authErrorMessage(methods.reason, t('connected.loadFailed'))}</p>
            <button type="button" className="mt-1 font-semibold underline underline-offset-2" onClick={onReload}>{t('common.retry')}</button>
          </FormAlert>
        )}
        {loaded && (
          <>
            <div className="flex min-w-0 flex-wrap items-center gap-3">
              <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-slate-900 text-white dark:bg-white dark:text-slate-900">
                <GitHubIcon className="size-5" />
              </span>
              <div className="min-w-0 flex-1">
                <p className="text-sm font-bold text-slate-950 dark:text-white">GitHub</p>
                <p className="truncate text-sm text-slate-600 dark:text-slate-400">
                  {loaded.github
                    ? loaded.github.login ? t('connected.linkedAs', { login: loaded.github.login }) : t('connected.linked')
                    : t('connected.notLinked')}
                </p>
              </div>
              {!loaded.github && githubEnabled && (
                <SecondaryButton onClick={link} disabled={busy !== null} aria-busy={busy === 'link' || undefined}>
                  {busy === 'link' && <LoadingSpinner className="size-4" />}
                  <span>{t('connected.link')}</span>
                </SecondaryButton>
              )}
              {loaded.github && !confirming && (
                <SecondaryButton
                  onClick={() => { setError(null); setConfirming(true); }}
                  disabled={!loaded.hasPassword || busy !== null}
                  aria-describedby={loaded.hasPassword ? undefined : 'unlink-github-reason'}
                >
                  {t('connected.unlink')}
                </SecondaryButton>
              )}
            </div>

            {loaded.github && !loaded.hasPassword && (
              <p id="unlink-github-reason" className="text-sm leading-6 text-slate-600 dark:text-slate-400">
                {t('connected.onlyMethod')}
              </p>
            )}

            {loaded.github && confirming && (
              <FormAlert tone="warning">
                <p className="font-semibold">{t('connected.unlinkTitle')}</p>
                <p>{t('connected.unlinkWarning')}</p>
                <div className="mt-2.5 flex flex-wrap gap-2">
                  <SecondaryButton onClick={unlink} disabled={busy !== null} aria-busy={busy === 'unlink' || undefined}>
                    {busy === 'unlink' && <LoadingSpinner className="size-4" />}
                    <span>{t('connected.confirmUnlink')}</span>
                  </SecondaryButton>
                  <SecondaryButton onClick={() => setConfirming(false)} disabled={busy !== null}>{t('connected.keep')}</SecondaryButton>
                </div>
              </FormAlert>
            )}
          </>
        )}
        {error && <FormAlert tone="error">{error}</FormAlert>}
      </div>
    </section>
  );
}
