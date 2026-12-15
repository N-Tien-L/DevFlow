import { useCallback, useEffect, useRef, useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';
import { errorCodeMessage } from '../auth/authErrorMessage';
import { errorCodeFromSearch, removeQueryParams, takeFragmentParam } from '../auth/oauthUrl';
import { ConnectedAccounts } from '../components/account/ConnectedAccounts';
import { DeleteAccountDialog } from '../components/account/DeleteAccountDialog';
import { NotificationSettingsSection } from '../components/account/NotificationSettingsSection';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, linkClass } from '../components/auth/FormControls';
import { LogOutIcon } from '../components/common/Icons';
import { Avatar } from '../components/common/UiPrimitives';
import { useSignInMethods } from '../hooks/useSignInMethods';
import { PersonalAccessTokenSection } from '../components/account/PersonalAccessTokenSection';

/** The signed-in user's account: who is signed in, and the way out of DevFlow (account erasure, T-009). */
export default function AccountPage() {
  const { user, signOut, endUnlinkedSession } = useAuth();
  const location = useLocation();
  const { state: signInMethods, reload: reloadSignInMethods } = useSignInMethods();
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
    else if (params.get('linked') === 'github') setOutcome({ tone: 'success', message: 'Đã liên kết tài khoản GitHub.' });
    removeQueryParams('error', 'linked');
  }, [location.search]);

  const closeDeleteDialog = useCallback(() => {
    setDeleteOpen(false);
    setReauthToken(null);
    requestAnimationFrame(() => deleteTriggerRef.current?.focus());
  }, []);

  // RequireAuth renders this page only with a session.
  if (!user) return null;

  return (
    <AuthLayout
      title="Tài khoản"
      description="Thông tin đăng nhập và quyền dữ liệu của bạn."
      footer={(
        <div className="flex flex-wrap items-center justify-between gap-3">
          <Link className={linkClass} to="/workspaces">Quay lại danh sách workspace</Link>
          <button
            type="button"
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-sm font-semibold text-slate-600 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 dark:text-slate-300 dark:hover:bg-slate-800 dark:hover:text-white"
            onClick={signOut}
          >
            <LogOutIcon className="size-4" />
            <span>Đăng xuất</span>
          </button>
        </div>
      )}
    >
      <div className="space-y-5">
        {outcome && <FormAlert tone={outcome.tone}>{outcome.message}</FormAlert>}

        <section aria-labelledby="account-profile-heading">
          <h2 id="account-profile-heading" className="text-xs font-semibold uppercase tracking-wide text-slate-500 dark:text-slate-400">
            Hồ sơ
          </h2>
          <div className="mt-2.5 flex min-w-0 items-center gap-3 rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5 dark:border-slate-800 dark:bg-slate-950/50">
            <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="lg" />
            <dl className="min-w-0 flex-1">
              <dt className="sr-only">Họ tên</dt>
              <dd className="truncate text-sm font-bold text-slate-950 dark:text-white">{user.fullName || 'Chưa đặt tên'}</dd>
              <dt className="sr-only">Email</dt>
              <dd className="truncate text-sm text-slate-600 dark:text-slate-400">{user.email}</dd>
            </dl>
          </div>
        </section>

        <ConnectedAccounts methods={signInMethods} onReload={reloadSignInMethods} onUnlinked={endUnlinkedSession} />
        <PersonalAccessTokenSection />
        <NotificationSettingsSection />

        <section
          aria-labelledby="account-delete-heading"
          className="rounded-2xl border border-rose-200/90 bg-rose-50/40 p-4 dark:border-rose-500/30 dark:bg-rose-500/5"
        >
          <h2 id="account-delete-heading" className="text-sm font-bold text-rose-900 dark:text-rose-200">
            Xoá tài khoản
          </h2>
          <p className="mt-1 text-sm leading-6 text-slate-700 dark:text-slate-300">
            Xoá vĩnh viễn tài khoản và dữ liệu cá nhân của bạn khỏi DevFlow. Hành động này không thể hoàn tác.
          </p>
          <button
            ref={deleteTriggerRef}
            type="button"
            onClick={() => setDeleteOpen(true)}
            className="mt-3.5 inline-flex min-h-11 items-center justify-center gap-2 rounded-xl border border-rose-300 bg-white px-4 py-2.5 text-sm font-semibold text-rose-700 shadow-2xs transition hover:border-rose-400 hover:bg-rose-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-rose-500/20 dark:border-rose-500/40 dark:bg-slate-900 dark:text-rose-300 dark:hover:bg-rose-500/10"
          >
            Xoá tài khoản…
          </button>
        </section>
      </div>

      {deleteOpen && (
        <DeleteAccountDialog
          onClose={closeDeleteDialog}
          methods={signInMethods.status === 'ready' ? signInMethods.methods : null}
          initialReauthToken={reauthToken}
        />
      )}
    </AuthLayout>
  );
}
