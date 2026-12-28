// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import App from '../App';
import { messagesEn } from '../i18n/messages.en';
import { messagesVi } from '../i18n/messages.vi';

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

const LOGIN = '/api/v1/auth/login';
const VERIFY = '/api/v1/auth/mfa/challenge/verify';
const STORAGE_KEY = 'devflow.session.v1';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };
const session = { accessToken: 'test-access', refreshToken: 'test-refresh', tokenType: 'Bearer', expiresIn: 900, user };

let root: Root | undefined;
let container: HTMLDivElement;

function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json', ...headers } });
}

function challenge(expiresAt = new Date(Date.now() + 60_000).toISOString(), headers?: Record<string, string>) {
  return json(202, { code: 'MFA_REQUIRED', challenge: 'test-primary-proof', expiresAt }, headers);
}

function stubServer(routes: Record<string, (init?: RequestInit) => Response | Promise<Response>>) {
  const fetchMock = vi.fn<typeof fetch>(async (input, init) => {
    const path = String(input);
    if (routes[path]) return routes[path](init);
    if (path === '/api/v1/auth/providers') return json(200, { github: { enabled: false } });
    // Destination pages can load after the redirect. They do not participate in sign-in.
    return json(404, {});
  });
  vi.stubGlobal('fetch', fetchMock);
  return (path: string) => fetchMock.mock.calls.filter(([input]) => String(input) === path);
}

async function mount(url = '/login') {
  window.history.replaceState(null, '', url);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  await act(async () => root?.render(<StrictMode><BrowserRouter><App /></BrowserRouter></StrictMode>));
}

function field(selector: string) {
  const input = container.querySelector<HTMLInputElement>(selector);
  if (!input) throw new Error(`Missing field ${selector}`);
  return input;
}

function fill(input: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
}

async function submit(input: HTMLInputElement) {
  await act(async () => input.form?.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
}

async function login() {
  const email = field('[autocomplete="username"]');
  await act(async () => {
    fill(email, user.email);
    fill(field('[autocomplete="current-password"]'), 'Password123');
  });
  await submit(email);
}

function button(text: string) {
  const match = Array.from(container.querySelectorAll('button')).find((element) => element.textContent?.trim() === text);
  if (!match) throw new Error(`Missing button ${text}`);
  return match;
}

beforeEach(() => {
  vi.stubEnv('VITE_TURNSTILE_SITE_KEY', '');
  vi.stubEnv('VITE_TURNSTILE_REQUIRED', 'false');
});

afterEach(async () => {
  await act(async () => root?.unmount());
  root = undefined;
  container?.remove();
  sessionStorage.clear();
  delete window.turnstile;
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  vi.unstubAllEnvs();
});

describe('LoginPage', () => {
  it.each([
    [200, '/my-tasks?view=open#private', '/my-tasks?view=open'],
    [200, '//untrusted.example', '/workspaces'],
    [202, '/my-tasks?view=open#private', '/my-tasks?view=open'],
    [202, '//untrusted.example', '/workspaces'],
  ])('handles a %i password response with returnTo=%s', async (status, returnTo, destination) => {
    const calls = stubServer({ [LOGIN]: () => status === 202 ? challenge() : json(200, session), [VERIFY]: () => json(200, session) });
    await mount(`/login?returnTo=${encodeURIComponent(returnTo)}`);
    await login();
    if (status === 202) {
      expect(window.location.pathname).toBe('/login');
      expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
      expect(container.querySelector('input[autocomplete="current-password"]')).toBeNull();
      const input = field('[autocomplete="one-time-code"]');
      await act(async () => fill(input, '012345'));
      await submit(input);
      expect(JSON.parse(String(calls(VERIFY)[0]?.[1]?.body))).toEqual({ challenge: 'test-primary-proof', factor: 'TOTP', code: '012345' });
    }
    expect(window.location.pathname + window.location.search + window.location.hash).toBe(destination);
    expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY) ?? '{}')).toMatchObject({ accessToken: 'test-access' });
    expect(calls(LOGIN)).toHaveLength(1);
    expect(calls(VERIFY)).toHaveLength(status === 202 ? 1 : 0);
  });

  it('aborts verification on cancellation and ignores a response that arrives afterward', async () => {
    let resolveVerification!: (response: Response) => void;
    const calls = stubServer({
      [LOGIN]: () => challenge(),
      [VERIFY]: () => new Promise<Response>((resolve) => { resolveVerification = resolve; }),
    });
    await mount();
    await login();
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    await act(async () => button('Quay lại đăng nhập').click());
    expect(calls(VERIFY)[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => resolveVerification(json(200, session)));
    expect(window.location.pathname).toBe('/login');
    expect(field('[autocomplete="current-password"]').value).toBe('');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('drops the typed password and ignores a challenge that arrives after pagehide', async () => {
    let resolveLogin!: (response: Response) => void;
    const calls = stubServer({ [LOGIN]: () => new Promise<Response>((resolve) => { resolveLogin = resolve; }) });
    await mount();
    await login();
    const password = field('[autocomplete="current-password"]');
    await act(async () => {
      window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
      expect(password.value).toBe('');
    });
    expect(calls(LOGIN)[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    await act(async () => resolveLogin(challenge()));
    expect(field('[autocomplete="current-password"]').value).toBe('');
    expect(container.querySelector('[autocomplete="one-time-code"]')).toBeNull();
    expect(button('Đăng nhập').disabled).toBe(false);
    expect(calls(LOGIN)).toHaveLength(1);
  });

  it.each(['typed recovery code', 'pending verification'])('discards the challenge on pagehide with a %s', async (phase) => {
    let resolveVerification!: (response: Response) => void;
    const calls = stubServer({
      [LOGIN]: () => challenge(),
      [VERIFY]: () => new Promise<Response>((resolve) => { resolveVerification = resolve; }),
    });
    await mount();
    await login();
    await act(async () => button('Dùng mã khôi phục').click());
    const input = field('form input');
    await act(async () => fill(input, 'ABCD-EFGH-JKLM'));
    if (phase === 'pending verification') await submit(input);
    await act(async () => {
      window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
      expect(container.querySelector('form input')).not.toBe(input);
    });
    if (phase === 'pending verification') expect(calls(VERIFY)[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    if (phase === 'pending verification') await act(async () => resolveVerification(json(200, session)));
    expect(window.location.pathname).toBe('/login');
    expect(field('[autocomplete="current-password"]').value).toBe('');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(calls(LOGIN)).toHaveLength(1);
  });

  it.each([
    ['500 INTERNAL_ERROR', () => json(500, { code: 'INTERNAL_ERROR' })],
    ['unrecognized 401', () => json(401, { code: 'UNRECOGNIZED' })],
    ['DATABASE_BUSY with the wrong HTTP status', () => json(500, { code: 'DATABASE_BUSY' }, { 'Retry-After': '2' })],
  ] as const)('requires a new primary sign-in after %s during verification', async (_, response) => {
    const calls = stubServer({ [LOGIN]: () => challenge(), [VERIFY]: response });
    await mount();
    await login();
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(field('[autocomplete="current-password"]').value).toBe('');
    expect(container.textContent).toContain('Không xác định được kết quả xác minh');
    expect(calls(LOGIN)).toHaveLength(1);
    expect(calls(VERIFY)).toHaveLength(1);
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('lets a live challenge retry after an invalid TOTP without repeating primary login or refreshing', async () => {
    const verify = vi.fn().mockReturnValueOnce(json(401, { code: 'INVALID_MFA_CODE' })).mockImplementation(() => json(200, session));
    const calls = stubServer({ [LOGIN]: () => challenge(), [VERIFY]: verify });
    await mount();
    await login();
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(container.textContent).toContain('Mã không đúng hoặc đã được sử dụng');
    expect(input.value).toBe('');
    await act(async () => fill(input, '012346'));
    await submit(input);
    expect(calls(LOGIN)).toHaveLength(1);
    expect(calls(VERIFY)).toHaveLength(2);
    expect(calls('/api/v1/auth/refresh')).toHaveLength(0);
    expect(window.location.pathname).toBe('/workspaces');
  });

  it.each([429, 503])('honors Retry-After on a %i challenge response before allowing a manual retry', async (status) => {
    const verify = vi.fn().mockReturnValueOnce(json(status, { code: status === 429 ? 'RATE_LIMIT_EXCEEDED' : 'DATABASE_BUSY' }, { 'Retry-After': '2' }))
      .mockImplementation(() => json(200, session));
    const calls = stubServer({ [LOGIN]: () => challenge(), [VERIFY]: verify });
    await mount();
    await login();
    vi.useFakeTimers({ toFake: ['Date', 'setInterval', 'clearInterval'] });
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(button('Thử lại sau 2 giây').disabled).toBe(true);
    await act(async () => fill(input, '012346'));
    await submit(input);
    expect(calls(VERIFY)).toHaveLength(1);
    await act(async () => vi.advanceTimersByTimeAsync(2_000));
    await submit(input);
    expect(calls(VERIFY)).toHaveLength(2);
    expect(calls(LOGIN)).toHaveLength(1);
    expect(window.location.pathname).toBe('/workspaces');
  });

  it('uses the server date to keep a challenge usable when the browser clock is ahead', async () => {
    const calls = stubServer({
      [LOGIN]: () => challenge('2025-01-01T10:01:00Z', { Date: 'Wed, 01 Jan 2025 10:00:00 GMT' }),
      [VERIFY]: () => json(200, session),
    });
    await mount();
    await login();
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(calls(VERIFY)).toHaveLength(1);
    expect(window.location.pathname).toBe('/workspaces');
  });

  it('expires a challenge against server time even when the browser clock is behind', async () => {
    let monotonic = 100;
    vi.spyOn(performance, 'now').mockImplementation(() => monotonic);
    const calls = stubServer({
      [LOGIN]: () => challenge('2099-01-01T10:00:05Z', { Date: 'Thu, 01 Jan 2099 10:00:00 GMT' }),
      [VERIFY]: () => json(200, session),
    });
    await mount();
    await login();
    const input = field('[autocomplete="one-time-code"]');
    monotonic += 5_001;
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(calls(VERIFY)).toHaveLength(0);
    expect(container.textContent).toContain('Yêu cầu xác minh đã hết hạn');
  });

  it('requires Turnstile before primary login and forwards the proof with the password only', async () => {
    vi.stubEnv('VITE_TURNSTILE_SITE_KEY', 'test-site-key');
    vi.stubEnv('VITE_TURNSTILE_REQUIRED', 'true');
    let widget: Parameters<NonNullable<typeof window.turnstile>['render']>[1] | undefined;
    window.turnstile = {
      render: (_element, options) => { widget = options; return 'widget-1'; }, reset: vi.fn(), remove: vi.fn(),
    };
    const calls = stubServer({ [LOGIN]: () => challenge(), [VERIFY]: () => json(200, session) });
    await mount();
    await login();
    expect(calls(LOGIN)).toHaveLength(0);
    expect(widget?.action).toBe('login');
    await act(async () => widget?.callback('test-bot-proof'));
    await login();
    expect(JSON.parse(String(calls(LOGIN)[0]?.[1]?.body))).toMatchObject({ turnstileToken: 'test-bot-proof' });
    const input = field('[autocomplete="one-time-code"]');
    await act(async () => fill(input, '012345'));
    await submit(input);
    expect(String(calls(VERIFY)[0]?.[1]?.body)).not.toContain('test-bot-proof');
  });

  it('shows the same safe unavailable message for a callback or password failure', async () => {
    stubServer({ [LOGIN]: () => json(503, { code: 'MFA_UNAVAILABLE', detail: 'private error detail' }) });
    await mount('/login?error=MFA_UNAVAILABLE');
    expect(window.location.search).toBe('');
    expect(container.textContent).toContain('Dịch vụ xác minh hai bước đang tạm thời không khả dụng');
    await login();
    expect(container.textContent?.match(/Dịch vụ xác minh hai bước đang tạm thời không khả dụng/g)).toHaveLength(2);
    expect(container.textContent).not.toContain('private error detail');
  });

  it('translates the errors already on the page when the language changes', async () => {
    stubServer({ [LOGIN]: () => json(429, { code: 'RATE_LIMIT_EXCEEDED' }, { 'Retry-After': '42' }) });
    await mount('/login?error=MFA_UNAVAILABLE');
    await login();
    const alerts = () => Array.from(container.querySelectorAll('[role="alert"]')).map((element) => element.textContent);
    expect(alerts()).toEqual([messagesVi['authError.mfaUnavailable'], messagesVi['authError.rateRetry'].replace('{seconds}', '42')]);
    await act(async () => container.querySelector<HTMLButtonElement>('[data-testid="locale-btn-en"]')?.click());
    expect(alerts()).toEqual([messagesEn['authError.mfaUnavailable'], messagesEn['authError.rateRetry'].replace('{seconds}', '42')]);
  });
});
