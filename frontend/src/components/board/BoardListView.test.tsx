// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { TaskListItem, WorkspaceMember } from '../../types/board';
import { BoardListView, type BoardListColumnGroup } from './BoardListView';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function makeTask(overrides: Partial<TaskListItem> & { id: string; taskKey: string; title: string }): TaskListItem {
  return {
    columnId: 'col-1',
    priority: 'MEDIUM',
    assigneeId: null,
    dueDate: null,
    position: 0,
    statusCategory: 'TODO',
    updatedAt: '2026-12-13T00:00:00Z',
    labels: [],
    issueType: 'TASK',
    storyPoints: null,
    ...overrides,
  };
}

describe('BoardListView', () => {
  let container: HTMLDivElement | null = null;
  let root: Root | null = null;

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
    window.localStorage.clear();
  });

  it('sorts across columns (dueDate, priority, storyPoints, taskKey) and handles multi-select checkboxes', () => {
    const members = new Map<string, WorkspaceMember>([
      ['u-1', { userId: 'u-1', fullName: 'An Nguyễn', avatarUrl: null }],
      ['u-2', { userId: 'u-2', fullName: 'Bình Trần', avatarUrl: null }],
    ]);

    const t1 = makeTask({
      id: 't-1',
      taskKey: 'T-010',
      columnId: 'col-1',
      title: 'Beta task',
      priority: 'LOW',
      assigneeId: 'u-2',
      issueType: 'BUG',
      storyPoints: 8,
      dueDate: '2026-12-20T00:00:00Z',
      position: 0,
    });
    const t2 = makeTask({
      id: 't-2',
      taskKey: 'T-002',
      columnId: 'col-2',
      title: 'Alpha task',
      priority: 'URGENT',
      assigneeId: 'u-1',
      issueType: 'FEATURE',
      storyPoints: 2,
      dueDate: '2026-12-15T00:00:00Z',
      position: 0,
      statusCategory: 'IN_PROGRESS',
    });
    const t3 = makeTask({
      id: 't-3',
      taskKey: 'T-005',
      columnId: 'col-2',
      title: 'Gamma no due',
      priority: 'HIGH',
      assigneeId: null,
      issueType: 'TASK',
      storyPoints: null,
      dueDate: null,
      position: 1,
      statusCategory: 'IN_PROGRESS',
    });

    const columns: BoardListColumnGroup[] = [
      {
        id: 'col-1',
        boardId: 'b-1',
        name: 'To Do',
        position: 0,
        statusCategory: 'TODO',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        tasks: [t1],
        visibleTasks: [t1],
        totalElements: 1,
        totalPages: 1,
        loadedPages: 1,
        complete: true,
        loading: false,
        error: null,
      },
      {
        id: 'col-2',
        boardId: 'b-1',
        name: 'In Progress',
        position: 1,
        statusCategory: 'IN_PROGRESS',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        tasks: [t2, t3],
        visibleTasks: [t2, t3],
        totalElements: 2,
        totalPages: 1,
        loadedPages: 1,
        complete: true,
        loading: false,
        error: null,
      },
    ];

    const onToggle = vi.fn();
    const onToggleAll = vi.fn();
    const onOpen = vi.fn();

    act(() => {
      root?.render(
        <StrictMode>
          <BoardListView
            columns={columns}
            membersById={members}
            selectedTaskIds={new Set(['t-1'])}
            selectionEnabled
            filtersActive={false}
            onToggleTaskSelection={onToggle}
            onToggleSelectAllVisible={onToggleAll}
            onOpenTask={onOpen}
            onClearFilters={vi.fn()}
            onRetryColumn={vi.fn()}
            onLoadMoreColumn={vi.fn()}
          />
        </StrictMode>,
      );
    });

    const rowOrder = () => Array.from(container?.querySelectorAll('tbody tr') ?? [])
      .map((row) => row.getAttribute('data-testid'));

    // Default column order: t-1, t-2, t-3
    expect(rowOrder()).toEqual(['board-list-row-t-1', 'board-list-row-t-2', 'board-list-row-t-3']);

    // Sort ascending by dueDate (nulls last): t-2 (Dec 15), t-1 (Dec 20), t-3 (null)
    const dueSort = container?.querySelector('[data-testid="list-sort-dueDate"]') as HTMLButtonElement;
    act(() => dueSort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-2', 'board-list-row-t-1', 'board-list-row-t-3']);

    // Toggle descending by dueDate (nulls still last): t-1 (Dec 20), t-2 (Dec 15), t-3 (null)
    act(() => dueSort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-1', 'board-list-row-t-2', 'board-list-row-t-3']);

    // Sort ascending by taskKey numerically: T-002, T-005, T-010
    const keySort = container?.querySelector('[data-testid="list-sort-taskKey"]') as HTMLButtonElement;
    act(() => keySort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-2', 'board-list-row-t-3', 'board-list-row-t-1']);

    // Sort by priority, the urgent task first: URGENT (t-2), HIGH (t-3), LOW (t-1)
    const prioritySort = container?.querySelector('[data-testid="list-sort-priority"]') as HTMLButtonElement;
    act(() => prioritySort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-2', 'board-list-row-t-3', 'board-list-row-t-1']);

    // Descending, then back to the order of the board
    act(() => prioritySort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-1', 'board-list-row-t-3', 'board-list-row-t-2']);
    expect(prioritySort.closest('th')?.getAttribute('aria-sort')).toBe('descending');
    act(() => prioritySort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-1', 'board-list-row-t-2', 'board-list-row-t-3']);
    expect(prioritySort.closest('th')?.hasAttribute('aria-sort')).toBe(false);

    // Sort ascending by storyPoints (nulls last): 2 (t-2), 8 (t-1), null (t-3)
    const pointsSort = container?.querySelector('[data-testid="list-sort-storyPoints"]') as HTMLButtonElement;
    act(() => pointsSort.click());
    expect(rowOrder()).toEqual(['board-list-row-t-2', 'board-list-row-t-1', 'board-list-row-t-3']);

    // Select-all checkbox has indeterminate true when 1 of 3 selected, and calls onToggleSelectAllVisible
    const selectAll = container?.querySelector('[data-testid="list-select-all"]') as HTMLInputElement;
    expect(selectAll.indeterminate).toBe(true);
    act(() => selectAll.click());
    expect(onToggleAll).toHaveBeenCalledWith(['t-2', 't-1', 't-3']);

    // Row checkbox calls onToggleTaskSelection without opening modal
    const rowCheckbox = container?.querySelector('[data-testid="list-select-t-2"]') as HTMLInputElement;
    act(() => rowCheckbox.click());
    expect(onToggle).toHaveBeenCalledWith('t-2');
    expect(onOpen).not.toHaveBeenCalled();

    // Clicking title opens task
    const titleButton = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent === 'Alpha task') as HTMLButtonElement;
    act(() => titleButton.click());
    expect(onOpen).toHaveBeenCalledWith('t-2', titleButton, expect.arrayContaining(['t-1', 't-2', 't-3']));
  });

  it('displays incomplete hydration banner with retry and load-more controls instead of claiming empty matches', () => {
    const onRetry = vi.fn();
    const onLoadMore = vi.fn();
    const columns: BoardListColumnGroup[] = [
      {
        id: 'col-err',
        boardId: 'b-1',
        name: 'Backlog',
        position: 0,
        statusCategory: 'TODO',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        tasks: [],
        visibleTasks: [],
        totalElements: 0,
        totalPages: 1,
        loadedPages: 0,
        complete: false,
        loading: false,
        error: 'Lỗi mạng',
      },
      {
        id: 'col-cap',
        boardId: 'b-1',
        name: 'Done',
        position: 1,
        statusCategory: 'DONE',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        tasks: [],
        visibleTasks: [],
        totalElements: 5000,
        totalPages: 55,
        loadedPages: 50,
        complete: false,
        loading: false,
        error: null,
      },
    ];

    act(() => {
      root?.render(
        <BoardListView
          columns={columns}
          membersById={new Map()}
          selectedTaskIds={new Set()}
          selectionEnabled
          filtersActive
          onToggleTaskSelection={vi.fn()}
          onToggleSelectAllVisible={vi.fn()}
          onOpenTask={vi.fn()}
          onClearFilters={vi.fn()}
          onRetryColumn={onRetry}
          onLoadMoreColumn={onLoadMore}
        />,
      );
    });

    const banner = container?.querySelector('[data-testid="list-view-incomplete-banner"]');
    expect(banner).not.toBeNull();
    expect(container?.textContent).toContain('Chưa tìm thấy công việc phù hợp trong phần dữ liệu đã tải');

    const retryBtn = Array.from(banner?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thử lại Backlog')) as HTMLButtonElement;
    const moreBtn = Array.from(banner?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Tải tiếp Done')) as HTMLButtonElement;
    act(() => retryBtn.click());
    act(() => moreBtn.click());
    expect(onRetry).toHaveBeenCalledWith('col-err');
    expect(onLoadMore).toHaveBeenCalledWith('col-cap');
  });

  function renderMany(count: number, props: Partial<React.ComponentProps<typeof BoardListView>> = {}) {
    const tasks = Array.from({ length: count }, (_, index) => makeTask({
      id: `t-${index + 1}`, taskKey: `T-00${index + 1}`, title: `Task ${index + 1}`, position: index,
      issueType: 'BUG', storyPoints: 0, dueDate: '2026-12-15T00:00:00Z',
      labels: [{ id: 'l-1', name: 'backend', color: '#123456' }],
    }));
    const columns: BoardListColumnGroup[] = [{
      id: 'col-1', boardId: 'b-1', name: 'To Do', position: 0, statusCategory: 'TODO',
      createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
      tasks, visibleTasks: tasks, totalElements: count, totalPages: 1,
      loadedPages: 1, complete: true, loading: false, error: null,
    }];
    act(() => root?.render(
      <BoardListView
        columns={columns} membersById={new Map()} selectedTaskIds={new Set()} selectionEnabled filtersActive={false}
        onToggleTaskSelection={vi.fn()} onToggleSelectAllVisible={vi.fn()} onOpenTask={vi.fn()}
        onClearFilters={vi.fn()} onRetryColumn={vi.fn()} onLoadMoreColumn={vi.fn()} {...props}
      />,
    ));
  }
  const q = <T extends Element = HTMLButtonElement>(selector: string) => container!.querySelector<T>(selector)!;
  const rowIds = () => Array.from(container?.querySelectorAll('tbody tr') ?? []).map((row) => row.getAttribute('data-testid')?.replace('board-list-row-', ''));

  it('shows a task in one row over the full width, with every column and no preview beside it', () => {
    renderMany(1);
    expect(Array.from(container!.querySelectorAll('thead th')).slice(1).map((head) => head.textContent)).toEqual(
      ['Mã', 'Công việc', 'Trạng thái', 'Ưu tiên', 'Phụ trách', 'Hạn chót', 'Loại', 'Điểm', 'Nhãn'],
    );
    const row = q('[data-testid="board-list-row-t-1"]');
    expect(row.querySelector('[data-issue-type="BUG"]')?.textContent).toBe('Lỗi');
    expect(row.querySelector('time')?.dateTime).toBe('2026-12-15T00:00:00Z');
    expect(row.textContent).toContain('To Do');
    expect(row.textContent).toContain('backend');
    expect(container?.querySelector('aside')).toBeNull();
  });

  it('pages through the tasks, selects one page at a time and starts again when the filters change', () => {
    const onToggleAll = vi.fn();
    const props = { onToggleSelectAllVisible: onToggleAll, selectedTaskIds: new Set(['t-1', 't-6']), filterKey: 'a' };
    renderMany(7, props);
    const next = () => q('button[aria-label="Trang sau"]');
    const previous = () => q('button[aria-label="Trang trước"]');

    expect(rowIds()).toEqual(['t-1', 't-2', 't-3', 't-4', 't-5']);
    expect(q('p[role="status"]').textContent).toBe('7/7 công việc · Chọn 1 trên trang · 2 toàn bảng');
    expect(previous().disabled).toBe(true);
    act(() => next().click());
    expect(rowIds()).toEqual(['t-6', 't-7']);
    expect(container?.textContent).toContain('Trang 2/2');
    expect(next().disabled).toBe(true);
    // The task that was selected on this page is still selected.
    expect(q<HTMLInputElement>('[data-testid="list-select-t-6"]').checked).toBe(true);
    act(() => q('[data-testid="list-select-all"]').click());
    expect(onToggleAll).toHaveBeenCalledWith(['t-6', 't-7']);

    renderMany(7, { ...props, filterKey: 'b' });
    expect(rowIds()[0]).toBe('t-1');

    // Fewer tasks than the current page needs, for example after somebody archived some
    act(() => next().click());
    renderMany(3, { ...props, filterKey: 'b' });
    expect(rowIds()).toEqual(['t-1', 't-2', 't-3']);
  });

  it('remembers the page size and the visible columns', () => {
    renderMany(7);
    act(() => {
      const size = q<HTMLSelectElement>('[data-testid="list-page-size"]');
      Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(size, '10');
      size.dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(rowIds()).toHaveLength(7);
    act(() => q('[data-testid="list-columns"]').click());
    const option = (name: string) => Array.from(container!.querySelectorAll('[role="group"] label')).find((label) => label.textContent === name)!.querySelector('input')!;
    act(() => option('Điểm').click());
    expect(container?.querySelector('[data-testid="list-sort-storyPoints"]')).toBeNull();

    act(() => root?.unmount());
    root = createRoot(container!);
    renderMany(7);
    expect(rowIds()).toHaveLength(7);
    expect(container?.querySelector('[data-testid="list-sort-storyPoints"]')).toBeNull();
    act(() => q('[data-testid="list-columns"]').click());
    act(() => Array.from(container!.querySelectorAll('button')).find((button) => button.textContent === 'Khôi phục cột mặc định')!.click());
    expect(container?.querySelector('[data-testid="list-sort-storyPoints"]')).not.toBeNull();
  });

  it('works with unreadable saved settings', () => {
    window.localStorage.setItem('devflow.board-list', '{"pageSize":"many","hidden":["title",7]}');
    renderMany(7);
    expect(rowIds()).toHaveLength(5);
    expect(container?.querySelector('[data-testid="list-sort-title"]')).not.toBeNull();
  });

  it('renders multiple assignees with +N overflow via AssigneeAvatarStack', () => {
    const multiTask = makeTask({
      id: 't-multi',
      taskKey: 'T-099',
      title: 'Multi assignee task',
      assigneeId: 'u-1',
      assigneeIds: ['u-1', 'u-2', 'u-3', 'u-4'],
    });
    const members = new Map(
      ['u-1', 'u-2', 'u-3', 'u-4'].map((id, idx) => [
        id,
        {
          userId: id,
          fullName: `Dev ${idx + 1}`,
          role: 'MEMBER' as const,
          avatarUrl: null,
        },
      ]),
    );
    const columns: BoardListColumnGroup[] = [{
      id: 'col-1', boardId: 'b-1', name: 'To Do', position: 0, statusCategory: 'TODO',
      createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
      tasks: [multiTask], visibleTasks: [multiTask], totalElements: 1, totalPages: 1,
      loadedPages: 1, complete: true, loading: false, error: null,
    }];

    act(() => root?.render(
      <BoardListView
        columns={columns}
        membersById={members}
        selectedTaskIds={new Set()}
        selectionEnabled
        filtersActive={false}
        onToggleTaskSelection={vi.fn()}
        onToggleSelectAllVisible={vi.fn()}
        onOpenTask={vi.fn()}
        onClearFilters={vi.fn()}
        onRetryColumn={vi.fn()}
        onLoadMoreColumn={vi.fn()}
      />,
    ));

    const row = container?.querySelector('[data-testid="board-list-row-t-multi"]');
    expect(row?.querySelector('[data-testid="assignee-avatar-overflow"]')?.textContent).toBe('+1');
    const stack = row?.querySelector('[data-testid="assignee-avatar-stack"]');
    expect(stack?.getAttribute('aria-label')).toContain('Dev 1, Dev 2, Dev 3, Dev 4');
  });
});
