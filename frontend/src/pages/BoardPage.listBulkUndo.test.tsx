// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import {
  ApiError,
  type BoardBulkActionRequest,
  type BoardFilterPreset,
  type BoardResponse,
  type TaskListItem,
} from '../types/board';
import BoardPage from './BoardPage';

vi.mock('@dnd-kit/react', () => ({
  DragDropProvider: ({ children }: { children: React.ReactNode }) => <div>{children}</div>,
  useDroppable: () => ({ ref: () => undefined, isDropTarget: false }),
}));
vi.mock('@dnd-kit/react/sortable', () => ({
  isSortable: () => false,
  useSortable: () => ({
    ref: () => undefined,
    handleRef: () => undefined,
    isDragging: false,
    isDropTarget: false,
  }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_ID = '11111111-1111-4111-8111-111111111111';
const BOARD_ID = '22222222-2222-4222-8222-222222222222';
const COL_TODO = '33333333-3333-4333-8333-333333333331';
const COL_DONE = '33333333-3333-4333-8333-333333333332';
const TASK_1 = '44444444-4444-4444-8444-444444444441';
const TASK_2 = '44444444-4444-4444-8444-444444444442';
const TASK_3 = '44444444-4444-4444-8444-444444444443';
const USER_ID = '55555555-5555-4555-8555-555555555551';
const MEMBER_2 = '55555555-5555-4555-8555-555555555552';

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 30)));

async function waitFor<T>(check: () => T | null | undefined, timeoutMs = 1500): Promise<T> {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const value = check();
    if (value !== null && value !== undefined) return value;
    await settle();
  }
  const final = check();
  if (final === null || final === undefined) {
    throw new Error('Timed out waiting for expected UI state.');
  }
  return final;
}

function setInputValue(input: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

function setSelectValue(select: HTMLSelectElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, value);
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

describe('BoardPage List view, Saved Filter Presets, Bulk Actions & Undo Toast', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;
  let resetSyncConnection: () => void = () => undefined;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;

    vi.spyOn(notificationSyncModule, 'useNotificationSync').mockImplementation(() => undefined);
    let connectedBoardId: string | undefined;
    resetSyncConnection = () => {
      connectedBoardId = undefined;
    };
    vi.spyOn(boardSyncModule, 'useBoardSync').mockImplementation((options) => {
      capturedOnMessage = options.onMessage;
      if (options.boardId && options.enabled && connectedBoardId !== options.boardId) {
        connectedBoardId = options.boardId;
        queueMicrotask(() => {
          options.onStatus?.('connected');
          options.onConnected?.(false);
        });
      }
      return { status: 'connected', retry: vi.fn() };
    });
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

  function createStatefulHarness(options?: { failUndoMoveWith412?: boolean; failThirdBulkItem?: boolean }) {
    const tasksByCol = new Map<string, TaskListItem[]>([
      [
        COL_TODO,
        [
          {
            id: TASK_1,
            taskKey: 'T-001',
            columnId: COL_TODO,
            title: 'Fix auth token refresh',
            priority: 'URGENT',
            assigneeId: USER_ID,
            dueDate: '2026-12-22T00:00:00Z',
            position: 0,
            statusCategory: 'TODO',
            updatedAt: '2026-12-13T00:00:00Z',
            labels: [],
            issueType: 'BUG',
            storyPoints: 5,
          },
          {
            id: TASK_2,
            taskKey: 'T-002',
            columnId: COL_TODO,
            title: 'Optimize list view table',
            priority: 'URGENT',
            assigneeId: MEMBER_2,
            dueDate: '2026-12-16T00:00:00Z',
            position: 1,
            statusCategory: 'TODO',
            updatedAt: '2026-12-13T00:00:00Z',
            labels: [],
            issueType: 'FEATURE',
            storyPoints: 3,
          },
          {
            id: TASK_3,
            taskKey: 'T-003',
            columnId: COL_TODO,
            title: 'Write release notes',
            priority: 'LOW',
            assigneeId: null,
            dueDate: '2026-12-30T00:00:00Z',
            position: 2,
            statusCategory: 'TODO',
            updatedAt: '2026-12-13T00:00:00Z',
            labels: [],
            issueType: 'CHORE',
            storyPoints: 1,
          },
        ],
      ],
      [COL_DONE, []],
    ]);

    let presets: BoardFilterPreset[] = [];
    let presetCounter = 0;
    const bulkCalls: BoardBulkActionRequest[] = [];
    const moveCalls: Array<{ taskId: string; columnId: string; position: number }> = [];
    let boardFetchCount = 0;

    const boardResponse: BoardResponse = {
      id: BOARD_ID,
      workspaceId: WS_ID,
      name: 'Wave 2 Board',
      description: null,
      archived: false,
      createdAt: '2026-12-01T00:00:00Z',
      updatedAt: '2026-12-01T00:00:00Z',
      columns: [
        { id: COL_TODO, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
        { id: COL_DONE, boardId: BOARD_ID, name: 'Done', position: 1, statusCategory: 'DONE', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
      ],
    };

    const request = vi.fn(async (path: string, init?: RequestInit): Promise<unknown> => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'ADMIN', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return {
          items: [
            { userId: USER_ID, fullName: 'Xuân Lê', avatarUrl: null, role: 'ADMIN' },
            { userId: MEMBER_2, fullName: 'Tiến Lâm', avatarUrl: null, role: 'MEMBER' },
          ],
          page: 0,
          size: 20,
          totalElements: 2,
          totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return { items: [boardResponse], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        boardFetchCount += 1;
        return boardResponse;
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) {
        return [];
      }
      if (path === `/api/v1/boards/${BOARD_ID}/filter-presets` && method === 'GET') {
        return { boardId: BOARD_ID, presets };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/filter-presets` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { name: string; scope: 'USER' | 'BOARD'; criteria: BoardFilterPreset['criteria'] };
        const created: BoardFilterPreset = {
          id: `preset-${++presetCounter}`,
          boardId: BOARD_ID,
          ownerUserId: USER_ID,
          scope: body.scope,
          name: body.name,
          criteria: body.criteria,
          createdAt: '2026-12-13T07:00:00Z',
          updatedAt: '2026-12-13T07:00:00Z',
        };
        presets = [...presets, created];
        return created;
      }
      if (path.startsWith(`/api/v1/boards/${BOARD_ID}/filter-presets/`) && method === 'DELETE') {
        const presetId = path.split('/').pop()!;
        presets = presets.filter((item) => item.id !== presetId);
        return undefined;
      }
      if (path.startsWith(`/api/v1/columns/${COL_TODO}/tasks`)) {
        const items = tasksByCol.get(COL_TODO) ?? [];
        return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
      }
      if (path.startsWith(`/api/v1/columns/${COL_DONE}/tasks`)) {
        const items = tasksByCol.get(COL_DONE) ?? [];
        return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/bulk-actions` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as BoardBulkActionRequest;
        bulkCalls.push(body);
        const results = body.taskIds.map((taskId, index) => {
          if (options?.failThirdBulkItem && index === 2) {
            return { taskId, status: 'FAILED' as const, errorCode: 'TASK_ARCHIVED', message: 'Archived' };
          }
          if (body.action === 'MOVE' && body.destinationColumnId) {
            const todo = tasksByCol.get(COL_TODO) ?? [];
            const done = tasksByCol.get(COL_DONE) ?? [];
            const idx = todo.findIndex((item) => item.id === taskId);
            if (idx >= 0) {
              const [moved] = todo.splice(idx, 1);
              moved.columnId = body.destinationColumnId;
              moved.statusCategory = body.destinationColumnId === COL_DONE ? 'DONE' : 'TODO';
              done.push(moved);
            }
          }
          return { taskId, status: 'SUCCEEDED' as const, errorCode: null, message: null };
        });
        const succeededCount = results.filter((item) => item.status === 'SUCCEEDED').length;
        return {
          boardId: BOARD_ID,
          action: body.action,
          totalCount: results.length,
          succeededCount,
          failedCount: results.length - succeededCount,
          results,
        };
      }
      if (path.endsWith('/move') && method === 'PATCH') {
        const taskId = path.split('/')[4]!;
        const body = JSON.parse(String(init?.body)) as { columnId: string; position: number };
        moveCalls.push({ taskId, columnId: body.columnId, position: body.position });
        if (options?.failUndoMoveWith412) {
          throw new ApiError('Task changed', 412, { status: 412, code: 'TASK_CHANGED' });
        }
        return {};
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_ID, items: [] };
      }
      return {};
    });

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: USER_ID, email: 'xuan@devflow.vn', fullName: 'Xuân Lê', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn().mockResolvedValue('token'),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });

    return { tasksByCol, bulkCalls, moveCalls, getBoardFetchCount: () => boardFetchCount };
  }

  async function renderBoard() {
    await act(async () => {
      root?.render(
        <StrictMode>
          <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
            <Routes>
              <Route path="/boards/:boardId" element={<BoardPage />} />
            </Routes>
          </MemoryRouter>
        </StrictMode>,
      );
    });
    await waitFor(() => container?.querySelector('[data-testid="board-view-switcher"]'));
    await waitFor(() => (container?.textContent?.includes('Fix auth token refresh') ? true : null));
    await waitFor(() => (container?.textContent?.includes('Đồng bộ realtime đang hoạt động. Dữ liệu đã đối soát.') ? true : null));
  }

  it('switches to List view, sorts and filters with STOMP sync, and persists USER/BOARD presets across reload', async () => {
    const harness = createStatefulHarness();
    await renderBoard();

    // Switch to List view
    const listTab = container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement;
    act(() => listTab.click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    // Filter by URGENT priority -> T-001 & T-002 match, T-003 filtered out
    const prioritySelect = container?.querySelector('select option[value="URGENT"]')?.parentElement as HTMLSelectElement;
    act(() => setSelectValue(prioritySelect, 'URGENT'));

    // Sort ascending by dueDate -> T-002 (Dec 16) before T-001 (Dec 22)
    const dueSort = container?.querySelector('[data-testid="list-sort-dueDate"]') as HTMLButtonElement;
    act(() => dueSort.click());

    const rowOrder = () => Array.from(container?.querySelectorAll('tbody tr') ?? [])
      .map((row) => row.getAttribute('data-testid'));
    expect(rowOrder()).toEqual([`board-list-row-${TASK_2}`, `board-list-row-${TASK_1}`]);

    // Remote STOMP BOARD_BULK_MUTATED updates a task title and refreshes without losing sort or filter state
    harness.tasksByCol.get(COL_TODO)![1].title = 'Optimize list view table (Synced)';
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
        type: 'BOARD_BULK_MUTATED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T07:05:00Z',
        correlationId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
        actorId: MEMBER_2,
        data: {
          taskId: null,
          columnId: null,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_TODO],
          changedFields: ['priority'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL', 'ARCHIVE_DRAWER'],
        },
      });
    });
    await waitFor(() => (container?.textContent?.includes('Optimize list view table (Synced)') ? true : null));
    expect(rowOrder()).toEqual([`board-list-row-${TASK_2}`, `board-list-row-${TASK_1}`]);

    // Save a BOARD preset with current URGENT filter
    const savePresetBtn = container?.querySelector('[data-testid="open-save-preset-button"]') as HTMLButtonElement;
    act(() => savePresetBtn.click());
    const nameInput = container?.querySelector('#filter-preset-name-input') as HTMLInputElement;
    const scopeSelect = container?.querySelector('#filter-preset-scope-select') as HTMLSelectElement;
    act(() => {
      setInputValue(nameInput, 'Khẩn cấp toàn bảng');
      setSelectValue(scopeSelect, 'BOARD');
    });
    const presetForm = container?.querySelector('[data-testid="save-preset-form"]') as HTMLFormElement;
    await act(async () => {
      presetForm.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    await waitFor(() => (container?.textContent?.includes('Khẩn cấp toàn bảng') ? true : null));

    // Switch back to Kanban -> priority filter preserved!
    const kanbanTab = container?.querySelector('[data-testid="board-view-tab-kanban"]') as HTMLButtonElement;
    act(() => kanbanTab.click());
    expect(container?.textContent).toContain('Fix auth token refresh');
    expect(container?.textContent).not.toContain('Write release notes');

    // Simulate full page reload (unmount + remount): saved preset reloads from server and restores criteria!
    act(() => root?.unmount());
    resetSyncConnection();
    root = createRoot(container!);
    await renderBoard();
    await waitFor(() => (container?.textContent?.includes('Khẩn cấp toàn bảng') ? true : null));
    // Initially unfiltered after reload (T-003 visible)
    expect(container?.textContent).toContain('Write release notes');

    // Click saved preset -> restores URGENT filter (T-003 hidden)
    const presetChip = Array.from(container?.querySelectorAll('[data-testid="filter-presets-bar"] button') ?? [])
      .find((btn) => btn.textContent?.includes('Khẩn cấp toàn bảng')) as HTMLButtonElement;
    act(() => presetChip.click());
    expect(container?.textContent).not.toContain('Write release notes');

    // Delete saved preset -> removed cleanly
    const deleteBtn = container?.querySelector('button[aria-label="Xóa bộ lọc Khẩn cấp toàn bảng"]') as HTMLButtonElement;
    await act(async () => deleteBtn.click());
    await waitFor(() => (!container?.textContent?.includes('Khẩn cấp toàn bảng') ? true : null));
  });

  it('executes bulk move with partial failure feedback and supports Undo toast within window', async () => {
    const harness = createStatefulHarness({ failThirdBulkItem: true });
    await renderBoard();

    const listTab = container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement;
    act(() => listTab.click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    // Select all 3 tasks
    const selectAll = container?.querySelector('[data-testid="list-select-all"]') as HTMLInputElement;
    act(() => selectAll.click());
    await waitFor(() => container?.querySelector('[data-testid="bulk-action-toolbar"]'));

    // Execute bulk MOVE to Done
    const colSelect = container?.querySelector('#bulk-move-column') as HTMLSelectElement;
    act(() => setSelectValue(colSelect, COL_DONE));
    const moveApply = container?.querySelector('[data-testid="bulk-move-apply"]') as HTMLButtonElement;
    await act(async () => moveApply.click());

    await waitFor(() => container?.querySelector('[data-testid="bulk-action-feedback"]'));
    expect(harness.bulkCalls).toHaveLength(1);
    expect(harness.bulkCalls[0]).toEqual({
      action: 'MOVE',
      taskIds: [TASK_1, TASK_2, TASK_3],
      destinationColumnId: COL_DONE,
    });
    expect(container?.querySelector('[data-testid="bulk-action-feedback"]')?.textContent)
      .toContain('Thành công 2/3 công việc. 1 công việc thất bại (đã được lưu trữ).');

    // Undo toast appears for the 2 moved tasks; clicking Undo reverts both to COL_TODO
    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());
    await waitFor(() => (container?.querySelector('[data-testid="undo-toast"]') === null ? true : null));
    expect(harness.moveCalls).toEqual([
      { taskId: TASK_1, columnId: COL_TODO, position: 0 },
      { taskId: TASK_2, columnId: COL_TODO, position: 1 },
    ]);
  });

  it('reconciles board state and displays Vietnamese warning when Undo receives 412 conflict', async () => {
    const harness = createStatefulHarness({ failUndoMoveWith412: true });
    await renderBoard();

    const listTab = container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement;
    act(() => listTab.click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    const checkOne = container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement;
    act(() => checkOne.click());
    const colSelect = await waitFor(() => container?.querySelector('#bulk-move-column') as HTMLSelectElement | null);
    act(() => setSelectValue(colSelect, COL_DONE));
    const moveApply = container?.querySelector('[data-testid="bulk-move-apply"]') as HTMLButtonElement;
    await act(async () => moveApply.click());

    const fetchesBeforeUndo = harness.getBoardFetchCount();
    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());

    const warning = await waitFor(() => container?.querySelector('[data-testid="board-action-warning"]'));
    expect(warning.textContent).toContain('Không thể hoàn tác vì công việc vừa được thay đổi bởi thao tác khác');
    await waitFor(() => (harness.getBoardFetchCount() > fetchesBeforeUndo ? true : null));
  });

  it('executes bulk assign, priority, and archive actions and restores archived tasks via Undo toast', async () => {
    const harness = createStatefulHarness();
    await renderBoard();

    const listTab = container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement;
    act(() => listTab.click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    // Select T-001 and T-002 -> bulk ASSIGN
    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement).click());
    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_2}"]`) as HTMLInputElement).click());
    const assignSelect = await waitFor(() => container?.querySelector('#bulk-assign-member') as HTMLSelectElement | null);
    act(() => setSelectValue(assignSelect, MEMBER_2));
    await act(async () => (container?.querySelector('[data-testid="bulk-assign-apply"]') as HTMLButtonElement).click());
    await waitFor(() => (harness.bulkCalls.length === 1 ? true : null));
    expect(harness.bulkCalls[0]).toEqual({
      action: 'ASSIGN',
      taskIds: [TASK_1, TASK_2],
      assigneeId: MEMBER_2,
    });

    // Re-select T-001 -> bulk PRIORITY (wait for previous sync reconciliation to unlock controls)
    await waitFor(() => (container?.textContent?.includes('Đồng bộ realtime đang hoạt động. Dữ liệu đã đối soát.') ? true : null));
    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement).click());
    const priorityBulk = await waitFor(() => container?.querySelector('#bulk-priority-select') as HTMLSelectElement | null);
    act(() => setSelectValue(priorityBulk, 'HIGH'));
    const priorityApply = await waitFor(() => {
      const btn = container?.querySelector('[data-testid="bulk-priority-apply"]') as HTMLButtonElement | null;
      return btn && !btn.disabled ? btn : null;
    });
    await act(async () => priorityApply.click());
    await waitFor(() => (harness.bulkCalls.length === 2 ? true : null));
    expect(harness.bulkCalls[1]).toEqual({
      action: 'PRIORITY',
      taskIds: [TASK_1],
      priority: 'HIGH',
    });

    // Re-select T-001 -> bulk ARCHIVE -> click Undo toast -> sends ARCHIVE with archived: false
    await waitFor(() => (container?.textContent?.includes('Đồng bộ realtime đang hoạt động. Dữ liệu đã đối soát.') ? true : null));
    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement).click());
    const archiveApply = await waitFor(() => {
      const btn = container?.querySelector('[data-testid="bulk-archive-apply"]') as HTMLButtonElement | null;
      return btn && !btn.disabled ? btn : null;
    });
    await act(async () => archiveApply.click());
    await waitFor(() => (harness.bulkCalls.length === 3 ? true : null));
    expect(harness.bulkCalls[2]).toEqual({
      action: 'ARCHIVE',
      taskIds: [TASK_1],
      archived: true,
    });

    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());
    await waitFor(() => (harness.bulkCalls.length === 4 ? true : null));
    expect(harness.bulkCalls[3]).toEqual({
      action: 'ARCHIVE',
      taskIds: [TASK_1],
      archived: false,
    });
    await waitFor(() => (container?.querySelector('[data-testid="undo-toast"]') === null ? true : null));
  });
});
