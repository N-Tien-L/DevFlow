// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../types/board';
import { I18nProvider } from '../i18n/I18nProvider';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import type { BoardResponse, ColumnResponse, TaskDetail, TaskListItem } from '../types/board';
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

const WS_1 = '11111111-1111-4111-8111-111111111111';
const WS_2 = '11111111-1111-4111-8111-222222222222';
const BOARD_1 = '22222222-2222-4222-8222-222222222222';
const BOARD_NEW = '22222222-2222-4222-8222-333333333333';
const COL_1 = '33333333-3333-4333-8333-333333333333';
const TASK_NEW = '44444444-4444-4444-8444-444444444444';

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

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function findButton(root: HTMLElement | null, label: string) {
  return Array.from(root?.querySelectorAll('button') ?? []).find((button) =>
    button.textContent?.replace(/\s+/g, ' ').trim().includes(label),
  ) as HTMLButtonElement | undefined;
}

function LocationProbe({ onChange }: { onChange(url: string): void }) {
  const location = useLocation();
  onChange(`${location.pathname}${location.search}`);
  return null;
}

describe('BoardPage CRUD integration', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;
  let currentUrl = '';

  beforeAll(async () => {
    // Pre-warm the lazy TaskDetailModal chunk outside individual test timeouts under parallel Vitest load.
    await import('../components/board/TaskDetailModal');
  }, 15_000);

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;
    currentUrl = '';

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

  function mockAuthRequest(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'tien@devflow.vn', fullName: 'Tiến Lâm', avatarUrl: null },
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
    return request;
  }

  async function renderAt(initialEntry: string) {
    await act(async () => {
      root?.render(
        <I18nProvider>
          <MemoryRouter initialEntries={[initialEntry]}>
            <LocationProbe onChange={(url) => { currentUrl = url; }} />
            <Routes>
              <Route path="/boards" element={<BoardPage />} />
              <Route path="/boards/:boardId" element={<BoardPage />} />
            </Routes>
          </MemoryRouter>
        </I18nProvider>,
      );
    });
    await settle();
  }

  it('lets a workspace member create a board with 4 default columns from an empty workspace', async () => {
    const boardsByWorkspace = new Map<string, BoardResponse[]>();
    boardsByWorkspace.set(WS_1, []);
    const boardsById = new Map<string, BoardResponse>();
    let colCounter = 0;

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        const items = boardsByWorkspace.get(WS_1) ?? [];
        return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
      }
      if (path === '/api/v1/boards' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { workspaceId: string; name: string; description?: string | null };
        const created: BoardResponse = {
          id: BOARD_NEW,
          workspaceId: body.workspaceId,
          name: body.name,
          description: body.description ?? null,
          archived: false,
          createdAt: '2026-12-11T08:00:00Z',
          updatedAt: '2026-12-11T08:00:00Z',
          columns: [],
        };
        boardsById.set(created.id, created);
        boardsByWorkspace.set(body.workspaceId, [created]);
        return created;
      }
      if (path === `/api/v1/boards/${BOARD_NEW}/columns` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { name: string; statusCategory: ColumnResponse['statusCategory'] };
        const col: ColumnResponse = {
          id: `33333333-3333-4333-8333-00000000000${++colCounter}`,
          boardId: BOARD_NEW,
          name: body.name,
          position: colCounter - 1,
          statusCategory: body.statusCategory,
          createdAt: '2026-12-11T08:00:00Z',
          updatedAt: '2026-12-11T08:00:00Z',
        };
        const board = boardsById.get(BOARD_NEW);
        if (board) board.columns = [...board.columns, col];
        return col;
      }
      if (path === `/api/v1/boards/${BOARD_NEW}`) {
        return boardsById.get(BOARD_NEW);
      }
      if (path === `/api/v1/boards/${BOARD_NEW}/presence`) {
        return { boardId: BOARD_NEW, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/tasks?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_1, items: [] };
      }
      return {};
    });

    await renderAt(`/boards?workspace=${WS_1}`);

    expect(container?.textContent).toContain('Workspace này chưa có board nào');
    expect(container?.textContent).not.toContain('đợi quản trị viên');

    const createCta = findButton(container, 'Tạo board mới');
    expect(createCta).toBeDefined();

    await act(async () => {
      createCta?.click();
    });
    await settle();

    const nameInput = container?.querySelector<HTMLInputElement>('#create-board-name');
    expect(nameInput).not.toBeNull();
    await act(async () => {
      setNativeValue(nameInput as HTMLInputElement, 'Sprint Alpha');
    });

    const dialog = container?.querySelector('dialog[open]');
    const submitBtn = dialog?.querySelector<HTMLButtonElement>('button[type="submit"]');
    await act(async () => {
      submitBtn?.click();
    });
    await settle();
    await settle();

    expect(currentUrl).toBe(`/boards/${BOARD_NEW}`);
    expect(colCounter).toBe(4);
    expect(container?.textContent).toContain('Sprint Alpha');
    expect(container?.textContent).toContain('Cần làm');
    expect(container?.textContent).toContain('Hoàn thành');
  });

  it('seeds 4 default columns from the empty-board 1-click preset button', async () => {
    const board: BoardResponse = {
      id: BOARD_1,
      workspaceId: WS_1,
      name: 'Board Trống',
      description: null,
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [],
    };
    let colCounter = 0;

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'MEMBER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [board], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}`) {
        return board;
      }
      if (path === `/api/v1/boards/${BOARD_1}/columns` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { name: string; statusCategory: ColumnResponse['statusCategory'] };
        const created: ColumnResponse = {
          id: `33333333-3333-4333-8333-10000000000${++colCounter}`,
          boardId: BOARD_1,
          name: body.name,
          position: colCounter - 1,
          statusCategory: body.statusCategory,
          createdAt: '2026-12-11T08:00:00Z',
          updatedAt: '2026-12-11T08:00:00Z',
        };
        board.columns = [...board.columns, created];
        return created;
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/tasks?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_1, items: [] };
      }
      return {};
    });

    await renderAt(`/boards/${BOARD_1}`);

    expect(container?.textContent).toContain('Board này chưa có cột nào');
    const presetBtn = findButton(container, 'Tạo nhanh 4 cột mặc định');
    expect(presetBtn).toBeDefined();

    await act(async () => {
      presetBtn?.click();
    });
    await settle();

    expect(colCounter).toBe(4);
    expect(container?.textContent).toContain('Cần làm');
    expect(container?.textContent).toContain('Đang làm');
    expect(container?.textContent).toContain('Chờ duyệt');
    expect(container?.textContent).toContain('Hoàn thành');
    expect(findButton(container, 'Thêm cột')).toBeDefined();
  });

  it('creates a task from column footer without duplicating on STOMP echo and deletes it via TaskDetailModal', async () => {
    const tasks: TaskListItem[] = [];
    const board: BoardResponse = {
      id: BOARD_1,
      workspaceId: WS_1,
      name: 'Sprint 5',
      description: null,
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [
        { id: COL_1, boardId: BOARD_1, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z' },
      ],
    };

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members`)) {
        return { items: [{ userId: 'u-1', fullName: 'Tiến Lâm', avatarUrl: null }], page: 0, size: 20, totalElements: 1, totalPages: 1 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [board], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}`) {
        return board;
      }
      if (path.startsWith(`/api/v1/columns/${COL_1}/tasks`) && method === 'GET') {
        return { items: [...tasks], page: 0, size: 100, totalElements: tasks.length, totalPages: 1 };
      }
      if (path === `/api/v1/columns/${COL_1}/tasks` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { title: string; priority?: TaskListItem['priority'] };
        const created: TaskListItem = {
          id: TASK_NEW,
          taskKey: 'T-101',
          columnId: COL_1,
          title: body.title,
          priority: body.priority ?? 'MEDIUM',
          assigneeId: null,
          dueDate: null,
          position: tasks.length,
          statusCategory: 'TODO',
          labels: [],
          updatedAt: '2026-12-11T08:10:00Z',
        };
        tasks.push(created);
        return created;
      }
      if (path === `/api/v1/tasks/${TASK_NEW}` && method === 'GET') {
        const detail: TaskDetail = {
          ...tasks[0],
          boardId: BOARD_1,
          workspaceId: WS_1,
          description: null,
          createdAt: '2026-12-11T08:10:00Z',
          version: 1,
          archived: false,
          archivedAt: null,
          archivedBy: null,
        };
        return detail;
      }
      if (path.startsWith(`/api/v1/tasks/${TASK_NEW}/comments`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}/links`) {
        return { taskId: TASK_NEW, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}/checklist-items`) {
        return [];
      }
      if (path === `/api/v1/tasks/${TASK_NEW}/watchers`) {
        return { taskId: TASK_NEW, watcherCount: 0, watching: false, watcherIds: [] };
      }
      if (path.startsWith(`/api/v1/tasks/${TASK_NEW}/activity`)) {
        return { items: [], page: 0, size: 15, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/gitci/tasks/${TASK_NEW}`)) {
        return { taskId: TASK_NEW, commits: [], pullRequests: [], ciRuns: [] };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}` && method === 'DELETE') {
        tasks.splice(0, tasks.length);
        return undefined;
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_1, items: [] };
      }
      return {};
    });

    await renderAt(`/boards/${BOARD_1}`);

    const addTaskBtn = findButton(container, 'Thêm công việc');
    expect(addTaskBtn).toBeDefined();

    await act(async () => {
      addTaskBtn?.click();
    });
    await settle();

    const dialog = container?.querySelector('dialog[open]');
    const titleInput = dialog?.querySelector<HTMLInputElement>('input[required]');
    await act(async () => {
      setNativeValue(titleInput as HTMLInputElement, 'Triển khai UI tạo board');
    });
    await act(async () => {
      dialog?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    // Deliver STOMP echo for CARD_CREATED and assert task appears exactly once
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: '99999999-9999-4999-8999-999999999999',
        type: 'CARD_CREATED',
        boardId: BOARD_1,
        occurredAt: '2026-12-11T08:10:01Z',
        correlationId: '88888888-8888-4888-8888-888888888888',
        actorId: 'u-1',
        data: {
          taskId: TASK_NEW,
          columnId: COL_1,
          sourceColumnId: null,
          destinationColumnId: COL_1,
          fromPosition: null,
          toPosition: 0,
          affectedColumnIds: [COL_1],
          changedFields: ['title'],
          refresh: ['TASK_LISTS'],
        },
      });
    });
    // Wait for BoardPage's 250ms throttled reconciliation batch to complete so syncBlocked clears
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 320)));

    const matches = (container?.textContent ?? '').match(/Triển khai UI tạo board/g) ?? [];
    expect(matches.length).toBe(1);

    // Open TaskDetailModal by clicking the task card and delete it
    const taskCardBtn = container?.querySelector<HTMLButtonElement>('button[aria-label^="Mở chi tiết T-101"]');
    expect(taskCardBtn).not.toBeNull();
    await act(async () => {
      taskCardBtn?.click();
    });
    await settle();
    await settle();

    const deleteTrigger = await waitFor(
      () => container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]'),
    );
    await act(async () => {
      deleteTrigger.click();
    });
    await settle();

    const confirmAlert = container?.querySelector('[role="alertdialog"]');
    expect(confirmAlert).not.toBeNull();
    const confirmDeleteBtn = findButton(confirmAlert as HTMLElement, 'Xóa công việc');
    expect(confirmDeleteBtn).toBeDefined();
    await act(async () => {
      confirmDeleteBtn?.click();
    });
    await settle();

    expect(container?.textContent).not.toContain('Triển khai UI tạo board');
  });

  it('archives, restores, and deletes a board via BoardSettingsModal while staying in the same workspace', async () => {
    let boardState: BoardResponse | null = {
      id: BOARD_1,
      workspaceId: WS_2,
      name: 'Mobile Release',
      description: 'Kế hoạch phát hành',
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [
        { id: COL_1, boardId: BOARD_1, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z' },
      ],
    };

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [
          { id: WS_1, name: 'Workspace Một', slug: 'ws-1', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
          { id: WS_2, name: 'Workspace Hai', slug: 'ws-2', role: 'OWNER', createdAt: '2026-12-02T00:00:00Z' },
        ];
      }
      if (path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_2}/boards`)) {
        const items = boardState ? [boardState] : [];
        return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'GET') {
        return boardState;
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'PATCH') {
        const patch = JSON.parse(String(init?.body)) as { archived?: boolean };
        if (boardState && patch.archived !== undefined) {
          boardState = { ...boardState, archived: patch.archived, updatedAt: new Date().toISOString() };
        }
        return boardState;
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'DELETE') {
        boardState = null;
        return undefined;
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/tasks?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_2, items: [] };
      }
      return {};
    });

    await renderAt(`/boards/${BOARD_1}`);

    expect(findButton(container, 'Thêm cột')).toBeDefined();
    expect(findButton(container, 'Thêm công việc')).toBeDefined();

    // Open BoardSettingsModal and archive
    await act(async () => {
      findButton(container, 'Cài đặt board')?.click();
    });
    await settle();

    await act(async () => {
      findButton(container?.querySelector('dialog[open]') ?? null, 'Lưu trữ board')?.click();
    });
    await settle();

    // Archived board hides + Thêm cột & + Thêm công việc
    expect(findButton(container, 'Thêm cột')).toBeUndefined();
    expect(findButton(container, 'Thêm công việc')).toBeUndefined();

    // Restore board
    await act(async () => {
      findButton(container?.querySelector('dialog[open]') ?? null, 'Khôi phục board')?.click();
    });
    await settle();

    expect(findButton(container, 'Thêm cột')).toBeDefined();
    expect(findButton(container, 'Thêm công việc')).toBeDefined();

    // Delete board by typing exact name
    const confirmInput = container?.querySelector<HTMLInputElement>('#board-settings-confirm-name');
    expect(confirmInput).not.toBeNull();
    await act(async () => {
      setNativeValue(confirmInput as HTMLInputElement, 'Mobile Release');
    });
    await act(async () => {
      findButton(container?.querySelector('dialog[open]') ?? null, 'Xóa board vĩnh viễn')?.click();
    });
    await settle();
    await settle();

    expect(currentUrl).toBe(`/boards?workspace=${WS_2}`);
    expect(container?.textContent).toContain('Workspace Hai');
    expect(container?.textContent).toContain('Workspace này chưa có board nào');
  });

  it('preserves partial column creation warning across loadBoard and STOMP sync and lets the user dismiss it', async () => {
    const boardsByWorkspace = new Map<string, BoardResponse[]>();
    boardsByWorkspace.set(WS_1, []);
    const boardsById = new Map<string, BoardResponse>();
    let colAttempts = 0;

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        const items = boardsByWorkspace.get(WS_1) ?? [];
        return { items, page: 0, size: 100, totalElements: items.length, totalPages: 1 };
      }
      if (path === '/api/v1/boards' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { workspaceId: string; name: string };
        const created: BoardResponse = {
          id: BOARD_NEW,
          workspaceId: body.workspaceId,
          name: body.name,
          description: null,
          archived: false,
          createdAt: '2026-12-11T08:00:00Z',
          updatedAt: '2026-12-11T08:00:00Z',
          columns: [],
        };
        boardsById.set(created.id, created);
        boardsByWorkspace.set(body.workspaceId, [created]);
        return created;
      }
      if (path === `/api/v1/boards/${BOARD_NEW}/columns` && method === 'POST') {
        colAttempts += 1;
        if (colAttempts === 2) {
          throw new Error('Transient failure on column 2');
        }
        const body = JSON.parse(String(init?.body)) as { name: string; statusCategory: ColumnResponse['statusCategory'] };
        const col: ColumnResponse = {
          id: COL_1,
          boardId: BOARD_NEW,
          name: body.name,
          position: 0,
          statusCategory: body.statusCategory,
          createdAt: '2026-12-11T08:00:00Z',
          updatedAt: '2026-12-11T08:00:00Z',
        };
        const board = boardsById.get(BOARD_NEW);
        if (board) board.columns = [col];
        return col;
      }
      if (path === `/api/v1/boards/${BOARD_NEW}`) {
        return boardsById.get(BOARD_NEW);
      }
      if (path === `/api/v1/boards/${BOARD_NEW}/presence`) {
        return { boardId: BOARD_NEW, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/tasks?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_1, items: [] };
      }
      return {};
    });

    await renderAt(`/boards?workspace=${WS_1}`);

    await act(async () => {
      findButton(container, 'Tạo board mới')?.click();
    });
    await settle();

    const nameInput = container?.querySelector<HTMLInputElement>('#create-board-name');
    await act(async () => {
      setNativeValue(nameInput as HTMLInputElement, 'Board Partial');
    });
    await act(async () => {
      container?.querySelector('dialog[open]')?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    // Wait past initial loadBoard + throttled STOMP sync (320ms) to confirm warning is NOT wiped
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));

    expect(currentUrl).toBe(`/boards/${BOARD_NEW}`);
    const warning = container?.querySelector('[data-testid="board-action-warning"]');
    expect(warning).not.toBeNull();
    expect(warning?.textContent).toContain('chưa tạo đủ 4 cột mặc định');

    await act(async () => {
      warning?.querySelector<HTMLButtonElement>('button[aria-label="Đóng cảnh báo"]')?.click();
    });
    expect(container?.querySelector('[data-testid="board-action-warning"]')).toBeNull();
  });

  it('creates, renames, and deletes a column via ColumnModal inside BoardPage', async () => {
    const colNewId = '33333333-3333-4333-8333-999999999999';
    const board: BoardResponse = {
      id: BOARD_1,
      workspaceId: WS_1,
      name: 'Sprint Columns',
      description: null,
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [
        { id: COL_1, boardId: BOARD_1, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z' },
      ],
    };

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [board], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'GET') {
        return board;
      }
      if (path === `/api/v1/boards/${BOARD_1}/columns` && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { name: string; statusCategory: ColumnResponse['statusCategory'] };
        const created: ColumnResponse = {
          id: colNewId,
          boardId: BOARD_1,
          name: body.name,
          position: board.columns.length,
          statusCategory: body.statusCategory,
          createdAt: '2026-12-11T08:05:00Z',
          updatedAt: '2026-12-11T08:05:00Z',
        };
        board.columns = [...board.columns, created];
        return created;
      }
      if (path === `/api/v1/columns/${colNewId}` && method === 'PATCH') {
        const body = JSON.parse(String(init?.body)) as { name?: string };
        board.columns = board.columns.map((c) => (c.id === colNewId ? { ...c, name: body.name ?? c.name } : c));
        return board.columns.find((c) => c.id === colNewId);
      }
      if (path === `/api/v1/columns/${colNewId}` && method === 'DELETE') {
        board.columns = board.columns.filter((c) => c.id !== colNewId);
        return undefined;
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/tasks?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_1, items: [] };
      }
      return {};
    });

    await renderAt(`/boards/${BOARD_1}`);

    // 1. Create a new column via trailing "+ Thêm cột"
    await act(async () => {
      findButton(container, 'Thêm cột')?.click();
    });
    await settle();
    const createInput = container?.querySelector<HTMLInputElement>('#column-name');
    await act(async () => {
      setNativeValue(createInput as HTMLInputElement, 'QA Testing');
    });
    await act(async () => {
      container?.querySelector('dialog[open]')?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();
    expect(container?.textContent).toContain('QA Testing');

    // 2. Rename the new column via header edit button
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Chỉnh sửa cột QA Testing"]')?.click();
    });
    await settle();
    const editInput = container?.querySelector<HTMLInputElement>('#column-name');
    await act(async () => {
      setNativeValue(editInput as HTMLInputElement, 'QA Verified');
    });
    await act(async () => {
      container?.querySelector('dialog[open]')?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();
    expect(container?.textContent).toContain('QA Verified');

    // 3. Delete the empty column via 2-step confirmation
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Chỉnh sửa cột QA Verified"]')?.click();
    });
    await settle();
    await act(async () => {
      findButton(container?.querySelector('dialog[open]') ?? null, 'Xóa cột')?.click();
    });
    await act(async () => {
      findButton(container?.querySelector('dialog[open]') ?? null, 'Xác nhận xóa cột')?.click();
    });
    await settle();
    expect(container?.textContent).not.toContain('QA Verified');
  });

  it.each([
    ['invalid', 400, 'INVALID_PARAMETER', "Invalid value for parameter 'taskId'."],
    ['unknown', 404, 'TASK_NOT_FOUND', 'Task not found.'],
  ])('explains a board link with an %s task in the UI language', async (_kind, status, code, detail) => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === '/api/v1/tasks/nope') throw new ApiError(detail, status, { status, code, detail });
      if (path === `/api/v1/boards/${BOARD_1}`) {
        return { id: BOARD_1, workspaceId: WS_1, name: 'Sprint', description: null, archived: false, version: 1, columns: [] };
      }
      return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
    });

    await renderAt(`/boards/${BOARD_1}?task=nope`);
    const warning = await waitFor(() => container?.querySelector('[data-testid="board-link-warning"]'));

    expect(warning.textContent).toContain('Công việc không còn tồn tại hoặc bạn không có quyền mở.');
    expect(warning.textContent).not.toContain(detail);
    expect(currentUrl).toBe(`/boards/${BOARD_1}`);
    expect(container?.textContent).toContain('Sprint');
  });

  it('shows the board screen in English', async () => {
    window.localStorage.setItem('devflow.locale', 'en');
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/boards/${BOARD_1}`) {
        return { id: BOARD_1, workspaceId: WS_1, name: 'Sprint', description: null, archived: false, version: 1, columns: [] };
      }
      return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
    });

    try {
      await renderAt(`/boards/${BOARD_1}`);
      await waitFor(() => container?.textContent?.includes('Sprint') || null);
      await settle();
      expect(container?.textContent).toContain('Assigned to me');
    } finally {
      window.localStorage.removeItem('devflow.locale');
    }
  });

  it.each([false, true])('resolves a task deep link across column loading (archived: %s)', async (archived) => {
    const board: BoardResponse = {
      id: BOARD_1,
      workspaceId: WS_1,
      name: 'Sprint archive',
      description: null,
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [
        { id: COL_1, boardId: BOARD_1, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z' },
      ],
    };
    const detail: TaskDetail = {
      id: TASK_NEW,
      taskKey: 'T-099',
      columnId: COL_1,
      title: 'Linked card',
      priority: 'MEDIUM',
      labels: [],
      assigneeId: null,
      dueDate: null,
      position: 0,
      statusCategory: 'TODO',
      updatedAt: '2026-12-11T08:10:00Z',
      boardId: BOARD_1,
      workspaceId: WS_1,
      description: null,
      createdAt: '2026-12-11T08:10:00Z',
      version: 2,
      archived,
      archivedAt: archived ? '2026-12-12T08:10:00Z' : null,
      archivedBy: archived ? 'u-1' : null,
    };

    const columnPage = { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
    let finishColumnLoad!: () => void;
    const pendingColumn = new Promise<typeof columnPage>((resolve) => {
      finishColumnLoad = () => resolve(columnPage);
    });
    let finishDetailLoad!: () => void;
    const pendingDetail = new Promise<TaskDetail>((resolve) => {
      finishDetailLoad = () => resolve(detail);
    });
    const detailPath = `/api/v1/tasks/${TASK_NEW}`;

    const request = mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [board], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}`) return board;
      if (path.startsWith(`/api/v1/columns/${COL_1}/tasks`) && method === 'GET') {
        return pendingColumn;
      }
      if (path === detailPath && method === 'GET') return pendingDetail;
      if (path.startsWith(`${detailPath}/comments`) || path.startsWith(`${detailPath}/activity`)) {
        return columnPage;
      }
      if (path === `${detailPath}/links`) {
        return { taskId: TASK_NEW, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === `${detailPath}/checklist-items`) return [];
      if (path === `${detailPath}/watchers`) {
        return { taskId: TASK_NEW, watcherCount: 0, watching: false, watcherIds: [] };
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/task-summaries')) return { workspaceId: WS_1, items: [] };
      return {};
    });

    const deepLink = `/boards/${BOARD_1}?task=${TASK_NEW}`;
    await renderAt(deepLink);
    await waitFor(() => request.mock.calls.some(([path]) => path === detailPath) || null);
    await act(async () => { finishColumnLoad(); });
    await act(async () => { finishDetailLoad(); });

    if (archived) {
      const warningText = () => container?.querySelector('[data-testid="board-link-warning"]')?.textContent ?? '';
      await waitFor(() => warningText().includes('Công việc đã được lưu trữ') || null);
      expect(container?.querySelector('dialog[open]')).toBeNull();
      expect(currentUrl).toBe(`/boards/${BOARD_1}`);

      // A later realtime resync rewrites the sync notice; it must not wipe the deep-link warning.
      const boardFetches = () => request.mock.calls.filter(([path]) => path === `/api/v1/boards/${BOARD_1}`).length;
      const fetchesBefore = boardFetches();
      await act(async () => {
        capturedOnMessage?.({
          schemaVersion: 1,
          eventId: '99999999-9999-4999-8999-999999999990',
          type: 'COLUMN_UPDATED',
          boardId: BOARD_1,
          occurredAt: '2026-12-11T08:20:00Z',
          correlationId: '88888888-8888-4888-8888-888888888880',
          actorId: 'u-2',
          data: {
            taskId: null,
            columnId: COL_1,
            sourceColumnId: null,
            destinationColumnId: null,
            fromPosition: null,
            toPosition: null,
            affectedColumnIds: [COL_1],
            changedFields: ['name'],
            refresh: ['BOARD'],
          },
        });
      });
      await waitFor(() => boardFetches() > fetchesBefore || null);
      await settle();
      expect(warningText()).toContain('Công việc đã được lưu trữ nên không thể mở từ liên kết này.');
    } else {
      await waitFor(() => container?.querySelector('dialog[open]'));
      expect(currentUrl).toBe(deepLink);
    }
  });
  it('opens the active default board hinted by WorkspaceSummary for a member entry', async () => {
    const BOARD_ARCHIVED = '22222222-2222-4222-8222-aaaaaaaaaaaa';
    const activeFirst: BoardResponse = {
      id: BOARD_1, workspaceId: WS_1, name: 'Active First', description: null, archived: false,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };
    const activeDefault: BoardResponse = {
      id: BOARD_NEW, workspaceId: WS_1, name: 'Active Default', description: null, archived: false,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };
    const archived: BoardResponse = {
      id: BOARD_ARCHIVED, workspaceId: WS_1, name: 'Archived First', description: null, archived: true,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };

    const request = mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'MEMBER', createdAt: '2026-12-01T00:00:00Z', defaultBoardId: BOARD_NEW }];
      }
      if (path.includes('/members')) return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [archived, activeFirst, activeDefault], page: 0, size: 100, totalElements: 3, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_NEW}` && method === 'GET') return activeDefault;
      if (path === `/api/v1/boards/${BOARD_NEW}/presence`) return { boardId: BOARD_NEW, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      if (path.includes('/task-summaries')) return { workspaceId: WS_1, items: [] };
      return {};
    });

    await renderAt(`/boards?workspace=${WS_1}`);
    await waitFor(() => (currentUrl === `/boards/${BOARD_NEW}` ? currentUrl : null));

    expect(currentUrl).toBe(`/boards/${BOARD_NEW}`);
    expect(container?.textContent).toContain('Active Default');
    expect(request.mock.calls.some(([path]) => String(path).includes('/settings'))).toBe(false);
  });

  it('falls back to the first active board when the default board is archived', async () => {
    const BOARD_ARCHIVED = '22222222-2222-4222-8222-bbbbbbbbbbbb';
    const archivedDefault: BoardResponse = {
      id: BOARD_ARCHIVED, workspaceId: WS_1, name: 'Archived Default', description: null, archived: true,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };
    const activeFirst: BoardResponse = {
      id: BOARD_1, workspaceId: WS_1, name: 'Active Fallback', description: null, archived: false,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };

    const request = mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'MEMBER', createdAt: '2026-12-01T00:00:00Z', defaultBoardId: BOARD_ARCHIVED }];
      }
      if (path.includes('/members')) return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [archivedDefault, activeFirst], page: 0, size: 100, totalElements: 2, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'GET') return activeFirst;
      if (path === `/api/v1/boards/${BOARD_1}/presence`) return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      if (path.includes('/task-summaries')) return { workspaceId: WS_1, items: [] };
      return {};
    });

    await renderAt(`/boards?workspace=${WS_1}`);
    await waitFor(() => (currentUrl === `/boards/${BOARD_1}` ? currentUrl : null));

    expect(currentUrl).toBe(`/boards/${BOARD_1}`);
    expect(container?.textContent).toContain('Active Fallback');
    expect(request.mock.calls.some(([path]) => String(path).includes('/settings'))).toBe(false);
  });

  it('falls back to the first active board when the default board was deleted', async () => {
    const BOARD_GONE = '22222222-2222-4222-8222-999999999999';
    const activeFirst: BoardResponse = {
      id: BOARD_1, workspaceId: WS_1, name: 'Active Fallback', description: null, archived: false,
      createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z', columns: [],
    };

    const request = mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'MEMBER', createdAt: '2026-12-01T00:00:00Z', defaultBoardId: BOARD_GONE }];
      }
      if (path.includes('/members')) return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [activeFirst], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}` && method === 'GET') return activeFirst;
      if (path === `/api/v1/boards/${BOARD_1}/presence`) return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      if (path.includes('/task-summaries')) return { workspaceId: WS_1, items: [] };
      return {};
    });

    await renderAt(`/boards?workspace=${WS_1}`);
    await waitFor(() => (currentUrl === `/boards/${BOARD_1}` ? currentUrl : null));

    expect(container?.textContent).toContain('Active Fallback');
    expect(request.mock.calls.some(([path]) => String(path).includes(BOARD_GONE))).toBe(false);
  });

  async function openTaskForFocusTest() {
    const task: TaskListItem = {
      id: TASK_NEW,
      taskKey: 'T-202',
      columnId: COL_1,
      title: 'Thẻ bị xóa từ xa',
      priority: 'HIGH',
      assigneeId: null,
      dueDate: null,
      position: 0,
      statusCategory: 'TODO',
      labels: [],
      updatedAt: '2026-12-11T08:10:00Z',
    };
    let tasks: TaskListItem[] = [task];
    const board: BoardResponse = {
      id: BOARD_1,
      workspaceId: WS_1,
      name: 'Sprint Recovery',
      description: null,
      archived: false,
      createdAt: '2026-12-11T08:00:00Z',
      updatedAt: '2026-12-11T08:00:00Z',
      columns: [
        { id: COL_1, boardId: BOARD_1, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-11T08:00:00Z', updatedAt: '2026-12-11T08:00:00Z' },
      ],
    };

    mockAuthRequest(async (path, init) => {
      const method = init?.method ?? 'GET';
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards`)) {
        return { items: [board], page: 0, size: 100, totalElements: 1, totalPages: 1 };
      }
      if (path === `/api/v1/boards/${BOARD_1}`) return board;
      if (path.startsWith(`/api/v1/columns/${COL_1}/tasks`) && method === 'GET') {
        return { items: [...tasks], page: 0, size: 100, totalElements: tasks.length, totalPages: 1 };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}` && method === 'GET') {
        const detail: TaskDetail = {
          ...task,
          boardId: BOARD_1,
          workspaceId: WS_1,
          description: null,
          createdAt: '2026-12-11T08:10:00Z',
          version: 1,
          archived: false,
          archivedAt: null,
          archivedBy: null,
        };
        return detail;
      }
      if (path.startsWith(`/api/v1/tasks/${TASK_NEW}/comments`) || path.startsWith(`/api/v1/tasks/${TASK_NEW}/activity`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}/links`) {
        return { taskId: TASK_NEW, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === `/api/v1/tasks/${TASK_NEW}/checklist-items`) return [];
      if (path === `/api/v1/tasks/${TASK_NEW}/watchers`) {
        return { taskId: TASK_NEW, watcherCount: 0, watching: false, watcherIds: [] };
      }
      if (path === `/api/v1/boards/${BOARD_1}/presence`) {
        return { boardId: BOARD_1, activeUserIds: [], updatedAt: '2026-12-11T08:00:00Z' };
      }
      if (path.includes('/task-summaries')) return { workspaceId: WS_1, items: [] };
      return {};
    });

    await renderAt(`/boards/${BOARD_1}`);

    const taskCardBtn = await waitFor(
      () => container?.querySelector<HTMLButtonElement>('button[aria-label^="Mở chi tiết T-202"]'),
    );
    await act(async () => {
      taskCardBtn.focus();
      taskCardBtn.click();
    });

    const dialog = await waitFor(() => container?.querySelector('dialog[open]'));

    return { taskCardBtn, dialog, removeTask: () => { tasks = []; } };
  }

  async function escapeTaskDialog(dialog: Element) {
    await act(async () => {
      dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
    });
    await waitFor(() => (container?.querySelector('dialog[open]') === null ? true : null));
    await act(async () => {
      await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    });

  }

  it('exposes one primary heading and returns focus to the task trigger on Escape dismissal', async () => {
    const { taskCardBtn, dialog } = await openTaskForFocusTest();
    const headings = container?.querySelectorAll('h1') ?? [];
    expect(headings).toHaveLength(1);
    expect(headings[0].textContent?.trim()).toBe('Sprint Recovery');
    await escapeTaskDialog(dialog);
    expect(document.activeElement).toBe(taskCardBtn);
  });

  it('restores focus to a visible board control when the original task trigger disappears before dismissal', async () => {
    const { dialog, removeTask } = await openTaskForFocusTest();
    // Remote delete removes the card trigger while the detail dialog is open.
    removeTask();
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: '99999999-9999-4999-8999-999999999991',
        type: 'CARD_DELETED',
        boardId: BOARD_1,
        occurredAt: '2026-12-11T08:15:00Z',
        correlationId: '88888888-8888-4888-8888-888888888881',
        actorId: 'u-2',
        data: {
          taskId: TASK_NEW,
          columnId: COL_1,
          sourceColumnId: COL_1,
          destinationColumnId: null,
          fromPosition: 0,
          toPosition: null,
          affectedColumnIds: [COL_1],
          changedFields: [],
          refresh: ['TASK_LISTS'],
        },
      });
    });
    await waitFor(
      () => (container?.querySelector('button[aria-label^="Mở chi tiết T-202"]') === null ? true : null),
    );

    await escapeTaskDialog(dialog);
    const active = document.activeElement;
    expect(active).not.toBe(document.body);
    expect(active).not.toBe(document.documentElement);
    expect(active).toBeInstanceOf(HTMLElement);
    expect((active as HTMLElement).isConnected).toBe(true);
    expect(container?.contains(active)).toBe(true);
    expect((active as HTMLElement).closest('[hidden], [inert], [aria-hidden="true"]')).toBeNull();
    expect(['BUTTON', 'INPUT', 'SELECT', 'A']).toContain((active as HTMLElement).tagName);
  });

});
