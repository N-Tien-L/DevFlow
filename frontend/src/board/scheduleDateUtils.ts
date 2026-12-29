import { addLocalDays, matchesBoardFilters, startOfLocalDay, startOfLocalWeek, type BoardFilterState } from './boardFilters';
import type { BoardScheduleTaskItem, TaskListItem } from '../types/board';
import { type Translate } from '../utils/translate';

export type CalendarMode = 'month' | 'week';

export const VN_WEEKDAY_LABELS = ['T2', 'T3', 'T4', 'T5', 'T6', 'T7', 'CN'] as const;

export function formatIsoDate(date: Date): string {
  const year = String(date.getFullYear()).padStart(4, '0');
  const month = String(date.getMonth() + 1).padStart(2, '0');
  const day = String(date.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}

export function diffCalendarDays(start: Date, end: Date): number {
  const startUtc = Date.UTC(start.getFullYear(), start.getMonth(), start.getDate());
  const endUtc = Date.UTC(end.getFullYear(), end.getMonth(), end.getDate());
  return Math.round((endUtc - startUtc) / 86_400_000);
}

export function isSameLocalDay(left: Date, right: Date): boolean {
  return left.getFullYear() === right.getFullYear()
    && left.getMonth() === right.getMonth()
    && left.getDate() === right.getDate();
}

/** Eleven months around the anchor: the longest whole-month period that fits one schedule request (366 days). */
export function getTimelineMonths(anchor: Date): { start: Date; end: Date; months: Date[] } {
  const months = Array.from({ length: 11 }, (_, index) => new Date(anchor.getFullYear(), anchor.getMonth() - 5 + index, 1));
  return { start: months[0], end: new Date(anchor.getFullYear(), anchor.getMonth() + 6, 0), months };
}

/** Distance of a day from the first month, when every month has the same width. */
export function timelineOffset(day: Date, start: Date, monthWidth: number): number {
  const months = (day.getFullYear() - start.getFullYear()) * 12 + day.getMonth() - start.getMonth();
  const daysInMonth = new Date(day.getFullYear(), day.getMonth() + 1, 0).getDate();
  return (months + (day.getDate() - 1) / daysInMonth) * monthWidth;
}

export function getCalendarGrid(anchor: Date, mode: CalendarMode): { start: Date; end: Date; days: Date[] } {
  const base = startOfLocalDay(anchor);
  if (mode === 'week') {
    const start = startOfLocalWeek(base);
    const days = Array.from({ length: 7 }, (_, index) => addLocalDays(start, index));
    return { start, end: days[6], days };
  }
  const monthStart = new Date(base.getFullYear(), base.getMonth(), 1);
  const monthEnd = new Date(base.getFullYear(), base.getMonth() + 1, 0);
  const gridStart = startOfLocalWeek(monthStart);
  const endWeekStart = startOfLocalWeek(monthEnd);
  const gridEnd = addLocalDays(endWeekStart, 6);
  const totalDays = diffCalendarDays(gridStart, gridEnd) + 1;
  const days = Array.from({ length: totalDays }, (_, index) => addLocalDays(gridStart, index));
  return { start: gridStart, end: gridEnd, days };
}

export function shiftCalendarAnchor(anchor: Date, mode: CalendarMode, direction: -1 | 1): Date {
  const base = startOfLocalDay(anchor);
  if (mode === 'week') {
    return addLocalDays(base, direction * 7);
  }
  return new Date(base.getFullYear(), base.getMonth() + direction, 1);
}

/**
 * Computes the effective local day span [startDay, endDay] for a scheduled task.
 * Tasks with only one date (legacy dueDate-only or startDate-only) render as single-day milestones.
 */
export function taskDaySpan(
  task: Pick<BoardScheduleTaskItem, 'startDate' | 'dueDate'>,
): { startDay: Date; endDay: Date; isMilestone: boolean } | null {
  const rawStart = task.startDate ?? task.dueDate;
  const rawEnd = task.dueDate ?? task.startDate;
  if (!rawStart || !rawEnd) return null;
  const startDate = new Date(rawStart);
  const endDate = new Date(rawEnd);
  if (Number.isNaN(startDate.getTime()) || Number.isNaN(endDate.getTime())) return null;
  const startDay = startOfLocalDay(startDate);
  const parsedEndDay = startOfLocalDay(endDate);
  const endDay = diffCalendarDays(startDay, parsedEndDay) < 0 ? startDay : parsedEndDay;
  const isMilestone = !task.startDate || !task.dueDate || diffCalendarDays(startDay, endDay) === 0;
  return { startDay, endDay, isMilestone };
}

export function isScheduleTaskOverdue(
  task: Pick<BoardScheduleTaskItem, 'statusCategory' | 'dueDate'>,
  now: Date,
): boolean {
  if (task.statusCategory === 'DONE' || !task.dueDate) return false;
  const dueMs = Date.parse(task.dueDate);
  return !Number.isNaN(dueMs) && dueMs < now.getTime();
}

export function matchesScheduleFilters(
  task: BoardScheduleTaskItem,
  filters: BoardFilterState,
  now: Date,
): boolean {
  const adapted: TaskListItem = {
    id: task.id,
    taskKey: task.taskKey ?? '',
    columnId: task.columnId,
    title: task.title,
    priority: task.priority,
    assigneeId: task.assigneeId,
    startDate: task.startDate,
    dueDate: task.dueDate,
    position: task.position,
    statusCategory: task.statusCategory,
    updatedAt: task.updatedAt,
    labels: task.labels,
    issueType: task.issueType,
    storyPoints: task.storyPoints,
    blockedByCount: task.blockedByCount,
    blocked: task.blocked,
  };
  return matchesBoardFilters(adapted, filters, now);
}

export function toDateTimeLocalInput(iso: string | null): string {
  if (!iso) return '';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return '';
  const local = new Date(date.getTime() - date.getTimezoneOffset() * 60_000);
  return local.toISOString().slice(0, 16);
}

export function formatShortDayMonth(date: Date): string {
  const day = String(date.getDate()).padStart(2, '0');
  const month = String(date.getMonth() + 1).padStart(2, '0');
  return `${day}/${month}`;
}

export function formatPeriodHeading(start: Date, end: Date, isMonthMode: boolean, anchor: Date, t: Translate): string {
  if (isMonthMode) {
    return t('scheduleDateUtils.text', {
      value: anchor.getMonth() + 1,
      value2: anchor.getFullYear(),
      month: anchor.toLocaleString('en-US', { month: 'long' }),
    });
  }
  const sameYear = start.getFullYear() === end.getFullYear();
  if (sameYear) {
    return `${formatShortDayMonth(start)} – ${formatShortDayMonth(end)}/${end.getFullYear()}`;
  }
  return `${formatShortDayMonth(start)}/${start.getFullYear()} – ${formatShortDayMonth(end)}/${end.getFullYear()}`;
}
