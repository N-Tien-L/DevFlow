// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useNavigate } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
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
  useDraggable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false }),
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
const BOARD_2_ID = '22222222-2222-4222-8222-222222222223';
const COL_TODO = '33333333-3333-4333-8333-333333333331';
const COL_IN_PROGRESS = '33333333-3333-4333-8333-333333333333';
const COL_DONE = '33333333-3333-4333-8333-333333333332';
const COL_B2_TODO = '33333333-3333-4333-8333-333333333334';
const TASK_1 = '44444444-4444-4444-8444-444444444441';
const TASK_2 = '44444444-4444-4444-8444-444444444442';
const TASK_3 = '44444444-4444-4444-8444-444444444443';
const TASK_B2_1 = '44444444-4444-4444-8444-444444444499';
const USER_ID = '55555555-5555-4555-8555-555555555551';
const MEMBER_2 = '55555555-5555-4555-8555-555555555552';

let triggerNavigate: ((to: string) => void) | null = null;
function NavigateBridge() {
  const nav = useNavigate();
  triggerNavigate = (to: string) => nav(to);
  return null;
}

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

  beforeAll(async () => {
    // Pre-warm the lazy TaskDetailModal chunk outside individual test timeouts under parallel Vitest load.
    await import('../components/board/TaskDetailModal');
  }, 15_000);

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;
    triggerNavigate = null;

    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() {
        this.setAttribute('open', '');
      };
    }
    if (!HTMLDialogElement.prototype.close) {
      HTMLDialogElement.prototype.close = function close() {
        this.removeAttribute('open');
      };
    }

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

  function createStatefulHarness(options?: {
    failUndoMoveWith412?: boolean;
    failThirdBulkItem?: boolean;
    hangFirstBulkRequest?: boolean;
    largeMultiColumnBoard?: boolean;
    /** One page more than the board reads in one go. */
    pagesBeyondLimit?: boolean;
    /** The last column answers only after this. */
    doneColumnHeldUntil?: Promise<void>;
  }) {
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
      [COL_IN_PROGRESS, []],
      [COL_DONE, []],
      [
        COL_B2_TODO,
        [
          {
            id: TASK_B2_1,
            taskKey: 'T-099',
            columnId: COL_B2_TODO,
            title: 'Board Two Task',
            priority: 'MEDIUM',
            assigneeId: USER_ID,
            dueDate: null,
            position: 0,
            statusCategory: 'TODO',
            updatedAt: '2026-12-13T00:00:00Z',
            labels: [],
            issueType: 'TASK',
            storyPoints: 2,
          },
        ],
      ],
    ]);

    if (options?.largeMultiColumnBoard) {
      const extraTodo: TaskListItem[] = [];
      for (let i = 0; i < 4; i += 1) {
        extraTodo.push({
          id: `44444444-4444-4444-8444-44444444010${i}`,
          taskKey: `T-10${i + 1}`,
          columnId: COL_TODO,
          title: `Todo Bulk ${i + 1}`,
          priority: 'MEDIUM',
          assigneeId: null,
          dueDate: null,
          position: i,
          statusCategory: 'TODO',
          updatedAt: '2026-12-13T00:00:00Z',
          labels: [],
          issueType: 'TASK',
          storyPoints: 2,
        });
      }
      const extraProg: TaskListItem[] = [];
      for (let i = 0; i < 3; i += 1) {
        extraProg.push({
          id: `44444444-4444-4444-8444-44444444020${i}`,
          taskKey: `T-20${i + 1}`,
          columnId: COL_IN_PROGRESS,
          title: `InProg Bulk ${i + 1}`,
          priority: 'HIGH',
          assigneeId: null,
          dueDate: null,
          position: i,
          statusCategory: 'IN_PROGRESS',
          updatedAt: '2026-12-13T00:00:00Z',
          labels: [],
          issueType: 'FEATURE',
          storyPoints: 3,
        });
      }
      tasksByCol.set(COL_TODO, extraTodo);
      tasksByCol.set(COL_IN_PROGRESS, extraProg);
    }

    let presets: BoardFilterPreset[] = [];
    let presetCounter = 0;
    const bulkCalls: BoardBulkActionRequest[] = [];
    const bulkSignals: Array<AbortSignal | undefined> = [];
    const moveCalls: Array<{ taskId: string; columnId: string; position: number }> = [];
    const archiveCalls: Array<{ taskId: string; method: string; ifMatch: string | undefined }> = [];
    let boardFetchCount = 0;
    let firstBulkHung = false;

    const boardResponse: BoardResponse = {
      id: BOARD_ID,
      workspaceId: WS_ID,
      name: 'Wave 2 Board',
      description: null,
      archived: false,
      createdAt: '2026-12-01T00:00:00Z',
      updatedAt: '2026-12-01T00:00:00Z',
      columns: options?.largeMultiColumnBoard
        ? [
            { id: COL_TODO, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: COL_IN_PROGRESS, boardId: BOARD_ID, name: 'In Progress', position: 1, statusCategory: 'IN_PROGRESS', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: COL_DONE, boardId: BOARD_ID, name: 'Done', position: 2, statusCategory: 'DONE', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
          ]
        : [
            { id: COL_TODO, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: COL_DONE, boardId: BOARD_ID, name: 'Done', position: 1, statusCategory: 'DONE', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
          ],
    };

    const board2Response: BoardResponse = {
      id: BOARD_2_ID,
      workspaceId: WS_ID,
      name: 'Second Board',
      description: null,
      archived: false,
      createdAt: '2026-12-02T00:00:00Z',
      updatedAt: '2026-12-02T00:00:00Z',
      columns: [
        { id: COL_B2_TODO, boardId: BOARD_2_ID, name: 'Backlog', position: 0, statusCategory: 'TODO', createdAt: '2026-12-02T00:00:00Z', updatedAt: '2026-12-02T00:00:00Z' },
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
        return { items: [boardResponse, board2Response], page: 0, size: 100, totalElements: 2, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        boardFetchCount += 1;
        return boardResponse;
      }
      if (path === `/api/v1/boards/${BOARD_2_ID}`) {
        boardFetchCount += 1;
        return board2Response;
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels` || path === `/api/v1/boards/${BOARD_2_ID}/labels`) {
        return [];
      }
      if ((path === `/api/v1/boards/${BOARD_ID}/filter-presets` || path === `/api/v1/boards/${BOARD_2_ID}/filter-presets`) && method === 'GET') {
        return { boardId: path.includes(BOARD_2_ID) ? BOARD_2_ID : BOARD_ID, presets };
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
      for (const colId of [COL_TODO, COL_IN_PROGRESS, COL_DONE, COL_B2_TODO]) {
        if (path.startsWith(`/api/v1/columns/${colId}/tasks`)) {
          const items = tasksByCol.get(colId) ?? [];
          if (colId === COL_DONE) await options?.doneColumnHeldUntil;
          if (options?.pagesBeyondLimit && colId === COL_TODO) {
            const page = Number(new URLSearchParams(path.split('?')[1]).get('page'));
            return { items: page === 0 ? items : [], page, size: 100, totalElements: 5001, totalPages: 51 };
          }
          return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
        }
      }
      if (path === `/api/v1/tasks/${TASK_1}` && method === 'GET') {
        return {
          id: TASK_1,
          taskKey: 'T-001',
          boardId: BOARD_ID,
          workspaceId: WS_ID,
          columnId: COL_TODO,
          title: 'Fix auth token refresh',
          description: 'Chi tiết task',
          priority: 'URGENT',
          assigneeId: USER_ID,
          dueDate: '2026-12-22T00:00:00Z',
          position: 0,
          statusCategory: 'TODO',
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-13T00:00:00Z',
          version: 3,
          archived: false,
          archivedAt: null,
          archivedBy: null,
          labels: [],
          issueType: 'BUG',
          storyPoints: 5,
        };
      }
      if (path === `/api/v1/tasks/${TASK_1}/archive` && (method === 'PUT' || method === 'DELETE')) {
        const headers = init?.headers as Record<string, string> | undefined;
        archiveCalls.push({ taskId: TASK_1, method, ifMatch: headers?.['If-Match'] });
        const archived = method === 'PUT';
        return {
          id: TASK_1,
          taskKey: 'T-001',
          boardId: BOARD_ID,
          workspaceId: WS_ID,
          columnId: COL_TODO,
          title: 'Fix auth token refresh',
          description: 'Chi tiết task',
          priority: 'URGENT',
          assigneeId: USER_ID,
          dueDate: '2026-12-22T00:00:00Z',
          position: 0,
          statusCategory: 'TODO',
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-13T00:00:00Z',
          version: archived ? 4 : 5,
          archived,
          archivedAt: archived ? '2026-12-13T07:10:00Z' : null,
          archivedBy: archived ? USER_ID : null,
          labels: [],
          issueType: 'BUG',
          storyPoints: 5,
        };
      }
      if (path.startsWith(`/api/v1/tasks/${TASK_1}/comments`) || path.startsWith(`/api/v1/tasks/${TASK_1}/activity`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === `/api/v1/tasks/${TASK_1}/links`) {
        return { taskId: TASK_1, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === `/api/v1/tasks/${TASK_1}/checklist-items`) {
        return [];
      }
      if (path === `/api/v1/tasks/${TASK_1}/watchers`) {
        return { taskId: TASK_1, watcherCount: 0, watching: false, watcherIds: [] };
      }
      if (path === `/api/v1/tasks/${TASK_1}/attachments`) {
        return { items: [], workspaceUsedBytes: 0, workspaceQuotaBytes: 1000000, maxFileBytes: 100000, maxAttachmentsPerTask: 10 };
      }
      if ((path === `/api/v1/boards/${BOARD_ID}/bulk-actions` || path === `/api/v1/boards/${BOARD_2_ID}/bulk-actions`) && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as BoardBulkActionRequest;
        bulkCalls.push(body);
        bulkSignals.push(init?.signal ?? undefined);
        if (options?.hangFirstBulkRequest && !firstBulkHung) {
          firstBulkHung = true;
          return new Promise(() => undefined);
        }
        const results = body.taskIds.map((taskId, index) => {
          if (options?.failThirdBulkItem && index === 2) {
            return { taskId, status: 'FAILED' as const, errorCode: 'TASK_ARCHIVED', message: 'Archived' };
          }
          if (body.action === 'MOVE' && body.destinationColumnId) {
            for (const list of tasksByCol.values()) {
              const idx = list.findIndex((item) => item.id === taskId);
              if (idx >= 0) {
                const [moved] = list.splice(idx, 1);
                moved.columnId = body.destinationColumnId;
                moved.statusCategory = body.destinationColumnId === COL_DONE ? 'DONE' : 'TODO';
                const dest = tasksByCol.get(body.destinationColumnId);
                if (dest) dest.push(moved);
                break;
              }
            }
          }
          return { taskId, status: 'SUCCEEDED' as const, errorCode: null, message: null };
        });
        const succeededCount = results.filter((item) => item.status === 'SUCCEEDED').length;
        return {
          boardId: path.includes(BOARD_2_ID) ? BOARD_2_ID : BOARD_ID,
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

    return { tasksByCol, bulkCalls, bulkSignals, moveCalls, archiveCalls, getBoardFetchCount: () => boardFetchCount };
  }

  // The bulk actions are one choice with a preview, so a test picks the action and its target and confirms.
  async function prepareBulk(action: 'MOVE' | 'ASSIGN' | 'PRIORITY' | 'ARCHIVE', target?: string) {
    const select = await waitFor(() => {
      const element = container?.querySelector('#bulk-action') as HTMLSelectElement | null;
      return element && !element.disabled ? element : null;
    });
    act(() => setSelectValue(select, action));
    const targetId = { MOVE: '#bulk-move-column', ASSIGN: '#bulk-assign-member', PRIORITY: '#bulk-priority-select', ARCHIVE: '' }[action];
    if (targetId) act(() => setSelectValue(container?.querySelector(targetId) as HTMLSelectElement, target!));
    act(() => (container?.querySelector('[data-testid="bulk-preview"]') as HTMLButtonElement).click());
    return waitFor(() => {
      const button = container?.querySelector(`[data-testid="bulk-${action.toLowerCase()}-apply"]`) as HTMLButtonElement | null;
      return button && !button.disabled ? button : null;
    });
  }

  async function renderBoard(initialTaskText = 'Fix auth token refresh') {
    await act(async () => {
      root?.render(
        <StrictMode>
          <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
            <NavigateBridge />
            <Routes>
              <Route path="/boards/:boardId" element={<BoardPage />} />
            </Routes>
          </MemoryRouter>
        </StrictMode>,
      );
    });
    await waitFor(() => container?.querySelector('[data-testid="board-view-switcher"]'));
    await waitFor(() => (container?.textContent?.includes(initialTaskText) ? true : null));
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
    const moveApply = await prepareBulk('MOVE', COL_DONE);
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
    const moveApply = await prepareBulk('MOVE', COL_DONE);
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
    const assignApply = await prepareBulk('ASSIGN', MEMBER_2);
    await act(async () => assignApply.click());
    await waitFor(() => (harness.bulkCalls.length === 1 ? true : null));
    expect(harness.bulkCalls[0]).toEqual({
      action: 'ASSIGN',
      taskIds: [TASK_1, TASK_2],
      assigneeId: MEMBER_2,
    });

    // Re-select T-001 -> bulk PRIORITY (wait for previous sync reconciliation to unlock controls)
    await waitFor(() => (container?.textContent?.includes('Đồng bộ realtime đang hoạt động. Dữ liệu đã đối soát.') ? true : null));
    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement).click());
    const priorityApply = await prepareBulk('PRIORITY', 'HIGH');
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
    const archiveApply = await prepareBulk('ARCHIVE');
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

  it('closes TaskDetailModal on single archive so UndoToast is interactive and restores the task with If-Match', async () => {
    const harness = createStatefulHarness();
    await renderBoard();

    // Open TaskDetailModal from Kanban card
    const cardButton = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Fix auth token refresh')) as HTMLButtonElement;
    act(() => cardButton.click());
    await waitFor(() => container?.querySelector('dialog[open]'));

    // Click "Lưu trữ thẻ" inside the modal
    const archiveButton = await waitFor(() => (
      Array.from(container?.querySelectorAll('dialog button') ?? [])
        .find((btn) => btn.textContent?.includes('Lưu trữ thẻ')) as HTMLButtonElement | undefined
    ));
    await act(async () => archiveButton.click());

    // B1: modal closes immediately so UndoToast is never trapped behind dialog top-layer backdrop
    await waitFor(() => (container?.querySelector('dialog[open]') === null ? true : null));
    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());
    await waitFor(() => (container?.querySelector('[data-testid="undo-toast"]') === null ? true : null));

    expect(harness.archiveCalls).toEqual([
      { taskId: TASK_1, method: 'PUT', ifMatch: `"task-${TASK_1}-v3"` },
      { taskId: TASK_1, method: 'DELETE', ifMatch: `"task-${TASK_1}-v4"` },
    ]);
  });

  it('supports SINGLE_MOVE Undo after moving a card from Kanban menu', async () => {
    const harness = createStatefulHarness();
    await renderBoard();

    const moveSelect = await waitFor(
      () => container?.querySelector(`#move-task-${TASK_1}`) as HTMLSelectElement | null,
    );
    await act(async () => setSelectValue(moveSelect, COL_DONE));

    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());
    await waitFor(() => (container?.querySelector('[data-testid="undo-toast"]') === null ? true : null));

    expect(harness.moveCalls).toEqual([
      { taskId: TASK_1, columnId: COL_DONE, position: 0 },
      { taskId: TASK_1, columnId: COL_TODO, position: 0 },
    ]);
  });

  it('aborts in-flight bulk action and resets bulkBusy cleanly when switching boards', async () => {
    const harness = createStatefulHarness({ hangFirstBulkRequest: true });
    await renderBoard();

    act(() => (container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement).click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    act(() => (container?.querySelector(`[data-testid="list-select-${TASK_1}"]`) as HTMLInputElement).click());
    const archiveApply = await prepareBulk('ARCHIVE');
    act(() => archiveApply.click());
    await waitFor(() => (harness.bulkCalls.length === 1 ? true : null));
    expect(harness.bulkSignals[0]?.aborted).toBe(false);

    // Navigate to Board 2 while Board 1 bulk request is still in flight
    await act(async () => triggerNavigate?.(`/boards/${BOARD_2_ID}?view=list`));
    await waitFor(() => (container?.textContent?.includes('Board Two Task') ? true : null));
    await waitFor(() => (container?.textContent?.includes('Đồng bộ realtime đang hoạt động. Dữ liệu đã đối soát.') ? true : null));
    expect(harness.bulkSignals[0]?.aborted).toBe(true);

    // B2: bulkBusy must be reset so Board 2 bulk actions work cleanly
    const checkB2 = container?.querySelector(`[data-testid="list-select-${TASK_B2_1}"]`) as HTMLInputElement;
    expect(checkB2.disabled).toBe(false);
    act(() => checkB2.click());
    const archiveB2 = await prepareBulk('ARCHIVE');
    await act(async () => archiveB2.click());
    await waitFor(() => (harness.bulkCalls.length === 2 ? true : null));
    expect(harness.bulkCalls[1]).toEqual({
      action: 'ARCHIVE',
      taskIds: [TASK_B2_1],
      archived: true,
    });
  });

  it('groups large BULK_MOVE Undo (> 5 tasks) by source column and prunes hidden tasks on filter change', async () => {
    const harness = createStatefulHarness({ largeMultiColumnBoard: true });
    await renderBoard('Todo Bulk 1');

    act(() => (container?.querySelector('[data-testid="board-view-tab-list"]') as HTMLButtonElement).click());
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    // Select all 7 tasks across COL_TODO (4) and COL_IN_PROGRESS (3), which are on two pages
    act(() => (container?.querySelector('[data-testid="list-select-all"]') as HTMLInputElement).click());
    act(() => (container?.querySelector('button[aria-label="Trang sau"]') as HTMLButtonElement).click());
    act(() => (container?.querySelector('[data-testid="list-select-all"]') as HTMLInputElement).click());
    await waitFor(() => container?.querySelector('[data-testid="bulk-action-toolbar"]'));

    // W1: Filter to HIGH priority (only 3 InProg tasks match) -> hidden 4 Todo tasks pruned from selection!
    const priorityFilter = container?.querySelector('select option[value="HIGH"]')?.parentElement as HTMLSelectElement;
    act(() => setSelectValue(priorityFilter, 'HIGH'));
    await waitFor(() => (container?.querySelector('[data-testid="bulk-action-toolbar"]')?.textContent?.includes('Đã chọn 3 công việc') ? true : null));

    // Clear filter and re-select all 7 tasks -> bulk MOVE all 7 to COL_DONE
    act(() => setSelectValue(priorityFilter, ''));
    await waitFor(() => (container?.textContent?.includes('Todo Bulk 1') ? true : null));
    act(() => (container?.querySelector('[data-testid="list-select-all"]') as HTMLInputElement).click());
    await waitFor(() => (container?.querySelector('[data-testid="bulk-action-toolbar"]')?.textContent?.includes('Đã chọn 7 công việc') ? true : null));

    const moveApply = await prepareBulk('MOVE', COL_DONE);
    await act(async () => moveApply.click());
    await waitFor(() => (harness.bulkCalls.length === 1 ? true : null));

    // W3: Clicking Undo on 7 moved tasks groups into 2 bulk MOVE calls (one per source column), ZERO individual PATCH /move calls!
    const undoBtn = await waitFor(
      () => container?.querySelector('[data-testid="undo-toast-action"]') as HTMLButtonElement | null,
    );
    await act(async () => undoBtn.click());
    await waitFor(() => (harness.bulkCalls.length === 3 ? true : null));
    await waitFor(() => (container?.querySelector('[data-testid="undo-toast"]') === null ? true : null));

    expect(harness.moveCalls).toHaveLength(0);
    const undoBulkMoves = harness.bulkCalls.slice(1);
    expect(undoBulkMoves).toHaveLength(2);
    expect(undoBulkMoves.find((call) => call.destinationColumnId === COL_TODO)?.taskIds).toHaveLength(4);
    expect(undoBulkMoves.find((call) => call.destinationColumnId === COL_IN_PROGRESS)?.taskIds).toHaveLength(3);
  });

  it('says that tasks are missing only until the rest is loaded', async () => {
    createStatefulHarness({ pagesBeyondLimit: true });
    await renderBoard();
    const says = () => container?.textContent?.includes('Board chưa tải đủ công việc');
    await waitFor(() => (says() ? true : null));
    const more = await waitFor(() => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent?.includes('Tải tiếp') && !item.disabled));
    await act(async () => more.click());
    await waitFor(() => (says() ? null : true));
  });

  it('does not say that tasks are missing when the first sync has loaded all of them', async () => {
    let release: () => void = () => undefined;
    createStatefulHarness({ doneColumnHeldUntil: new Promise<void>((resolve) => { release = resolve; }) });
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes>
            <Route path="/boards/:boardId" element={<BoardPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    // The first sync takes over from the first load, whose columns are not complete then.
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 200)));
    release();
    let said = false;
    for (let round = 0; round < 30; round += 1) {
      await settle();
      said ||= Boolean(container?.textContent?.includes('Board chưa tải đủ công việc'));
    }
    expect(container?.textContent).toContain('Fix auth token refresh');
    expect(said).toBe(false);
  });
});
