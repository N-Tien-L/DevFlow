import { useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { acceptInvitation, listWorkspaces } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { captureInvitationToken, clearInvitationToken, invitationFailure, isFinalFailure, type InvitationFailure } from '../auth/invitation';
import { loginPathWithReturnTo } from '../auth/returnTo';
import { removeTokenFromAddressBar } from '../auth/urlToken';
import { AuthLayout } from '../components/auth/AuthLayout';
import {
  FormAlert,
  SecondaryButton,
  linkClass,
  primaryLinkClass,
  secondaryLinkClass,
} from '../components/auth/FormControls';
import { AlertCircleIcon, ArrowRightIcon, CheckCircleIcon, MailIcon } from '../components/common/Icons';
import { Avatar, LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
import { useCountdown } from '../hooks/useCountdown';
import type { WorkspaceSummary } from '../types/board';
import { useI18n, type I18nContextValue } from '../i18n/I18nProvider';

const ACCEPT_PATH = '/invitations/accept';

interface Accepted {
  workspace: WorkspaceSummary;
  /** The caller was already a member; the server kept their existing role. */
  alreadyMember: boolean;
}

function failureMessage(failure: InvitationFailure, email: string | undefined, t: I18nContextValue['t']) {
  switch (failure.kind) {
    case 'invalid':
      return t('invite.invalid');
    case 'expired':
      return t('invite.expired');
    case 'emailMismatch':
      return t('invite.wrongAccount', { value: email ? ` (${email})` : '' });
    case 'rateLimited':
      return t('invite.rateLimited');
    case 'uncertain':
      return t('invite.unknownResult');
    case 'failed':
      return t('invite.failed');
  }
}

export default function InvitationAcceptPage() {
  const { t } = useI18n();
  const { user, ready, request, signOut } = useAuth();
  // Read once from the address bar (or from memory after the trip to /login); never stored elsewhere.
  const [token] = useState(() => captureInvitationToken(window.location.search));
  const [busy, setBusy] = useState(false);
  const [accepted, setAccepted] = useState<Accepted | null>(null);
  const [failure, setFailure] = useState<InvitationFailure | null>(null);
  const wait = useCountdown();
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    // Strip the token from the address bar and this history entry before anything else can see it.
    removeTokenFromAddressBar();
  }, []);

  useEffect(() => {
    if (accepted || failure) headingRef.current?.focus();
  }, [accepted, failure]);

  async function handleAccept() {
    if (!token || busy || wait.active) return;
    // The previous message stays until the new outcome replaces it: clearing it now would shift the
    // button, and the second click of a double-click would land on whatever moves under the pointer.
    setBusy(true);
    try {
      // The accept response looks the same for new and existing members; the prior list tells them apart.
      const before = await listWorkspaces(request).catch(() => null);
      const workspace = await acceptInvitation(request, token);
      clearInvitationToken();
      setAccepted({ workspace, alreadyMember: before?.some((item) => item.id === workspace.id) ?? false });
    } catch (reason) {
      const next = invitationFailure(reason);
      if (isFinalFailure(next)) clearInvitationToken();
      if (next.kind === 'rateLimited') wait.start(next.retryAfterSeconds);
      setFailure(next);
    } finally {
      setBusy(false);
    }
  }

  if (!ready) {
    return (
      <AuthLayout icon={<MailIcon />} title={t('invite.title')}>
        <div className="flex items-center gap-3 rounded-xl border border-slate-200/80 bg-slate-50/75 px-4 py-4 text-sm text-slate-600" role="status">
          <LoadingSpinner className="size-5 shrink-0 text-indigo-600" />
          <span>{t('common.checkingSession')}</span>
        </div>
      </AuthLayout>
    );
  }

  if (accepted) {
    const { workspace, alreadyMember } = accepted;
    return (
      <AuthLayout
        headingRef={headingRef}
        icon={<CheckCircleIcon />}
        title={alreadyMember ? t('invite.alreadyMember') : t('invite.joined')}
        footer={<Link className={linkClass} to="/workspaces">{t('invite.allWorkspaces')}</Link>}
      >
        <div className="space-y-4">
          <FormAlert tone="success">
            {alreadyMember
              ? <>{t('invite.alreadyMemberBody')}</>
              : <>{t('invite.joinedBody')}</>}
          </FormAlert>
          <dl className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-x-4 gap-y-3 rounded-xl border border-[var(--df-border)] bg-[color-mix(in_srgb,var(--df-surface-subtle)_40%,transparent)] p-4 text-sm">
            <dt className="text-[var(--df-ink-muted)]">Workspace</dt>
            <dd className="min-w-0 break-words font-semibold text-[var(--df-ink)]">{workspace.name}</dd>
            <dt className="text-[var(--df-ink-muted)]">{t('invite.slug')}</dt>
            <dd className="font-mono-code min-w-0 truncate text-xs text-[var(--df-ink-muted)]">{workspace.slug}</dd>
            <dt className="text-[var(--df-ink-muted)]">{t('invite.role')}</dt>
            <dd><RoleBadge role={workspace.role} /></dd>
          </dl>
          <Link className={primaryLinkClass} to={`/boards?workspace=${encodeURIComponent(workspace.id)}`}>
            <span>{t('invite.open')}</span>
            <ArrowRightIcon className="size-4" />
          </Link>
        </div>
      </AuthLayout>
    );
  }

  if (!token) {
    return (
      <AuthLayout
        icon={<MailIcon />}
        title={t('invite.notFound')}
        footer={<Link className={linkClass} to={user ? '/workspaces' : '/login'}>{user ? t('invite.viewList') : t('forgot.back')}</Link>}
      >
        <div className="space-y-4">
          <FormAlert tone="error">
            {t('invite.incomplete')}
          </FormAlert>
          <Link className={secondaryLinkClass} to={user ? '/workspaces' : '/login'}>
            {user ? t('invite.goList') : t('invite.signInDevflow')}
          </Link>
        </div>
      </AuthLayout>
    );
  }

  if (!user) {
    return (
      <AuthLayout
        icon={<MailIcon />}
        title={t('invite.invitedTitle')}
        description={t('invite.invitedBody')}
      >
        <div className="space-y-3">
          <Link className={primaryLinkClass} to={loginPathWithReturnTo(ACCEPT_PATH)}>
            <span>{t('invite.signInToAccept')}</span>
            <ArrowRightIcon className="size-4" />
          </Link>
          <Link className={secondaryLinkClass} to="/register">{t('invite.createAccount')}</Link>
          <p className="text-sm leading-6 text-[var(--df-ink-secondary)]">
            {t('invite.noAccount')}
          </p>
        </div>
      </AuthLayout>
    );
  }

  const final = failure !== null && isFinalFailure(failure);
  return (
    <AuthLayout
      headingRef={headingRef}
      icon={final ? <AlertCircleIcon /> : <MailIcon />}
      title={final ? t('invite.cantAccept') : t('invite.accept')}
      description={final ? undefined : t('invite.confirmBody')}
      footer={<Link className={linkClass} to="/workspaces">{t('invite.viewList')}</Link>}
    >
      <div className="space-y-4">
        {!final && (
          <div className="flex min-w-0 items-center gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3.5">
            <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="md" />
            <div className="min-w-0 flex-1">
              <p className="truncate text-sm font-semibold text-[var(--df-ink)]">{user.fullName || t('topbar.defaultAccountName')}</p>
              <p className="break-all text-xs text-[var(--df-ink-secondary)]">{user.email}</p>
            </div>
          </div>
        )}

        {failure && (
          <FormAlert tone="error">
            {failureMessage(failure, user.email, t)}
            {(failure.kind === 'uncertain' || failure.kind === 'invalid') && (
              <>{' '}{t('invite.ifAccepted')}{' '}<Link className={linkClass} to="/workspaces">{t('invite.checkList')}</Link>.</>
            )}
          </FormAlert>
        )}

        {failure?.kind === 'emailMismatch' && (
          // Keeps the token in memory: after signing in with the invited account the user lands back here.
          <SecondaryButton className="w-full" onClick={signOut}>{t('invite.switchAccount')}</SecondaryButton>
        )}

        {!final && failure?.kind !== 'emailMismatch' && (
          <button
            type="button"
            className={primaryLinkClass}
            disabled={busy || wait.active}
            aria-busy={busy || undefined}
            onClick={() => void handleAccept()}
          >
            {busy && <LoadingSpinner className="size-4" />}
            <span>{busy ? t('invite.accepting') : wait.active ? t('verifyEmail.retryIn', { remaining: wait.remaining }) : failure ? t('common.retry') : t('invite.accept')}</span>
          </button>
        )}
      </div>
    </AuthLayout>
  );
}
