import { useEffect, useMemo, useState } from 'react';
import clsx from 'clsx';
import { attachTaskLabel, detachTaskLabel, listBoardLabels } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import type { BoardLabel, TaskLabel } from '../../types/board';
import { AlertCircleIcon, PlusIcon, TagIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

interface TaskLabelPickerProps {
  boardId: string;
  taskId: string;
  labels: TaskLabel[];
  canEdit: boolean;
  /** Bumped by the board feed after LABEL_CATALOG_CHANGED so a second browser sees catalog edits. */
  catalogRefreshVersion?: number;
  onChange(labels: TaskLabel[]): void;
}

function pickerError(reason: unknown): string {
  const code = problemCode(reason);
  if (code === 'TASK_LABEL_LIMIT_REACHED') return 'Công việc đã có tối đa 10 nhãn.';
  if (code === 'BOARD_ARCHIVED') return 'Board đã lưu trữ nên không thể đổi nhãn.';
  if (code === 'RATE_LIMIT_EXCEEDED') return `Bạn thao tác quá nhanh. Thử lại sau ${retryAfterSeconds(reason) ?? 5} giây.`;
  if (code === 'RESOURCE_NOT_FOUND') return 'Nhãn hoặc công việc không còn tồn tại.';
  return 'Không cập nhật được nhãn. Vui lòng thử lại.';
}

export function TaskLabelPicker({
  boardId,
  taskId,
  labels,
  canEdit,
  catalogRefreshVersion = 0,
  onChange,
}: TaskLabelPickerProps) {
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
        if (!controller.signal.aborted) setError('Không tải được danh sách nhãn của bảng.');
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [boardId, catalogRefreshVersion, request]);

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
      setError(pickerError(reason));
    } finally {
      setBusyId(null);
    }
  };

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-700">
        <TagIcon className="size-3.5 text-slate-500" />
        <span>Nhãn</span>
      </div>

      {labels.length === 0 ? (
        <p className="text-xs text-slate-500">Chưa gắn nhãn nào.</p>
      ) : (
        <ul className="flex flex-wrap gap-1.5" aria-label="Nhãn đã gắn">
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
                  aria-label={`Gỡ nhãn ${label.name}`}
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
            type="button"
            onClick={() => setOpen((value) => !value)}
            aria-expanded={open}
            aria-controls="task-label-catalog"
            className="inline-flex min-h-8 items-center gap-1 rounded-lg px-2 text-[11px] font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <PlusIcon className="size-3" />
            <span>{open ? 'Ẩn danh sách nhãn' : 'Gắn nhãn'}</span>
          </button>
          {open && (
            <div id="task-label-catalog" className="mt-1 rounded-xl border border-slate-200 bg-slate-50/70 p-2">
              {loading ? (
                <span className="flex items-center gap-1.5 text-[11px] text-slate-600" role="status">
                  <LoadingSpinner className="size-3 text-indigo-600" />
                  Đang tải nhãn…
                </span>
              ) : available.length === 0 ? (
                <span className="text-[11px] text-slate-500">
                  {catalog.length === 0 ? 'Bảng chưa có nhãn. Quản lý nhãn từ thanh công cụ của bảng.' : 'Đã gắn tất cả nhãn có sẵn.'}
                </span>
              ) : (
                <ul className="flex max-h-40 flex-wrap gap-1.5 overflow-y-auto" aria-label="Nhãn có thể gắn">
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
                        aria-label={`Gắn nhãn ${label.name}`}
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