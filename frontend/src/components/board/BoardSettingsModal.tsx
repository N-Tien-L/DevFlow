import { useEffect, useRef, useState } from 'react';
import type { FormEvent, SyntheticEvent } from 'react';
import clsx from 'clsx';
import { deleteBoard, updateBoard } from '../../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import {
  BOARD_DESCRIPTION_MAX_LENGTH,
  BOARD_NAME_MAX_LENGTH,
  boardCrudErrorMessage,
  localizedFieldError,
  validateBoardDescription,
  validateBoardName,
} from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import type { BoardResponse, BoardState } from '../../types/board';
import { AlertCircleIcon, AlertTriangleIcon, ArchiveIcon, RotateCcwIcon, SettingsIcon, TrashIcon, XIcon } from '../common/Icons';
import { Badge, LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

type PendingAction = 'save' | 'archive' | 'delete' | null;

export interface BoardSettingsModalProps {
  board: BoardState;
  onClose(): void;
  onUpdated(board: BoardResponse): void;
  onDeleted(boardId: string): void;
  /** Runs before and after the delete request, so that the page knows who caused a missing board. */
  onDeletePending?(pending: boolean): void;
}

/**
 * Renames, archives/restores and permanently deletes a board.
 *
 * Save only sends the fields the user actually changed, and restore sends nothing but `{ archived: false }`
 * because the backend rejects a mixed archive/rename patch on an archived board.
 */
export function BoardSettingsModal({ board, onClose, onUpdated, onDeleted, onDeletePending }: BoardSettingsModalProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const [name, setName] = useState(board.name);
  const [description, setDescription] = useState(board.description ?? '');
  const [submitted, setSubmitted] = useState(false);
  const [serverNameError, setServerNameError] = useState<string | null>(null);
  const [serverDescriptionError, setServerDescriptionError] = useState<string | null>(null);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [saveNotice, setSaveNotice] = useState<string | null>(null);
  const [archiveError, setArchiveError] = useState<string | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);
  const [confirmName, setConfirmName] = useState('');
  const [pending, setPending] = useState<PendingAction>(null);
  const wait = useCountdown();

  const busy = pending !== null;
  const trimmedName = name.trim();
  const trimmedDescription = description.trim();
  const nameChanged = trimmedName !== board.name.trim();
  const descriptionChanged = trimmedDescription !== (board.description ?? '').trim();
  const dirty = nameChanged || descriptionChanged;
  const nameError = serverNameError ?? (submitted ? validateBoardName(name, t) : undefined);
  const descriptionError = serverDescriptionError ?? (submitted ? validateBoardDescription(description, t) : undefined);
  const canSave = !board.archived && !busy && !wait.active && dirty;
  const canDelete = !busy && !wait.active && confirmName.trim() === board.name.trim();
  const confirmMismatch = confirmName.trim().length > 0 && confirmName.trim() !== board.name.trim();

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open) return;
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.setAttribute('open', '');
  }, []);

  function requestClose() {
    if (busy) return;
    dialogRef.current?.close?.();
    onClose();
  }

  function handleCancel(event: SyntheticEvent<HTMLDialogElement>) {
    event.preventDefault();
    requestClose();
  }

  /** Shared RFC 7807 handling: inline field errors first, then a localized banner and any rate-limit countdown. */
  function startCountdownIfRateLimited(reason: unknown) {
    if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) {
      wait.start(retryAfterSeconds(reason) ?? 5);
    }
  }

  async function handleSave(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canSave) return;
    setSubmitted(true);
    setSaveError(null);
    setSaveNotice(null);
    setServerNameError(null);
    setServerDescriptionError(null);
    if (validateBoardName(name, t) || validateBoardDescription(description, t)) return;

    const patch: { name?: string; description?: string | null } = {};
    if (nameChanged) patch.name = trimmedName;
    if (descriptionChanged) patch.description = trimmedDescription || null;
    if (Object.keys(patch).length === 0) return;

    setPending('save');
    try {
      const updated = await updateBoard(request, board.id, patch);
      setName(updated.name);
      setDescription(updated.description ?? '');
      onUpdated(updated);
      setSaveNotice(t('boardSettings.boardDetailsSaved'));
    } catch (reason) {
      const errors = fieldErrors(reason);
      let handled = false;
      if (errors.name) {
        setServerNameError(localizedFieldError('boardName', name, t));
        handled = true;
      }
      if (errors.description) {
        setServerDescriptionError(localizedFieldError('boardDescription', description, t));
        handled = true;
      }
      startCountdownIfRateLimited(reason);
      if (!handled) setSaveError(boardCrudErrorMessage(reason, t('boardSettings.couldNotSaveTheBoard'), t));
    } finally {
      setPending(null);
    }
  }

  async function handleToggleArchive() {
    if (busy || wait.active) return;
    const archived = board.archived;
    setPending('archive');
    setArchiveError(null);
    try {
      // Restore deliberately sends only `archived`; the backend rejects archive/rename mixes on archived boards.
      const updated = await updateBoard(request, board.id, { archived: !archived });
      onUpdated(updated);
    } catch (reason) {
      startCountdownIfRateLimited(reason);
      setArchiveError(
        boardCrudErrorMessage(
          reason,
          archived ? t('boardSettings.couldNotRestoreTheBoard') : t('boardSettings.couldNotArchiveTheBoard'), t
        ),
      );
    } finally {
      setPending(null);
    }
  }

  async function handleDelete() {
    if (!canDelete) return;
    setPending('delete');
    setDeleteError(null);
    onDeletePending?.(true);
    try {
      await deleteBoard(request, board.id);
      dialogRef.current?.close?.();
      onDeleted(board.id);
    } catch (reason) {
      startCountdownIfRateLimited(reason);
      setDeleteError(boardCrudErrorMessage(reason, t('boardSettings.couldNotDeleteTheBoard'), t));
    } finally {
      onDeletePending?.(false);
      setPending(null);
    }
  }

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="board-settings-title"
      onCancel={handleCancel}
      onClick={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
      className="devflow-dialog m-auto max-h-[min(94dvh,900px)] w-[calc(100vw-16px)] max-w-none overflow-hidden rounded-2xl border border-slate-200/90 bg-white p-0 text-slate-900 shadow-2xl sm:w-[min(760px,calc(100vw-32px))] sm:rounded-3xl"
    >
      <div className="flex max-h-[min(94dvh,900px)] flex-col">
        <header className="flex shrink-0 items-start gap-3 border-b border-slate-200/85 bg-white px-4 py-3.5 sm:px-6 sm:py-4">
          <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-indigo-50 text-indigo-600 ring-1 ring-inset ring-indigo-200/80">
            <SettingsIcon className="size-5" />
          </span>
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-1.5">
              <h2 id="board-settings-title" className="text-base font-bold tracking-tight text-slate-950 sm:text-lg">
                {t('board.settings')}
              </h2>
              {board.archived && <Badge tone="warning">{t('boardSettings.archived')}</Badge>}
            </div>
            <p className="mt-0.5 line-clamp-2 wrap-anywhere text-sm text-slate-600">{board.name}</p>
          </div>
          <button
            type="button"
            onClick={requestClose}
            disabled={busy}
            aria-label={t('boardSettings.closeBoardSettings')}
            className="grid size-10 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <XIcon className="size-5" />
          </button>
        </header>

        <div className="devflow-scroll min-h-0 flex-1 space-y-5 overflow-y-auto px-4 py-4 sm:px-6 sm:py-5">
          {/* 1. Board information */}
          <section className="border-b border-slate-200 pb-5">
            <h3 className="text-sm font-bold text-slate-900">{t('boardSettings.boardDetails')}</h3>
            <p className="mt-0.5 text-xs text-slate-600">{t('boardSettings.renameAndDescribeTheBoard')}</p>

            {board.archived && (
              <div className="mt-3 flex items-start gap-2.5 rounded-xl border border-amber-200/90 bg-amber-50/90 p-3 text-xs leading-5 text-amber-950" role="status">
                <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
                <span>{t('boardSettings.theBoardIsArchivedRestore')}</span>
              </div>
            )}

            <form onSubmit={(event) => void handleSave(event)} noValidate className="mt-4 space-y-4">
              {saveError && (
                <div className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3 text-sm text-rose-900" role="alert">
                  <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                  <span>{saveError}</span>
                </div>
              )}
              {saveNotice && (
                <div className="rounded-xl border border-emerald-200 bg-emerald-50/90 px-3 py-2 text-sm font-medium text-emerald-900" role="status">
                  {saveNotice}
                </div>
              )}

              <label className="block">
                <span className="mb-1.5 block text-xs font-semibold text-[var(--df-ink-secondary)]">{t('ai.boardDraft.boardNameLabel')}</span>
                <input
                  id="board-settings-name"
                  required
                  maxLength={BOARD_NAME_MAX_LENGTH}
                  disabled={board.archived || busy}
                  value={name}
                  onChange={(event) => {
                    setName(event.target.value);
                    setServerNameError(null);
                    setSaveNotice(null);
                  }}
                  aria-invalid={nameError ? true : undefined}
                  aria-describedby={nameError ? 'board-settings-name-error' : undefined}
                  className={clsx(
                    'min-h-11 w-full rounded-xl border bg-white px-3.5 py-2.5 text-base font-semibold text-slate-950 shadow-2xs outline-none transition focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600',
                    nameError
                      ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                      : 'border-slate-300/90 focus:border-indigo-500 focus:ring-indigo-500/15',
                  )}
                />
                <div className="mt-1.5 flex items-start justify-between gap-2">
                  {nameError ? (
                    <p id="board-settings-name-error" className="text-xs font-medium text-rose-700" role="alert">
                      {nameError}
                    </p>
                  ) : (
                    <span className="text-xs text-slate-500">{t('boardSettings.shownInTheNavigationBar')}</span>
                  )}
                  <span className="tabular-nums shrink-0 text-[11px] text-slate-500">
                    {[...name].length}/{BOARD_NAME_MAX_LENGTH}
                  </span>
                </div>
              </label>

              <label className="block">
                <span className="mb-1.5 block text-xs font-semibold text-[var(--df-ink-secondary)]">{t('boardSettings.description')}</span>
                <textarea
                  id="board-settings-description"
                  rows={3}
                  maxLength={BOARD_DESCRIPTION_MAX_LENGTH}
                  disabled={board.archived || busy}
                  value={description}
                  onChange={(event) => {
                    setDescription(event.target.value);
                    setServerDescriptionError(null);
                    setSaveNotice(null);
                  }}
                  aria-invalid={descriptionError ? true : undefined}
                  aria-describedby={descriptionError ? 'board-settings-description-error' : undefined}
                  placeholder={t('boardSettings.boardGoalsScopeOfWork')}
                  className={clsx(
                    'w-full resize-y rounded-xl border bg-slate-50/60 p-3 text-sm leading-6 text-slate-900 outline-none transition placeholder:text-slate-400 focus:bg-white focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600',
                    descriptionError
                      ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                      : 'border-slate-300/90 focus:border-indigo-500 focus:ring-indigo-500/15',
                  )}
                />
                <div className="mt-1.5 flex items-start justify-between gap-2">
                  {descriptionError ? (
                    <p id="board-settings-description-error" className="text-xs font-medium text-rose-700" role="alert">
                      {descriptionError}
                    </p>
                  ) : (
                    <span className="text-xs text-slate-500">{t('boardSettings.optional')}</span>
                  )}
                  <span className="tabular-nums shrink-0 text-[11px] text-slate-500">
                    {[...description].length.toLocaleString(t('board.numberLocale'))} /{' '}
                    {BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale'))}
                  </span>
                </div>
              </label>

              <div className="flex flex-wrap items-center justify-end gap-2">
                {dirty && !board.archived && (
                  <span className="mr-auto text-xs font-medium text-amber-700" role="status">
                    {t('boardSettings.unsavedChanges')}
                  </span>
                )}
                <button
                  type="submit"
                  disabled={!canSave}
                  aria-busy={pending === 'save' || undefined}
                  className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60"
                >
                  {pending === 'save' && <LoadingSpinner className="size-4 text-white" />}
                  <span>
                    {pending === 'save'
                      ? t('workspaceSettings.saving')
                      : wait.active
                        ? t('aiBoardDraft.tryAgainInSeconds', { remaining: wait.remaining })
                        : t('workspaceSettings.save')}
                  </span>
                </button>
              </div>
            </form>
          </section>

          {/* 2. Archive / restore */}
          <section className="border-b border-slate-200 pb-5">
            <h3 className="text-sm font-bold text-slate-900">{t('boardSettings.archiveRestoreBoard')}</h3>
            <p className="mt-0.5 text-xs leading-5 text-slate-600">
              {board.archived
                ? t('boardSettings.restoreTheBoardToKeep')
                : t('boardSettings.anArchivedBoardAcceptsNo')}
            </p>

            {archiveError && (
              <div className="mt-3 flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3 text-sm text-rose-900" role="alert">
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                <span>{archiveError}</span>
              </div>
            )}

            <div className="mt-3">
              {board.archived ? (
                <button
                  type="button"
                  onClick={() => void handleToggleArchive()}
                  disabled={busy || wait.active}
                  aria-busy={pending === 'archive' || undefined}
                  className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-emerald-300 bg-emerald-50 px-4 py-2 text-sm font-semibold text-emerald-800 transition hover:bg-emerald-100 focus:outline-none focus-visible:ring-4 focus-visible:ring-emerald-500/30 disabled:cursor-not-allowed disabled:opacity-60"
                >
                  {pending === 'archive' ? <LoadingSpinner className="size-4" /> : <RotateCcwIcon className="size-4" />}
                  <span>{pending === 'archive' ? t('archivedCards.restoring') : t('boardSettings.restoreBoard')}</span>
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => void handleToggleArchive()}
                  disabled={busy || wait.active}
                  aria-busy={pending === 'archive' || undefined}
                  className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 shadow-2xs transition hover:bg-slate-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60"
                >
                  {pending === 'archive' ? <LoadingSpinner className="size-4" /> : <ArchiveIcon className="size-4" />}
                  <span>{pending === 'archive' ? t('boardSettings.archiving') : t('boardSettings.archiveBoard')}</span>
                </button>
              )}
            </div>
          </section>

          {/* 3. Danger zone */}
          <section className="rounded-2xl border border-rose-200/90 bg-rose-50/40 p-4">
            <div className="flex items-center gap-2">
              <TrashIcon className="size-4 text-rose-600" />
              <h3 className="text-sm font-bold text-rose-900">{t('boardSettings.dangerZoneDeleteBoard')}</h3>
            </div>
            <p className="mt-1.5 text-xs leading-5 text-rose-900/90">
              {t('boardSettings.deletingTheBoardPermanentlyRemoves')}
            </p>

            {deleteError && (
              <div className="mt-3 flex items-start gap-2.5 rounded-xl border border-rose-300 bg-white p-3 text-sm text-rose-900" role="alert">
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                <span>{deleteError}</span>
              </div>
            )}

            <label className="mt-3 block">
              <span className="mb-1.5 block text-xs font-semibold text-rose-900">
                {t('boardSettings.typeTheBoardNameExactly')}{' '}<strong className="font-mono-code font-bold">{board.name}</strong>{' '}{t('boardSettings.toConfirm')}
              </span>
              <input
                id="board-settings-confirm-name"
                type="text"
                disabled={busy}
                value={confirmName}
                onChange={(event) => setConfirmName(event.target.value)}
                autoComplete="off"
                spellCheck={false}
                aria-describedby={confirmMismatch ? 'board-settings-confirm-hint' : undefined}
                className={clsx(
                  'min-h-10 w-full rounded-xl border bg-white px-3 py-2 text-sm text-slate-900 outline-none transition focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-100/80',
                  confirmMismatch
                    ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                    : 'border-rose-200 focus:border-rose-500 focus:ring-rose-500/15',
                )}
              />
            </label>
            {confirmMismatch && (
              <p id="board-settings-confirm-hint" className="mt-1.5 text-xs font-medium text-rose-700">
                {t('boardSettings.theNameDoesNotMatch')}
              </p>
            )}

            <div className="mt-3">
              <button
                type="button"
                onClick={() => void handleDelete()}
                disabled={!canDelete}
                aria-busy={pending === 'delete' || undefined}
                className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-rose-600 px-4 py-2 text-sm font-semibold text-white shadow-sm shadow-rose-600/20 transition hover:bg-rose-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-rose-500/30 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {pending === 'delete' ? <LoadingSpinner className="size-4 text-white" /> : <TrashIcon className="size-4" />}
                <span>{pending === 'delete' ? t('boardCustomFields.deleting') : t('boardSettings.deleteBoardPermanently')}</span>
              </button>
            </div>
          </section>
        </div>
      </div>
    </dialog>
  );
}
