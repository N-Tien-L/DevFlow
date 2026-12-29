// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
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
const TASK_ID = '44444444-4444-4444-8444-444444444444';
const AT = '2026-12-01T00:00:00Z';

const board = { id: BOARD_ID, workspaceId: WS_ID, name: 'Sprint', description: null, archived: false, createdAt: AT, updatedAt: AT };
const task = {
  id: TASK_ID, taskKey: 'T-1', boardId: BOARD_ID, workspaceId: WS_ID, columnId: COL_ID, title: 'Thẻ đang sửa',
  description: null, priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'TODO', labels: [],
  createdAt: AT, updatedAt: AT, version: 1, archived: false, archivedAt: null, archivedBy: null,
};
const page = (items: unknown[]) => ({ items, page: 0, size: 100, totalElements: items.length, totalPages: 1 });

const settle = (ms = 25) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('BoardPage task editing during background sync', () => {
  let root: Root | null = null;
  let container: HTMLDivElement;
  let onStatus: ((status: boardSyncModule.BoardConnectionStatus) => void) | null = null;
  let boardReads = 0;
  let holdBoardReads: Promise<void> | null = null;

  beforeAll(async () => {
    await import('../components/board/TaskDetailModal');
  });

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    boardReads = 0;
    holdBoardReads = null;
    HTMLDialogElement.prototype.showModal ??= function showModal() { this.setAttribute('open', ''); };
    HTMLDialogElement.prototype.close ??= function close() { this.removeAttribute('open'); };

    vi.spyOn(notificationSyncModule, 'useNotificationSync').mockImplementation(() => undefined);
    vi.spyOn(boardSyncModule, 'useBoardSync').mockImplementation((options) => {
      if (!onStatus) queueMicrotask(() => options.onStatus('connected'));
      onStatus = options.onStatus;
      return { status: 'connected', retry: vi.fn() };
    });
    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') return [{ id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: AT }];
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) return page([board]);
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        boardReads += 1;
        await holdBoardReads;
        return { ...board, columns: [{ id: COL_ID, boardId: BOARD_ID, name: 'To Do', position: 0, statusCategory: 'TODO', createdAt: AT, updatedAt: AT }] };
      }
      if (path === `/api/v1/boards/${BOARD_ID}/labels`) return [];
      if (path.startsWith(`/api/v1/columns/${COL_ID}/tasks`)) return page([task]);
      if (path === `/api/v1/tasks/${TASK_ID}`) return task;
      if (path === `/api/v1/tasks/${TASK_ID}/checklist-items`) return [];
      return page([]);
    });
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'user@example.com', fullName: 'User', avatarUrl: null },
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
  });

  afterEach(() => {
    act(() => root?.unmount());
    root = null;
    onStatus = null;
    container.remove();
    vi.restoreAllMocks();
  });

  it('keeps the focused field and its draft while the board syncs or reconnects, and locks it only when offline', async () => {
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes><Route path="/boards/:boardId" element={<BoardPage />} /></Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();
    await act(async () => {
      Array.from(container.querySelectorAll('button')).find((button) => button.textContent?.trim() === task.title)?.click();
    });
    await settle();

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const title = container.querySelector<HTMLInputElement>('dialog input[required]');
    if (!title) throw new Error('The task dialog did not open');
    title.focus();
    await act(async () => setNativeValue(title, 'Đang gõ'));

    // Same path as the periodic sync: the snapshot request is still in flight while the user types.
    let release!: () => void;
    holdBoardReads = new Promise<void>((resolve) => { release = resolve; });
    const readsBefore = boardReads;
    await act(async () => { window.dispatchEvent(new Event('focus')); });
    await settle(350);
    expect(boardReads).toBeGreaterThan(readsBefore);
    expect(title.disabled).toBe(false);
    expect(document.activeElement).toBe(title);
    await act(async () => setNativeValue(title, 'Đang gõ tiếp'));
    await act(async () => release());
    await settle();

    await act(async () => onStatus?.('reconnecting'));
    expect(title.disabled).toBe(false);
    expect(document.activeElement).toBe(title);

    await act(async () => onStatus?.('offline'));
    expect(title.disabled).toBe(true);
    await act(async () => onStatus?.('connected'));
    expect(title.disabled).toBe(false);
    expect(title.value).toBe('Đang gõ tiếp');
  });
});
