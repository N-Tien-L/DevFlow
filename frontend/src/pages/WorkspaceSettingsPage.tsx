import { useEffect, useRef, useState, type FormEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { listBoards, listWorkspaces } from '../api/boardApi';
import {
  deleteWorkspace,
  getWorkspaceSettings,
  updateWorkspaceSettings,
} from '../api/workspaceSettingsApi';
import { fieldErrors, hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { clearWorkspacePreference } from '../board/workspacePreference';
import { removeWorkspacePullRequests } from '../stores/taskPullRequestCache';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SubmitButton, linkClass } from '../components/auth/FormControls';
import { LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
import { useI18n } from '../i18n/I18nProvider';
import { activeBoardsOf } from '../board/workspaceDefaultBoard';
import { ApiError, type BoardSummary } from '../types/board';
import type { UpdateWorkspaceSettingsPatch, WorkspaceSettingsResponse } from '../types/audit';

type LoadState =
  | { kind: 'loading' }
  | { kind: 'forbidden' }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; settings: WorkspaceSettingsResponse };

const NAME_MAX = 100;

function normalizeNfc(value: string): string {
  return value.normalize('NFC');
}

function visibleLength(value: string): number {
  return normalizeNfc(value).trim().length;
}

export default function WorkspaceSettingsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { request, user, sessionGeneration } = useAuth();
  const { t } = useI18n();
  const navigate = useNavigate();
  const scope = `${user?.id ?? ''}:${workspaceId}:${sessionGeneration}`;

  const [state, setState] = useState<LoadState>({ kind: 'loading' });
  const [role, setRole] = useState<string | null>(null);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [nameDraft, setNameDraft] = useState('');
  const [defaultBoardDraft, setDefaultBoardDraft] = useState('');
  const [baselineName, setBaselineName] = useState('');
  const [baselineBoardId, setBaselineBoardId] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);
  const [boardError, setBoardError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [dialogOpen, setDialogOpen] = useState(false);
  const [confirmationName, setConfirmationName] = useState('');
  const [dialogError, setDialogError] = useState<string | null>(null);
  const [deleting, setDeleting] = useState(false);

  const dialogRef = useRef<HTMLDialogElement>(null);
  const deleteInputRef = useRef<HTMLInputElement>(null);
  const pendingMutation = useRef<AbortController | null>(null);
  const deletingRef = useRef(false);
  const savingRef = useRef(false);
  const deleteTriggerRef = useRef<HTMLButtonElement>(null);
  const currentScope = useRef(scope);
  currentScope.current = scope;

  useEffect(() => {
    let active = true;
    const controller = new AbortController();
    setState({ kind: 'loading' });
    setRole(null);
    setBoards([]);
    setNameDraft('');
    setDefaultBoardDraft('');
    setBaselineName('');
    setBaselineBoardId('');
    setNameError(null);
    setBoardError(null);
    setFormError(null);
    setSuccess(null);
    setDialogOpen(false);
    setConfirmationName('');
    setDialogError(null);
    setDeleting(false);
    deletingRef.current = false;
    savingRef.current = false;

    (async () => {
      try {
        const workspaces = await listWorkspaces(request, controller.signal);
        if (!active || controller.signal.aborted) return;
        setRole(workspaces.find((workspace) => workspace.id === workspaceId)?.role ?? null);
      } catch {
        // The settings endpoint below is the authority; a failed role lookup still lets the server decide.
      }
    })();

    getWorkspaceSettings(request, workspaceId, controller.signal).then((settings) => {
      if (!active || controller.signal.aborted) return;
      setState({ kind: 'ready', settings });
      const boardId = settings.defaultBoardId ?? '';
      setNameDraft(settings.name);
      setDefaultBoardDraft(boardId);
      setBaselineName(settings.name);
      setBaselineBoardId(boardId);
    }).catch((reason: unknown) => {
      if (!active || controller.signal.aborted) return;
      if (reason instanceof ApiError && reason.status === 403) {
        setState({ kind: 'forbidden' });
        return;
      }
      setState({ kind: 'error', message: workspaceSettingsErrorMessage(reason, t('workspaceSettings.loadError'), t) });
    });

    return () => {
      active = false;
      controller.abort();
      pendingMutation.current?.abort();
      pendingMutation.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [request, workspaceId, sessionGeneration, scope]);

  useEffect(() => {
    if (state.kind !== 'ready') return undefined;
    const controller = new AbortController();
    listBoards(request, workspaceId, 0, controller.signal).then((page) => {
      if (controller.signal.aborted) return;
      setBoards(activeBoardsOf(page.items));
    }).catch(() => {
      if (!controller.signal.aborted) setBoards([]);
    });
    return () => controller.abort();
  }, [request, workspaceId, state.kind]);

  useEffect(() => {
    if (!dialogOpen) return;
    const dialog = dialogRef.current;
    if (dialog && !dialog.open) dialog.showModal();
    deleteInputRef.current?.focus();
  }, [dialogOpen]);

  const settings = state.kind === 'ready' ? state.settings : null;
  const nameChanged = settings !== null && normalizeNfc(nameDraft) !== normalizeNfc(baselineName);
  const boardChanged = settings !== null && defaultBoardDraft !== baselineBoardId;
  const hasChanges = nameChanged || boardChanged;
  const canDelete = role === 'OWNER';

  const confirmationMatches = settings !== null
    && confirmationName.length > 0
    && normalizeNfc(confirmationName) === normalizeNfc(settings.name);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!settings || savingRef.current || !hasChanges) return;
    const trimmed = normalizeNfc(nameDraft).trim();
    if (nameChanged && (visibleLength(nameDraft) === 0 || trimmed.length > NAME_MAX)) {
      setNameError(t('workspaceSettings.nameError'));
      return;
    }
    setNameError(null);
    setBoardError(null);
    setFormError(null);
    setSuccess(null);
    const patch: UpdateWorkspaceSettingsPatch = {};
    if (nameChanged) patch.name = nameDraft;
    if (boardChanged) patch.defaultBoardId = defaultBoardDraft === '' ? null : defaultBoardDraft;
    if (Object.keys(patch).length === 0) return;

    savingRef.current = true;
    setSaving(true);
    const controller = new AbortController();
    pendingMutation.current = controller;
    try {
      const updated = await updateWorkspaceSettings(request, workspaceId, patch, controller.signal);
      if (controller.signal.aborted || currentScope.current !== scope) return;
      setState({ kind: 'ready', settings: updated });
      const boardId = updated.defaultBoardId ?? '';
      setNameDraft(updated.name);
      setDefaultBoardDraft(boardId);
      setBaselineName(updated.name);
      setBaselineBoardId(boardId);
      setSuccess(t('workspaceSettings.saved'));
    } catch (reason) {
      if (controller.signal.aborted || currentScope.current !== scope) return;
      if (reason instanceof ApiError && reason.status === 403) {
        setFormError(t('workspaceSettings.forbiddenDescription'));
        return;
      }
      const errors = fieldErrors(reason);
      if (errors.name) setNameError(errors.name);
      if (errors.defaultBoardId) setBoardError(errors.defaultBoardId);
      setFormError(workspaceSettingsErrorMessage(reason, t('workspaceSettings.updateError'), t));
    } finally {
      if (pendingMutation.current === controller) pendingMutation.current = null;
      savingRef.current = false;
      if (!controller.signal.aborted && currentScope.current === scope) setSaving(false);
    }
  }

  function openDeleteDialog() {
    if (!canDelete || deletingRef.current) return;
    setConfirmationName('');
    setDialogError(null);
    setDialogOpen(true);
  }

  function restoreDeleteTriggerFocus() {
    const trigger = deleteTriggerRef.current;
    if (trigger && trigger.isConnected) trigger.focus();
  }

  function closeDeleteDialog() {
    if (deletingRef.current) return;
    dialogRef.current?.close();
    setDialogOpen(false);
    setConfirmationName('');
    setDialogError(null);
    restoreDeleteTriggerFocus();
  }

  async function confirmDelete() {
    if (!settings || !canDelete || deletingRef.current || !confirmationMatches) return;
    deletingRef.current = true;
    setDeleting(true);
    setDialogError(null);
    const controller = new AbortController();
    pendingMutation.current = controller;
    const targetWorkspaceId = workspaceId;
    try {
      await deleteWorkspace(request, targetWorkspaceId, confirmationName, controller.signal);
      if (controller.signal.aborted || currentScope.current !== scope) return;
      clearWorkspacePreference();
      removeWorkspacePullRequests(targetWorkspaceId);
      dialogRef.current?.close();
      setDialogOpen(false);
      navigate('/workspaces');
    } catch (reason) {
      if (controller.signal.aborted || currentScope.current !== scope) return;
      setDialogError(deleteErrorMessage(reason, t));
    } finally {
      if (pendingMutation.current === controller) pendingMutation.current = null;
      deletingRef.current = false;
      if (!controller.signal.aborted && currentScope.current === scope) setDeleting(false);
    }
  }

  return (
    <SettingsPage
      title={t('workspaceSettings.title')}
      description={(
        <div className="flex flex-wrap items-center gap-2">
          <span>{t('workspaceSettings.description')}</span>
          {role && <RoleBadge role={role} />}
        </div>
      )}
      action={(
        <div className="flex flex-wrap items-center gap-3">
          <Link className={linkClass} to={`/workspaces/${workspaceId}/audit-logs`}>
            {t('workspaceSettings.navAudit')}
          </Link>
          <Link className={linkClass} to="/workspaces">{t('workspaceSettings.back')}</Link>
        </div>
      )}
    >
      {state.kind === 'loading' && (
        <div role="status" className="flex items-center gap-2 text-sm text-[var(--df-ink-muted)]">
          <LoadingSpinner className="size-4" />
          <span>{t('workspaceSettings.loading')}</span>
        </div>
      )}

      {state.kind === 'forbidden' && (
        <section aria-labelledby="settings-forbidden-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5">
          <h2 id="settings-forbidden-heading" className="text-base font-bold text-rose-700 dark:text-rose-300">
            {t('workspaceSettings.forbiddenTitle')}
          </h2>
          <p className="mt-2 text-sm text-[var(--df-ink-secondary)]">{t('workspaceSettings.forbiddenDescription')}</p>
        </section>
      )}

      {state.kind === 'error' && <FormAlert tone="error">{state.message}</FormAlert>}

      {state.kind === 'ready' && settings && (
        <div className="space-y-5">
          {formError && <FormAlert tone="error">{formError}</FormAlert>}
          {success && <FormAlert tone="success">{success}</FormAlert>}

          <section aria-labelledby="workspace-settings-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
            <h2 id="workspace-settings-heading" className="text-base font-bold">{t('workspaceSettings.title')}</h2>
            <form onSubmit={submit} className="mt-3 grid gap-4 sm:max-w-xl">
              <label className="block min-w-0 text-sm font-semibold">
                {t('workspaceSettings.nameLabel')}
                <input
                  value={nameDraft}
                  onChange={(event) => { setNameDraft(event.target.value); setNameError(null); setSuccess(null); }}
                  aria-label={t('workspaceSettings.nameLabel')}
                  aria-invalid={nameError ? true : undefined}
                  maxLength={NAME_MAX + 50}
                  disabled={saving}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm"
                />
                <span className="mt-1 block text-xs font-normal text-[var(--df-ink-muted)]">{t('workspaceSettings.nameHint')}</span>
                {nameError && <span role="alert" className="mt-1 block text-xs font-medium text-rose-600">{nameError}</span>}
              </label>

              <label className="block min-w-0 text-sm font-semibold">
                {t('workspaceSettings.defaultBoardLabel')}
                <select
                  value={defaultBoardDraft}
                  onChange={(event) => { setDefaultBoardDraft(event.target.value); setBoardError(null); setSuccess(null); }}
                  aria-label={t('workspaceSettings.defaultBoardLabel')}
                  aria-invalid={boardError ? true : undefined}
                  disabled={saving}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm focus-visible:outline-2 focus-visible:outline-indigo-500"
                >
                  <option value="">{t('workspaceSettings.defaultBoardClear')}</option>
                  {boards.map((board) => (
                    <option key={board.id} value={board.id}>{board.name}</option>
                  ))}
                </select>
                <span className="mt-1 block text-xs font-normal text-[var(--df-ink-muted)]">{t('workspaceSettings.defaultBoardHint')}</span>
                {boardError && <span role="alert" className="mt-1 block text-xs font-medium text-rose-600">{boardError}</span>}
                {boards.length === 0 && (
                  <span className="mt-1 block text-xs font-normal text-[var(--df-ink-muted)]">{t('workspaceSettings.noActiveBoards')}</span>
                )}
              </label>

              <div>
                <SubmitButton busy={saving} busyLabel={t('workspaceSettings.saving')} disabled={!hasChanges}>
                  {t('workspaceSettings.save')}
                </SubmitButton>
              </div>
            </form>
          </section>

          {canDelete && (
            <section aria-labelledby="workspace-danger-heading" className="rounded-xl border border-rose-300 bg-rose-50/60 p-4 dark:border-rose-500/40 dark:bg-rose-500/10">
              <h2 id="workspace-danger-heading" className="text-base font-bold text-rose-800 dark:text-rose-900">
                {t('workspaceSettings.dangerTitle')}
              </h2>
              <p className="mt-2 text-sm leading-6 text-[var(--df-ink)]">{t('workspaceSettings.dangerDescription')}</p>
              <button
                ref={deleteTriggerRef}
                type="button"
                onClick={openDeleteDialog}
                disabled={deleting}
                className="mt-3 min-h-10 rounded-lg bg-rose-700 px-4 text-sm font-semibold text-white hover:bg-rose-800 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-60"
              >
                {t('workspaceSettings.dangerDeleteButton')}
              </button>
            </section>
          )}
        </div>
      )}

      {dialogOpen && settings && (
        <dialog
          ref={dialogRef}
          aria-labelledby="delete-workspace-heading"
          aria-describedby="delete-workspace-description"
          onCancel={(event) => { event.preventDefault(); closeDeleteDialog(); }}
          className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5 text-[var(--df-ink)]"
        >
          <h2 id="delete-workspace-heading" className="text-lg font-bold">{t('workspaceSettings.deleteDialogTitle')}</h2>
          <p id="delete-workspace-description" className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">
            {t('workspaceSettings.deleteDialogDescription', { name: settings.name })}
          </p>
          <label className="mt-3 block text-sm font-semibold">
            {t('workspaceSettings.deleteDialogInputLabel')}
            <input
              ref={deleteInputRef}
              autoFocus
              value={confirmationName}
              onChange={(event) => { setConfirmationName(event.target.value); setDialogError(null); }}
              aria-label={t('workspaceSettings.deleteDialogInputLabel')}
              aria-invalid={confirmationName.length > 0 && !confirmationMatches ? true : undefined}
              disabled={deleting}
              autoComplete="off"
              spellCheck={false}
              className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm"
            />
          </label>
          {confirmationName.length > 0 && !confirmationMatches && (
            <p role="alert" className="mt-1.5 text-xs font-medium text-rose-600">{t('workspaceSettings.deleteDialogMismatch')}</p>
          )}
          {dialogError && <div className="mt-3"><FormAlert tone="error">{dialogError}</FormAlert></div>}
          <div className="mt-5 flex flex-wrap justify-end gap-2">
            <button
              type="button"
              onClick={closeDeleteDialog}
              disabled={deleting}
              className="min-h-10 rounded-lg border border-[var(--df-border)] px-4 text-sm"
            >
              {t('workspaceSettings.deleteDialogCancel')}
            </button>
            <button
              type="button"
              onClick={() => void confirmDelete()}
              disabled={deleting || !confirmationMatches}
              aria-busy={deleting || undefined}
              className="min-h-11 rounded-lg bg-rose-700 px-4 text-sm font-semibold text-white hover:bg-rose-800 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {deleting ? t('workspaceSettings.deleting') : t('workspaceSettings.deleteDialogConfirm')}
            </button>
          </div>
        </dialog>
      )}
    </SettingsPage>
  );
}

export function workspaceSettingsErrorMessage(
  reason: unknown,
  fallback: string,
  t?: (key: Parameters<ReturnType<typeof useI18n>['t']>[0], params?: Record<string, string | number>) => string,
): string {
  if (hasProblemCode(reason, 'WORKSPACE_PERMISSION_DENIED') || (reason instanceof ApiError && reason.status === 403)) {
    return t ? t('workspaceSettings.errorForbidden') : 'Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý cài đặt này.';
  }
  if (reason instanceof ApiError && reason.status === 429) {
    const wait = retryAfterSeconds(reason);
    return wait
      ? (t ? t('workspaceSettings.errorRateLimited', { seconds: wait }) : `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${wait} giây.`)
      : fallback;
  }
  if (reason instanceof ApiError) {
    return reason.problem?.detail || reason.problem?.title || reason.message || fallback;
  }
  return fallback;
}

function deleteErrorMessage(reason: unknown, t: (key: Parameters<ReturnType<typeof useI18n>['t']>[0], params?: Record<string, string | number>) => string): string {
  if (hasProblemCode(reason, 'WORKSPACE_NAME_MISMATCH') || (reason instanceof ApiError && reason.status === 409)) {
    return t('workspaceSettings.deleteErrorMismatch');
  }
  if (hasProblemCode(reason, 'WORKSPACE_PERMISSION_DENIED') || (reason instanceof ApiError && reason.status === 403)) {
    return t('workspaceSettings.deleteErrorForbidden');
  }
  if (hasProblemCode(reason, 'WORKSPACE_ERASURE_UNAVAILABLE') || (reason instanceof ApiError && reason.status === 503)) {
    return t('workspaceSettings.deleteErrorUnavailable', { seconds: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError && reason.status === 429) {
    return t('workspaceSettings.deleteErrorRateLimited', { seconds: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError && reason.status === 400) {
    return t('workspaceSettings.deleteErrorValidation');
  }
  if (reason instanceof ApiError && reason.problem?.detail) {
    return reason.problem.detail;
  }
  return t('workspaceSettings.deleteErrorGeneric');
}
