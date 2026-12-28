// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import App from '../App';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
vi.hoisted(() => {
  if (!('ResizeObserver' in globalThis)) {
    (globalThis as { ResizeObserver?: unknown }).ResizeObserver = class {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  }
});

const STORAGE_KEY = 'devflow.session.v1';
const user = { id: 'owner-1', email: 'owner@devflow.test', fullName: 'Owner', avatarUrl: null };
const owner = { userId: 'owner-1', fullName: 'Owner', avatarUrl: null, role: 'OWNER' };
const member = { userId: 'member-1', fullName: 'Member One', avatarUrl: null, role: 'MEMBER' };
const invitation = {
  id: 'invite-1',
  workspaceId: 'ws-1',
  email: 'invited@devflow.test',
  role: 'MEMBER',
  status: 'PENDING',
  invitedBy: 'owner-1',
  expiresAt: '2026-12-19T00:00:00Z',
  createdAt: '2026-12-12T00:00:00Z',
};

let root: Root | null = null;
let container: HTMLDivElement;

function json(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/problem+json' } });
}

function memberPage(items = [owner, member], page = 0, totalPages = 1) {
  return { items, page, size: 20, totalElements: totalPages * 20, totalPages };
}

function stubServer(
  routes: Record<string, (init?: RequestInit) => Response | Promise<Response>> = {},
  role: 'OWNER' | 'ADMIN' | 'MEMBER' | (() => 'OWNER' | 'ADMIN' | 'MEMBER') = 'OWNER',
) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
    const method = (init?.method ?? 'GET').toUpperCase();
    const path = String(input);
    if (path === '/api/v1/auth/me' && method === 'GET') {
      return new Response(JSON.stringify(user), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (path === '/api/v1/auth/workspaces' && method === 'GET') {
      return json(200, [{
        id: 'ws-1',
        name: 'Team',
        slug: 'team',
        role: typeof role === 'function' ? role() : role,
        createdAt: '2026-12-12T00:00:00Z',
      }]);
    }
    const route = routes[`${method} ${path}`];
    if (route) return route(init);
    if (path.startsWith('/api/v1/auth/workspaces/ws-1/members?') && method === 'GET') return json(200, memberPage());
    throw new Error(`Unexpected request ${method} ${path}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const callsTo = (fetchMock: ReturnType<typeof stubServer>, method: string, match: string) =>
  fetchMock.mock.calls.filter(([input, init]) =>
    String(input).includes(match) && (init?.method ?? 'GET').toUpperCase() === method);

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mountPage() {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'access-token', refreshToken: 'refresh-token', user }));
  window.history.replaceState(null, '', '/workspaces/ws-1/members');
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(<StrictMode><BrowserRouter><App /></BrowserRouter></StrictMode>));
  await settle();
  await settle();
}

function buttonNamed(label: string) {
  const button = Array.from(container.querySelectorAll('button')).find((element) => element.textContent?.includes(label));
  if (!button) throw new Error(`No button "${label}"`);
  return button;
}

function inputValue(selector: string, value: string) {
  const input = container.querySelector<HTMLInputElement>(selector);
  if (!input) throw new Error(`No input ${selector}`);
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

function selectValue(selector: string, value: string) {
  const select = container.querySelector<HTMLSelectElement>(selector);
  if (!select) throw new Error(`No select ${selector}`);
  Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value')?.set?.call(select, value);
  select.dispatchEvent(new Event('change', { bubbles: true }));
}

beforeAll(() => {
  if (!HTMLDialogElement.prototype.showModal) {
    HTMLDialogElement.prototype.showModal = function showModal() { this.setAttribute('open', ''); };
  }
  if (!HTMLDialogElement.prototype.close) {
    HTMLDialogElement.prototype.close = function close() { this.removeAttribute('open'); };
  }
});

afterEach(async () => {
  vi.unstubAllEnvs();
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

describe('WorkspaceManagementPage', () => {
  it('loads the member roster independently when a member cannot list invitations', async () => {
    const fetchMock = stubServer({}, 'MEMBER');
    await mountPage();

    expect(container.textContent).toContain('Member One');
    expect(container.textContent).not.toContain('Lời mời đang chờ');
    expect(callsTo(fetchMock, 'GET', '/invitations')).toHaveLength(0);
    expect(callsTo(fetchMock, 'GET', '/members?').length).toBeGreaterThan(0);
  });

  it.each(['', 'true'])('links to the audit log, also in the split stack (%s)', async (split) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    stubServer({ 'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]) });
    await mountPage();
    expect(container.querySelector('a[href="/workspaces/ws-1/settings"]')).not.toBeNull();
    expect(container.querySelector('a[href="/workspaces/ws-1/audit-logs"]')).not.toBeNull();

    await act(async () => {
      window.history.pushState(null, '', '/workspaces');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    expect(container.querySelector('a[href="/workspaces/ws-1/settings"]')).not.toBeNull();
    expect(container.querySelector('a[href="/workspaces/ws-1/audit-logs"]')).not.toBeNull();

    // A saved link to the page opens it.
    await act(async () => {
      window.history.pushState(null, '', '/workspaces/ws-1/audit-logs');
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    expect(window.location.pathname).toBe('/workspaces/ws-1/audit-logs');
  });

  it('offers a retry when the lists cannot be loaded, and loads them again', async () => {
    let down = true;
    const unavailable = () => json(503, { type: 'about:blank', status: 503, code: 'UPSTREAM_UNAVAILABLE' });
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/members?q=&page=0&size=20': () => (down ? unavailable() : json(200, memberPage())),
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => (down ? unavailable() : json(200, [invitation])),
    });
    await mountPage();
    expect(container.querySelector('[role="alert"]')).not.toBeNull();
    expect(container.textContent).not.toContain('Member One');

    down = false;
    const before = callsTo(fetchMock, 'GET', '/members?').length;
    await act(async () => buttonNamed('Thử lại').click());
    await settle();
    expect(callsTo(fetchMock, 'GET', '/members?').length).toBe(before + 1);
    expect(container.textContent).toContain('Member One');
    expect(container.textContent).toContain('invited@devflow.test');
    expect(container.querySelector('[role="alert"]')).toBeNull();
    expect(Array.from(container.querySelectorAll('button')).some((button) => button.textContent?.includes('Thử lại'))).toBe(false);
  });

  it('drops the roster error when a new search succeeds, and keeps the error of the invitations', async () => {
    let invitationsDown = false;
    const down = () => json(503, { type: 'about:blank', status: 503, code: 'UPSTREAM_UNAVAILABLE' });
    stubServer({
      'GET /api/v1/auth/workspaces/ws-1/members?q=&page=0&size=20': down,
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => (invitationsDown ? down() : json(200, [])),
    });
    await mountPage();
    expect(container.querySelector('[role="alert"]')).not.toBeNull();
    await act(async () => inputValue('input[aria-label="Tìm thành viên"]', 'one'));
    await settle();
    expect(container.textContent).toContain('Member One');
    expect(container.querySelector('[role="alert"]')).toBeNull();

    invitationsDown = true;
    await act(async () => inputValue('input[aria-label="Tìm thành viên"]', ''));
    await settle();
    await act(async () => buttonNamed('Thử lại').click());
    await settle();
    await act(async () => inputValue('input[aria-label="Tìm thành viên"]', 'one'));
    await settle();
    expect(container.textContent).toContain('Member One');
    expect(container.querySelectorAll('[role="alert"]')).toHaveLength(1);
  });

  it('keeps owner controls and role scoped to the workspace while paging and filtering the roster', async () => {
    const pageTwoMember = { userId: 'member-2', fullName: 'Second Member', avatarUrl: null, role: 'ADMIN' };
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/members?q=&page=0&size=20': () => json(200, memberPage([owner, member], 0, 2)),
      'GET /api/v1/auth/workspaces/ws-1/members?q=&page=1&size=20': () => json(200, memberPage([pageTwoMember], 1, 2)),
      'GET /api/v1/auth/workspaces/ws-1/members?q=Owner&page=0&size=20': () => json(200, memberPage([owner])),
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
    });
    await mountPage();
    expect(container.textContent).toContain('Lời mời đang chờ');
    expect(container.textContent).toContain('Thu hồi');
    const invitationLoads = callsTo(fetchMock, 'GET', '/invitations').length;
    await act(async () => buttonNamed('Trang sau').click());
    await settle();
    expect(container.textContent).toContain('Second Member');
    await act(async () => inputValue('input[placeholder="Tìm thành viên"]', 'Owner'));
    await settle();
    expect(container.textContent).toContain('Owner');
    expect(container.querySelector('select')?.querySelector('option[value="ADMIN"]')).not.toBeNull();
    expect(callsTo(fetchMock, 'GET', '/invitations')).toHaveLength(invitationLoads);
    expect(fetchMock.mock.calls.filter(([input, init]) =>
      String(input) === '/api/v1/auth/workspaces' && (init?.method ?? 'GET').toUpperCase() === 'GET')).toHaveLength(2);
  });

  it('validates and submits an invitation while preserving its input on conflict', async () => {
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
      'POST /api/v1/auth/workspaces/ws-1/invitations': () =>
        json(409, { status: 409, code: 'INVITATION_ALREADY_PENDING' }),
    });
    await mountPage();

    const email = container.querySelector<HTMLInputElement>('input[type="email"]');
    expect(email?.required).toBe(true);
    await act(async () => inputValue('input[type="email"]', 'invited@devflow.test'));
    await act(async () => buttonNamed('Mời').click());
    await settle();

    expect(callsTo(fetchMock, 'POST', '/invitations')).toHaveLength(1);
    expect(container.textContent).toContain('đã có lời mời đang chờ');
    expect(container.textContent).not.toContain('đã được đăng ký');
    expect(container.querySelector<HTMLInputElement>('input[type="email"]')?.value).toBe('invited@devflow.test');
    expect(container.textContent).toContain('Member One');
  });

  it('explains invitation quota conflicts', async () => {
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
      'POST /api/v1/auth/workspaces/ws-1/invitations': () =>
        json(409, { status: 409, code: 'INVITATION_LIMIT_REACHED' }),
    });
    await mountPage();
    await act(async () => inputValue('input[type="email"]', 'another@devflow.test'));
    await act(async () => buttonNamed('Mời').click());
    await settle();

    expect(container.textContent).toContain('đạt giới hạn lời mời đang chờ');
    expect(container.querySelector<HTMLInputElement>('input[type="email"]')?.value).toBe('another@devflow.test');
    expect(callsTo(fetchMock, 'POST', '/invitations')).toHaveLength(1);
  });

  it('resets invite role to MEMBER after owner rights are lost', async () => {
    let role: 'OWNER' | 'ADMIN' = 'OWNER';
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
      'POST /api/v1/auth/workspaces/ws-1/invitations': () => {
        role = 'ADMIN';
        return json(201, invitation);
      },
    }, () => role);
    await mountPage();
    selectValue('form select', 'ADMIN');
    expect(container.querySelector<HTMLSelectElement>('form select')?.value).toBe('ADMIN');
    await act(async () => inputValue('input[type="email"]', 'another@devflow.test'));
    await act(async () => buttonNamed('Mời').click());
    await settle();
    await settle();

    expect(container.querySelector<HTMLSelectElement>('form select')?.value).toBe('MEMBER');
    expect(container.querySelector('form select option[value="ADMIN"]')).toBeNull();
    expect(callsTo(fetchMock, 'POST', '/invitations')).toHaveLength(1);
  });

  it('limits an admin to member invitations and revokes an invitation after confirmation', async () => {
    let pending = [invitation];
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, pending),
      'POST /api/v1/auth/workspaces/ws-1/invitations': () => json(201, invitation),
      'DELETE /api/v1/auth/workspaces/ws-1/invitations/invite-1': () => {
        pending = [];
        return new Response(null, { status: 204 });
      },
    }, 'ADMIN');
    await mountPage();

    expect(container.textContent).toContain('Lời mời đang chờ');
    expect(container.querySelector('select option[value="ADMIN"]')).toBeNull();
    expect(Array.from(container.querySelectorAll('button')).find((button) => button.textContent?.includes('Thăng Admin'))).toBeUndefined();
    await act(async () => buttonNamed('Thu hồi').click());
    await act(async () => buttonNamed('Xác nhận').click());
    await settle();
    await settle();

    expect(callsTo(fetchMock, 'DELETE', '/invitations/invite-1')).toHaveLength(1);
    expect(container.textContent).not.toContain('invited@devflow.test');
  });

  it('sends no role, removal, transfer, or revoke mutation when each confirmation is cancelled', async () => {
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
    });
    await mountPage();

    for (const action of ['Thăng Admin', 'Xoá', 'Chuyển owner', 'Thu hồi']) {
      await act(async () => buttonNamed(action).click());
      const dialog = container.querySelector('dialog[open]');
      expect(dialog).not.toBeNull();
      if (action === 'Chuyển owner') {
        expect(dialog?.querySelector('h2')?.textContent).toBe('Chuyển quyền sở hữu?');
        expect(dialog?.textContent).toContain('Member One');
      }
      await act(async () => dialog?.querySelector<HTMLButtonElement>('button')?.click());
    }

    expect(callsTo(fetchMock, 'PATCH', '/role')).toHaveLength(0);
    expect(callsTo(fetchMock, 'DELETE', '/members/member-1')).toHaveLength(0);
    expect(callsTo(fetchMock, 'POST', '/transfer-ownership')).toHaveLength(0);
    expect(callsTo(fetchMock, 'DELETE', '/invitations/invite-1')).toHaveLength(0);
  });

  it('keeps the active confirmation and roster when a management mutation fails', async () => {
    const fetchMock = stubServer({
      'GET /api/v1/auth/workspaces/ws-1/invitations': () => json(200, [invitation]),
      'DELETE /api/v1/auth/workspaces/ws-1/members/member-1': () =>
        json(409, { status: 409, code: 'WORKSPACE_OWNER_REMOVAL_FORBIDDEN' }),
    });
    await mountPage();
    await act(async () => buttonNamed('Xoá').click());
    await act(async () => buttonNamed('Xác nhận').click());
    await settle();

    expect(callsTo(fetchMock, 'DELETE', '/members/member-1')).toHaveLength(1);
    expect(container.querySelector('dialog[open]')?.textContent).toContain('Không thể xoá owner');
    expect(container.textContent).toContain('Member One');
  });
});
