import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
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

  const maxChipsPerDay = calendarMode === 'month' ? 3 : 6;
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
      <div className="flex flex-wrap items-center justify-between gap-2.5 rounded-2xl border border-slate-200/90 bg-white px-3.5 py-2.5 shadow-2xs">
        <div className="flex flex-wrap items-center gap-2">
          <div
            role="group"
            aria-label={t('boardCalendar.calendarPeriodNavigation')}
            className="inline-flex items-center rounded-xl border border-slate-200/90 bg-slate-50/70 p-0.5"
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
            className="inline-flex items-center rounded-xl border border-slate-200/90 bg-slate-50/70 p-0.5"
          >
            <button
              type="button"
              data-testid="calendar-mode-month"
              aria-pressed={calendarMode === 'month'}
              onClick={() => setCalendarMode('month')}
              className={clsx(
                'min-h-8 rounded-lg px-2.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                calendarMode === 'month'
                  ? 'bg-indigo-600 text-white shadow-2xs'
                  : 'text-slate-600 hover:bg-white hover:text-slate-900',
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
                  ? 'bg-indigo-600 text-white shadow-2xs'
                  : 'text-slate-600 hover:bg-white hover:text-slate-900',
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

          {/* Monday-First VN Calendar Grid */}
          <div
            data-testid="calendar-grid"
            role="region"
            aria-label={t('boardCalendar.taskCalendarGrid')}
            tabIndex={0}
            className="overflow-x-auto rounded-2xl border border-slate-200/90 bg-white shadow-2xs"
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
                  const isCurrentMonth = calendarMode === 'week' || day.getMonth() === anchorDate.getMonth();
                  const visibleChips = dayTasks.slice(0, maxChipsPerDay);
                  const hiddenCount = Math.max(0, dayTasks.length - visibleChips.length);

                  return (
                    <div
                      key={dayKey}
                      data-testid={`calendar-day-${dayKey}`}
                      className={clsx(
                        'relative flex flex-col gap-1 p-2',
                        calendarMode === 'week' ? 'min-h-56' : 'min-h-28',
                        !isCurrentMonth && 'bg-slate-50/70',
                        isToday && 'bg-indigo-50/35',
                      )}
                    >
                      <div className="flex items-center justify-between gap-1">
                        <span
                          className={clsx(
                            'tabular-nums inline-grid size-6 place-items-center rounded-full text-xs font-bold',
                            isToday
                              ? 'bg-indigo-600 text-white'
                              : isCurrentMonth
                                ? 'text-slate-800'
                                : 'text-[var(--df-ink-muted)]',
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
