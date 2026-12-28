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
import { FormAlert, SecondaryButton, linkClass, primaryLinkClass } from '../components/auth/FormControls';
import { Avatar, RoleBadge } from '../components/common/UiPrimitives';
import type { WorkspaceMember, WorkspaceMemberPage } from '../types/board';
import type { WorkspaceInvitationSummary } from '../types/auth';
import { isFeatureAvailable } from '../config/features';

type Confirmation =
  | { kind: 'changeRole'; member: WorkspaceMember; role: 'MEMBER' | 'ADMIN' }
  | { kind: 'revokeInvitation'; invitation: WorkspaceInvitationSummary }
  | { kind: 'removeMember'; member: WorkspaceMember }
  | { kind: 'transferOwner'; member: WorkspaceMember };

const confirmationTitles: Record<Confirmation['kind'], string> = {
  changeRole: 'Đổi vai trò thành viên?',
  revokeInvitation: 'Thu hồi lời mời?',
  removeMember: 'Xoá thành viên khỏi workspace?',
  transferOwner: 'Chuyển quyền sở hữu?',
};

type Scoped<T> = { scope: string; value: T };

export default function WorkspaceManagementPage() {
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

  useEffect(() => {
    setRoleState(null);
    setMembersState(null);
    setInvitationsState(null);
    setError(null);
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
    listWorkspaces(request, controller.signal).then((workspaces) => {
      if (!controller.signal.aborted) {
        setRoleState({
          scope,
          value: workspaces.find((workspace) => workspace.id === workspaceId)?.role ?? null,
        });
      }
    }).catch((reason: unknown) => {
      if (!controller.signal.aborted) setError(workspaceManagementErrorMessage(reason, 'Không tải được vai trò workspace.'));
    });
    return () => controller.abort();
  }, [listWorkspaces, request, scope, workspaceId, refreshEpoch]);

  useEffect(() => {
    const controller = new AbortController();
    setMembersState(null);
    listWorkspaceMembers(request, workspaceId, query, page, controller.signal).then((data) => {
      if (!controller.signal.aborted) setMembersState({ scope, value: { query, page, data } });
    }).catch((reason: unknown) => {
      if (!controller.signal.aborted) setError(workspaceManagementErrorMessage(reason, 'Không tải được danh sách thành viên.'));
    });
    return () => controller.abort();
  }, [request, scope, workspaceId, query, page, refreshEpoch]);

  useEffect(() => {
    const controller = new AbortController();
    setInvitationsState(null);
    if (!canManage) return () => controller.abort();
    listWorkspaceInvitations(request, workspaceId, controller.signal).then((data) => {
      if (!controller.signal.aborted) setInvitationsState({ scope, value: data });
    }).catch((reason: unknown) => {
      if (!controller.signal.aborted) setError(workspaceManagementErrorMessage(reason, 'Không tải được danh sách lời mời.'));
    });
    return () => controller.abort();
  }, [request, scope, workspaceId, canManage, refreshEpoch]);

  useEffect(() => {
    if (confirmation && dialogRef.current && !dialogRef.current.open) dialogRef.current.showModal();
  }, [confirmation]);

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
      setRefreshEpoch((value) => value + 1);
    } catch (reason) {
      if (!controller.signal.aborted && currentScope.current === scope) {
        setError(workspaceManagementErrorMessage(reason, 'Không gửi được lời mời.'));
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
      setRefreshEpoch((value) => value + 1);
    } catch (reason) {
      if (!controller.signal.aborted && currentScope.current === scope) {
        setDialogError(workspaceManagementErrorMessage(reason, 'Thao tác quản lý workspace thất bại.'));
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
      title="Thành viên workspace"
      description={(
        <div className="flex flex-wrap items-center gap-2">
          <span>Mời thành viên và quản lý vai trò trong workspace.</span>
          {role && <RoleBadge role={role} />}
        </div>
      )}
      action={(
        <div className="flex flex-wrap items-center gap-3">
          {canManage && (
            <Link className={linkClass} to={`/workspaces/${workspaceId}/settings`}>
              Cài đặt workspace
            </Link>
          )}
          {canManage && isFeatureAvailable('auditLog') && (
            <Link className={linkClass} to={`/workspaces/${workspaceId}/audit-logs`}>
              Nhật ký kiểm toán
            </Link>
          )}
          <Link className={linkClass} to="/workspaces">Quay lại workspace</Link>
        </div>
      )}
    >
      <div className="space-y-5">
        {error && <FormAlert tone="error">{error}</FormAlert>}
        {canManage && (
          <section aria-labelledby="invite-member-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
            <h2 id="invite-member-heading" className="text-base font-bold">Mời thành viên</h2>
            <form onSubmit={invite} className="mt-3 grid items-end gap-3 sm:grid-cols-[minmax(0,1fr)_8rem_auto]">
              <label className="block min-w-0 text-sm font-semibold">
                Email
                <input value={email} onChange={(event) => setEmail(event.target.value)} type="email" required placeholder="email@team.dev"
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm" />
              </label>
              <label className="block min-w-0 text-sm font-semibold">
                Vai trò
                <select value={inviteRole} onChange={(event) => setInviteRole(event.target.value as 'MEMBER' | 'ADMIN')} disabled={!canOwnerManage}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm focus-visible:outline-2 focus-visible:outline-indigo-500">
                  <option value="MEMBER">Thành viên</option>
                  {canOwnerManage && <option value="ADMIN">Quản trị viên</option>}
                </select>
              </label>
              <button disabled={busy} className={primaryLinkClass}>Mời</button>
            </form>
          </section>
        )}

        <section aria-labelledby="workspace-roster-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 id="workspace-roster-heading" className="text-base font-bold">Thành viên</h2>
            <input value={query} onChange={(event) => { setQuery(event.target.value); setPage(0); }}
              aria-label="Tìm thành viên" placeholder="Tìm thành viên"
              className="min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:max-w-xs sm:text-sm" />
          </div>
          {!roster && !error && <p role="status" className="mt-3 text-sm text-[var(--df-ink-muted)]">Đang tải danh sách thành viên…</p>}
          {roster?.items.length === 0 && <p className="mt-3 text-sm text-[var(--df-ink-muted)]">Không tìm thấy thành viên.</p>}
          <ul className="mt-3 divide-y divide-[var(--df-border)]">
            {roster?.items.map((member) => (
              <li key={member.userId} className="flex flex-wrap items-center gap-3 py-3">
                <Avatar seed={member.userId} name={member.fullName || 'Thành viên'} avatarUrl={member.avatarUrl} size="md" />
                <div className="min-w-0 flex-1"><p className="truncate text-sm font-semibold">{member.fullName || 'Thành viên'}</p><RoleBadge role={member.role ?? 'MEMBER'} /></div>
                {canOwnerManage && member.role !== 'OWNER' && member.userId !== user?.id && (
                  <div className="flex w-full flex-wrap gap-2 md:w-auto">
                    <button type="button" onClick={() => {
                      setDialogError(null);
                      setConfirmation({ kind: 'changeRole', member, role: member.role === 'ADMIN' ? 'MEMBER' : 'ADMIN' });
                    }} className="min-h-9 rounded-lg border border-[var(--df-border)] px-3 text-xs font-semibold hover:bg-[var(--df-surface-subtle)]">{member.role === 'ADMIN' ? 'Chuyển thành Member' : 'Thăng Admin'}</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'removeMember', member }); }} className="min-h-9 rounded-lg border border-rose-300 px-3 text-xs font-semibold text-rose-700 hover:bg-rose-50 dark:border-rose-500/40 dark:text-rose-300 dark:hover:bg-rose-500/10">Xoá</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'transferOwner', member }); }} className="min-h-9 rounded-lg border border-[var(--df-border)] px-3 text-xs font-semibold hover:bg-[var(--df-surface-subtle)]">Chuyển owner</button>
                  </div>
                )}
              </li>
            ))}
          </ul>
          {roster && roster.totalPages > 1 && (
            <div className="mt-3 flex gap-2">
              <SecondaryButton disabled={page === 0} onClick={() => setPage(page - 1)}>Trang trước</SecondaryButton>
              <SecondaryButton disabled={page + 1 >= roster.totalPages} onClick={() => setPage(page + 1)}>Trang sau</SecondaryButton>
            </div>
          )}
        </section>

        {canManage && (
          <section aria-labelledby="pending-invitations-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
            <h2 id="pending-invitations-heading" className="text-base font-bold">Lời mời đang chờ</h2>
            {!invitations && !error && <p role="status" className="mt-3 text-sm text-[var(--df-ink-muted)]">Đang tải lời mời…</p>}
            {invitations?.length === 0 && <p className="mt-3 text-sm text-[var(--df-ink-muted)]">Không có lời mời đang chờ.</p>}
            <ul className="mt-3 divide-y divide-[var(--df-border)]">
              {invitations?.map((invitation) => (
                <li key={invitation.id} className="flex flex-wrap items-center gap-3 py-3">
                  <span className="w-full min-w-0 break-all text-sm sm:w-auto sm:flex-1">{invitation.email}</span><RoleBadge role={invitation.role} />
                  <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'revokeInvitation', invitation }); }} className="min-h-9 rounded-lg border border-rose-300 px-3 text-xs font-semibold text-rose-700 hover:bg-rose-50 dark:border-rose-500/40 dark:text-rose-300 dark:hover:bg-rose-500/10">Thu hồi</button>
                </li>
              ))}
            </ul>
          </section>
        )}
      </div>

      {confirmation && (
        <dialog aria-labelledby="workspace-confirm-heading" aria-describedby="workspace-confirm-description" ref={dialogRef} onCancel={(event) => { event.preventDefault(); cancel(); }} className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)]">
          <h2 id="workspace-confirm-heading" className="text-lg font-bold">{confirmationTitles[confirmation.kind]}</h2>
          <p id="workspace-confirm-description" className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">
            {confirmation.kind === 'changeRole' ? `Đổi vai trò cho ${confirmation.member.fullName || 'thành viên'} thành ${confirmation.role === 'MEMBER' ? 'thành viên' : 'quản trị viên'}?`
              : confirmation.kind === 'revokeInvitation' ? `Thu hồi lời mời tới ${confirmation.invitation.email}?`
                : confirmation.kind === 'removeMember' ? `Xoá ${confirmation.member.fullName || 'thành viên'} khỏi workspace?`
                  : `Bạn sẽ không còn sở hữu workspace này. Chủ sở hữu mới là ${confirmation.member.fullName || 'thành viên đã chọn'}.`}
          </p>
          {dialogError && <div className="mt-3"><FormAlert tone="error">{dialogError}</FormAlert></div>}
          <div className="mt-5 flex flex-wrap justify-end gap-2">
            <button type="button" onClick={cancel} disabled={busy} className="min-h-10 rounded-lg border border-[var(--df-border)] px-4 text-sm">Huỷ</button>
            <button type="button" onClick={confirm} disabled={busy} className={confirmation.kind === 'changeRole' ? primaryLinkClass : 'min-h-11 rounded-lg bg-rose-700 px-4 text-sm font-semibold text-white hover:bg-rose-800 disabled:opacity-60'}>
              {busy ? 'Đang xử lý…' : 'Xác nhận'}
            </button>
          </div>
        </dialog>
      )}
    </SettingsPage>
  );
}
