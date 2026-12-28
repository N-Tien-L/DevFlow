import { useEffect, useRef, useState } from 'react';
import type { FormEvent, MouseEvent as ReactMouseEvent, SyntheticEvent } from 'react';
import clsx from 'clsx';
import { createColumn, deleteColumn, updateColumn } from '../../api/boardApi';
import { AuthErrorCode, fieldErrors, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import {
  COLUMN_NAME_MAX_LENGTH,
  COLUMN_WIP_LIMIT_MAX,
  COLUMN_WIP_LIMIT_MIN,
  boardCrudErrorMessage,
  localizedFieldError,
  validateColumnName,
  validateColumnWipLimit,
} from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import type { BoardColumn, ColumnResponse, ColumnStatusCategory } from '../../types/board';
import { AlertCircleIcon, AlertTriangleIcon, TrashIcon, XIcon } from '../common/Icons';
import { LoadingSpinner, STATUS_CATEGORY_META } from '../common/UiPrimitives';
import { isFeatureAvailable } from '../../config/features';
import { useI18n } from '../../i18n/I18nProvider';

const STATUS_CATEGORY_ORDER: ColumnStatusCategory[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'];

export type ColumnModalProps =
  | {
      mode: 'create';
      boardId: string;
      onClose(): void;
      onSaved(column: ColumnResponse): void;
    }
  | {
      mode: 'edit';
      column: BoardColumn;
      onClose(): void;
      onSaved(column: ColumnResponse): void;
      onDeleted(columnId: string): void;
    };

export function ColumnModal(props: ColumnModalProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const { mode } = props;
  const column = props.mode === 'edit' ? props.column : null;
  const boardId = props.mode === 'create' ? props.boardId : null;
  const onDeleted = props.mode === 'edit' ? props.onDeleted : undefined;
  const [name, setName] = useState(() => (props.mode === 'edit' ? props.column.name : ''));
  const [statusCategory, setStatusCategory] = useState<ColumnStatusCategory>(
    () => (props.mode === 'edit' ? props.column.statusCategory : 'TODO'),
  );
  const [wipLimitInput, setWipLimitInput] = useState<string>(
    () => (props.mode === 'edit' && props.column.wipLimit != null ? String(props.column.wipLimit) : ''),
  );
  const [nameError, setNameError] = useState<string | undefined>(undefined);
  const [wipError, setWipError] = useState<string | undefined>(undefined);
  const [serverErrors, setServerErrors] = useState<Record<string, string>>({});
  const [error, setError] = useState<string | null>(null);
  const [rateLimited, setRateLimited] = useState(false);
  const [saving, setSaving] = useState(false);
  const savingRef = useRef(false);
  const [deleting, setDeleting] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const countdown = useCountdown();

  const busy = saving || deleting || countdown.active;
  const formBusy = saving || deleting;
  const hasTasks = column ? Math.max(column.totalElements, column.tasks.length) > 0 : false;
  const statusLocked = hasTasks;
  const trimmedName = name.trim();
  const nameLength = [...name].length;
  const nameChanged = column ? trimmedName !== column.name : false;
  const statusChanged = column ? statusCategory !== column.statusCategory && !hasTasks : false;
  const initialWipText = column?.wipLimit != null ? String(column.wipLimit) : '';
  const wipChanged = column ? wipLimitInput.trim() !== initialWipText : false;
  const hasChanges = Boolean(column) && (nameChanged || statusChanged || wipChanged);
  const canSave = !busy && (mode === 'create' || hasChanges);
  const rateLimitMessage =
    rateLimited && countdown.active
      ? t('boardCalendar.youAreDoingThatToo', { remaining: countdown.remaining })
      : null;
  const errorMessage = rateLimitMessage ?? error;
  const displayedNameError = nameError ?? serverErrors.name;
  const displayedStatusError = serverErrors.statusCategory;
  const displayedWipError = wipError ?? serverErrors.wipLimit;

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open) return;
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.setAttribute('open', '');
  }, []);

  const requestClose = () => {
    if (formBusy) return;
    dialogRef.current?.close?.();
    props.onClose();
  };

  const applyFailure = (reason: unknown) => {
    const rawErrors = fieldErrors(reason);
    const localizedErrors: Record<string, string> = {};
    if (rawErrors.name) localizedErrors.name = localizedFieldError('columnName', name, t);
    if (rawErrors.statusCategory) localizedErrors.statusCategory = localizedFieldError('columnStatusCategory', undefined, t);
    if (rawErrors.wipLimit || problemCode(reason) === 'INVALID_WIP_LIMIT') {
      localizedErrors.wipLimit = localizedFieldError('columnWipLimit', wipLimitInput, t);
    }
    setServerErrors(localizedErrors);
    if (problemCode(reason) === AuthErrorCode.RateLimitExceeded) {
      setRateLimited(true);
      setError(null);
      countdown.start(retryAfterSeconds(reason) ?? 5);
      return;
    }
    setRateLimited(false);
    setError(Object.keys(localizedErrors).length > 0 ? null : boardCrudErrorMessage(reason, undefined, t));
  };

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (busy || savingRef.current) return;
    const validation = validateColumnName(name, t);
    const wipCheck = validateColumnWipLimit(wipLimitInput, t);
    if (validation || wipCheck.error) {
      setNameError(validation);
      setWipError(wipCheck.error);
      return;
    }
    setNameError(undefined);
    setWipError(undefined);
    setServerErrors({});
    setError(null);
    setRateLimited(false);
    savingRef.current = true;
    setSaving(true);
    try {
      if (mode === 'create') {
        const payload: { name: string; statusCategory: ColumnStatusCategory; wipLimit?: number | null } = {
          name: trimmedName,
          statusCategory,
        };
        if (wipCheck.value !== null) {
          payload.wipLimit = wipCheck.value;
        }
        const saved = await createColumn(request, boardId ?? '', payload);
        props.onSaved(saved);
        dialogRef.current?.close?.();
        props.onClose();
        return;
      }
      if (!column) return;
      const patch: { name?: string; statusCategory?: ColumnStatusCategory; wipLimit?: number | null } = {};
      if (nameChanged) patch.name = trimmedName;
      if (statusChanged) patch.statusCategory = statusCategory;
      if (wipChanged) patch.wipLimit = wipCheck.value;
      if (Object.keys(patch).length === 0) return;
      const saved = await updateColumn(request, column.id, patch);
      props.onSaved(saved);
      dialogRef.current?.close?.();
      props.onClose();
    } catch (reason) {
      applyFailure(reason);
    } finally {
      savingRef.current = false;
      setSaving(false);
    }
  };

  const requestDelete = () => {
    if (busy || !column || hasTasks) return;
    setConfirmDelete(true);
    setError(null);
    setServerErrors({});
  };

  const confirmRemove = async () => {
    if (busy || !column || hasTasks) return;
    setDeleting(true);
    setError(null);
    setRateLimited(false);
    setServerErrors({});
    try {
      await deleteColumn(request, column.id);
      onDeleted?.(column.id);
      dialogRef.current?.close?.();
      props.onClose();
    } catch (reason) {
      applyFailure(reason);
      setConfirmDelete(false);
    } finally {
      setDeleting(false);
    }
  };

  const handleCancel = (event: SyntheticEvent<HTMLDialogElement>) => {
    event.preventDefault();
    requestClose();
  };

  const handleBackdropClick = (event: ReactMouseEvent<HTMLDialogElement>) => {
    if (event.target === event.currentTarget) requestClose();
  };

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="column-modal-title"
      onCancel={handleCancel}
      onClick={handleBackdropClick}
      className="devflow-dialog m-auto max-h-[min(92dvh,780px)] w-[calc(100vw-20px)] max-w-lg overflow-hidden rounded-xl border border-slate-200 bg-white p-0 text-slate-900 shadow-xl"
    >
      <form
        noValidate
        onSubmit={(event) => void submit(event)}
        className="flex max-h-[min(92dvh,780px)] flex-col"
      >
        <header className="flex shrink-0 items-start justify-between gap-3 border-b border-slate-200/85 bg-white px-4 py-3.5 sm:px-5 sm:py-4">
          <div className="min-w-0 flex-1">
            <h2
              id="column-modal-title"
              className="wrap-anywhere text-lg font-bold tracking-tight text-slate-950"
            >
              {mode === 'create' ? t('column.addColumn') : t('column.editColumn', { value: column?.name ?? '' })}
            </h2>
          </div>
          <button
            type="button"
            onClick={requestClose}
            disabled={formBusy}
            aria-label={t('column.closeColumnDialog')}
            className="grid size-10 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <XIcon className="size-5" />
          </button>
        </header>

        <div className="devflow-scroll min-h-0 flex-1 space-y-5 overflow-y-auto px-4 py-4 sm:px-5 sm:py-5">
          {errorMessage && (
            <div
              role="alert"
              className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3.5 text-sm text-rose-900"
            >
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
              <span className="min-w-0 flex-1 leading-5">{errorMessage}</span>
            </div>
          )}

          <div>
            <div className="mb-1.5 flex items-baseline justify-between gap-2">
              <label htmlFor="column-name" className="text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('ai.boardDraft.columnNamePlaceholder')}
              </label>
              <span className="tabular-nums text-[11px] text-slate-500">
                {nameLength}/{COLUMN_NAME_MAX_LENGTH}
              </span>
            </div>
            <input
              id="column-name"
              autoFocus
              required
              maxLength={COLUMN_NAME_MAX_LENGTH}
              disabled={formBusy}
              value={name}
              onChange={(event) => {
                setName(event.target.value);
                if (nameError) setNameError(undefined);
                setServerErrors((current) => {
                  if (!current.name) return current;
                  const next = { ...current };
                  delete next.name;
                  return next;
                });
              }}
              placeholder={t('column.forExampleInProgressIn')}
              aria-invalid={Boolean(displayedNameError)}
              aria-describedby={displayedNameError ? 'column-name-error' : undefined}
              className="min-h-11 w-full rounded-xl border border-slate-300/90 bg-white px-3.5 py-2.5 text-sm font-semibold text-slate-950 shadow-2xs outline-none transition placeholder:font-normal placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-600"
            />
            {displayedNameError && (
              <p id="column-name-error" role="alert" className="mt-1.5 text-xs font-medium text-rose-700">
                {displayedNameError}
              </p>
            )}
          </div>

          <fieldset
            disabled={statusLocked || formBusy}
            aria-describedby={statusLocked ? 'column-status-locked' : undefined}
            className="min-w-0"
          >
            <legend className="text-xs font-bold uppercase tracking-wider text-slate-500">
              {t('column.statusCategory')}
            </legend>
            <div className="mt-2 grid grid-cols-2 gap-2" role="radiogroup" aria-label={t('column.statusCategory')}>
              {STATUS_CATEGORY_ORDER.map((category) => {
                const meta = STATUS_CATEGORY_META[category];
                const checked = statusCategory === category;
                const locked = statusLocked || formBusy;
                return (
                  <label
                    key={category}
                    className={clsx(
                      'relative flex min-h-10 items-center gap-2 rounded-xl border px-3 py-2 text-xs font-semibold transition',
                      checked
                        ? 'border-indigo-400 bg-indigo-50/80 text-indigo-900 ring-1 ring-inset ring-indigo-400/40'
                        : 'border-slate-200 bg-white text-slate-700',
                      locked ? 'cursor-not-allowed opacity-60' : 'cursor-pointer hover:border-indigo-300',
                    )}
                  >
                    <input
                      type="radio"
                      name="column-status-category"
                      value={category}
                      checked={checked}
                      disabled={locked}
                      onChange={() => {
                        setStatusCategory(category);
                        setServerErrors((current) => {
                          if (!current.statusCategory) return current;
                          const next = { ...current };
                          delete next.statusCategory;
                          return next;
                        });
                      }}
                      className="sr-only"
                    />
                    <span className={clsx('size-2 shrink-0 rounded-full', meta.dot)} aria-hidden="true" />
                    <span className="truncate">{meta.label}</span>
                  </label>
                );
              })}
            </div>
            {statusLocked && (
              <p id="column-status-locked" className="mt-2 text-[11px] font-medium leading-5 text-amber-800">
                {t('column.theStatusCategoryCannotChange')}
              </p>
            )}
            {displayedStatusError && (
              <p role="alert" className="mt-2 text-xs font-medium text-rose-700">
                {displayedStatusError}
              </p>
            )}
          </fieldset>

          <div>
            <div className="mb-1.5 flex items-baseline justify-between gap-2">
              <label htmlFor="column-wip-limit" className="text-xs font-bold uppercase tracking-wider text-slate-500">
                {t('column.wipLimit', { columnWipLimitMin: COLUMN_WIP_LIMIT_MIN, columnWipLimitMax: COLUMN_WIP_LIMIT_MAX })}
              </label>
              {wipLimitInput.trim() !== '' && !formBusy && (
                <button
                  type="button"
                  onClick={() => {
                    setWipLimitInput('');
                    setWipError(undefined);
                    setServerErrors((current) => {
                      if (!current.wipLimit) return current;
                      const next = { ...current };
                      delete next.wipLimit;
                      return next;
                    });
                  }}
                  className="text-[11px] font-semibold text-slate-500 transition hover:text-rose-600 focus:outline-none focus-visible:underline"
                >
                  {t('column.clearLimit')}
                </button>
              )}
            </div>
            <input
              id="column-wip-limit"
              type="text"
              inputMode="numeric"
              disabled={formBusy}
              value={wipLimitInput}
              onChange={(event) => {
                setWipLimitInput(event.target.value);
                if (wipError) setWipError(undefined);
                setServerErrors((current) => {
                  if (!current.wipLimit) return current;
                  const next = { ...current };
                  delete next.wipLimit;
                  return next;
                });
              }}
              placeholder={t('column.noLimitLeaveEmpty')}
              aria-invalid={Boolean(displayedWipError)}
              aria-describedby={displayedWipError ? 'column-wip-error' : 'column-wip-hint'}
              className="min-h-11 w-full rounded-xl border border-slate-300/90 bg-white px-3.5 py-2.5 text-sm font-semibold text-slate-950 shadow-2xs outline-none transition placeholder:font-normal placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-600"
            />
            {displayedWipError ? (
              <p id="column-wip-error" role="alert" className="mt-1.5 text-xs font-medium text-rose-700">
                {displayedWipError}
              </p>
            ) : (
              <p id="column-wip-hint" className="mt-1.5 text-[11px] leading-5 text-slate-500">
                {t('column.aSoftWarningWhenThe')}
              </p>
            )}
          </div>

          {mode === 'edit' && column && isFeatureAvailable('columnDeletion') && (
            <section
              aria-labelledby="column-danger-title"
              className="rounded-2xl border border-rose-200/90 bg-rose-50/70 p-3.5"
            >
              <h3 id="column-danger-title" className="text-xs font-bold uppercase tracking-wider text-rose-700">
                {t('ai.boardDraft.removeColumn')}
              </h3>
              <p className="mt-1 text-xs leading-5 text-rose-900/90">
                {t('column.theColumnAndItsPosition')}
              </p>

              {hasTasks ? (
                <>
                  <p className="mt-2 rounded-lg bg-white/85 px-2.5 py-2 text-[11px] font-medium leading-5 text-rose-800 ring-1 ring-inset ring-rose-200">
                    {t('column.moveOrDeleteAllTasks')}
                  </p>
                  <button
                    type="button"
                    disabled
                    className="mt-2.5 inline-flex min-h-9 items-center gap-1.5 rounded-lg bg-rose-600/90 px-3 py-1.5 text-xs font-semibold text-white opacity-60 disabled:cursor-not-allowed"
                  >
                    <TrashIcon className="size-3.5" />
                    <span>{t('ai.boardDraft.removeColumn')}</span>
                  </button>
                </>
              ) : confirmDelete ? (
                <div className="mt-2.5 rounded-xl border border-rose-300 bg-white p-3">
                  <p className="flex items-start gap-2 text-xs font-medium leading-5 text-rose-900">
                    <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                    <span>
                      {t('column.deleteColumnThisCannotBe', { name: column.name })}
                    </span>
                  </p>
                  <div className="mt-2.5 flex flex-wrap items-center gap-2">
                    <button
                      type="button"
                      onClick={() => setConfirmDelete(false)}
                      disabled={deleting}
                      className="inline-flex min-h-9 items-center rounded-lg bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 ring-1 ring-inset ring-slate-200 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-slate-400 disabled:cursor-not-allowed disabled:opacity-60"
                    >
                      {t('common.cancel')}
                    </button>
                    <button
                      type="button"
                      onClick={() => void confirmRemove()}
                      disabled={busy}
                      className="inline-flex min-h-9 items-center gap-1.5 rounded-lg bg-rose-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-60"
                    >
                      {deleting ? (
                        <LoadingSpinner className="size-3.5 text-white" />
                      ) : (
                        <TrashIcon className="size-3.5" />
                      )}
                      <span>{deleting ? t('boardCustomFields.deleting') : t('column.confirmColumnDeletion')}</span>
                    </button>
                  </div>
                </div>
              ) : (
                <button
                  type="button"
                  onClick={requestDelete}
                  disabled={busy}
                  className="mt-2.5 inline-flex min-h-9 items-center gap-1.5 rounded-lg bg-rose-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-60"
                >
                  <TrashIcon className="size-3.5" />
                  <span>{t('ai.boardDraft.removeColumn')}</span>
                </button>
              )}
            </section>
          )}
        </div>

        <footer className="flex shrink-0 items-center justify-end gap-2 border-t border-slate-200/85 bg-slate-50/70 px-4 py-3 sm:px-5">
          <button
            type="button"
            onClick={requestClose}
            disabled={formBusy}
            className="inline-flex min-h-10 items-center rounded-xl bg-white px-4 py-2 text-sm font-semibold text-slate-700 ring-1 ring-inset ring-slate-200 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-slate-400 disabled:cursor-not-allowed disabled:opacity-60"
          >
            {t('common.cancel')}
          </button>
          <button
            type="submit"
            disabled={!canSave}
            className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            {saving && <LoadingSpinner className="size-4 text-white" />}
            <span>
              {mode === 'create' ? (saving ? t('column.creating') : t('column.createColumn')) : saving ? t('workspaceSettings.saving') : t('workspaceSettings.save')}
            </span>
          </button>
        </footer>
      </form>
    </dialog>
  );
}
