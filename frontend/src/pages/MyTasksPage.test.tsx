// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { ApiError, type MyTaskPageResponse, type WorkspaceSummary } from '../types/board';
import MyTasksPage from './MyTasksPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const workspaces: WorkspaceSummary[] = [
  { id: 'ws-1', name: 'Workspace One', slug: 'ws-one', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z' },
  { id: 'ws-2', name: 'Workspace Two', slug: 'ws-two', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z' },
];

const tasks: MyTaskPageResponse = {
  items: [
    {
      taskId: 'task-1', taskKey: 'T-001', title: 'Ship search', columnId: 'col-1', boardId: 'board-1',
      boardName: 'Board One', workspaceId: 'ws-1', workspaceName: 'Workspace One', status: 'IN_PROGRESS',
      priority: 'HIGH', dueDate: '2026-12-12T10:00:00Z',
    },
    {
      taskId: 'task-2', taskKey: 'T-002', title: 'Write tests', columnId: 'col-2', boardId: 'board-2',
      boardName: 'Board Two', workspaceId: 'ws-2', workspaceName: 'Workspace Two', status: 'TODO',
      priority: 'URGENT', dueDate: null,
    },
  ],
  page: 0,
  size: 20,
  totalElements: 2,
  totalPages: 1,
};

function setNativeValue(element: HTMLInputElement | HTMLSelectElement, value: string) {
  const prototype = element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

describe('MyTasksPage', () => {
  let root: Root | null = null;
  let container: HTMLDivElement;
  const request = vi.fn();
  let tasksHandler: (path: string) => Promise<MyTaskPageResponse>;

  async function flush() {
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
  }

  async function render() {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    await act(async () => {
      root?.render(<MemoryRouter initialEntries={['/my-tasks']}><MyTasksPage /></MemoryRouter>);
    });
    await flush();
  }

  beforeEach(() => {
    vi.clearAllMocks();
    tasksHandler = async () => tasks;
    request.mockImplementation((input: string) => {
      if (input === '/api/v1/auth/workspaces') return Promise.resolve(workspaces);
      if (input.startsWith('/api/v1/tasks/me?')) return tasksHandler(input);
      return Promise.reject(new Error(`Unexpected request ${input}`));
    });
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'user@devflow.dev', fullName: 'Test User', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    if (container.parentNode) container.parentNode.removeChild(container);
    vi.restoreAllMocks();
  });

  it('renders assignments with board, workspace and board deep links', async () => {
    await render();
    expect(container.textContent).toContain('Ship search');
    expect(container.textContent).toContain('Board One');
    expect(container.textContent).toContain('Workspace One');
    expect(container.textContent).toContain('2 công việc');
    const links = Array.from(container.querySelectorAll<HTMLAnchorElement>('a'));
    expect(links.some((link) => link.getAttribute('href') === '/boards/board-1?task=task-1')).toBe(true);
    expect(links.some((link) => link.getAttribute('href') === '/boards/board-2?task=task-2')).toBe(true);
  });

  it('sends allowlisted filters and paging to the API', async () => {
    tasksHandler = async () => ({ ...tasks, totalPages: 2 });
    await render();
    const selects = container.querySelectorAll<HTMLSelectElement>('select');
    const workspace = selects.item(0);
    const priority = selects.item(1);
    const status = selects.item(2);
    await act(async () => setNativeValue(workspace, 'ws-2'));
    await flush();
    await act(async () => setNativeValue(priority, 'URGENT'));
    await flush();
    await act(async () => setNativeValue(status, 'TODO'));
    await flush();
    const lastPath = String(request.mock.calls.at(-1)?.[0] ?? '');
    expect(lastPath).toContain('workspaceId=ws-2');
    expect(lastPath).toContain('priority=URGENT');
    expect(lastPath).toContain('status=TODO');
    expect(lastPath).toContain('page=0');

    const next = Array.from(container.querySelectorAll<HTMLButtonElement>('button')).find((button) => button.textContent?.includes('Trang sau'));
    await act(async () => next?.click());
    await flush();
    expect(String(request.mock.calls.at(-1)?.[0] ?? '')).toContain('page=1');
  });

  it('filters due dates by calendar days in the browser time zone', async () => {
    const resolved = Intl.DateTimeFormat().resolvedOptions();
    vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions')
      .mockReturnValue({ ...resolved, timeZone: 'Asia/Ho_Chi_Minh' });
    await render();
    expect(String(request.mock.calls.at(-1)?.[0] ?? '')).not.toContain('timeZone');

    const [dueFrom, dueTo] = Array.from(container.querySelectorAll<HTMLInputElement>('input[type="date"]'));
    await act(async () => setNativeValue(dueFrom, '2026-12-25'));
    await flush();
    await act(async () => setNativeValue(dueTo, '2026-12-25'));
    await flush();
    const params = new URLSearchParams(String(request.mock.calls.at(-1)?.[0] ?? '').split('?')[1]);
    expect(params.get('dueFrom')).toBe('2026-12-25');
    expect(params.get('dueTo')).toBe('2026-12-25');
    expect(params.get('timeZone')).toBe('Asia/Ho_Chi_Minh');
  });

  it('shows an empty state when there are no assignments', async () => {
    tasksHandler = async () => ({ items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 });
    await render();
    expect(container.textContent).toContain('Bạn chưa có công việc nào');
  });

  it('shows a safe error and recovers when the user retries', async () => {
    let attempts = 0;
    tasksHandler = async () => {
      attempts += 1;
      if (attempts === 1) throw new ApiError('unavailable', 503);
      return tasks;
    };
    await render();
    expect(container.textContent).toContain('tạm thời chưa tải được');
    const retry = Array.from(container.querySelectorAll<HTMLButtonElement>('button')).find((button) => button.textContent?.includes('Thử lại'));
    await act(async () => retry?.click());
    await flush();
    expect(container.textContent).toContain('Ship search');
  });

  it('reports a revoked workspace filter safely without partial data', async () => {
    tasksHandler = async () => { throw new ApiError('not found', 404); };
    await render();
    expect(container.textContent).toContain('không còn khả dụng hoặc bạn không còn quyền truy cập');
    expect(container.querySelector('a[href^="/boards/"]')).toBeNull();
  });
});
