import { useCallback, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { getBoardSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { activeFilterCount, addLocalDays, startOfLocalDay, type BoardFilterState } from '../../board/boardFilters';
import { boardCrudErrorMessage, resolveTaskAssigneeIds } from '../../board/boardValidation';
import { saveScheduleOverSeen } from '../../board/scheduleDraft';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { UndatedTasksSection } from './UndatedTasksSection';
import {
  formatIsoDate,
  formatPeriodHeading,
  formatShortDayMonth,
  getCalendarGrid,
  isSameLocalDay,
  isScheduleTaskOverdue,
  matchesScheduleFilters,
  shiftCalendarAnchor,
  type CalendarMode,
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
  CalendarIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  RefreshIcon,
  XIcon,
} from '../common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import { useStableT } from '../../utils/useStableT';

export interface BoardCalendarViewProps {
  boardId: string;
  filters: BoardFilterState;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  refreshVersion: number;
  now: Date;
  canEdit?: boolean;
  /** Tasks of the board without a due date, after the filters. */
  undatedTasks?: readonly TaskListItem[];
  /** Some columns still have tasks that the page did not load. */
  tasksIncomplete?: boolean;
  /** The search and the filters of the board. */
  tools?: ReactNode;
  onScheduleUpdated?(task: TaskDetail): void;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
  onClearFilters(): void;
  initialAnchorDate?: Date;
}

const CHIP_TONE_BY_STATUS: Record<ColumnStatusCategory, string> = {
  TODO: 'border-slate-200 bg-slate-100 text-slate-800 hover:bg-slate-200/80',
  IN_PROGRESS: 'border-sky-200 bg-sky-50 text-sky-900 hover:bg-sky-100',
  IN_REVIEW: 'border-violet-200 bg-violet-50 text-violet-900 hover:bg-violet-100',
  DONE: 'border-emerald-200 bg-emerald-50 text-emerald-900 hover:bg-emerald-100',
};

const STATUS_TEXT: Record<ColumnStatusCategory, string> = {
  TODO: 'text-[var(--df-ink-secondary)]',
  IN_PROGRESS: 'text-[var(--df-brand)]',
  IN_REVIEW: 'text-amber-800',
  DONE: 'text-emerald-800',
};

const MAX_WEEK_CHIPS = 6;
/** How far the next deadlines look past the days on screen. */
const LOOK_AHEAD_DAYS = 92;
const DAY_STEP: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 };

export function BoardCalendarView({
  boardId,
  filters,
  membersById,
  refreshVersion,
  now,
  canEdit = false,
  undatedTasks = [],
  tasksIncomplete = false,
  tools,
  onScheduleUpdated,
  onOpenTask,
  onClearFilters,
  initialAnchorDate,
}: BoardCalendarViewProps) {
  const t = useStableT();
  const { t: renderT } = useI18n();
  const { request } = useAuth();
  const [calendarMode, setCalendarMode] = useState<CalendarMode>('month');
  const [anchorDate, setAnchorDate] = useState<Date>(() => startOfLocalDay(initialAnchorDate ?? now));
  const [schedule, setSchedule] = useState<BoardScheduleResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [reloadNonce, setReloadNonce] = useState(0);
  const [overflowDayKey, setOverflowDayKey] = useState<string | null>(null);

  const selectedHeadingId = useId();

  const loadWait = useCountdown();
  const startLoadWait = loadWait.start;
  const fetchSequenceRef = useRef(0);
  const activeBoardIdRef = useRef(boardId);
  activeBoardIdRef.current = boardId;
  const overflowTriggerRef = useRef<HTMLButtonElement | null>(null);
  const overflowPopoverRef = useRef<HTMLDivElement | null>(null);

  const grid = useMemo(() => getCalendarGrid(anchorDate, calendarMode), [anchorDate, calendarMode]);
  const queryFrom = useMemo(() => formatIsoDate(addLocalDays(grid.start, -1)), [grid.start]);
  const horizon = useMemo(() => addLocalDays(grid.end, LOOK_AHEAD_DAYS), [grid.end]);
  const queryTo = useMemo(() => formatIsoDate(addLocalDays(horizon, 1)), [horizon]);
  const periodHeading = useMemo(
    () => formatPeriodHeading(grid.start, grid.end, calendarMode === 'month', anchorDate, renderT),
    [anchorDate, calendarMode, grid.end, grid.start, renderT],
  );

  useEffect(() => {
    setOverflowDayKey(null);
  }, [anchorDate, calendarMode, boardId]);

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
        setError(boardCrudErrorMessage(reason, t('boardCalendar.couldNotLoadCalendarTasks'), t));
      })
      .finally(() => {
        if (!controller.signal.aborted && sequence === fetchSequenceRef.current && activeBoardIdRef.current === requestedBoardId) {
          setLoading(false);
        }
      });
    return () => controller.abort();
  }, [boardId, queryFrom, queryTo, refreshVersion, reloadNonce, request, startLoadWait, t]);

  const filtersActive = activeFilterCount(filters) > 0;
  const filteredTasks = useMemo(
    () => (schedule?.tasks ?? []).filter((task) => matchesScheduleFilters(task, filters, now)),
    [filters, now, schedule?.tasks],
  );

  // A day holds the tasks that are due then. How long a task runs is what the timeline shows.
  const tasksByDayKey = useMemo(() => {
    const map = new Map<string, BoardScheduleTaskItem[]>(grid.days.map((day) => [formatIsoDate(day), []]));
    for (const task of filteredTasks) {
      if (task.dueDate) map.get(formatIsoDate(new Date(task.dueDate)))?.push(task);
    }
    return map;
  }, [filteredTasks, grid.days]);

  const visibleTaskCountInGrid = useMemo(() => {
    const seen = new Set<string>();
    for (const list of tasksByDayKey.values()) {
      for (const item of list) seen.add(item.id);
    }
    return seen.size;
  }, [tasksByDayKey]);

  const locale = t('board.numberLocale');
  const selectedKey = formatIsoDate(anchorDate);
  const selectedTasks = tasksByDayKey.get(selectedKey) ?? [];
  const lastKey = formatIsoDate(horizon);
  const upcoming = useMemo(() => {
    const days = new Map<string, BoardScheduleTaskItem[]>();
    for (const task of filteredTasks) {
      if (!task.dueDate || task.statusCategory === 'DONE') continue;
      const key = formatIsoDate(new Date(task.dueDate));
      // A long task can reach past the horizon, where other deadlines were not loaded.
      if (key > selectedKey && key <= lastKey) days.set(key, [...(days.get(key) ?? []), task]);
    }
    return [...days].sort(([a], [b]) => a.localeCompare(b)).slice(0, 3);
  }, [filteredTasks, lastKey, selectedKey]);

  const monthId = useId();
  const yearId = useId();
  const chooseMonth = (year: number, month: number) => {
    const lastDay = new Date(year, month + 1, 0).getDate();
    setAnchorDate(new Date(year, month, Math.min(lastDay, anchorDate.getDate())));
  };
  const formatPeriodDay = (day: Date) => new Intl.DateTimeFormat(locale, { day: '2-digit', month: '2-digit', year: 'numeric' }).format(day);
  const monthName = new Intl.DateTimeFormat(locale, { month: 'long' });

  const [savingDue, setSavingDue] = useState(false);
  const [dueMessage, setDueMessage] = useState<{ tone: 'success' | 'error'; text: string } | null>(null);
  const savingDueRef = useRef<AbortController | null>(null);
  useEffect(() => () => savingDueRef.current?.abort(), [boardId]);
  const saveDue = async (task: TaskListItem, day: string) => {
    if (savingDue) return;
    // The task is on time until the day is over.
    const dueDate = new Date(`${day}T23:59`).toISOString();
    const controller = new AbortController();
    savingDueRef.current = controller;
    setSavingDue(true);
    setDueMessage(null);
    try {
      const result = await saveScheduleOverSeen(request, boardId, { id: task.id, dueDate: null }, { dueDate }, t, controller.signal);
      if (controller.signal.aborted) return;
      if (result.status === 'invalid') {
        setDueMessage({ tone: 'error', text: `${task.taskKey}: ${result.message}` });
        return;
      }
      if (result.status === 'saved') {
        setDueMessage({ tone: 'success', text: t('boardTimeline.updatedTheScheduleFor', { value: task.taskKey }) });
        onScheduleUpdated?.(result.task);
      } else {
        const value = result.status === 'changed' && result.task.dueDate
          ? new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(result.task.dueDate)) : '';
        setDueMessage({ tone: 'error', text: t(result.status === 'gone' ? 'scheduleEditor.gone' : 'scheduleEditor.notSaved', { task: task.taskKey, value }) });
        if (result.status === 'changed') onScheduleUpdated?.(result.task);
      }
      setReloadNonce((n) => n + 1);
    } catch (reason) {
      if (!controller.signal.aborted) setDueMessage({ tone: 'error', text: boardCrudErrorMessage(reason, t('boardTimeline.couldNotUpdateTheTask'), t) });
    } finally {
      if (!controller.signal.aborted) setSavingDue(false);
    }
  };

  const gridRef = useRef<HTMLDivElement | null>(null);
  const focusSelectedDay = useRef(false);
  const chooseDay = (day: Date) => {
    focusSelectedDay.current = true;
    setAnchorDate(startOfLocalDay(day));
  };
  useEffect(() => {
    if (!focusSelectedDay.current) return;
    focusSelectedDay.current = false;
    gridRef.current?.querySelector<HTMLElement>('[aria-pressed="true"]')?.focus();
  }, [selectedKey]);

  const overloadedColumns = (schedule?.columns ?? []).filter((col) => col.wipExceeded);
  const displayError = loadWait.active
    ? t('boardCalendar.youAreDoingThatToo', { remaining: loadWait.remaining })
    : error;

  const overflowTasks = overflowDayKey ? tasksByDayKey.get(overflowDayKey) ?? [] : [];
  const overflowDayDate = overflowDayKey
    ? grid.days.find((day) => formatIsoDate(day) === overflowDayKey) ?? null
    : null;
  const overflowOpen = Boolean(overflowDayKey && overflowDayDate && overflowTasks.length > 0);

  const closeOverflow = useCallback((restoreFocus: boolean) => {
    setOverflowDayKey(null);
    if (restoreFocus && overflowTriggerRef.current?.isConnected) {
      overflowTriggerRef.current.focus();
    }
  }, []);

  // Auto-close overflow popover if filters/STOMP remove all tasks for the selected day.
  useEffect(() => {
    if (overflowDayKey !== null && overflowTasks.length === 0) {
      closeOverflow(true);
    }
  }, [closeOverflow, overflowDayKey, overflowTasks.length]);

  // Focus popover on open and support Escape + outside-click dismissal while open.
  useEffect(() => {
    if (!overflowOpen) return;
    overflowPopoverRef.current?.focus();

    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault();
        closeOverflow(true);
      }
    };
    const handlePointerDown = (event: PointerEvent) => {
      const target = event.target as Node | null;
      if (!target) return;
      if (overflowPopoverRef.current?.contains(target)) return;
      if (overflowTriggerRef.current?.contains(target)) return;
      closeOverflow(true);
    };

    document.addEventListener('keydown', handleKeyDown);
    document.addEventListener('pointerdown', handlePointerDown);
    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      document.removeEventListener('pointerdown', handlePointerDown);
    };
  }, [closeOverflow, overflowOpen]);

  return (
    <section
      aria-label={t('boardCalendar.taskCalendarView')}
      data-testid="board-calendar-view"
      className="space-y-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-3">
          <div role="group" aria-label={t('boardCalendar.calendarMode')} className="inline-flex gap-1 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-1">
            {(['month', 'week'] as const).map((mode) => (
              <button key={mode} type="button" data-testid={`calendar-mode-${mode}`} aria-pressed={calendarMode === mode} onClick={() => setCalendarMode(mode)}
                className={clsx('min-h-7 rounded-md border px-2.5 text-[13px] font-medium focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11',
                  calendarMode === mode ? 'border-[var(--df-border)] bg-[var(--df-surface)]' : 'border-transparent hover:bg-[var(--df-surface)]')}>
                {t(mode === 'month' ? 'boardCalendar.month' : 'boardCalendar.week')}
              </button>
            ))}
          </div>
          {calendarMode === 'week' && (
            <div role="group" aria-label={t('boardCalendar.calendarPeriodNavigation')} className="flex items-center gap-1">
              <button type="button" data-testid="calendar-prev" aria-label={t('boardCalendar.previousPeriod')} onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, -1))} className="df-tool">
              <ChevronLeftIcon className="size-4" />
            </button>
              <button type="button" data-testid="calendar-today" onClick={() => setAnchorDate(startOfLocalDay(now))} className="df-tool">{t('board.filters.dueToday')}</button>
              <button type="button" data-testid="calendar-next" aria-label={t('boardCalendar.nextPeriod')} onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, 1))} className="df-tool">
              <ChevronRightIcon className="size-4" />
            </button>
            </div>
          )}
          <h2 data-testid="calendar-period-heading" className={calendarMode === 'month' ? 'sr-only' : 'text-sm font-semibold'}>{periodHeading}</h2>
          {loading && schedule && (
            <span className="inline-flex items-center gap-1.5 text-xs text-[var(--df-ink-secondary)]" role="status">
              <LoadingSpinner className="size-3.5" />{t('boardCalendar.updating')}
            </span>
          )}
        </div>
        {tools && <div className="flex min-w-0 items-center gap-2 max-sm:min-w-44 max-sm:flex-1">{tools}</div>}
      </div>

      {/* Column WIP Overload Notice */}
      {overloadedColumns.length > 0 && (
        <div
          role="status"
          data-testid="calendar-wip-warning"
          className="flex flex-wrap items-center gap-2 rounded-xl border border-rose-200 bg-rose-50/90 px-3.5 py-2 text-xs font-semibold text-rose-800"
        >
          <AlertTriangleIcon className="size-4 shrink-0 text-rose-600" />
          <span>{t('boardCalendar.wipLimitExceeded')}</span>
          {overloadedColumns.map((col) => (
            <span
              key={col.columnId}
              className="tabular-nums rounded-full bg-white px-2 py-0.5 text-[11px] font-bold text-rose-800 ring-1 ring-inset ring-rose-200"
            >
              {col.name} ({col.activeTaskCount}/{col.wipLimit})
            </span>
          ))}
        </div>
      )}

      {/* Error Banner */}
      {displayError && (
        <div
          role="alert"
          data-testid="calendar-error-banner"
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
          data-testid="calendar-truncated-banner"
          className="rounded-xl border border-amber-200 bg-amber-50 px-3.5 py-2 text-xs font-medium text-amber-900"
        >
          {t('boardCalendar.showingTheFirst2000')}
        </div>
      )}

      {/* Loading Skeleton */}
      {loading && !schedule ? (
        <div
          role="status"
          aria-label={t('boardCalendar.loadingTaskCalendar')}
          className="space-y-3 rounded-2xl border border-slate-200/90 bg-white p-5"
        >
          <div className="flex items-center gap-2 text-sm font-medium text-slate-600">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>{t('boardCalendar.loadingCalendarData')}</span>
          </div>
          <div className="grid grid-cols-7 gap-2" aria-hidden="true">
            {Array.from({ length: 14 }, (_, idx) => (
              <div key={idx} className="h-20 animate-pulse rounded-xl bg-slate-100 motion-reduce:animate-none" />
            ))}
          </div>
        </div>
      ) : (
        <>
          {filtersActive && visibleTaskCountInGrid === 0 && (
            <EmptyStatePanel
              icon={<CalendarIcon className="size-6" />}
              title={t('boardCalendar.noTasksMatchTheFilters')}
              description={t('boardCalendar.tryClearingTheFiltersOr')}
              actions={(
                <button
                  type="button"
                  onClick={onClearFilters}
                  className="inline-flex min-h-10 items-center rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700"
                >
                  {t('boardCalendar.clearFilters')}
                </button>
              )}
            />
          )}

          {calendarMode === 'month' && (
            <div className="@container/month">
              <div className="flex flex-col gap-3 @min-[31rem]/month:grid @min-[31rem]/month:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] @min-[31rem]/month:items-start @min-[31rem]/month:gap-4">
                <div className="min-w-0 rounded-lg border border-[var(--df-border)] p-2 @min-[31rem]/month:col-start-2 @min-[31rem]/month:row-start-1">
                <div role="group" aria-label={t('boardCalendar.calendarPeriodNavigation')} className="mb-1 flex flex-wrap items-center gap-2">
                  <label htmlFor={monthId} className="sr-only">{t('boardCalendar.chooseMonth')}</label>
                  <select id={monthId} data-testid="calendar-month" value={anchorDate.getMonth()} className={PERIOD_SELECT}
                    onChange={(event) => chooseMonth(anchorDate.getFullYear(), Number(event.target.value))}>
                    {Array.from({ length: 12 }, (_, month) => (
                      <option key={month} value={month}>{monthName.format(new Date(2026, month, 1)).replace(/^./u, (letter) => letter.toLocaleUpperCase(locale))}</option>
                    ))}
                  </select>
                  <label htmlFor={yearId} className="sr-only">{t('boardCalendar.chooseYear')}</label>
                  <select id={yearId} data-testid="calendar-year" value={anchorDate.getFullYear()} className={PERIOD_SELECT}
                    onChange={(event) => chooseMonth(Number(event.target.value), anchorDate.getMonth())}>
                    {Array.from({ length: 11 }, (_, index) => anchorDate.getFullYear() - 5 + index).map((year) => <option key={year} value={year}>{year}</option>)}
                  </select>
                  <span className="ml-auto flex gap-1">
                    <button type="button" data-testid="calendar-prev" aria-label={t('boardCalendar.previousPeriod')} onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, -1))} className="df-tool">
              <ChevronLeftIcon className="size-4" />
            </button>
                    <button type="button" data-testid="calendar-next" aria-label={t('boardCalendar.nextPeriod')} onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, 1))} className="df-tool">
              <ChevronRightIcon className="size-4" />
            </button>
                  </span>
                </div>
                <div
                  ref={gridRef}
                  data-testid="calendar-grid"
                  role="group"
                  aria-label={t('boardCalendar.taskCalendarGrid')}
                  onKeyDown={(event) => {
                    const step = DAY_STEP[event.key];
                    if (!step) return;
                    event.preventDefault();
                    chooseDay(addLocalDays(anchorDate, step));
                  }}
                >
                  <div className="grid grid-cols-7 gap-1 pb-1" aria-hidden="true">
                    {t('board.weekdays').split(',').map((day) => (
                      <div key={day} className="py-1 text-center text-xs text-[var(--df-ink-secondary)]">{day}</div>
                    ))}
                  </div>
                  <div className="grid grid-cols-7 gap-1">
                    {grid.days.map((day) => {
                      const dayKey = formatIsoDate(day);
                      const count = tasksByDayKey.get(dayKey)?.length ?? 0;
                      const selected = dayKey === selectedKey;
                      const isToday = isSameLocalDay(day, now);
                      return (
                        <button
                          key={dayKey}
                          type="button"
                          data-testid={`calendar-day-${dayKey}`}
                          tabIndex={selected ? 0 : -1}
                          aria-pressed={selected}
                          aria-current={isToday ? 'date' : undefined}
                          aria-label={t('boardCalendar.dayTasks', {
                            date: new Intl.DateTimeFormat(locale, { dateStyle: 'full' }).format(day),
                            count,
                          })}
                          onClick={() => chooseDay(day)}
                          className={clsx(
                            // The count goes below the day on narrow grids, where a corner badge would cover the number.
                            'relative flex aspect-square min-h-10 w-full flex-col items-center justify-start pt-0.5 leading-5 @min-[60rem]/month:justify-center @min-[60rem]/month:pt-0 rounded-lg border text-sm tabular-nums transition-colors focus-visible:outline-2 focus-visible:outline-offset-1 focus-visible:outline-indigo-500',
                            selected
                              ? 'border-indigo-600 bg-indigo-600 font-bold text-white'
                              : isToday
                                ? 'border-[var(--df-brand)] font-bold text-[var(--df-brand)] ring-1 ring-inset ring-[var(--df-brand)] hover:bg-[var(--df-tint)]'
                                : day.getMonth() === anchorDate.getMonth()
                                  ? 'border-[var(--df-border)] bg-[var(--df-surface)] hover:bg-[var(--df-tint)] @min-[60rem]/month:text-base'
                                  : 'border-transparent bg-[var(--df-surface-subtle)] text-xs text-[var(--df-ink-secondary)] hover:bg-[var(--df-tint)]',
                          )}
                        >
                          {day.getDate()}
                          {count > 0 && (
                            <span
                              className={clsx(
                                'min-w-4 rounded-full px-1 text-center text-[10px] font-bold leading-4 @min-[60rem]/month:absolute @min-[60rem]/month:right-1.5 @min-[60rem]/month:top-1.5 @min-[60rem]/month:min-w-5 @min-[60rem]/month:text-[11px] @min-[60rem]/month:leading-5',
                                selected ? 'bg-[var(--df-surface)] text-[var(--df-brand)]' : 'bg-[var(--df-brand)] text-[var(--df-on-brand)]',
                              )}
                            >
                              {count}
                            </span>
                          )}
                        </button>
                      );
                    })}
                  </div>
                </div>
                </div>

                <section
                  data-testid="calendar-selected-day"
                  aria-labelledby={selectedHeadingId}
                  className="min-w-0 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3 @min-[31rem]/month:col-start-1 @min-[31rem]/month:row-start-1 @min-[64rem]/month:p-5"
                >
                  <div className="flex items-start justify-between gap-2">
                  <h3 id={selectedHeadingId} aria-live="polite">
                    <span className="sr-only">{new Intl.DateTimeFormat(locale, { dateStyle: 'full' }).format(anchorDate)}</span>
                    <span aria-hidden="true" className="grid gap-1">
                      <span className="text-5xl font-bold leading-none tracking-tight tabular-nums text-[var(--df-brand)] @min-[31rem]/month:text-6xl @min-[56rem]/month:text-[5rem] @min-[72rem]/month:text-[6rem]">
                        {anchorDate.getDate()}
                      </span>
                      <span className="text-base font-semibold text-[var(--df-ink)] @min-[48rem]/month:text-lg @min-[72rem]/month:text-xl">
                        {new Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric' }).format(anchorDate)}
                      </span>
                    </span>
                  </h3>
                  <button type="button" data-testid="calendar-today" onClick={() => setAnchorDate(startOfLocalDay(now))}
                    className="min-h-8 shrink-0 rounded-md px-2.5 text-[13px] font-medium hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                    {t('board.filters.dueToday')}
                  </button>
                  </div>
                  {selectedTasks.length > 0 ? (
                    <ul className="devflow-scroll mt-4 grid max-h-96 gap-1 overflow-y-auto border-t border-[var(--df-border)] pt-2">
                      {selectedTasks.map((task) => {
                        const overdue = isScheduleTaskOverdue(task, now);
                        return (
                          <li key={task.id}>
                            <button
                              type="button"
                              data-testid="calendar-task-chip"
                              onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                              className="flex w-full flex-wrap items-center gap-x-2 gap-y-1 rounded-lg p-2 text-left text-sm hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2"
                            >
                              {task.taskKey && <span className="font-mono-code text-xs text-[var(--df-ink-muted)]">{task.taskKey}</span>}
                              <span className="min-w-24 flex-1 text-[var(--df-ink)] wrap-anywhere">{task.title}</span>
                              {task.blocked && <BanIcon className="size-3.5 shrink-0 text-rose-600" />}
                              <AssigneeAvatarStack assigneeIds={resolveTaskAssigneeIds(task)} membersById={membersById} compact hideEmpty className="shrink-0" />
                              <span
                                className={clsx(
                                  'rounded-full border border-[var(--df-border)] px-2 py-0.5 text-xs font-medium',
                                  overdue ? 'text-rose-700' : STATUS_TEXT[task.statusCategory],
                                )}
                              >
                                {task.columnName}{overdue ? t('boardCalendar.overdue') : ''}
                              </span>
                            </button>
                          </li>
                        );
                      })}
                    </ul>
                  ) : (
                    <p className="mt-4 border-t border-[var(--df-border)] pt-3 text-sm text-[var(--df-ink-muted)]">{t('boardCalendar.noTasksOnDay')}</p>
                  )}
                  {upcoming.length > 0 && selectedTasks.length <= 3 && (
                    <div data-testid="calendar-upcoming" className="mt-4 hidden border-t border-[var(--df-border)] pt-4 @min-[64rem]/month:block">
                      <h4 className="font-semibold">{t('boardCalendar.upcoming')}</h4>
                      <p className="mb-2 text-xs text-[var(--df-ink-muted)]">
                        {t('boardCalendar.upcomingPeriod', { from: formatPeriodDay(addLocalDays(anchorDate, 1)), to: formatPeriodDay(horizon) })}
                      </p>
                      {upcoming.map(([key, tasks]) => {
                        const day = new Date(tasks[0].dueDate as string);
                        return (
                          <button
                            key={key}
                            type="button"
                            onClick={() => chooseDay(day)}
                            className="grid min-h-11 w-full grid-cols-[auto_1fr_auto] items-center gap-3 rounded-lg px-2 text-left text-sm hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2"
                          >
                            <time dateTime={key} className="font-semibold tabular-nums text-[var(--df-brand)]">{formatShortDayMonth(day)}</time>
                            <span className="truncate text-[var(--df-ink)]">{tasks[0].title}</span>
                            {tasks.length > 1 && <span className="text-xs text-[var(--df-ink-muted)]">+{tasks.length - 1}</span>}
                          </button>
                        );
                      })}
                    </div>
                  )}
                </section>
              </div>
            </div>
          )}

          {/* Monday-first week with the tasks inside each day */}
          {calendarMode === 'week' && (
            <div data-testid="calendar-grid" role="group" aria-label={t('boardCalendar.taskCalendarGrid')} className="grid gap-3 lg:grid-cols-7">
              {grid.days.map((day, index) => {
                const dayKey = formatIsoDate(day);
                const dayTasks = tasksByDayKey.get(dayKey) ?? [];
                const hiddenCount = Math.max(0, dayTasks.length - MAX_WEEK_CHIPS);
                const isToday = isSameLocalDay(day, now);
                return (
                  <section key={dayKey} data-testid={`calendar-day-${dayKey}`} aria-current={isToday ? 'date' : undefined}
                    aria-label={t('boardCalendar.dayTasks', { date: new Intl.DateTimeFormat(locale, { dateStyle: 'full' }).format(day), count: dayTasks.length })}
                    className={clsx('min-w-0 rounded-lg border bg-[var(--df-surface)] p-2', isToday ? 'border-[var(--df-brand)]' : 'border-[var(--df-border)]')}>
                    <header className="mb-2 flex items-center justify-between text-xs font-semibold">
                      <span>{t('board.weekdays').split(',')[index]}</span>
                      <span className="tabular-nums">{day.getDate()}/{day.getMonth() + 1}</span>
                    </header>
                    <ul className="space-y-1">
                      {dayTasks.slice(0, MAX_WEEK_CHIPS).map((task) => {
                        const overdue = isScheduleTaskOverdue(task, now);
                        const assigneeIds = resolveTaskAssigneeIds(task);
                        const assigneeNames = assigneeIds.map((id) => membersById.get(id)?.fullName ?? `#${id.slice(0, 8)}`).join(', ');
                        return (
                          <li key={task.id}>
                            <button
                              type="button"
                              data-testid="calendar-task-chip"
                              onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                              title={`${task.taskKey ? `${task.taskKey} · ` : ''}${task.title} · ${task.columnName}${assigneeNames ? ` (${assigneeNames})` : ''}${overdue ? t('boardCalendar.overdue') : ''}`}
                              className="w-full rounded-md border border-[var(--df-border)] bg-[var(--df-canvas)] px-1.5 py-1 text-left text-xs hover:bg-[var(--df-tint)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
                            >
                              <span className="block truncate font-medium">{task.title}</span>
                              <span className="flex min-h-5 items-center gap-1">
                                <span className={clsx('font-mono-code text-[10px]', overdue ? 'text-rose-700' : 'text-[var(--df-ink-secondary)]')}>{task.taskKey}</span>
                                {overdue && <span className="sr-only">{t('boardCalendar.overdue')}</span>}
                                {task.blocked && <BanIcon className="size-3 shrink-0 text-rose-600" />}
                                <AssigneeAvatarStack assigneeIds={assigneeIds} membersById={membersById} compact hideEmpty className="ml-auto shrink-0" />
                              </span>
                            </button>
                          </li>
                        );
                      })}
                      {hiddenCount > 0 && (
                        <li>
                          <button
                            type="button"
                            data-testid="calendar-day-overflow"
                            aria-expanded={overflowDayKey === dayKey}
                            aria-haspopup="dialog"
                            onClick={(event) => {
                              overflowTriggerRef.current = event.currentTarget;
                              setOverflowDayKey((current) => (current === dayKey ? null : dayKey));
                            }}
                            className="w-full rounded-md px-1.5 py-0.5 text-left text-[11px] text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
                          >
                            {t('boardCalendar.more', { hiddenCount })}
                          </button>
                        </li>
                      )}
                      {dayTasks.length === 0 && <li className="text-[11px] text-[var(--df-ink-secondary)]">—</li>}
                    </ul>
                  </section>
                );
              })}
            </div>
          )}

          {/* Accessible Day Overflow Popover */}
          {overflowOpen && overflowDayDate && (
            <div
              ref={overflowPopoverRef}
              tabIndex={-1}
              role="dialog"
              aria-label={t('boardCalendar.allTasksOn', { value: formatShortDayMonth(overflowDayDate) })}
              data-testid="calendar-overflow-popover"
              className="rounded-2xl border border-indigo-200/90 bg-white p-4 shadow-lg outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <div className="flex items-center justify-between gap-2 border-b border-slate-100 pb-2.5">
                <h3 className="text-sm font-bold text-slate-900">
                  {t('boardCalendar.tasksOn', { value: formatShortDayMonth(overflowDayDate), value2: overflowDayDate.getFullYear(), count: overflowTasks.length })}
                </h3>
                <button
                  type="button"
                  onClick={() => closeOverflow(true)}
                  aria-label={t('boardCalendar.closeDayList')}
                  className="grid size-8 place-items-center rounded-lg text-slate-500 hover:bg-slate-100 hover:text-slate-900"
                >
                  <XIcon className="size-4" />
                </button>
              </div>
              <ul className="mt-2.5 grid gap-1.5 sm:grid-cols-2">
                {overflowTasks.map((task) => {
                  const overdue = isScheduleTaskOverdue(task, now);
                  return (
                    <li key={task.id}>
                      <button
                        type="button"
                        onClick={(event) => {
                          const returnFocusTarget = overflowTriggerRef.current ?? event.currentTarget;
                          setOverflowDayKey(null);
                          onOpenTask(task.id, returnFocusTarget);
                        }}
                        className={clsx(
                          'flex w-full items-center justify-between gap-2 rounded-xl border px-3 py-2 text-left text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                          overdue
                            ? 'border-rose-300 bg-rose-50 text-rose-900 hover:bg-rose-100'
                            : CHIP_TONE_BY_STATUS[task.statusCategory] ?? CHIP_TONE_BY_STATUS.TODO,
                        )}
                      >
                        <span className="truncate">
                          {task.taskKey ? `${task.taskKey} · ` : ''}{task.title}
                        </span>
                        <span className="shrink-0 text-[11px] font-medium opacity-75">
                          {task.columnName}
                        </span>
                      </button>
                    </li>
                  );
                })}
              </ul>
            </div>
          )}
        </>
      )}

      {dueMessage && (
        <p role={dueMessage.tone === 'error' ? 'alert' : 'status'} className={clsx('text-sm', dueMessage.tone === 'error' ? 'text-rose-700' : 'text-emerald-800')}>{dueMessage.text}</p>
      )}
      <UndatedTasksSection
        tasks={undatedTasks}
        filtersActive={filtersActive}
        incomplete={tasksIncomplete}
        busy={savingDue}
        onOpenTask={onOpenTask}
        proposedDay={selectedKey}
        onSaveDue={canEdit ? (task, day) => void saveDue(task, day) : undefined}
      />
    </section>
  );
}

const PERIOD_SELECT = 'df-field min-h-8 min-w-24 bg-[var(--df-surface)] pointer-coarse:min-h-11 sm:min-w-32';
