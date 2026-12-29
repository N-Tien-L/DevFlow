import { describe, expect, it } from 'vitest';
import type { BoardScheduleTaskItem } from '../types/board';
import { EMPTY_BOARD_FILTERS } from './boardFilters';
import { matchesScheduleFilters } from './scheduleDateUtils';

describe('matchesScheduleFilters', () => {
  it('finds a task by each of its assignees, as the board does', () => {
    const task = {
      id: 'a', columnId: 'c', title: 'A', priority: 'LOW', assigneeId: 'first', assigneeIds: ['first', 'second'],
      startDate: null, dueDate: '2026-12-30T09:00:00Z', position: 0, statusCategory: 'TODO', labels: [],
    } as unknown as BoardScheduleTaskItem;
    const matches = (assignee: string) => matchesScheduleFilters(task, { ...EMPTY_BOARD_FILTERS, assigneeId: assignee }, new Date());
    expect(['first', 'second', 'third'].map(matches)).toEqual([true, true, false]);
  });
});
