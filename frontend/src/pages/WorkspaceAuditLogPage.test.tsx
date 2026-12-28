// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { ApiError } from '../types/board';
import WorkspaceAuditLogPage from './WorkspaceAuditLogPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_1 = '11111111-1111-4111-8111-111111111111';
const WS_2 = '11111111-1111-4111-8111-222222222222';
const CUTOFF = '2026-12-16T10:11:12.123456Z';

const ITEMS = [
  {
    id: 'AUTH:1',
    source: 'AUTH',
    action: 'WORKSPACE_SETTINGS_UPDATED',
    resourceType: 'WORKSPACE',
    resourceId: WS_1,
    actorKind: 'USER',
    actorId: 'u-1',
    changedFields: ['defaultBoardId', 'name'],
    occurredAt: '2026-12-16T09:00:00Z',
  },
  {
    id: 'BOARD:2',
    source: 'BOARD',
    action: 'TASK_MOVED',
    resourceType: 'TASK',
    resourceId: 'task-1',
    actorKind: 'SYSTEM_GIT',
    actorId: null,
    changedFields: [],
    occurredAt: '2026-12-16T08:00:00Z',
  },
];

let root: Root | null = null;
let container: HTMLDivElement | null = null;
let currentUrl = '';

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 20)));

function LocationProbe({ onChange }: { onChange(url: string): void }) {
  const location = useLocation();
  onChange(`${location.pathname}${location.search}`);
  return null;
}

function NavigateProbe({ onReady }: { onReady(navigate: (path: string) => void): void }) {
  const navigate = useNavigate();
  onReady(navigate);
  return null;
}

function jsonResponse(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json', ...headers },
  });
}

function mockAuth(options: { request: (path: string, init?: RequestInit) => Promise<unknown>; getValidAccessToken?: ReturnType<typeof vi.fn> }) {
  vi.spyOn(authModule, 'useAuth').mockReturnValue({
    user: { id: 'u-1', email: 'owner@devflow.test', fullName: 'Owner', avatarUrl: null },
    ready: true,
    sessionGeneration: 1,
    sessionEnd: null,
    signIn: vi.fn(),
    signOut: vi.fn(),
    endDeletedAccountSession: vi.fn(),
    completeOAuthLogin: vi.fn(),
    endUnlinkedSession: vi.fn(),
    getValidAccessToken: (options.getValidAccessToken ?? vi.fn().mockResolvedValue('token')) as unknown as ReturnType<typeof authModule.useAuth>['getValidAccessToken'],
    request: vi.fn(options.request) as unknown as ReturnType<typeof authModule.useAuth>['request'],
  });
}

async function renderAt(initialEntry: string) {
  await act(async () => {
    root?.render(
      <StrictMode>
        <MemoryRouter initialEntries={[initialEntry]}>
          <LocationProbe onChange={(url) => { currentUrl = url; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} />
            <Route path="*" element={null} />
          </Routes>
        </MemoryRouter>
      </StrictMode>,
    );
  });
  await settle();
  await settle();
}

function buttonWithText(label: string, scope: ParentNode = container as HTMLElement) {
  return Array.from(scope.querySelectorAll('button')).find((button) =>
    button.textContent?.replace(/\s+/g, ' ').trim().includes(label)) as HTMLButtonElement | undefined;
}

function setInputValue(input: HTMLInputElement | HTMLSelectElement, value: string) {
  const prototype = input instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event(input instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

function parseUrl(path: string) {
  return new URLSearchParams(path.split('?')[1] ?? '');
}

/** The page also reads the member names; these are the calls for the log itself. */
function logCalls(mock: { mock: { calls: unknown[][] } }) {
  return mock.mock.calls.map(([path]) => String(path)).filter((path) => path.startsWith('/api/v1/audit-logs?'));
}

function pageResponse(overrides: Record<string, unknown> = {}) {
  return {
    items: ITEMS,
    page: 0,
    size: 50,
    hasNext: false,
    pageLimitReached: false,
    cutoff: CUTOFF,
    ...overrides,
  };
}

beforeEach(() => {
  window.history.replaceState(null, '', '/');
});

afterEach(() => {
  if (root) {
    act(() => root?.unmount());
    root = null;
  }
  container?.remove();
  container = null;
  currentUrl = '';
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.useRealTimers();
});

function mountContainer() {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
}

describe('WorkspaceAuditLogPage', () => {
  it('renders inert audit rows, the data-until cutoff with UTC tooltip, and the page-limit banner', async () => {
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) {
        return pageResponse({
          hasNext: false,
          pageLimitReached: true,
          items: [
            ...ITEMS,
            {
              ...ITEMS[0],
              id: 'AUTH:3',
              action: '<img src=x onerror="alert(1)">',
              changedFields: ['<script>alert(1)</script>'],
            },
          ],
        });
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);

    expect(currentUrl).toContain(`/workspaces/${WS_1}/audit-logs?`);
    const params = parseUrl(currentUrl);
    expect(params.get('cutoff')).toBe(CUTOFF);

    const first = requestMock.mock.calls[0][0] as string;
    expect(parseUrl(first).get('workspaceId')).toBe(WS_1);
    expect(parseUrl(first).has('page')).toBe(false);
    expect(parseUrl(first).get('cutoff')).toBeNull();

    const cells = Array.from(container!.querySelectorAll('tbody tr')).map((row) =>
      Array.from(row.querySelectorAll('td')).map((cell) => cell.textContent));
    expect(cells[0].slice(1, 6)).toEqual(['Quản trị workspace', 'Cập nhật cài đặt workspace', 'Workspace', 'Chưa rõ tên', 'board mặc định, tên']);
    expect(cells[1].slice(1, 6)).toEqual(['Hoạt động board', 'Chuyển công việc', 'Công việc', 'Hệ thống', '—']);
    // An action this build does not know stays visible as its code.
    expect(cells[2][2]).toBe('<img src=x onerror="alert(1)">');
    expect(container?.textContent).toContain('Dữ liệu đến');
    expect(container?.querySelector('[data-testid="audit-cutoff"]')?.getAttribute('title')).toBe('2026-12-16 10:11:12.123 UTC');
    expect(container?.querySelector('[data-testid="audit-page-limit-banner"]')?.textContent).toContain('Đã đạt giới hạn 200 trang');
    // No raw HTML element was injected; markup-like values stay text.
    expect(container?.querySelector('img')).toBeNull();
    expect(container?.querySelector('script')).toBeNull();
    expect(container?.textContent).toContain('<img src=x onerror="alert(1)">');
  });

  it('preserves the cutoff and hidden workspaceId on page flip, reload, and source/action filters reset page and cutoff', async () => {
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) {
        const params = parseUrl(path);
        const page = Number(params.get('page') ?? '0');
        return pageResponse({ page, hasNext: true, cutoff: params.get('cutoff') ?? CUTOFF });
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    await settle();

    expect(parseUrl(currentUrl).get('cutoff')).toBe(CUTOFF);

    const nextButton = buttonWithText('Trang sau')!;
    expect(nextButton.disabled).toBe(false);
    await act(async () => {
      nextButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    const afterFlip = parseUrl(currentUrl);
    expect(afterFlip.get('page')).toBe('1');
    expect(afterFlip.get('cutoff')).toBe(CUTOFF);
    const pageCalls = requestMock.mock.calls.map(([path]) => String(path)).filter((path) => parseUrl(path).get('page') === '1');
    expect(pageCalls).toHaveLength(1);
    expect(parseUrl(pageCalls[0]).get('cutoff')).toBe(CUTOFF);

    // Choosing the "Quản trị workspace" source filter resets page and cutoff.
    const authFilter = buttonWithText('Quản trị workspace')!;
    await act(async () => {
      authFilter.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    const afterSource = parseUrl(currentUrl);
    expect(afterSource.get('source')).toBe('AUTH');
    expect(afterSource.get('page')).toBeNull();
    const sourceCall = logCalls(requestMock).at(-1)!;
    expect(parseUrl(sourceCall).get('source')).toBe('AUTH');
    expect(parseUrl(sourceCall).get('page')).toBeNull();
    expect(parseUrl(sourceCall).get('cutoff')).toBeNull();
    // The server-minted cutoff for the new filter scope is persisted again.
    expect(parseUrl(currentUrl).get('cutoff')).toBe(CUTOFF);

    // Changing back to all + selecting an action resets again.
    await act(async () => {
      buttonWithText('Tất cả')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    const actionSelect = container!.querySelector<HTMLSelectElement>('select[aria-label="Hành động"]')!;
    const actionBefore = logCalls(requestMock).length;
    await act(async () => {
      setInputValue(actionSelect, 'TASK_MOVED');
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(parseUrl(currentUrl).get('action')).toBe('TASK_MOVED');
    expect(parseUrl(currentUrl).get('cutoff')).toBe(CUTOFF);
    const actionCall = logCalls(requestMock)[actionBefore];
    expect(parseUrl(actionCall).get('action')).toBe('TASK_MOVED');
    expect(parseUrl(actionCall).get('cutoff')).toBeNull();

    // "Tải log mới nhất" clears cutoff and page and mints a fresh cutoff.
    await act(async () => {
      buttonWithText('Trang sau')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(parseUrl(currentUrl).get('page')).toBe('1');
    await act(async () => {
      buttonWithText('Tải log mới nhất')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    const refreshCall = logCalls(requestMock).at(-1)!;
    expect(parseUrl(refreshCall).get('page')).toBeNull();
    expect(parseUrl(refreshCall).get('cutoff')).toBeNull();
    expect(parseUrl(currentUrl).get('page')).toBeNull();
    expect(parseUrl(currentUrl).get('cutoff')).toBe(CUTOFF);
  });

  it('restores filters, page, and cutoff from a shared URL deep link', async () => {
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) {
        return pageResponse({ page: 2, hasNext: false, cutoff: '2026-12-15T00:00:00Z' });
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(
      `/workspaces/${WS_1}/audit-logs?source=BOARD&action=TASK_MOVED&actor=u-9&from=2026-12-01T00:00:00Z&to=2026-12-10T00:00:00Z&cutoff=2026-12-15T00%3A00%3A00Z&page=2`,
    );

    expect(logCalls(requestMock).length).toBeGreaterThanOrEqual(1);
    for (const path of logCalls(requestMock)) {
      const params = parseUrl(path);
      expect(params.get('workspaceId')).toBe(WS_1);
      expect(params.get('source')).toBe('BOARD');
      expect(params.get('action')).toBe('TASK_MOVED');
      expect(params.get('actor')).toBe('u-9');
      expect(params.get('from')).toBe('2026-12-01T00:00:00Z');
      expect(params.get('to')).toBe('2026-12-10T00:00:00Z');
      expect(params.get('cutoff')).toBe('2026-12-15T00:00:00Z');
      expect(params.get('page')).toBe('2');
    }
    expect(container?.querySelector<HTMLSelectElement>('select[aria-label="Nhóm sự kiện"], [role="group"] button[aria-pressed="true"]')?.textContent).toContain('Hoạt động board');
    expect(container?.querySelector<HTMLSelectElement>('select[aria-label="Hành động"]')?.value).toBe('TASK_MOVED');
    expect(container?.textContent).toContain('Trang 3');
  });

  it('shows a validation error for malformed URL filter values instead of fetching an unfiltered feed', async () => {
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
      throw new Error(`Unexpected request ${path}`);
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs?source=UNKNOWN&action=NOT_ALLOWED&page=999`);

    expect(requestMock).not.toHaveBeenCalled();
    expect(container?.textContent).toContain('Bộ lọc nhật ký không hợp lệ');
    expect(container?.querySelector('table')).toBeNull();
  });

  it('maps 400/403/429 list errors to ProblemDetail messages and permission state', async () => {
    let mode: 'invalid' | 'forbidden' | 'rate' = 'invalid';
    const requestMock = vi.fn(async (path: string) => {
      if (!path.startsWith('/api/v1/audit-logs?')) throw new Error(`Unexpected request ${path}`);
      if (mode === 'invalid') {
        throw new ApiError('Bad filter', 400, { status: 400, code: 'INVALID_AUDIT_FILTER', detail: 'from must be before to' });
      }
      if (mode === 'forbidden') {
        throw new ApiError('Forbidden', 403, { status: 403, code: 'WORKSPACE_PERMISSION_DENIED' });
      }
      throw new ApiError('Too many', 429, { status: 429, code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 15 });
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(container?.textContent).toContain('Bộ lọc nhật ký không hợp lệ');
    expect(container?.textContent).not.toContain('from must be before to');

    mode = 'forbidden';
    act(() => root?.unmount());
    root = null;
    container?.remove();
    container = null;
    mountContainer();
    mockAuth({ request: requestMock });
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(container?.textContent).toContain('Không có quyền truy cập');
    expect(container?.querySelector('table')).toBeNull();

    mode = 'rate';
    act(() => root?.unmount());
    root = null;
    container?.remove();
    container = null;
    mountContainer();
    mockAuth({ request: requestMock });
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(container?.textContent).toContain('thử lại sau 15 giây');
  });

  it('downloads CSV and JSON exports without page, preserving active filters and cutoff, and guards duplicate clicks', async () => {
    let resolveBlob: ((response: Response) => void) | null = null;
    let fetchSignal: AbortSignal | undefined;
    const createObjectURL = vi.fn(() => 'blob:audit-1');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', class extends URL { static createObjectURL = createObjectURL; static revokeObjectURL = revokeObjectURL; });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const fetchMock = vi.fn((input: string, init?: RequestInit) => {
      if (input.startsWith('/api/v1/audit-logs/export?')) {
        fetchSignal = init?.signal;
        return new Promise<Response>((resolve) => { resolveBlob = resolve; });
      }
      return Promise.resolve(jsonResponse(200, pageResponse({ cutoff: '2026-12-15T00:00:00Z' })));
    });
    vi.stubGlobal('fetch', fetchMock);
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) return pageResponse({ cutoff: '2026-12-15T00:00:00Z' });
      throw new Error(`Unexpected request ${path}`);
    });
    const getToken = vi.fn(async () => 'jwt-token');
    mockAuth({ request: requestMock, getValidAccessToken: getToken });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs?source=AUTH&action=WORKSPACE_SETTINGS_UPDATED&actor=u-7&cutoff=2026-12-15T00%3A00%3A00Z&page=3`);

    const csvButton = buttonWithText('Xuất CSV')!;
    await act(async () => {
      csvButton.click();
      csvButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    const exports = fetchMock.mock.calls.filter(([input]) => String(input).startsWith('/api/v1/audit-logs/export?'));
    expect(exports).toHaveLength(1);
    const exportUrl = String(exports[0][0]);
    const params = parseUrl(exportUrl);
    expect(params.get('workspaceId')).toBe(WS_1);
    expect(params.get('format')).toBe('csv');
    expect(params.get('source')).toBe('AUTH');
    expect(params.get('action')).toBe('WORKSPACE_SETTINGS_UPDATED');
    expect(params.get('actor')).toBe('u-7');
    expect(params.get('cutoff')).toBe('2026-12-15T00:00:00Z');
    expect(params.has('page')).toBe(false);
    expect(getToken).toHaveBeenCalledTimes(1);
    expect(csvButton.disabled).toBe(true);
    expect(buttonWithText('Xuất JSON')?.disabled).toBe(true);

    await act(async () => {
      resolveBlob?.(new Response(new Blob(['id,action\r\n'], { type: 'text/csv; charset=UTF-8' }), {
        status: 200,
        headers: {
          'Content-Type': 'text/csv; charset=UTF-8',
          'Content-Disposition': 'attachment; filename="workspace-audit.csv"',
        },
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(createObjectURL).toHaveBeenCalledOnce();
    expect(clickSpy).toHaveBeenCalledOnce();
    expect(csvButton.disabled).toBe(false);
    // Revocation is deferred so the browser can read the blob.
    expect(revokeObjectURL).not.toHaveBeenCalled();

    // JSON export uses format=json and still omits page.
    resolveBlob = null;
    await act(async () => {
      buttonWithText('Xuất JSON')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    const jsonExport = fetchMock.mock.calls.filter(([input]) => String(input).includes('format=json'));
    expect(jsonExport).toHaveLength(1);
    expect(parseUrl(String(jsonExport[0][0])).has('page')).toBe(false);
    await act(async () => {
      resolveBlob?.(new Response(new Blob(['[]'], { type: 'application/json; charset=UTF-8' }), {
        status: 200,
        headers: {
          'Content-Type': 'application/json; charset=UTF-8',
          'Content-Disposition': 'attachment; filename="workspace-audit.json"',
        },
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(fetchSignal).toBeInstanceOf(AbortSignal);
  });

  it.each([
    {
      status: 400,
      code: 'INVALID_EXPORT_PARAMETER',
      expected: 'Bộ lọc xuất không hợp lệ',
    },
    {
      status: 422,
      code: 'AUDIT_EXPORT_LIMIT_EXCEEDED',
      expected: 'vượt quá giới hạn xuất',
    },
  ])('displays a ProblemDetail error for a $status export failure while keeping results and filters usable', async ({ status, code, expected }) => {
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const createObjectURL = vi.fn(() => 'blob:unused');
    vi.stubGlobal('URL', class extends URL { static createObjectURL = createObjectURL; static revokeObjectURL = vi.fn(); });
    const fetchMock = vi.fn(async (input: string) => {
      if (input.startsWith('/api/v1/audit-logs/export?')) {
        return jsonResponse(status, { code, title: 'Export failed' });
      }
      return jsonResponse(200, pageResponse());
    });
    vi.stubGlobal('fetch', fetchMock);
    mockAuth({
      request: async (path) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
        throw new Error(`Unexpected request ${path}`);
      },
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);

    await act(async () => {
      buttonWithText('Xuất CSV')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.textContent).toContain(expected);
    expect(container?.querySelector('table')).not.toBeNull();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(false);
  });

  it('clears stale audit content and filters when an export returns 403 and offers a link back to workspaces', async () => {
    const createObjectURL = vi.fn(() => 'blob:unused');
    vi.stubGlobal('URL', class extends URL { static createObjectURL = createObjectURL; static revokeObjectURL = vi.fn(); });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const fetchMock = vi.fn(async (input: string) => {
      if (input.startsWith('/api/v1/audit-logs/export?')) {
        return jsonResponse(403, { code: 'WORKSPACE_PERMISSION_DENIED', title: 'Forbidden' });
      }
      return jsonResponse(200, pageResponse());
    });
    vi.stubGlobal('fetch', fetchMock);
    mockAuth({
      request: async (path) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
        throw new Error(`Unexpected request ${path}`);
      },
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(container?.querySelector('table')).not.toBeNull();

    await act(async () => {
      buttonWithText('Xuất CSV')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    expect(container?.textContent).toContain('Không có quyền truy cập');
    expect(container?.textContent).toContain('Bạn không có quyền xuất nhật ký kiểm toán');
    expect(container?.querySelector('table')).toBeNull();
    expect(container?.querySelector('form')).toBeNull();
    expect(container?.textContent).not.toContain('WORKSPACE_SETTINGS_UPDATED');
    expect(container?.querySelector('a[href="/workspaces"]')).not.toBeNull();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(clickSpy).not.toHaveBeenCalled();
  });

  it('says that only Board is unavailable, and shows workspace administration events on request', async () => {
    let boardDown = true;
    const requestMock = vi.fn(async (path: string) => {
      const query = new URL(path, 'http://local.test').searchParams;
      if (boardDown && query.get('source') !== 'AUTH') {
        throw new ApiError('Down', 503, { status: 503, code: 'AUDIT_SOURCE_UNAVAILABLE', detail: 'Server text' });
      }
      return pageResponse(query.get('source') === 'AUTH' ? { items: [ITEMS[0]] } : {});
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs?action=TASK_MOVED&page=2&cutoff=${CUTOFF}`);

    const alert = container!.querySelector('[role="alert"]')!;
    expect(alert.textContent).toContain('Chưa đọc được hoạt động trên board');
    expect(alert.textContent).not.toContain('Server text');
    expect(container!.querySelector('table')).toBeNull();
    expect(buttonWithText('Thử lại')).toBeDefined();
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(true);

    await act(async () => { buttonWithText('Xem sự kiện quản trị workspace')!.click(); });
    await settle();
    await settle();
    const query = new URL(currentUrl, 'http://local.test').searchParams;
    expect(query.get('source')).toBe('AUTH');
    expect(query.get('action')).toBeNull();
    expect(query.get('page')).toBeNull();
    expect(container!.querySelector('[role="alert"]')).toBeNull();
    expect(container!.textContent).toContain('WORKSPACE_SETTINGS_UPDATED');
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(false);

    boardDown = false;
    await act(async () => { buttonWithText('Tất cả')!.click(); });
    await settle();
    await settle();
    expect(container!.textContent).toContain('TASK_MOVED');
    expect(buttonWithText('Xem sự kiện quản trị workspace')).toBeUndefined();
  });

  it('offers no other filter when the whole audit log fails', async () => {
    mockAuth({ request: async () => { throw new ApiError('Down', 503, { status: 503, code: 'UPSTREAM_UNAVAILABLE' }); } });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(container!.querySelector('[role="alert"]')).not.toBeNull();
    expect(buttonWithText('Xem sự kiện quản trị workspace')).toBeUndefined();
  });

  it.each([
    {
      status: 503,
      code: 'AUDIT_SOURCE_UNAVAILABLE',
      retryAfterSeconds: 2,
      expected: 'Chưa đọc được hoạt động trên board',
    },
    {
      status: 429,
      code: 'AUDIT_EXPORT_BUSY',
      retryAfterSeconds: 2,
      expected: 'thử lại sau 2 giây',
    },
    {
      status: 503,
      code: 'AUDIT_EXPORT_BUSY',
      retryAfterSeconds: 2,
      expected: 'Không thể xuất nhật ký lúc này',
    },
  ])('keeps results available, skips download, and respects Retry-After wait for $status export failure', async ({ status, code, retryAfterSeconds, expected }) => {
    vi.useFakeTimers();
    const createObjectURL = vi.fn(() => 'blob:unused');
    vi.stubGlobal('URL', class extends URL { static createObjectURL = createObjectURL; static revokeObjectURL = vi.fn(); });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const fetchMock = vi.fn(async (input: string) => {
      if (input.startsWith('/api/v1/audit-logs/export?')) {
        return jsonResponse(
          status,
          { code, title: 'Export failed', retryAfterSeconds },
          { 'Retry-After': String(retryAfterSeconds) },
        );
      }
      return jsonResponse(200, pageResponse());
    });
    vi.stubGlobal('fetch', fetchMock);
    mockAuth({
      request: async (path) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
        throw new Error(`Unexpected request ${path}`);
      },
    });
    mountContainer();
    await act(async () => {
      root?.render(
        <StrictMode>
          <MemoryRouter initialEntries={[`/workspaces/${WS_1}/audit-logs`]}>
            <LocationProbe onChange={(url) => { currentUrl = url; }} />
            <Routes>
              <Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} />
            </Routes>
          </MemoryRouter>
        </StrictMode>,
      );
      await vi.advanceTimersByTimeAsync(50);
    });

    await act(async () => {
      buttonWithText('Xuất CSV')?.click();
      await vi.advanceTimersByTimeAsync(50);
    });

    expect(container?.textContent).toContain(expected);
    expect(container?.querySelector('table')).not.toBeNull();
    expect(container?.querySelector('form')).not.toBeNull();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(clickSpy).not.toHaveBeenCalled();
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(true);
    expect(buttonWithText('Xuất JSON')?.disabled).toBe(true);

    // Clicking again while cooling down must not send another export request.
    await act(async () => {
      buttonWithText('Xuất CSV')?.click();
      await vi.advanceTimersByTimeAsync(500);
    });
    expect(fetchMock.mock.calls.filter(([input]) => String(input).startsWith('/api/v1/audit-logs/export?'))).toHaveLength(1);
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(true);

    await act(async () => {
      await vi.advanceTimersByTimeAsync(retryAfterSeconds * 1000);
    });
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(false);
    expect(buttonWithText('Xuất JSON')?.disabled).toBe(false);
  });

  it('shows retry on list load failure, empty state on zero rows, and discards late responses ignoring AbortSignal', async () => {
    let unavailable = true;
    const requestMock = vi.fn(async (path: string) => {
      if (path.startsWith('/api/v1/audit-logs?')) {

        if (unavailable) throw new ApiError('Down', 503, { status: 503, title: 'Audit unavailable' });
        return pageResponse({ items: [], hasNext: false });
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mockAuth({ request: requestMock });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Không tải được nhật ký kiểm toán.');
    unavailable = false;
    const retryButton = buttonWithText('Thử lại')!;
    expect(retryButton).toBeDefined();
    await act(async () => {
      retryButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    expect(container?.textContent).toContain('Không có sự kiện nào khớp bộ lọc.');
    expect(buttonWithText('Trang trước')?.disabled).toBe(true);
    expect(buttonWithText('Trang sau')?.disabled).toBe(true);
  });

  it('discards a late audit list response from workspace A that ignores AbortSignal after switching to B', async () => {
    let resolveFirst: ((value: unknown) => void) | null = null;
    let navigateTo: ((path: string) => void) | null = null;
    mockAuth({
      request: async (path) => {
        const params = parseUrl(path);
        if (params.get('workspaceId') === WS_1) {
          return await new Promise((resolve) => { resolveFirst = resolve; });
        }
        return pageResponse({
          items: [{ ...ITEMS[0], id: 'AUTH:WS2', action: 'WORKSPACE_INVITATION_CREATED', resourceId: WS_2 }],
        });
      },
    });
    mountContainer();
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_1}/audit-logs`]}>
          <NavigateProbe onReady={(navigate) => { navigateTo = navigate; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();

    await act(async () => {
      navigateTo?.(`/workspaces/${WS_2}/audit-logs`);
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.textContent).toContain('WORKSPACE_INVITATION_CREATED');

    await act(async () => {
      resolveFirst?.(pageResponse({
        items: [{ ...ITEMS[0], id: 'AUTH:LEAKED', action: 'WORKSPACE_OWNERSHIP_TRANSFERRED', resourceId: WS_1 }],
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.textContent).toContain('WORKSPACE_INVITATION_CREATED');
    expect(container?.querySelector('tbody')?.textContent).not.toContain('WORKSPACE_OWNERSHIP_TRANSFERRED');
  });

  it('disables downloads until the list provides a cutoff', async () => {
    let finish!: (value: unknown) => void;
    mockAuth({ request: () => new Promise((resolve) => { finish = resolve; }) });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(true);
    expect(buttonWithText('Xuất JSON')?.disabled).toBe(true);
    await act(async () => { finish(pageResponse()); });
    await settle();
    expect(buttonWithText('Xuất CSV')?.disabled).toBe(false);
  });

  it('cancels a pending export when refreshing the list reveals revoked access', async () => {
    let denied = false;
    let signal: AbortSignal | undefined;
    let finish!: (response: Response) => void;
    vi.stubGlobal('fetch', vi.fn((_input: string, init?: RequestInit) => {
      signal = init?.signal ?? undefined;
      return new Promise<Response>((resolve) => { finish = resolve; });
    }));
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    mockAuth({ request: async () => {
      if (denied) throw new ApiError('Forbidden', 403);
      return pageResponse();
    } });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    await act(async () => { buttonWithText('Xuất CSV')!.click(); });
    expect(signal?.aborted).toBe(false);
    denied = true;
    await act(async () => { buttonWithText('Tải log mới nhất')!.click(); });
    await settle();
    expect(container?.textContent).toContain('Không có quyền truy cập');
    expect(signal?.aborted).toBe(true);
    await act(async () => { finish(new Response('data', { headers: { 'Content-Type': 'text/csv' } })); });
    expect(download).not.toHaveBeenCalled();
  });

  it('aborts an in-flight export and revokes its blob URL when the workspace changes', async () => {
    let exportSignal: AbortSignal | undefined;
    let resolveBlob: ((response: Response) => void) | null = null;
    const createObjectURL = vi.fn(() => 'blob:audit-2');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', class extends URL { static createObjectURL = createObjectURL; static revokeObjectURL = revokeObjectURL; });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const fetchMock = vi.fn((input: string, init?: RequestInit) => {
      if (input.startsWith('/api/v1/audit-logs/export?')) {
        exportSignal = init?.signal;
        return new Promise<Response>((resolve) => { resolveBlob = resolve; });
      }
      return Promise.resolve(jsonResponse(200, pageResponse()));
    });
    vi.stubGlobal('fetch', fetchMock);
    mockAuth({
      request: async (path) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
        throw new Error(`Unexpected request ${path}`);
      },
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);

    await act(async () => {
      buttonWithText('Xuất CSV')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(exportSignal?.aborted).toBe(false);

    // A scope switch (e.g. session/workspace changed by the shell) aborts the in-flight export.
    vi.mocked(authModule.useAuth).mockReturnValue({
      user: { id: 'u-1', email: 'owner@devflow.test', fullName: 'Owner', avatarUrl: null },
      ready: true,
      sessionGeneration: 2,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn().mockResolvedValue('token'),
      request: vi.fn(async (path: string) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse();
        throw new Error(`Unexpected request ${path}`);
      }) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_1}/audit-logs`]}>
          <Routes>
            <Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} />
          </Routes>
        </MemoryRouter>,
      );
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(exportSignal?.aborted).toBe(true);

    // A late blob response after abort must not trigger a download or create any object URL.
    await act(async () => {
      resolveBlob?.(new Response(new Blob(['id'], { type: 'text/csv' }), {
        status: 200,
        headers: { 'Content-Type': 'text/csv; charset=UTF-8' },
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(clickSpy).not.toHaveBeenCalled();
    expect(createObjectURL).not.toHaveBeenCalled();
    expect(revokeObjectURL).not.toHaveBeenCalled();
  });

  it('switching workspace updates requests with the new workspaceId', async () => {
    const urls: string[] = [];
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'owner@devflow.test', fullName: 'Owner', avatarUrl: null },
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
        if (path.startsWith('/api/v1/audit-logs?')) {
          urls.push(path);
          return pageResponse();
        }
        throw new Error(`Unexpected request ${path}`);
      }) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/audit-logs`);
    expect(parseUrl(urls[0]).get('workspaceId')).toBe(WS_1);

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_2}/audit-logs`]}>
          <Routes>
            <Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();
    expect(urls.some((url) => parseUrl(url).get('workspaceId') === WS_2)).toBe(true);
  });

  describe('time range', () => {
    const originalZone = process.env.TZ;
    beforeEach(() => { process.env.TZ = 'Asia/Ho_Chi_Minh'; });
    afterEach(() => {
      if (originalZone === undefined) delete process.env.TZ;
      else process.env.TZ = originalZone;
    });
    const field = (label: string) => container!.querySelector<HTMLInputElement>(`input[aria-label^="${label}"]`)!;
    const enter = async (values: Record<string, string>) => {
      await act(async () => { for (const [label, value] of Object.entries(values)) setInputValue(field(label), value); });
      await act(async () => buttonWithText('Áp dụng bộ lọc')?.click());
      await settle();
    };
    function serve() {
      const requestMock = vi.fn(async (path: string) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse({ cutoff: parseUrl(path).get('cutoff') ?? CUTOFF });
        throw new Error(`Unexpected request ${path}`);
      });
      mockAuth({ request: requestMock });
      mountContainer();
      return requestMock;
    }

    it('sends whole days of the user as UTC and shows them again', async () => {
      const requestMock = serve();
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(container?.textContent).toMatch(/Theo giờ trên máy của bạn \(Asia\/(Ho_Chi_Minh|Saigon)\)/);
      await enter({ 'Từ thời điểm: ngày': '2026-12-01', 'Đến thời điểm: ngày': '2026-12-02' });
      const sent = parseUrl(logCalls(requestMock).at(-1)!);
      expect(sent.get('from')).toBe('2026-11-30T17:00:00Z');
      expect(sent.get('to')).toBe('2026-12-02T16:59:59.999999Z');
      expect(parseUrl(currentUrl).get('to')).toBe('2026-12-02T16:59:59.999999Z');
      expect(field('Đến thời điểm: ngày').value).toBe('2026-12-02');
      expect(field('Đến thời điểm: giờ').value).toBe('');
    });

    it('keeps the exact bounds of a shared link when only another field changes', async () => {
      serve();
      await renderAt(`/workspaces/${WS_1}/audit-logs?from=2026-12-01T03:04:05Z&to=2026-12-02T10:11:12Z`);
      expect(field('Từ thời điểm: ngày').value).toBe('2026-12-01');
      expect(field('Từ thời điểm: giờ').value).toBe('10:04');
      await enter({ 'Đến thời điểm: giờ': '18:00' });
      expect(parseUrl(currentUrl).get('from')).toBe('2026-12-01T03:04:05Z');
      expect(parseUrl(currentUrl).get('to')).toBe('2026-12-02T11:00:59.999999Z');
    });

    it('explains a shared range that is inverted by a microsecond', async () => {
      mockAuth({ request: vi.fn(async () => {
        throw new ApiError('Bad filter', 400, { status: 400, code: 'INVALID_AUDIT_FILTER' });
      }) });
      mountContainer();
      await renderAt(`/workspaces/${WS_1}/audit-logs?from=2026-12-01T00:00:00.123457Z&to=2026-12-01T00:00:00.123456Z`);
      expect(container?.textContent).toContain('Thời điểm bắt đầu đang sau thời điểm kết thúc');
    });

    it('applies a range with one end when a shared bound has microseconds', async () => {
      const requestMock = serve();
      await renderAt(`/workspaces/${WS_1}/audit-logs?from=2026-12-01T00:00:00.123456Z&to=2026-12-30T00:00:00Z`);
      await enter({ 'Đến thời điểm: ngày': '', 'Đến thời điểm: giờ': '' });
      expect(container?.querySelector('[role="alert"]')).toBeNull();
      const sent = parseUrl(logCalls(requestMock).at(-1)!);
      expect(sent.get('from')).toBe('2026-12-01T00:00:00.123456Z');
      expect(sent.has('to')).toBe(false);
    });

    it('explains a start after the end and a time without a day, and sends nothing', async () => {
      const requestMock = serve();
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      const before = logCalls(requestMock).length;
      await enter({ 'Từ thời điểm: ngày': '2026-12-05', 'Đến thời điểm: ngày': '2026-12-04' });
      expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Thời điểm bắt đầu đang sau thời điểm kết thúc');
      expect(field('Từ thời điểm: ngày').getAttribute('aria-invalid')).toBe('true');

      await enter({ 'Từ thời điểm: ngày': '', 'Từ thời điểm: giờ': '10:00' });
      expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Hãy chọn ngày');
      expect(logCalls(requestMock)).toHaveLength(before);
      expect(parseUrl(currentUrl).has('from')).toBe(false);

      await enter({ 'Từ thời điểm: ngày': '2026-12-04', 'Từ thời điểm: giờ': '' });
      expect(container?.querySelector('[role="alert"]')).toBeNull();
      expect(parseUrl(currentUrl).get('from')).toBe('2026-12-03T17:00:00Z');
    });
  });

  describe('people', () => {
    const BINH = '22222222-2222-4222-8222-222222222222';
    const GONE = '33333333-3333-4333-8333-333333333333';
    const DELETED = '00000000-0000-0000-0000-000000000000';
    const member = (userId: string, fullName: string) => ({ userId, fullName, avatarUrl: null, role: 'MEMBER' });
    const row = (id: string, actorKind: string, actorId: string | null) => ({ ...ITEMS[1], id, actorKind, actorId });
    const items = [
      row('BOARD:1', 'USER', BINH), row('BOARD:2', 'USER', GONE), row('BOARD:3', 'DELETED_USER', DELETED),
      { ...ITEMS[0], action: 'WORKSPACE_MEMBER_ROLE_CHANGED', resourceType: 'MEMBER', resourceId: BINH, actorId: GONE },
    ];
    const actorSelect = () => container!.querySelector<HTMLSelectElement>('select[aria-label="Người thực hiện"]')!;
    const idField = () => container!.querySelector<HTMLInputElement>('input[aria-label="Mã người thực hiện"]');
    const actors = () => Array.from(container!.querySelectorAll('tbody tr')).map((entry) => entry.querySelectorAll('td')[4].textContent);
    const choose = async (value: string) => {
      await act(async () => { setInputValue(actorSelect(), value); });
      await settle();
    };

    function serve(memberPages: () => { items: unknown[]; totalPages: number; totalElements?: number }[], gate?: () => Promise<void> | undefined) {
      const requestMock = vi.fn(async (path: string) => {
        if (path.startsWith('/api/v1/audit-logs?')) return pageResponse({ items, cutoff: parseUrl(path).get('cutoff') ?? CUTOFF });
        if (path.startsWith(`/api/v1/auth/workspaces/${WS_1}/members?`)) {
          const page = Number(parseUrl(path).get('page'));
          await gate?.();
          const pages = memberPages();
          return { totalElements: pages.reduce((sum, entry) => sum + entry.items.length, 0), ...pages[page], page, size: 20 };
        }
        throw new Error(`Unexpected request ${path}`);
      });
      mockAuth({ request: requestMock });
      mountContainer();
      return requestMock;
    }

    it('names members, former members and deleted accounts, and keeps the ID in the details', async () => {
      serve(() => [{ items: [member('u-1', 'An'), member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);

      expect(actors()).toEqual(['Bình', 'Thành viên cũ', 'Tài khoản đã xoá', 'Thành viên cũ']);
      const last = container!.querySelectorAll('tbody tr')[3].querySelectorAll('td');
      expect(last[3].textContent).toBe('Thành viên: Bình');
      expect(last[4].getAttribute('title')).toBe(GONE);
      expect(last[6].querySelector('details')?.textContent).toContain(GONE);
    });

    it('names members from every page, but calls nobody a former member when the list was read in parts', async () => {
      // One of the first page left and somebody joined at the end: the totals agree, yet GONE, still a member, was missed.
      serve(() => [{ items: [member('u-1', 'An')], totalPages: 2 }, { items: [member(BINH, 'Bình')], totalPages: 2 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()).toEqual(['Bình', 'Chưa rõ tên', 'Tài khoản đã xoá', 'Chưa rõ tên']);
    });

    it('does not call anybody a former member when the member list is not complete', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 99 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()).toEqual(['Chưa rõ tên', 'Chưa rõ tên', 'Tài khoản đã xoá', 'Chưa rõ tên']);
    });

    it('reads the names again with a new snapshot, so that a new member gets a name', async () => {
      let list = [member('u-1', 'An')];
      serve(() => [{ items: list, totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()[0]).toBe('Thành viên cũ');
      list = [...list, member(BINH, 'Bình')];
      await act(async () => buttonWithText('Tải log mới nhất')?.click());
      await settle();
      expect(actors()[0]).toBe('Bình');
    });

    it('filters by a chosen member and tells people with the same name apart', async () => {
      const requestMock = serve(() => [{ items: [member('u-1', 'Bình'), member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(Array.from(actorSelect().options).map((option) => option.textContent)).toEqual([
        'Mọi người', 'Bình (22222222)', 'Bình (u-1)', 'Tài khoản đã xoá', 'Nhập mã người thực hiện…',
      ]);
      expect(idField()).toBeNull();

      await choose(BINH);
      expect(parseUrl(currentUrl).get('actor')).toBe(BINH);
      expect(actorSelect().value).toBe(BINH);
      expect(requestMock.mock.calls.some(([path]) => path.startsWith('/api/v1/audit-logs?') && parseUrl(path).get('actor') === BINH)).toBe(true);

      await choose('');
      expect(parseUrl(currentUrl).has('actor')).toBe(false);
    });

    it('still finds a former member, by ID or from an event', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);

      await choose('by-id');
      expect(parseUrl(currentUrl).has('actor')).toBe(false);
      await act(async () => { setInputValue(idField()!, GONE); });
      await act(async () => buttonWithText('Áp dụng bộ lọc')?.click());
      await settle();
      expect(parseUrl(currentUrl).get('actor')).toBe(GONE);
      expect(idField()?.value).toBe(GONE);

      await act(async () => buttonWithText('Xoá bộ lọc')?.click());
      await settle();
      expect(parseUrl(currentUrl).has('actor')).toBe(false);
      expect(idField()).toBeNull();

      await act(async () => buttonWithText('Chỉ xem người này', container!.querySelectorAll('tbody tr')[1])?.click());
      await settle();
      expect(parseUrl(currentUrl).get('actor')).toBe(GONE);
      expect(idField()?.value).toBe(GONE);
    });

    const apply = async () => {
      await act(async () => buttonWithText('Áp dụng bộ lọc')?.click());
      await settle();
    };

    it('applies the ID on screen when the names arrive while it is being typed', async () => {
      let release = () => {};
      const held = new Promise<void>((resolve) => { release = resolve; });
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }], () => held);
      await renderAt(`/workspaces/${WS_1}/audit-logs?actor=${BINH}`);
      await act(async () => { setInputValue(idField()!, GONE); });
      await act(async () => release());
      await settle();
      expect(actors()[0]).toBe('Bình');
      expect(idField()?.value).toBe(GONE);
      await apply();
      expect(parseUrl(currentUrl).get('actor')).toBe(GONE);
    });

    it('shows a member found by ID by name, and applying again keeps the filter', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      await choose('by-id');
      await act(async () => { setInputValue(idField()!, BINH); });
      await apply();
      expect(actorSelect().value).toBe(BINH);
      expect(idField()).toBeNull();

      await choose('by-id');
      expect(idField()?.value).toBe(BINH);
      await choose(BINH);
      await apply();
      expect(parseUrl(currentUrl).get('actor')).toBe(BINH);
    });

    it('leaves the ID field when the user goes back in the history', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }]);
      let go: (delta: number) => void = () => {};
      await act(async () => {
        root?.render(
          <MemoryRouter initialEntries={[`/workspaces/${WS_1}/audit-logs`]}>
            <LocationProbe onChange={(url) => { currentUrl = url; }} />
            <NavigateProbe onReady={(navigate) => { go = navigate as unknown as (delta: number) => void; }} />
            <Routes><Route path="/workspaces/:workspaceId/audit-logs" element={<WorkspaceAuditLogPage />} /></Routes>
          </MemoryRouter>,
        );
      });
      await settle();
      await choose(BINH);
      await act(async () => { setInputValue(container!.querySelector<HTMLSelectElement>('select[aria-label="Hành động"]')!, 'TASK_MOVED'); });
      await settle();
      await choose('by-id');
      await act(async () => { setInputValue(idField()!, GONE); });
      await act(async () => go(-1));
      await settle();
      expect(parseUrl(currentUrl).get('actor')).toBe(BINH);
      expect(actorSelect().value).toBe(BINH);
      expect(idField()).toBeNull();
    });

    it('keeps a date that is not applied yet when a member is chosen', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      const date = () => container!.querySelector<HTMLInputElement>('input[aria-label="Từ thời điểm: ngày"]')!;
      await act(async () => { setInputValue(date(), '2026-12-01'); });
      await choose(BINH);
      expect(date().value).toBe('2026-12-01');
    });

    it('offers "only this person" for real people only', async () => {
      serve(() => [{ items: [member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      const rows = container!.querySelectorAll('tbody tr');
      expect(buttonWithText('Chỉ xem người này', rows[1])).toBeDefined();
      expect(buttonWithText('Chỉ xem người này', rows[2])).toBeUndefined();
    });

    it('calls nobody a former member while the names of a new snapshot are loading or failed', async () => {
      let list = [member('u-1', 'An')];
      let gate = Promise.resolve();
      let fail: (reason: Error) => void = () => {};
      serve(() => [{ items: list, totalPages: 1 }], () => gate);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()[0]).toBe('Thành viên cũ');
      list = [...list, member(BINH, 'Bình')];
      gate = new Promise((_, reject) => { fail = reject; });
      await act(async () => buttonWithText('Tải log mới nhất')?.click());
      await settle();
      expect(actors()[0]).toBe('Chưa rõ tên');
      await act(async () => fail(new Error('down')));
      await settle();
      expect(actors()[0]).toBe('Chưa rõ tên');
      // The old list may name people who have left since.
      expect(actorSelect().querySelector('optgroup')?.label).toBe('Thành viên');
    });

    it('does not trust a member list that changed between two pages', async () => {
      serve(() => [
        { items: [member('u-1', 'An')], totalPages: 2, totalElements: 3 },
        { items: [member('u-3', 'Chi')], totalPages: 2, totalElements: 2 },
      ]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()[0]).toBe('Chưa rõ tên');
    });

    it('tells people with the same name apart in the rows', async () => {
      serve(() => [{ items: [member(GONE, 'Bình'), member(BINH, 'Bình')], totalPages: 1 }]);
      await renderAt(`/workspaces/${WS_1}/audit-logs`);
      expect(actors()).toEqual(['Bình (22222222)', 'Bình (33333333)', 'Tài khoản đã xoá', 'Bình (33333333)']);
      expect(container!.querySelectorAll('tbody tr')[3].querySelectorAll('td')[3].textContent).toBe('Thành viên: Bình (22222222)');
    });
  });
});
