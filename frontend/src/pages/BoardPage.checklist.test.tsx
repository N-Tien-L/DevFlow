// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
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
const COL_ID = '33333333-3333-4333-8333-333333333333';
const TASK_1 = '44444444-4444-4444-8444-444444444444';
const EVENT_ID = '55555555-5555-4555-8555-555555555555';
const CORR_ID = '66666666-6666-4666-8666-666666666666';
const ACTOR_ID = '77777777-7777-4777-8777-777777777777';

const settle = (ms = 25) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));

describe('BoardPage live checklist counter sync (T-065)', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;

  beforeEach(() => {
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

  it('parses CARD_CHECKLIST_CHANGED and updates card x/y progress in real time', async () => {
    let completed = 1;
    const total = 3;

    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Sprint T-065', description: null, archived: false, updatedAt: '2026-12-01T00:00:00Z' }],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        return {
          id: BOARD_ID,
          workspaceId: WS_ID,
          name: 'Sprint T-065',
          description: null,
          archived: false,
          createdAt: '2026-12-01T00:00:00Z',
          updatedAt: '2026-12-01T00:00:00Z',
          columns: [{ id: COL_ID, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' }],
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) {
        return [];
      }
      if (path.startsWith(`/api/v1/columns/${COL_ID}/tasks`)) {
        return {
          items: [
            {
              id: TASK_1,
              taskKey: 'T-065',
              columnId: COL_ID,
              title: 'Subtasks card',
              priority: 'HIGH',
              assigneeId: null,
              dueDate: null,
              position: 0,
              statusCategory: 'TODO',
              updatedAt: '2026-12-13T00:00:00Z',
              labels: [],
              checklistCompleted: completed,
              checklistTotal: total,
            },
          ],
          page: 0, size: 100, totalElements: 1, totalPages: 1,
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

    expect(container?.querySelector('[data-testid="task-checklist-badge"]')?.textContent).toContain('1/3');

    // Simulate STOMP CARD_CHECKLIST_CHANGED payload parsed through boardMutation contract.
    completed = 2;
    const rawFrame = JSON.stringify({
      schemaVersion: 1,
      eventId: EVENT_ID,
      type: 'CARD_CHECKLIST_CHANGED',
      boardId: BOARD_ID,
      occurredAt: '2026-12-13T09:00:00Z',
      correlationId: CORR_ID,
      actorId: ACTOR_ID,
      data: {
        taskId: TASK_1,
        columnId: COL_ID,
        sourceColumnId: null,
        destinationColumnId: null,
        fromPosition: null,
        toPosition: null,
        affectedColumnIds: [COL_ID],
        changedFields: ['checklist'],
        refresh: ['TASK_LISTS', 'TASK_DETAIL'],
      },
    });
    const parsed = parseBoardMutationMessage(rawFrame, BOARD_ID);
    expect(parsed).not.toBeNull();
    expect(parsed?.type).toBe('CARD_CHECKLIST_CHANGED');

    await act(async () => {
      if (parsed) capturedOnMessage?.(parsed);
    });
    await settle(350);

    expect(container?.querySelector('[data-testid="task-checklist-badge"]')?.textContent).toContain('2/3');
  });
});
