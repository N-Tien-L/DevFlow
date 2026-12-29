import { addLocalDays, startOfLocalDay } from '../../board/boardFilters';
import type { Locale } from '../../i18n/I18nProvider';
import type { BacklogTaskItem, ColumnStatusCategory, SprintResponse } from '../../types/board';
import type { TaskGitCiSummary, TaskGitPrSummary, TaskGitSummary } from '../../types/gitci';

export const STATUSES: ColumnStatusCategory[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'];

/** Filter value for tasks that nobody has. */
export const UNASSIGNED = 'unassigned';

/** What the lists of the page are narrowed to: one status or one person of the shown scope. */
export type OverviewFilter = { status: ColumnStatusCategory } | { person: string } | null;

/** Every task of the board that is not archived: the backlog and the sprints divide them between them. */
export function boardTasks(backlog: BacklogTaskItem[], sprints: SprintResponse[]): BacklogTaskItem[] {
  // Two requests, so a task that moved in between can come twice.
  return [...new Map([...backlog, ...sprints.flatMap((sprint) => sprint.tasks)].map((task) => [task.id, task])).values()];
}

export function assigneesOf(task: BacklogTaskItem): string[] {
  return task.assigneeIds?.length ? task.assigneeIds : task.assigneeId ? [task.assigneeId] : [];
}

export const isOpen = (task: BacklogTaskItem) => task.statusCategory !== 'DONE';

/** Soonest due date first, tasks without one at the end. */
export function byDueDate(left: BacklogTaskItem, right: BacklogTaskItem): number {
  const time = (task: BacklogTaskItem) => (task.dueDate ? Date.parse(task.dueDate) : Number.POSITIVE_INFINITY);
  const [a, b] = [time(left), time(right)];
  return a === b ? (left.taskKey ?? '').localeCompare(right.taskKey ?? '', undefined, { numeric: true }) : a - b;
}

/** Where a due date lies, in calendar days of the browser. */
export function dueState(dueDate: string | null, now: Date): 'none' | 'overdue' | 'today' | 'later' {
  if (!dueDate) return 'none';
  const due = Date.parse(dueDate);
  const today = startOfLocalDay(now);
  if (due < today.getTime()) return 'overdue';
  return due < addLocalDays(today, 1).getTime() ? 'today' : 'later';
}

export const isDueByToday = (task: BacklogTaskItem, now: Date) => ['overdue', 'today'].includes(dueState(task.dueDate, now));

export function matchesFilter(task: BacklogTaskItem, filter: OverviewFilter): boolean {
  if (!filter) return true;
  if ('status' in filter) return task.statusCategory === filter.status;
  const people = assigneesOf(task);
  return filter.person === UNASSIGNED ? people.length === 0 : people.includes(filter.person);
}

export interface Assignment {
  person: string;
  open: number;
  all: number;
}

/** Open and all tasks per person, most open first. A task of two people counts for both; unassigned tasks come last. */
export function assignments(tasks: BacklogTaskItem[]): Assignment[] {
  const rows = new Map<string, Assignment>();
  for (const task of tasks) {
    const people = assigneesOf(task);
    for (const person of people.length > 0 ? people : [UNASSIGNED]) {
      const row = rows.get(person) ?? { person, open: 0, all: 0 };
      row.all += 1;
      if (isOpen(task)) row.open += 1;
      rows.set(person, row);
    }
  }
  return [...rows.values()].sort((a, b) => Number(a.person === UNASSIGNED) - Number(b.person === UNASSIGNED)
    || b.open - a.open || b.all - a.all || a.person.localeCompare(b.person));
}

/**
 * Tasks whose newest commit failed CI, latest first. The pull request is the one of the task: nothing ties it to the run. The board shows a result of an earlier commit in grey, not in red,
 * but the tab "failed" of the CI analysis lists it too, so those are counted apart.
 */
export function failedCi(tasks: BacklogTaskItem[], summaries: ReadonlyMap<string, TaskGitSummary>) {
  let superseded = 0;
  const failed: { task: BacklogTaskItem; ci: TaskGitCiSummary; pr: TaskGitPrSummary | null }[] = [];
  for (const task of tasks) {
    const summary = summaries.get(task.id);
    if (summary?.ci?.status !== 'FAILED') continue;
    if (summary.ci.staleForLatestCommit) superseded += 1;
    else failed.push({ task, ci: summary.ci, pr: summary.primaryPr });
  }
  const time = (value: string | null) => (value ? Date.parse(value) : 0);
  failed.sort((a, b) => time(b.ci.finishedAt) - time(a.ci.finishedAt));
  return { failed, superseded };
}

/** The dates of a sprint are calendar days without a time zone, so they are read and shown in UTC. */
export function formatSprintDates(start: string | null, end: string | null, locale: Locale): string | null {
  const days = [start, end].filter((value): value is string => Boolean(value)).map((value) => new Date(`${value}T00:00:00Z`));
  if (days.length === 0 || days.some((day) => Number.isNaN(day.getTime()))) return null;
  const [from, to = from] = days;
  const sameYear = from.getUTCFullYear() === to.getUTCFullYear();
  const year = sameYear ? undefined : 'numeric';
  if (locale === 'en') {
    return new Intl.DateTimeFormat('en', { day: 'numeric', month: 'short', year, timeZone: 'UTC' }).formatRange(from, to);
  }
  const day = (date: Date) => String(date.getUTCDate()).padStart(2, '0');
  const full = (date: Date) => `${day(date)}/${String(date.getUTCMonth() + 1).padStart(2, '0')}${sameYear ? '' : `/${date.getUTCFullYear()}`}`;
  if (from.getTime() === to.getTime()) return full(from);
  return sameYear && from.getUTCMonth() === to.getUTCMonth() ? `${day(from)}–${full(to)}` : `${full(from)}–${full(to)}`;
}

/** The time of today, the day and the time before that. */
export function formatActivityTime(iso: string, now: Date): string {
  const date = new Date(iso);
  const two = (value: number) => String(value).padStart(2, '0');
  const time = `${two(date.getHours())}:${two(date.getMinutes())}`;
  return startOfLocalDay(date).getTime() === startOfLocalDay(now).getTime()
    ? time
    : `${two(date.getDate())}/${two(date.getMonth() + 1)} ${time}`;
}
