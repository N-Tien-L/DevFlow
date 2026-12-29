// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import App from '../App';

const redirect = vi.hoisted(() => vi.fn());
vi.mock('../auth/oauthUrl', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../auth/oauthUrl')>()),
  redirectToProvider: redirect,
}));

// The real App is rendered so the route guards take part; its board page loads @dnd-kit, which needs
// ResizeObserver as soon as it is imported. jsdom has none.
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
const PASSWORD = 'correct horse battery';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An Nguyen', avatarUrl: null };

let root: Root | null = null;
let container: HTMLDivElement;

function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/problem+json', ...headers } });
}

const PASSWORD_USER_METHODS = { hasPassword: true, github: null };
const GITHUB_ONLY_METHODS = { hasPassword: false, github: { login: 'an-dev', linkedAt: '2026-01-01T00:00:00Z' } };
const MFA_SETUP = 'POST /api/v1/auth/me/mfa/enrollment';
const MFA_CONFIRM = `${MFA_SETUP}/confirm`;
const MFA_REPLACE = 'POST /api/v1/auth/me/mfa/recovery-codes/replace';
const MFA_SETTINGS = 'GET /api/v1/auth/me/mfa';

function enrollment(expiresAt = new Date(Date.now() + 600_000).toISOString(), headers?: Record<string, string>) {
  return json(200, {
    enrollmentId: 'test-setup', expiresAt, manualKey: 'TESTKEY23456',
    provisioningUri: 'otpauth://totp/DevFlow:test?secret=TESTKEY23456',
  }, headers);
}

/**
 * Answers the session check with the signed-in user, every DELETE /me with `onDelete`, and the sign-in methods
 * with `methods`. Other routes ("METHOD /path") come from `routes`.
 */
function stubServer(
  onDelete: (init?: RequestInit) => Response | Promise<Response>,
  { methods = PASSWORD_USER_METHODS, routes = {}, githubEnabled = true }: { methods?: object; routes?: Record<string, (init?: RequestInit) => Response | Promise<Response>>; githubEnabled?: boolean } = {},
) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
    const method = (init?.method ?? 'GET').toUpperCase();
    if (String(input) === '/api/v1/auth/me' && method === 'GET') {
      return new Response(JSON.stringify(user), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (String(input) === '/api/v1/auth/me' && method === 'DELETE') return onDelete(init);
    if (String(input) === '/api/v1/auth/me/sign-in-methods' && method === 'GET') return json(200, methods);
    if (String(input) === '/api/v1/auth/providers' && method === 'GET') return json(200, { github: { enabled: githubEnabled } });
    const route = routes[`${method} ${String(input)}`];
    if (route) return route(init);
    if (String(input) === '/api/v1/auth/me/sessions' && method === 'GET') return json(200, { sessions: [], nextCursor: null });
    if (String(input) === '/api/v1/auth/me/mfa' && method === 'GET') return json(200, { enabled: false, unusedRecoveryCodes: 0 });
    if (String(input) === '/api/v1/auth/tokens' && method === 'GET') return json(200, []);
    if (String(input) === '/api/v1/notifications/preferences' && method === 'GET') {
      const channel = { inApp: true, email: 'OFF' };
      return json(200, {
        version: 0, zoneId: 'UTC', digestTime: '08:00',
        channels: {
          ASSIGNMENT: channel, COMMENT: channel, MENTION: channel, CI_FAILURE: channel, DEADLINE_RISK: channel,
        },
      });
    }
    throw new Error(`Unexpected request ${method} ${String(input)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const deleteCalls = (fetchMock: ReturnType<typeof stubServer>) =>
  fetchMock.mock.calls.filter(([input, init]) => String(input) === '/api/v1/auth/me' && init?.method === 'DELETE');

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function goThroughHistory(direction: 'back' | 'forward') {
  await act(async () => {
    const changed = new Promise<void>((resolve) => window.addEventListener('popstate', () => resolve(), { once: true }));
    window.history[direction]();
    await changed;
  });
}

async function mountAccountPage(url = '/account') {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'access-token', refreshToken: 'refresh-token', user }));
  window.history.replaceState(null, '', url);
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

function buttonNamed(label: string) {
  const button = Array.from(container.querySelectorAll('button')).find((element) => element.textContent?.includes(label));
  if (!button) throw new Error(`No button "${label}"`);
  return button;
}

const dialog = () => container.querySelector('dialog');
const passwordInput = () => dialog()?.querySelector<HTMLInputElement>('input[autocomplete="current-password"]') ?? null;
const submitButton = () => dialog()?.querySelector<HTMLButtonElement>('button[type="submit"]') ?? null;

async function openDialog() {
  await act(async () => buttonNamed('Xoá tài khoản…').click());
}

async function submitPassword(password: string) {
  await act(async () => {
    const input = passwordInput();
    if (!input) throw new Error('No password field');
    // React tracks the last value it set; going through the native setter makes it see a real change.
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, password);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await act(async () => submitButton()?.click());
  await settle();
}

async function submitMfa(autocomplete: string, value: string, button: string) {
  const section = container.querySelector('[aria-labelledby="account-mfa-heading"]');
  const input = section?.querySelector<HTMLInputElement>(`input[autocomplete="${autocomplete}"]`);
  if (!input) throw new Error('No MFA field');
  await act(async () => {
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
    input.dispatchEvent(new Event('input', { bubbles: true }));
  });
  await act(async () => buttonNamed(button).click());
  await settle();
}

beforeAll(() => {
  // jsdom has no modal dialogs; opening one only has to set the `open` attribute here.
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
  redirect.mockReset();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

describe('AccountPage', () => {
  it.each(['back', 'forward', 'pagehide'] as const)('discards activation recovery codes on %s under StrictMode', async (exit) => {
    window.history.replaceState(null, '', '/register');
    window.history.pushState(null, '', '/account');
    window.history.pushState(null, '', '/forgot-password');
    await goThroughHistory('back');
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETUP]: () => enrollment(),
      [MFA_CONFIRM]: () => json(200, { recoveryCodes: ['ONCE-ONLY-TEST'] }),
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).toContain('ONCE-ONLY-TEST');

    if (exit === 'pagehide') {
      await act(async () => {
        window.dispatchEvent(new Event('pagehide'));
        expect(container.textContent).not.toContain('ONCE-ONLY-TEST');
      });
    } else {
      await goThroughHistory(exit);
      expect(window.location.pathname).toBe(exit === 'back' ? '/register' : '/forgot-password');
      await goThroughHistory(exit === 'back' ? 'forward' : 'back');
    }
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).not.toContain('ONCE-ONLY-TEST');
    expect(container.querySelector('input[autocomplete="username"]')).not.toBeNull();
  });

  it.each([
    { action: 'confirm', path: MFA_CONFIRM, button: 'Bật xác minh hai bước' },
    { action: 'replace', path: MFA_REPLACE, button: 'Tạo bộ mã khôi phục mới' },
  ])('keeps the proof for manual $action after the access token is refreshed', async ({ action, path, button }) => {
    let refreshed = false;
    const mutation = vi.fn(() => refreshed
      ? json(200, { recoveryCodes: ['MANUAL-RETRY-CODE'] })
      : json(401, { code: 'AUTHENTICATION_REQUIRED' }));
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETTINGS]: () => json(200, { enabled: action === 'replace', unusedRecoveryCodes: 2 }),
      [MFA_SETUP]: () => enrollment(),
      [path]: mutation,
      'POST /api/v1/auth/refresh': () => {
        refreshed = true;
        return json(200, { accessToken: 'updated', refreshToken: 'updated-refresh', user });
      },
    } });
    await mountAccountPage();
    if (action === 'confirm') await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', button);

    expect(refreshed).toBe(true);
    expect(mutation).toHaveBeenCalledTimes(1);
    expect(container.textContent).toMatch(/phiên đăng nhập đã được làm mới/i);
    expect(container.querySelector<HTMLInputElement>('input[autocomplete="one-time-code"]')?.value).toBe('012345');
    await act(async () => buttonNamed(button).click());
    expect(mutation).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('MANUAL-RETRY-CODE');
  });

  it.each([429, 503])('keeps GitHub setup proof through a retryable %i', async (status) => {
    const setup = vi.fn()
      .mockReturnValueOnce(json(status, { code: status === 429 ? 'RATE_LIMIT_EXCEEDED' : 'DATABASE_BUSY' }, { 'Retry-After': '1' }))
      .mockImplementation(() => enrollment());
    stubServer(() => new Response(null, { status: 204 }), { methods: GITHUB_ONLY_METHODS, routes: { [MFA_SETUP]: setup } });
    await mountAccountPage('/account?mfa=github');
    const retry = 'Tiếp tục thiết lập sau khi xác nhận GitHub';
    await act(async () => buttonNamed(retry).click());
    expect(buttonNamed(retry).disabled).toBe(true);
    expect(setup).toHaveBeenCalledTimes(1);
    vi.spyOn(Date, 'now').mockReturnValue(Date.now() + 1_001);
    await act(async () => new Promise((resolve) => setTimeout(resolve, 275)));
    await act(async () => buttonNamed(retry).click());
    expect(setup).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('TESTKEY23456');
  });

  it.each([['', false], ['true', true]])('offers account deletion and names the later cleanup of the split stack (%s)', async (split, later) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage('/account#reauth=reauth-token-1');
    expect(container.querySelector('#account-delete-heading')).not.toBeNull();
    expect(dialog()?.textContent?.includes('được dọn sau đó vài phút')).toBe(later);
    expect(container.querySelector('[aria-labelledby="account-mfa-heading"]')).not.toBeNull();
  });

  it('asks for fresh GitHub proof after an ambiguous enrollment setup', async () => {
    const setup = vi.fn(() => json(503, { detail: 'private error detail' }));
    stubServer(() => new Response(null, { status: 204 }), { methods: GITHUB_ONLY_METHODS, routes: { [MFA_SETUP]: setup } });
    await mountAccountPage('/account?mfa=github');
    await act(async () => buttonNamed('Tiếp tục thiết lập sau khi xác nhận GitHub').click());
    expect(setup).toHaveBeenCalledTimes(1);
    expect(buttonNamed('Xác nhận bằng GitHub')).toBeDefined();
    expect(container.textContent).toMatch(/chưa xác định được kết quả thiết lập/i);
    expect(container.textContent).not.toContain('private error detail');
  });

  it('removes the enrollment QR, manual key and typed code before the page is cached', async () => {
    stubServer(() => new Response(null, { status: 204 }), { routes: { [MFA_SETUP]: () => enrollment() } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    const input = container.querySelector<HTMLInputElement>('input[autocomplete="one-time-code"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, '012345');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    expect(input.value).toBe('012345');
    expect(container.textContent).toContain('TESTKEY23456');
    await act(async () => {
      window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
      expect(container.textContent).not.toContain('TESTKEY23456');
      expect(container.querySelector('svg[role="img"] title')).toBeNull();
      expect(input.isConnected).toBe(false);
    });
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    expect(container.querySelector<HTMLInputElement>('input[autocomplete="current-password"]')?.value).toBe('');
  });

  it.each(['setup', 'replace'] as const)('aborts a pending %s on pagehide and discards the late response', async (action) => {
    const replacing = action === 'replace';
    const path = replacing ? MFA_REPLACE : MFA_SETUP;
    let resolveMutation!: (response: Response) => void;
    const mutation = vi.fn<(init?: RequestInit) => Promise<Response>>(() => new Promise((resolve) => { resolveMutation = resolve; }));
    const settings = vi.fn(() => json(200, { enabled: replacing, unusedRecoveryCodes: replacing ? 2 : 0 }));
    stubServer(() => new Response(null, { status: 204 }), { routes: { [MFA_SETTINGS]: settings, [path]: mutation } });
    await mountAccountPage();
    settings.mockClear();
    if (replacing) await submitMfa('one-time-code', '012345', 'Tạo bộ mã khôi phục mới');
    else await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })));
    expect(mutation.mock.calls[0]?.[0]?.signal?.aborted).toBe(true);
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    await act(async () => resolveMutation(replacing ? json(200, { recoveryCodes: ['LATE-RECOVERY-CODE'] }) : enrollment()));
    expect(container.textContent).not.toMatch(/LATE-RECOVERY-CODE|TESTKEY23456/);
    expect(mutation).toHaveBeenCalledTimes(1);
    expect(settings).toHaveBeenCalledTimes(1);
  });

  it('removes a displayed replacement batch before pagehide returns', async () => {
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETTINGS]: () => json(200, { enabled: true, unusedRecoveryCodes: 2 }),
      [MFA_REPLACE]: () => json(200, { recoveryCodes: ['DISPLAYED-RECOVERY-CODE'] }),
    } });
    await mountAccountPage();
    await submitMfa('one-time-code', '012345', 'Tạo bộ mã khôi phục mới');
    expect(container.textContent).toContain('DISPLAYED-RECOVERY-CODE');
    await act(async () => {
      window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
      expect(container.textContent).not.toContain('DISPLAYED-RECOVERY-CODE');
    });
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    expect(container.textContent).not.toContain('DISPLAYED-RECOVERY-CODE');
  });

  it('reconciles a confirmation interrupted by pagehide without showing its delayed codes', async () => {
    let resolveConfirm!: (response: Response) => void;
    let enabled = false;
    const confirm = vi.fn<(init?: RequestInit) => Promise<Response>>(() => new Promise((resolve) => { resolveConfirm = resolve; }));
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETTINGS]: () => json(200, { enabled, unusedRecoveryCodes: enabled ? 10 : 0 }),
      [MFA_SETUP]: () => enrollment(),
      [MFA_CONFIRM]: confirm,
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })));
    expect(confirm.mock.calls[0]?.[0]?.signal?.aborted).toBe(true);
    expect(container.textContent).not.toContain('TESTKEY23456');
    enabled = true;
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    await act(async () => resolveConfirm(json(200, { recoveryCodes: ['DELAYED-CONFIRMATION-CODE'] })));
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).not.toContain('DELAYED-CONFIRMATION-CODE');
    expect(confirm).toHaveBeenCalledTimes(1);
  });

  it.each([500, 503])('uses the HTTP contract to distinguish replacement failure on %i', async (status) => {
    let count = 2;
    const settings = vi.fn(() => json(200, { enabled: true, unusedRecoveryCodes: count }));
    const replace = vi.fn(() => {
      if (status === 500) count = 10;
      return status === 500 ? json(500, { code: 'INTERNAL_ERROR' }) : json(503, { code: 'DATABASE_BUSY' }, { 'Retry-After': '30' });
    });
    stubServer(() => new Response(null, { status: 204 }), { routes: { [MFA_SETTINGS]: settings, [MFA_REPLACE]: replace } });
    await mountAccountPage();
    settings.mockClear();
    await submitMfa('one-time-code', '012345', 'Tạo bộ mã khôi phục mới');
    expect(replace).toHaveBeenCalledTimes(1);
    expect(settings).toHaveBeenCalledTimes(status === 500 ? 1 : 0);
    expect(container.textContent).toContain(`Còn ${status === 500 ? 10 : 2} mã khôi phục`);
    expect(buttonNamed('Tạo bộ mã khôi phục mới').disabled).toBe(status === 503);
  });

  it('uses the server clock for setup and clears the QR and key if an in-flight confirmation fails after expiry', async () => {
    const serverTime = 'Wed, 01 Jan 2025 10:00:00 GMT';
    let resolveConfirm!: (response: Response) => void;
    const confirm = vi.fn(() => new Promise<Response>((resolve) => { resolveConfirm = resolve; }));
    let monotonic = 100;
    vi.spyOn(performance, 'now').mockImplementation(() => monotonic);
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETUP]: () => enrollment('2025-01-01T10:00:03Z', { Date: serverTime }),
      [MFA_CONFIRM]: confirm,
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    expect(container.textContent).toContain('TESTKEY23456');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    expect(confirm).toHaveBeenCalledTimes(1);
    monotonic += 3_001;
    await act(async () => resolveConfirm(json(401, { code: 'INVALID_MFA_CODE' })));
    expect(container.textContent).toContain('Thiết lập đã hết hạn');
    expect(container.textContent).not.toContain('TESTKEY23456');
    expect(container.querySelector('svg[role="img"] title')).toBeNull();
  });

  it.each(['enrollment/confirm', 'recovery-codes/replace'])('keeps fresh input available after a rejected %s code', async (action) => {
    const replacing = action.endsWith('/replace');
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETUP]: () => enrollment(),
      [MFA_SETTINGS]: () => json(200, { enabled: replacing, unusedRecoveryCodes: 2 }),
      [`POST /api/v1/auth/me/mfa/${action}`]: () => json(401, { code: 'INVALID_MFA_CODE' }),
    } });
    await mountAccountPage();
    if (!replacing) await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', replacing ? 'Tạo bộ mã khôi phục mới' : 'Bật xác minh hai bước');
    expect(container.textContent).toContain('Mã không đúng hoặc đã được sử dụng');
    expect(container.querySelector<HTMLInputElement>('input[autocomplete="one-time-code"]')?.value).toBe('');
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith(action))).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/refresh'))).toHaveLength(0);
  });

  it.each([401, 503])('handles a %i session revoke without replay or lost-response reconciliation', async (status) => {
    const now = '2026-01-01T10:00:00Z';
    const list = vi.fn(() => json(200, { sessions: [{ sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: true }], nextCursor: null }));
    const revoke = vi.fn(() => json(status, { code: status === 401 ? 'AUTHENTICATION_REQUIRED' : 'DATABASE_BUSY' }));
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': list,
      'DELETE /api/v1/auth/me/sessions/self': revoke,
      'POST /api/v1/auth/refresh': () => json(200, { accessToken: 'updated', refreshToken: 'updated-refresh', user }),
    } });
    await mountAccountPage();
    list.mockClear();
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Chrome"]')?.click());
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    expect(revoke).toHaveBeenCalledTimes(1);
    expect(list).not.toHaveBeenCalled();
    expect(window.location.pathname).toBe('/account');
    expect(container.textContent).toMatch(status === 401 ? /phiên đăng nhập đã được làm mới/i : /máy chủ đang bận/i);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/refresh'))).toHaveLength(status === 401 ? 1 : 0);
  });

  it('signs out an inactive account without refreshing or replaying the security mutation', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      [MFA_SETUP]: () => enrollment(),
      [MFA_CONFIRM]: () => json(401, { code: 'SESSION_INACTIVE' }),
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).toContain('Phiên đăng nhập đã hết hạn');
    expect(container.textContent).not.toContain('TESTKEY23456');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/enrollment/confirm'))).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/refresh'))).toHaveLength(0);
  });
  it('loads another session page and reconciles a remote revocation after confirmation', async () => {
    const now = '2026-01-01T10:00:00Z';
    const current = { sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: true };
    const remote = { ...current, sessionId: 'remote', deviceLabel: 'Firefox', current: false };
    let revoked = false;
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': () => json(200, { sessions: [current], nextCursor: revoked ? null : 'page+2' }),
      'GET /api/v1/auth/me/sessions?cursor=page%2B2': () => json(200, { sessions: [current, remote], nextCursor: null }),
      'DELETE /api/v1/auth/me/sessions/remote': () => { revoked = true; return new Response(null, { status: 204 }); },
    } });
    await mountAccountPage();
    const remoteCalls = () => fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/sessions/remote'));
    expect(container.textContent).toContain('Chrome');
    expect(container.textContent).not.toContain('Firefox');
    await act(async () => buttonNamed('Xem thêm').click());
    expect(container.textContent).toContain('Firefox');
    expect(container.querySelectorAll('button[aria-label="Thu hồi phiên trên Chrome"]')).toHaveLength(1);
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Firefox"]')?.click());
    expect(remoteCalls()).toHaveLength(0);
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    expect(remoteCalls()).toHaveLength(1);
    expect(container.textContent).not.toContain('Firefox');
    expect(window.location.pathname).toBe('/account');
  });

  it.each([false, true])('only signs out after self revocation commits (busy=%s)', async (databaseBusy) => {
    const now = '2026-01-01T10:00:00Z';
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': () => json(200, {
        sessions: [{ sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: true }],
        nextCursor: null,
      }),
      'DELETE /api/v1/auth/me/sessions/self': () => databaseBusy
        ? json(503, { code: 'DATABASE_BUSY' }, { 'Retry-After': '3' })
        : new Response(null, { status: 204 }),
    } });
    await mountAccountPage();
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Chrome"]')?.click());
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    expect(fetchMock.mock.calls.filter(([url]) => String(url) === '/api/v1/auth/refresh')).toHaveLength(0);
    if (databaseBusy) {
      expect(window.location.pathname).toBe('/account');
      expect(container.textContent).toContain('Máy chủ đang bận');
      expect(container.textContent).toContain('Chrome');
    } else {
      expect(window.location.pathname).toBe('/login');
      expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    }
  });

  it('detects self revocation after upgrading a legacy caller that had no current-session marker', async () => {
    const now = '2026-01-01T10:00:00Z';
    const upgraded = `header.${btoa(JSON.stringify({ sid: 'self' }))}.sig`;
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': () => json(200, {
        sessions: [{ sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: null }],
        nextCursor: null,
      }),
      'POST /api/v1/auth/refresh': () => json(200, { accessToken: upgraded, refreshToken: 'upgraded', user }),
      'DELETE /api/v1/auth/me/sessions/self': (init) =>
        new Headers(init?.headers).get('Authorization') === `Bearer ${upgraded}`
          ? new Response(null, { status: 204 })
          : json(409, { code: 'SESSION_REFRESH_REQUIRED' }),
    } });
    await mountAccountPage();
    expect(container.textContent).not.toContain('Phiên hiện tại');
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Chrome"]')?.click());
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/sessions/self'))).toHaveLength(2);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/refresh'))).toHaveLength(1);
    expect(window.location.pathname).toBe('/login');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it.each(['lost response', '500 INTERNAL_ERROR'] as const)('refetches after %s on self-revoke without resubmitting it', async (failure) => {
    const now = '2026-01-01T10:00:00Z';
    let active = true;
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': () => json(200, {
        sessions: active ? [{ sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: true }] : [],
        nextCursor: null,
      }),
      'DELETE /api/v1/auth/me/sessions/self': () => {
        active = false;
        if (failure === '500 INTERNAL_ERROR') return json(500, { code: 'INTERNAL_ERROR' });
        throw new TypeError('response lost');
      },
    } });
    await mountAccountPage();
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Chrome"]')?.click());
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/sessions/self'))).toHaveLength(1);
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/refresh'))).toHaveLength(0);
    expect(window.location.pathname).toBe('/login');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('reconciles a self-revocation interrupted by pagehide without replaying it', async () => {
    const now = '2026-01-01T10:00:00Z';
    let active = true;
    let resolveRevoke!: (response: Response) => void;
    const revoke = vi.fn<(init?: RequestInit) => Promise<Response>>(() => new Promise((resolve) => { resolveRevoke = resolve; }));
    const list = vi.fn(() => json(200, {
      sessions: active ? [{ sessionId: 'self', startedAt: now, lastIssuedAt: now, deviceLabel: 'Chrome', current: true }] : [],
      nextCursor: null,
    }));
    stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/sessions': list,
      'DELETE /api/v1/auth/me/sessions/self': revoke,
    } });
    await mountAccountPage();
    list.mockClear();
    await act(async () => container.querySelector<HTMLButtonElement>('button[aria-label="Thu hồi phiên trên Chrome"]')?.click());
    await act(async () => buttonNamed('Xác nhận thu hồi').click());
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true })));
    expect(revoke.mock.calls[0]?.[0]?.signal?.aborted).toBe(true);
    expect(list).not.toHaveBeenCalled();
    active = false;
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    await act(async () => resolveRevoke(new Response(null, { status: 204 })));
    expect(list).toHaveBeenCalledTimes(1);
    expect(revoke).toHaveBeenCalledTimes(1);
    expect(window.location.pathname).toBe('/login');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('starts GitHub enrollment using the callback cookie rather than a password', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      methods: GITHUB_ONLY_METHODS,
      routes: {
        'POST /api/v1/auth/me/mfa/enrollment': () => json(200, {
          enrollmentId: 'github-setup', expiresAt: new Date(Date.now() + 600_000).toISOString(),
          manualKey: 'GITHUBTESTKEY', provisioningUri: 'otpauth://totp/DevFlow:test?secret=GITHUBTESTKEY',
        }),
      },
    });
    await mountAccountPage('/account?mfa=github');
    expect(window.location.search).toBe('');
    await act(async () => buttonNamed('Tiếp tục thiết lập sau khi xác nhận GitHub').click());
    expect(container.textContent).toContain('GITHUBTESTKEY');
    const call = fetchMock.mock.calls.find(([url]) => String(url).endsWith('/mfa/enrollment'));
    expect(JSON.parse(String(call?.[1]?.body))).toEqual({});
  });

  it('renders local enrollment setup and shows a recovery batch only until acknowledgment', async () => {
    const batch = ['TEST-RECOVERY-1', 'TEST-RECOVERY-2'];
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/mfa': () => json(200, { enabled: false, unusedRecoveryCodes: 0 }),
      'POST /api/v1/auth/me/mfa/enrollment': () => json(200, {
        enrollmentId: 'test-setup', expiresAt: new Date(Date.now() + 600_000).toISOString(),
        manualKey: 'TESTKEY23456', provisioningUri: 'otpauth://totp/DevFlow:test?secret=TESTKEY23456',
      }),
      'POST /api/v1/auth/me/mfa/enrollment/confirm': () => json(200, { recoveryCodes: batch }),
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    expect(container.textContent).toContain('TESTKEY23456');
    expect(container.querySelector('svg[role="img"] title')?.textContent).toBe('Mã QR thiết lập ứng dụng xác thực');
    expect(JSON.stringify(sessionStorage)).not.toContain('TESTKEY23456');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    expect(container.textContent).toContain(batch[0]);
    expect(container.textContent).not.toContain('TESTKEY23456');
    expect(JSON.stringify(sessionStorage)).not.toContain(batch[0]);
    await act(async () => buttonNamed('Tôi đã lưu mã').click());
    expect(container.textContent).not.toContain(batch[0]);
    expect(window.location.pathname).toBe('/login');
    expect(fetchMock.mock.calls.filter(([url]) => String(url) === '/api/v1/auth/refresh')).toHaveLength(0);
  });

  it.each(['lost response', '500 INTERNAL_ERROR'] as const)('reconciles %s on confirmation before replacing unseen codes after sign-in', async (failure) => {
    let enabled = false;
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { routes: {
      'GET /api/v1/auth/me/mfa': () => json(200, { enabled, unusedRecoveryCodes: enabled ? 10 : 0 }),
      'POST /api/v1/auth/me/mfa/enrollment': () => json(200, {
        enrollmentId: 'test-setup', expiresAt: new Date(Date.now() + 600_000).toISOString(),
        manualKey: 'TESTKEY23456', provisioningUri: 'otpauth://totp/DevFlow:test?secret=TESTKEY23456',
      }),
      'POST /api/v1/auth/me/mfa/enrollment/confirm': () => {
        enabled = true;
        if (failure === '500 INTERNAL_ERROR') return json(500, { code: 'INTERNAL_ERROR' });
        throw new TypeError('response lost');
      },
      'POST /api/v1/auth/me/mfa/recovery-codes/replace': () => json(200, { recoveryCodes: ['NEW-RECOVERY-CODE'] }),
    } });
    await mountAccountPage();
    await submitMfa('current-password', PASSWORD, 'Thiết lập xác minh hai bước');
    await submitMfa('one-time-code', '012345', 'Bật xác minh hai bước');
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).toContain('tạo bộ mã khôi phục mới');
    expect(fetchMock.mock.calls.filter(([url]) => String(url).endsWith('/enrollment/confirm'))).toHaveLength(1);
    await act(async () => root?.unmount());
    container.remove();
    await mountAccountPage();
    await submitMfa('one-time-code', '234567', 'Tạo bộ mã khôi phục mới');
    expect(container.textContent).toContain('NEW-RECOVERY-CODE');
    await act(async () => buttonNamed('Tôi đã lưu mã').click());
    expect(container.textContent).not.toContain('NEW-RECOVERY-CODE');
    expect(window.location.pathname).toBe('/account');
  });

  it('shows the profile and asks for the password before sending anything', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage();

    expect(container.textContent).toContain(user.fullName);
    expect(container.textContent).toContain(user.email);
    await openDialog();
    expect(dialog()?.hasAttribute('open')).toBe(true);
    expect(dialog()?.textContent).toContain('Không thể hoàn tác');
    expect(document.activeElement).toBe(passwordInput());

    await submitPassword('');
    expect(dialog()?.textContent).toContain('Vui lòng nhập mật khẩu hiện tại.');
    expect(deleteCalls(fetchMock)).toHaveLength(0);
  });

  it('keeps the account and the session when the password is wrong', async () => {
    stubServer(() => json(403, { status: 403, code: 'REAUTHENTICATION_FAILED', detail: 'The password is incorrect.' }));
    await mountAccountPage();
    await openDialog();

    await submitPassword('wrong password');
    expect(dialog()?.textContent).toContain('Mật khẩu không đúng.');
    expect(passwordInput()?.getAttribute('aria-invalid')).toBe('true');
    expect(window.location.pathname).toBe('/account');
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('names the workspaces whose ownership has to be handed over first', async () => {
    stubServer(() => json(409, {
      status: 409,
      code: 'WORKSPACE_OWNERSHIP_TRANSFER_REQUIRED',
      workspaces: [{ id: 'w1', name: 'Team A', otherMembers: 3 }, { id: 'w2', name: 'Side project', otherMembers: 1 }],
    }));
    await mountAccountPage();
    await openDialog();

    await submitPassword(PASSWORD);
    const text = dialog()?.textContent ?? '';
    expect(text).toContain('chuyển quyền owner');
    expect(text).toContain('Team A');
    expect(text).toContain('3 thành viên khác');
    expect(text).toContain('Side project');
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('deletes the account with the re-entered password, signs out and lands on the login page', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage();
    await openDialog();

    await submitPassword(PASSWORD);
    const [call] = deleteCalls(fetchMock);
    expect(call).toBeDefined();
    const init = call[1] as RequestInit;
    expect(JSON.parse(String(init.body))).toEqual({ password: PASSWORD });
    expect(new Headers(init.headers).get('Authorization')).toBe('Bearer access-token');

    expect(window.location.pathname).toBe('/login');
    // A deliberate exit: no return-to back into the deleted account.
    expect(window.location.search).toBe('');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(container.textContent).toContain('Tài khoản của bạn đã được xoá vĩnh viễn.');
    expect(container.textContent).not.toContain('Phiên đăng nhập đã hết hạn');
  });

  it('waits out the rate limit before another attempt', async () => {
    stubServer(() => json(429, { status: 429, detail: 'Too many requests' }, { 'Retry-After': '30' }));
    await mountAccountPage();
    await openDialog();

    await submitPassword(PASSWORD);
    expect(submitButton()?.disabled).toBe(true);
    expect(submitButton()?.textContent).toContain('Thử lại sau 30 giây');
  });

  it('keeps the session and explains when the outcome is unknown', async () => {
    stubServer(() => { throw new TypeError('Failed to fetch'); });
    await mountAccountPage();
    await openDialog();

    await submitPassword(PASSWORD);
    expect(dialog()?.textContent).toContain('Chưa rõ tài khoản đã bị xoá hay chưa');
    expect(window.location.pathname).toBe('/account');
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('closes without sending anything and clears the typed password', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage();
    await openDialog();
    await act(async () => {
      const input = passwordInput();
      if (!input) throw new Error('No password field');
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, PASSWORD);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });

    await act(async () => buttonNamed('Huỷ').click());
    expect(dialog()).toBeNull();
    await openDialog();
    expect(passwordInput()?.value).toBe('');
    expect(deleteCalls(fetchMock)).toHaveLength(0);
  });
});

const AUTHORIZATION_URL = 'https://github.com/login/oauth/authorize?state=s';
const callsTo = (fetchMock: ReturnType<typeof stubServer>, method: string, path: string) =>
  fetchMock.mock.calls.filter(([input, init]) => String(input) === path && (init?.method ?? 'GET').toUpperCase() === method);
const optionalButton = (label: string) => Array.from(container.querySelectorAll('button')).find((element) => element.textContent?.includes(label)) ?? null;
const LINKED_WITH_PASSWORD = { hasPassword: true, github: { login: 'an-dev', linkedAt: '2026-01-01T00:00:00Z' } };

describe('AccountPage connected accounts', () => {
  it('offers to link GitHub and leaves for the authorization URL', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      routes: { 'POST /api/v1/auth/oauth/github/link': () => json(200, { authorizationUrl: AUTHORIZATION_URL }) },
    });
    await mountAccountPage();
    expect(container.textContent).toContain('Chưa liên kết');

    await act(async () => buttonNamed('Liên kết GitHub').click());
    await settle();
    expect(callsTo(fetchMock, 'POST', '/api/v1/auth/oauth/github/link')).toHaveLength(1);
    expect(redirect).toHaveBeenCalledExactlyOnceWith(AUTHORIZATION_URL);
  });

  it('keeps the link button busy while the browser leaves for GitHub', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      routes: { 'POST /api/v1/auth/oauth/github/link': () => json(200, { authorizationUrl: AUTHORIZATION_URL }) },
    });
    await mountAccountPage();
    await act(async () => buttonNamed('Liên kết GitHub').click());
    await settle();
    expect((buttonNamed('Liên kết GitHub') as HTMLButtonElement).disabled).toBe(true);
    await act(async () => buttonNamed('Liên kết GitHub').click());
    await settle();
    expect(callsTo(fetchMock, 'POST', '/api/v1/auth/oauth/github/link')).toHaveLength(1);
  });

  it('offers no GitHub linking when GitHub sign-in is disabled', async () => {
    stubServer(() => new Response(null, { status: 204 }), { githubEnabled: false });
    await mountAccountPage();
    expect(optionalButton('Liên kết GitHub')).toBeNull();
    expect(container.textContent).not.toContain('Tài khoản liên kết');
  });

  it('still shows and allows removing an existing link when GitHub sign-in is disabled', async () => {
    stubServer(() => new Response(null, { status: 204 }), { methods: LINKED_WITH_PASSWORD, githubEnabled: false });
    await mountAccountPage();
    expect(container.textContent).toContain('@an-dev');
    expect((buttonNamed('Huỷ liên kết') as HTMLButtonElement).disabled).toBe(false);
  });

  it('shows why linking failed', async () => {
    stubServer(() => new Response(null, { status: 204 }), {
      routes: { 'POST /api/v1/auth/oauth/github/link': () => json(409, { status: 409, code: 'GITHUB_ALREADY_LINKED' }) },
    });
    await mountAccountPage();
    await act(async () => buttonNamed('Liên kết GitHub').click());
    await settle();
    expect(container.textContent).toContain('đã liên kết với GitHub');
    expect(redirect).not.toHaveBeenCalled();
  });

  it('asks for confirmation before unlinking, then signs out and says so on the login page', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      methods: LINKED_WITH_PASSWORD,
      routes: { 'DELETE /api/v1/auth/identities/github': () => new Response(null, { status: 204 }) },
    });
    await mountAccountPage();
    expect(container.textContent).toContain('@an-dev');

    await act(async () => buttonNamed('Huỷ liên kết').click());
    expect(callsTo(fetchMock, 'DELETE', '/api/v1/auth/identities/github')).toHaveLength(0);
    expect(container.textContent).toContain('Huỷ liên kết GitHub?');

    await act(async () => buttonNamed('Xác nhận huỷ liên kết').click());
    await settle();
    expect(callsTo(fetchMock, 'DELETE', '/api/v1/auth/identities/github')).toHaveLength(1);
    // The server revoked every token: this tab drops its session and the login page explains.
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).toContain('Đã huỷ liên kết GitHub');
  });

  it('lets the user keep the link after opening the confirmation', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { methods: LINKED_WITH_PASSWORD });
    await mountAccountPage();
    await act(async () => buttonNamed('Huỷ liên kết').click());
    await act(async () => buttonNamed('Giữ liên kết').click());
    expect(container.textContent).not.toContain('Huỷ liên kết GitHub?');
    expect(callsTo(fetchMock, 'DELETE', '/api/v1/auth/identities/github')).toHaveLength(0);
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('disables unlinking and explains why when there is no password', async () => {
    stubServer(() => new Response(null, { status: 204 }), { methods: GITHUB_ONLY_METHODS });
    await mountAccountPage();
    const button = buttonNamed('Huỷ liên kết') as HTMLButtonElement;
    expect(button.disabled).toBe(true);
    expect(container.textContent).toContain('GitHub là cách đăng nhập duy nhất của bạn');
  });

  it('keeps the session and shows the message when the server refuses the unlink', async () => {
    stubServer(() => new Response(null, { status: 204 }), {
      methods: { hasPassword: true, github: { login: null, linkedAt: '2026-01-01T00:00:00Z' } },
      routes: { 'DELETE /api/v1/auth/identities/github': () => json(409, { status: 409, code: 'LAST_SIGN_IN_METHOD' }) },
    });
    await mountAccountPage();
    await act(async () => buttonNamed('Huỷ liên kết').click());
    await act(async () => buttonNamed('Xác nhận huỷ liên kết').click());
    await settle();
    expect(container.textContent).toContain('cách đăng nhập duy nhất');
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
    expect(window.location.pathname).toBe('/account');
  });

  it('confirms a successful link from ?linked=github and drops it from the URL', async () => {
    stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage('/account?linked=github');
    expect(container.textContent).toContain('Đã liên kết tài khoản GitHub.');
    expect(window.location.search).toBe('');
  });

  it('maps ?error= codes to messages and ignores unknown ones', async () => {
    stubServer(() => new Response(null, { status: 204 }));
    await mountAccountPage('/account?error=GITHUB_IDENTITY_IN_USE');
    expect(container.textContent).toContain('đã được liên kết với một tài khoản DevFlow khác');
    expect(window.location.search).toBe('');

    await act(async () => root?.unmount());
    container.remove();
    await mountAccountPage('/account?error=WHATEVER_CODE');
    expect(container.textContent).toContain('Đã có lỗi xảy ra. Vui lòng thử lại.');
    expect(container.textContent).not.toContain('WHATEVER_CODE');
  });
});

describe('AccountPage personal access tokens', () => {
  it('shows a new raw token once, supports copy feedback, and dismisses it', async () => {
    const rawToken = 'dfp_123456789012abcdefghijklmnopqrstuvwx';
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      routes: {
        'POST /api/v1/auth/tokens': () => json(201, {
          id: 'pat-1',
          name: 'Cursor',
          tokenPrefix: rawToken.substring(0, 16),
          expiresAt: null,
          lastUsedAt: null,
          createdAt: '2026-12-12T00:00:00Z',
          expired: false,
          token: rawToken,
        }, { 'Cache-Control': 'no-store' }),
      },
    });
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: vi.fn().mockResolvedValue(undefined) },
    });
    await mountAccountPage();

    await act(async () => {
      const input = container.querySelector<HTMLInputElement>('input[placeholder="Tên token"]');
      if (!input) throw new Error('PAT name input missing');
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, 'Cursor');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => buttonNamed('Tạo token').click());
    await settle();

    expect(container.textContent).toContain(rawToken);
    expect(container.textContent).toContain('lần duy nhất');
    await act(async () => buttonNamed('Sao chép token').click());
    await settle();
    expect(container.textContent).toContain('Đã sao chép.');

    await act(async () => buttonNamed('Đóng').click());
    expect(container.textContent).not.toContain(rawToken);
    expect(callsTo(fetchMock, 'POST', '/api/v1/auth/tokens')).toHaveLength(1);
  });

  it('cancels PAT revocation without sending a delete', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      routes: {
        'GET /api/v1/auth/tokens': () => json(200, [{
          id: 'pat-1',
          name: 'Claude',
          tokenPrefix: 'dfp_123456789012',
          expiresAt: null,
          lastUsedAt: null,
          createdAt: '2026-12-12T00:00:00Z',
          expired: false,
        }]),
      },
    });
    await mountAccountPage();
    await settle();

    await act(async () => buttonNamed('Thu hồi').click());
    expect(dialog()?.textContent).toContain('Claude sẽ mất quyền truy cập MCP');
    await act(async () => dialog()?.querySelector<HTMLButtonElement>('button')?.click());
    expect(callsTo(fetchMock, 'DELETE', '/api/v1/auth/tokens/pat-1')).toHaveLength(0);
  });
});

describe('AccountPage deletion without a password', () => {
  it('offers "Confirm with GitHub" instead of a password field and starts the re-auth', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), {
      methods: GITHUB_ONLY_METHODS,
      routes: { 'POST /api/v1/auth/oauth/github/reauth': () => json(200, { authorizationUrl: AUTHORIZATION_URL }) },
    });
    await mountAccountPage();
    await openDialog();

    expect(passwordInput()).toBeNull();
    expect(submitButton()).toBeNull();
    await act(async () => buttonNamed('Confirm with GitHub').click());
    await settle();
    expect(callsTo(fetchMock, 'POST', '/api/v1/auth/oauth/github/reauth')).toHaveLength(1);
    expect(redirect).toHaveBeenCalledExactlyOnceWith(AUTHORIZATION_URL);
    expect(deleteCalls(fetchMock)).toHaveLength(0);
  });

  it('shows the error when the re-auth cannot start', async () => {
    stubServer(() => new Response(null, { status: 204 }), {
      methods: GITHUB_ONLY_METHODS,
      routes: { 'POST /api/v1/auth/oauth/github/reauth': () => json(404, { status: 404, code: 'GITHUB_NOT_LINKED' }) },
    });
    await mountAccountPage();
    await openDialog();
    await act(async () => buttonNamed('Confirm with GitHub').click());
    await settle();
    expect(dialog()?.textContent).toContain('chưa liên kết với GitHub');
    expect(redirect).not.toHaveBeenCalled();
  });

  it('asks for the password when the account gained one before the GitHub re-auth started', async () => {
    stubServer(() => new Response(null, { status: 204 }), {
      methods: GITHUB_ONLY_METHODS,
      routes: { 'POST /api/v1/auth/oauth/github/reauth': () => json(409, { status: 409, code: 'PASSWORD_REAUTH_REQUIRED' }) },
    });
    await mountAccountPage();
    await openDialog();
    await act(async () => buttonNamed('Confirm with GitHub').click());
    await settle();
    expect(dialog()?.textContent).toContain('Tài khoản của bạn đã có mật khẩu');
    expect(redirect).not.toHaveBeenCalled();
  });

  it('keeps the password flow for a user who has a password', async () => {
    stubServer(() => new Response(null, { status: 204 }), { methods: LINKED_WITH_PASSWORD });
    await mountAccountPage();
    await openDialog();
    expect(passwordInput()).not.toBeNull();
    expect(optionalButton('Confirm with GitHub')).toBeNull();
  });

  it('reopens the dialog confirmed after GitHub returns, clears the fragment and deletes with the token once', async () => {
    const fetchMock = stubServer(() => new Response(null, { status: 204 }), { methods: GITHUB_ONLY_METHODS });
    await mountAccountPage('/account#reauth=reauth-token-1');

    expect(window.location.hash).toBe('');
    expect(dialog()?.hasAttribute('open')).toBe(true);
    expect(dialog()?.textContent).toContain('Đã xác nhận bằng GitHub');
    expect(passwordInput()).toBeNull();
    // Nothing is deleted until the user presses the button.
    expect(deleteCalls(fetchMock)).toHaveLength(0);

    await act(async () => submitButton()?.click());
    await settle();
    const calls = deleteCalls(fetchMock);
    expect(calls).toHaveLength(1);
    expect(JSON.parse(String((calls[0][1] as RequestInit).body))).toEqual({ reauthToken: 'reauth-token-1' });
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(window.location.pathname).toBe('/login');
    expect(container.textContent).toContain('Tài khoản của bạn đã được xoá vĩnh viễn.');
  });

  it('drops a rejected token and asks for a new GitHub confirmation', async () => {
    const fetchMock = stubServer(
      () => json(403, { status: 403, code: 'REAUTHENTICATION_FAILED' }),
      { methods: GITHUB_ONLY_METHODS },
    );
    await mountAccountPage('/account#reauth=expired-token');
    await act(async () => submitButton()?.click());
    await settle();

    expect(dialog()?.textContent).toContain('không thành công hoặc đã hết hạn');
    expect(optionalButton('Confirm with GitHub')).not.toBeNull();
    expect(submitButton()).toBeNull();
    expect(deleteCalls(fetchMock)).toHaveLength(1);
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('does not open the dialog for an empty fragment value', async () => {
    stubServer(() => new Response(null, { status: 204 }), { methods: GITHUB_ONLY_METHODS });
    await mountAccountPage('/account#reauth=');
    expect(dialog()).toBeNull();
    expect(window.location.hash).toBe('');
  });
});
