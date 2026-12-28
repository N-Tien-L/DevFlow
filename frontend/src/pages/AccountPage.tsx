import { useCallback, useEffect, useRef, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';
import { errorCodeMessage } from '../auth/authErrorMessage';
import { errorCodeFromSearch, removeQueryParams, takeFragmentParam } from '../auth/oauthUrl';
import { BrowserSessionsSection } from '../components/account/BrowserSessionsSection';
import { ConnectedAccounts } from '../components/account/ConnectedAccounts';
import { DeleteAccountDialog } from '../components/account/DeleteAccountDialog';
import { MfaSettingsSection } from '../components/account/MfaSettingsSection';
import { NotificationSettingsSection } from '../components/account/NotificationSettingsSection';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton } from '../components/auth/FormControls';
import { LogOutIcon } from '../components/common/Icons';
import { Avatar } from '../components/common/UiPrimitives';
import { useSignInMethods } from '../hooks/useSignInMethods';
import { PersonalAccessTokenSection } from '../components/account/PersonalAccessTokenSection';
import { isFeatureAvailable } from '../config/features';
import { translate } from '../i18n/translate';
import { useI18n } from '../i18n/I18nProvider';

/** The signed-in user's account: who is signed in, and the way out of DevFlow (account erasure, T-009). */
export default function AccountPage() {
  const { t } = useI18n();
  const { user, signOut, endUnlinkedSession, sessionGeneration } = useAuth();
  const location = useLocation();
  const { state: signInMethods, reload: reloadSignInMethods } = useSignInMethods();
  const [mfaGitHubReturn] = useState(() => new URLSearchParams(location.search).get('mfa') === 'github');
  const [deleteOpen, setDeleteOpen] = useState(false);
  // Single-use proof from a GitHub re-auth (`/account#reauth=`); held in memory only, never in the URL.
  const [reauthToken, setReauthToken] = useState<string | null>(null);
  const [outcome, setOutcome] = useState<{ tone: 'success' | 'error'; message: string } | null>(null);
  const deleteTriggerRef = useRef<HTMLButtonElement>(null);
  const arrival = useRef(false);

  // What GitHub left in the address bar: `#reauth=` (secret) and `?linked=` / `?error=` (outcomes). StrictMode
  // runs effects twice; the first run clears the URL, so the guard keeps the second from reading nothing.
  useEffect(() => {
    if (arrival.current) return;
    arrival.current = true;
    const token = takeFragmentParam('reauth');
    if (token) {
      setReauthToken(token);
      setDeleteOpen(true);
    }
    const params = new URLSearchParams(location.search);
    const code = errorCodeFromSearch(location.search);
    if (code) setOutcome({ tone: 'error', message: errorCodeMessage(code) });
    else if (params.get('linked') === 'github') setOutcome({ tone: 'success', message: translate('account.githubLinked') });
    removeQueryParams('error', 'linked', 'mfa');
  }, [location.search]);

  const closeDeleteDialog = useCallback(() => {
    setDeleteOpen(false);
    setReauthToken(null);
    requestAnimationFrame(() => deleteTriggerRef.current?.focus());
  }, []);

  // RequireAuth renders this page only with a session.
  if (!user) return null;

  return (
    <SettingsPage
      section="account"
      title={t('topbar.account')}
      description={t('account.subtitle')}
      action={(
        <SecondaryButton onClick={signOut}>
          <LogOutIcon className="size-4" />
          {t('topbar.signOut')}
        </SecondaryButton>
      )}
    >
      <div className="space-y-5">
        {outcome && <FormAlert tone={outcome.tone}>{outcome.message}</FormAlert>}

        <section aria-labelledby="account-profile-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
          <h2 id="account-profile-heading" className="text-base font-bold text-[var(--df-ink)]">
            {t('account.profile')}
          </h2>
          <div className="mt-4 flex min-w-0 items-center gap-3">
            <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="lg" />
            <dl className="min-w-0 flex-1">
              <dt className="sr-only">{t('account.fullName')}</dt>
              <dd className="truncate text-sm font-bold text-slate-950 dark:text-white">{user.fullName || t('account.noName')}</dd>
              <dt className="sr-only">Email</dt>
              <dd className="truncate text-sm text-slate-600 dark:text-slate-400">{user.email}</dd>
            </dl>
          </div>
        </section>

        <ConnectedAccounts methods={signInMethods} onReload={reloadSignInMethods} onUnlinked={endUnlinkedSession} />
        <MfaSettingsSection key={`mfa-${sessionGeneration}`} methods={signInMethods} githubReturn={mfaGitHubReturn} />
        <BrowserSessionsSection key={`sessions-${sessionGeneration}`} />
        <PersonalAccessTokenSection />
        <NotificationSettingsSection />

        {isFeatureAvailable('accountDeletion') && <section
          aria-labelledby="account-delete-heading"
          className="rounded-xl border border-rose-200/90 bg-rose-50/40 p-4 dark:border-rose-500/30 dark:bg-rose-500/5"
        >
          <h2 id="account-delete-heading" className="text-base font-bold text-rose-900 dark:text-rose-200">
            {t('account.deleteTitle')}
          </h2>
          <p className="mt-1 text-sm leading-6 text-slate-700 dark:text-slate-300">
            {t('account.deleteBody')}
          </p>
          <button
            ref={deleteTriggerRef}
            type="button"
            onClick={() => setDeleteOpen(true)}
            className="mt-3.5 inline-flex min-h-11 items-center justify-center gap-2 rounded-xl border border-rose-300 bg-white px-4 py-2.5 text-sm font-semibold text-rose-700 shadow-2xs transition hover:border-rose-400 hover:bg-rose-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-rose-500/20 dark:border-rose-500/40 dark:bg-slate-900 dark:text-rose-300 dark:hover:bg-rose-500/10"
          >
            {t('account.deleteAction')}
          </button>
        </section>}
      </div>

      {deleteOpen && isFeatureAvailable('accountDeletion') && (
        <DeleteAccountDialog
          onClose={closeDeleteDialog}
          methods={signInMethods.status === 'ready' ? signInMethods.methods : null}
          initialReauthToken={reauthToken}
        />
      )}
    </SettingsPage>
  );
}
