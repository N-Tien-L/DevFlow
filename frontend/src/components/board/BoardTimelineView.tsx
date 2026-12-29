import { useCallback, useEffect, useId, useLayoutEffect, useMemo, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import clsx from 'clsx';
import { getBoardSchedule, getTaskDetail, patchTaskSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { activeFilterCount, addLocalDays, startOfLocalDay, type BoardFilterState } from '../../board/boardFilters';
import { boardCrudErrorMessage, resolveTaskAssigneeIds, validateScheduleRange } from '../../board/boardValidation';
import { UndatedTasksSection } from './UndatedTasksSection';
import {
  diffCalendarDays,
  formatIsoDate,
  getTimelineMonths,
  isScheduleTaskOverdue,
  matchesScheduleFilters,
  taskDaySpan,
  timelineOffset,
  toDateTimeLocalInput,
} from '../../board/scheduleDateUtils';
import { useCountdown } from '../../hooks/useCountdown';
import {
  ApiError,
  type BoardScheduleResponse,
  type BoardScheduleTaskItem,
  type ColumnStatusCategory,
  type TaskDetail,
  type TaskListItem,
  type WorkspaceMember,
} from '../../types/board';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  BanIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  GanttChartIcon,
  RefreshIcon,
  XIcon,
} from '../common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';

export interface BoardTimelineViewProps {
  boardId: string;
  boardArchived: boolean;
  canEdit: boolean;
  filters: BoardFilterState;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  /** Tasks of the board without a due date, after the filters. */
  undatedTasks?: readonly TaskListItem[];
  /** Some columns still have tasks that the page did not load. */
  tasksIncomplete?: boolean;
  refreshVersion: number;
  now: Date;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
  onScheduleUpdated?(task: TaskDetail): void;
  onClearFilters(): void;
  initialAnchorDate?: Date;
}

const STATUS_TONE: Record<ColumnStatusCategory, string> = {
  TODO: 'var(--df-ink-secondary)',
  IN_PROGRESS: 'var(--df-brand)',
  IN_REVIEW: 'var(--color-amber-700)',
  DONE: 'var(--color-emerald-700)',
};
/** Width of a month at 100%, as in the prototype. */
const MONTH_WIDTH = 150;
const ZOOMS = [150, 250, 400, 900];
/** From here on a day is wide enough for its number. */
const DAY_ZOOM = 900;
const SIDEBAR_WIDTH = 144;
const HEADER_HEIGHT = 60;
const ROW_HEIGHT = 36;

type EditableTask = Pick<BoardScheduleTaskItem, 'id' | 'taskKey' | 'title' | 'startDate' | 'dueDate' | 'version'>;

interface EditingScheduleState {
  task: EditableTask;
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
  undatedTasks = [],
  tasksIncomplete = false,
  refreshVersion,
  now,
  onOpenTask,
  onScheduleUpdated,
  onClearFilters,
  initialAnchorDate,
}: BoardTimelineViewProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [zoom, setZoom] = useState(() => (window.matchMedia?.('(max-width: 639px)').matches ? 150 : 250));
  // Where the chart stands. A new object scrolls there again, also when the day is the same.
  const [focus, setFocus] = useState<{ day: Date; taskId?: string }>(() => ({ day: startOfLocalDay(initialAnchorDate ?? now) }));
  const [anchorMonth, setAnchorMonth] = useState(() => new Date(focus.day.getFullYear(), focus.day.getMonth(), 1));
  const [sidebarVisible, setSidebarVisible] = useState(true);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [openingUndated, setOpeningUndated] = useState(false);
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

  const timelineWindow = useMemo(() => getTimelineMonths(anchorMonth), [anchorMonth]);
  // Pad API query by +/- 1 day so local-vs-UTC timezone offsets never clip boundary tasks.
  const queryFrom = useMemo(() => formatIsoDate(addLocalDays(timelineWindow.start, -1)), [timelineWindow.start]);
  const queryTo = useMemo(() => formatIsoDate(addLocalDays(timelineWindow.end, 1)), [timelineWindow.end]);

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
    const columnOrder = new Map((schedule?.columns ?? []).map((column, index) => [column.columnId, index]));
    return rawTasks.filter((task) => {
      if (!matchesScheduleFilters(task, filters, now)) return false;
      const span = taskDaySpan(task);
      if (!span) return false;
      return diffCalendarDays(windowStart, span.endDay) >= 0
        && diffCalendarDays(span.startDay, windowEnd) >= 0;
    }).sort((left, right) => (columnOrder.get(left.columnId) ?? 0) - (columnOrder.get(right.columnId) ?? 0) || left.position - right.position);
  }, [filters, now, schedule?.columns, schedule?.tasks, timelineWindow.end, timelineWindow.start]);

  const tasksById = useMemo(
    () => new Map((schedule?.tasks ?? []).map((task) => [task.id, task])),
    [schedule?.tasks],
  );

  // Keeps what the user typed and takes the rest from the current task.
  const adoptTask = useCallback((refreshed: EditableTask) => {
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
  }, []);

  // Reconcile the open editor whenever the board schedule refreshes (e.g., STOMP or 412 recovery).
  const editedTaskIdRef = useRef<string | undefined>(undefined);
  editedTaskIdRef.current = editing?.task.id;
  useEffect(() => {
    const taskId = editedTaskIdRef.current;
    if (!taskId || !schedule || savingSchedule) return undefined;
    const refreshed = schedule.tasks.find((item) => item.id === taskId);
    if (refreshed) {
      adoptTask(refreshed);
      return undefined;
    }
    // Without dates, or outside the months on screen, the task is not part of the schedule.
    const controller = new AbortController();
    const close = () => {
      setEditing((current) => (current?.task.id === taskId ? null : current));
      setEditorError(null);
      setEditorNotice(t('boardTimeline.theTaskBeingRescheduledIs'));
    };
    void getTaskDetail(request, taskId, controller.signal)
      .then((task) => {
        if (controller.signal.aborted) return;
        if (task.archived || task.boardId !== boardId) close();
        else adoptTask({ ...task, startDate: task.startDate ?? null });
      })
      .catch((reason: unknown) => {
        // Anything but "not found" keeps the draft. Saving still checks the version.
        if (!controller.signal.aborted && reason instanceof ApiError && reason.status === 404) close();
      });
    return () => controller.abort();
  }, [adoptTask, boardId, request, savingSchedule, schedule, t]);

  const editTriggerRef = useRef<HTMLButtonElement | null>(null);
  const skipEditorFocus = useRef(false);
  const editStartRef = useRef<HTMLInputElement>(null);
  const editDueRef = useRef<HTMLInputElement>(null);
  const editDueFirst = useRef(false);
  const editDirty = Boolean(editing && (editing.startLocal !== editing.originalStartLocal || editing.dueLocal !== editing.originalDueLocal));
  const editingName = editing?.task.taskKey ?? editing?.task.title ?? '';
  const editingTaskId = editing?.task.id;
  useEffect(() => {
    if (editingTaskId) {
      if (!skipEditorFocus.current) (editDueFirst.current ? editDueRef : editStartRef).current?.focus();
    } else if (editTriggerRef.current) {
      editTriggerRef.current.focus();
      editTriggerRef.current = null;
    }
  }, [editingTaskId]);
  const openEditor = useCallback((task: EditableTask, trigger: HTMLButtonElement | null, dueFirst = false) => {
    if (!canEdit || boardArchived || savingScheduleRef.current) return;
    if (editingTaskId === task.id) {
      if (trigger) (dueFirst ? editDueRef : editStartRef).current?.focus();
      return;
    }
    if (editDirty) {
      setEditorError(t('boardTimeline.finishEditFirst', { value: editingName }));
      editStartRef.current?.focus();
      return;
    }
    // Choosing in the select keeps the focus there.
    skipEditorFocus.current = !trigger;
    editDueFirst.current = dueFirst;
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
  }, [boardArchived, canEdit, editDirty, editingName, editingTaskId, t]);

  const closeEditor = useCallback(() => {
    if (savingScheduleRef.current) return;
    setEditing(null);
    setSelectedId(null);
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

  /** Selects the task, scrolls to its bar and offers its dates below the chart. */
  const chooseTask = (task: BoardScheduleTaskItem, trigger: HTMLButtonElement | null) => {
    if (editDirty && editing?.task.id !== task.id) {
      openEditor(task, trigger);
      return;
    }
    const span = taskDaySpan(task);
    setSelectedId(task.id);
    if (span) setFocus({ day: span.startDay, taskId: task.id });
    openEditor(task, trigger);
  };

  const undatedControllerRef = useRef<AbortController | null>(null);
  useEffect(() => () => undatedControllerRef.current?.abort(), []);
  const setDueFor = async (task: TaskListItem, trigger: HTMLButtonElement) => {
    // The list of the board has no version, and a save needs the current one.
    const known = tasksById.get(task.id);
    if (known || editDirty || editing?.task.id === task.id) {
      setSelectedId(editDirty ? editing?.task.id ?? null : task.id);
      openEditor(known ?? { ...task, startDate: task.startDate ?? null, version: 0 }, trigger, true);
      return;
    }
    undatedControllerRef.current?.abort();
    const controller = new AbortController();
    undatedControllerRef.current = controller;
    setOpeningUndated(true);
    setEditorNotice(null);
    try {
      const detail = await getTaskDetail(request, task.id, controller.signal);
      if (controller.signal.aborted) return;
      setSelectedId(task.id);
      openEditor({ ...detail, startDate: detail.startDate ?? null }, trigger, true);
    } catch (reason) {
      if (!controller.signal.aborted) setEditorNotice(boardCrudErrorMessage(reason, t('boardTimeline.couldNotUpdateTheTask'), t));
    } finally {
      if (!controller.signal.aborted) setOpeningUndated(false);
    }
  };

  const gridRef = useRef<HTMLDivElement>(null);
  const sidebarId = useId();
  const jumpId = useId();
  const zoomId = useId();
  const editable = canEdit && !boardArchived;
  const monthWidth = (MONTH_WIDTH * zoom) / 100;
  const chartWidth = monthWidth * timelineWindow.months.length;
  const chartReady = visibleTasks.length > 0;
  const locale = t('board.numberLocale');
  const formatDay = (day: Date) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(day);
  const showDays = zoom >= DAY_ZOOM;
  const years = [...new Set(timelineWindow.months.map((month) => month.getFullYear()))];
  const todayVisible = now >= timelineWindow.start && diffCalendarDays(now, timelineWindow.end) >= 0;
  const selected = visibleTasks.find((task) => task.id === selectedId);
  const spans = visibleTasks.flatMap((task) => taskDaySpan(task) ?? []);
  const periodStart = spans.reduce((first, span) => (span.startDay < first ? span.startDay : first), spans[0]?.startDay ?? timelineWindow.start);
  const periodEnd = spans.reduce((last, span) => (span.endDay > last ? span.endDay : last), spans[0]?.endDay ?? timelineWindow.end);

  const focusRow = focus.taskId ? visibleTasks.findIndex((task) => task.id === focus.taskId) : -1;
  const focusRowRef = useRef(focusRow);
  focusRowRef.current = focusRow;
  useLayoutEffect(() => {
    const scroller = gridRef.current;
    if (!scroller || !chartReady) return;
    scroller.scrollLeft = Math.max(0, timelineOffset(focus.day, timelineWindow.start, monthWidth) - 70);
    const row = focusRowRef.current;
    if (row < 0) return;
    const top = row * ROW_HEIGHT;
    const room = scroller.clientHeight - HEADER_HEIGHT - ROW_HEIGHT;
    if (top < scroller.scrollTop) scroller.scrollTop = top;
    else if (top > scroller.scrollTop + room) scroller.scrollTop = top - room;
  }, [chartReady, focus, monthWidth, timelineWindow.start]);

  /** Loads other months only when the day is outside the ones on screen. */
  const goTo = (day: Date) => {
    if (day < timelineWindow.start || day > timelineWindow.end) setAnchorMonth(new Date(day.getFullYear(), day.getMonth(), 1));
    setFocus({ day });
  };
  const stepMonth = (direction: -1 | 1) => {
    const scrolled = Math.round(((gridRef.current?.scrollLeft ?? 0) + 70) / monthWidth);
    const base = chartReady && gridRef.current?.clientWidth ? timelineWindow.months[Math.min(scrolled, timelineWindow.months.length - 1)] : focus.day;
    goTo(new Date(base.getFullYear(), base.getMonth() + direction, 1));
  };

  const describe = (task: BoardScheduleTaskItem) => {
    const people = resolveTaskAssigneeIds(task).map((id) => membersById.get(id)?.fullName).filter(Boolean).join(', ');
    const blockerKeys = task.blockedByTaskIds
      .map((id) => tasksById.get(id)?.taskKey)
      .filter((key): key is string => Boolean(key));
    const remainingBlockers = Math.max(0, task.blockedByCount - blockerKeys.length);
    const blockers = !task.blocked ? '' : blockerKeys.length > 0
      ? remainingBlockers > 0
        ? t('boardTimeline.blockedByMoreTasks', { value: blockerKeys.join(', '), remainingBlockers })
        : t('boardTimeline.blockedBy', { value: blockerKeys.join(', ') })
      : t('boardTimeline.blockedByUnfinishedTasks', { blockedByCount: task.blockedByCount });
    const dates = [task.startDate, task.dueDate].flatMap((iso) => (iso ? formatDay(new Date(iso)) : [])).join(' – ');
    const overdue = isScheduleTaskOverdue(task, now) ? t('boardCalendar.overdue') : '';
    return { blockers, details: [task.columnName, people, `${dates}${overdue}`, blockers].filter(Boolean).join(' · ') };
  };

  const columns = schedule?.columns ?? [];
  const displayError = loadWait.active
    ? t('boardCalendar.youAreDoingThatToo', { remaining: loadWait.remaining })
    : error;

  return (
    <section
      aria-label={t('boardTimeline.timelineGanttView')}
      data-testid="board-timeline-view"
      className="space-y-4"
    >
      {columns.length > 0 && (
        <ul data-testid="timeline-wip-summary" aria-label={t('boardTimeline.wipLimitSummaryByColumn')} className="flex flex-wrap gap-2 text-xs">
          {columns.map((col) => (
            <li
              key={col.columnId}
              role={col.wipExceeded ? 'status' : undefined}
              data-testid={col.wipExceeded ? 'timeline-wip-warning' : 'timeline-wip-pill'}
              title={col.wipExceeded
                ? t('boardTimeline.columnIsOverItsWip', { name: col.name, activeTaskCount: col.activeTaskCount, wipLimit: col.wipLimit })
                : t('boardTimeline.tasks', { name: col.name, count: col.activeTaskCount })}
              className={clsx('tabular-nums inline-flex items-center gap-1 rounded-full border px-2 py-0.5 font-medium',
                col.wipExceeded ? 'border-rose-300 bg-rose-50 text-rose-800' : 'border-[var(--df-border)]')}
            >
              {col.wipExceeded && <AlertTriangleIcon className="size-3 shrink-0" />}
              {col.name} {col.wipLimit !== null ? `${col.activeTaskCount}/${col.wipLimit}` : col.activeTaskCount}
              {col.wipExceeded && <span className="sr-only">{t('boardTimeline.columnIsOverItsWip', { name: col.name, activeTaskCount: col.activeTaskCount, wipLimit: col.wipLimit })}</span>}
            </li>
          ))}
        </ul>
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

      <div className="min-w-0 space-y-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-2">
        <div className="flex min-h-5 flex-wrap items-center gap-2 text-sm text-[var(--df-ink-secondary)]">
          <p data-testid="timeline-period-heading">{formatDay(periodStart)} – {formatDay(periodEnd)}</p>
          {loading && schedule && (
            <span className="inline-flex items-center gap-1.5 text-xs" role="status">
              <LoadingSpinner className="size-3.5" />{t('boardCalendar.updating')}
            </span>
          )}
        </div>
        <div className="flex min-w-0 flex-wrap items-end gap-2">
          <div className="flex w-full min-w-0 flex-col gap-1 text-xs sm:max-w-64">
            <label htmlFor={jumpId}>{t('boardTimeline.jumpLabel')}</label>
            <select
              id={jumpId}
              data-testid="timeline-jump"
              value={selected?.id ?? ''}
              disabled={visibleTasks.length === 0 || savingSchedule}
              onChange={(event) => {
                const task = visibleTasks.find((item) => item.id === event.target.value);
                if (task) chooseTask(task, null);
              }}
              className={SELECT}
            >
              <option value="" disabled>{t('boardTimeline.chooseTask')}</option>
              {visibleTasks.map((task) => (
                <option key={task.id} value={task.id}>{task.taskKey ? `${task.taskKey} · ` : ''}{task.title}</option>
              ))}
            </select>
          </div>
          <div className="flex flex-col gap-1 text-xs">
            <label htmlFor={zoomId}>{t('boardTimeline.zoom')}</label>
            <select id={zoomId} data-testid="timeline-zoom" value={zoom} onChange={(event) => setZoom(Number(event.target.value))} className={SELECT}>
              {ZOOMS.map((value) => <option key={value} value={value}>{value}%</option>)}
            </select>
          </div>
          <div className="flex flex-wrap gap-2">
            <button type="button" aria-expanded={sidebarVisible} aria-controls={sidebarVisible ? sidebarId : undefined}
              onClick={() => setSidebarVisible((shown) => !shown)} className={clsx('df-tool', CHART_TOOL, 'aria-expanded:bg-[var(--df-surface-subtle)]! aria-expanded:text-[var(--df-ink)]!')}>
              {t(sidebarVisible ? 'boardTimeline.hideTasks' : 'boardTimeline.showTasks')}
            </button>
            <button type="button" data-testid="timeline-today" onClick={() => goTo(startOfLocalDay(now))} className={clsx('df-tool', CHART_TOOL)}>
              {t('board.filters.dueToday')}
            </button>
            <div role="group" aria-label={t('boardTimeline.timePeriodNavigation')} className="flex gap-1">
              <button type="button" data-testid="timeline-prev" aria-label={t('boardCalendar.previousPeriod')} title={t('boardCalendar.previousPeriod')} onClick={() => stepMonth(-1)} className={clsx('df-tool', CHART_TOOL)}>
                <ChevronLeftIcon className="size-4" />
              </button>
              <button type="button" data-testid="timeline-next" aria-label={t('boardCalendar.nextPeriod')} title={t('boardCalendar.nextPeriod')} onClick={() => stepMonth(1)} className={clsx('df-tool', CHART_TOOL)}>
                <ChevronRightIcon className="size-4" />
              </button>
            </div>
          </div>
        </div>

        {loading && !schedule ? (
          <div aria-busy="true" aria-label={t('boardTimeline.loadingTaskTimeline')} className="space-y-3 p-2">
            <div className="flex items-center gap-2 text-sm text-[var(--df-ink-secondary)]"><LoadingSpinner className="size-4" />{t('boardTimeline.loadingTimelineData')}</div>
            {[0, 1, 2, 3].map((row) => (
              <div key={row} className="h-7 animate-pulse rounded-md bg-[var(--df-surface-subtle)] motion-reduce:animate-none" aria-hidden="true" />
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
          <div
            ref={gridRef}
            data-testid="timeline-grid"
            role="region"
            aria-label={t('boardTimeline.taskScheduleByDay')}
            tabIndex={0}
            className="devflow-scroll relative max-h-[326px] overflow-auto rounded-sm bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]"
          >
            <div className="flex w-max">
              {sidebarVisible && (
                <div id={sidebarId} className="sticky left-0 z-30 shrink-0 border-r border-[var(--df-border)] bg-[var(--df-canvas)]" style={{ width: SIDEBAR_WIDTH }}>
                  <div className="sticky top-0 z-10 flex items-end border-b border-[var(--df-border)] bg-[var(--df-surface)] px-2 py-1 text-xs font-medium text-[var(--df-ink-secondary)]" style={{ height: HEADER_HEIGHT }}>
                    {t('boardTimeline.tasksHead')}
                  </div>
                  <ul>
                    {visibleTasks.map((task) => {
                      const { blockers } = describe(task);
                      const name = `${task.taskKey ? `${task.taskKey} · ` : ''}${task.title}`;
                      return (
                        <li key={task.id} data-testid={`timeline-row-${task.id}`}>
                          <button
                            type="button"
                            data-testid={`timeline-edit-schedule-${task.id}`}
                            aria-pressed={selectedId === task.id}
                            title={blockers ? `${name} · ${blockers}` : name}
                            disabled={savingSchedule}
                            onClick={(event) => chooseTask(task, event.currentTarget)}
                            style={{ height: ROW_HEIGHT }}
                            className={clsx('flex w-full items-center gap-2 px-2 text-left text-xs hover:bg-[var(--df-tint)] focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--df-brand)]',
                              selectedId === task.id && 'bg-[var(--df-tint)] font-semibold')}
                          >
                            <span aria-hidden="true" className="size-2 shrink-0 rounded-full" style={{ backgroundColor: STATUS_TONE[task.statusCategory] }} />
                            <span className="min-w-0 flex-1 truncate">{name}</span>
                            {task.blocked && (
                              <span title={blockers} data-testid="timeline-blocked-badge" className="tabular-nums inline-flex shrink-0 items-center gap-0.5 text-[10px] text-rose-700">
                                <BanIcon className="size-3" />{task.blockedByCount}
                              </span>
                            )}
                          </button>
                        </li>
                      );
                    })}
                  </ul>
                </div>
              )}

              <div className="relative overflow-clip" style={{ width: chartWidth }}>
                {timelineWindow.months.map((month, index) => (
                  <div key={formatIsoDate(month)} aria-hidden="true" className="absolute inset-y-0 border-r border-[var(--df-border)]" style={{ left: index * monthWidth, width: monthWidth }} />
                ))}
                <div aria-hidden="true" className="sticky top-0 z-20 border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)] text-xs" style={{ height: HEADER_HEIGHT }}>
                  <div className="flex">
                    {years.map((year) => (
                      <div key={year} style={{ width: timelineWindow.months.filter((month) => month.getFullYear() === year).length * monthWidth }}>
                        <span className="tabular-nums sticky inline-block px-3 py-2 text-[var(--df-ink-secondary)]" style={{ left: sidebarVisible ? SIDEBAR_WIDTH : 0 }}>{year}</span>
                      </div>
                    ))}
                  </div>
                  <div className={clsx('absolute inset-x-0 flex text-center', showDays ? 'top-2' : 'bottom-0')}>
                    {timelineWindow.months.map((month) => (
                      <div key={formatIsoDate(month)} className="shrink-0 py-1" style={{ width: monthWidth }}>
                        <span className={clsx(showDays && 'sticky inline-block px-14')} style={showDays ? { left: sidebarVisible ? SIDEBAR_WIDTH : 0 } : undefined}>
                          {new Intl.DateTimeFormat(locale, { month: 'long' }).format(month).replace(/^./u, (letter) => letter.toLocaleUpperCase(locale))}
                        </span>
                      </div>
                    ))}
                  </div>
                  {showDays && (
                    <div className="absolute inset-x-0 bottom-0 flex">
                      {timelineWindow.months.flatMap((month) => {
                        const count = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
                        return Array.from({ length: count }, (_, index) => {
                          const weekday = new Date(month.getFullYear(), month.getMonth(), index + 1).getDay();
                          return (
                            <span key={`${formatIsoDate(month)}-${index}`} data-day={index + 1}
                              className={clsx('tabular-nums shrink-0 pb-1 text-center', (weekday === 0 || weekday === 6) && 'text-[var(--df-ink-muted)]')}
                              style={{ width: monthWidth / count }}>{index + 1}</span>
                          );
                        });
                      })}
                    </div>
                  )}
                </div>

                <ul>
                  {visibleTasks.map((task) => {
                    const span = taskDaySpan(task);
                    const { details } = describe(task);
                    const name = `${task.taskKey ? `${task.taskKey} · ` : ''}${task.title}`;
                    // A bar would invent a deadline, so an open-ended task keeps an empty row.
                    if (!span || !task.dueDate) return <li key={task.id} style={{ height: ROW_HEIGHT }} />;
                    const left = Math.max(0, timelineOffset(span.startDay, timelineWindow.start, monthWidth));
                    const right = Math.min(chartWidth, timelineOffset(addLocalDays(span.endDay, 1), timelineWindow.start, monthWidth));
                    const overdue = isScheduleTaskOverdue(task, now);
                    return (
                      <li key={task.id} className="relative" style={{ height: ROW_HEIGHT }}>
                        <button
                          type="button"
                          data-testid={`timeline-bar-${task.id}`}
                          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                          title={`${name} · ${details}`}
                          aria-label={`${name} · ${details}`}
                          style={{ left, width: Math.max(24, right - left), borderLeftColor: STATUS_TONE[task.statusCategory] }}
                          className={clsx('absolute inset-y-1 flex min-w-0 items-center gap-1 overflow-visible rounded-md border border-l-4 border-[var(--df-border)] bg-[var(--df-surface)] px-1 text-xs hover:bg-[var(--df-tint)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]',
                            selectedId === task.id && 'ring-2 ring-[var(--df-brand)]')}
                        >
                          <span className="font-mono-code whitespace-nowrap rounded bg-[var(--df-surface)] px-1">{task.taskKey ?? task.title}</span>
                          {overdue && <span data-testid="timeline-overdue-dot" aria-hidden="true" className="size-1.5 shrink-0 rounded-full bg-rose-600" />}
                        </button>
                      </li>
                    );
                  })}
                </ul>

                {todayVisible && (
                  <div aria-hidden="true" className="pointer-events-none absolute inset-y-0 z-20 flex w-0 flex-col items-center"
                    style={{ left: timelineOffset(now, timelineWindow.start, monthWidth) }}>
                    <span className="sticky top-0 whitespace-nowrap rounded-b-md bg-[var(--df-surface)] px-6 py-1 text-xs">{t('board.filters.dueToday')}</span>
                    <span className="w-px flex-1 bg-[var(--df-brand)]" />
                  </div>
                )}
              </div>
            </div>
          </div>
        )}
        {selected && (
          <p className="text-sm text-[var(--df-ink-secondary)] wrap-anywhere">
            <button type="button" onClick={(event) => onOpenTask(selected.id, event.currentTarget)} aria-label={t('boardTimeline.openTask', { value: selected.taskKey ?? selected.title })}
              className="rounded-sm text-left underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
              {selected.taskKey ? `${selected.taskKey} · ` : ''}{selected.title}
            </button>
            {' · '}{describe(selected).details}
          </p>
        )}
      </div>

      {editing ? (
        <form
          onSubmit={(event) => void submitScheduleEdit(event)}
          onKeyDown={(event) => {
            if (event.key !== 'Escape' || event.defaultPrevented) return;
            event.preventDefault();
            closeEditor();
          }}
          noValidate
          data-testid="timeline-schedule-editor"
          aria-label={t('boardTimeline.editScheduleOfTask', { value: editingName })}
          className="flex flex-wrap items-end gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4"
        >
          <p className="w-full text-sm font-semibold wrap-anywhere">
            {t('boardTimeline.editDates')} · {editing.task.taskKey ? `${editing.task.taskKey} · ` : ''}{editing.task.title}
          </p>
          {([['start', 'startLocal', editStartRef, 'boardTimeline.start', 'boardTimeline.clearDate'], ['due', 'dueLocal', editDueRef, 'boardTimeline.due', 'boardTimeline.clearDueDate']] as const).map(([id, field, ref, label, clearLabel]) => (
            <div key={id} className="grid gap-1.5 max-sm:w-full">
              <span className="flex items-center justify-between gap-2 text-sm">
                <label htmlFor={`timeline-edit-${id}`}>{t(label)}</label>
                {editing[field] && !savingSchedule && editable && (
                  <button type="button" onClick={() => setEditing((current) => (current ? { ...current, [field]: '' } : current))}
                    className="rounded-sm text-xs text-[var(--df-ink-secondary)] underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                    {t(clearLabel)}
                  </button>
                )}
              </span>
              <input
                id={`timeline-edit-${id}`}
                ref={ref}
                type="datetime-local"
                disabled={savingSchedule || !editable}
                value={editing[field]}
                onChange={(event) => {
                  const { value } = event.target;
                  setEditing((current) => (current ? { ...current, [field]: value } : current));
                  setEditorError(null);
                }}
                className="df-field min-h-8 w-full pointer-coarse:min-h-11 disabled:opacity-50"
              />
            </div>
          ))}
          <button type="submit" disabled={savingSchedule || saveWait.active || !editable || !editDirty} className="df-tool df-tool-primary">
            {savingSchedule && <LoadingSpinner className="size-3.5" />}
            {saveWait.active ? t('boardTimeline.retryInS', { remaining: saveWait.remaining }) : t(savingSchedule ? 'boardTimeline.saving' : 'boardTimeline.save')}
          </button>
          <button type="button" onClick={closeEditor} disabled={savingSchedule} className="df-tool">{t('common.cancel')}</button>
          {editorError && <p role="alert" className="w-full text-sm text-rose-700">{editorError}</p>}
        </form>
      ) : editable && chartReady && (
        <p className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">{t('boardTimeline.pickTask')}</p>
      )}

      <UndatedTasksSection
        tasks={undatedTasks}
        filtersActive={filtersActive}
        incomplete={tasksIncomplete}
        busy={savingSchedule || openingUndated}
        onOpenTask={onOpenTask}
        onSetDue={editable ? (task, trigger) => void setDueFor(task, trigger) : undefined}
      />
    </section>
  );
}

const SELECT = 'min-h-9 min-w-0 max-w-full rounded-md border border-[var(--df-input)] bg-[var(--df-canvas)] px-2 text-sm focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 pointer-coarse:min-h-11';
const CHART_TOOL = 'min-h-8! text-sm! pointer-coarse:min-h-11!';
