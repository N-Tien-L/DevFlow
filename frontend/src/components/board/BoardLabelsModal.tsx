import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import clsx from 'clsx';
import { createBoardLabel, deleteBoardLabel, listBoardLabels, updateBoardLabel } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import type { BoardLabel } from '../../types/board';
import { AlertCircleIcon, EditPencilIcon, TagIcon, TrashIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';

const HEX_COLOR = /^#[0-9A-Fa-f]{6}$/;

interface BoardLabelsModalProps {
  boardId: string;
  canEdit: boolean;
  onClose(): void;
  onChanged(): void;
}

function labelError(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'LABEL_NAME_TAKEN') return t('boardLabels.aLabelWithThisName');
  if (code === 'LABEL_LIMIT_REACHED') return t('boardLabels.theBoardAlreadyHasThe');
  if (code === 'LABEL_NAME_REQUIRED' || code === 'VALIDATION_FAILED') return t('boardLabels.labelNamesMustBe1');
  if (code === 'LABEL_COLOR_INVALID') return t('boardLabels.theLabelColourMustBe');
  if (code === 'BOARD_ARCHIVED') return t('boardLabels.theBoardIsArchivedSo');
  if (code === 'RATE_LIMIT_EXCEEDED') return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  return t('boardLabels.couldNotSaveTheLabel');
}

export function BoardLabelsModal({ boardId, canEdit, onClose, onChanged }: BoardLabelsModalProps) {
  const t = useStableT();
  const { request } = useAuth();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const [labels, setLabels] = useState<BoardLabel[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [name, setName] = useState('');
  const [color, setColor] = useState('#4F46E5');
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editName, setEditName] = useState('');
  const [editColor, setEditColor] = useState('#4F46E5');
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);

  const load = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setLoadError(null);
    try {
      const result = await listBoardLabels(request, boardId, signal);
      if (!signal?.aborted) setLabels(Array.isArray(result) ? result : []);
    } catch {
      if (!signal?.aborted) setLoadError(t('boardLabels.couldNotLoadTheLabels'));
    } finally {
      if (!signal?.aborted) setLoading(false);
    }
  }, [boardId, request, t]);

  useEffect(() => {
    const controller = new AbortController();
    void load(controller.signal);
    return () => controller.abort();
  }, [load]);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open) return;
    if (typeof dialog.showModal === 'function') dialog.showModal();
    else dialog.setAttribute('open', '');
  }, []);

  const requestClose = () => {
    dialogRef.current?.close?.();
    onClose();
  };

  const validate = (value: string): string | null => {
    const trimmed = value.trim();
    if (!trimmed || [...trimmed].length > 50) return t('boardLabels.labelNamesMustBe1');
    return null;
  };

  const create = async (event: FormEvent) => {
    event.preventDefault();
    const validation = validate(name);
    if (validation) {
      setError(validation);
      return;
    }
    if (!HEX_COLOR.test(color)) {
      setError(t('boardLabels.theLabelColourMustBe'));
      return;
    }
    setSaving(true);
    setError(null);
    try {
      await createBoardLabel(request, boardId, { name, color });
      setName('');
      setColor('#4F46E5');
      await load();
      onChanged();
    } catch (reason) {
      setError(labelError(reason, t));
    } finally {
      setSaving(false);
    }
  };

  const startEdit = (label: BoardLabel) => {
    setEditingId(label.id);
    setEditName(label.name);
    setEditColor(label.color);
    setError(null);
  };

  const saveEdit = async (label: BoardLabel) => {
    const validation = validate(editName);
    if (validation) {
      setError(validation);
      return;
    }
    if (!HEX_COLOR.test(editColor)) {
      setError(t('boardLabels.theLabelColourMustBe'));
      return;
    }
    setSaving(true);
    setError(null);
    try {
      await updateBoardLabel(request, boardId, label.id, { name: editName, color: editColor });
      setEditingId(null);
      await load();
      onChanged();
    } catch (reason) {
      setError(labelError(reason, t));
    } finally {
      setSaving(false);
    }
  };

  const remove = async (label: BoardLabel) => {
    setDeletingId(label.id);
    setError(null);
    try {
      await deleteBoardLabel(request, boardId, label.id);
      setConfirmDeleteId(null);
      await load();
      onChanged();
    } catch (reason) {
      setError(labelError(reason, t));
    } finally {
      setDeletingId(null);
    }
  };

  const busy = saving || deletingId !== null;

  return (
    <dialog
      ref={dialogRef}
      onCancel={(event) => {
        event.preventDefault();
        requestClose();
      }}
      onClick={(event) => {
        if (event.target === dialogRef.current) requestClose();
      }}
      aria-labelledby="board-labels-title"
      className="devflow-dialog m-auto max-h-[min(92dvh,720px)] w-[calc(100vw-20px)] max-w-xl devflow-scroll overflow-y-auto rounded-xl border border-slate-200 bg-white p-0 text-slate-900 shadow-xl"
    >
      <div className="sticky top-0 z-10 flex items-start justify-between gap-3 border-b border-slate-200 bg-white px-4 py-3 sm:px-5 sm:py-4">
        <div className="min-w-0">
          <h2 id="board-labels-title" className="flex items-center gap-2 text-base font-bold text-slate-950">
            <TagIcon className="size-4 text-indigo-600" />
            <span>{t('boardLabels.boardLabels')}</span>
          </h2>
          <p className="mt-1 text-xs leading-5 text-slate-600">
            {t('boardLabels.labelsAreSharedByAll')}
          </p>
        </div>
        <button
          type="button"
          onClick={requestClose}
          aria-label={t('boardLabels.closeLabelSettings')}
          className="grid size-9 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          <XIcon className="size-4" />
        </button>
      </div>

      <div className="px-4 py-4 sm:px-5">
        {error && (
          <div className="mb-3 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800" role="alert">
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
            <span>{error}</span>
          </div>
        )}
        {loadError && (
          <div className="mb-3 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900" role="alert">
            {loadError}
          </div>
        )}

        {loading ? (
          <div className="flex items-center gap-2 py-8 text-sm text-slate-600" role="status">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>{t('boardLabels.loadingLabels')}</span>
          </div>
        ) : labels.length === 0 ? (
          <p className="rounded-xl border border-dashed border-slate-300 bg-slate-50/70 px-3 py-6 text-center text-xs text-slate-600">
            {t('boardLabels.thisBoardHasNoLabels')}
          </p>
        ) : (
          <ul className="space-y-2" aria-label={t('boardLabels.boardLabelList')}>
            {labels.map((label) => {
              const editing = editingId === label.id;
              const confirming = confirmDeleteId === label.id;
              return (
                <li key={label.id} className="rounded-xl border border-slate-200/90 bg-white px-3 py-2.5">
                  {editing ? (
                    <div className="flex flex-wrap items-center gap-2">
                      <input
                        aria-label={t('boardLabels.labelName', { name: label.name })}
                        value={editName}
                        maxLength={50}
                        onChange={(event) => setEditName(event.target.value)}
                        className="min-h-9 min-w-0 flex-1 rounded-lg border border-slate-300 px-2.5 text-sm focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                      />
                      <input
                        aria-label={t('boardLabels.labelColour', { name: label.name })}
                        type="color"
                        value={editColor}
                        onChange={(event) => setEditColor(event.target.value.toUpperCase())}
                        className="size-9 cursor-pointer rounded-lg border border-slate-300 bg-white p-1"
                      />
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void saveEdit(label)}
                        className="inline-flex min-h-9 items-center rounded-lg bg-indigo-600 px-3 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-60"
                      >
                        {t('boardCustomFields.save')}
                      </button>
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => setEditingId(null)}
                        className="inline-flex min-h-9 items-center rounded-lg px-2.5 text-xs font-semibold text-slate-600 transition hover:bg-slate-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      >
                        {t('common.cancel')}
                      </button>
                    </div>
                  ) : (
                    <div className="flex items-center gap-2">
                      <span className="size-3 shrink-0 rounded-full ring-1 ring-inset ring-black/10" style={{ backgroundColor: label.color }} aria-hidden="true" />
                      <span className="min-w-0 flex-1 truncate text-sm font-semibold text-slate-800">{label.name}</span>
                      <span className="font-mono-code text-[11px] text-slate-500">{label.color}</span>
                      {canEdit && (
                        <>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => startEdit(label)}
                            aria-label={t('boardLabels.editLabel', { name: label.name })}
                            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
                          >
                            <EditPencilIcon className="size-4" />
                          </button>
                          <button
                            type="button"
                            disabled={busy}
                            onClick={() => setConfirmDeleteId(confirming ? null : label.id)}
                            aria-label={t('boardLabels.deleteLabel', { name: label.name })}
                            aria-expanded={confirming}
                            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-50"
                          >
                            <TrashIcon className="size-4" />
                          </button>
                        </>
                      )}
                    </div>
                  )}
                  {confirming && !editing && (
                    <div className="mt-2 flex flex-wrap items-center justify-between gap-2 rounded-lg bg-rose-50 px-2.5 py-2 text-xs text-rose-800">
                      <span>{t('boardLabels.removeThisLabelFromEvery')}</span>
                      <span className="flex items-center gap-1.5">
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => void remove(label)}
                          className="inline-flex min-h-8 items-center rounded-lg bg-rose-600 px-2.5 font-semibold text-white transition hover:bg-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-60"
                        >
                          {deletingId === label.id ? t('boardCustomFields.deleting') : t('boardLabels.delete')}
                        </button>
                        <button
                          type="button"
                          disabled={busy}
                          onClick={() => setConfirmDeleteId(null)}
                          className="inline-flex min-h-8 items-center rounded-lg px-2 font-semibold text-rose-800 transition hover:bg-rose-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
                        >
                          {t('common.cancel')}
                        </button>
                      </span>
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        )}
      </div>

      {canEdit && (
        <form onSubmit={(event) => void create(event)} className="border-t border-slate-200/90 bg-slate-50/60 px-5 py-3.5">
          <fieldset disabled={busy}>
            <legend className="mb-2 text-xs font-bold uppercase tracking-wider text-slate-500">{t('boardLabels.addLabel')}</legend>
            <div className="flex flex-wrap items-center gap-2">
              <input
                aria-label={t('boardLabels.newLabelName')}
                placeholder={t('boardLabels.forExampleBackend')}
                value={name}
                maxLength={50}
                onChange={(event) => setName(event.target.value)}
                className="min-h-10 min-w-0 flex-1 rounded-xl border border-slate-300 bg-white px-3 text-sm focus:border-indigo-500 focus:outline-none focus:ring-4 focus:ring-indigo-500/15"
              />
              <input
                aria-label={t('boardLabels.newLabelColour')}
                type="color"
                value={color}
                onChange={(event) => setColor(event.target.value.toUpperCase())}
                className="size-10 cursor-pointer rounded-xl border border-slate-300 bg-white p-1"
              />
              <button
                type="submit"
                disabled={busy}
                className={clsx(
                  'inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30',
                  busy && 'opacity-60',
                )}
              >
                {saving ? <LoadingSpinner className="size-4" /> : <TagIcon className="size-4" />}
                <span>{t('boardCustomFields.add')}</span>
              </button>
            </div>
          </fieldset>
        </form>
      )}
    </dialog>
  );
}