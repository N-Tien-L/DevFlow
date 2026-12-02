// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter, Route, Routes, useLocation } from 'react-router-dom';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider } from '../auth/AuthProvider';
import GitHubCallbackPage from './GitHubCallbackPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORAGE_KEY = 'devflow.session.v1';
const RETURN_KEY = 'devflow.oauth.returnTo';
const EXCHANGE = '/api/v1/auth/oauth/exchange';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };
const authResponse = { accessToken: 'access-1', refreshToken: 'refresh-1', tokenType: 'Bearer', expiresIn: 900, user };

let root: Root | null = null;
let container: HTMLDivElement;

const visited: string[] = [];

function Where() {
  const location = useLocation();
  visited.push(`${location.pathname}${location.search}`);
  return <p data-testid="where">{`${location.pathname}${location.search}`}</p>;
}

function json(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

function stubExchange(answer: () => Response | Promise<Response>) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
    if (String(input) === EXCHANGE) return answer();
    throw new Error(`Unexpected request ${String(input)}`);
  });
  vi.stubGlobal('fetch', fetchMock);
  return fetchMock;
}

const exchangeCalls = (fetchMock: ReturnType<typeof stubExchange>) => fetchMock.mock.calls.filter(([input]) => String(input) === EXCHANGE);
const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));
const where = () => container.querySelector('[data-testid="where"]')?.textContent;

async function mount(url: string) {
  window.history.replaceState(null, '', url);
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(
    <StrictMode>
      <BrowserRouter>
        <AuthProvider>
          <Routes>
            <Route path="/oauth/github/callback" element={<GitHubCallbackPage />} />
            <Route path="*" element={<Where />} />
          </Routes>
        </AuthProvider>
      </BrowserRouter>
    </StrictMode>,
  ));
  await settle();
}

afterEach(async () => {
  visited.length = 0;
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

describe('GitHubCallbackPage', () => {
  it('clears the fragment before the exchange finishes', async () => {
    const answer = deferred<Response>();
    stubExchange(() => answer.promise);
    await mount('/oauth/github/callback#code=handoff-123');

    expect(window.location.hash).toBe('');
    expect(window.location.pathname).toBe('/oauth/github/callback');
    expect(container.textContent).toContain('Đang hoàn tất đăng nhập');

    answer.resolve(json(200, authResponse));
    await settle();
  });

  it('exchanges the code exactly once under StrictMode, stores the session and goes to the saved returnTo', async () => {
    sessionStorage.setItem(RETURN_KEY, '/boards/7');
    const fetchMock = stubExchange(() => json(200, authResponse));
    await mount('/oauth/github/callback#code=handoff-123');

    const calls = exchangeCalls(fetchMock);
    expect(calls).toHaveLength(1);
    expect(JSON.parse(String(calls[0][1]?.body))).toEqual({ code: 'handoff-123' });
    expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY) ?? 'null')).toEqual({ accessToken: 'access-1', refreshToken: 'refresh-1', user });
    expect(where()).toBe('/boards/7');
    // A second, code-less run of the effect would have bounced through /login first.
    expect(Array.from(new Set(visited))).toEqual(['/boards/7']);
    expect(sessionStorage.getItem(RETURN_KEY)).toBeNull();
  });

  it('goes to the default page when no returnTo was saved', async () => {
    stubExchange(() => json(200, authResponse));
    await mount('/oauth/github/callback#code=handoff-123');
    expect(where()).toBe('/workspaces');
  });

  it('returns to /login with the server code when the exchange is refused', async () => {
    const fetchMock = stubExchange(() => json(400, { status: 400, code: 'OAUTH_HANDOFF_INVALID' }));
    await mount('/oauth/github/callback#code=used-code');

    expect(exchangeCalls(fetchMock)).toHaveLength(1);
    expect(where()).toBe('/login?error=OAUTH_HANDOFF_INVALID');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('returns to /login with OAUTH_HANDOFF_INVALID when the request cannot be made', async () => {
    stubExchange(() => { throw new TypeError('Failed to fetch'); });
    await mount('/oauth/github/callback#code=handoff-123');
    expect(where()).toBe('/login?error=OAUTH_HANDOFF_INVALID');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('goes back to /login without calling the server when there is no code', async () => {
    const fetchMock = stubExchange(() => json(200, authResponse));
    await mount('/oauth/github/callback');
    expect(exchangeCalls(fetchMock)).toHaveLength(0);
    expect(where()).toBe('/login?error=OAUTH_HANDOFF_INVALID');
  });

  it('does not treat a different fragment as a code', async () => {
    const fetchMock = stubExchange(() => json(200, authResponse));
    await mount('/oauth/github/callback#reauth=nope');
    expect(exchangeCalls(fetchMock)).toHaveLength(0);
    expect(where()).toBe('/login?error=OAUTH_HANDOFF_INVALID');
  });
});
