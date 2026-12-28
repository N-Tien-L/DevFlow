import { WorkspaceListContext } from '../components/layout/workspaceList';
import { useContext, useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import {
  createWorkspaceInvitation,
  listWorkspaceInvitations,
  removeWorkspaceMember,
  revokeWorkspaceInvitation,
  transferWorkspaceOwnership,
  updateWorkspaceMemberRole,
} from '../api/authApi';
import { listWorkspaceMembers } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { workspaceManagementErrorMessage } from '../auth/authErrorMessage';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton, linkClass, primaryButtonClass, primaryLinkClass, secondaryButtonClass } from '../components/auth/FormControls';
import { MailIcon, RefreshIcon, UserPlusIcon, UsersIcon } from '../components/common/Icons';
import { Panel } from '../components/common/Panel';
import { Avatar, Badge, RoleBadge } from '../components/common/UiPrimitives';
import type { WorkspaceMember, WorkspaceMemberPage } from '../types/board';
import type { WorkspaceInvitationSummary } from '../types/auth';
import { translate } from '../i18n/translate';
import { useI18n, type MessageKey } from '../i18n/I18nProvider';

type Confirmation =
  | { kind: 'changeRole'; member: WorkspaceMember; role: 'MEMBER' | 'ADMIN' }
  | { kind: 'revokeInvitation'; invitation: WorkspaceInvitationSummary }
  | { kind: 'removeMember'; member: WorkspaceMember }
  | { kind: 'transferOwner'; member: WorkspaceMember };

const confirmationTitles: Record<Confirmation['kind'], MessageKey> = {
  changeRole: 'members.confirmRole',
  revokeInvitation: 'members.confirmRevoke',
  removeMember: 'members.confirmRemove',
  transferOwner: 'members.confirmTransfer',
};

const rowButtonClass =
  'min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)]';

type Scoped<T> = { scope: string; value: T };

export default function WorkspaceManagementPage() {
  const { t } = useI18n();
  const { workspaceId = '' } = useParams();
  const { request, user } = useAuth();
  const scope = `${user?.id ?? ''}:${workspaceId}`;
  const [roleState, setRoleState] = useState<Scoped<string | null> | null>(null);
  const [membersState, setMembersState] = useState<Scoped<{
    query: string;
    page: number;
    data: WorkspaceMemberPage;
  }> | null>(null);
  const [invitationsState, setInvitationsState] = useState<Scoped<WorkspaceInvitationSummary[]> | null>(null);
  const [page, setPage] = useState(0);
  const [query, setQuery] = useState('');
  const [email, setEmail] = useState('');
  const [inviteRole, setInviteRole] = useState<'MEMBER' | 'ADMIN'>('MEMBER');
  const [error, setError] = useState<string | null>(null);
  // Each list clears its own error when it is read again.
  const [loadErrors, setLoadErrors] = useState<Partial<Record<'role' | 'members' | 'invitations', string>>>({});
  const [dialogError, setDialogError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [confirmation, setConfirmation] = useState<Confirmation | null>(null);
  const [refreshEpoch, setRefreshEpoch] = useState(0);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const pendingMutation = useRef<AbortController | null>(null);
  const currentScope = useRef(scope);
  currentScope.current = scope;

  const role = roleState?.scope === scope ? roleState.value : null;
  const roster = membersState?.scope === scope &&
      membersState.value.query === query && membersState.value.page === page
    ? membersState.value.data
    : null;
  const invitations = invitationsState?.scope === scope ? invitationsState.value : null;
  const canManage = role === 'OWNER' || role === 'ADMIN';
  const canOwnerManage = role === 'OWNER';
  const loadMessages = [...new Set(Object.values(loadErrors).filter((message) => message !== undefined))];

  useEffect(() => {
    setRoleState(null);
    setMembersState(null);
    setInvitationsState(null);
    setError(null);
    setLoadErrors({});
    setDialogError(null);
    setConfirmation(null);
    setBusy(false);
    setEmail('');
    setInviteRole('MEMBER');
    setPage(0);
    setQuery('');
    return () => pendingMutation.current?.abort();
  }, [scope]);

  useEffect(() => {
    if (!canOwnerManage) setInviteRole('MEMBER');
  }, [canOwnerManage]);

  const listWorkspaces = useContext(WorkspaceListContext);
  useEffect(() => {
    const controller = new AbortController();
    setRoleState(null);
    setLoadErrors((current) => ({ ...current, role: undefined }));
    listWorkspaces(request, controller.signal).then((workspaces) => {
      if (!controller.signal.aborted) {
        setRoleState({
          scope,
          value: workspaces.find((workspace) => workspace.id === workspaceId)?.role ?? null,
        });
      }
    }).catch((reason: unknown) => {
      if (controller.signal.aborted) return;
      const message = workspaceManagementErrorMessage(reason, translate('members.roleFailed'));
      setLoadErrors((current) => ({ ...current, role: message }));
    });
    return () => controller.abort();
  }, [listWorkspaces, request, scope, workspaceId, refreshEpoch]);

  useEffect(() => {
    const controller = new AbortController();
    setMembersState(null);
    setLoadErrors((current) => ({ ...current, members: undefined }));
    listWorkspaceMembers(request, workspaceId, query, page, controller.signal).then((data) => {
      if (!controller.signal.aborted) setMembersState({ scope, value: { query, page, data } });
    }).catch((reason: unknown) => {
      if (controller.signal.aborted) return;
      const message = workspaceManagementErrorMessage(reason, translate('members.listFailed'));
      setLoadErrors((current) => ({ ...current, members: message }));
    });
    return () => controller.abort();
  }, [request, scope, workspaceId, query, page, refreshEpoch]);

  useEffect(() => {
    const controller = new AbortController();
    setInvitationsState(null);
    setLoadErrors((current) => ({ ...current, invitations: undefined }));
    if (!canManage) return () => controller.abort();
    listWorkspaceInvitations(request, workspaceId, controller.signal).then((data) => {
      if (!controller.signal.aborted) setInvitationsState({ scope, value: data });
    }).catch((reason: unknown) => {
      if (controller.signal.aborted) return;
      const message = workspaceManagementErrorMessage(reason, translate('members.invitesFailed'));
      setLoadErrors((current) => ({ ...current, invitations: message }));
    });
    return () => controller.abort();
  }, [request, scope, workspaceId, canManage, refreshEpoch]);

  useEffect(() => {
    if (confirmation && dialogRef.current && !dialogRef.current.open) dialogRef.current.showModal();
  }, [confirmation]);

  function reload() {
    setRefreshEpoch((value) => value + 1);
  }

  async function invite(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canManage || busy) return;
    setBusy(true);
    setError(null);
    const controller = new AbortController();
    pendingMutation.current = controller;
    try {
      await createWorkspaceInvitation(request, workspaceId, email, inviteRole, controller.signal);
      if (controller.signal.aborted || currentScope.current !== scope) return;
      setEmail('');
      reload();
    } catch (reason) {
      if (!controller.signal.aborted && currentScope.current === scope) {
        setError(workspaceManagementErrorMessage(reason, t('members.inviteFailed')));
      }
    } finally {
      if (pendingMutation.current === controller) pendingMutation.current = null;
      if (!controller.signal.aborted && currentScope.current === scope) setBusy(false);
    }
  }

  async function confirm() {
    if (!confirmation || busy) return;
    setBusy(true);
    setDialogError(null);
    setError(null);
    const controller = new AbortController();
    pendingMutation.current = controller;
    try {
      switch (confirmation.kind) {
        case 'changeRole':
          await updateWorkspaceMemberRole(request, workspaceId, confirmation.member.userId, confirmation.role, controller.signal);
          break;
        case 'revokeInvitation':
          await revokeWorkspaceInvitation(request, workspaceId, confirmation.invitation.id, controller.signal);
          break;
        case 'removeMember':
          await removeWorkspaceMember(request, workspaceId, confirmation.member.userId, controller.signal);
          break;
        case 'transferOwner':
          await transferWorkspaceOwnership(request, workspaceId, confirmation.member.userId, controller.signal);
          break;
      }
      if (controller.signal.aborted || currentScope.current !== scope) return;
      dialogRef.current?.close();
      setConfirmation(null);
      reload();
    } catch (reason) {
      if (!controller.signal.aborted && currentScope.current === scope) {
        setDialogError(workspaceManagementErrorMessage(reason, t('members.actionFailed')));
      }
    } finally {
      if (pendingMutation.current === controller) pendingMutation.current = null;
      if (!controller.signal.aborted && currentScope.current === scope) setBusy(false);
    }
  }

  function cancel() {
    if (busy) return;
    dialogRef.current?.close();
    setConfirmation(null);
    setDialogError(null);
  }

  return (
    <SettingsPage
      section="members"
      title={t('members.title')}
      description={(
        <div className="flex flex-wrap items-center gap-2">
          <span>{t('members.subtitle')}</span>
          {role && <RoleBadge role={role} />}
        </div>
      )}
      action={(
        <div className="flex flex-wrap items-center gap-3">
          {canManage && (
            <Link className={linkClass} to={`/workspaces/${workspaceId}/settings`}>
              {t('workspaceSettings.title')}
            </Link>
          )}
          {canManage && (
            <Link className={linkClass} to={`/workspaces/${workspaceId}/audit-logs`}>
              {t('workspaceSettings.navAudit')}
            </Link>
          )}
          <Link className={linkClass} to="/workspaces">{t('workspaceSettings.back')}</Link>
        </div>
      )}
    >
      <div className="space-y-5">
        {error && <FormAlert tone="error">{error}</FormAlert>}
        {loadMessages.length > 0 && (
          <div className="space-y-3">
            {loadMessages.map((message) => <FormAlert key={message} tone="error">{message}</FormAlert>)}
            <SecondaryButton onClick={reload}>
              <RefreshIcon className="size-4" />
              <span>{t('common.retry')}</span>
            </SecondaryButton>
          </div>
        )}
        {canManage && (
          <Panel id="invite-member-heading" icon={<UserPlusIcon />} title={t('members.inviteTitle')}>
            <form onSubmit={invite} className="grid items-end gap-3 sm:grid-cols-[minmax(0,1fr)_8rem_auto]">
              <label className="block min-w-0 text-sm font-semibold">
                Email
                <input value={email} onChange={(event) => setEmail(event.target.value)} type="email" required placeholder="email@team.dev"
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm" />
              </label>
              <label className="block min-w-0 text-sm font-semibold">
                {t('members.role')}
                <select value={inviteRole} onChange={(event) => setInviteRole(event.target.value as 'MEMBER' | 'ADMIN')} disabled={!canOwnerManage}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm focus-visible:outline-2 focus-visible:outline-indigo-500">
                  <option value="MEMBER">{t('shell.member')}</option>
                  {canOwnerManage && <option value="ADMIN">{t('members.admin')}</option>}
                </select>
              </label>
              <button disabled={busy} className={primaryButtonClass}>{t('members.invite')}</button>
            </form>
          </Panel>
        )}

        <Panel
          id="workspace-roster-heading"
          icon={<UsersIcon />}
          title={t('shell.members')}
          description={roster ? t('members.count', { count: roster.totalElements }) : undefined}
          aside={(
            <input value={query} onChange={(event) => { setQuery(event.target.value); setPage(0); }}
              aria-label={t('members.search')} placeholder={t('members.search')}
              className="min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:w-64 sm:text-sm" />
          )}
        >
          {!roster && !loadErrors.members && <p role="status" className="text-sm text-[var(--df-ink-muted)]">{t('members.loading')}</p>}
          {roster?.items.length === 0 && <p className="text-sm text-[var(--df-ink-muted)]">{t('members.notFound')}</p>}
          <ul className="divide-y divide-[var(--df-border)] border-t border-[var(--df-border)] empty:hidden">
            {roster?.items.map((member) => (
              <li key={member.userId} className="flex flex-wrap items-center gap-3 py-3">
                <Avatar seed={member.userId} name={member.fullName || t('shell.member')} avatarUrl={member.avatarUrl} size="md" />
                <div className="flex min-w-0 flex-1 flex-wrap items-center gap-x-2.5 gap-y-1"><p className="min-w-0 truncate text-sm font-semibold">{member.fullName || t('shell.member')}</p><RoleBadge role={member.role ?? 'MEMBER'} /></div>
                {canOwnerManage && member.role !== 'OWNER' && member.userId !== user?.id && (
                  <div className="flex w-full flex-wrap gap-2 md:w-auto">
                    <button type="button" onClick={() => {
                      setDialogError(null);
                      setConfirmation({ kind: 'changeRole', member, role: member.role === 'ADMIN' ? 'MEMBER' : 'ADMIN' });
                    }} className={rowButtonClass}>{member.role === 'ADMIN' ? t('members.demote') : t('members.promote')}</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'removeMember', member }); }} className={`${rowButtonClass} text-[var(--destructive)]!`}>{t('members.remove')}</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'transferOwner', member }); }} className={rowButtonClass}>{t('members.transfer')}</button>
                  </div>
                )}
              </li>
            ))}
          </ul>
          {roster && roster.totalPages > 1 && (
            <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--df-border)] pt-4">
              <SecondaryButton disabled={page === 0} onClick={() => setPage(page - 1)}>{t('audit.prev')}</SecondaryButton>
              <span className="text-sm text-[var(--df-ink-muted)] tabular-nums">{page + 1} / {roster.totalPages}</span>
              <SecondaryButton disabled={page + 1 >= roster.totalPages} onClick={() => setPage(page + 1)}>{t('common.nextPage')}</SecondaryButton>
            </div>
          )}
        </Panel>

        {canManage && (
          <Panel
            id="pending-invitations-heading"
            icon={<MailIcon />}
            title={t('members.pending')}
            aside={invitations && invitations.length > 0 && <Badge tone="neutral">{invitations.length}</Badge>}
          >
            {!invitations && !loadErrors.invitations && <p role="status" className="text-sm text-[var(--df-ink-muted)]">{t('members.loadingInvites')}</p>}
            {invitations?.length === 0 && <p className="text-sm text-[var(--df-ink-muted)]">{t('members.noInvites')}</p>}
            <ul className="divide-y divide-[var(--df-border)] border-t border-[var(--df-border)] empty:hidden">
              {invitations?.map((invitation) => (
                <li key={invitation.id} className="flex flex-wrap items-center gap-3 py-3">
                  <span className="w-full min-w-0 break-all text-sm sm:w-auto sm:flex-1">{invitation.email}</span><RoleBadge role={invitation.role} />
                  <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'revokeInvitation', invitation }); }} className={`${rowButtonClass} text-[var(--destructive)]!`}>{t('members.revoke')}</button>
                </li>
              ))}
            </ul>
          </Panel>
        )}
      </div>

      {confirmation && (
        <dialog aria-labelledby="workspace-confirm-heading" aria-describedby="workspace-confirm-description" ref={dialogRef} onCancel={(event) => { event.preventDefault(); cancel(); }} className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)]">
          <h2 id="workspace-confirm-heading" className="text-lg font-bold">{t(confirmationTitles[confirmation.kind])}</h2>
          <p id="workspace-confirm-description" className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">
            {confirmation.kind === 'changeRole' ? t('members.roleBody', { name: confirmation.member.fullName || t('members.wordMember'), role: confirmation.role === 'MEMBER' ? t('members.wordMember') : t('members.wordAdmin') })
              : confirmation.kind === 'revokeInvitation' ? t('members.revokeBody', { email: confirmation.invitation.email })
                : confirmation.kind === 'removeMember' ? t('members.removeBody', { name: confirmation.member.fullName || t('members.wordMember') })
                  : t('members.transferBody', { name: confirmation.member.fullName || t('members.chosenMember') })}
          </p>
          {dialogError && <div className="mt-3"><FormAlert tone="error">{dialogError}</FormAlert></div>}
          <div className="mt-5 flex flex-wrap justify-end gap-2">
            <button type="button" onClick={cancel} disabled={busy} className={secondaryButtonClass}>{t('workspaceSettings.deleteDialogCancel')}</button>
            <button type="button" onClick={confirm} disabled={busy} className={confirmation.kind === 'changeRole' ? primaryLinkClass : 'min-h-11 rounded-lg bg-rose-700 px-4 text-sm font-semibold text-white hover:bg-rose-800 disabled:opacity-60'}>
              {busy ? t('members.processing') : t('members.confirm')}
            </button>
          </div>
        </dialog>
      )}
    </SettingsPage>
  );
}
