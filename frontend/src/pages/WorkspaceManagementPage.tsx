import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import {
  createWorkspaceInvitation,
  listWorkspaceInvitations,
  removeWorkspaceMember,
  revokeWorkspaceInvitation,
  transferWorkspaceOwnership,
  updateWorkspaceMemberRole,
} from '../api/authApi';
import { listWorkspaceMembers, listWorkspaces } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { workspaceManagementErrorMessage } from '../auth/authErrorMessage';
import { AuthLayout } from '../components/auth/AuthLayout';
import { FormAlert, SecondaryButton } from '../components/auth/FormControls';
import { Avatar, RoleBadge } from '../components/common/UiPrimitives';
import type { WorkspaceMember, WorkspaceMemberPage } from '../types/board';
import type { WorkspaceInvitationSummary } from '../types/auth';

type Confirmation =
  | { kind: 'changeRole'; member: WorkspaceMember; role: 'MEMBER' | 'ADMIN' }
  | { kind: 'revokeInvitation'; invitation: WorkspaceInvitationSummary }
  | { kind: 'removeMember'; member: WorkspaceMember }
  | { kind: 'transferOwner'; member: WorkspaceMember };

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
  const invitations = invitationsState?.scope === scope ? invitationsState.value : [];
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
  }, [request, scope, workspaceId, refreshEpoch]);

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
    <AuthLayout wide title="Thành viên workspace" description="Mời, quản lý vai trò và quyền sở hữu." footer={
      <Link className="text-sm font-semibold text-indigo-600" to="/workspaces">Quay lại workspace</Link>
    }>
      <div className="space-y-5">
        {error && <FormAlert tone="error">{error}</FormAlert>}
        {canManage && (
          <form onSubmit={invite} className="grid gap-2 rounded-2xl border border-slate-200 p-4 sm:grid-cols-[1fr_130px_auto] dark:border-slate-800">
            <label>
              <span className="sr-only">Email</span>
              <input value={email} onChange={(event) => setEmail(event.target.value)} type="email" required placeholder="email@team.dev"
                className="min-h-11 w-full rounded-xl border border-slate-200 px-3 text-sm outline-none focus:ring-4 focus:ring-indigo-500/15 dark:border-slate-700 dark:bg-slate-950" />
            </label>
            <select value={inviteRole} onChange={(event) => setInviteRole(event.target.value as 'MEMBER' | 'ADMIN')} disabled={!canOwnerManage}
              className="min-h-11 rounded-xl border border-slate-200 px-3 text-sm dark:border-slate-700 dark:bg-slate-950">
              <option value="MEMBER">MEMBER</option>
              {canOwnerManage && <option value="ADMIN">ADMIN</option>}
            </select>
            <button disabled={busy} className="min-h-11 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white disabled:opacity-60">Mời</button>
          </form>
        )}

        <section>
          <h2 className="text-sm font-bold">Thành viên</h2>
          <input value={query} onChange={(event) => { setQuery(event.target.value); setPage(0); }} placeholder="Tìm thành viên"
            className="mt-2 min-h-11 w-full rounded-xl border border-slate-200 px-3 text-sm dark:border-slate-700 dark:bg-slate-950" />
          <ul className="mt-3 space-y-2">
            {roster?.items.map((member) => (
              <li key={member.userId} className="flex flex-wrap items-center gap-3 rounded-xl border border-slate-200 p-3 dark:border-slate-800">
                <Avatar seed={member.userId} name={member.fullName || 'Thành viên'} avatarUrl={member.avatarUrl} size="md" />
                <div className="min-w-0 flex-1"><p className="truncate text-sm font-semibold">{member.fullName || 'Thành viên'}</p><RoleBadge role={member.role ?? 'MEMBER'} /></div>
                {canOwnerManage && member.role !== 'OWNER' && member.userId !== user?.id && (
                  <>
                    <button type="button" onClick={() => {
                      setDialogError(null);
                      setConfirmation({ kind: 'changeRole', member, role: member.role === 'ADMIN' ? 'MEMBER' : 'ADMIN' });
                    }} className="min-h-9 rounded-lg border px-3 text-xs font-semibold">{member.role === 'ADMIN' ? 'Chuyển thành Member' : 'Thăng Admin'}</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'removeMember', member }); }} className="min-h-9 rounded-lg border border-rose-300 px-3 text-xs font-semibold text-rose-700">Xoá</button>
                    <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'transferOwner', member }); }} className="min-h-9 rounded-lg border px-3 text-xs font-semibold">Chuyển owner</button>
                  </>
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
          <section>
            <h2 className="text-sm font-bold">Lời mời đang chờ</h2>
            <ul className="mt-3 space-y-2">
              {invitations.map((invitation) => (
                <li key={invitation.id} className="flex items-center gap-3 rounded-xl border border-slate-200 p-3 dark:border-slate-800">
                  <span className="min-w-0 flex-1 truncate text-sm">{invitation.email}</span><RoleBadge role={invitation.role} />
                  <button type="button" onClick={() => { setDialogError(null); setConfirmation({ kind: 'revokeInvitation', invitation }); }} className="min-h-9 rounded-lg border border-rose-300 px-3 text-xs font-semibold text-rose-700">Thu hồi</button>
                </li>
              ))}
            </ul>
          </section>
        )}
      </div>

      {confirmation && (
        <dialog ref={dialogRef} onCancel={(event) => { event.preventDefault(); cancel(); }} className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md rounded-2xl border bg-white p-5 dark:bg-slate-900">
          <h2 className="font-bold">Xác nhận thao tác?</h2>
          <p className="mt-2 text-sm text-slate-600">
            {confirmation.kind === 'changeRole' ? `Đổi vai trò cho ${confirmation.member.fullName || 'thành viên'} thành ${confirmation.role}?`
              : confirmation.kind === 'revokeInvitation' ? `Thu hồi lời mời tới ${confirmation.invitation.email}?`
                : confirmation.kind === 'removeMember' ? `Xoá ${confirmation.member.fullName || 'thành viên'} khỏi workspace?`
                  : `Chuyển quyền owner cho ${confirmation.member.fullName || 'thành viên'}?`}
          </p>
          {dialogError && <div className="mt-3"><FormAlert tone="error">{dialogError}</FormAlert></div>}
          <div className="mt-4 flex justify-end gap-2">
            <button type="button" onClick={cancel} disabled={busy} className="min-h-10 rounded-xl border px-4 text-sm">Huỷ</button>
            <button type="button" onClick={confirm} disabled={busy} className="min-h-10 rounded-xl bg-rose-600 px-4 text-sm font-semibold text-white disabled:opacity-60">Xác nhận</button>
          </div>
        </dialog>
      )}
    </AuthLayout>
  );
}
