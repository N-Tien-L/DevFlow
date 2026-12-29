import { describe, expect, it } from 'vitest';
import type { BacklogTaskItem, SprintResponse } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import { assignments, boardTasks, dueState, failedCi, formatActivityTime, formatSprintDates, matchesFilter, UNASSIGNED } from './overviewData';

const task = (id: string, extra: Partial<BacklogTaskItem> = {}) => ({
  id, taskKey: id, title: id, statusCategory: 'TODO', assigneeId: null, assigneeIds: [], dueDate: null, ...extra,
}) as BacklogTaskItem;
const summary = (status: string, finishedAt: string | null, staleForLatestCommit = false) => ({
  primaryPr: null, ci: { status, finishedAt, staleForLatestCommit },
}) as unknown as TaskGitSummary;

describe('overview data', () => {
  it('joins the backlog and all sprints and counts a task that moved in between once', () => {
    const sprints = [{ tasks: [task('T-2'), task('T-3')] }, { tasks: [task('T-4')] }] as SprintResponse[];
    expect(boardTasks([task('T-1'), task('T-2')], sprints).map((item) => item.id)).toEqual(['T-1', 'T-2', 'T-3', 'T-4']);
  });

  it('counts open and all tasks per person, with shared and unassigned tasks', () => {
    const tasks = [
      task('1', { assigneeIds: ['a', 'b'] }),
      task('2', { assigneeId: 'a', assigneeIds: undefined, statusCategory: 'DONE' }),
      task('3'),
    ];
    expect(assignments(tasks)).toEqual([
      { person: 'a', open: 1, all: 2 }, { person: 'b', open: 1, all: 1 }, { person: UNASSIGNED, open: 1, all: 1 },
    ]);
    // A row leads to a list of exactly as many tasks as it counts.
    for (const { person, all } of assignments(tasks)) expect(tasks.filter((item) => matchesFilter(item, { person }))).toHaveLength(all);
  });

  it('reads due dates in the calendar days of the browser', () => {
    const now = new Date(2026, 11, 16, 9, 0);
    expect(dueState(new Date(2026, 11, 16, 0, 0).toISOString(), now)).toBe('today');
    expect(dueState(new Date(2026, 11, 16, 23, 59).toISOString(), now)).toBe('today');
    expect(dueState(new Date(2026, 11, 15, 23, 59).toISOString(), now)).toBe('overdue');
    expect(dueState(new Date(2026, 11, 17, 0, 0).toISOString(), now)).toBe('later');
    expect(dueState(null, now)).toBe('none');
  });

  it('reports only failed CI of the newest commit, latest first', () => {
    const summaries = new Map([
      ['1', summary('FAILED', '2026-12-16T08:00:00Z')], ['2', summary('FAILED', '2026-12-16T09:00:00Z')],
      ['3', summary('FAILED', '2026-12-16T10:00:00Z', true)], ['4', summary('SUCCESS', '2026-12-16T11:00:00Z')],
      ['gone', summary('FAILED', '2026-12-16T12:00:00Z')],
    ]);
    const { failed, superseded } = failedCi(['1', '2', '3', '4', '5'].map((id) => task(id)), summaries);
    expect(failed.map((item) => item.task.id)).toEqual(['2', '1']);
    expect(superseded).toBe(1);
  });

  it('writes sprint dates without moving them to another day', () => {
    expect(formatSprintDates('2026-12-16', '2026-12-30', 'vi')).toBe('16–30/12');
    expect(formatSprintDates('2026-11-28', '2026-12-04', 'vi')).toBe('28/11–04/12');
    expect(formatSprintDates('2026-12-29', '2027-01-10', 'vi')).toBe('29/12/2026–10/01/2027');
    expect(formatSprintDates('2026-12-16', '2026-12-30', 'en')).toMatch(/^Dec 16\s–\s30$/);
    expect(formatSprintDates('2026-12-16', null, 'vi')).toBe('16/12');
    expect(formatSprintDates(null, null, 'vi')).toBeNull();
  });

  it('shows the time of today and the day of older activity', () => {
    const now = new Date(2026, 11, 16, 12, 0);
    expect(formatActivityTime(new Date(2026, 11, 16, 9, 5).toISOString(), now)).toBe('09:05');
    expect(formatActivityTime(new Date(2026, 11, 15, 23, 59).toISOString(), now)).toBe('15/12 23:59');
  });
});
