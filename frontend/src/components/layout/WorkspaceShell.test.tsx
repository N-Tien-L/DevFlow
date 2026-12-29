// @vitest-environment jsdom
import { StrictMode, act, useEffect, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import { ApiError, type WorkspaceSummary } from '../../types/board';
import { messagesEn } from '../../i18n/messages.en';
import { BoardTopBar } from './BoardTopBar';
import { useBoardShell } from './useBoardShell';
import { SidebarLinks } from './SidebarLinks';
import { WorkspaceShell } from './WorkspaceShell';

const stomp = vi.hoisted(() => ({ active: 0, started: 0 }));
vi.mock('@stomp/stompjs', () => ({
  ReconnectionTimeMode: { EXPONENTIAL: 1 },
  Client: class {
    activate() { stomp.active += 1; stomp.started += 1; }
    async deactivate() { stomp.active -= 1; }
  },
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_1 = '11111111-1111-4111-8111-111111111111';
const WS_2 = '22222222-2222-4222-8222-222222222222';

function makeWorkspace(id: string, name: string, role: string): WorkspaceSummary {
  return {
    id,
    name,
    slug: name.toLowerCase().replace(/\s+/g, '-'),
    role,
    createdAt: '2026-12-01T00:00:00Z',
  };
}

interface Deferred<T> {
  promise: Promise<T>;
  resolve(value: T): void;
  reject(reason?: unknown): void;
}

function createDeferred<T>(): Deferred<T> {
  let resolve!: (value: T) => void;
  let reject!: (reason?: unknown) => void;
  const promise = new Promise<T>((res, rej) => {
    resolve = res;
    reject = rej;
  });
  return { promise, resolve, reject };
}

function LocationProbe({ onChange }: { onChange(url: string): void }) {
  const location = useLocation();
  onChange(`${location.pathname}${location.search}`);
  return null;
}

function NavigateProbe({ onReady }: { onReady(navigate: (to: string) => void): void }) {
  const navigate = useNavigate();
  useEffect(() => {
    onReady((to) => {
      void navigate(to);
    });
  }, [navigate, onReady]);
  return null;
}

function DelayedHeadingPage({ title, delayMs }: { title: string; delayMs: number }) {
  const [ready, setReady] = useState(delayMs === 0);
  useEffect(() => {
    if (delayMs === 0) return undefined;
    const timer = window.setTimeout(() => setReady(true), delayMs);
    return () => window.clearTimeout(timer);
  }, [delayMs]);
  if (!ready) return <div role="status">Đang tải…</div>;
  return (
    <main>
      <h1>{title}</h1>
    </main>
  );
}

describe('WorkspaceShell', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let currentUrl = '';
  let originalShowModal: typeof HTMLDialogElement.prototype.showModal | undefined;
  let originalClose: typeof HTMLDialogElement.prototype.close | undefined;
  let requestMock: ReturnType<typeof vi.fn>;

  function mockAuth(
    handler: (path: string, init?: RequestInit) => Promise<unknown>,
    options?: { userId?: string; sessionGeneration?: number },
  ) {
    requestMock = vi.fn(async (path: string, init?: RequestInit) => handler(path, init));
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: {
        id: options?.userId ?? 'u-1',
        email: 'user@devflow.test',
        fullName: 'Dev User',
        avatarUrl: null,
      },
      ready: true,
      sessionGeneration: options?.sessionGeneration ?? 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn().mockResolvedValue('token'),
      request: requestMock as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return requestMock;
  }

  async function flush() {
    await act(async () => {
      await Promise.resolve();
      await Promise.resolve();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
  }

  function railNav(): HTMLElement {
    const nav = container?.querySelector<HTMLElement>('aside.df-rail nav');
    if (!nav) throw new Error('Rail navigation not found');
    return nav;
  }

  function drawerDialog(): HTMLDialogElement {
    const dialog = document.body.querySelector<HTMLDialogElement>('dialog.df-menu-dialog');
    if (!dialog) throw new Error('Drawer dialog not found');
    return dialog;
  }

  function drawerNav(): HTMLElement {
    const nav = drawerDialog().querySelector<HTMLElement>('nav');
    if (!nav) throw new Error('Drawer navigation not found');
    return nav;
  }

  function menuTrigger(): HTMLButtonElement {
    const button = container?.querySelector<HTMLButtonElement>('button.df-menu');
    if (!button) throw new Error('Menu trigger button not found');
    return button;
  }

  function linkByHref(scope: ParentNode, hrefPrefix: string): HTMLAnchorElement | null {
    return Array.from(scope.querySelectorAll<HTMLAnchorElement>('a'))
      .find((link) => link.getAttribute('href') === hrefPrefix || link.getAttribute('href')?.startsWith(`${hrefPrefix}?`)) ?? null;
  }

  async function renderShell(
    initialEntry: string,
    options?: {
      locale?: 'vi' | 'en';
      delayedAuditMs?: number;
      onNavigateReady?: (navigate: (to: string) => void) => void;
    },
  ) {
    const locale = options?.locale ?? 'vi';
    const delayedAuditMs = options?.delayedAuditMs ?? 0;
    const wrap = (node: React.ReactNode) => <WorkspaceShell>{node}</WorkspaceShell>;

    const routes = (
      <Routes>
        <Route path="/workspaces" element={wrap(<main><h1>Chọn workspace</h1></main>)} />
        <Route path="/boards" element={wrap(<main><h1>Bảng công việc</h1></main>)} />
        <Route path="/my-tasks" element={wrap(<main><h1>Việc của tôi</h1></main>)} />
        <Route path="/account" element={wrap(<main><h1>Tài khoản</h1></main>)} />
        <Route
          path="/workspaces/:workspaceId/members"
          element={wrap(<main><h1>Thành viên workspace</h1></main>)}
        />
        <Route
          path="/workspaces/:workspaceId/repositories"
          element={wrap(<main><h1>Kho mã nguồn</h1></main>)}
        />
        <Route
          path="/workspaces/:workspaceId/settings"
          element={wrap(<main><h1>Cài đặt workspace</h1></main>)}
        />
        <Route
          path="/workspaces/:workspaceId/audit-logs"
          element={wrap(<DelayedHeadingPage title="Nhật ký kiểm toán" delayMs={delayedAuditMs} />)}
        />
        <Route
          path="/workspaces/:workspaceId/webhooks"
          element={wrap(<main><h1>Webhook thông báo</h1></main>)}
        />
      </Routes>
    );

    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale={locale}>
            <MemoryRouter initialEntries={[initialEntry]}>
              <LocationProbe onChange={(url) => { currentUrl = url; }} />
              {options?.onNavigateReady && <NavigateProbe onReady={options.onNavigateReady} />}
              {routes}
            </MemoryRouter>
          </I18nProvider>
        </StrictMode>,
      );
    });
    await flush();
  }

  beforeEach(() => {
    currentUrl = '';
    originalShowModal = HTMLDialogElement.prototype.showModal;
    originalClose = HTMLDialogElement.prototype.close;
    HTMLDialogElement.prototype.showModal = function showModal() {
      this.setAttribute('open', '');
    };
    HTMLDialogElement.prototype.close = function close() {
      const wasOpen = this.hasAttribute('open');
      this.removeAttribute('open');
      if (wasOpen) {
        this.dispatchEvent(new Event('close'));
      }
    };
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    vi.unstubAllEnvs();
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    if (originalShowModal) HTMLDialogElement.prototype.showModal = originalShowModal;
    if (originalClose) HTMLDialogElement.prototype.close = originalClose;
    vi.restoreAllMocks();
  });

  it('repeats no page of the visible sidebar in the account menu, and keeps every page below 1024 px', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });
    const pages = ['repositories', 'webhooks', 'settings', 'audit-logs'];
    const menuLinks = async () => {
      await act(async () => container!.querySelector<HTMLButtonElement>('.df-actions button[aria-haspopup="menu"]')!.click());
      return pages.map((page) => container!.querySelector(`[role="menu"] a[href="/workspaces/${WS_1}/${page}"]`));
    };
    await renderShell(`/workspaces/${WS_1}/members`);
    for (const link of await menuLinks()) expect(link?.classList.contains('lg:hidden')).toBe(true);
    for (const page of pages) expect(linkByHref(railNav(), `/workspaces/${WS_1}/${page}`)).not.toBeNull();
  });

  it('shows workspace context, retained links, and manager-only links for OWNER and ADMIN with aria-current and distinct nav labels', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`, { locale: 'en' });

    const rail = railNav();
    const drawer = drawerNav();
    expect(rail.getAttribute('aria-label')).toBeTruthy();
    expect(drawer.getAttribute('aria-label')).toBeTruthy();
    expect(rail.getAttribute('aria-label')).not.toBe(drawer.getAttribute('aria-label'));

    for (const nav of [rail, drawer]) {
      expect(nav.textContent).toContain('Alpha Team');
      expect(nav.textContent).toContain('Owner');
      expect(linkByHref(nav, '/boards')).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/members`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/repositories`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/settings`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/audit-logs`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/webhooks`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/settings`)?.getAttribute('aria-current')).toBe('page');
      expect(linkByHref(nav, `/workspaces/${WS_1}/audit-logs`)?.getAttribute('aria-current')).toBeNull();
    }

    // Account link remains intact in the footer.
    expect(linkByHref(container as HTMLElement, '/account')).not.toBeNull();
  });

  it('groups the pages of an open board like the prototype and marks the open view', async () => {
    mockAuth(async () => [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]);
    const render = (url: string, role: string) => act(async () => {
      root?.render(
        <MemoryRouter key={url} initialEntries={[url]}>
          <I18nProvider initialLocale="en"><SidebarLinks boardId="b-1" workspaceId={WS_1} canManageWorkspace={role === 'OWNER'} /></I18nProvider>
        </MemoryRouter>,
      );
    });
    await render('/boards/b-1', 'OWNER');
    const groups = () => Array.from(container?.querySelectorAll('[role="group"]') ?? []).map((group) => [
      group.getAttribute('aria-label'), ...Array.from(group.querySelectorAll('a')).map((link) => link.getAttribute('href')),
    ]);
    expect(groups()).toEqual([
      ['Work', '/boards/b-1/overview', '/my-tasks', '/boards/b-1', '/boards/b-1?view=list', '/boards/b-1/backlog'],
      ['Planning', '/boards/b-1?view=timeline', '/boards/b-1?view=calendar', '/boards/b-1/sprint', '/boards/b-1/reports'],
      ['Operations', '/boards/b-1/automation', '/boards/b-1/ci-analysis', '/notifications', `/workspaces/${WS_1}/settings`],
    ]);
    const current = () => Array.from(container?.querySelectorAll('[aria-current="page"]') ?? []).map((link) => link.getAttribute('href'));
    expect(current()).toEqual(['/boards/b-1']);
    await render('/boards/b-1?view=timeline', 'MEMBER');
    expect(current()).toEqual(['/boards/b-1?view=timeline']);
    // A member cannot open the settings and gets the page that they may see.
    expect(groups()[2].at(-1)).toBe(`/workspaces/${WS_1}/members`);
    await render('/boards/b-1/reports', 'MEMBER');
    expect(current()).toEqual(['/boards/b-1/reports']);
  });

  it('keeps one bell and one realtime connection across signed-in pages', async () => {
    mockAuth(async () => []);
    Object.assign(stomp, { active: 0, started: 0 });
    let navigate: (to: string) => void = () => {};
    await renderShell('/my-tasks', { onNavigateReady: (ready) => { navigate = ready; } });
    const { started } = stomp; // StrictMode starts, stops and starts again.

    for (const page of ['/account', `/workspaces/${WS_1}/members`, '/boards']) {
      expect(document.querySelectorAll('#notification-bell-button')).toHaveLength(1);
      await act(async () => navigate(page));
      await flush();
      expect(currentUrl).toBe(page);
    }

    expect(document.querySelectorAll('#notification-bell-button')).toHaveLength(1);
    expect(stomp).toEqual({ active: 1, started });
    act(() => root?.unmount());
    root = null;
    expect(stomp.active).toBe(0);
  });

  it('shows the audit log in the split stack too', async () => {
    vi.stubEnv('VITE_SPLIT_STACK', 'true');
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });
    await renderShell(`/workspaces/${WS_1}/settings`, { locale: 'en' });
    for (const nav of [railNav(), drawerNav()]) {
      expect(linkByHref(nav, `/workspaces/${WS_1}/settings`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/audit-logs`)).not.toBeNull();
    }
  });

  it('hides manager-only links for MEMBER while retaining boards, members, and repositories', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Member Space', 'MEMBER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    for (const nav of [railNav(), drawerNav()]) {
      expect(nav.textContent).toContain('Member Space');
      expect(nav.textContent).toContain('Thành viên');
      expect(linkByHref(nav, '/boards')).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/members`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/repositories`)).not.toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/settings`)).toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/audit-logs`)).toBeNull();
      expect(linkByHref(nav, `/workspaces/${WS_1}/webhooks`)).toBeNull();
    }
  });

  it('resolves workspace context and manager links from ?workspace= query parameter on /boards', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Query Space', 'ADMIN')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/boards?workspace=${WS_1}`, { locale: 'en' });

    const rail = railNav();
    expect(rail.textContent).toContain('Query Space');
    expect(rail.textContent).toContain('Admin');
    const boardsLink = linkByHref(rail, '/boards');
    expect(boardsLink?.getAttribute('href')).toBe(`/boards?workspace=${WS_1}`);
    expect(boardsLink?.getAttribute('aria-current')).toBe('page');
    expect(linkByHref(rail, `/workspaces/${WS_1}/members`)).not.toBeNull();
    expect(linkByHref(rail, `/workspaces/${WS_1}/settings`)).not.toBeNull();
    expect(linkByHref(rail, `/workspaces/${WS_1}/audit-logs`)).not.toBeNull();
    expect(linkByHref(rail, `/workspaces/${WS_1}/webhooks`)).not.toBeNull();
  });

  it('updates visible manager links when live listWorkspaces reports a role demotion across navigation', async () => {
    let currentRole = 'ADMIN';
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Role Space', currentRole)];
      throw new Error(`Unexpected request ${path}`);
    });

    let navigate!: (to: string) => void;
    await renderShell(`/workspaces/${WS_1}/settings`, {
      onNavigateReady: (fn) => { navigate = fn; },
    });

    expect(linkByHref(railNav(), `/workspaces/${WS_1}/audit-logs`)).not.toBeNull();

    currentRole = 'MEMBER';
    await act(async () => { navigate(`/workspaces/${WS_1}/audit-logs`); });
    await flush();

    expect(linkByHref(railNav(), `/workspaces/${WS_1}/settings`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/audit-logs`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/webhooks`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/members`)).not.toBeNull();
  });

  it('aborts and ignores late listWorkspaces responses from the previous workspace after switching', async () => {
    const ws1Requests: Array<{ deferred: Deferred<WorkspaceSummary[]>; signal?: AbortSignal }> = [];
    const second = createDeferred<WorkspaceSummary[]>();
    let switchedToWs2 = false;

    mockAuth(async (path, init) => {
      if (path === '/api/v1/auth/workspaces') {
        if (!switchedToWs2) {
          const deferred = createDeferred<WorkspaceSummary[]>();
          ws1Requests.push({ deferred, signal: init?.signal ?? undefined });
          return deferred.promise;
        }
        return second.promise;
      }
      throw new Error(`Unexpected request ${path}`);
    });

    let navigate!: (to: string) => void;
    await renderShell(`/workspaces/${WS_1}/settings`, {
      onNavigateReady: (fn) => { navigate = fn; },
    });

    expect(ws1Requests.length).toBeGreaterThan(0);

    switchedToWs2 = true;
    await act(async () => { navigate(`/workspaces/${WS_2}/settings`); });
    await flush();

    for (const req of ws1Requests) {
      expect(req.signal?.aborted).toBe(true);
    }

    await act(async () => {
      second.resolve([makeWorkspace(WS_2, 'Second Member WS', 'MEMBER')]);
    });
    await flush();

    expect(railNav().textContent).toContain('Second Member WS');
    expect(linkByHref(railNav(), `/workspaces/${WS_2}/settings`)).toBeNull();

    await act(async () => {
      for (const req of ws1Requests) {
        req.deferred.resolve([
          makeWorkspace(WS_1, 'First Owner WS', 'OWNER'),
          makeWorkspace(WS_2, 'Second Owner Stale', 'OWNER'),
        ]);
      }
    });
    await flush();

    expect(railNav().textContent).toContain('Second Member WS');
    expect(railNav().textContent).not.toContain('First Owner WS');
    expect(linkByHref(railNav(), `/workspaces/${WS_2}/settings`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_2}/audit-logs`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_2}/webhooks`)).toBeNull();
  });

  it('fails closed when listWorkspaces errors or omits the current workspace while keeping retained links', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') throw new ApiError('forbidden', 403);
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    expect(linkByHref(railNav(), '/boards')).not.toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/members`)).not.toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/repositories`)).not.toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/settings`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/audit-logs`)).toBeNull();
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/webhooks`)).toBeNull();
  });

  it('closes the mobile drawer on Escape, returns focus to the trigger, and preserves URL', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    const trigger = menuTrigger();
    trigger.focus();
    await act(async () => { trigger.click(); });
    expect(drawerDialog().open).toBe(true);
    expect(trigger.getAttribute('aria-expanded')).toBe('true');

    await act(async () => {
      drawerDialog().dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }));
    });
    await flush();

    expect(drawerDialog().open).toBe(false);
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(document.activeElement).toBe(trigger);
    expect(currentUrl).toBe(`/workspaces/${WS_1}/settings`);
  });

  it('closes the mobile drawer and focuses the destination h1 when selecting Audit log across shell remount', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    const trigger = menuTrigger();
    trigger.focus();
    await act(async () => { trigger.click(); });
    expect(drawerDialog().open).toBe(true);

    const auditLink = linkByHref(drawerNav(), `/workspaces/${WS_1}/audit-logs`);
    expect(auditLink).not.toBeNull();

    await act(async () => { auditLink?.click(); });
    await flush();

    expect(currentUrl).toBe(`/workspaces/${WS_1}/audit-logs`);
    expect(drawerDialog().open).toBe(false);
    const heading = container?.querySelector('h1');
    expect(heading?.textContent).toBe('Nhật ký kiểm toán');
    expect(document.activeElement).toBe(heading);
    expect(linkByHref(railNav(), `/workspaces/${WS_1}/audit-logs`)?.getAttribute('aria-current')).toBe('page');
  });

  it('focuses an asynchronously rendered h1 after section navigation across shell remount', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`, { delayedAuditMs: 30 });

    const auditLink = linkByHref(railNav(), `/workspaces/${WS_1}/audit-logs`);
    expect(auditLink).not.toBeNull();

    await act(async () => { auditLink?.click(); });
    await act(async () => { await new Promise<void>((resolve) => setTimeout(resolve, 60)); });
    await flush();

    const heading = container?.querySelector('h1');
    expect(heading?.textContent).toBe('Nhật ký kiểm toán');
    expect(document.activeElement).toBe(heading);
  });

  it('keeps the drawer open and skips focus handoff on modifier-key link clicks', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    const trigger = menuTrigger();
    await act(async () => { trigger.click(); });
    const auditLink = linkByHref(drawerNav(), `/workspaces/${WS_1}/audit-logs`);
    expect(auditLink).not.toBeNull();

    await act(async () => {
      // Prevent jsdom from trying to open a real tab after React handles Ctrl+click.
      document.addEventListener('click', (event) => event.preventDefault(), { once: true });
      auditLink?.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, ctrlKey: true }));
    });
    await flush();

    expect(drawerDialog().open).toBe(true);
    expect(currentUrl).toBe(`/workspaces/${WS_1}/settings`);
  });

  it('closes the mobile drawer before focusing h1 when clicking the active route link', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      throw new Error(`Unexpected request ${path}`);
    });

    await renderShell(`/workspaces/${WS_1}/settings`);

    const heading = container?.querySelector('h1') as HTMLHeadingElement | null;
    expect(heading).not.toBeNull();

    await act(async () => { menuTrigger().click(); });
    const dialog = drawerDialog();
    expect(dialog.open).toBe(true);

    let dialogOpenDuringFocus: boolean | null = null;
    const origFocus = heading!.focus.bind(heading);
    heading!.focus = () => {
      dialogOpenDuringFocus = dialog.open;
      origFocus();
    };

    const settingsLink = linkByHref(drawerNav(), `/workspaces/${WS_1}/settings`);
    expect(settingsLink).not.toBeNull();

    await act(async () => { settingsLink?.click(); });
    await flush();

    expect(dialogOpenDuringFocus).toBe(false);
    expect(dialog.open).toBe(false);
    expect(document.activeElement).toBe(heading);
  });

  it('does not call listWorkspaces outside a workspace route and keeps account aria-current', async () => {
    const req = mockAuth(async () => []);
    await renderShell('/account');
    expect(req).not.toHaveBeenCalled();
    expect(linkByHref(container as HTMLElement, '/account')?.getAttribute('aria-current')).toBe('page');
  });

  it('shows where the page sits and names the workspace and board while a board is open', async () => {
    mockAuth(async () => [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]);
    await renderShell(`/workspaces/${WS_1}/repositories`, { locale: 'en' });
    const crumbs = container?.querySelector('nav[aria-label="Breadcrumb"]');
    expect(Array.from(crumbs?.querySelectorAll('li') ?? []).map((item) => item.textContent)).toEqual(['Workspace', 'Alpha Team', 'Repositories']);
    expect(crumbs?.querySelector('[aria-current="page"]')?.textContent).toBe('Repositories');

    const renderBoardBar = (status: 'connected' | 'reconnecting') => act(async () => {
      root?.render(
        <I18nProvider initialLocale="en">
          <MemoryRouter initialEntries={['/boards']}>
            <WorkspaceShell>
              <BoardTopBar
                user={{ id: 'u-1', email: 'user@devflow.test', fullName: 'Dev User', avatarUrl: null }}
                workspaces={[makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]}
                workspaceId={WS_1}
                boards={[{ id: 'b-1', workspaceId: WS_1, name: 'Sprint 5', description: null, archived: false }] as never}
                boardId="b-1"
                currentBoardArchived
                connectionStatus={status}
                syncBlocked={false}
                onWorkspaceChange={vi.fn()}
                onBoardChange={vi.fn()}
                onRetrySync={vi.fn()}
                onRetryConnection={vi.fn()}
                onSignOut={vi.fn()}
              />
            </WorkspaceShell>
          </MemoryRouter>
        </I18nProvider>,
      );
    });
    await renderBoardBar('connected');
    await flush();
    const boardCrumbs = container?.querySelector('nav[aria-label="Breadcrumb"]');
    expect(Array.from(boardCrumbs?.querySelectorAll('li') ?? []).map((item) => item.textContent)).toEqual(['Alpha Team', 'Sprint 5', 'Board']);
    expect(boardCrumbs?.querySelectorAll('[aria-current="page"]')).toHaveLength(1);
    expect(container?.querySelector('.df-crumbs')?.textContent).toContain('Archived');
    expect(container?.querySelector('.df-crumbs [role="status"]')).toBeNull();
    expect(container?.querySelector('.df-crumbs select')).toBeNull();
    expect(container?.querySelectorAll('.df-utilities button[aria-haspopup="menu"]')).toHaveLength(1);
    expect(container?.querySelectorAll('[data-testid^="locale-btn"]')).toHaveLength(1);

    // The header speaks up only when the connection needs attention.
    await renderBoardBar('reconnecting');
    expect(container?.querySelector('.df-crumbs [role="status"]')?.getAttribute('aria-label')).toContain('Reconnecting');
  });

  it('switches workspace and board and creates boards from the sidebar menus of a board page', async () => {
    mockAuth(async () => []);
    const onWorkspaceChange = vi.fn();
    const onCreateBoard = vi.fn(() => document.activeElement);
    const boards = [
      { id: 'b-1', workspaceId: WS_1, name: 'Sprint 5', description: null, archived: false },
      { id: 'b-2', workspaceId: WS_1, name: 'Old board', description: null, archived: true },
    ] as never;
    await act(async () => root?.render(
      <I18nProvider initialLocale="en">
        <MemoryRouter initialEntries={['/boards/b-1']}>
          <WorkspaceShell>
            <BoardTopBar
              user={null} workspaces={[makeWorkspace(WS_1, 'Alpha Team', 'OWNER'), makeWorkspace('ws-2', 'Beta Team', 'MEMBER')]}
              workspaceId={WS_1} boards={boards} boardId="b-1" connectionStatus="connected" syncBlocked={false}
              onWorkspaceChange={onWorkspaceChange} onBoardChange={vi.fn()} onRetrySync={vi.fn()} onRetryConnection={vi.fn()}
              onSignOut={vi.fn()} onCreateBoard={onCreateBoard}
            />
          </WorkspaceShell>
        </MemoryRouter>
      </I18nProvider>,
    ));
    await flush();
    const rail = container?.querySelector('.df-rail') as HTMLElement;
    const [workspaceTrigger, boardTrigger] = Array.from(rail.querySelectorAll<HTMLButtonElement>('button[aria-haspopup="menu"]'));
    const item = (scope: HTMLElement, text: string) =>
      Array.from(scope.querySelectorAll<HTMLElement>('[role="menuitem"]')).find((entry) => entry.textContent?.includes(text));

    await act(async () => workspaceTrigger.click());
    await act(async () => item(rail, 'Alpha Team')?.click());
    expect(onWorkspaceChange).not.toHaveBeenCalled();
    await act(async () => workspaceTrigger.click());
    await act(async () => item(rail, 'Beta Team')?.click());
    expect(onWorkspaceChange).toHaveBeenCalledExactlyOnceWith('ws-2');

    expect(boardTrigger.textContent).toContain('Sprint 5');
    await act(async () => boardTrigger.click());
    expect(item(rail, 'Old board')?.getAttribute('href')).toBe('/boards/b-2');
    expect(item(rail, 'Old board')?.textContent).toContain('Archived');
    await act(async () => item(rail, 'Create new board')?.click());
    expect(onCreateBoard).toHaveLastReturnedWith(boardTrigger);

    // From the drawer the action runs after the drawer closed, with the focus on the button that opened it.
    const menuButton = container?.querySelector<HTMLButtonElement>('.df-menu') as HTMLButtonElement;
    await act(async () => menuButton.click());
    const drawer = document.querySelector('dialog.df-menu-dialog') as HTMLDialogElement;
    await act(async () => drawer.querySelector<HTMLButtonElement>('[data-testid="board-menu"]')?.click());
    onCreateBoard.mockImplementationOnce(() => { expect(drawer.open).toBe(false); return document.activeElement; });
    await act(async () => item(drawer, 'Create new board')?.click());
    expect(onCreateBoard).toHaveBeenCalledTimes(2);
    expect(onCreateBoard).toHaveLastReturnedWith(menuButton);
  });

  it('names a board beyond the first page and lets the user load the other boards', async () => {
    const board = (n: number) => ({ id: `b-${n}`, workspaceId: WS_1, name: `Board ${n}`, description: null, archived: false });
    let failing = true;
    const request = mockAuth(async (path: string) => {
      if (!path.includes('/boards')) return [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')];
      const page = Number(new URL(path, 'https://devflow.test').searchParams.get('page'));
      if (page === 1 && failing) throw new Error('offline');
      return { items: page === 0 ? Array.from({ length: 100 }, (_, index) => board(index + 1)) : [board(100), board(101), board(102)], page, size: 100, totalElements: 102, totalPages: 2 };
    });
    const open = board(101);
    const Backlog = () => {
      useBoardShell(request as never, open as never);
      return <h1>Backlog</h1>;
    };
    await act(async () => root?.render(
      <I18nProvider initialLocale="en">
        <MemoryRouter initialEntries={['/boards/b-101/backlog']}><WorkspaceShell><Backlog /></WorkspaceShell></MemoryRouter>
      </I18nProvider>,
    ));
    await flush();
    expect(Array.from(container?.querySelectorAll('nav[aria-label="Breadcrumb"] li') ?? []).map((item) => item.textContent)).toContain('Board 101');
    const rail = container!.querySelector<HTMLElement>('.df-rail')!;
    const trigger = rail.querySelector<HTMLButtonElement>('[data-testid="board-menu"]')!;
    expect(trigger.textContent).toContain('Board 101');
    await act(async () => trigger.click());
    const names = () => Array.from(rail.querySelectorAll('a[role="menuitem"]')).map((item) => item.textContent);
    expect(names()).toHaveLength(101);
    expect(names().filter((name) => name?.includes('Board 101'))).toEqual(['Board 101Current board']);
    const more = () => Array.from(rail.querySelectorAll<HTMLButtonElement>('button[role="menuitem"]')).find((item) => /more boards/i.test(item.textContent ?? ''));

    await act(async () => more()!.click());
    await flush();
    expect(rail.querySelector('[role="alert"]')?.textContent).toContain('Could not load');
    failing = false;
    await act(async () => more()!.click());
    await flush();
    expect(names()).toHaveLength(102);
    expect(new Set(names()).size).toBe(102);
    expect(more()).toBeUndefined();
    expect(document.activeElement?.textContent).toContain('Board 102');
  });

  it('keeps the workspace and board menus on the other pages of a board', async () => {
    const boards = [{ id: 'b-1', workspaceId: WS_1, name: 'Sprint 5', description: null, archived: false }];
    const request = mockAuth(async (path: string) =>
      path.includes('/boards') ? { items: boards } : [makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]);
    const Backlog = () => {
      useBoardShell(request as never, { id: 'b-1', workspaceId: WS_1 } as never);
      return <h1>Backlog</h1>;
    };
    const render = (page: React.ReactNode) => act(async () => root?.render(
      <I18nProvider initialLocale="en">
        <MemoryRouter initialEntries={['/boards/b-1/backlog']}><WorkspaceShell>{page}</WorkspaceShell></MemoryRouter>
      </I18nProvider>,
    ));
    const triggers = () => Array.from(container?.querySelectorAll('.df-rail button[aria-haspopup="menu"]') ?? []).map((item) => item.textContent);
    await render(<Backlog />);
    await flush();
    expect(triggers()).toEqual([expect.stringContaining('Alpha Team'), expect.stringContaining('Sprint 5')]);
    expect(Array.from(container?.querySelectorAll('nav[aria-label="Breadcrumb"] li') ?? []).map((item) => item.textContent))
      .toEqual(['Alpha Team', 'Sprint 5', 'Sprint planning']);

    await render(
      <BoardTopBar
        user={null} workspaces={[makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]} workspaceId={WS_1} boards={boards as never} boardId="b-1"
        connectionStatus="connected" syncBlocked={false} onWorkspaceChange={vi.fn()} onBoardChange={vi.fn()}
        onRetrySync={vi.fn()} onRetryConnection={vi.fn()} onSignOut={vi.fn()}
      />,
    );
    expect(triggers()).toHaveLength(2);
    await render(<p>Gone</p>);
    expect(triggers()).toHaveLength(0);
  });

  it('keeps the open account menu and its focus when the board page arrives', async () => {
    mockAuth(async () => []);
    const onCreateBoard = vi.fn();
    const render = (page: React.ReactNode) => act(async () => root?.render(
      <I18nProvider initialLocale="en">
        <MemoryRouter initialEntries={['/boards/b-1']}><WorkspaceShell>{page}</WorkspaceShell></MemoryRouter>
      </I18nProvider>,
    ));
    const board = (workspaceId: string, create: () => void) => (
      <BoardTopBar
        user={null} workspaces={[makeWorkspace(WS_1, 'Alpha Team', 'OWNER')]} workspaceId={workspaceId} boards={[]}
        connectionStatus="connected" syncBlocked={false} onWorkspaceChange={vi.fn()} onBoardChange={vi.fn()}
        onRetrySync={vi.fn()} onRetryConnection={vi.fn()} onSignOut={vi.fn()} onCreateBoard={create}
      />
    );
    await render(<p>Loading</p>);
    await act(async () => container?.querySelector<HTMLButtonElement>('.df-actions button[aria-haspopup="menu"]')?.click());
    const focused = document.activeElement;
    expect(focused?.getAttribute('role')).toBe('menuitem');

    await render(board('', vi.fn()));
    await render(board(WS_1, vi.fn()));
    await render(board(WS_1, onCreateBoard));
    expect(document.activeElement).toBe(focused);
    const menu = container?.querySelector('[role="menu"]');
    expect(menu?.textContent).toContain('Alpha Team');
    const create = Array.from(menu?.querySelectorAll('button') ?? []).find((item) => item.textContent === messagesEn['topbar.createBoardMenu']);
    await act(async () => create?.click());
    expect(onCreateBoard).toHaveBeenCalledTimes(1);

    await render(<p>Gone</p>);
    await act(async () => container?.querySelector<HTMLButtonElement>('.df-actions button[aria-haspopup="menu"]')?.click());
    expect(container?.querySelector('[role="menu"]')?.textContent).not.toContain('Alpha Team');
    expect(container?.querySelector('nav[aria-label="Breadcrumb"]')).not.toBeNull();
  });

  it('moves through the account menu with the arrow keys and signs out', async () => {
    mockAuth(async () => []);
    await renderShell('/my-tasks', { locale: 'en' });
    const signOut = vi.mocked(authModule.useAuth).mock.results[0].value.signOut;
    const trigger = container?.querySelector<HTMLButtonElement>('.df-actions button[aria-haspopup="menu"]');
    await act(async () => trigger?.click());
    const items = Array.from(container?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? []);
    expect(document.activeElement).toBe(items[0]);
    await act(async () => { items[0].dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowUp', bubbles: true })); });
    expect(document.activeElement).toBe(items[items.length - 1]);
    await act(async () => items[items.length - 1].click());
    expect(signOut).toHaveBeenCalledTimes(1);
    expect(container?.querySelector('[role="menu"]')).toBeNull();
  });

  it('switches workspace from the drawer, and Escape closes only the open menu', async () => {
    mockAuth(async () => [makeWorkspace(WS_1, 'Alpha Team', 'OWNER'), makeWorkspace(WS_2, 'Beta Team', 'MEMBER')]);
    await renderShell(`/workspaces/${WS_1}/members`);
    await act(async () => menuTrigger().click());
    const picker = () => drawerNav().querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]');
    await act(async () => picker()?.click());
    await act(async () => {
      document.activeElement?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }));
    });
    expect(drawerNav().querySelector('[role="menu"]')).toBeNull();
    expect(drawerDialog().hasAttribute('open')).toBe(true);
    expect(document.activeElement).toBe(picker());

    await act(async () => picker()?.click());
    await act(async () => linkByHref(drawerNav().querySelector('[role="menu"]')!, `/boards?workspace=${WS_2}`)?.click());
    await flush();
    expect(currentUrl).toBe(`/boards?workspace=${WS_2}`);
    expect(drawerDialog().hasAttribute('open')).toBe(false);
  });
});
