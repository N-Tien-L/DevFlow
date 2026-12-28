import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import clsx from 'clsx';
import { getBoardSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { activeFilterCount, addLocalDays, startOfLocalDay, type BoardFilterState } from '../../board/boardFilters';
import { boardCrudErrorMessage, resolveTaskAssigneeIds } from '../../board/boardValidation';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import {
  diffCalendarDays,
  formatIsoDate,
  formatPeriodHeading,
  formatShortDayMonth,
  getCalendarGrid,
  isSameLocalDay,
  isScheduleTaskOverdue,
  matchesScheduleFilters,
  shiftCalendarAnchor,
  taskDaySpan,
  VN_WEEKDAY_LABELS,
  type CalendarMode,
} from '../../board/scheduleDateUtils';
import { useCountdown } from '../../hooks/useCountdown';
import {
  ApiError,
  type BoardScheduleResponse,
  type BoardScheduleTaskItem,
  type ColumnStatusCategory,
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

const MAX_WEEK_CHIPS = 6;
const DAY_STEP: Record<string, number> = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 };

export function BoardCalendarView({
  boardId,
  filters,
  membersById,
  refreshVersion,
  now,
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
  const queryTo = useMemo(() => formatIsoDate(addLocalDays(grid.end, 1)), [grid.end]);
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

  const tasksByDayKey = useMemo(() => {
    const map = new Map<string, BoardScheduleTaskItem[]>();
    for (const day of grid.days) {
      map.set(formatIsoDate(day), []);
    }
    const totalDays = grid.days.length;
    for (const task of filteredTasks) {
      const span = taskDaySpan(task);
      if (!span) continue;
      const startIndex = Math.max(0, diffCalendarDays(grid.start, span.startDay));
      const endIndex = Math.min(totalDays - 1, diffCalendarDays(grid.start, span.endDay));
      if (endIndex < 0 || startIndex >= totalDays) continue;
      for (let idx = startIndex; idx <= endIndex; idx += 1) {
        const key = formatIsoDate(grid.days[idx]);
        map.get(key)?.push(task);
      }
    }
    return map;
  }, [filteredTasks, grid.days, grid.start]);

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
  const lastKey = formatIsoDate(grid.days[grid.days.length - 1]);
  // The next days with open deadlines. The schedule only holds the period on screen, and the panel says so.
  const upcoming = useMemo(() => {
    const days = new Map<string, BoardScheduleTaskItem[]>();
    for (const task of filteredTasks) {
      if (!task.dueDate || task.statusCategory === 'DONE') continue;
      const key = formatIsoDate(new Date(task.dueDate));
      // A long task can reach past the period, where other deadlines were not loaded.
      if (key > selectedKey && key <= lastKey) days.set(key, [...(days.get(key) ?? []), task]);
    }
    return [...days].sort(([a], [b]) => a.localeCompare(b)).slice(0, 3);
  }, [filteredTasks, lastKey, selectedKey]);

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
      className="space-y-3.5"
    >
      {/* Calendar Header Controls */}
      <div className="flex flex-wrap items-center justify-between gap-2.5">
        <div className="flex flex-wrap items-center gap-2">
          <div
            role="group"
            aria-label={t('boardCalendar.calendarPeriodNavigation')}
            className="inline-flex items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-0.5"
          >
            <button
              type="button"
              data-testid="calendar-prev"
              aria-label={t('boardCalendar.previousPeriod')}
              onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, -1))}
              className="grid size-8 place-items-center rounded-lg text-slate-600 transition hover:bg-white hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <ChevronLeftIcon className="size-4" />
            </button>
            <button
              type="button"
              data-testid="calendar-today"
              onClick={() => setAnchorDate(startOfLocalDay(now))}
              className="min-h-8 rounded-lg px-2.5 text-xs font-semibold text-slate-700 transition hover:bg-white hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              {t('board.filters.dueToday')}
            </button>
            <button
              type="button"
              data-testid="calendar-next"
              aria-label={t('boardCalendar.nextPeriod')}
              onClick={() => setAnchorDate((current) => shiftCalendarAnchor(current, calendarMode, 1))}
              className="grid size-8 place-items-center rounded-lg text-slate-600 transition hover:bg-white hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              <ChevronRightIcon className="size-4" />
            </button>
          </div>

          <h2
            data-testid="calendar-period-heading"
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
          {schedule && schedule.unscheduledCount > 0 && (
            <span
              data-testid="calendar-unscheduled-notice"
              className="inline-flex items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-1 text-xs font-semibold text-slate-700 ring-1 ring-inset ring-slate-200/90"
            >
              <CalendarIcon className="size-3.5 text-slate-500" />
              <span className="tabular-nums">{t('boardCalendar.unscheduledTasks', { unscheduledCount: schedule.unscheduledCount })}</span>
            </span>
          )}

          <div
            role="group"
            aria-label={t('boardCalendar.calendarMode')}
            className="inline-flex items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-0.5"
          >
            <button
              type="button"
              data-testid="calendar-mode-month"
              aria-pressed={calendarMode === 'month'}
              onClick={() => setCalendarMode('month')}
              className={clsx(
                'min-h-8 rounded-lg px-2.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                calendarMode === 'month'
                  ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xs'
                  : 'text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]',
              )}
            >
              {t('boardCalendar.month')}
            </button>
            <button
              type="button"
              data-testid="calendar-mode-week"
              aria-pressed={calendarMode === 'week'}
              onClick={() => setCalendarMode('week')}
              className={clsx(
                'min-h-8 rounded-lg px-2.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                calendarMode === 'week'
                  ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xs'
                  : 'text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]',
              )}
            >
              {t('boardCalendar.week')}
            </button>
          </div>
        </div>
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
                <div
                  ref={gridRef}
                  data-testid="calendar-grid"
                  role="group"
                  aria-label={t('boardCalendar.taskCalendarGrid')}
                  className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-2 @min-[31rem]/month:col-start-2 @min-[31rem]/month:row-start-1"
                  onKeyDown={(event) => {
                    const step = DAY_STEP[event.key];
                    if (!step) return;
                    event.preventDefault();
                    chooseDay(addLocalDays(anchorDate, step));
                  }}
                >
                  <div className="grid grid-cols-7 gap-1 pb-1" aria-hidden="true">
                    {t('board.weekdays').split(',').map((day) => (
                      <div key={day} className="py-1 text-center text-xs font-semibold text-[var(--df-ink-muted)]">{day}</div>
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
                                : 'border-[var(--df-border)] hover:bg-[var(--df-tint)]',
                            !selected && !isToday && (day.getMonth() === anchorDate.getMonth() ? 'text-[var(--df-ink)]' : 'text-[var(--df-ink-muted)]'),
                          )}
                        >
                          {day.getDate()}
                          {count > 0 && (
                            <span
                              className={clsx(
                                'min-w-4 rounded-full px-1 text-center text-[10px] font-bold leading-4 @min-[60rem]/month:absolute @min-[60rem]/month:right-1.5 @min-[60rem]/month:top-1.5 @min-[60rem]/month:min-w-5 @min-[60rem]/month:text-[11px] @min-[60rem]/month:leading-5',
                                selected ? 'bg-[var(--df-surface)] text-[var(--df-brand)]' : 'bg-[var(--df-tint)] text-[var(--df-on-tint)]',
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

                <section
                  data-testid="calendar-selected-day"
                  aria-labelledby={selectedHeadingId}
                  className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-3 @min-[31rem]/month:col-start-1 @min-[31rem]/month:row-start-1 @min-[64rem]/month:p-5"
                >
                  <h3 id={selectedHeadingId} aria-live="polite">
                    <span className="sr-only">{new Intl.DateTimeFormat(locale, { dateStyle: 'full' }).format(anchorDate)}</span>
                    <span aria-hidden="true" className="grid gap-1">
                      <span className="text-5xl font-bold leading-none tracking-tight tabular-nums text-[var(--df-brand)] @min-[31rem]/month:text-6xl @min-[56rem]/month:text-[5rem] @min-[72rem]/month:text-[6rem]">
                        {anchorDate.getDate()}
                      </span>
                      <span className="text-base font-semibold text-[var(--df-ink)] @min-[48rem]/month:text-lg">
                        {new Intl.DateTimeFormat(locale, { weekday: 'long' }).format(anchorDate)}
                      </span>
                    </span>
                  </h3>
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
                              <span className="min-w-24 flex-1 font-semibold text-[var(--df-ink)] wrap-anywhere">{task.title}</span>
                              {task.blocked && <BanIcon className="size-3.5 shrink-0 text-rose-600" />}
                              <AssigneeAvatarStack assigneeIds={resolveTaskAssigneeIds(task)} membersById={membersById} compact hideEmpty className="shrink-0" />
                              <span
                                className={clsx(
                                  'rounded-md border px-1.5 py-0.5 text-[11px] font-semibold',
                                  overdue ? 'border-rose-300 bg-rose-50 text-rose-900' : CHIP_TONE_BY_STATUS[task.statusCategory] ?? CHIP_TONE_BY_STATUS.TODO,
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
                      <h4 className="text-sm font-bold text-[var(--df-ink)]">{t('boardCalendar.upcoming')}</h4>
                      <p className="mb-2 text-xs text-[var(--df-ink-muted)]">{t('boardCalendar.upcomingNote')}</p>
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
          <div
            data-testid="calendar-grid"
            role="region"
            aria-label={t('boardCalendar.taskCalendarGrid')}
            tabIndex={0}
            className="overflow-x-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]"
          >
            <div className="min-w-[680px]">
              <div className="grid grid-cols-7 border-b border-slate-200/90 bg-slate-50/90">
                {VN_WEEKDAY_LABELS.map((day, idx) => (
                  <div
                    key={day}
                    className={clsx(
                      'border-r border-slate-100 py-2 text-center text-xs font-bold uppercase tracking-wider last:border-r-0',
                      idx >= 5 ? 'text-[var(--df-ink-muted)]' : 'text-slate-600',
                    )}
                  >
                    {t('board.weekdays').split(',')[idx]}
                  </div>
                ))}
              </div>

              <div className="grid grid-cols-7 divide-x divide-y divide-slate-100">
                {grid.days.map((day) => {
                  const dayKey = formatIsoDate(day);
                  const dayTasks = tasksByDayKey.get(dayKey) ?? [];
                  const isToday = isSameLocalDay(day, now);
                  const visibleChips = dayTasks.slice(0, MAX_WEEK_CHIPS);
                  const hiddenCount = Math.max(0, dayTasks.length - visibleChips.length);

                  return (
                    <div
                      key={dayKey}
                      data-testid={`calendar-day-${dayKey}`}
                      className={clsx(
                        'relative flex min-h-56 flex-col gap-1 p-2',
                        isToday && 'bg-indigo-50/35',
                      )}
                    >
                      <div className="flex items-center justify-between gap-1">
                        <span
                          className={clsx(
                            'tabular-nums inline-grid size-6 place-items-center rounded-full text-xs font-bold',
                            isToday
                              ? 'bg-indigo-600 text-white'
                              : 'text-slate-800',
                          )}
                        >
                          {day.getDate()}
                        </span>
                        {dayTasks.length > 0 && (
                          <span className="tabular-nums text-[10px] font-semibold text-[var(--df-ink-muted)]">
                            {dayTasks.length}
                          </span>
                        )}
                      </div>

                      <div className="flex flex-col gap-1">
                        {visibleChips.map((task) => {
                          const overdue = isScheduleTaskOverdue(task, now);
                          const assigneeIds = resolveTaskAssigneeIds(task);
                          const assigneeNames = assigneeIds
                            .map((id) => membersById.get(id)?.fullName ?? `#${id.slice(0, 8)}`)
                            .join(', ');
                          return (
                            <button
                              key={`${dayKey}:${task.id}`}
                              type="button"
                              data-testid="calendar-task-chip"
                              onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                              title={`${task.taskKey ? `${task.taskKey} · ` : ''}${task.title}${assigneeNames ? ` (${assigneeNames})` : ''}${overdue ? t('boardCalendar.overdue') : ''}`}
                              className={clsx(
                                'flex w-full items-center gap-1 truncate rounded-lg border px-1.5 py-1 text-left text-[11px] font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                                overdue
                                  ? 'border-rose-300 bg-rose-50 text-rose-900 hover:bg-rose-100'
                                  : CHIP_TONE_BY_STATUS[task.statusCategory] ?? CHIP_TONE_BY_STATUS.TODO,
                              )}
                            >
                              {task.blocked && (
                                <BanIcon className="size-3 shrink-0 text-rose-600" />
                              )}
                              <span className="min-w-0 flex-1 truncate">
                                {task.taskKey ? `${task.taskKey} ` : ''}{task.title}
                              </span>
                              <AssigneeAvatarStack
                                assigneeIds={assigneeIds}
                                membersById={membersById}
                                compact
                                hideEmpty
                                className="shrink-0"
                              />
                            </button>
                          );
                        })}

                        {hiddenCount > 0 && (
                          <button
                            type="button"
                            data-testid="calendar-day-overflow"
                            aria-expanded={overflowDayKey === dayKey}
                            aria-haspopup="dialog"
                            onClick={(event) => {
                              overflowTriggerRef.current = event.currentTarget;
                              setOverflowDayKey((current) => (current === dayKey ? null : dayKey));
                            }}
                            className="w-full rounded-lg px-1.5 py-0.5 text-left text-[11px] font-bold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                          >
                            {t('boardCalendar.more', { hiddenCount })}
                          </button>
                        )}
                      </div>
                    </div>
                  );
                })}
              </div>
            </div>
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
    </section>
  );
}
