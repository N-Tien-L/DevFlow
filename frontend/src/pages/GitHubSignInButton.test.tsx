// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider } from '../auth/AuthProvider';
import LoginPage from './LoginPage';
import RegisterPage from './RegisterPage';

const redirect = vi.hoisted(() => vi.fn());
vi.mock('../auth/oauthUrl', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../auth/oauthUrl')>()),
  redirectToProvider: redirect,
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const RETURN_KEY = 'devflow.oauth.returnTo';
const GITHUB_URL = 'https://github.com/login/oauth/authorize?client_id=x&state=y';

let root: Root | null = null;
let container: HTMLDivElement;

function json(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

interface Server {
  providers?: () => Response;
  authorize?: () => Response;
}

function stubServer({ providers = () => json(200, { github: { enabled: true } }), authorize = () => json(200, { authorizationUrl: GITHUB_URL }) }: Server = {}) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
    const path = String(input);
    const method = (init?.method ?? 'GET').toUpperCase();
    if (path === '/api/v1/auth/providers' && method === 'GET') return providers();
    if (path === '/api/v1/auth/oauth/github/authorize' && method === 'POST') return authorize();
    throw new Error(`Unexpected request ${method} ${path}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mount(page: 'login' | 'register', url: string) {
  window.history.replaceState(null, '', url);
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(
    <StrictMode>
      <BrowserRouter>
        <AuthProvider>{page === 'login' ? <LoginPage /> : <RegisterPage />}</AuthProvider>
      </BrowserRouter>
    </StrictMode>,
  ));
  await settle();
}

const githubButton = () => Array.from(container.querySelectorAll('button')).find((button) => button.textContent?.includes('Continue with GitHub')) ?? null;

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  redirect.mockReset();
  vi.unstubAllGlobals();
});

describe.each([
  ['login', '/login'],
  ['register', '/register'],
] as const)('%s page GitHub button', (page, url) => {
  it('shows "Continue with GitHub" before the email form when the provider is enabled', async () => {
    stubServer();
    await mount(page, url);
    const button = githubButton();
    expect(button).not.toBeNull();
    const firstInput = container.querySelector('input');
    expect(button && firstInput && button.compareDocumentPosition(firstInput) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it('hides it when the provider is disabled', async () => {
    stubServer({ providers: () => json(200, { github: { enabled: false } }) });
    await mount(page, url);
    expect(githubButton()).toBeNull();
    expect(container.querySelector('form')).not.toBeNull();
  });

  it('hides it when the providers request fails', async () => {
    stubServer({ providers: () => json(500, { status: 500 }) });
    await mount(page, url);
    expect(githubButton()).toBeNull();
    expect(container.querySelector('form')).not.toBeNull();
  });

  it('shows the message for an ?error= code and drops it from the address bar', async () => {
    stubServer();
    await mount(page, `${url}?error=OAUTH_CANCELLED`);
    expect(container.textContent).toContain('Bạn đã huỷ đăng nhập GitHub');
    expect(window.location.search).toBe('');
  });

  it('shows a generic message for an unknown ?error= code', async () => {
    stubServer();
    await mount(page, `${url}?error=NOT_A_REAL_CODE`);
    expect(container.textContent).toContain('Đã có lỗi xảy ra. Vui lòng thử lại.');
    expect(container.textContent).not.toContain('NOT_A_REAL_CODE');
  });
});

describe('starting GitHub sign-in', () => {
  it('stores returnTo, posts to authorize and leaves for the authorization URL', async () => {
    const fetchMock = stubServer();
    await mount('login', '/login?returnTo=%2Fboards%2F7');
    await act(async () => githubButton()?.click());
    await settle();

    const authorize = fetchMock.mock.calls.find(([input]) => String(input) === '/api/v1/auth/oauth/github/authorize');
    expect(authorize?.[1]?.method).toBe('POST');
    expect(sessionStorage.getItem(RETURN_KEY)).toBe('/boards/7');
    expect(redirect).toHaveBeenCalledExactlyOnceWith(GITHUB_URL);
  });

  it('stores the default destination when no returnTo is given, and ignores an unsafe one', async () => {
    stubServer();
    await mount('login', '/login?returnTo=%2F%2Fevil.example');
    await act(async () => githubButton()?.click());
    await settle();
    expect(sessionStorage.getItem(RETURN_KEY)).toBe('/workspaces');
  });

  it('explains a failed start (rate limit) and does not leave', async () => {
    stubServer({ authorize: () => json(429, { status: 429, code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 20 }) });
    await mount('login', '/login');
    await act(async () => githubButton()?.click());
    await settle();
    expect(container.textContent).toContain('đợi 20 giây');
    expect(redirect).not.toHaveBeenCalled();
    expect(githubButton()?.disabled).toBe(false);
  });
});
