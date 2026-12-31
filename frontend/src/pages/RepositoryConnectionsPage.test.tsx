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
const USER = { id: '55555555-5555-4555-8555-555555555555', email: 'owner@devflow.dev', fullName: 'Owner', avatarUrl: null };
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
const APP_CONNECTION = {
  ...BASE_CONNECTION,
  callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github-app',
  connectionMode: 'APP',
  status: 'ACTIVE',
  appAccess: 'ACTIVE' as string | null,
  verified: true,
  managedSecret: false,
  removalPending: false,
  draftEnabled: false,
};
const REPOSITORY_API = `/api/v1/gitci/workspaces/${WORKSPACE.id}`;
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

function stubServer(options: {
  role?: string;
  connections?: unknown[];
  listResult?: () => Response;
  createResult?: () => Response;
  rotateResult?: () => Response;
  installationResult?: () => Response;
  saveAppResult?: () => Response;
  rollbackResult?: () => Response;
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
    if (url === `${REPOSITORY_API}/github-app/installations` && method === 'GET') {
      return options.installationResult?.() ?? json(200, [{ id: 41, account: 'devflow' }]);
    }
    if (url === `${REPOSITORY_API}/github-app/repositories?installationId=41` && method === 'GET') {
      return json(200, [{ id: 42, name: BASE_CONNECTION.repository }]);
    }
    if (url === `${REPOSITORY_API}/github-app/connections` && method === 'POST' && options.saveAppResult) {
      return options.saveAppResult();
    }
    if (url === `${REPOSITORY_API}/github-app/connections/${APP_CONNECTION.id}/manual` && method === 'POST' && options.rollbackResult) {
      return options.rollbackResult();
    }
    if (url === `${REPOSITORY_API}/repositories/${APP_CONNECTION.id}/draft-pr-settings` && method === 'GET') {
      return json(200, { enabled: false, available: true, optInRevision: 0 });
    }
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
  input.dispatchEvent(new Event('input', { bubbles: true }));
  await settle();
}

async function selectValue(selector: string, value: string) {
  const select = container.querySelector<HTMLSelectElement>(selector);
  if (!select) throw new Error(`No select matching ${selector}`);
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, value);
    select.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

const selectBoard = () => selectValue('select', BOARD.id);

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

  it('blocks members from registering or rotating secrets', async () => {
    stubServer({ role: 'MEMBER', connections: [{ ...BASE_CONNECTION, managedSecret: false, status: 'VERIFIED_LEGACY' }] });
    await mountPage();

    expect(container.textContent).toContain('Chỉ OWNER hoặc ADMIN');
    expect(container.querySelector('input[placeholder="devflow/app"]')).toBeNull();
    expect(() => buttonNamed('Xoay secret')).toThrow();
    expect(() => buttonNamed('Cài đặt GitHub App')).toThrow();
    expect(() => buttonNamed('Nâng cấp lên GitHub App')).toThrow();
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
});

describe('RepositoryConnectionsPage GitHub App integration', () => {
  it('upgrades the selected manual connection only after explicit confirmation', async () => {
    let connected = false;
    stubServer({
      listResult: () => json(200, { repositories: [connected ? APP_CONNECTION : BASE_CONNECTION] }),
      saveAppResult: () => {
        connected = true;
        return json(200, { id: BASE_CONNECTION.id });
      },
    });
    await mountPage();

    await act(async () => buttonNamed('Nâng cấp lên GitHub App').click());
    await act(async () => buttonNamed('Tải installation đã cấp quyền').click());
    await selectValue('select[aria-label="Installation GitHub"]', '41');
    await act(async () => buttonNamed('Tải repository').click());
    await selectValue('select[aria-label="Repository"]', '42');
    expect(buttonNamed('Xác nhận nâng cấp').disabled).toBe(true);
    const confirmation = container.querySelector<HTMLInputElement>(
      'section[aria-labelledby="github-app-onboarding-heading"] input[type="checkbox"]',
    );
    if (!confirmation) throw new Error('No upgrade confirmation');

    await act(async () => confirmation.click());
    await act(async () => buttonNamed('Xác nhận nâng cấp').click());
    const saveCall = fetchMock.mock.calls.find(([url]) => url === `${REPOSITORY_API}/github-app/connections`);
    expect(JSON.parse(saveCall?.[1]?.body as string)).toEqual({
      installationId: 41,
      repositoryId: 42,
      boardId: BOARD.id,
      upgradeRepositoryId: BASE_CONNECTION.id,
    });
    const card = container.querySelector('article');
    expect(card?.textContent).toContain('Đang hoạt động');
    expect(card?.textContent).toContain('Draft PR bằng AI');
    expect(card?.querySelector<HTMLInputElement>('input[type="checkbox"]')?.checked).toBe(false);
    expect(() => buttonNamed('Xoay secret')).toThrow();
  });

  it('retains manual registration when the App endpoint reports unavailable configuration', async () => {
    stubServer({ installationResult: () => json(503, { code: 'GITHUB_APP_DISABLED' }) });
    await mountPage();

    await act(async () => buttonNamed('Tải installation đã cấp quyền').click());
    expect(container.textContent).toContain('cấu hình HTTPS công khai chưa hợp lệ');
    expect(container.querySelector('input[placeholder="devflow/app"]')).not.toBeNull();
    expect(buttonNamed('Kết nối').disabled).toBe(false);
  });

  it('shows a one-time rollback secret and keeps the warning until refreshed GitHub evidence clears it', async () => {
    let connection = APP_CONNECTION;
    stubServer({
      listResult: () => json(200, { repositories: [connection] }),
      rollbackResult: () => {
        connection = { ...APP_CONNECTION, ...BASE_CONNECTION, connectionMode: 'MANUAL', appAccess: null, removalPending: true };
        return json(200, { id: connection.id, callbackUrl: connection.callbackUrl, webhookSecret: NEW_SECRET });
      },
    });
    await mountPage();

    await act(async () => buttonNamed('Chuyển về webhook thủ công').click());
    expect(container.textContent).not.toContain(NEW_SECRET);
    await act(async () => buttonNamed('Xác nhận chuyển về thủ công').click());
    await settle();
    expect(container.textContent).toContain(NEW_SECRET);
    await act(async () => buttonNamed('Đã lưu, ẩn secret').click());
    expect(container.textContent).not.toContain(NEW_SECRET);
    expect(container.textContent).toContain('Quyền truy cập GitHub App có thể vẫn còn');

    connection = { ...connection, status: 'VERIFIED', verified: true };
    await act(async () => buttonNamed('Làm mới trạng thái kết nối').click());
    expect(container.textContent).toContain('Đã xác minh');
    expect(container.textContent).toContain('Quyền truy cập GitHub App có thể vẫn còn');

    connection = { ...connection, removalPending: false };
    await act(async () => buttonNamed('Làm mới trạng thái kết nối').click());
    expect(container.textContent).not.toContain('Quyền truy cập GitHub App có thể vẫn còn');
  });
});
