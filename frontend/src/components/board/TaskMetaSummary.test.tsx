import { renderToStaticMarkup } from 'react-dom/server';
import { describe, expect, it } from 'vitest';
import type { TaskDetail } from '../../types/board';
import { TaskMetaSummary } from './TaskMetaSummary';

const DAY = 86_400_000;
const summary = (dueInDays: number | null, task: Partial<TaskDetail> = {}) => renderToStaticMarkup(
  <TaskMetaSummary
    task={{ id: 'task-1', statusCategory: 'TODO', archived: false, labels: [], ...task } as unknown as TaskDetail}
    priority="LOW" assigneeIds={[]} startDate={null} customFields={[]} membersById={new Map()}
    dueDate={dueInDays === null ? null : new Date(Date.now() + dueInDays * DAY).toISOString()}
  />,
);

describe('TaskMetaSummary', () => {
  it('marks a due date that has passed, but not on finished or archived tasks', () => {
    expect(summary(-2)).toContain('data-testid="task-overdue"');
    expect(summary(2)).not.toContain('task-overdue');
    expect(summary(null)).not.toContain('task-overdue');
    expect(summary(-2, { statusCategory: 'DONE' })).not.toContain('task-overdue');
    expect(summary(-2, { archived: true })).not.toContain('task-overdue');
  });
});
