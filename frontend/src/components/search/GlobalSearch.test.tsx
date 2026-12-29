// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type WorkspaceTaskSearchPageResponse, type WorkspaceSummary } from '../../types/board';
import { GlobalSearch } from './GlobalSearch';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const workspaces: WorkspaceSummary[] = [
  { id: 'ws-1', name: 'Workspace One', slug: 'ws-1', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z' },
  { id: 'ws-2', name: 'Workspace Two', slug: 'ws-2', role: 'MEMBER', createdAt: '2026-01-01T00:00:00Z' },
];

function page(items: WorkspaceTaskSearchPageResponse['items'], pageNumber = 0, totalPages = 1): WorkspaceTaskSearchPageResponse {
  return { items, page: pageNumber, size: 20, totalElements: totalPages === 1 ? items.length : totalPages, totalPages };
}

const firstResult = {
  taskId: 'task-1', workspaceId: 'ws-1', boardId: 'board-1', boardName: 'Board One', taskKey: 'T-001',
  title: 'First result', status: 'TODO' as const, priority: 'HIGH' as const, dueDate: '2026-12-12T00:00:00Z',
};
const secondResult = {
  taskId: 'task-2', workspaceId: 'ws-1', boardId: 'board-2', boardName: 'Board Two', taskKey: 'T-002',
  title: 'Second result', status: 'DONE' as const, priority: 'LOW' as const, dueDate: null,
};

function LocationProbe() {
  const location = useLocation();
  return <output data-testid="location">{`${location.pathname}${location.search}`}</output>;
}

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('GlobalSearch', () => {
  let root: Root | null = null;
  let container: HTMLDivElement;
  const request = vi.fn();
  let searchHandler: (query: string, workspaceId: string, pageNumber: number, signal?: AbortSignal) => Promise<WorkspaceTaskSearchPageResponse>;

  function authenticated() {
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
  }

  async function render() {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards?workspace=ws-1']}>
          <GlobalSearch />
          <LocationProbe />
        </MemoryRouter>,
      );
    });
    await flush();
  }

  async function flush() {
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
    });
  }

  async function openWithShortcut() {
    await act(async () => {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', ctrlKey: true, bubbles: true }));
    });
    await flush();
  }

  async function type(value: string) {
    const input = container.querySelector<HTMLInputElement>('input[aria-label="Từ khóa tìm kiếm"]');
    if (!input) throw new Error('Search input not found');
    await act(async () => setNativeValue(input, value));
    await act(async () => { vi.advanceTimersByTime(260); });
    await flush();
  }

  beforeEach(() => {
    vi.useFakeTimers();
    vi.clearAllMocks();
    searchHandler = async () => page([firstResult, secondResult]);
    request.mockImplementation((input: string, init?: RequestInit) => {
      if (input === '/api/v1/auth/workspaces') return Promise.resolve(workspaces);
      if (input.startsWith('/api/v1/workspaces/') && input.includes('/tasks/search?')) {
        const url = new URL(input, 'https://devflow.local');
        const workspaceId = url.pathname.split('/')[4];
        const query = url.searchParams.get('q') ?? '';
        const pageNumber = Number(url.searchParams.get('page') ?? '0');
        return searchHandler(query, workspaceId, pageNumber, init?.signal ?? undefined);
      }
      return Promise.reject(new Error(`Unexpected request ${input}`));
    });
    authenticated();
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    if (container.parentNode) container.parentNode.removeChild(container);
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it('does not open behind a modal that owns keyboard focus', async () => {
    await render();
    const dialog = document.createElement('dialog');
    dialog.open = true;
    document.body.append(dialog);
    try {
      await openWithShortcut();
      expect(container.querySelector('[role="dialog"]')).toBeNull();
    } finally {
      dialog.remove();
    }
    await openWithShortcut();
    expect(container.querySelector('[role="dialog"]')).not.toBeNull();
  });

  it('opens from the on-screen control and from Ctrl/Cmd+K', async () => {
    await render();
    const trigger = container.querySelector<HTMLButtonElement>('button[aria-keyshortcuts~="Control+K"]');
    expect(trigger).not.toBeNull();
    await act(async () => trigger?.click());
    await flush();
    expect(container.querySelector('[role="dialog"]')).not.toBeNull();
    expect(container.querySelector<HTMLInputElement>('input[aria-label="Từ khóa tìm kiếm"]')).not.toBeNull();
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Đóng tìm kiếm"]')?.click());
    await flush();
    expect(container.querySelector('[role="dialog"]')).toBeNull();

    await openWithShortcut();
    expect(container.querySelector('[role="dialog"]')).not.toBeNull();
  });

  it('wraps Tab in the search dialog and returns focus to its trigger', async () => {
    await render();
    const trigger = container.querySelector<HTMLButtonElement>('button[aria-keyshortcuts]')!;
    trigger.focus();
    await act(async () => trigger.click());
    await act(async () => { vi.advanceTimersByTime(20); });
    const input = container.querySelector('input')!;
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true }));
    expect(document.activeElement).toBe(container.querySelector('select'));
    document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true }));
    expect(document.activeElement).toBe(input);
    await act(async () => { input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true })); });
    await act(async () => { vi.advanceTimersByTime(20); });
    expect(document.activeElement).toBe(container.querySelector('button[aria-keyshortcuts]'));
  });

  it('shows a workspace load failure before typing and preserves retry when typing', async () => {
    request.mockRejectedValueOnce(new ApiError('unavailable', 503));
    await render();
    await openWithShortcut();
    expect(container.querySelector('[role="alert"]')).not.toBeNull();
    await type('needle');
    expect(container.querySelector('[role="alert"]')).not.toBeNull();
    await act(async () => container.querySelector<HTMLButtonElement>('[role="alert"] button')?.click());
    await flush();
    expect(container.textContent).toContain('First result');
  });

  it('keeps a pending request when whitespace does not change its query', async () => {
    let resolveSearch!: (value: WorkspaceTaskSearchPageResponse) => void;
    searchHandler = () => new Promise((resolve) => { resolveSearch = resolve; });
    await render();
    await openWithShortcut();
    await type('needle');
    await type('needle ');
    await act(async () => resolveSearch(page([firstResult])));
    expect(container.textContent).toContain('First result');
  });

  it('debounces, ignores queries under three characters and guards against stale responses', async () => {
    let resolveOld: ((value: WorkspaceTaskSearchPageResponse) => void) | undefined;
    let resolveNew: ((value: WorkspaceTaskSearchPageResponse) => void) | undefined;
    searchHandler = (query) => new Promise((resolve) => {
      if (query === 'old') resolveOld = resolve;
      else resolveNew = resolve;
    });
    await render();
    await openWithShortcut();

    await type('ol');
    expect(request.mock.calls.some(([path]) => String(path).includes('/tasks/search'))).toBe(false);

    await type('old');
    expect(request.mock.calls.some(([path]) => String(path).includes('q=old'))).toBe(true);

    await type('new');
    resolveOld?.(page([{ ...firstResult, title: 'Old result' }]));
    resolveNew?.(page([{ ...secondResult, title: 'New result' }]));
    await flush();
    expect(container.textContent).toContain('New result');
    expect(container.textContent).not.toContain('Old result');
  });

  it('invalidates an in-flight response as soon as the query changes, before the debounce fires', async () => {
    let resolveOld: ((value: WorkspaceTaskSearchPageResponse) => void) | undefined;
    let resolveNew: ((value: WorkspaceTaskSearchPageResponse) => void) | undefined;
    let oldSignal: AbortSignal | undefined;
    searchHandler = (query, _workspaceId, _pageNumber, signal) => new Promise((resolve) => {
      if (query === 'old') {
        oldSignal = signal;
        resolveOld = resolve;
      }
      else resolveNew = resolve;
    });
    await render();
    await openWithShortcut();
    await type('old');

    const input = container.querySelector<HTMLInputElement>('input[aria-label="Từ khóa tìm kiếm"]');
    await act(async () => {
      if (input) setNativeValue(input, 'new');
    });
    await flush();
    expect(oldSignal?.aborted).toBe(true);
    resolveOld?.(page([{ ...firstResult, title: 'Old result' }]));
    await flush();
    expect(container.textContent).not.toContain('Old result');

    await act(async () => { vi.advanceTimersByTime(260); });
    await flush();
    resolveNew?.(page([{ ...secondResult, title: 'New result' }]));
    await flush();
    expect(container.textContent).toContain('New result');
  });

  it('reloads results when the workspace changes and pages forward', async () => {
    searchHandler = async (_query, workspaceId, pageNumber) => page(
      [{ ...firstResult, title: `${workspaceId}-page-${pageNumber}` }],
      pageNumber,
      2,
    );
    await render();
    await openWithShortcut();
    await type('needle');
    expect(container.textContent).toContain('ws-1-page-0');

    const picker = container.querySelector<HTMLSelectElement>('#global-search-workspace');
    await act(async () => {
      if (!picker) return;
      Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(picker, 'ws-2');
      picker.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await flush();
    expect(container.textContent).toContain('ws-2-page-0');

    const next = Array.from(container.querySelectorAll<HTMLButtonElement>('button')).find((button) => button.textContent?.includes('Sau'));
    await act(async () => next?.click());
    await flush();
    expect(container.textContent).toContain('ws-2-page-1');
    expect(request.mock.calls.some(([path]) => String(path).includes('page=1'))).toBe(true);
  });

  it('selects a result with the keyboard and opens the board deep link', async () => {
    await render();
    await openWithShortcut();
    await type('needle');
    const input = container.querySelector<HTMLInputElement>('input[aria-label="Từ khóa tìm kiếm"]');
    await act(async () => {
      input?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    });
    await flush();
    expect(container.querySelector('[data-testid="location"]')?.textContent).toBe('/boards/board-1?task=task-1');
  });

  it('does not open a result while an input method is composing', async () => {
    await render();
    await openWithShortcut();
    await type('needle');
    const input = container.querySelector<HTMLInputElement>('input[aria-label="Từ khóa tìm kiếm"]');
    await act(async () => {
      input?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing: true, bubbles: true }));
    });
    await flush();
    expect(container.querySelector('[data-testid="location"]')?.textContent).not.toContain('task-1');
  });

  it('closes on Escape and shows a recoverable error with retry', async () => {
    searchHandler = async () => { throw new ApiError('unavailable', 503); };
    await render();
    await openWithShortcut();
    await type('needle');
    expect(container.textContent).toContain('tạm thời không khả dụng');

    searchHandler = async () => page([firstResult]);
    const retry = Array.from(container.querySelectorAll<HTMLButtonElement>('button')).find((button) => button.textContent?.includes('Thử lại'));
    await act(async () => retry?.click());
    await flush();
    expect(container.textContent).toContain('First result');

    await act(async () => {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    await flush();
    expect(container.querySelector('[role="dialog"]')).toBeNull();
  });
});
