// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
import { TaskAssigneeMultiPicker } from './TaskAssigneeMultiPicker';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import {
  MAX_TASK_ASSIGNEES,
  boardCrudErrorMessage,
  normalizeAssigneeIds,
  resolveTaskAssigneeIds,
  sameAssigneeIdList,
} from '../../board/boardValidation';
import { EMPTY_BOARD_FILTERS, matchesBoardFilters } from '../../board/boardFilters';
import { ApiError, type TaskListItem, type WorkspaceMember } from '../../types/board';

function makeMembers(count: number): WorkspaceMember[] {
  return Array.from({ length: count }, (_, idx) => ({
    userId: `u-${idx + 1}`,
    fullName: `Thành viên ${idx + 1}`,
    avatarUrl: null,
  }));
}

function makeTask(overrides: Partial<TaskListItem> = {}): TaskListItem {
  return {
    id: 'task-1',
    taskKey: 'T-001',
    columnId: 'col-1',
    title: 'Sample task',
    priority: 'MEDIUM',
    assigneeId: null,
    assigneeIds: [],
    dueDate: null,
    position: 0,
    statusCategory: 'TODO',
    updatedAt: '2026-12-20T00:00:00Z',
    labels: [],
    ...overrides,
  };
}

let container: HTMLDivElement | null = null;
let root: Root | null = null;

function mount(element: React.ReactElement) {
  if (!container) {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  }
  act(() => {
    root?.render(element);
  });
  return container;
}

afterEach(() => {
  if (root) {
    act(() => root?.unmount());
    root = null;
  }
  container?.remove();
  container = null;
});

describe('TaskAssigneeMultiPicker', () => {
  it('toggles members, displays N/10 counter, dedupes, and clears all selections', () => {
    const members = makeMembers(3);
    const onChange = vi.fn();

    const el = mount(
      <TaskAssigneeMultiPicker
        selectedIds={[]}
        members={members}
        onChange={onChange}
      />,
    );

    expect(el.querySelector('[data-testid="assignee-count-indicator"]')?.textContent).toBe('0/10');
    expect(el.textContent).toContain('Chưa giao');

    const firstCheckbox = el.querySelectorAll<HTMLInputElement>('input[type="checkbox"]')[0];
    act(() => firstCheckbox.click());
    expect(onChange).toHaveBeenLastCalledWith(['u-1']);

    mount(
      <TaskAssigneeMultiPicker
        selectedIds={['u-1', 'u-1', 'u-2']}
        members={members}
        onChange={onChange}
      />,
    );

    expect(el.querySelector('[data-testid="assignee-count-indicator"]')?.textContent).toBe('2/10');

    const clearBtn = el.querySelector<HTMLButtonElement>('[data-testid="assignee-clear-all"]');
    expect(clearBtn).not.toBeNull();
    act(() => clearBtn?.click());
    expect(onChange).toHaveBeenLastCalledWith([]);
  });

  it('enforces MAX_TASK_ASSIGNEES = 10 by disabling unchecked members at limit', () => {
    const members = makeMembers(12);
    const selectedTen = members.slice(0, 10).map((m) => m.userId);
    const onChange = vi.fn();

    const el = mount(
      <TaskAssigneeMultiPicker
        selectedIds={selectedTen}
        members={members}
        onChange={onChange}
      />,
    );

    expect(MAX_TASK_ASSIGNEES).toBe(10);
    expect(el.querySelector('[data-testid="assignee-count-indicator"]')?.textContent).toBe('10/10');
    expect(el.querySelector('[role="status"]')?.textContent).toContain('Đã đạt tối đa 10 người phụ trách.');

    const checkboxes = el.querySelectorAll<HTMLInputElement>('input[type="checkbox"]');
    expect(checkboxes[10].disabled).toBe(true);
    expect(checkboxes[0].disabled).toBe(false);

    act(() => checkboxes[0].click());
    expect(onChange).toHaveBeenCalledWith(selectedTen.slice(1));
  });
});

describe('AssigneeAvatarStack', () => {
  it('renders Chưa giao when empty, single name when 1, and max 3 avatars + +N overflow when >3', () => {
    const members = makeMembers(5);
    const membersById = new Map(members.map((m) => [m.userId, m]));

    const el = mount(<AssigneeAvatarStack assigneeIds={[]} membersById={membersById} />);
    expect(el.querySelector('[data-testid="assignee-empty"]')?.textContent).toContain('Chưa giao');

    mount(<AssigneeAvatarStack assigneeIds={['u-1']} membersById={membersById} currentUserId="u-1" />);
    expect(el.querySelector('[data-testid="assignee-avatar-stack"]')?.textContent).toContain('Thành viên 1 (Tôi)');

    mount(
      <AssigneeAvatarStack
        assigneeIds={['u-1', 'u-2', 'u-3', 'u-4', 'u-5']}
        membersById={membersById}
      />,
    );
    expect(el.querySelector('[data-testid="assignee-avatar-overflow"]')?.textContent).toBe('+2');
  });
});

describe('Multi-assignee validation and board filters', () => {
  it('dedupes, preserves order, compares arrays, and maps ASSIGNEE_LIMIT_EXCEEDED', () => {
    expect(normalizeAssigneeIds(['u-2', 'u-1', 'u-2'], 'u-9')).toEqual(['u-2', 'u-1']);
    expect(normalizeAssigneeIds(undefined, 'u-9')).toEqual(['u-9']);
    expect(resolveTaskAssigneeIds({ assigneeId: 'u-1', assigneeIds: ['u-1', 'u-2'] })).toEqual(['u-1', 'u-2']);
    expect(sameAssigneeIdList(['u-1', 'u-2'], ['u-1', 'u-2'])).toBe(true);
    expect(sameAssigneeIdList(['u-1', 'u-2'], ['u-2', 'u-1'])).toBe(false);

    const err = new ApiError('Limit', 400, { status: 400, code: 'ASSIGNEE_LIMIT_EXCEEDED' });
    expect(boardCrudErrorMessage(err)).toContain('tối đa 10 người phụ trách');
  });

  it('filters tasks matching any assignee in assigneeIds and unassigned when empty', () => {
    const multiTask = makeTask({ assigneeId: 'u-1', assigneeIds: ['u-1', 'u-2'] });
    const unassignedTask = makeTask({ id: 'task-2', assigneeId: null, assigneeIds: [] });

    expect(matchesBoardFilters(multiTask, { ...EMPTY_BOARD_FILTERS, assigneeId: 'u-2' })).toBe(true);
    expect(matchesBoardFilters(multiTask, { ...EMPTY_BOARD_FILTERS, assigneeId: 'u-3' })).toBe(false);
    expect(matchesBoardFilters(multiTask, { ...EMPTY_BOARD_FILTERS, assigneeId: 'unassigned' })).toBe(false);
    expect(matchesBoardFilters(unassignedTask, { ...EMPTY_BOARD_FILTERS, assigneeId: 'unassigned' })).toBe(true);
  });
});
