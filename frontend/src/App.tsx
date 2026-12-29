import { PageBoundary } from './components/common/PageBoundary';
import { lazy, Suspense, useLayoutEffect, useState, type ReactNode } from 'react';
import { Navigate, Route, Routes, useLocation } from 'react-router-dom';
import { AuthProvider, useAccountSecurity, useAuth } from './auth/AuthProvider';
import { DEFAULT_AFTER_LOGIN, loginPathWithReturnTo, returnToFromSearch } from './auth/returnTo';
import { BrandMark } from './components/common/Icons';
import { LoadingSpinner } from './components/common/UiPrimitives';
import { PageActionsContext } from './components/layout/shellSlots';
import { WorkspaceShell } from './components/layout/WorkspaceShell';
import { GlobalSearch } from './components/search/GlobalSearch';
import { I18nProvider, useI18n } from './i18n/I18nProvider';
import AccountPage from './pages/AccountPage';
import EmailVerificationPage from './pages/EmailVerificationPage';
import ForgotPasswordPage from './pages/ForgotPasswordPage';
import GitHubCallbackPage from './pages/GitHubCallbackPage';
import InvitationAcceptPage from './pages/InvitationAcceptPage';
import LoginPage from './pages/LoginPage';
import RegisterPage from './pages/RegisterPage';
import ResetPasswordPage from './pages/ResetPasswordPage';
import RepositoryConnectionsPage from './pages/RepositoryConnectionsPage';
import WorkspaceCreatePage from './pages/WorkspaceCreatePage';
import WorkspaceSelectionPage from './pages/WorkspaceSelectionPage';
import WorkspaceManagementPage from './pages/WorkspaceManagementPage';
import WorkspaceWebhookSettingsPage from './pages/WorkspaceWebhookSettingsPage';
import WorkspaceSettingsPage from './pages/WorkspaceSettingsPage';
import WorkspaceAuditLogPage from './pages/WorkspaceAuditLogPage';

const ChatPanel = lazy(() => import('./components/ChatPanel'));
const BacklogSprintPage = lazy(() => import('./pages/BacklogSprintPage'));

const BoardAutomationPage = lazy(() => import('./pages/BoardAutomationPage'));

const BoardCiAnalysisPage = lazy(() => import('./pages/BoardCiAnalysisPage'));

const BoardPage = lazy(() => import('./pages/BoardPage'));

const BoardOverviewPage = lazy(() => import('./pages/BoardOverviewPage'));

const BoardReportsPage = lazy(() => import('./pages/BoardReportsPage'));

const BoardSprintPage = lazy(() => import('./pages/BoardSprintPage'));

const NotificationsPage = lazy(() => import('./pages/NotificationsPage'));

const MyTasksPage = lazy(() => import('./pages/MyTasksPage'));

function RequireAuth({ children }: { children: ReactNode }) {
  const { user, ready, sessionEnd } = useAuth();
  const { t } = useI18n();
  const location = useLocation();
  if (!ready) return <CenteredMessage message={t('common.checkingSession')} />;
  if (!user) {
    // An explicit sign-out or an erased account starts fresh; an expired session or a deep link comes back to
    // where the user was.
    const fresh = sessionEnd === 'signedOut' || sessionEnd === 'accountDeleted' || sessionEnd === 'githubUnlinked';
    // No hash: a fragment can hold a secret (`#reauth=`), and returnTo lands in a query string and sessionStorage.
    const returnTo = fresh ? null : `${location.pathname}${location.search}`;
    return <Navigate to={loginPathWithReturnTo(returnTo)} replace />;
  }
  return (
    <WorkspaceShell key={user.id}>
      <PageBoundary key={location.pathname}>
        <Suspense fallback={<CenteredMessage message={t('common.openingPage')} />}>{children}</Suspense>
      </PageBoundary>
    </WorkspaceShell>
  );
}

/** Login and register are for signed-out visitors; a signed-in user goes on to the app. */
function GuestOnly({ children }: { children: ReactNode }) {
  const { user, ready } = useAuth();
  const { t } = useI18n();
  const location = useLocation();
  if (!ready) return <CenteredMessage message={t('common.openingApp')} />;
  if (user) return <Navigate to={location.pathname === '/login' ? returnToFromSearch(location.search) : DEFAULT_AFTER_LOGIN} replace />;
  return children;
}

function CenteredMessage({ message }: { message: string }) {
  return (
    <div className="grid min-h-screen place-items-center bg-[var(--df-canvas)] px-4" role="status">
      <div className="flex flex-col items-center gap-3.5 text-center">
        <BrandMark size="lg" />
        <div className="inline-flex items-center gap-2 text-sm font-medium text-[var(--df-ink-muted)]">
          <LoadingSpinner className="size-4 text-[var(--df-brand)]" />
          <span>{message}</span>
        </div>
      </div>
    </div>
  );
}

function AuthenticatedApp() {
  const { user } = useAuth();
  const { dismissMfaEnrollment } = useAccountSecurity();
  const { pathname, search } = useLocation();
  const [pageActions, setPageActions] = useState<HTMLElement | null>(null);
  const onLoginRoute = /^\/login\/*$/i.test(pathname);
  useLayoutEffect(() => {
    if (!onLoginRoute) dismissMfaEnrollment();
  }, [onLoginRoute, dismissMfaEnrollment]);

  // A proposal from one board must never inherit another board's destination columns.
  const chatScope = pathname.match(/^\/(boards|workspaces)\/[^/]+/i)?.[0]
    ?? new URLSearchParams(search).get('workspace') ?? '';
  const inWorkspace = /^\/(account|workspaces|boards|my-tasks|notifications)(?:\/|$)/i.test(pathname);

  return (
    <PageActionsContext.Provider value={pageActions}>
    <div className="min-h-screen overflow-x-clip bg-[var(--df-canvas)]">
      <Routes>
        <Route path="/login" element={<GuestOnly><LoginPage /></GuestOnly>} />
        <Route path="/register" element={<GuestOnly><RegisterPage /></GuestOnly>} />
        {/* Not behind GuestOnly: the handoff code in the fragment is consumed here, whoever is signed in. */}
        <Route path="/oauth/github/callback" element={<GitHubCallbackPage />} />
        <Route path="/verify-email" element={<EmailVerificationPage />} />
        {/* Open to signed-in users too: someone may want to reset from an emailed link while still signed in
            somewhere. A successful reset signs this tab out (the server has already revoked every session). */}
        <Route path="/forgot-password" element={<ForgotPasswordPage />} />
        <Route path="/reset-password" element={<ResetPasswordPage />} />
        {/* Not behind RequireAuth: the page keeps the token in memory and links to /login itself, so the
            token never ends up in a returnTo URL. */}
        <Route path="/invitations/accept" element={<InvitationAcceptPage />} />
        <Route path="/workspaces" element={<RequireAuth><WorkspaceSelectionPage /></RequireAuth>} />
        <Route path="/workspaces/new" element={<RequireAuth><WorkspaceCreatePage /></RequireAuth>} />
        <Route path="/workspaces/:workspaceId/members" element={<RequireAuth><WorkspaceManagementPage /></RequireAuth>} />
        <Route path="/workspaces/:workspaceId/settings" element={<RequireAuth><WorkspaceSettingsPage /></RequireAuth>} />
        <Route path="/workspaces/:workspaceId/audit-logs" element={<RequireAuth><WorkspaceAuditLogPage /></RequireAuth>} />
        <Route path="/account" element={<RequireAuth><AccountPage /></RequireAuth>} />
        <Route path="/boards" element={<RequireAuth><BoardPage /></RequireAuth>} />
        <Route path="/boards/:boardId" element={<RequireAuth><BoardPage /></RequireAuth>} />
        <Route path="/boards/:boardId/overview" element={<RequireAuth><BoardOverviewPage /></RequireAuth>} />
        <Route path="/boards/:boardId/backlog" element={<RequireAuth><BacklogSprintPage /></RequireAuth>} />
        <Route path="/boards/:boardId/sprint" element={<RequireAuth><BoardSprintPage /></RequireAuth>} />
        <Route path="/boards/:boardId/reports" element={<RequireAuth><BoardReportsPage /></RequireAuth>} />
        <Route path="/boards/:boardId/automation" element={<RequireAuth><BoardAutomationPage /></RequireAuth>} />
        <Route path="/boards/:boardId/ci-analysis" element={<RequireAuth><BoardCiAnalysisPage /></RequireAuth>} />
        <Route path="/workspaces/:workspaceId/repositories" element={<RequireAuth><RepositoryConnectionsPage /></RequireAuth>} />
        <Route path="/workspaces/:workspaceId/webhooks" element={<RequireAuth><WorkspaceWebhookSettingsPage /></RequireAuth>} />
        <Route path="/notifications" element={<RequireAuth><NotificationsPage /></RequireAuth>} />
        <Route path="/my-tasks" element={<RequireAuth><MyTasksPage /></RequireAuth>} />
        <Route path="*" element={<Navigate to={DEFAULT_AFTER_LOGIN} replace />} />
      </Routes>
      {user && !inWorkspace && <GlobalSearch floating />}
      {user && (
        // As in the prototype: below the page on a narrow screen, floating beside the sidebar layout.
        <div className="flex flex-wrap items-center justify-end gap-2 p-3 lg:fixed lg:bottom-3 lg:right-3 lg:z-40 lg:p-0">
          <div className="contents" ref={setPageActions} />
          <Suspense fallback={null}><ChatPanel key={JSON.stringify([user.id, chatScope])} /></Suspense>
        </div>
      )}
    </div>
    </PageActionsContext.Provider>
  );
}

export default function App() {
  return (
    <I18nProvider>
      <AuthProvider>
        <AuthenticatedApp />
      </AuthProvider>
    </I18nProvider>
  );
}
