// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { BoardColumn, TaskListItem, WorkspaceMember } from '../../types/board';
import { BoardColumnView, type BoardColumnViewProps } from './BoardColumnView';

vi.mock('@dnd-kit/react', () => ({
  useDraggable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false }),
}));

vi.mock('@dnd-kit/react/sortable', () => ({
  useSortable: () => ({
    ref: () => undefined,
    handleRef: () => undefined,
    isDragging: false,
    isDropTarget: false,
  }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const taskA: TaskListItem = {
  id: 'task-1',
  taskKey: 'T-101',
  columnId: 'col-1',
  title: 'Thiết kế modal cột',
  priority: 'HIGH',
  assigneeId: null,
  dueDate: null,
  position: 0,
  statusCategory: 'IN_PROGRESS',
  labels: [],
  updatedAt: '2026-12-01T08:00:00Z',
};

const taskB: TaskListItem = {
  ...taskA,
  id: 'task-2',
  taskKey: 'T-102',
  title: 'Viết kiểm thử cột',
  position: 1,
};

const column: BoardColumn = {
  id: 'col-1',
  boardId: 'board-1',
  name: 'Đang làm',
  position: 1,
  statusCategory: 'IN_PROGRESS',
  createdAt: '2026-12-01T08:00:00Z',
  updatedAt: '2026-12-01T08:00:00Z',
  tasks: [taskA, taskB],
  totalElements: 2,
  totalPages: 1,
  loadedPages: 1,
  complete: true,
  loading: false,
  error: null,
};

function findButton(root: HTMLElement | null, text: string) {
  return Array.from(root?.querySelectorAll<HTMLButtonElement>('button') ?? []).find((button) =>
    button.textContent?.includes(text),
  );
}

describe('BoardColumnView column management actions', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
  });

  function renderColumn(overrides: Partial<BoardColumnViewProps> = {}) {
    const props: BoardColumnViewProps = {
      column,
      visibleTasks: column.tasks,
      availableColumns: [column],
      membersById: new Map<string, WorkspaceMember>(),
      index: 0,
      activeFilters: false,
      canReorder: true,
      canMoveCards: true,
      onMoveTask: vi.fn(),
      onOpenTask: vi.fn(),
      onClearFilters: vi.fn(),
      onRetry: vi.fn(),
      onLoadMore: vi.fn(),
      ...overrides,
    };
    act(() => {
      root?.render(<BoardColumnView {...props} />);
    });
    return props;
  }

  it('keeps the existing lane rendering intact and hides management actions by default', () => {
    renderColumn();

    expect(container?.textContent).toContain('Đang làm');
    expect(container?.textContent).toContain('Thiết kế modal cột');
    expect(container?.textContent).toContain('Viết kiểm thử cột');
    expect(container?.textContent).toContain('2');

    expect(container?.querySelector('button[aria-label^="Chỉnh sửa cột"]')).toBeNull();
    expect(findButton(container, 'Thêm công việc')).toBeUndefined();
    expect(container?.querySelector('section[aria-label="Cột Đang làm"] footer')).toBeNull();
  });

  it('renders the header edit trigger and footer add-task action when canManage is true', () => {
    const onEditColumn = vi.fn();
    const onAddTask = vi.fn();
    renderColumn({ canManage: true, onEditColumn, onAddTask });

    const editButton = container?.querySelector<HTMLButtonElement>(
      'button[aria-label="Chỉnh sửa cột Đang làm"]',
    );
    expect(editButton).not.toBeNull();
    expect(editButton?.getAttribute('title')).toBe('Chỉnh sửa hoặc xóa cột');
    expect(editButton?.className).toContain('min-h-8');
    expect(editButton?.className).toContain('min-w-8');
    // The trigger sits in the header, next to the task count pill.
    expect(editButton?.closest('header')).not.toBeNull();

    act(() => {
      editButton?.click();
    });
    expect(onEditColumn).toHaveBeenCalledTimes(1);
    expect(onEditColumn).toHaveBeenCalledWith(expect.objectContaining({ id: 'col-1' }));

    const addButton = container?.querySelector<HTMLButtonElement>(
      'button[aria-label="Thêm công việc vào cột Đang làm"]',
    );
    expect(addButton).not.toBeNull();
    expect(addButton?.textContent).toContain('Thêm công việc');
    expect(addButton?.className).toContain('min-h-10');
    expect(addButton?.className).toContain('w-full');
    // The footer bar lives inside the column section.
    expect(addButton?.closest('section')?.getAttribute('aria-label')).toBe('Cột Đang làm');

    act(() => {
      addButton?.click();
    });
    expect(onAddTask).toHaveBeenCalledTimes(1);
    expect(onAddTask).toHaveBeenCalledWith('col-1');
  });

  it('only renders management actions when both canManage and the matching callback are provided', () => {
    renderColumn({ canManage: true });
    expect(container?.querySelector('button[aria-label^="Chỉnh sửa cột"]')).toBeNull();
    expect(findButton(container, 'Thêm công việc')).toBeUndefined();

    renderColumn({ onEditColumn: vi.fn(), onAddTask: vi.fn() });
    expect(container?.querySelector('button[aria-label^="Chỉnh sửa cột"]')).toBeNull();
    expect(findButton(container, 'Thêm công việc')).toBeUndefined();
  });

  it('still supports load-more for partially loaded columns', () => {
    const onLoadMore = vi.fn();
    renderColumn({
      column: { ...column, tasks: [taskA], totalElements: 5, totalPages: 3, loadedPages: 1, complete: false },
      visibleTasks: [taskA],
      onLoadMore,
    });

    expect(container?.textContent).toContain('Đã tải 1/5 · tạm khóa kéo thả');
    const loadMore = findButton(container, 'Tải tiếp 4 công việc');
    expect(loadMore).toBeDefined();
    act(() => {
      loadMore?.click();
    });
    expect(onLoadMore).toHaveBeenCalledTimes(1);
  });

  it('still surfaces column errors with a retry action', () => {
    const onRetry = vi.fn();
    renderColumn({
      column: { ...column, tasks: [], totalElements: 3, complete: false, error: 'Không tải được cột' },
      visibleTasks: [],
      onRetry,
    });

    const alert = container?.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Không tải được cột');
    const retry = findButton(container, 'Thử tải lại');
    act(() => {
      retry?.click();
    });
    expect(onRetry).toHaveBeenCalledTimes(1);
  });

  it('renders an accessible WIP overload warning without blocking Kanban add-task or card actions (T-074)', () => {
    const taskC: TaskListItem = { ...taskA, id: 'task-3', taskKey: 'T-103', title: 'Task 3', position: 2 };
    const onAddTask = vi.fn();
    const onOpenTask = vi.fn();
    renderColumn({
      column: { ...column, wipLimit: 2, tasks: [taskA, taskB, taskC], totalElements: 3, complete: true },
      visibleTasks: [taskA, taskB, taskC],
      canManage: true,
      canMoveCards: true,
      onAddTask,
      onOpenTask,
    });

    const warning = container?.querySelector('[data-testid="column-wip-warning"]');
    expect(warning).not.toBeNull();
    expect(warning?.getAttribute('role')).toBe('status');
    expect(warning?.textContent).toContain('3/2');
    expect(warning?.getAttribute('aria-label')).toContain('vượt giới hạn WIP: 3/2');

    const section = container?.querySelector('section[aria-label="Cột Đang làm"]');
    expect(section?.getAttribute('data-wip-exceeded')).toBe('true');

    // Soft warning ONLY: adding tasks remains completely usable.
    const addButton = container?.querySelector<HTMLButtonElement>('button[aria-label="Thêm công việc vào cột Đang làm"]');
    expect(addButton?.disabled).toBe(false);
    act(() => {
      addButton?.click();
    });
    expect(onAddTask).toHaveBeenCalledWith('col-1');
  });

  it('renders neutral WIP badge when active tasks are within limit and removes warning when cleared (T-074)', () => {
    renderColumn({
      column: { ...column, wipLimit: 3, tasks: [taskA, taskB], totalElements: 2, complete: true },
      visibleTasks: [taskA, taskB],
    });

    expect(container?.querySelector('[data-testid="column-wip-warning"]')).toBeNull();
    const badge = container?.querySelector('[data-testid="column-wip-badge"]');
    expect(badge?.textContent).toContain('2/3');

    // Cleared wipLimit (null) renders normal count pill with no WIP warning.
    renderColumn({
      column: { ...column, wipLimit: null, tasks: [taskA, taskB], totalElements: 2, complete: true },
      visibleTasks: [taskA, taskB],
    });
    expect(container?.querySelector('[data-testid="column-wip-warning"]')).toBeNull();
    expect(container?.querySelector('[data-testid="column-wip-badge"]')).toBeNull();
  });
});