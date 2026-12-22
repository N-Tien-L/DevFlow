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

  it.each(['pending exchange', 'active challenge'])('discards %s on pagehide without restarting the exchange on restore', async (phase) => {
    sessionStorage.setItem(RETURN_KEY, '/boards/7');
    const answer = deferred<Response>();
    const challengeResponse = () => json(202, {
      code: 'MFA_REQUIRED', challenge: 'issued-proof', expiresAt: new Date(Date.now() + 60_000).toISOString(),
    });
    const fetchMock = stubExchange(() => phase === 'pending exchange' ? answer.promise : challengeResponse());
    await mount('/oauth/github/callback#code=handoff-123');
    await act(async () => {
      window.dispatchEvent(new PageTransitionEvent('pagehide', { persisted: true }));
      expect(container.querySelector('form')).toBeNull();
    });
    if (phase === 'pending exchange') expect(exchangeCalls(fetchMock)[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => window.dispatchEvent(new PageTransitionEvent('pageshow', { persisted: true })));
    answer.resolve(challengeResponse());
    await settle();
    expect(window.location.pathname).toBe('/login');
    expect(new URL(window.location.href).searchParams.get('returnTo')).toBe('/boards/7');
    expect(exchangeCalls(fetchMock)).toHaveLength(1);
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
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

  it('keeps a 202 challenge in memory, then signs in with a recovery code', async () => {
    sessionStorage.setItem(RETURN_KEY, '/boards/7#discarded');
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      if (String(input) === EXCHANGE) {
        return json(202, { code: 'MFA_REQUIRED', challenge: 'transient-github-proof', expiresAt: new Date(Date.now() + 60_000).toISOString() });
      }
      if (String(input) === '/api/v1/auth/mfa/challenge/verify') return json(200, authResponse);
      throw new Error('Unexpected request');
    });
    vi.stubGlobal('fetch', fetchMock);
    await mount('/oauth/github/callback#code=handoff-123');

    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(sessionStorage.getItem(RETURN_KEY)).toBeNull();
    expect(window.location.href).not.toContain('transient-github-proof');
    await act(async () => Array.from(container.querySelectorAll('button')).find((button) => button.textContent === 'Dùng mã khôi phục')?.click());
    const input = container.querySelector<HTMLInputElement>('form input')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, 'ABCD-EFGH-JKLM');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => container.querySelector('form')?.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    const verification = fetchMock.mock.calls.find(([url]) => url === '/api/v1/auth/mfa/challenge/verify');
    expect(JSON.parse(String(verification?.[1]?.body))).toEqual({
      challenge: 'transient-github-proof', factor: 'RECOVERY_CODE', code: 'ABCD-EFGH-JKLM',
    });
    expect(where()).toBe('/boards/7');
  });

  it.each([401, 500])('requires a fresh primary sign-in when verification returns %i with an unusable challenge', async (status) => {
    const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input) => {
      if (String(input) === EXCHANGE) return json(202, {
        code: 'MFA_REQUIRED', challenge: 'issued-proof', expiresAt: new Date(Date.now() + 60_000).toISOString(),
      });
      if (String(input) === '/api/v1/auth/mfa/challenge/verify') return json(status, { code: status === 401 ? 'MFA_CHALLENGE_INVALID' : 'INTERNAL_ERROR' });
      throw new Error('Unexpected request');
    });
    vi.stubGlobal('fetch', fetchMock);
    sessionStorage.setItem(RETURN_KEY, '//untrusted.example/path');
    await mount('/oauth/github/callback#code=handoff-123');
    const input = container.querySelector<HTMLInputElement>('form input')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(input, '012345');
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => container.querySelector('form')?.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })));
    const path = new URL(window.location.href);
    expect(path.pathname).toBe('/login');
    expect(path.searchParams.get('error')).toBe('MFA_CHALLENGE_INVALID');
    expect(path.searchParams.get('returnTo')).toBe('/workspaces');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([EXCHANGE, '/api/v1/auth/mfa/challenge/verify']);
    expect(JSON.parse(String(fetchMock.mock.calls[1][1]?.body))).toMatchObject({ factor: 'TOTP', code: '012345' });
  });

  it.each(['cancel', 'reload', 'expiry'])('discards an unverified challenge on %s', async (exit) => {
    const fetchMock = stubExchange(() => json(202, {
      code: 'MFA_REQUIRED', challenge: 'issued-proof',
      expiresAt: new Date(Date.now() + (exit === 'expiry' ? -1 : 60_000)).toISOString(),
    }));
    await mount('/oauth/github/callback#code=handoff-123');
    if (exit === 'cancel') {
      const back = Array.from(container.querySelectorAll('button')).find((button) => button.textContent === 'Quay lại đăng nhập');
      expect(back).toBeDefined();
      await act(async () => back?.click());
    } else if (exit === 'reload') {
      await act(async () => root?.unmount());
      container.remove();
      await mount('/oauth/github/callback');
    }
    await settle();
    expect(window.location.pathname).toBe('/login');
    expect(container.querySelector('form')).toBeNull();
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    expect(fetchMock.mock.calls.map(([url]) => url)).toEqual([EXCHANGE]);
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

  it('returns the safe MFA unavailable code without forwarding the server detail', async () => {
    stubExchange(() => json(503, { code: 'MFA_UNAVAILABLE', detail: 'private error detail' }));
    await mount('/oauth/github/callback#code=handoff-123');
    expect(where()).toBe('/login?error=MFA_UNAVAILABLE');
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
