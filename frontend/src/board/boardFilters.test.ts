import { describe, expect, it } from 'vitest';
import {
  activeFilterCount,
  areFilterStatesEqual,
  EMPTY_BOARD_FILTERS,
  filterStateToCriteria,
  filterBoardTasks,
  startOfLocalDay,
  startOfLocalWeek,
} from './boardFilters';
import type { TaskListItem } from '../types/board';

function task(overrides: Partial<TaskListItem> & { id: string }): TaskListItem {
  return {
    taskKey: `T-${overrides.id}`,
    columnId: 'col-1',
    title: 'Task',
    priority: 'MEDIUM',
    assigneeId: null,
    dueDate: null,
    position: 0,
    statusCategory: 'TODO',
    updatedAt: '2026-06-10T08:00:00Z',
    labels: [],
    ...overrides,
  };
}

// Wednesday 10 June 2026, local noon.
const NOW = new Date(2026, 5, 10, 12, 0, 0);

describe('board filters', () => {
  it('uses local calendar midnights for overdue, today and this week', () => {
    expect(startOfLocalDay(NOW)).toEqual(new Date(2026, 5, 10));
    expect(startOfLocalWeek(NOW)).toEqual(new Date(2026, 5, 8));

    const overdue = task({ id: 'overdue', dueDate: new Date(2026, 5, 9, 23, 59).toISOString() });
    const doneOverdue = task({ id: 'done-overdue', dueDate: new Date(2026, 5, 9, 23, 59).toISOString(), statusCategory: 'DONE' });
    const todayStart = task({ id: 'today-start', dueDate: new Date(2026, 5, 10, 0, 0).toISOString() });
    const todayEnd = task({ id: 'today-end', dueDate: new Date(2026, 5, 10, 23, 59).toISOString() });
    const tomorrow = task({ id: 'tomorrow', dueDate: new Date(2026, 5, 11, 0, 0).toISOString() });
    const lastWeek = task({ id: 'last-week', dueDate: new Date(2026, 5, 7, 23, 59).toISOString() });
    const nextWeek = task({ id: 'next-week', dueDate: new Date(2026, 5, 15, 0, 0).toISOString() });
    const undated = task({ id: 'undated' });

    const all = [overdue, doneOverdue, todayStart, todayEnd, tomorrow, lastWeek, nextWeek, undated];
    expect(filterBoardTasks(all, { ...EMPTY_BOARD_FILTERS, due: 'OVERDUE' }, NOW).map((item) => item.id))
      .toEqual(['overdue', 'last-week']);
    expect(filterBoardTasks(all, { ...EMPTY_BOARD_FILTERS, due: 'TODAY' }, NOW).map((item) => item.id))
      .toEqual(['today-start', 'today-end']);
    expect(filterBoardTasks(all, { ...EMPTY_BOARD_FILTERS, due: 'THIS_WEEK' }, NOW).map((item) => item.id))
      .toEqual(['overdue', 'done-overdue', 'today-start', 'today-end', 'tomorrow']);
  });

  it('finds a task by its key, its title or the name of a label', () => {
    const labelled = task({ id: '1', labels: [{ id: 'l1', name: 'Backend', color: '#111111' }] });
    const titled = task({ id: '2', title: 'Back up the data' });
    const find = (text: string) => filterBoardTasks([labelled, titled], { ...EMPTY_BOARD_FILTERS, text }, NOW).map((item) => item.id);
    expect(find(' back ')).toEqual(['1', '2']);
    expect(find('BACKEND')).toEqual(['1']);
    expect(find('t-2')).toEqual(['2']);
  });

  it('composes label, due-date and unassigned filters with AND and matches any label', () => {
    const first = task({
      id: 'first',
      assigneeId: null,
      labels: [{ id: 'l1', name: 'Backend', color: '#111111' }],
      dueDate: new Date(2026, 5, 10, 9, 0).toISOString(),
    });
    const second = task({
      id: 'second',
      assigneeId: 'user-1',
      labels: [
        { id: 'l2', name: 'Frontend', color: '#222222' },
        { id: 'l3', name: 'Urgent', color: '#333333' },
      ],
      dueDate: new Date(2026, 5, 10, 18, 0).toISOString(),
    });
    const third = task({
      id: 'third',
      assigneeId: null,
      labels: [{ id: 'l2', name: 'Frontend', color: '#222222' }],
      dueDate: new Date(2026, 5, 9, 18, 0).toISOString(),
    });
    const unlabeled = task({ id: 'unlabeled', assigneeId: null });

    const tasks = [first, second, third, unlabeled];
    expect(filterBoardTasks(tasks, {
      ...EMPTY_BOARD_FILTERS,
      assigneeId: 'unassigned',
      labelIds: ['l2', 'l3'],
      due: 'TODAY',
    }, NOW).map((item) => item.id)).toEqual([]);

    expect(filterBoardTasks(tasks, {
      ...EMPTY_BOARD_FILTERS,
      labelIds: ['l2', 'l3'],
      due: 'TODAY',
    }, NOW).map((item) => item.id)).toEqual(['second']);

    expect(filterBoardTasks(tasks, {
      ...EMPTY_BOARD_FILTERS,
      assigneeId: 'unassigned',
      labelIds: ['l1', 'l2'],
    }, NOW).map((item) => item.id)).toEqual(['first', 'third']);

    expect(filterBoardTasks(tasks, {
      ...EMPTY_BOARD_FILTERS,
      text: 'unlabeled',
      priority: 'MEDIUM',
    }, NOW).map((item) => item.id)).toEqual(['unlabeled']);
  });

  it('keeps the original order and counts each active filter type once', () => {
    const tasks = [
      task({ id: '3', title: 'Beta', position: 0 }),
      task({ id: '1', title: 'Alpha', position: 1 }),
      task({ id: '2', title: 'Gamma', position: 2 }),
    ];
    expect(filterBoardTasks(tasks, { ...EMPTY_BOARD_FILTERS, text: 'a' }, NOW).map((item) => item.id))
      .toEqual(['3', '1', '2']);
    expect(activeFilterCount({
      text: ' a ',
      assigneeId: 'unassigned',
      priority: 'HIGH',
      labelIds: ['l1', 'l2'],
      due: 'TODAY',
    })).toBe(5);
    expect(activeFilterCount(EMPTY_BOARD_FILTERS)).toBe(0);
  });

  it('supports an empty result without treating it as an error', () => {
    const only = task({ id: 'only', priority: 'LOW' });
    expect(filterBoardTasks([only], { ...EMPTY_BOARD_FILTERS, priority: 'URGENT' }, NOW)).toEqual([]);
  });

  it('excludes archived tasks from active board filters', () => {
    const active = task({ id: 'active' });
    const archived = task({ id: 'archived', archived: true });
    expect(filterBoardTasks([active, archived], EMPTY_BOARD_FILTERS, NOW).map((item) => item.id))
      .toEqual(['active']);
  });
});

describe('the filter of a project question', () => {
  const tasks = [task({ id: '1', priority: 'HIGH' }), task({ id: '2', priority: 'LOW' }), task({ id: '3', priority: 'HIGH' })];
  const asked = { ...EMPTY_BOARD_FILTERS, onlyTaskIds: ['1', '2'] };

  it('keeps only the tasks of the answer, together with the other filters', () => {
    expect(filterBoardTasks(tasks, asked, NOW).map((item) => item.id)).toEqual(['1', '2']);
    expect(filterBoardTasks(tasks, { ...asked, priority: 'HIGH' }, NOW).map((item) => item.id)).toEqual(['1']);
    expect(activeFilterCount(asked)).toBe(1);
  });

  it('is never saved in a preset', () => {
    expect(filterStateToCriteria(asked)).toEqual(filterStateToCriteria(EMPTY_BOARD_FILTERS));
    expect(areFilterStatesEqual(asked, EMPTY_BOARD_FILTERS)).toBe(true);
  });
});
