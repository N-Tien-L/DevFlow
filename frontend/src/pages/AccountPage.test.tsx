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
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  redirect.mockReset();
  vi.unstubAllGlobals();
});

describe('AccountPage', () => {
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
