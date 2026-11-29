// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import App from '../App';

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

/** Answers the session check with the signed-in user and every DELETE /me with `onDelete`. */
function stubServer(onDelete: (init?: RequestInit) => Response | Promise<Response>) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
    const method = (init?.method ?? 'GET').toUpperCase();
    if (String(input) === '/api/v1/auth/me' && method === 'GET') {
      return new Response(JSON.stringify(user), { status: 200, headers: { 'Content-Type': 'application/json' } });
    }
    if (String(input) === '/api/v1/auth/me' && method === 'DELETE') return onDelete(init);
    throw new Error(`Unexpected request ${method} ${String(input)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const deleteCalls = (fetchMock: ReturnType<typeof stubServer>) =>
  fetchMock.mock.calls.filter(([input, init]) => String(input) === '/api/v1/auth/me' && init?.method === 'DELETE');

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mountAccountPage() {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'access-token', refreshToken: 'refresh-token', user }));
  window.history.replaceState(null, '', '/account');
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
