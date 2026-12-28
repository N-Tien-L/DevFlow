import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import {
  createTaskChecklistItem,
  deleteTaskChecklistItem,
  listTaskChecklistItems,
  updateTaskChecklistItem,
} from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import type { TaskChecklistItem } from '../../types/board';
import {
  AlertCircleIcon,
  CheckSquareIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  EditPencilIcon,
  PlusIcon,
  TrashIcon,
  XIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import { taskPanelClass } from './taskPanel';

export const MAX_CHECKLIST_ITEMS = 50;

export interface TaskChecklistSectionProps {
  taskId: string;
  canEdit: boolean;
  refreshVersion?: number;
  onProgressChange?(completed: number, total: number): void;
}

function checklistErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'CHECKLIST_LIMIT_REACHED') {
    return t('taskChecklist.theTaskHasReachedThe', { maxChecklistItems: MAX_CHECKLIST_ITEMS });
  }
  if (code === 'TASK_ARCHIVED' || code === 'BOARD_ARCHIVED') {
    return t('taskChecklist.theTaskOrBoardIs');
  }
  if (code === 'CHECKLIST_TITLE_REQUIRED' || code === 'CHECKLIST_TITLE_TOO_LONG' || code === 'VALIDATION_FAILED') {
    return t('taskAiFix.checklistItemsMustBe1');
  }
  if (code === 'RATE_LIMIT_EXCEEDED') {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (code === 'RESOURCE_NOT_FOUND') {
    return t('taskChecklist.theChecklistItemOrTask');
  }
  return t('taskChecklist.couldNotUpdateTheChecklist');
}

function sortChecklistItems(items: TaskChecklistItem[]): TaskChecklistItem[] {
  return [...items].sort((left, right) => left.position - right.position || left.id.localeCompare(right.id));
}

function reindexPositions(items: TaskChecklistItem[]): TaskChecklistItem[] {
  return items.map((item, index) => (item.position === index ? item : { ...item, position: index }));
}

export function TaskChecklistSection({
  taskId,
  canEdit,
  refreshVersion = 0,
  onProgressChange,
}: TaskChecklistSectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [items, setItems] = useState<TaskChecklistItem[]>([]);
  const itemsRef = useRef<TaskChecklistItem[]>([]);
  const activeTaskIdRef = useRef(taskId);
  const mutationControllerRef = useRef<AbortController | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [newTitle, setNewTitle] = useState('');
  const [adding, setAdding] = useState(false);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editDraft, setEditDraft] = useState('');
  const rateWait = useCountdown();

  itemsRef.current = items;
  activeTaskIdRef.current = taskId;

  const notifyProgress = useCallback(
    (nextItems: TaskChecklistItem[]) => {
      const completed = nextItems.filter((item) => item.completed).length;
      onProgressChange?.(completed, nextItems.length);
    },
    [onProgressChange],
  );

  // Reset local editor/list state and abort in-flight mutations on taskId change or unmount.
  useEffect(() => {
    itemsRef.current = [];
    setItems([]);
    setAdding(false);
    setBusyId(null);
    setEditingId(null);
    setEditDraft('');
    setNewTitle('');
    setActionError(null);
    setLoadError(null);
    return () => {
      mutationControllerRef.current?.abort();
      mutationControllerRef.current = null;
    };
  }, [taskId]);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    void listTaskChecklistItems(request, taskId, controller.signal)
      .then((result) => {
        if (controller.signal.aborted) return;
        const list = Array.isArray(result) ? sortChecklistItems(result) : [];
        itemsRef.current = list;
        setItems(list);
      })
      .catch(() => {
        if (!controller.signal.aborted) {
          setLoadError(t('taskChecklist.couldNotLoadTheChecklist'));
        }
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoading(false);
      });
    return () => controller.abort();
  }, [refreshVersion, request, taskId, t]);

  const completedCount = items.filter((item) => item.completed).length;
  const totalCount = items.length;
  const atCapacity = totalCount >= MAX_CHECKLIST_ITEMS;
  const progressPercent = totalCount > 0 ? Math.round((completedCount / totalCount) * 100) : 0;

  const handleError = (reason: unknown) => {
    if (problemCode(reason) === 'RATE_LIMIT_EXCEEDED') {
      rateWait.start(retryAfterSeconds(reason) ?? 5);
    }
    setActionError(checklistErrorMessage(reason, t));
  };

  const beginMutation = () => {
    mutationControllerRef.current?.abort();
    const controller = new AbortController();
    mutationControllerRef.current = controller;
    return controller;
  };

  const isStaleMutation = (controller: AbortController, requestTaskId: string) =>
    controller.signal.aborted || activeTaskIdRef.current !== requestTaskId;

  const finishMutation = (controller: AbortController) => {
    if (mutationControllerRef.current === controller) {
      mutationControllerRef.current = null;
    }
  };

  const handleAdd = async () => {
    const trimmed = newTitle.trim();
    if (!canEdit || adding || busyId !== null || rateWait.active || atCapacity) return;
    if (!trimmed || [...trimmed].length > 255) {
      setActionError(t('taskAiFix.checklistItemsMustBe1'));
      return;
    }
    const requestTaskId = taskId;
    const controller = beginMutation();
    setAdding(true);
    setActionError(null);
    try {
      const created = await createTaskChecklistItem(request, requestTaskId, trimmed, controller.signal);
      if (isStaleMutation(controller, requestTaskId)) return;
      const current = itemsRef.current;
      // Deduplicate in case a STOMP CARD_CHECKLIST_CHANGED refetch already populated created.id.
      const merged = current.some((entry) => entry.id === created.id)
        ? current.map((entry) => (entry.id === created.id ? created : entry))
        : [...current, created];
      const next = reindexPositions(sortChecklistItems(merged));
      itemsRef.current = next;
      setItems(next);
      notifyProgress(next);
      setNewTitle('');
    } catch (reason) {
      if (isStaleMutation(controller, requestTaskId)) return;
      handleError(reason);
    } finally {
      finishMutation(controller);
      if (!isStaleMutation(controller, requestTaskId)) setAdding(false);
    }
  };

  const handleToggle = async (item: TaskChecklistItem) => {
    if (!canEdit || busyId !== null || adding || rateWait.active) return;
    const requestTaskId = taskId;
    const controller = beginMutation();
    setBusyId(item.id);
    setActionError(null);
    try {
      const updated = await updateTaskChecklistItem(
        request,
        requestTaskId,
        item.id,
        { completed: !item.completed },
        controller.signal,
      );
      if (isStaleMutation(controller, requestTaskId)) return;
      const next = itemsRef.current.map((entry) => (entry.id === updated.id ? updated : entry));
      itemsRef.current = next;
      setItems(next);
      notifyProgress(next);
    } catch (reason) {
      if (isStaleMutation(controller, requestTaskId)) return;
      handleError(reason);
    } finally {
      finishMutation(controller);
      if (!isStaleMutation(controller, requestTaskId)) setBusyId(null);
    }
  };

  const startEdit = (item: TaskChecklistItem) => {
    if (!canEdit || busyId !== null || adding) return;
    setActionError(null);
    setEditingId(item.id);
    setEditDraft(item.title);
  };

  const cancelEdit = () => {
    setEditingId(null);
    setEditDraft('');
  };

  const saveEdit = async (item: TaskChecklistItem) => {
    if (!canEdit || busyId !== null || adding || rateWait.active) return;
    const trimmed = editDraft.trim();
    if (!trimmed || [...trimmed].length > 255) {
      setActionError(t('taskAiFix.checklistItemsMustBe1'));
      return;
    }
    if (trimmed === item.title) {
      cancelEdit();
      return;
    }
    const requestTaskId = taskId;
    const controller = beginMutation();
    setBusyId(item.id);
    setActionError(null);
    try {
      const updated = await updateTaskChecklistItem(
        request,
        requestTaskId,
        item.id,
        { title: trimmed },
        controller.signal,
      );
      if (isStaleMutation(controller, requestTaskId)) return;
      const next = itemsRef.current.map((entry) => (entry.id === updated.id ? updated : entry));
      itemsRef.current = next;
      setItems(next);
      cancelEdit();
    } catch (reason) {
      if (isStaleMutation(controller, requestTaskId)) return;
      handleError(reason);
    } finally {
      finishMutation(controller);
      if (!isStaleMutation(controller, requestTaskId)) setBusyId(null);
    }
  };

  const handleReorder = async (index: number, targetIndex: number) => {
    if (!canEdit || busyId !== null || adding || rateWait.active) return;
    if (targetIndex < 0 || targetIndex >= items.length || targetIndex === index) return;
    const target = items[index];
    if (!target) return;
    const requestTaskId = taskId;
    const controller = beginMutation();
    setBusyId(target.id);
    setActionError(null);
    try {
      const updated = await updateTaskChecklistItem(
        request,
        requestTaskId,
        target.id,
        { position: targetIndex },
        controller.signal,
      );
      if (isStaleMutation(controller, requestTaskId)) return;
      const current = itemsRef.current;
      const currentPos = current.findIndex((entry) => entry.id === target.id);
      if (currentPos !== -1) {
        const reordered = [...current];
        reordered.splice(currentPos, 1);
        reordered.splice(targetIndex, 0, updated);
        const next = reindexPositions(reordered);
        itemsRef.current = next;
        setItems(next);
      }
    } catch (reason) {
      if (isStaleMutation(controller, requestTaskId)) return;
      handleError(reason);
    } finally {
      finishMutation(controller);
      if (!isStaleMutation(controller, requestTaskId)) setBusyId(null);
    }
  };

  const handleDelete = async (item: TaskChecklistItem) => {
    if (!canEdit || busyId !== null || adding || rateWait.active) return;
    const requestTaskId = taskId;
    const controller = beginMutation();
    setBusyId(item.id);
    setActionError(null);
    try {
      await deleteTaskChecklistItem(request, requestTaskId, item.id, controller.signal);
      if (isStaleMutation(controller, requestTaskId)) return;
      if (editingId === item.id) cancelEdit();
      const next = reindexPositions(itemsRef.current.filter((entry) => entry.id !== item.id));
      itemsRef.current = next;
      setItems(next);
      notifyProgress(next);
    } catch (reason) {
      if (isStaleMutation(controller, requestTaskId)) return;
      handleError(reason);
    } finally {
      finishMutation(controller);
      if (!isStaleMutation(controller, requestTaskId)) setBusyId(null);
    }
  };

  return (
    <section
      className={taskPanelClass}
      aria-label={t('taskChecklist.subtaskList')}
      data-testid="task-checklist-section"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <CheckSquareIcon className="size-4 text-indigo-600" />
          <h3 className="text-sm font-bold text-slate-900">{t('taskChecklist.subtaskList')}</h3>
          <span
            data-testid="checklist-progress-count"
            className={clsx(
              'tabular-nums rounded-full px-2 py-0.5 text-[11px] font-semibold',
              totalCount > 0 && completedCount === totalCount
                ? 'bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-200'
                : 'bg-slate-100 text-slate-600',
            )}
          >
            {completedCount}/{totalCount}
          </span>
        </div>
        {totalCount > 0 && (
          <span className="tabular-nums text-[11px] font-semibold text-slate-500">
            {progressPercent}%
          </span>
        )}
      </div>

      {totalCount > 0 && (
        <div className="mt-2.5 h-1.5 w-full overflow-hidden rounded-full bg-slate-100" aria-hidden="true">
          <div
            className={clsx(
              'h-full rounded-full transition-all duration-200',
              completedCount === totalCount ? 'bg-emerald-500' : 'bg-indigo-600',
            )}
            style={{ width: `${progressPercent}%` }}
          />
        </div>
      )}

      {loading && items.length === 0 && (
        <div className="mt-3 flex items-center gap-2 text-xs text-slate-500" role="status">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          <span>{t('taskChecklist.loadingChecklist')}</span>
        </div>
      )}

      {loadError && (
        <p className="mt-3 flex items-center gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
          <AlertCircleIcon className="size-3.5 shrink-0" />
          <span>{loadError}</span>
        </p>
      )}

      {!loading && !loadError && items.length === 0 && (
        <p className="mt-3 rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-3.5 py-3 text-center text-xs text-slate-500">
          {t('taskChecklist.noChecklistItemsYetBreak')}
        </p>
      )}

      {items.length > 0 && (
        <ul className="mt-3 space-y-1.5" aria-label={t('taskChecklist.checklistItems')}>
          {items.map((item, index) => {
            // The editor hides while read-only and returns with its draft, e.g. after a save or a connection loss.
            const isEditing = canEdit && editingId === item.id;
            const isBusy = busyId === item.id;
            return (
              <li
                key={item.id}
                data-testid={`checklist-item-${item.id}`}
                className="flex items-start gap-2 rounded-xl border border-slate-100 bg-slate-50/75 px-2.5 py-2 transition hover:border-slate-200"
              >
                <input
                  type="checkbox"
                  checked={item.completed}
                  disabled={!canEdit || busyId !== null || adding || rateWait.active}
                  onChange={() => void handleToggle(item)}
                  aria-label={t('taskChecklist.markAsDone', { title: item.title })}
                  className="mt-0.5 size-4 shrink-0 rounded border-slate-300 text-indigo-600 focus:ring-2 focus:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-60"
                />

                <div className="min-w-0 flex-1">
                  {isEditing ? (
                    <div className="flex flex-wrap items-center gap-1.5">
                      <input
                        type="text"
                        value={editDraft}
                        maxLength={255}
                        disabled={!canEdit || isBusy}
                        aria-label={t('taskChecklist.editChecklistItemText')}
                        onChange={(event) => setEditDraft(event.target.value)}
                        onKeyDown={(event) => {
                          if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                            event.preventDefault();
                            void saveEdit(item);
                          } else if (event.key === 'Escape') {
                            event.preventDefault();
                            event.stopPropagation();
                            cancelEdit();
                          }
                        }}
                        className="min-h-8 min-w-0 flex-1 rounded-lg border border-indigo-300 bg-white px-2.5 py-1 text-xs text-slate-900 outline-none focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20"
                      />
                      <button
                        type="button"
                        disabled={!canEdit || isBusy || rateWait.active}
                        onClick={() => void saveEdit(item)}
                        className="inline-flex min-h-8 items-center rounded-lg bg-indigo-600 px-2.5 text-xs font-semibold text-white transition hover:bg-indigo-700 disabled:opacity-50"
                      >
                        {t('boardCustomFields.save')}
                      </button>
                      <button
                        type="button"
                        disabled={isBusy}
                        onClick={cancelEdit}
                        aria-label={t('taskChecklist.cancelEditingChecklistItem')}
                        className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-200/70 hover:text-slate-800"
                      >
                        <XIcon className="size-3.5" />
                      </button>
                    </div>
                  ) : (
                    <span
                      className={clsx(
                        'block break-words text-sm leading-5',
                        item.completed ? 'text-slate-400 line-through' : 'text-slate-800',
                      )}
                    >
                      {item.title}
                    </span>
                  )}
                </div>

                {canEdit && !isEditing && (
                  <div className="flex shrink-0 items-center gap-0.5">
                    <button
                      type="button"
                      disabled={index === 0 || busyId !== null || adding || rateWait.active}
                      onClick={() => void handleReorder(index, index - 1)}
                      aria-label={t('taskChecklist.moveUp', { title: item.title })}
                      className="grid size-7 place-items-center rounded-lg text-slate-400 transition hover:bg-white hover:text-slate-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-35"
                    >
                      <ChevronUpIcon className="size-3.5" />
                    </button>
                    <button
                      type="button"
                      disabled={index === items.length - 1 || busyId !== null || adding || rateWait.active}
                      onClick={() => void handleReorder(index, index + 1)}
                      aria-label={t('taskChecklist.moveDown', { title: item.title })}
                      className="grid size-7 place-items-center rounded-lg text-slate-400 transition hover:bg-white hover:text-slate-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-35"
                    >
                      <ChevronDownIcon className="size-3.5" />
                    </button>
                    <button
                      type="button"
                      disabled={busyId !== null || adding || rateWait.active}
                      onClick={() => startEdit(item)}
                      aria-label={t('taskChecklist.edit', { title: item.title })}
                      className="grid size-7 place-items-center rounded-lg text-slate-400 transition hover:bg-white hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-35"
                    >
                      <EditPencilIcon className="size-3.5" />
                    </button>
                    <button
                      type="button"
                      disabled={busyId !== null || adding || rateWait.active}
                      onClick={() => void handleDelete(item)}
                      aria-label={t('taskChecklist.delete', { title: item.title })}
                      className="grid size-7 place-items-center rounded-lg text-slate-400 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-35"
                    >
                      {isBusy ? <LoadingSpinner className="size-3" /> : <TrashIcon className="size-3.5" />}
                    </button>
                  </div>
                )}
              </li>
            );
          })}
        </ul>
      )}

      {actionError && (
        <p className="mt-2.5 flex items-start gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
          <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0" />
          <span>{actionError}</span>
        </p>
      )}

      {canEdit && (
        <div className="mt-3 border-t border-slate-100 pt-3">
          {atCapacity ? (
            <p className="text-xs font-medium text-amber-800" role="status">
              {t('taskChecklist.theLimitOfChecklistItems', { maxChecklistItems: MAX_CHECKLIST_ITEMS })}
            </p>
          ) : (
            <div className="flex flex-wrap items-center gap-2">
              <input
                type="text"
                value={newTitle}
                maxLength={255}
                disabled={adding || rateWait.active}
                onChange={(event) => setNewTitle(event.target.value)}
                onKeyDown={(event) => {
                  if (event.key === 'Enter' && !event.nativeEvent.isComposing) {
                    event.preventDefault();
                    void handleAdd();
                  }
                }}
                aria-label={t('taskChecklist.addANewChecklistItem')}
                placeholder={t('taskChecklist.addANewChecklistItem2')}
                className="min-h-9 min-w-0 flex-1 rounded-xl border border-slate-300/90 bg-white px-3 py-1.5 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
              />
              <button
                type="button"
                disabled={adding || busyId !== null || rateWait.active || !newTitle.trim()}
                onClick={() => void handleAdd()}
                className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-xl bg-indigo-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {adding ? <LoadingSpinner className="size-3.5 text-white" /> : <PlusIcon className="size-3.5" />}
                <span>{rateWait.active ? t('boardCalendar.waitS', { remaining: rateWait.remaining }) : t('ai.summary.addItem')}</span>
              </button>
            </div>
          )}
        </div>
      )}
    </section>
  );
}
