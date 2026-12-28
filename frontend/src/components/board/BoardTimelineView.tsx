import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import clsx from 'clsx';
import { getBoardSchedule, patchTaskSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { activeFilterCount, addLocalDays, startOfLocalDay, type BoardFilterState } from '../../board/boardFilters';
import { boardCrudErrorMessage, resolveTaskAssigneeIds, validateScheduleRange } from '../../board/boardValidation';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import {
  diffCalendarDays,
  formatIsoDate,
  formatPeriodHeading,
  formatShortDayMonth,
  getTimelineWindow,
  isSameLocalDay,
  isScheduleTaskOverdue,
  matchesScheduleFilters,
  shiftTimelineAnchor,
  taskDaySpan,
  toDateTimeLocalInput,
  type TimelineZoom,
} from '../../board/scheduleDateUtils';
import { useCountdown } from '../../hooks/useCountdown';
import {
  ApiError,
  type BoardScheduleResponse,
  type BoardScheduleTaskItem,
  type ColumnStatusCategory,
  type TaskDetail,
  type WorkspaceMember,
} from '../../types/board';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  BanIcon,
  CalendarIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  EditPencilIcon,
  GanttChartIcon,
  RefreshIcon,
  XIcon,
} from '../common/Icons';
import { EmptyStatePanel, LoadingSpinner, STATUS_CATEGORY_META } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import { useStableT } from '../../utils/useStableT';

export interface BoardTimelineViewProps {
  boardId: string;
  boardArchived: boolean;
  canEdit: boolean;
  filters: BoardFilterState;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  refreshVersion: number;
  now: Date;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
  onScheduleUpdated?(task: TaskDetail): void;
  onClearFilters(): void;
  initialAnchorDate?: Date;
}

const BAR_TONE_BY_STATUS: Record<ColumnStatusCategory, string> = {
  TODO: 'border-slate-300 bg-slate-100 text-slate-800 hover:bg-slate-200/80',
  IN_PROGRESS: 'border-sky-300 bg-sky-100/95 text-sky-950 hover:bg-sky-200/80',
  IN_REVIEW: 'border-violet-300 bg-violet-100/95 text-violet-950 hover:bg-violet-200/80',
  DONE: 'border-emerald-300 bg-emerald-100/95 text-emerald-950 hover:bg-emerald-200/80',
};

interface EditingScheduleState {
  task: BoardScheduleTaskItem;
  startLocal: string;
  dueLocal: string;
  originalStartLocal: string;
  originalDueLocal: string;
  originalStartIso: string | null;
  originalDueIso: string | null;
}

export function BoardTimelineView({
  boardId,
  boardArchived,
  canEdit,
  filters,
  membersById,
  refreshVersion,
  now,
  onOpenTask,
  onScheduleUpdated,
  onClearFilters,
  initialAnchorDate,
}: BoardTimelineViewProps) {
  const t = useStableT();
  const { t: renderT } = useI18n();
  const { request } = useAuth();
  const [zoom, setZoom] = useState<TimelineZoom>('month');
  const [anchorDate, setAnchorDate] = useState<Date>(() => startOfLocalDay(initialAnchorDate ?? now));
  const [schedule, setSchedule] = useState<BoardScheduleResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);

  const [editing, setEditing] = useState<EditingScheduleState | null>(null);
  const [savingSchedule, setSavingSchedule] = useState(false);
  const [editorError, setEditorError] = useState<string | null>(null);
  const [editorSuccess, setEditorSuccess] = useState<string | null>(null);
  const [editorNotice, setEditorNotice] = useState<string | null>(null);

  const loadWait = useCountdown();
  const startLoadWait = loadWait.start;
  const saveWait = useCountdown();
  const fetchSequenceRef = useRef(0);
  const savingScheduleRef = useRef(false);
  const mutationControllerRef = useRef<AbortController | null>(null);
  const activeBoardIdRef = useRef(boardId);
  activeBoardIdRef.current = boardId;

  const timelineWindow = useMemo(() => getTimelineWindow(anchorDate, zoom), [anchorDate, zoom]);
  // Pad API query by +/- 1 day so local-vs-UTC timezone offsets never clip boundary tasks.
  const queryFrom = useMemo(() => formatIsoDate(addLocalDays(timelineWindow.start, -1)), [timelineWindow.start]);
  const queryTo = useMemo(() => formatIsoDate(addLocalDays(timelineWindow.end, 1)), [timelineWindow.end]);
  const periodHeading = useMemo(
    () => formatPeriodHeading(timelineWindow.start, timelineWindow.end, zoom === 'month', anchorDate, renderT),
    [anchorDate, timelineWindow.end, timelineWindow.start, zoom, renderT],
  );

  useEffect(() => () => {
    mutationControllerRef.current?.abort();
    mutationControllerRef.current = null;
    savingScheduleRef.current = false;
  }, [boardId]);

  useEffect(() => {
    const controller = new AbortController();
    const sequence = ++fetchSequenceRef.current;
    const requestedBoardId = boardId;
    setLoading(true);
    setError(null);
    void getBoardSchedule(request, requestedBoardId, { from: queryFrom, to: queryTo }, controller.signal)
      .then((response) => {
        if (controller.signal.aborted || sequence !== fetchSequenceRef.current || activeBoardIdRef.current !== requestedBoardId) {
          return;
        }
        setSchedule(response);
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted || sequence !== fetchSequenceRef.current || activeBoardIdRef.current !== requestedBoardId) {
          return;
        }
        if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
          startLoadWait(retryAfterSeconds(reason) ?? 5);
        }
        setError(boardCrudErrorMessage(reason, t('boardTimeline.couldNotLoadTimelineData'), t));
      })
      .finally(() => {
        if (!controller.signal.aborted && sequence === fetchSequenceRef.current && activeBoardIdRef.current === requestedBoardId) {
          setLoading(false);
        }
      });
    return () => controller.abort();
  }, [boardId, queryFrom, queryTo, refreshVersion, reloadNonce, request, startLoadWait, t]);

  const filtersActive = activeFilterCount(filters) > 0;
  const visibleTasks = useMemo(() => {
    const rawTasks = schedule?.tasks ?? [];
    const windowStart = timelineWindow.start;
    const windowEnd = timelineWindow.end;
    return rawTasks.filter((task) => {
      if (!matchesScheduleFilters(task, filters, now)) return false;
      const span = taskDaySpan(task);
      if (!span) return false;
      return diffCalendarDays(windowStart, span.endDay) >= 0
        && diffCalendarDays(span.startDay, windowEnd) >= 0;
    });
  }, [filters, now, schedule?.tasks, timelineWindow.end, timelineWindow.start]);

  const tasksById = useMemo(
    () => new Map((schedule?.tasks ?? []).map((task) => [task.id, task])),
    [schedule?.tasks],
  );

  // Reconcile an open quick schedule editor whenever the board schedule refreshes (e.g., STOMP or 412 recovery).
  useEffect(() => {
    if (!editing || !schedule || savingSchedule) return;
    const refreshed = schedule.tasks.find((item) => item.id === editing.task.id);
    if (!refreshed) {
      setEditing(null);
      setEditorError(null);
      setEditorNotice(t('boardTimeline.theTaskBeingRescheduledIs'));
      return;
    }
    if (
      refreshed.version === editing.task.version
      && refreshed.title === editing.task.title
      && refreshed.startDate === editing.task.startDate
      && refreshed.dueDate === editing.task.dueDate
    ) {
      return;
    }
    const nextOriginalStartLocal = toDateTimeLocalInput(refreshed.startDate);
    const nextOriginalDueLocal = toDateTimeLocalInput(refreshed.dueDate);
    setEditing((current) => {
      if (!current || current.task.id !== refreshed.id) return current;
      const startUnedited = current.startLocal === current.originalStartLocal;
      const dueUnedited = current.dueLocal === current.originalDueLocal;
      return {
        task: refreshed,
        startLocal: startUnedited ? nextOriginalStartLocal : current.startLocal,
        dueLocal: dueUnedited ? nextOriginalDueLocal : current.dueLocal,
        originalStartLocal: nextOriginalStartLocal,
        originalDueLocal: nextOriginalDueLocal,
        originalStartIso: refreshed.startDate,
        originalDueIso: refreshed.dueDate,
      };
    });
  }, [editing, savingSchedule, schedule, t]);

  const editTriggerRef = useRef<HTMLButtonElement>(null);
  const editStartRef = useRef<HTMLInputElement>(null);
  const editingTaskId = editing?.task.id;
  useEffect(() => {
    if (editingTaskId) editStartRef.current?.focus();
    else if (editTriggerRef.current) {
      editTriggerRef.current.focus();
      editTriggerRef.current = null;
    }
  }, [editingTaskId]);
  const openEditor = useCallback((task: BoardScheduleTaskItem, trigger: HTMLButtonElement) => {
    if (!canEdit || boardArchived || savingScheduleRef.current) return;
    if (editingTaskId === task.id) {
      editStartRef.current?.focus();
      return;
    }
    editTriggerRef.current = trigger;
    setEditorError(null);
    setEditorSuccess(null);
    setEditorNotice(null);
    const startLocal = toDateTimeLocalInput(task.startDate);
    const dueLocal = toDateTimeLocalInput(task.dueDate);
    setEditing({
      task,
      startLocal,
      dueLocal,
      originalStartLocal: startLocal,
      originalDueLocal: dueLocal,
      originalStartIso: task.startDate,
      originalDueIso: task.dueDate,
    });
  }, [boardArchived, canEdit, editingTaskId]);

  const closeEditor = useCallback(() => {
    if (savingScheduleRef.current) return;
    setEditing(null);
    setEditorError(null);
  }, []);

  const submitScheduleEdit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!editing || savingScheduleRef.current || saveWait.active || !canEdit || boardArchived) return;
    setEditorError(null);
    setEditorSuccess(null);
    setEditorNotice(null);

    const targetTask = editing.task;
    let nextStart: string | null;
    if (editing.startLocal === editing.originalStartLocal) {
      nextStart = editing.originalStartIso;
    } else if (!editing.startLocal.trim()) {
      nextStart = null;
    } else {
      const parsed = new Date(editing.startLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setEditorError(t('boardTimeline.theStartDateIsNot'));
        return;
      }
      if (toDateTimeLocalInput(parsed.toISOString()) !== editing.startLocal) {
        setEditorError(t('boardTimeline.theStartTimeDoesNot'));
        return;
      }
      nextStart = parsed.toISOString();
    }

    let nextDue: string | null;
    if (editing.dueLocal === editing.originalDueLocal) {
      nextDue = editing.originalDueIso;
    } else if (!editing.dueLocal.trim()) {
      nextDue = null;
    } else {
      const parsed = new Date(editing.dueLocal);
      if (!Number.isFinite(parsed.getTime())) {
        setEditorError(t('boardTimeline.theDueDateIsNot'));
        return;
      }
      if (toDateTimeLocalInput(parsed.toISOString()) !== editing.dueLocal) {
        setEditorError(t('boardTimeline.theDueTimeDoesNot'));
        return;
      }
      nextDue = parsed.toISOString();
    }

    const rangeError = validateScheduleRange(nextStart, nextDue, t);
    if (rangeError) {
      setEditorError(rangeError);
      return;
    }

    const controller = new AbortController();
    mutationControllerRef.current = controller;
    savingScheduleRef.current = true;
    setSavingSchedule(true);
    const targetBoardId = boardId;
    try {
      const updated = await patchTaskSchedule(
        request,
        { id: targetTask.id, version: targetTask.version },
        { startDate: nextStart, dueDate: nextDue },
        controller.signal,
      );
      if (controller.signal.aborted || activeBoardIdRef.current !== targetBoardId) return;
      setEditing(null);
      setEditorSuccess(t('boardTimeline.updatedTheScheduleFor', { value: updated.taskKey || updated.title }));
      onScheduleUpdated?.(updated);
      setReloadNonce((n) => n + 1);
    } catch (reason) {
      if (controller.signal.aborted || activeBoardIdRef.current !== targetBoardId) return;
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
        saveWait.start(retryAfterSeconds(reason) ?? 5);
      }
      if (reason instanceof ApiError && (reason.status === 412 || reason.status === 409)) {
        setReloadNonce((n) => n + 1);
      }
      setEditorError(boardCrudErrorMessage(reason, t('boardTimeline.couldNotUpdateTheTask'), t));
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      savingScheduleRef.current = false;
      if (!controller.signal.aborted && activeBoardIdRef.current === targetBoardId) {
        setSavingSchedule(false);
      }
    }
  };

  const gridRef = useRef<HTMLDivElement>(null);
  const editorReadOnly = !canEdit || boardArchived;

  const totalDays = timelineWindow.days.length;
  const todayIndex = timelineWindow.days.findIndex((day) => isSameLocalDay(day, now));
  const columns = schedule?.columns ?? [];
  const overloadedColumns = columns.filter((col) => col.wipExceeded);
  const displayError = loadWait.active
    ? t('boardCalendar.youAreDoingThatToo', { remaining: loadWait.remaining })
    : error;

  return (
    <section
      aria-label={t('boardTimeline.timelineGanttView')}
      data-testid="board-timeline-view"
      className="space-y-3.5"
    >
      {/* Top Timeline Controls */}
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-2">
          <div
            role="group"
            aria-label={t('boardTimeline.timePeriodNavigation')}
            className="inline-flex items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-0.5"
          >
            <button
              type="button"
              data-testid="timeline-prev"
              aria-label={t('boardCalendar.previousPeriod')}
              onClick={() => setAnchorDate((current) => shiftTimelineAnchor(current, zoom, -1))}
              className="grid size-8 place-items-center rounded-lg text-slate-600 transition hover:bg-white hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <ChevronLeftIcon className="size-4" />
            </button>
            <button
              type="button"
              data-testid="timeline-today"
              onClick={() => setAnchorDate(startOfLocalDay(now))}
              className="min-h-8 rounded-lg px-2.5 text-xs font-semibold text-slate-700 transition hover:bg-white hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              {t('board.filters.dueToday')}
            </button>
            <button
              type="button"
              data-testid="timeline-next"
              aria-label={t('boardCalendar.nextPeriod')}
              onClick={() => setAnchorDate((current) => shiftTimelineAnchor(current, zoom, 1))}
              className="grid size-8 place-items-center rounded-lg text-slate-600 transition hover:bg-white hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <ChevronRightIcon className="size-4" />
            </button>
          </div>

          <h2
            data-testid="timeline-period-heading"
            className="text-sm font-bold tracking-tight text-slate-900 sm:text-base"
          >
            {periodHeading}
          </h2>

          {loading && schedule && (
            <span className="inline-flex items-center gap-1.5 text-xs text-slate-500" role="status">
              <LoadingSpinner className="size-3.5 text-indigo-600" />
              <span>{t('boardCalendar.updating')}</span>
            </span>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          {visibleTasks.length > 0 && (
            <label className="min-w-0">
              <span className="sr-only">{t('boardTimeline.jumpToTask')}</span>
              <select
                data-testid="timeline-jump"
                value=""
                onChange={(event) => {
                  const bar = gridRef.current?.querySelector<HTMLElement>(`[data-testid="timeline-bar-${event.target.value}"]`);
                  bar?.scrollIntoView?.({ block: 'center', inline: 'center' });
                  bar?.focus({ preventScroll: true });
                }}
                className="min-h-9 w-44 max-w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2 text-xs font-semibold text-[var(--df-ink-secondary)]"
              >
                <option value="" disabled>{t('boardTimeline.jumpToTask')}</option>
                {visibleTasks.map((task) => (
                  <option key={task.id} value={task.id}>{task.taskKey ? `${task.taskKey} · ` : ''}{task.title}</option>
                ))}
              </select>
            </label>
          )}
          {schedule && schedule.unscheduledCount > 0 && (
            <span
              data-testid="timeline-unscheduled-notice"
              className="inline-flex items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-1 text-xs font-semibold text-slate-700 ring-1 ring-inset ring-slate-200/90"
            >
              <CalendarIcon className="size-3.5 text-slate-500" />
              <span className="tabular-nums">{t('boardCalendar.unscheduledTasks', { unscheduledCount: schedule.unscheduledCount })}</span>
            </span>
          )}

          <div
            role="group"
            aria-label={t('boardTimeline.timelineZoomLevel')}
            className="inline-flex items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-0.5"
          >
            <button
              type="button"
              data-testid="timeline-zoom-week"
              aria-pressed={zoom === 'week'}
              onClick={() => setZoom('week')}
              className={clsx(
                'min-h-8 rounded-lg px-2.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                zoom === 'week'
                  ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xs'
                  : 'text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]',
              )}
            >
              {t('boardCalendar.week')}
            </button>
            <button
              type="button"
              data-testid="timeline-zoom-month"
              aria-pressed={zoom === 'month'}
              onClick={() => setZoom('month')}
              className={clsx(
                'min-h-8 rounded-lg px-2.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                zoom === 'month'
                  ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xs'
                  : 'text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]',
              )}
            >
              {t('boardCalendar.month')}
            </button>
          </div>
        </div>
      </div>

      {/* Column WIP Summary Strip */}
      {columns.length > 0 && (
        <div
          data-testid="timeline-wip-summary"
          className="flex flex-wrap items-center gap-2 border-t border-slate-200 pt-3 text-xs"
          aria-label={t('boardTimeline.wipLimitSummaryByColumn')}
        >
          <span className="font-semibold text-[var(--df-ink-secondary)]">{t('boardTimeline.columnWip')}</span>
          {columns.map((col) => {
            const meta = STATUS_CATEGORY_META[col.statusCategory] ?? STATUS_CATEGORY_META.TODO;
            return (
              <span
                key={col.columnId}
                role={col.wipExceeded ? 'status' : undefined}
                data-testid={col.wipExceeded ? 'timeline-wip-warning' : 'timeline-wip-pill'}
                aria-label={
                  col.wipExceeded
                    ? t('boardTimeline.columnIsOverItsWip', { name: col.name, activeTaskCount: col.activeTaskCount, wipLimit: col.wipLimit })
                    : t('boardTimeline.tasks', { name: col.name, count: col.wipLimit !== null ? `${col.activeTaskCount}/${col.wipLimit}` : col.activeTaskCount })
                }
                className={clsx(
                  'tabular-nums inline-flex items-center gap-1.5 rounded-full px-2.5 py-0.5 font-semibold ring-1 ring-inset',
                  col.wipExceeded
                    ? 'bg-rose-50 text-rose-800 ring-rose-300'
                    : 'bg-slate-50 text-slate-700 ring-slate-200/90',
                )}
              >
                {col.wipExceeded ? (
                  <AlertTriangleIcon className="size-3.5 shrink-0 text-rose-600" />
                ) : (
                  <span className={clsx('size-2 rounded-full', meta.dot)} aria-hidden="true" />
                )}
                <span>{col.name}</span>
                <span className="font-bold">
                  {col.wipLimit !== null ? `${col.activeTaskCount}/${col.wipLimit}` : col.activeTaskCount}
                </span>
              </span>
            );
          })}
          {overloadedColumns.length > 0 && (
            <span className="text-[11px] font-semibold text-rose-700">
              {t('boardTimeline.columnsOverTheirWipLimit', { count: overloadedColumns.length })}
            </span>
          )}
        </div>
      )}

      {/* Feedback & Error Banners */}
      {editorNotice && (
        <div
          role="status"
          data-testid="timeline-editor-notice"
          className="flex items-center justify-between gap-2 rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2 text-xs font-semibold text-amber-900"
        >
          <span>{editorNotice}</span>
          <button
            type="button"
            onClick={() => setEditorNotice(null)}
            aria-label={t('boardTimeline.dismissNotice')}
            className="grid size-6 place-items-center rounded-md text-amber-700 hover:bg-amber-100"
          >
            <XIcon className="size-3.5" />
          </button>
        </div>
      )}

      {editorSuccess && (
        <div
          role="status"
          className="flex items-center justify-between gap-2 rounded-xl border border-emerald-200 bg-emerald-50 px-3.5 py-2 text-xs font-semibold text-emerald-900"
        >
          <span>{editorSuccess}</span>
          <button
            type="button"
            onClick={() => setEditorSuccess(null)}
            aria-label={t('boardTimeline.dismissNotice')}
            className="grid size-6 place-items-center rounded-md text-emerald-700 hover:bg-emerald-100"
          >
            <XIcon className="size-3.5" />
          </button>
        </div>
      )}

      {displayError && (
        <div
          role="alert"
          data-testid="timeline-error-banner"
          className="flex flex-wrap items-center justify-between gap-2.5 rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-900 sm:text-sm"
        >
          <div className="flex min-w-0 items-center gap-2">
            <AlertCircleIcon className="size-4 shrink-0 text-rose-600" />
            <span>{displayError}</span>
          </div>
          <button
            type="button"
            disabled={loading || loadWait.active}
            onClick={() => setReloadNonce((n) => n + 1)}
            className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-white px-3 py-1 text-xs font-semibold text-rose-700 ring-1 ring-inset ring-rose-200 transition hover:bg-rose-100/70 disabled:cursor-not-allowed disabled:opacity-50"
          >
            <RefreshIcon className="size-3.5" />
            <span>{loadWait.active ? t('boardCalendar.waitS', { remaining: loadWait.remaining }) : t('common.reload')}</span>
          </button>
        </div>
      )}

      {schedule?.truncated && (
        <div
          role="status"
          className="rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2 text-xs font-medium text-amber-900"
        >
          {t('boardCalendar.showingTheFirst2000')}
        </div>
      )}

      {/* Inline Quick Schedule Editor */}
      {editing && (
        <form
          onSubmit={(event) => void submitScheduleEdit(event)}
          onKeyDown={(event) => {
            if (event.key !== 'Escape' || event.defaultPrevented) return;
            event.preventDefault();
            closeEditor();
          }}
          noValidate
          data-testid="timeline-schedule-editor"
          className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4"
          aria-label={t('boardTimeline.editScheduleOfTask', { value: editing.task.taskKey ?? editing.task.title })}
        >
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div className="min-w-0">
              <p className="text-[11px] font-bold text-indigo-700">
                {t('boardTimeline.quickReschedule')}
              </p>
              <p className="truncate text-sm font-bold text-slate-900">
                {editing.task.taskKey ? `${editing.task.taskKey} · ` : ''}{editing.task.title}
              </p>
            </div>
            <button
              type="button"
              onClick={closeEditor}
              disabled={savingSchedule}
              aria-label={t('boardTimeline.closeScheduleEditor')}
              className="grid size-8 place-items-center rounded-lg text-slate-500 hover:bg-white hover:text-slate-900 disabled:opacity-50"
            >
              <XIcon className="size-4" />
            </button>
          </div>

          {editorError && (
            <p role="alert" className="mt-2 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800">
              {editorError}
            </p>
          )}

          <div className="mt-3 grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div className="min-w-0">
              <div className="mb-1 flex items-center justify-between">
                <label htmlFor="timeline-edit-start" className="text-xs font-semibold text-slate-700">{t('boardTimeline.startDate')}</label>
                {editing.startLocal && !savingSchedule && !editorReadOnly && (
                  <button
                    type="button"
                    onClick={() => setEditing((current) => current ? { ...current, startLocal: '' } : current)}
                    className="text-[11px] font-semibold text-slate-500 hover:text-rose-600"
                  >
                    {t('boardTimeline.clearDate')}
                  </button>
                )}
              </div>
              <input
                id="timeline-edit-start"
                ref={editStartRef}
                type="datetime-local"
                disabled={savingSchedule || editorReadOnly}
                value={editing.startLocal}
                onChange={(event) => {
                  setEditing((current) => current ? { ...current, startLocal: event.target.value } : current);
                  setEditorError(null);
                }}
                className="min-h-10 w-full rounded-xl border border-slate-300 bg-white px-3 py-1.5 text-sm text-slate-900 outline-none focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100 disabled:text-slate-500"
              />
            </div>

            <div className="min-w-0">
              <div className="mb-1 flex items-center justify-between">
                <label htmlFor="timeline-edit-due" className="text-xs font-semibold text-slate-700">{t('boardTaskPreview.dueDate')}</label>
                {editing.dueLocal && !savingSchedule && !editorReadOnly && (
                  <button
                    type="button"
                    onClick={() => setEditing((current) => current ? { ...current, dueLocal: '' } : current)}
                    className="text-[11px] font-semibold text-slate-500 hover:text-rose-600"
                  >
                    {t('boardTimeline.clearDueDate')}
                  </button>
                )}
              </div>
              <input
                id="timeline-edit-due"
                type="datetime-local"
                disabled={savingSchedule || editorReadOnly}
                value={editing.dueLocal}
                onChange={(event) => {
                  setEditing((current) => current ? { ...current, dueLocal: event.target.value } : current);
                  setEditorError(null);
                }}
                className="min-h-10 w-full rounded-xl border border-slate-300 bg-white px-3 py-1.5 text-sm text-slate-900 outline-none focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100 disabled:text-slate-500"
              />
            </div>
          </div>

          <div className="mt-3 flex flex-wrap items-center justify-end gap-2">
            <button
              type="button"
              onClick={closeEditor}
              disabled={savingSchedule}
              className="inline-flex min-h-9 items-center rounded-xl border border-slate-300 bg-white px-3.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-50"
            >
              {t('common.cancel')}
            </button>
            <button
              type="submit"
              disabled={savingSchedule || saveWait.active || editorReadOnly}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 text-xs font-semibold text-white shadow-2xs hover:bg-indigo-700 disabled:opacity-50"
            >
              {savingSchedule && <LoadingSpinner className="size-3.5 text-white" />}
              <span>
                {savingSchedule
                  ? t('workspaceSettings.saving')
                  : saveWait.active
                    ? t('boardTimeline.retryInS', { remaining: saveWait.remaining })
                    : t('boardTimeline.saveSchedule')}
              </span>
            </button>
          </div>
        </form>
      )}

      {/* Initial Loading Skeleton */}
      {loading && !schedule ? (
        <div
          role="status"
          aria-label={t('boardTimeline.loadingTaskTimeline')}
          className="space-y-2.5 rounded-2xl border border-slate-200/90 bg-white p-5"
        >
          <div className="flex items-center gap-2 text-sm font-medium text-slate-600">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>{t('boardTimeline.loadingTimelineData')}</span>
          </div>
          {[0, 1, 2, 3].map((row) => (
            <div key={row} className="h-10 animate-pulse rounded-xl bg-slate-100 motion-reduce:animate-none" aria-hidden="true" />
          ))}
        </div>
      ) : !schedule && displayError ? null : visibleTasks.length === 0 ? (
        <EmptyStatePanel
          icon={<GanttChartIcon className="size-6" />}
          title={
            filtersActive
              ? t('boardTimeline.noTasksMatchTheFilters')
              : t('boardTimeline.noScheduledTasksInThis')
          }
          description={
            filtersActive
              ? t('boardTimeline.tryClearingTheFiltersOr')
              : schedule && schedule.unscheduledCount > 0
                ? t('boardTimeline.tasksHaveNoStartDate', { unscheduledCount: schedule.unscheduledCount })
                : t('boardTimeline.setAStartDateOr')
          }
          actions={
            filtersActive ? (
              <button
                type="button"
                onClick={onClearFilters}
                className="inline-flex min-h-10 items-center rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700"
              >
                {t('boardCalendar.clearFilters')}
              </button>
            ) : undefined
          }
        />
      ) : (
        /* Responsive Gantt Timeline Grid */
        <div
          ref={gridRef}
          data-testid="timeline-grid"
          aria-label={t('boardTimeline.taskScheduleByDay')}
          role="region"
          tabIndex={0}
          className="devflow-scroll overflow-x-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]"
        >
          <div className={zoom === 'month' ? 'min-w-[1040px]' : 'min-w-[640px] md:min-w-[820px]'}>
            {/* Day Header Row */}
            <div className="grid grid-cols-[140px_minmax(0,1fr)] sm:grid-cols-[220px_minmax(0,1fr)] lg:grid-cols-[260px_minmax(0,1fr)] border-b border-slate-200/90 bg-slate-50/90">
              <div className="sticky left-0 z-30 flex items-center border-r border-slate-200 bg-slate-50 px-2 py-2.5 text-xs font-bold text-slate-600 sm:px-3.5">
                {t('boardTimeline.tasks2', { count: visibleTasks.length })}
              </div>
              <div
                className="grid border-l border-slate-200/80"
                style={{ gridTemplateColumns: `repeat(${totalDays}, minmax(0, 1fr))` }}
              >
                {timelineWindow.days.map((day) => {
                  const isToday = isSameLocalDay(day, now);
                  const isWeekend = day.getDay() === 0 || day.getDay() === 6;
                  return (
                    <div
                      key={formatIsoDate(day)}
                      aria-current={isToday ? 'date' : undefined}
                      className={clsx(
                        'border-r border-slate-100 py-2 text-center text-[11px] last:border-r-0',
                        isToday
                          ? 'rounded-t-md bg-indigo-600 font-extrabold text-white'
                          : isWeekend
                            ? 'bg-slate-100/70 font-medium text-slate-600'
                            : 'font-semibold text-slate-600',
                      )}
                    >
                      <span className="tabular-nums block leading-none">{day.getDate()}</span>
                      {zoom === 'week' && (
                        <span className="mt-0.5 block text-[10px] font-medium">
                          {formatShortDayMonth(day)}
                        </span>
                      )}
                    </div>
                  );
                })}
              </div>
            </div>

            {/* Task Rows */}
            <div className="divide-y divide-slate-100">
              {visibleTasks.map((task) => {
                const span = taskDaySpan(task);
                if (!span) return null;
                const rawStartOffset = diffCalendarDays(timelineWindow.start, span.startDay);
                const rawEndOffset = diffCalendarDays(timelineWindow.start, span.endDay);
                const clampedStart = Math.max(0, rawStartOffset);
                const clampedEnd = Math.min(totalDays - 1, rawEndOffset);
                const spanCols = Math.max(1, clampedEnd - clampedStart + 1);
                const leftPct = (clampedStart / totalDays) * 100;
                const widthPct = (spanCols / totalDays) * 100;
                const continuesLeft = rawStartOffset < 0;
                const continuesRight = rawEndOffset >= totalDays;
                const overdue = isScheduleTaskOverdue(task, now);
                const assigneeIds = resolveTaskAssigneeIds(task);
                const blockerKeys = task.blockedByTaskIds
                  .map((id) => tasksById.get(id)?.taskKey)
                  .filter((key): key is string => Boolean(key));
                const remainingBlockers = Math.max(0, task.blockedByCount - blockerKeys.length);
                const blockerTooltip = blockerKeys.length > 0
                  ? remainingBlockers > 0
                    ? t('boardTimeline.blockedByMoreTasks', { value: blockerKeys.join(', '), remainingBlockers })
                    : t('boardTimeline.blockedBy', { value: blockerKeys.join(', ') })
                  : t('boardTimeline.blockedByUnfinishedTasks', { blockedByCount: task.blockedByCount });

                return (
                  <div
                    key={task.id}
                    data-testid={`timeline-row-${task.id}`}
                    className="grid grid-cols-[140px_minmax(0,1fr)] sm:grid-cols-[220px_minmax(0,1fr)] lg:grid-cols-[260px_minmax(0,1fr)] items-center transition hover:bg-slate-50/70"
                  >
                    {/* Task Meta Column */}
                    <div className="sticky left-0 z-30 flex min-w-0 self-stretch items-center justify-between gap-1 border-r border-slate-200 bg-white px-2 py-2.5 sm:gap-2 sm:px-3.5">
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5">
                          {task.taskKey && (
                            <span className="font-mono-code shrink-0 text-[11px] font-semibold text-indigo-700">
                              {task.taskKey}
                            </span>
                          )}
                          <span className="truncate text-[11px] font-medium text-slate-500">
                            {task.columnName}
                          </span>
                          {task.blocked && (
                            <span
                              title={blockerTooltip}
                              data-testid="timeline-blocked-badge"
                              className="inline-flex shrink-0 items-center gap-0.5 rounded bg-rose-100 px-1 py-0.5 text-[10px] font-bold text-rose-700"
                            >
                              <BanIcon className="size-2.5" />
                              <span>{task.blockedByCount}</span>
                            </span>
                          )}
                        </div>
                        <button
                          type="button"
                          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                          className="mt-0.5 block w-full line-clamp-2 wrap-anywhere text-left text-xs sm:line-clamp-1 font-semibold text-slate-900 hover:text-indigo-700 focus:outline-none focus-visible:underline"
                          title={task.title}
                        >
                          {task.title}
                        </button>
                      </div>

                      <div className="flex shrink-0 items-center gap-1">
                        <AssigneeAvatarStack
                          assigneeIds={assigneeIds}
                          membersById={membersById}
                          compact
                          hideEmpty
                        />
                        {canEdit && !boardArchived && (
                          <button
                            type="button"
                            data-testid={`timeline-edit-schedule-${task.id}`}
                            aria-label={t('boardTimeline.reschedule', { value: task.taskKey ?? task.title })}
                            title={t('boardTimeline.editStartDueDate')}
                            disabled={savingSchedule}
                            onClick={(event) => openEditor(task, event.currentTarget)}
                            className="grid size-8 shrink-0 place-items-center rounded-lg text-slate-600 transition hover:bg-indigo-50 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-40"
                          >
                            <EditPencilIcon className="size-3.5" />
                          </button>
                        )}
                      </div>
                    </div>

                    {/* Gantt Bar Track */}
                    <div className="relative h-12 border-l border-slate-200/80">
                      {/* Background day column grid lines */}
                      <div
                        className="pointer-events-none absolute inset-0 grid"
                        style={{ gridTemplateColumns: `repeat(${totalDays}, minmax(0, 1fr))` }}
                        aria-hidden="true"
                      >
                        {timelineWindow.days.map((day) => {
                          const isWeekend = day.getDay() === 0 || day.getDay() === 6;
                          return (
                            <div
                              key={formatIsoDate(day)}
                              className={clsx(
                                'border-r border-slate-100 last:border-r-0',
                                isWeekend && 'bg-slate-50/70',
                              )}
                            />
                          );
                        })}
                      </div>

                      {/* Vertical Today Marker */}
                      {todayIndex >= 0 && (
                        <div
                          aria-hidden="true"
                          className="pointer-events-none absolute inset-y-0 z-10 w-0.5 bg-indigo-500/75"
                          style={{ left: `${((todayIndex + 0.5) / totalDays) * 100}%` }}
                        />
                      )}

                      {/* Positioned Task Bar */}
                      <button
                        type="button"
                        data-testid={`timeline-bar-${task.id}`}
                        onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                        style={{
                          left: `${leftPct}%`,
                          width: `${widthPct}%`,
                        }}
                        title={`${task.taskKey ? `${task.taskKey} · ` : ''}${task.title} (${formatShortDayMonth(span.startDay)} → ${formatShortDayMonth(span.endDay)})${overdue ? t('boardCalendar.overdue') : ''}${task.blocked ? ` · ${blockerTooltip}` : ''}`}
                        className={clsx(
                          'absolute top-2 z-20 flex h-8 min-w-[26px] items-center gap-1.5 overflow-hidden border px-2 text-left text-[11px] font-semibold shadow-2xs transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                          continuesLeft ? 'rounded-l-none [border-left-style:dashed]' : 'rounded-l-lg',
                          continuesRight ? 'rounded-r-none [border-right-style:dashed]' : 'rounded-r-lg',
                          overdue
                            ? 'border-rose-400 bg-rose-100/95 text-rose-950 hover:bg-rose-200/80'
                            : BAR_TONE_BY_STATUS[task.statusCategory] ?? BAR_TONE_BY_STATUS.TODO,
                        )}
                      >
                        {span.isMilestone && (
                          <span className="size-1.5 shrink-0 rotate-45 bg-current" aria-hidden="true" />
                        )}
                        {overdue && (
                          <span
                            data-testid="timeline-overdue-dot"
                            className="size-1.5 shrink-0 rounded-full bg-rose-600"
                            aria-hidden="true"
                          />
                        )}
                        <span className="truncate">
                          {task.taskKey ? `${task.taskKey} ` : ''}{task.title}
                        </span>
                      </button>
                    </div>
                  </div>
                );
              })}
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
