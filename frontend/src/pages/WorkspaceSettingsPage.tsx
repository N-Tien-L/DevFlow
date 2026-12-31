import { WorkspaceListContext, useWorkspaceDenied } from '../components/layout/workspaceList';
import { useContext, useEffect, useRef, useState, type FormEvent, type MouseEvent as ReactMouseEvent } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { listBoards } from '../api/boardApi';
import {
  deleteWorkspace,
  getWorkspaceSettings,
  updateWorkspaceSettings,
} from '../api/workspaceSettingsApi';
import { fieldErrors, hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { clearWorkspacePreference } from '../board/workspacePreference';
import { removeWorkspacePullRequests } from '../stores/taskPullRequestCache';
import { CiAnalysisSettingsForm } from '../components/ciAnalysis/CiAnalysisSettingsForm';
import { useCiAnalysisSettings } from '../components/ciAnalysis/useCiAnalysisSettings';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SubmitButton, dangerButtonClass, linkClass, secondaryButtonClass } from '../components/auth/FormControls';
import { TrashIcon } from '../components/common/Icons';
import { Panel } from '../components/common/Panel';
import { LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
import { useI18n } from '../i18n/I18nProvider';
import { activeBoardsOf } from '../board/workspaceDefaultBoard';
import { ApiError, type BoardSummary } from '../types/board';
import type { UpdateWorkspaceSettingsPatch, WorkspaceSettingsResponse } from '../types/audit';
import { isSplitStack } from '../config/features';

type LoadState =
  | { kind: 'loading' }
  | { kind: 'forbidden'; message?: string }
  | { kind: 'error'; message: string }
  | { kind: 'ready'; settings: WorkspaceSettingsResponse };

const NAME_MAX = 100;

function normalizeNfc(value: string): string {
  return value.normalize('NFC');
}

function visibleLength(value: string): number {
  return normalizeNfc(value).trim().length;
}

/** The same settings as on the page of CI failures; the section is left out when they cannot be read. */
function WorkspaceCiAnalysis({ workspaceId }: { workspaceId: string }) {
  const { t } = useI18n();
  const settings = useCiAnalysisSettings(workspaceId);
  if (!settings.data) return null;
  return (
    <section aria-labelledby="workspace-ci-analysis-heading" className="rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 shadow-xs sm:p-5">
      <h2 id="workspace-ci-analysis-heading" className="mb-3 text-base font-bold">{t('ciSettings.title')}</h2>
      <CiAnalysisSettingsForm workspaceId={workspaceId} settings={settings.data}
        onSaved={(next) => settings.setState({ data: next, error: null, loading: false })} />
    </section>
  );
}

export default function WorkspaceSettingsPage() {
  const { t } = useI18n();
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { request, user, sessionGeneration } = useAuth();
  const navigate = useNavigate();
  const scope = `${user?.id ?? ''}:${workspaceId}:${sessionGeneration}`;

  const [state, setState] = useState<LoadState>({ kind: 'loading' });
  const [role, setRole] = useState<string | null>(null);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [boardsStatus, setBoardsStatus] = useState<'idle' | 'loading' | 'ready' | 'error'>('idle');
  const [reloadEpoch, setReloadEpoch] = useState(0);
  const [nameDraft, setNameDraft] = useState('');
  const [defaultBoardDraft, setDefaultBoardDraft] = useState('');
  const [baselineName, setBaselineName] = useState('');
  const [baselineBoardId, setBaselineBoardId] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);
  const [boardError, setBoardError] = useState<string | null>(null);
  const [formError, setFormError] = useState<string | null>(null);
  const [success, setSuccess] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [pendingLeaveTo, setPendingLeaveTo] = useState<string | null>(null);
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

  useWorkspaceDenied(state.kind === 'forbidden');
  function clearProtectedState(message?: string) {
    dialogRef.current?.close();
    setNameDraft('');
    setDefaultBoardDraft('');
    setBaselineName('');
    setBaselineBoardId('');
    setNameError(null);
    setBoardError(null);
    setFormError(null);
    setSuccess(null);
    setBoards([]);
    setBoardsStatus('idle');
    setRole(null);
    setPendingLeaveTo(null);
    setDialogOpen(false);
    setConfirmationName('');
    setDialogError(null);
    setState({ kind: 'forbidden', message });
  }

  const listWorkspaces = useContext(WorkspaceListContext);
  useEffect(() => {
    let active = true;
    const requestScope = scope;
    const controller = new AbortController();
    setState({ kind: 'loading' });
    setRole(null);
    setBoards([]);
    setBoardsStatus('idle');
    setNameDraft('');
    setDefaultBoardDraft('');
    setBaselineName('');
    setBaselineBoardId('');
    setNameError(null);
    setBoardError(null);
    setFormError(null);
    setSuccess(null);
    setSaving(false);
    setPendingLeaveTo(null);
    setDialogOpen(false);
    setConfirmationName('');
    setDialogError(null);
    setDeleting(false);
    deletingRef.current = false;
    savingRef.current = false;

    (async () => {
      try {
        const workspaces = await listWorkspaces(request, controller.signal);
        if (!active || controller.signal.aborted || currentScope.current !== requestScope) return;
        setRole(workspaces.find((workspace) => workspace.id === workspaceId)?.role ?? null);
      } catch {
        // The settings endpoint below is the authority; a failed role lookup still lets the server decide.
      }
    })();

    getWorkspaceSettings(request, workspaceId, controller.signal).then((settings) => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope) return;
      setState({ kind: 'ready', settings });
      const boardId = settings.defaultBoardId ?? '';
      setNameDraft(settings.name);
      setDefaultBoardDraft(boardId);
      setBaselineName(settings.name);
      setBaselineBoardId(boardId);
    }).catch((reason: unknown) => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope) return;
      if (reason instanceof ApiError && reason.status === 403) {
        clearProtectedState();
        return;
      }
      setState({ kind: 'error', message: workspaceSettingsErrorMessage(reason, t('workspaceSettings.loadError'), t) });
    });

    return () => {
      active = false;
      controller.abort();
      pendingMutation.current?.abort();
      pendingMutation.current = null;
      savingRef.current = false;
      deletingRef.current = false;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [listWorkspaces, request, workspaceId, sessionGeneration, scope, reloadEpoch]);

  useEffect(() => {
    if (state.kind !== 'ready') {
      setBoards([]);
      setBoardsStatus('idle');
      return undefined;
    }
    let active = true;
    const requestScope = scope;
    const controller = new AbortController();
    setBoardsStatus('loading');
    listBoards(request, workspaceId, 0, controller.signal).then((page) => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope) return;
      setBoards(activeBoardsOf(page.items));
      setBoardsStatus('ready');
    }).catch(() => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope) return;
      setBoards([]);
      setBoardsStatus('error');
    });
    return () => {
      active = false;
      controller.abort();
    };
  }, [request, workspaceId, state.kind, scope]);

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

  useEffect(() => {
    if (!hasChanges) {
      setPendingLeaveTo(null);
      return undefined;
    }
    const handleBeforeUnload = (event: BeforeUnloadEvent) => {
      event.preventDefault();
      event.returnValue = '';
    };
    // Shell links live outside the form, including the portalled mobile drawer.
    const guardShell = (event: MouseEvent) => {
      if (event.defaultPrevented || event.button !== 0) return;
      const target = event.target instanceof Element ? event.target.closest('.df-navigation a, .df-utilities a, .df-utilities [data-leaves-page]') : null;
      if (!target) return;
      // Only a link opens elsewhere with a modifier or stays here; the sign-out button always leaves.
      if (target instanceof HTMLAnchorElement
        && (event.metaKey || event.ctrlKey || event.altKey || event.shiftKey || target.href === window.location.href || target.target === '_blank')) return;
      if (!window.confirm(t('workspaceSettings.leavePrompt'))) {
        event.preventDefault();
        event.stopPropagation();
      }
    };
    window.addEventListener('beforeunload', handleBeforeUnload);
    document.addEventListener('click', guardShell, true);
    return () => {
      window.removeEventListener('beforeunload', handleBeforeUnload);
      document.removeEventListener('click', guardShell, true);
    };
  }, [hasChanges, t]);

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
        clearProtectedState();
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
    if (!canDelete || deletingRef.current || hasChanges) return;
    setConfirmationName('');
    setDialogError(null);
    setDialogOpen(true);
  }

  function handleGuardedLinkClick(target: string) {
    return (event: ReactMouseEvent<HTMLAnchorElement>) => {
      if (!hasChanges) return;
      if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) return;
      event.preventDefault();
      setPendingLeaveTo(target);
    };
  }

  function requestLeave(target: string) {
    if (hasChanges) {
      setPendingLeaveTo(target);
      return;
    }
    navigate(target);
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
      clearWorkspacePreference(user?.id);
      removeWorkspacePullRequests(targetWorkspaceId);
      dialogRef.current?.close();
      setDialogOpen(false);
      navigate('/workspaces');
    } catch (reason) {
      if (controller.signal.aborted || currentScope.current !== scope) return;
      if (reason instanceof ApiError && reason.status === 403) {
        clearProtectedState(deleteErrorMessage(reason, t));
        return;
      }
      setDialogError(deleteErrorMessage(reason, t));
    } finally {
      if (pendingMutation.current === controller) pendingMutation.current = null;
      deletingRef.current = false;
      if (!controller.signal.aborted && currentScope.current === scope) setDeleting(false);
    }
  }

  return (
    <SettingsPage
      section="settings"
      title={t('workspaceSettings.title')}
      description={(
        <div className="flex flex-wrap items-center gap-2">
          <span>{t('workspaceSettings.description')}</span>
          {state.kind !== 'forbidden' && role && <RoleBadge role={role} />}
        </div>
      )}
      action={state.kind !== 'forbidden' && (
        <div className="flex flex-wrap items-center gap-3">
          <Link
            className={linkClass}
            to={`/workspaces/${workspaceId}/audit-logs`}
            onClick={handleGuardedLinkClick(`/workspaces/${workspaceId}/audit-logs`)}
          >
            {t('workspaceSettings.navAudit')}
          </Link>
          <Link
            className={linkClass}
            to="/workspaces"
            onClick={handleGuardedLinkClick('/workspaces')}
          >
            {t('workspaceSettings.back')}
          </Link>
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
          <p className="mt-2 text-sm text-[var(--df-ink-secondary)]">{state.message ?? t('workspaceSettings.forbiddenDescription')}</p>
          <div className="mt-4">
            <Link className={linkClass} to="/workspaces">{t('workspaceSettings.back')}</Link>
          </div>
        </section>
      )}

      {state.kind === 'error' && (
        <div className="space-y-3">
          <FormAlert tone="error">{state.message}</FormAlert>
          <button
            type="button"
            onClick={() => setReloadEpoch((value) => value + 1)}
            className="min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-4 text-sm font-semibold hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
          >
            {t('common.retry')}
          </button>
        </div>
      )}

      {state.kind === 'ready' && settings && (
        <div className="min-w-0 space-y-4">
          {formError && <FormAlert tone="error">{formError}</FormAlert>}
          {success && <FormAlert tone="success">{success}</FormAlert>}

          <section aria-label={t('workspaceSettings.title')} className="rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 shadow-xs sm:p-5">
            <form onSubmit={submit} className="grid gap-5">
              <div className="grid gap-4 sm:grid-cols-2">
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
                  {boardsStatus === 'error' && (
                    <span role="alert" className="mt-1 block text-xs font-medium text-rose-600 dark:text-rose-400">
                      {t('workspaceSettings.boardsFailed')}
                    </span>
                  )}
                  {boardsStatus === 'ready' && boards.length === 0 && (
                    <span className="mt-1 block text-xs font-normal text-[var(--df-ink-muted)]">{t('workspaceSettings.noActiveBoards')}</span>
                  )}
                </label>
              </div>

              <div className="flex flex-wrap items-center gap-2 border-t border-[var(--df-border)] pt-4">
                <SubmitButton fit busy={saving} busyLabel={t('workspaceSettings.saving')} disabled={!hasChanges}>
                  {t('workspaceSettings.save')}
                </SubmitButton>
                <button
                  type="button"
                  onClick={() => requestLeave('/workspaces')}
                  className={`${secondaryButtonClass} max-sm:w-full`}
                >
                  {t('workspaceSettings.back')}
                </button>
              </div>

              {pendingLeaveTo && (
                <div
                  role="group"
                  aria-label={t('workspaceSettings.unsaved')}
                  className="space-y-2 rounded-lg border border-amber-300/70 bg-amber-50/70 p-3 text-sm dark:border-amber-500/40 dark:bg-amber-500/10"
                >
                  <p className="font-medium text-[var(--df-ink)]">
                    {t('workspaceSettings.leavePrompt')}
                  </p>
                  <div className="flex flex-wrap gap-2">
                    <button
                      type="button"
                      onClick={() => setPendingLeaveTo(null)}
                      className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-xs font-semibold hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                    >
                      {t('workspaceSettings.stay')}
                    </button>
                    <button
                      type="button"
                      onClick={() => {
                        const target = pendingLeaveTo;
                        setPendingLeaveTo(null);
                        navigate(target);
                      }}
                      className="min-h-9 rounded-lg bg-rose-700 px-3 text-xs font-semibold text-white hover:bg-rose-800 focus-visible:outline-2 focus-visible:outline-rose-500"
                    >
                      {t('workspaceSettings.leave')}
                    </button>
                  </div>
                </div>
              )}
            </form>
          </section>

          <WorkspaceCiAnalysis workspaceId={workspaceId} />

          {canDelete && (
            <Panel
              id="workspace-danger-heading"
              tone="danger"
              icon={<TrashIcon />}
              title={t('workspaceSettings.dangerTitle')}
              description={`${t('workspaceSettings.dangerDescription')}${isSplitStack() ? ` ${t('workspaceSettings.dangerCleanup')}` : ''}`}
              aside={(
                <button
                  ref={deleteTriggerRef}
                  type="button"
                  onClick={openDeleteDialog}
                  disabled={deleting || hasChanges}
                  className={`${dangerButtonClass} max-sm:w-full`}
                >
                  {t('workspaceSettings.dangerDeleteButton')}
                </button>
              )}
            />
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
    return t ? t('workspaceSettings.errorForbidden') : t('workspaceSettings.errorForbidden');
  }
  if (reason instanceof ApiError && reason.status === 429) {
    const wait = retryAfterSeconds(reason);
    return wait
      ? (t ? t('workspaceSettings.errorRateLimited', { seconds: wait }) : t('wsSettings.tooFast', { wait }))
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
