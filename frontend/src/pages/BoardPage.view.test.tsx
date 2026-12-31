// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, RouterProvider, MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import { useAskStore } from '../stores/askStore';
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

describe('BoardPage address and header', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);

    vi.spyOn(notificationSyncModule, 'useNotificationSync').mockImplementation(() => undefined);
    vi.spyOn(boardSyncModule, 'useBoardSync').mockImplementation((options) => {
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

  let detail: object | null = null;
  let otherWorkspaces: object[] = [];
  function setupAuthMock() {
    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') {
        return [...otherWorkspaces, { id: WS_ID, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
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
        const page = Number(new URLSearchParams(path.split('?')[1] ?? '').get('page') ?? '0');
        return {
          items: page === 0
            ? [
                { id: TASK_1, taskKey: 'T-101', columnId: COL_ID, title: 'API task', priority: 'HIGH', assigneeId: 'user-1', dueDate: null, position: 0, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [{ id: LABEL_1, name: 'Backend', color: '#111111' }] },
                { id: TASK_2, taskKey: 'T-102', columnId: COL_ID, title: 'UI task', priority: 'LOW', assigneeId: null, dueDate: null, position: 1, statusCategory: 'TODO', updatedAt: '2026-12-01T00:00:00Z', labels: [] },
              ]
            : [],
          page, size: 100, totalElements: 2, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/boards/${BOARD_ID}/tasks/archived`)) {
        return { items: [], page: 0, size: 20, totalElements: 7, totalPages: 1, restoreAllowed: true };
      }
      if (detail && path === `/api/v1/tasks/${TASK_1}`) return detail;
      if (path.endsWith('/checklist-items') || path.endsWith('/watchers')) return [];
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

  let address = '';
  function Address() {
    const location = useLocation();
    address = location.pathname + location.search;
    return null;
  }

  async function open(path: string) {
    setupAuthMock();
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[path]}>
          <Address />
          <Routes>
            <Route path="/boards" element={<BoardPage />} />
            <Route path="/boards/:boardId" element={<BoardPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();
  }
  const selected = () => container?.querySelector('[role="tab"][aria-selected="true"]')?.textContent;
  const button = (text: string) => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent?.trim() === text);

  const DETAIL = {
    id: TASK_1, boardId: BOARD_ID, workspaceId: WS_ID, columnId: COL_ID, columnName: 'To do', taskKey: 'T-101', title: 'API task',
    description: null, priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'TODO', labels: [],
    createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z', version: 0, archived: false,
  };
  const task = () => document.querySelector('dialog[aria-labelledby="task-detail-title"]');
  // The dialog is a chunk of its own, and the first use loads it.
  const opened = async () => { for (let turn = 0; turn < 60 && !task(); turn += 1) await act(() => new Promise<void>((resolve) => setTimeout(resolve, 50))); };

  it('closes a task from a link on Back, and opens it again on Forward', async () => {
    detail = DETAIL;
    setupAuthMock();
    const router = createMemoryRouter([{ path: '/boards/:boardId', element: <BoardPage /> }], { initialEntries: [`/boards/${BOARD_ID}`] });
    await act(async () => root?.render(<RouterProvider router={router} />));
    await settle();
    const go = async (to: string | number) => {
      await act(async () => { await (typeof to === 'number' ? router.navigate(to) : router.navigate(to)); });
      await settle();
      await settle();
    };
    await go(`/boards/${BOARD_ID}?task=${TASK_1}`);
    await opened();
    expect(task()).not.toBeNull();
    await go(-1);
    expect(task()).toBeNull();
    await go(1);
    await opened();
    expect(task()).not.toBeNull();
    detail = null;
  });

  it('steps through the list as it is now, not as it was when the task opened', async () => {
    detail = DETAIL;
    await open(`/boards/${BOARD_ID}?view=list`);
    await act(async () => button('API task')!.click());
    await opened();
    const next = () => task()!.querySelector<HTMLButtonElement>('button[aria-label="Công việc sau"]');
    expect(next()?.disabled).toBe(false);
    // T-102 leaves the list, here because of the search.
    const search = container!.querySelector<HTMLInputElement>('input[type="search"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')!.set!.call(search, 'API');
      search.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 400)));
    expect(next()?.disabled ?? true).toBe(true);
    detail = null;
  });

  it('shows only the tasks of a project question until the filter is removed or the board is left', async () => {
    await open(`/boards/${BOARD_ID}`);
    const ask = () => act(async () => useAskStore.getState().setFilter({ boardId: BOARD_ID, taskIds: [TASK_1], label: 'Chưa xong' }));
    await ask();
    expect(container!.textContent).toContain('Đang lọc theo câu hỏi: Chưa xong');
    expect(container!.textContent).toContain('API task');
    expect(container!.textContent).not.toContain('UI task');
    await act(async () => button('Bỏ lọc')!.click());
    expect(container!.textContent).toContain('UI task');
    expect(container!.textContent).not.toContain('Đang lọc theo câu hỏi');
    await ask();
    await act(async () => root!.unmount());
    expect(useAskStore.getState().filter).toBeNull();
    root = createRoot(container!);
  });

  it('opens the filters and the progress in a dialog over the board', async () => {
    await open(`/boards/${BOARD_ID}`);
    const dialog = (name: string) => Array.from(document.querySelectorAll('dialog')).find((node) => node.querySelector('h2')?.textContent === name)!;
    const tool = (name: string) => Array.from(document.querySelectorAll<HTMLButtonElement>('button[aria-haspopup="dialog"]')).find((node) => node.textContent === name)!;
    for (const name of ['Bộ lọc', 'Tiến độ và lịch sử']) {
      expect(dialog(name).open).toBe(false);
      await act(async () => tool(name).click());
      expect(dialog(name).open).toBe(true);
      await act(async () => dialog(name).querySelector<HTMLButtonElement>('button[aria-label="Đóng"]')!.click());
      expect(dialog(name).open).toBe(false);
    }
  });

  it('leads back to the workspace that was open last when the link names none', async () => {
    otherWorkspaces = [{ id: '99999999-9999-4999-8999-999999999999', name: 'Other', slug: 'other', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
    window.localStorage.setItem('devflow.workspace.v1:user-1', WS_ID);
    await open('/boards?view=timeline');
    otherWorkspaces = [];
    window.localStorage.clear();
    expect(address).toBe(`/boards/${BOARD_ID}?view=timeline`);
  });

  it('does not lead to the last workspace of another account in the same browser', async () => {
    const other = '99999999-9999-4999-8999-999999999999';
    otherWorkspaces = [{ id: other, name: 'Other', slug: 'other', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
    window.localStorage.setItem('devflow.workspace.v1:user-1', WS_ID);
    window.localStorage.setItem('devflow.workspace.v1:user-2', other);
    window.localStorage.setItem('devflow.workspace.v1', other);
    await open('/boards');
    otherWorkspaces = [];
    window.localStorage.clear();
    expect(address).toBe(`/boards/${BOARD_ID}`);
  });

  it('opens Kanban first, and the view that a link names', async () => {
    await open(`/boards/${BOARD_ID}`);
    expect(selected()).toBe('Kanban');
    expect(container?.querySelectorAll('article')).toHaveLength(2);
    act(() => root?.unmount());
    root = createRoot(container!);
    await open(`/boards/${BOARD_ID}?view=timeline`);
    expect(selected()).toBe('Tiến độ');
    act(() => root?.unmount());
    root = createRoot(container!);
    await open(`/boards/${BOARD_ID}?view=nonsense`);
    expect(selected()).toBe('Kanban');
  });

  it('keeps the named view when /boards leads on to the first board', async () => {
    await open(`/boards?workspace=${WS_ID}&view=list`);
    await settle();
    expect(address).toBe(`/boards/${BOARD_ID}?view=list`);
    expect(selected()).toBe('Danh sách');
  });

  it('writes the chosen view to the address and keeps the rest of it', async () => {
    await open(`/boards/${BOARD_ID}?workspace=${WS_ID}`);
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-list"]')?.click());
    expect(address).toBe(`/boards/${BOARD_ID}?workspace=${WS_ID}&view=list`);
    expect(selected()).toBe('Danh sách');
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="board-view-tab-kanban"]')?.click());
    expect(address).toBe(`/boards/${BOARD_ID}?workspace=${WS_ID}`);
  });

  it('shows the board tools without a menu, with the number of archived cards', async () => {
    await open(`/boards/${BOARD_ID}`);
    const tools = container?.querySelector('[role="group"][aria-label="Công cụ"]');
    expect(Array.from(tools!.querySelectorAll('button')).map((item) => item.textContent?.trim())).toEqual([
      'Cài đặt board', 'Bộ lọc', 'Tiến độ và lịch sử', 'Trường tùy chỉnh', 'Xuất board', 'Nhãn', 'Đã lưu trữ (7)', 'Thông báo bảng', 'Thêm cột',
    ]);
    await act(async () => button('Thêm cột')?.click());
    expect(document.querySelector('dialog[open], [role="dialog"]')?.textContent).toContain('cột');
  });

  it('filters by one of the people with tasks and back', async () => {
    await open(`/boards/${BOARD_ID}`);
    const person = container!.querySelector<HTMLButtonElement>('[role="group"][aria-label="Lọc theo người phụ trách"] button')!;
    await act(async () => person.click());
    expect(person.getAttribute('aria-pressed')).toBe('true');
    expect(Array.from(container!.querySelectorAll('article')).map((card) => card.id)).toEqual([`task-drop-${TASK_1}`]);
    await act(async () => person.click());
    expect(container?.querySelectorAll('article')).toHaveLength(2);
  });
});
