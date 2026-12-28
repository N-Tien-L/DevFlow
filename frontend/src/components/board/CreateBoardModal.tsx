import { useEffect, useRef, useState } from 'react';
import type { FormEvent, SyntheticEvent } from 'react';
import clsx from 'clsx';
import { createBoard, createColumn } from '../../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import {
  BOARD_DESCRIPTION_MAX_LENGTH,
  BOARD_NAME_MAX_LENGTH,
  DEFAULT_KANBAN_COLUMNS,
  boardCrudErrorMessage,
  localizedFieldError,
  validateBoardDescription,
  validateBoardName,
} from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import type { BoardResponse, ColumnResponse } from '../../types/board';
import { AlertCircleIcon, KanbanIcon, XIcon } from '../common/Icons';
import { Badge, LoadingSpinner, STATUS_CATEGORY_META } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

type ColumnTemplate = 'standard' | 'empty';

const PARTIAL_COLUMNS_WARNING =
  'createBoard.theBoardWasCreatedBut';

export interface CreateBoardModalProps {
  workspaceId: string;
  workspaceName: string;
  onClose(): void;
  onCreated(board: BoardResponse, partialWarning?: string): void;
}

/**
 * Creates a board inside a workspace, optionally seeding the 4 standard Kanban columns.
 *
 * Column creation is sequential so a failure part-way through still leaves the board usable: the board itself
 * has already been persisted, so the modal closes and hands the partial board to `onCreated` with a warning
 * instead of staying open and letting a retry create a duplicate board.
 */
export function CreateBoardModal({ workspaceId, workspaceName, onClose, onCreated }: CreateBoardModalProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const [name, setName] = useState('');
  const [description, setDescription] = useState('');
  const [template, setTemplate] = useState<ColumnTemplate>('standard');
  const [submitted, setSubmitted] = useState(false);
  const [serverNameError, setServerNameError] = useState<string | null>(null);
  const [serverDescriptionError, setServerDescriptionError] = useState<string | null>(null);
  const [failure, setFailure] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const wait = useCountdown();

  const nameError = serverNameError ?? (submitted ? validateBoardName(name, t) : undefined);
  const descriptionError = serverDescriptionError ?? (submitted ? validateBoardDescription(description, t) : undefined);
  const canSubmit = !busy && !wait.active;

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

  function applyCreateFailure(reason: unknown) {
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
    if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) {
      wait.start(retryAfterSeconds(reason) ?? 5);
    }
    if (!handled) setFailure(boardCrudErrorMessage(reason, t('createBoard.couldNotCreateTheBoard'), t));
  }

  async function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!canSubmit) return;
    setSubmitted(true);
    setFailure(null);
    setServerNameError(null);
    setServerDescriptionError(null);
    if (validateBoardName(name, t) || validateBoardDescription(description, t)) return;

    setBusy(true);
    try {
      const created = await createBoard(request, {
        workspaceId,
        name: name.trim(),
        description: description.trim() || null,
      });
      const columns: ColumnResponse[] = [];
      let partial = false;
      if (template === 'standard') {
        for (const column of DEFAULT_KANBAN_COLUMNS) {
          try {
            columns.push(await createColumn(request, created.id, column));
          } catch {
            // The board exists already: stop seeding and report a partial result rather than inviting a retry.
            partial = true;
            break;
          }
        }
      }
      dialogRef.current?.close?.();
      onCreated({ ...created, columns }, partial ? t(PARTIAL_COLUMNS_WARNING) : undefined);
    } catch (reason) {
      applyCreateFailure(reason);
    } finally {
      setBusy(false);
    }
  }

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="create-board-title"
      onCancel={handleCancel}
      onClick={(event) => {
        if (event.target === event.currentTarget) requestClose();
      }}
      className="devflow-dialog m-auto max-h-[min(94dvh,860px)] w-[calc(100vw-16px)] max-w-none overflow-hidden rounded-2xl border border-slate-200/90 bg-white p-0 text-slate-900 shadow-2xl sm:w-[min(680px,calc(100vw-32px))] sm:rounded-3xl"
    >
      <div className="flex max-h-[min(94dvh,860px)] flex-col">
        <header className="flex shrink-0 items-start gap-3 border-b border-slate-200/85 bg-white px-4 py-3.5 sm:px-6 sm:py-4">
          <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-indigo-50 text-indigo-600 ring-1 ring-inset ring-indigo-200/80">
            <KanbanIcon className="size-5" />
          </span>
          <div className="min-w-0 flex-1">
            <h2 id="create-board-title" className="text-base font-bold tracking-tight text-slate-950 sm:text-lg">
              {t('topbar.createBoardMenu')}
            </h2>
            <p className="mt-0.5 text-sm text-slate-600">
              {t('createBoard.theNewBoardWillBe')}{' '}<strong className="font-semibold text-slate-800">{workspaceName}</strong>.
            </p>
          </div>
          <button
            type="button"
            onClick={requestClose}
            disabled={busy}
            aria-label={t('createBoard.closeCreateBoardDialog')}
            className="grid size-10 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <XIcon className="size-5" />
          </button>
        </header>

        <form onSubmit={(event) => void handleSubmit(event)} noValidate className="flex min-h-0 flex-1 flex-col">
          <div className="devflow-scroll min-h-0 flex-1 space-y-5 overflow-y-auto px-4 py-4 sm:px-6 sm:py-5">
            {failure && (
              <div className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900" role="alert">
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                <span>{failure}</span>
              </div>
            )}

            <label className="block">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('ai.boardDraft.boardNameLabel')}{' '}<span className="text-rose-600" aria-hidden="true">*</span>
              </span>
              <input
                id="create-board-name"
                required
                autoFocus
                maxLength={BOARD_NAME_MAX_LENGTH}
                disabled={busy}
                value={name}
                onChange={(event) => {
                  setName(event.target.value);
                  setServerNameError(null);
                }}
                aria-invalid={nameError ? true : undefined}
                aria-describedby={nameError ? 'create-board-name-error' : undefined}
                placeholder={t('createBoard.eGSprint12Payments')}
                className={clsx(
                  'min-h-11 w-full rounded-xl border bg-white px-3.5 py-2.5 text-base font-semibold text-slate-950 shadow-2xs outline-none transition focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-600',
                  nameError
                    ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                    : 'border-slate-300/90 focus:border-indigo-500 focus:ring-indigo-500/15',
                )}
              />
              <div className="mt-1.5 flex items-start justify-between gap-2">
                {nameError ? (
                  <p id="create-board-name-error" className="text-xs font-medium text-rose-700" role="alert">
                    {nameError}
                  </p>
                ) : (
                  <span className="text-xs text-slate-500">{t('createBoard.useTheTeamSGoal')}</span>
                )}
                <span className="tabular-nums shrink-0 text-[11px] text-slate-500">
                  {[...name].length}/{BOARD_NAME_MAX_LENGTH}
                </span>
              </div>
            </label>

            <label className="block">
              <span className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">{t('boardSettings.description')}</span>
              <textarea
                id="create-board-description"
                rows={4}
                maxLength={BOARD_DESCRIPTION_MAX_LENGTH}
                disabled={busy}
                value={description}
                onChange={(event) => {
                  setDescription(event.target.value);
                  setServerDescriptionError(null);
                }}
                aria-invalid={descriptionError ? true : undefined}
                aria-describedby={descriptionError ? 'create-board-description-error' : undefined}
                placeholder={t('createBoard.boardGoalsScopeOfWork')}
                className={clsx(
                  'w-full resize-y rounded-xl border bg-slate-50/60 p-3 text-sm leading-6 text-slate-900 outline-none transition placeholder:text-slate-400 focus:bg-white focus:ring-4 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600',
                  descriptionError
                    ? 'border-rose-300 focus:border-rose-500 focus:ring-rose-500/15'
                    : 'border-slate-300/90 focus:border-indigo-500 focus:ring-indigo-500/15',
                )}
              />
              <div className="mt-1.5 flex items-start justify-between gap-2">
                {descriptionError ? (
                  <p id="create-board-description-error" className="text-xs font-medium text-rose-700" role="alert">
                    {descriptionError}
                  </p>
                ) : (
                  <span className="text-xs text-slate-500">{t('createBoard.youCanAddThisLater')}</span>
                )}
                <span className="tabular-nums shrink-0 text-[11px] text-slate-500">
                  {[...description].length.toLocaleString(t('board.numberLocale'))} /{' '}
                  {BOARD_DESCRIPTION_MAX_LENGTH.toLocaleString(t('board.numberLocale'))}
                </span>
              </div>
            </label>

            <fieldset disabled={busy} className="space-y-2.5">
              <legend className="mb-1.5 block text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('createBoard.startingColumns')}
              </legend>

              <label
                className={clsx(
                  'flex cursor-pointer items-start gap-3 rounded-2xl border p-3.5 transition',
                  template === 'standard'
                    ? 'border-indigo-300 bg-indigo-50/60 ring-1 ring-inset ring-indigo-200'
                    : 'border-slate-200 bg-white hover:border-slate-300',
                  busy && 'cursor-not-allowed opacity-70',
                )}
              >
                <input
                  type="radio"
                  name="create-board-template"
                  value="standard"
                  checked={template === 'standard'}
                  onChange={() => setTemplate('standard')}
                  className="mt-1 size-4 shrink-0 accent-indigo-600"
                />
                <span className="min-w-0 flex-1">
                  <span className="block text-sm font-semibold text-slate-900">{t('createBoard.standardKanban4Columns')}</span>
                  <span className="mt-0.5 block text-xs text-slate-600">
                    {t('createBoard.aReadyMadeWorkflowFrom')}
                  </span>
                  <span className="mt-2 flex flex-wrap gap-1.5" aria-label={t('createBoard.defaultColumns')}>
                    {DEFAULT_KANBAN_COLUMNS.map((column) => {
                      const meta = STATUS_CATEGORY_META[column.statusCategory];
                      return (
                        <Badge key={column.statusCategory} tone={meta.tone}>
                          <span className={clsx('size-1.5 rounded-full', meta.dot)} aria-hidden="true" />
                          <span>{t(column.nameKey)}</span>
                        </Badge>
                      );
                    })}
                  </span>
                </span>
              </label>

              <label
                className={clsx(
                  'flex cursor-pointer items-start gap-3 rounded-2xl border p-3.5 transition',
                  template === 'empty'
                    ? 'border-indigo-300 bg-indigo-50/60 ring-1 ring-inset ring-indigo-200'
                    : 'border-slate-200 bg-white hover:border-slate-300',
                  busy && 'cursor-not-allowed opacity-70',
                )}
              >
                <input
                  type="radio"
                  name="create-board-template"
                  value="empty"
                  checked={template === 'empty'}
                  onChange={() => setTemplate('empty')}
                  className="mt-1 size-4 shrink-0 accent-indigo-600"
                />
                <span className="min-w-0 flex-1">
                  <span className="block text-sm font-semibold text-slate-900">{t('createBoard.emptyBoard')}</span>
                  <span className="mt-0.5 block text-xs text-slate-600">{t('createBoard.addYourOwnColumnsLater')}</span>
                </span>
              </label>
            </fieldset>
          </div>

          <footer className="flex shrink-0 flex-col-reverse gap-2.5 border-t border-slate-200/85 bg-slate-50/70 px-4 py-3.5 sm:flex-row sm:justify-end sm:px-6">
            <button
              type="button"
              onClick={requestClose}
              disabled={busy}
              className="inline-flex min-h-11 items-center justify-center rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 shadow-2xs transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {t('workspaceSettings.deleteDialogCancel')}
            </button>
            <button
              type="submit"
              disabled={!canSubmit}
              aria-busy={busy || undefined}
              className="inline-flex min-h-11 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60"
            >
              {busy && <LoadingSpinner className="size-4 text-white" />}
              <span>
                {busy
                  ? template === 'standard'
                    ? t('createBoard.creatingTheBoardAndColumns')
                    : t('createBoard.creatingBoard')
                  : wait.active
                    ? t('aiBoardDraft.tryAgainInSeconds', { remaining: wait.remaining })
                    : t('topbar.createBoard')}
              </span>
            </button>
          </footer>
        </form>
      </div>
    </dialog>
  );
}
