import { useEffect, useMemo, useState } from 'react';
import clsx from 'clsx';
import { attachTaskLabel, detachTaskLabel, listBoardLabels } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import type { BoardLabel, TaskLabel } from '../../types/board';
import { AlertCircleIcon, PlusIcon, TagIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';

interface TaskLabelPickerProps {
  boardId: string;
  taskId: string;
  labels: TaskLabel[];
  canEdit: boolean;
  /** Bumped by the board feed after LABEL_CATALOG_CHANGED so a second browser sees catalog edits. */
  catalogRefreshVersion?: number;
  onChange(labels: TaskLabel[]): void;
}

function pickerError(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'TASK_LABEL_LIMIT_REACHED') return t('taskLabel.theTaskAlreadyHasThe');
  if (code === 'BOARD_ARCHIVED') return t('boardLabels.theBoardIsArchivedSo');
  if (code === 'RATE_LIMIT_EXCEEDED') return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  if (code === 'RESOURCE_NOT_FOUND') return t('taskLabel.theLabelOrTaskNo');
  return t('taskLabel.couldNotUpdateTheLabels');
}

export function TaskLabelPicker({
  boardId,
  taskId,
  labels,
  canEdit,
  catalogRefreshVersion = 0,
  onChange,
}: TaskLabelPickerProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [catalog, setCatalog] = useState<BoardLabel[]>([]);
  const [loading, setLoading] = useState(true);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    listBoardLabels(request, boardId, controller.signal)
      .then((result) => {
        if (!controller.signal.aborted) setCatalog(Array.isArray(result) ? result : []);
      })
      .catch(() => {
        if (!controller.signal.aborted) setError(t('taskLabel.couldNotLoadTheBoard'));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [boardId, catalogRefreshVersion, request, t]);

  const selectedIds = useMemo(() => new Set(labels.map((label) => label.id)), [labels]);
  const available = catalog.filter((label) => !selectedIds.has(label.id));

  const toggle = async (label: TaskLabel, attached: boolean) => {
    setBusyId(label.id);
    setError(null);
    try {
      if (attached) {
        await detachTaskLabel(request, taskId, label.id);
        onChange(labels.filter((item) => item.id !== label.id));
      } else {
        await attachTaskLabel(request, taskId, label.id);
        onChange([...labels, { id: label.id, name: label.name, color: label.color }]);
      }
    } catch (reason) {
      setError(pickerError(reason, t));
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-700">
        <TagIcon className="size-3.5 text-slate-500" />
        <span>{t('board.labels')}</span>
      </div>

      {labels.length === 0 ? (
        <p className="text-xs text-slate-500">{t('taskLabel.noLabelsYet')}</p>
      ) : (
        <ul className="flex flex-wrap gap-1.5" aria-label={t('taskLabel.appliedLabels')}>
          {labels.map((label) => (
            <li
              key={label.id}
              className="inline-flex max-w-full items-center gap-1.5 rounded-full border border-slate-200 bg-white px-2 py-0.5 text-[11px] font-semibold text-slate-700"
            >
              <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
              <span className="truncate">{label.name}</span>
              {canEdit && (
                <button
                  type="button"
                  disabled={busyId !== null}
                  onClick={() => void toggle(label, true)}
                  aria-label={t('taskLabel.removeLabel', { name: label.name })}
                  className="grid size-5 place-items-center rounded-full text-slate-400 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-50"
                >
                  {busyId === label.id ? <LoadingSpinner className="size-3" /> : <XIcon className="size-3" />}
                </button>
              )}
            </li>
          ))}
        </ul>
      )}

      {canEdit && (
        <div>
          <button
            id="task-label-toggle"
            type="button"
            onClick={() => setOpen((value) => !value)}
            aria-expanded={open}
            aria-controls="task-label-catalog"
            className="inline-flex min-h-8 items-center gap-1 rounded-lg px-2 text-[11px] font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <PlusIcon className="size-3" />
            <span>{open ? t('taskLabel.hideLabelList') : t('taskLabel.addLabel')}</span>
          </button>
          {open && (
            <div id="task-label-catalog" className="mt-1 rounded-xl border border-slate-200 bg-slate-50/70 p-2">
              {loading ? (
                <span className="flex items-center gap-1.5 text-[11px] text-slate-600" role="status">
                  <LoadingSpinner className="size-3 text-indigo-600" />
                  {t('boardLabels.loadingLabels')}
                </span>
              ) : available.length === 0 ? (
                <span className="text-[11px] text-slate-500">
                  {catalog.length === 0 ? t('taskLabel.thisBoardHasNoLabels') : t('taskLabel.allAvailableLabelsAreApplied')}
                </span>
              ) : (
                <ul className="flex max-h-40 flex-wrap gap-1.5 overflow-y-auto" aria-label={t('taskLabel.availableLabels')}>
                  {available.map((label) => (
                    <li key={label.id}>
                      <button
                        type="button"
                        disabled={busyId !== null}
                        onClick={() => void toggle(label, false)}
                        className={clsx(
                          'inline-flex min-h-7 max-w-[180px] items-center gap-1.5 rounded-full border border-slate-200 bg-white px-2 text-[11px] font-semibold text-slate-700 transition hover:border-indigo-300 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                          busyId === label.id && 'opacity-60',
                        )}
                        aria-label={t('taskLabel.addLabel2', { name: label.name })}
                      >
                        <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                        <span className="truncate">{label.name}</span>
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          )}
        </div>
      )}

      {error && (
        <p className="flex items-start gap-1.5 text-[11px] text-rose-700" role="alert">
          <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0" />
          <span>{error}</span>
        </p>
      )}
    </div>
  );
}