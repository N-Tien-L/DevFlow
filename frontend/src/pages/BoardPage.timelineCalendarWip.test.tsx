// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import type { BoardResponse, BoardScheduleResponse, TaskListItem } from '../types/board';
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
const COL_TODO = '33333333-3333-4333-8333-333333333331';
const COL_PROG = '33333333-3333-4333-8333-333333333332';
const TASK_1 = '44444444-4444-4444-8444-444444444441';
const TASK_2 = '44444444-4444-4444-8444-444444444442';
const USER_ID = '55555555-5555-4555-8555-555555555551';

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 35)));

async function waitFor<T>(check: () => T | null | undefined, timeoutMs = 2000): Promise<T> {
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

describe('BoardPage View Switching (Kanban | List | Timeline | Calendar) & WIP Sync (T-074)', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;

  beforeAll(async () => {
    await import('../components/board/TaskDetailModal');
  }, 15_000);

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;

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

  it('switches seamlessly across kanban, list, timeline, and calendar with WIP warning and live STOMP refresh', async () => {
    const today = new Date();
    const startIso = new Date(today.getFullYear(), today.getMonth(), today.getDate(), 9, 0).toISOString();
    // Due today, because the calendar opens on today and lists what is due then.
    const dueIso = new Date(today.getFullYear(), today.getMonth(), today.getDate(), 23, 59).toISOString();

    const tasksInProg: TaskListItem[] = [
      {
        id: TASK_1,
        taskKey: 'T-001',
        columnId: COL_PROG,
        title: 'API Timeline Schedule',
        priority: 'HIGH',
        assigneeId: USER_ID,
        startDate: startIso,
        dueDate: dueIso,
        position: 0,
        statusCategory: 'IN_PROGRESS',
        updatedAt: '2026-12-13T08:00:00Z',
        labels: [],
        issueType: 'FEATURE',
        storyPoints: 5,
      },
      {
        id: TASK_2,
        taskKey: 'T-002',
        columnId: COL_PROG,
        title: 'Soft WIP Overload Item',
        priority: 'MEDIUM',
        assigneeId: null,
        startDate: null,
        dueDate: null,
        position: 1,
        statusCategory: 'IN_PROGRESS',
        updatedAt: '2026-12-13T08:00:00Z',
        labels: [],
        issueType: 'TASK',
        storyPoints: 2,
      },
    ];

    let wipLimit: number | null = 1;
    let scheduleFetches = 0;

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
      request: vi.fn(async (path: string) => {
        if (path === '/api/v1/auth/workspaces') {
          return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
        }
        if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
          return { items: [{ userId: USER_ID, fullName: 'Xuân Lê', avatarUrl: null, role: 'OWNER' }], page: 0, size: 20, totalElements: 1, totalPages: 1 };
        }
        if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
          return { items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Release Board', description: null, archived: false, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' }], page: 0, size: 100, totalElements: 1, totalPages: 1 };
        }
        if (path === `/api/v1/boards/${BOARD_ID}`) {
          return {
            id: BOARD_ID,
            workspaceId: WS_ID,
            name: 'Release Board',
            description: null,
            archived: false,
            createdAt: '2026-12-01T00:00:00Z',
            updatedAt: '2026-12-01T00:00:00Z',
            columns: [
              { id: COL_TODO, boardId: BOARD_ID, name: 'Cần làm', position: 0, statusCategory: 'TODO', wipLimit: null, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
              { id: COL_PROG, boardId: BOARD_ID, name: 'Đang làm', position: 1, statusCategory: 'IN_PROGRESS', wipLimit, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
            ],
          } satisfies BoardResponse;
        }
        if (path.startsWith(`/api/v1/columns/${COL_TODO}/tasks`)) {
          return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
        }
        if (path.startsWith(`/api/v1/columns/${COL_PROG}/tasks`)) {
          return { items: tasksInProg, page: 0, size: 100, totalElements: tasksInProg.length, totalPages: 1 };
        }
        if (path.startsWith(`/api/v1/boards/${BOARD_ID}/labels`)) return [];
        if (path.startsWith(`/api/v1/boards/${BOARD_ID}/filter-presets`)) return { boardId: BOARD_ID, presets: [] };
        if (path.startsWith(`/api/v1/workspaces/${WS_ID}/git/tasks/summaries`)) return { items: [] };
        if (path.startsWith(`/api/v1/boards/${BOARD_ID}/schedule`)) {
          scheduleFetches += 1;
          return {
            boardId: BOARD_ID,
            workspaceId: WS_ID,
            from: '2026-12-01',
            to: '2026-12-31',
            generatedAt: new Date().toISOString(),
            unscheduledCount: 1,
            truncated: false,
            columns: [
              { columnId: COL_TODO, name: 'Cần làm', statusCategory: 'TODO', wipLimit: null, activeTaskCount: 0, wipExceeded: false },
              { columnId: COL_PROG, name: 'Đang làm', statusCategory: 'IN_PROGRESS', wipLimit, activeTaskCount: 2, wipExceeded: wipLimit !== null && 2 > wipLimit },
            ],
            tasks: [
              {
                id: TASK_1,
                taskKey: 'T-001',
                columnId: COL_PROG,
                columnName: 'Đang làm',
                statusCategory: 'IN_PROGRESS',
                title: 'API Timeline Schedule',
                priority: 'HIGH',
                issueType: 'FEATURE',
                storyPoints: 5,
                assigneeId: USER_ID,
                startDate: startIso,
                dueDate: dueIso,
                position: 0,
                version: 1,
                updatedAt: '2026-12-13T08:00:00Z',
                labels: [],
                blockedByCount: 0,
                blocked: false,
                blockedByTaskIds: [],
              },
            ],
          } satisfies BoardScheduleResponse;
        }
        return {};
      }) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });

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

    // 1. Kanban shows WIP overload warning (2/1) on Đang làm.
    const wipWarning = await waitFor(() => container?.querySelector('[data-testid="column-wip-warning"]'));
    expect(wipWarning.textContent).toContain('2/1');

    // All 4 view tabs exist in BoardViewSwitcher.
    expect(container?.querySelector('[data-testid="board-view-tab-kanban"]')).not.toBeNull();
    expect(container?.querySelector('[data-testid="board-view-tab-list"]')).not.toBeNull();
    expect(container?.querySelector('[data-testid="board-view-tab-timeline"]')).not.toBeNull();
    expect(container?.querySelector('[data-testid="board-view-tab-calendar"]')).not.toBeNull();

    // 2. Switch to List view.
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-list"]')?.click();
    });
    await waitFor(() => container?.querySelector('[data-testid="board-list-view"]'));

    // 3. Switch to Timeline view.
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-timeline"]')?.click();
    });
    await waitFor(() => container?.querySelector('[data-testid="board-timeline-view"]'));
    await waitFor(() => container?.querySelector(`[data-testid="timeline-bar-${TASK_1}"]`));
    expect(container?.querySelector('[data-testid="timeline-wip-warning"]')?.textContent).toContain('2/1');

    // STOMP COLUMN_UPDATED clears WIP limit and refreshes Timeline live.
    const fetchesBeforeStomp = scheduleFetches;
    wipLimit = null;
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-wip-clear-1',
        type: 'COLUMN_UPDATED',
        boardId: BOARD_ID,
        correlationId: 'corr-wip-clear-1',
        actorId: USER_ID,
        occurredAt: new Date().toISOString(),
        data: {
          taskId: null,
          columnId: COL_PROG,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_PROG],
          changedFields: ['wipLimit'],
          refresh: ['COLUMNS'],
        },
      });
    });
    await waitFor(() => (scheduleFetches > fetchesBeforeStomp ? true : null));
    expect(container?.querySelector('[data-testid="timeline-wip-warning"]')).toBeNull();

    // 4. Switch to Calendar view.
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-calendar"]')?.click();
    });
    await waitFor(() => container?.querySelector('[data-testid="board-calendar-view"]'));
    await waitFor(() => container?.querySelector('[data-testid="calendar-task-chip"]'));
    expect(container?.querySelector('[data-testid="calendar-task-chip"]')?.textContent).toContain('T-001');

    // 5. Switch back to Kanban — board state stays intact with cleared WIP limit.
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-kanban"]')?.click();
    });
    await waitFor(() => container?.querySelector('section[aria-label="Cột Đang làm"]'));
    expect(container?.querySelector('[data-testid="column-wip-warning"]')).toBeNull();
  }, 15_000);
});
