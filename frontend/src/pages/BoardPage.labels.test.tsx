// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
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
const COL_ID = '33333333-3333-4333-8333-333333333333';
const TASK_1 = '44444444-4444-4444-8444-444444444444';
const TASK_2 = '55555555-5555-4555-8555-555555555555';
const LABEL_1 = '66666666-6666-4666-8666-666666666666';
const LABEL_2 = '77777777-7777-4777-8777-777777777777';

const settle = (ms = 25) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));

describe('BoardPage label chips and filters', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;
  let columnFetchCalls: string[] = [];
  let totalPages = 1;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;
    columnFetchCalls = [];
    totalPages = 1;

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

  function setupAuthMock() {
    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Sprint labels', description: null, archived: false, updatedAt: '2026-12-01T00:00:00Z' }],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        return {
          id: BOARD_ID,
          workspaceId: WS_ID,
          name: 'Sprint labels',
          description: null,
          archived: false,
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-01T00:00:00Z',
          columns: [{ id: COL_ID, boardId: BOARD_ID, name: 'To do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' }],
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) {
        return [
          { id: LABEL_1, boardId: BOARD_ID, name: 'Backend', color: '#111111' },
          { id: LABEL_2, boardId: BOARD_ID, name: 'Frontend', color: '#222222' },
        ];
      }
      if (path.startsWith(`/api/v1/columns/${COL_ID}/tasks`)) {
        columnFetchCalls.push(path);
        const page = Number(new URLSearchParams(path.split('?')[1] ?? '').get('page') ?? '0');
        return {
          items: page === 0
            ? [
                { id: TASK_1, taskKey: 'T-101', columnId: COL_ID, title: 'API task', priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [{ id: LABEL_1, name: 'Backend', color: '#111111' }] },
                { id: TASK_2, taskKey: 'T-102', columnId: COL_ID, title: 'UI task', priority: 'LOW', assigneeId: null, dueDate: null, position: 1, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [] },
              ]
            : [],
          page, size: 100, totalElements: 2, totalPages,
        };
      }
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS_ID, items: [] };
      }
      return {};
    });
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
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
    return { request };
  }

  async function renderBoard() {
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
  }

  it('renders label chips and filters by any selected label without reordering', async () => {
    setupAuthMock();
    await renderBoard();

    expect(container?.textContent).toContain('API task');
    expect(container?.textContent).toContain('UI task');
    expect(container?.textContent).toContain('Backend');

    const filterChip = Array.from(container?.querySelectorAll('[role="group"][aria-label="Lọc theo nhãn"] button') ?? [])
      .find((button) => button.textContent?.includes('Backend')) as HTMLButtonElement | undefined;
    await act(async () => filterChip?.click());
    expect(filterChip?.getAttribute('aria-pressed')).toBe('true');
    expect(container?.textContent).toContain('API task');
    expect(container?.textContent).not.toContain('UI task');
    expect(container?.textContent).toContain('Đang hiển thị');
  });

  it('refreshes task lists when an authorized subscriber receives CARD_LABELS_CHANGED', async () => {
    setupAuthMock();
    await renderBoard();
    const initialFetches = columnFetchCalls.length;

    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-labels-1',
        type: 'CARD_LABELS_CHANGED',
        boardId: BOARD_ID,
        occurredAt: '2026-12-01T09:00:00Z',
        correlationId: 'corr-labels-1',
        actorId: 'user-2',
        data: {
          taskId: TASK_1,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID],
          changedFields: ['labels'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
    });
    await settle(350);
    expect(columnFetchCalls.length).toBeGreaterThan(initialFetches);
  });

  it('does not claim a definitive no-match while the column is still incomplete', async () => {
    totalPages = 100;
    setupAuthMock();
    await renderBoard();

    const prioritySelect = Array.from(container?.querySelectorAll('select') ?? [])
      .find((select) => select.querySelector('option[value="URGENT"]')) as HTMLSelectElement | undefined;
    await act(async () => {
      if (prioritySelect) {
        prioritySelect.value = 'URGENT';
        prioritySelect.dispatchEvent(new Event('change', { bubbles: true }));
      }
    });
    await settle();

    expect(container?.textContent).toContain('Chưa tải hết cột này');
    expect(container?.textContent).not.toContain('Không khớp bộ lọc hiện tại');
  });
});