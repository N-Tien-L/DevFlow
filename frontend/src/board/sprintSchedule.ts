import type { BacklogTaskItem, SprintResponse } from '../types/board';
import { addLocalDays, startOfLocalDay } from './boardFilters';
import { diffCalendarDays, formatShortDayMonth, taskDaySpan, toDateTimeLocalInput } from './scheduleDateUtils';

export const SPANS = [7, 15, 30] as const;
export type SpanDays = (typeof SPANS)[number];

/** A sprint date has no time and no zone, so it is the same day everywhere. */
export function parseSprintDay(value: string | null | undefined): Date | null {
  const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(value ?? '');
  return match ? new Date(Number(match[1]), Number(match[2]) - 1, Number(match[3])) : null;
}

/** The active sprint, or else the planned sprint that starts first. A completed sprint is only shown on request. */
export function currentSprint(sprints: readonly SprintResponse[]): SprintResponse | null {
  const active = sprints.find((sprint) => sprint.status === 'ACTIVE');
  if (active) return active;
  // ISO days sort as text. A sprint without a start comes after those with one, in the order of the server.
  return sprints.filter((sprint) => sprint.status === 'PLANNED')
    .sort((left, right) => (left.startDate ?? '9999').localeCompare(right.startDate ?? '9999'))[0] ?? null;
}

/** Starts with the sprint, unless a running sprint is so long that today would not be on screen. */
export function defaultRangeStart(sprint: SprintResponse, today: Date, span: number): Date {
  const start = parseSprintDay(sprint.startDate);
  if (!start) return today;
  const elapsed = diffCalendarDays(start, today);
  return sprint.status === 'ACTIVE' && elapsed >= span ? today : start;
}

export function daysFrom(start: Date, span: number): Date[] {
  return Array.from({ length: span }, (_, index) => addLocalDays(startOfLocalDay(start), index));
}

/** First and last day column of the bar, from zero, or null when nothing of it is on screen. */
export function barPlacement(task: Pick<BacklogTaskItem, 'startDate' | 'dueDate'>, rangeStart: Date, span: number): { from: number; to: number } | null {
  if (!task.dueDate) return null;
  const days = taskDaySpan({ startDate: task.startDate ?? null, dueDate: task.dueDate });
  if (!days) return null;
  const from = Math.max(0, diffCalendarDays(rangeStart, days.startDay));
  const to = Math.min(span - 1, diffCalendarDays(rangeStart, days.endDay));
  return from > to ? null : { from, to };
}

/**
 * The instant to save for a `datetime-local` value. An unchanged value keeps the instant of the server, seconds
 * included. `undefined` means that this time does not exist here, for example in the hour that summer time skips.
 */
export function instantFromInput(value: string, original: string | null): string | null | undefined {
  if (value === toDateTimeLocalInput(original)) return original;
  if (!value) return null;
  const parsed = new Date(value);
  if (!Number.isFinite(parsed.getTime())) return undefined;
  const iso = parsed.toISOString();
  return toDateTimeLocalInput(iso) === value ? iso : undefined;
}

/** Day and month, with the year only when the day is far away. */
export function shortDay(day: Date, today: Date): string {
  const far = Math.abs(diffCalendarDays(today, day)) > 180;
  return far ? `${formatShortDayMonth(day)}/${day.getFullYear()}` : formatShortDayMonth(day);
}
