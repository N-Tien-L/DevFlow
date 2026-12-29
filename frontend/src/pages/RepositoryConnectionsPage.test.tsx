// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import App from '../App';

vi.hoisted(() => {
  if (!('ResizeObserver' in globalThis)) {
    (globalThis as { ResizeObserver?: unknown }).ResizeObserver = class {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  }
});

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORAGE_KEY = 'devflow.session.v1';
const USER = { id: 'u1', email: 'owner@devflow.dev', fullName: 'Owner', avatarUrl: null };
const WORKSPACE = { id: '11111111-1111-4111-8111-111111111111', name: 'Acme', slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' };
const OTHER_WORKSPACE = { id: '44444444-4444-4444-8444-444444444444', name: 'Beta', slug: 'beta', role: 'OWNER', createdAt: '2026-01-02T00:00:00Z' };
const BOARD = {
  id: '22222222-2222-4222-8222-222222222222', workspaceId: '11111111-1111-4111-8111-111111111111', name: 'Sprint', description: null, archived: false,
  createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z',
};
const BASE_CONNECTION = {
  id: '33333333-3333-4333-8333-333333333333',
  workspaceId: '11111111-1111-4111-8111-111111111111',
  boardId: '22222222-2222-4222-8222-222222222222',
  repository: 'devflow/app',
  repositoryUrl: 'https://github.com/devflow/app',
  callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=33333333-3333-4333-8333-333333333333',
  status: 'PENDING',
  verified: false,
  managedSecret: true,
  lastDeliveryAt: null,
  recentFailureCount: 0,
  previousSecretValidUntil: null,
};
const OLD_SECRET = 'A'.repeat(43);
const NEW_SECRET = 'B'.repeat(43);

let root: Root | null = null;
let container: HTMLDivElement;
let fetchMock: ReturnType<typeof vi.fn>;

function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json', ...headers },
  });
}

const CONNECTION_URL = '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories/33333333-3333-4333-8333-333333333333';

function stubServer(options: {
  role?: string;
  connections?: unknown[];
  listResult?: () => Response;
  createResult?: () => Response;
  rotateResult?: () => Response;
  testResult?: () => Response;
  disconnectResult?: () => Response;
} = {}) {
  const connections = options.connections ?? [];
  fetchMock = vi.fn(async (input, init) => {
    const method = (init?.method ?? 'GET').toUpperCase();
    const url = String(input);
    if (url === '/api/v1/auth/me') return json(200, USER);
    if (url === '/api/v1/auth/workspaces') {
      return json(200, [{ ...WORKSPACE, role: options.role ?? 'OWNER' }, OTHER_WORKSPACE]);
    }
    if (url === '/api/v1/workspaces/11111111-1111-4111-8111-111111111111/boards?page=0&size=100&includeArchived=true') {
      return json(200, { items: [BOARD], page: 0, size: 100, totalElements: 1, totalPages: 1 });
    }
    if (url === '/api/v1/workspaces/44444444-4444-4444-8444-444444444444/boards?page=0&size=100&includeArchived=true') {
      return json(200, { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 });
    }
    if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories' && method === 'GET') {
      return options.listResult ? options.listResult() : json(200, { repositories: connections });
    }
    if (url === '/api/v1/gitci/workspaces/44444444-4444-4444-8444-444444444444/repositories' && method === 'GET') {
      return json(200, { repositories: [] });
    }
    if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories' && method === 'POST') {
      return options.createResult
        ? options.createResult()
        : json(201, { repository: BASE_CONNECTION, webhookSecret: OLD_SECRET });
    }
    if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories/33333333-3333-4333-8333-333333333333/rotate-secret' && method === 'POST') {
      return options.rotateResult
        ? options.rotateResult()
        : json(200, {
          repository: { ...BASE_CONNECTION, status: 'VERIFIED', verified: true },
          webhookSecret: NEW_SECRET,
          previousSecretValidUntil: '2026-12-13T00:00:00Z',
        });
    }
    if (options.testResult && method === 'POST' && url === `${CONNECTION_URL}/test`) return options.testResult();
    if (options.disconnectResult && method === 'DELETE' && url === CONNECTION_URL) return options.disconnectResult();
    throw new Error(`Unexpected request ${method} ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
}

async function mountPage() {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'a', refreshToken: 'r', user: USER }));
  window.history.replaceState(null, '', '/workspaces/11111111-1111-4111-8111-111111111111/repositories');
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(
    <StrictMode>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </StrictMode>,
  ));
  await settle();
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

function storageDump(storage: Storage) {
  const values: string[] = [];
  for (let index = 0; index < storage.length; index += 1) {
    const key = storage.key(index);
    if (key) values.push(storage.getItem(key) ?? '');
  }
  return values.join(' ');
}

function buttonNamed(label: string) {
  const button = Array.from(container.querySelectorAll('button')).find((element) =>
    element.textContent?.includes(label));
  if (!button) throw new Error(`No button "${label}"`);
  return button;
}

async function fillRepository(value: string) {
  const input = container.querySelector<HTMLInputElement>('input[placeholder="devflow/app"]');
  if (!input) throw new Error('No repository input');
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
  await act(async () => { input.dispatchEvent(new Event('input', { bubbles: true })); });
  await settle();
}

async function selectBoard() {
  const select = container.querySelector<HTMLSelectElement>('select');
  if (!select) throw new Error('No board select');
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, '22222222-2222-4222-8222-222222222222');
  await act(async () => { select.dispatchEvent(new Event('change', { bubbles: true })); });
  await settle();
}

beforeAll(() => {
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText: vi.fn(async () => undefined) },
  });
});

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  localStorage.clear();
  vi.unstubAllGlobals();
});

describe('RepositoryConnectionsPage', () => {
  it('shows a board name and lets the user recover from denied clipboard access', async () => {
    stubServer({ connections: [BASE_CONNECTION] });
    await mountPage();
    const card = container.querySelector('article');
    expect(card?.textContent).toContain(BOARD.name);
    expect(container.querySelector('main a')?.getAttribute('href')).toBe('/boards?workspace=' + WORKSPACE.id);
    vi.mocked(navigator.clipboard.writeText).mockRejectedValueOnce(new Error('denied'));
    await act(async () => buttonNamed('Sao chép URL').click());
    expect(card?.querySelector('[role="alert"]')?.textContent).toContain('Không sao chép được');
    await act(async () => buttonNamed('Sao chép URL').click());
    expect(card?.querySelector('[role="alert"]')).toBeNull();
    expect(card?.textContent).toContain('Đã sao chép');
  });

  it('opens with a connection on a deleted board and lets another board be chosen and saved', async () => {
    const goneBoardId = '22222222-2222-4222-8222-999999999999';
    const created = {
      ...BASE_CONNECTION,
      id: '33333333-3333-4333-8333-444444444444',
      repository: 'devflow/other',
      repositoryUrl: 'https://github.com/devflow/other',
    };
    stubServer({
      connections: [{ ...BASE_CONNECTION, boardId: goneBoardId }],
      createResult: () => json(201, { repository: created, webhookSecret: OLD_SECRET }),
    });
    await mountPage();

    expect(container.querySelector('article')?.textContent).toContain('devflow/app');
    const select = container.querySelector<HTMLSelectElement>('select')!;
    expect(select.value).toBe('');
    expect(Array.from(select.options).map((option) => option.value)).toEqual(['', BOARD.id]);

    await fillRepository('devflow/other');
    await selectBoard();
    await act(async () => buttonNamed('Kết nối').click());
    await settle();

    const post = fetchMock.mock.calls.find(([, init]) => init?.method === 'POST');
    expect(JSON.parse(String(post?.[1]?.body))).toEqual({ repository: 'devflow/other', boardId: BOARD.id });
    expect(container.textContent).toContain(OLD_SECRET);
  });

  it('registers a repository, shows the one-time secret with exact setup instructions, then clears it', async () => {
    stubServer();
    await mountPage();

    expect(container.textContent).toContain('Kết nối GitHub repository');
    await fillRepository('devflow/app');
    await selectBoard();
    await act(async () => buttonNamed('Kết nối').click());
    await settle();

    expect(container.textContent).toContain(OLD_SECRET);
    expect(container.textContent).toContain('https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=33333333-3333-4333-8333-333333333333');
    expect(container.textContent).toContain('application/json');
    expect(container.textContent).toContain('ping');
    expect(container.textContent).toContain('pull request');
    expect(container.textContent).toContain('workflow run');
    expect(container.textContent).toContain('Sao chép secret');
    await act(async () => buttonNamed('Sao chép secret').click());
    expect(navigator.clipboard.writeText).toHaveBeenCalledWith(OLD_SECRET);

    expect(storageDump(sessionStorage)).not.toContain(OLD_SECRET);
    expect(storageDump(localStorage)).not.toContain(OLD_SECRET);

    await act(async () => buttonNamed('Đã lưu, ẩn secret').click());
    await settle();
    expect(container.textContent).not.toContain(OLD_SECRET);
    expect(document.activeElement).toBe(buttonNamed('Kết nối'));
  });

  it('rotates a managed secret and shows the bounded overlap guidance', async () => {
    stubServer({ connections: [{ ...BASE_CONNECTION, status: 'VERIFIED', verified: true }] });
    await mountPage();

    await act(async () => buttonNamed('Xoay secret').click());
    await act(async () => buttonNamed('Tạo secret mới').click());
    await settle();

    expect(container.textContent).toContain(NEW_SECRET);
    expect(buttonNamed('Xoay secret').disabled).toBe(true);
    expect(buttonNamed('Kết nối').disabled).toBe(true);
    expect(container.textContent).toContain('Secret cũ vẫn được chấp nhận đến');
    expect(container.textContent).toContain('13/12/2026');
    await act(async () => buttonNamed('Đã lưu, ẩn secret').click());
    expect(document.activeElement).toBe(buttonNamed('Xoay secret'));
  });

  it('clears a visible one-time secret when navigating to another workspace', async () => {
    stubServer();
    await mountPage();
    await fillRepository('devflow/app');
    await selectBoard();
    await act(async () => buttonNamed('Kết nối').click());
    await settle();
    expect(container.textContent).toContain(OLD_SECRET);

    await act(async () => {
      window.history.pushState(null, '', '/workspaces/44444444-4444-4444-8444-444444444444/repositories');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();

    expect(container.textContent).not.toContain(OLD_SECRET);
    expect(container.textContent).toContain('Beta');
    expect(container.querySelector<HTMLInputElement>('input[placeholder="devflow/app"]')?.value).toBe('');
  });

  it('removes a displayed one-time secret when a new membership lookup omits the workspace', async () => {
    stubServer();
    await mountPage();
    await fillRepository('devflow/app');
    await selectBoard();
    await act(async () => buttonNamed('Kết nối').click());
    await settle();
    expect(container.textContent).toContain(OLD_SECRET);
    fetchMock.mockImplementation(async (input) => {
      if (String(input) === '/api/v1/auth/workspaces') return json(200, [OTHER_WORKSPACE]);
      throw new Error('No further privileged calls expected');
    });
    await act(async () => {
      window.history.pushState(null, '', window.location.pathname + '/');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    expect(container.textContent).not.toContain(OLD_SECRET);
    expect(container.querySelector('main a[href="/workspaces"]')).not.toBeNull();
  });

  it('blocks members from registering or rotating secrets', async () => {
    stubServer({ role: 'MEMBER', connections: [{ ...BASE_CONNECTION, managedSecret: false, status: 'VERIFIED_LEGACY' }] });
    await mountPage();

    expect(container.textContent).toContain('Chỉ OWNER hoặc ADMIN');
    expect(container.querySelector('input[placeholder="devflow/app"]')).toBeNull();
    expect(() => buttonNamed('Xoay secret')).toThrow();
  });

  it('shows a localized onboarding denial when a member cannot list connections', async () => {
    const detail = 'Workspace OWNER or ADMIN role is required for Git outbox operations.';
    stubServer({
      role: 'MEMBER',
      listResult: () => json(403, { code: 'WORKSPACE_ADMIN_REQUIRED', detail }),
    });
    await mountPage();

    const alert = container.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý kết nối GitHub.');
    expect(container.textContent).not.toContain(detail);
    expect(container.querySelector('input[placeholder="devflow/app"]')).toBeNull();
    expect(() => buttonNamed('Xoay secret')).toThrow();
  });

  it('surfaces ProblemDetail failures without exposing a secret', async () => {
    stubServer({
      createResult: () => json(409, {
        type: 'https://devflow.local/problems/repository-already-connected',
        title: 'Conflict',
        status: 409,
        detail: 'This GitHub repository is already connected.',
        code: 'REPOSITORY_ALREADY_CONNECTED',
      }),
    });
    await mountPage();

    await fillRepository('devflow/app');
    await selectBoard();
    await act(async () => buttonNamed('Kết nối').click());
    await settle();

    expect(container.textContent).toContain('This GitHub repository is already connected.');
    expect(container.textContent).not.toContain(OLD_SECRET);
  });

  it('guards against duplicate register and rotate submissions while a request is pending', async () => {
    let resolveCreate: ((value: Response) => void) | null = null;
    let resolveRotate: ((value: Response) => void) | null = null;
    let createCalls = 0;
    let rotateCalls = 0;
    fetchMock = vi.fn(async (input, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const url = String(input);
      if (url === '/api/v1/auth/me') return json(200, USER);
      if (url === '/api/v1/auth/workspaces') return json(200, [WORKSPACE, OTHER_WORKSPACE]);
      if (url === '/api/v1/workspaces/11111111-1111-4111-8111-111111111111/boards?page=0&size=100&includeArchived=true') {
        return json(200, { items: [BOARD], page: 0, size: 100, totalElements: 1, totalPages: 1 });
      }
      if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories' && method === 'GET') {
        return json(200, { repositories: [{ ...BASE_CONNECTION, status: 'VERIFIED', verified: true }] });
      }
      if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories' && method === 'POST') {
        createCalls += 1;
        return new Promise<Response>((resolve) => { resolveCreate = resolve; });
      }
      if (url.endsWith('/rotate-secret') && method === 'POST') {
        rotateCalls += 1;
        return new Promise<Response>((resolve) => { resolveRotate = resolve; });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await mountPage();

    await fillRepository('devflow/new-repo');
    await selectBoard();
    const form = container.querySelector('form')!;
    const submitBtn = buttonNamed('Kết nối');
    await act(async () => {
      submitBtn.click();
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    expect(createCalls).toBe(1);
    await act(async () => {
      resolveCreate?.(json(201, { repository: { ...BASE_CONNECTION, id: '55555555-5555-4555-8555-555555555555', repository: 'devflow/new-repo' }, webhookSecret: OLD_SECRET }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await act(async () => buttonNamed('Đã lưu, ẩn secret').click());

    await act(async () => buttonNamed('Xoay secret').click());
    expect(rotateCalls).toBe(0);
    const rotateBtn = buttonNamed('Tạo secret mới');
    await act(async () => {
      rotateBtn.click();
      rotateBtn.click();
    });
    expect(rotateCalls).toBe(1);
    await act(async () => {
      resolveRotate?.(json(200, {
        repository: { ...BASE_CONNECTION, status: 'VERIFIED', verified: true },
        webhookSecret: NEW_SECRET,
        previousSecretValidUntil: '2026-12-13T00:00:00Z',
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(container.textContent).toContain(NEW_SECRET);
  });

  it('aborts and ignores a stale rotation secret after switching workspaces', async () => {
    let rotateSignal: AbortSignal | null | undefined;
    let resolveRotate: ((value: Response) => void) | null = null;
    fetchMock = vi.fn(async (input, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const url = String(input);
      if (url === '/api/v1/auth/me') return json(200, USER);
      if (url === '/api/v1/auth/workspaces') return json(200, [WORKSPACE, OTHER_WORKSPACE]);
      if (url.includes('/11111111-1111-4111-8111-111111111111/boards')) {
        return json(200, { items: [BOARD], page: 0, size: 100, totalElements: 1, totalPages: 1 });
      }
      if (url.includes('/44444444-4444-4444-8444-444444444444/boards')) {
        return json(200, { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 });
      }
      if (url === '/api/v1/gitci/workspaces/11111111-1111-4111-8111-111111111111/repositories' && method === 'GET') {
        return json(200, { repositories: [{ ...BASE_CONNECTION, status: 'VERIFIED', verified: true }] });
      }
      if (url === '/api/v1/gitci/workspaces/44444444-4444-4444-8444-444444444444/repositories' && method === 'GET') {
        return json(200, { repositories: [] });
      }
      if (url.endsWith('/rotate-secret') && method === 'POST') {
        rotateSignal = init?.signal;
        return new Promise<Response>((resolve) => { resolveRotate = resolve; });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await mountPage();

    await act(async () => buttonNamed('Xoay secret').click());
    await act(async () => buttonNamed('Tạo secret mới').click());
    expect(rotateSignal?.aborted).toBe(false);

    await act(async () => {
      window.history.pushState(null, '', '/workspaces/44444444-4444-4444-8444-444444444444/repositories');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    expect(rotateSignal?.aborted).toBe(true);

    await act(async () => {
      resolveRotate?.(json(200, {
        repository: { ...BASE_CONNECTION, status: 'VERIFIED', verified: true },
        webhookSecret: NEW_SECRET,
        previousSecretValidUntil: '2026-12-13T00:00:00Z',
      }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(container.textContent).toContain('Beta');
    expect(container.textContent).not.toContain(NEW_SECRET);
  });

  it.each([[403, "WORKSPACE_ADMIN_REQUIRED"], [404, "WORKSPACE_NOT_FOUND"]] as const)('clears connections and hides management forms when rotate returns %i', async (status, code) => {
    const detail = 'Workspace OWNER or ADMIN role is required for Git outbox operations.';
    stubServer({
      connections: [{ ...BASE_CONNECTION, status: 'VERIFIED', verified: true }],
      rotateResult: () => json(status, { code, detail }),
    });
    await mountPage();

    await fillRepository('devflow/draft');
    await act(async () => buttonNamed('Xoay secret').click());
    await act(async () => buttonNamed('Tạo secret mới').click());
    await settle();

    const alert = container.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý kết nối GitHub.');
    expect(container.textContent).not.toContain(detail);
    expect(container.textContent).not.toContain('devflow/app');
    expect(container.querySelector('input[placeholder="devflow/app"]')).toBeNull();
    expect(() => buttonNamed('Xoay secret')).toThrow();
  });

  const verified = { ...BASE_CONNECTION, status: 'VERIFIED', verified: true };
  const requests = (method: string, suffix = '') => fetchMock.mock.calls.filter(([url, init]) =>
    String(url) === CONNECTION_URL + suffix && (init?.method ?? 'GET') === method).length;

  it('tests a connection and explains the first problem the server found', async () => {
    const results = ['WAITING_FOR_PING', 'READY'];
    stubServer({
      connections: [verified],
      testResult: () => json(200, {
        repositoryId: BASE_CONNECTION.id, result: results.shift(), healthy: false, lastDeliveryAt: null,
        lastDeliveryEvent: null, lastDeliveryFailed: null, recentFailureCount: 0, checkedAt: '2026-12-12T00:00:00Z',
      }),
    });
    await mountPage();

    await act(async () => buttonNamed('Kiểm tra kết nối').click());
    await settle();
    expect(container.querySelector('article')?.textContent).toContain('Chưa nhận được ping từ GitHub.');

    await act(async () => buttonNamed('Kiểm tra kết nối').click());
    await settle();
    expect(container.querySelector('article')?.textContent).toContain('Kết nối hoạt động bình thường.');
    expect(container.querySelector('article')?.textContent).not.toContain('Chưa nhận được ping từ GitHub.');
  });

  it('disconnects only after confirmation and moves focus to the list', async () => {
    stubServer({ connections: [verified], disconnectResult: () => new Response(null, { status: 204 }) });
    await mountPage();

    await act(async () => buttonNamed('Ngắt kết nối').click());
    expect(document.activeElement).toBe(buttonNamed('Hủy'));
    await act(async () => buttonNamed('Hủy').click());
    expect(document.activeElement).toBe(buttonNamed('Ngắt kết nối'));
    expect(requests('DELETE')).toBe(0);

    await act(async () => buttonNamed('Ngắt kết nối').click());
    const confirm = buttonNamed('Xác nhận ngắt');
    await act(async () => { confirm.click(); confirm.click(); });
    await settle();
    expect(requests('DELETE')).toBe(1);
    expect(container.querySelector('article')).toBeNull();
    expect(container.textContent).toContain(`Đã ngắt kết nối ${BASE_CONNECTION.repository}.`);
    expect(document.activeElement?.id).toBe('repository-list-heading');
  });

  it('reloads the list when the result of a disconnect is unknown', async () => {
    stubServer({ connections: [verified], disconnectResult: () => { throw new TypeError('connection lost'); } });
    await mountPage();
    await act(async () => buttonNamed('Ngắt kết nối').click());
    await act(async () => buttonNamed('Xác nhận ngắt').click());
    await settle();
    expect(requests('DELETE')).toBe(1);
    expect(container.querySelector('article')?.textContent).toContain(BASE_CONNECTION.repository);
    expect(container.textContent).toContain('Chưa rõ kết quả ngắt kết nối.');
  });

  it('offers the owner-only actions to the owner and keeps the page when the server refuses them', async () => {
    stubServer({ connections: [verified], role: 'ADMIN' });
    await mountPage();
    expect(container.querySelector('[data-testid="repository-test"]')).toBeNull();
    expect(container.querySelector('[data-testid="repository-disconnect"]')).toBeNull();
    expect(buttonNamed('Xoay secret').disabled).toBe(false);
    await act(async () => root?.unmount());
    container.remove();

    stubServer({
      connections: [verified],
      testResult: () => json(403, { code: 'WORKSPACE_OWNER_REQUIRED', detail: 'Workspace OWNER role is required.' }),
    });
    await mountPage();
    await act(async () => buttonNamed('Kiểm tra kết nối').click());
    await settle();
    expect(container.querySelector('article')?.textContent).toContain('Chỉ OWNER của workspace mới có thể kiểm tra hoặc ngắt kết nối.');
  });
});
