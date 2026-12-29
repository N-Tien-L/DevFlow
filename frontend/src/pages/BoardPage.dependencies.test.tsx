// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import { parseBoardMutationMessage, type BoardMutationMessage } from '../realtime/boardMutation';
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
const TODO_COL = '33333333-3333-4333-8333-333333333333';
const IN_PROGRESS_COL = '33333333-3333-4333-8333-333333333334';
const DONE_COL = '33333333-3333-4333-8333-333333333335';
const BLOCKER_TASK = '44444444-4444-4444-8444-444444444444';
const DEPENDENT_TASK = '55555555-5555-4555-8555-555555555555';
const UNRELATED_TASK = '66666666-6666-4666-8666-666666666666';

const settle = (ms = 30) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));

describe('BoardPage dependency blocked badge STOMP refresh (T-066)', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;

  beforeAll(async () => {
    await import('../components/board/TaskDetailModal');
  }, 15_000);

  beforeEach(() => {
    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() { this.setAttribute('open', ''); };
    }
    if (!HTMLDialogElement.prototype.close) {
      HTMLDialogElement.prototype.close = function close() { this.removeAttribute('open'); };
    }
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;

    vi.spyOn(notificationSyncModule, 'useNotificationSync').mockImplementation(() => undefined);
    vi.spyOn(boardSyncModule, 'useBoardSync').mockImplementation((options) => {
      capturedOnMessage = options.onMessage;
      queueMicrotask(() => options.onStatus?.('connected'));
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

  it('validates CARD_LINKS_CHANGED in parseBoardMutationMessage', () => {
    const parsed = parseBoardMutationMessage(JSON.stringify({
      schemaVersion: 1,
      eventId: 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa',
      type: 'CARD_LINKS_CHANGED',
      boardId: BOARD_ID,
      occurredAt: '2026-12-13T09:00:00Z',
      correlationId: 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb',
      actorId: 'cccccccc-cccc-4ccc-8ccc-cccccccccccc',
      data: {
        taskId: null,
        columnId: null,
        sourceColumnId: null,
        destinationColumnId: null,
        fromPosition: null,
        toPosition: null,
        affectedColumnIds: [TODO_COL, IN_PROGRESS_COL],
        changedFields: ['links'],
        refresh: ['TASK_LISTS', 'TASK_DETAIL'],
      },
    }), BOARD_ID);

    expect(parsed).not.toBeNull();
    expect(parsed?.type).toBe('CARD_LINKS_CHANGED');
    expect(parsed?.data.affectedColumnIds).toEqual([TODO_COL, IN_PROGRESS_COL]);
  });

  it('automatically removes the Blocked badge on dependent card when blocker moves to DONE via STOMP', async () => {
    let blockerDone = false;

    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Deps board', description: null, archived: false, updatedAt: '2026-12-01T00:00:00Z' }],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        return {
          id: BOARD_ID,
          workspaceId: WS_ID,
          name: 'Deps board',
          description: null,
          archived: false,
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-01T00:00:00Z',
          columns: [
            { id: TODO_COL, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: IN_PROGRESS_COL, boardId: BOARD_ID, name: 'In Progress', position: 1, statusCategory: 'IN_PROGRESS', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: DONE_COL, boardId: BOARD_ID, name: 'Done', position: 2, statusCategory: 'DONE', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
          ],
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) return [];
      if (path.startsWith(`/api/v1/columns/${TODO_COL}/tasks`)) {
        return {
          items: blockerDone
            ? []
            : [{ id: BLOCKER_TASK, taskKey: 'T-101', columnId: TODO_COL, title: 'Blocker API', priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [], issueType: 'FEATURE', storyPoints: 5, blockedByCount: 0, blocked: false }],
          page: 0, size: 100, totalElements: blockerDone ? 0 : 1, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/columns/${IN_PROGRESS_COL}/tasks`)) {
        return {
          items: [
            {
              id: DEPENDENT_TASK,
              taskKey: 'T-102',
              columnId: IN_PROGRESS_COL,
              title: 'Dependent UI',
              priority: 'MEDIUM',
              assigneeId: null,
              dueDate: null,
              position: 0,
              statusCategory: 'IN_PROGRESS',
              updatedAt: '2026-12-01T00:00:00Z',
              labels: [],
              issueType: 'TASK',
              storyPoints: 3,
              blockedByCount: blockerDone ? 0 : 1,
              blocked: !blockerDone,
            },
          ],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/columns/${DONE_COL}/tasks`)) {
        return {
          items: blockerDone
            ? [{ id: BLOCKER_TASK, taskKey: 'T-101', columnId: DONE_COL, title: 'Blocker API', priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'DONE', updatedAt: '2026-12-01T00:00:00Z', labels: [], issueType: 'FEATURE', storyPoints: 5, blockedByCount: 0, blocked: false }]
            : [],
          page: 0, size: 100, totalElements: blockerDone ? 1 : 0, totalPages: 1,
        };
      }
      if (path.includes('/task-summaries')) return { workspaceId: WS_ID, items: [] };
      return {};
    });

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Xuan Le', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      completeOAuthLogin: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(async () => 'token'),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes>
            <Route path="/boards/:boardId" element={<BoardPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();
    await settle();

    // Dependent card initially displays Blocked badge alongside estimation badges
    const dependentCard = container?.querySelector(`#task-drop-${DEPENDENT_TASK}`);
    expect(dependentCard).not.toBeNull();
    expect(dependentCard?.querySelector('[data-testid="task-blocked-badge"]')?.textContent).toContain('Đang bị chặn');
    expect(dependentCard?.querySelector('[data-testid="task-story-points-badge"]')?.textContent).toBe('3 pts');

    // Simulate blocker moving into DONE column -> STOMP CARD_MOVED includes IN_PROGRESS_COL in affectedColumnIds
    blockerDone = true;
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'dddddddd-dddd-4ddd-8ddd-dddddddddddd',
        type: 'CARD_MOVED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T09:05:00Z',
        correlationId: 'eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee',
        actorId: 'ffffffff-ffff-4fff-8fff-ffffffffffff',
        data: {
          taskId: BLOCKER_TASK,
          columnId: null,
          sourceColumnId: TODO_COL,
          destinationColumnId: DONE_COL,
          fromPosition: 0,
          toPosition: 0,
          affectedColumnIds: [TODO_COL, DONE_COL, IN_PROGRESS_COL],
          changedFields: ['columnId', 'position'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
    });
    await settle(350);

    const refreshedCard = container?.querySelector(`#task-drop-${DEPENDENT_TASK}`);
    expect(refreshedCard?.querySelector('[data-testid="task-blocked-badge"]')).toBeNull();
  });

  it('ignores unrelated CARD_REORDERED/intra-column moves for the open task and scopes onLinksChanged to affected columns', async () => {
    let detailFetches = 0;
    let linksFetches = 0;
    const columnFetches: string[] = [];

    const request = vi.fn(async (path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Deps board', description: null, archived: false, updatedAt: '2026-12-01T00:00:00Z' }],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        return {
          id: BOARD_ID,
          workspaceId: WS_ID,
          name: 'Deps board',
          description: null,
          archived: false,
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-01T00:00:00Z',
          columns: [
            { id: TODO_COL, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: IN_PROGRESS_COL, boardId: BOARD_ID, name: 'In Progress', position: 1, statusCategory: 'IN_PROGRESS', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            { id: DONE_COL, boardId: BOARD_ID, name: 'Done', position: 2, statusCategory: 'DONE', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
          ],
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) return [];
      if (path.startsWith(`/api/v1/columns/${TODO_COL}/tasks`)) {
        columnFetches.push(TODO_COL);
        return {
          items: [{ id: BLOCKER_TASK, taskKey: 'T-101', columnId: TODO_COL, title: 'Blocker API', priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [], issueType: 'FEATURE', storyPoints: 5, blockedByCount: 0, blocked: false }],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/columns/${IN_PROGRESS_COL}/tasks`)) {
        columnFetches.push(IN_PROGRESS_COL);
        return {
          items: [
            { id: DEPENDENT_TASK, taskKey: 'T-102', columnId: IN_PROGRESS_COL, title: 'Dependent UI', priority: 'MEDIUM', assigneeId: null, dueDate: null, position: 0, statusCategory: 'IN_PROGRESS', updatedAt: '2026-12-01T00:00:00Z', labels: [], issueType: 'TASK', storyPoints: 3, blockedByCount: 0, blocked: false },
            { id: UNRELATED_TASK, taskKey: 'T-103', columnId: IN_PROGRESS_COL, title: 'Other task', priority: 'LOW', assigneeId: null, dueDate: null, position: 1, statusCategory: 'IN_PROGRESS', updatedAt: '2026-12-01T00:00:00Z', labels: [], issueType: 'CHORE', storyPoints: 1, blockedByCount: 0, blocked: false },
          ],
          page: 0, size: 100, totalElements: 2, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/columns/${DONE_COL}/tasks`)) {
        columnFetches.push(DONE_COL);
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 1 };
      }
      if (path === `/api/v1/tasks/${DEPENDENT_TASK}` && (!init?.method || init.method === 'GET')) {
        detailFetches += 1;
        return {
          id: DEPENDENT_TASK, taskKey: 'T-102', boardId: BOARD_ID, workspaceId: WS_ID, columnId: IN_PROGRESS_COL,
          title: 'Dependent UI', description: null, priority: 'MEDIUM', assigneeId: null, dueDate: null,
          position: 0, statusCategory: 'IN_PROGRESS', labels: [], issueType: 'TASK', storyPoints: 3,
          blockedByCount: 0, blocked: false, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
          version: 1, archived: false, archivedAt: null, archivedBy: null,
        };
      }
      if (path === `/api/v1/tasks/${DEPENDENT_TASK}/links` && (!init?.method || init.method === 'GET')) {
        linksFetches += 1;
        return { taskId: DEPENDENT_TASK, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === `/api/v1/tasks/${DEPENDENT_TASK}/links` && init?.method === 'POST') {
        return { id: 'link-new', target: { columnId: TODO_COL } };
      }
      if (path.includes('/comments') || path.includes('/activity')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/task-summaries')) return { workspaceId: WS_ID, items: [] };
      return {};
    });

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Xuan Le', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      completeOAuthLogin: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(async () => 'token'),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes>
            <Route path="/boards/:boardId" element={<BoardPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();
    await settle();

    // Open TaskDetailModal for DEPENDENT_TASK
    const openBtn = container?.querySelector(`#task-drop-${DEPENDENT_TASK} button[aria-label^="Mở chi tiết"]`) as HTMLButtonElement | null;
    expect(openBtn).not.toBeNull();
    await act(async () => { openBtn?.click(); });
    await settle(60);
    expect(detailFetches).toBe(1);
    expect(linksFetches).toBe(1);

    // Unrelated CARD_REORDERED and non-DONE CARD_MOVED in the same column must NOT refetch detail or links
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-reorder-unrelated',
        type: 'CARD_REORDERED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T09:05:00Z',
        correlationId: 'corr-reorder',
        actorId: 'user-2',
        data: {
          taskId: UNRELATED_TASK,
          columnId: IN_PROGRESS_COL,
          sourceColumnId: IN_PROGRESS_COL,
          destinationColumnId: IN_PROGRESS_COL,
          fromPosition: 1,
          toPosition: 0,
          affectedColumnIds: [IN_PROGRESS_COL],
          changedFields: ['position'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-move-non-done',
        type: 'CARD_MOVED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-13T09:05:01Z',
        correlationId: 'corr-move-nondone',
        actorId: 'user-2',
        data: {
          taskId: UNRELATED_TASK,
          columnId: null,
          sourceColumnId: IN_PROGRESS_COL,
          destinationColumnId: TODO_COL,
          fromPosition: 1,
          toPosition: 1,
          affectedColumnIds: [IN_PROGRESS_COL, TODO_COL],
          changedFields: ['columnId', 'position'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
    });
    await settle(350);
    expect(detailFetches).toBe(1);
    expect(linksFetches).toBe(1);

    // Creating a link inside the modal refreshes ONLY affected columns (TODO + IN_PROGRESS), NOT DONE_COL
    columnFetches.length = 0;
    const targetSelect = container?.querySelector('select[aria-label="Chọn công việc liên kết"]') as HTMLSelectElement;
    await act(async () => {
      targetSelect.value = BLOCKER_TASK;
      targetSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thêm liên kết'));
    await act(async () => { addBtn?.click(); });
    await settle(350);

    expect(columnFetches).toContain(IN_PROGRESS_COL);
    expect(columnFetches).toContain(TODO_COL);
    expect(columnFetches).not.toContain(DONE_COL);
  });
});
