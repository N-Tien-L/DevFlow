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
import { FormAlert, SecondaryButton, dangerButtonClass } from '../components/auth/FormControls';
import { BellIcon, GitBranchIcon, KeyIcon, LogOutIcon, MonitorIcon, ShieldCheckIcon, TrashIcon, UserIcon } from '../components/common/Icons';
import { Panel } from '../components/common/Panel';
import { Avatar } from '../components/common/UiPrimitives';
import { useGitHubProvider } from '../hooks/useGitHubProvider';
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
  const githubEnabled = useGitHubProvider();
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

  // GitHub sign-in switched off: offer nothing new, but a link made earlier can still be seen and removed.
  const showSignIn = githubEnabled || (signInMethods.status === 'ready' && Boolean(signInMethods.methods.github));
  const sections = [
    { id: 'account-profile-heading', label: t('account.profile'), icon: <UserIcon /> },
    ...(showSignIn ? [{ id: 'account-connected-heading', label: t('account.navSignIn'), icon: <GitBranchIcon /> }] : []),
    { id: 'account-mfa-heading', label: t('account.navSecurity'), icon: <ShieldCheckIcon /> },
    { id: 'account-sessions-heading', label: t('account.navSessions'), icon: <MonitorIcon /> },
    { id: 'pat-heading', label: t('account.navTokens'), icon: <KeyIcon /> },
    { id: 'account-notifications-heading', label: t('account.navNotifications'), icon: <BellIcon /> },
  ];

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
      <div className="grid gap-5 lg:grid-cols-[12.5rem_minmax(0,1fr)] lg:items-start lg:gap-7">
        <nav aria-label={t('account.sections')} className="rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-2 shadow-xs lg:sticky lg:top-20">
          <ul className="grid grid-cols-2 gap-1 sm:grid-cols-3 lg:grid-cols-1">
            {sections.map(({ id, label, icon }) => (
              <li key={id}>
                <a
                  href={`#${id}`}
                  onClick={(event) => {
                    // The hash of this page is reserved for the GitHub proof (`#reauth=`), so only focus moves.
                    event.preventDefault();
                    const heading = document.getElementById(id);
                    heading?.scrollIntoView({ block: 'start' });
                    heading?.focus({ preventScroll: true });
                  }}
                  className="flex min-h-11 items-center gap-2.5 rounded-lg px-3 text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] [&_svg]:size-4 [&_svg]:shrink-0"
                >
                  {icon}
                  <span className="min-w-0 truncate">{label}</span>
                </a>
              </li>
            ))}
          </ul>
        </nav>

        <div className="min-w-0 space-y-4">
          {outcome && <FormAlert tone={outcome.tone}>{outcome.message}</FormAlert>}

          <Panel id="account-profile-heading" icon={<UserIcon />} title={t('account.profile')} description={t('account.profileHint')}>
            <div className="flex min-w-0 items-center gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3.5">
              <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="lg" />
              <dl className="min-w-0 flex-1">
                <dt className="sr-only">{t('account.fullName')}</dt>
                <dd className="truncate text-sm font-bold text-[var(--df-ink)]">{user.fullName || t('account.noName')}</dd>
                <dt className="sr-only">Email</dt>
                <dd className="truncate text-sm text-[var(--df-ink-secondary)]">{user.email}</dd>
              </dl>
            </div>
          </Panel>

          {showSignIn && (
            <ConnectedAccounts
              methods={signInMethods}
              githubEnabled={githubEnabled}
              onReload={reloadSignInMethods}
              onUnlinked={endUnlinkedSession}
            />
          )}
          <MfaSettingsSection key={`mfa-${sessionGeneration}`} methods={signInMethods} githubReturn={mfaGitHubReturn} />
          <BrowserSessionsSection key={`sessions-${sessionGeneration}`} />
          <PersonalAccessTokenSection />
          <NotificationSettingsSection />

          {isFeatureAvailable('accountDeletion') && (
            <Panel id="account-delete-heading" tone="danger" icon={<TrashIcon />} title={t('account.deleteTitle')} description={t('account.deleteBody')}>
              <button
                ref={deleteTriggerRef}
                type="button"
                onClick={() => setDeleteOpen(true)}
                className={dangerButtonClass}
              >
                {t('account.deleteAction')}
              </button>
            </Panel>
          )}
        </div>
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
