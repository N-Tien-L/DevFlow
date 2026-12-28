// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { deletedBoardFor, isBoardUnavailableFor, rememberDeletedBoard, rememberUnavailableBoard } from '../board/deletedBoardNotice';
import { AuthProvider, useAccountSecurity, useAuth } from './AuthProvider';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

type Auth = ReturnType<typeof useAuth>;
type Security = ReturnType<typeof useAccountSecurity>;

const STORAGE_KEY = 'devflow.session.v1';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };
const b64 = (value: object) => btoa(JSON.stringify(value)).replace(/=+$/, '');
// Expires in 10s, inside getValidAccessToken's default 30s window, so every call wants a refresh.
const expiringToken = () => `${b64({ alg: 'HS256' })}.${b64({ sub: 'u1', exp: Math.floor(Date.now() / 1000) + 10 })}.sig`;

function json(status: number, body: unknown) {
  return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

let root: Root | null = null;
let auth: Auth;
let security: Security;

function Probe() {
  auth = useAuth();
  security = useAccountSecurity();
  return null;
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mount() {
  root = createRoot(document.createElement('div'));
  await act(async () => root?.render(<AuthProvider><Probe /></AuthProvider>));
  await settle();
}

function routeFetch(handlers: Record<string, (init?: RequestInit) => Response | Promise<Response>>) {
  const fetchMock = vi.fn<typeof fetch>().mockImplementation(async (input, init) => {
    const handler = handlers[String(input)];
    if (!handler) throw new Error(`Unexpected request ${String(input)}`);
    return handler(init);
  });
  vi.stubGlobal('fetch', fetchMock);
  return (path: string) => fetchMock.mock.calls.filter(([input]) => String(input) === path).length;
}

/** Headers arrive at once, the body never does; like real fetch, aborting the request signal errors the body. */
function stalledBody(init?: RequestInit) {
  const stream = new ReadableStream<Uint8Array>({
    start(controller) {
      init?.signal?.addEventListener('abort', () => controller.error(new DOMException('aborted', 'AbortError')), { once: true });
    },
  });
  return new Response(stream, { status: 200, headers: { 'Content-Type': 'application/json' } });
}

beforeEach(() => {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: expiringToken(), refreshToken: 'refresh-1', user }));
});

afterEach(async () => {
  vi.useRealTimers();
  await act(async () => root?.unmount());
  root = null;
  sessionStorage.clear();
  vi.unstubAllGlobals();
});

describe('AuthProvider', () => {
  it('returns the password challenge without installing an authenticated session', async () => {
    sessionStorage.removeItem(STORAGE_KEY);
    const challenge = { code: 'MFA_REQUIRED', challenge: 'transient-password-proof', expiresAt: new Date(Date.now() + 60_000).toISOString() };
    const calls = routeFetch({
      '/api/v1/auth/login': (init) => {
        expect(JSON.parse(String(init?.body))).toEqual({ email: user.email, password: 'Password123', turnstileToken: 'bot-proof' });
        return json(202, challenge);
      },
    });
    await mount();
    await act(async () => expect(await auth.signIn(user.email, 'Password123', 'bot-proof')).toMatchObject(challenge));
    expect(calls('/api/v1/auth/login')).toBe(1);
    expect(auth.user).toBeNull();
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it.each(['enrollment/confirm', 'recovery-codes/replace'])('preserves a typed 401 without refreshing or replaying %s', async (action) => {
    const path = '/api/v1/auth/me/mfa/' + action;
    const calls = routeFetch({ [path]: () => json(401, { code: 'INVALID_MFA_CODE' }) });
    await mount();
    await act(async () => auth.completeOAuthLogin({ accessToken: 'access', refreshToken: 'refresh', tokenType: 'Bearer', expiresIn: 900, user }));
    await expect(auth.request(path, { method: 'POST', body: '{}' })).rejects.toMatchObject({ problem: { code: 'INVALID_MFA_CODE' } });
    expect(calls('/api/v1/auth/refresh')).toBe(0);
    expect(calls(path)).toBe(1);
    expect(auth.user).toEqual(user);
  });
  it('clears an inactive caller without refreshing', async () => {
    const path = '/api/v1/auth/me/sessions/target';
    const calls = routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      [path]: () => json(401, { code: 'SESSION_INACTIVE' }),
    });
    await mount();
    await act(async () => {
      await expect(auth.request(path, { method: 'DELETE' })).rejects.toMatchObject({ problem: { code: 'SESSION_INACTIVE' } });
    });
    expect(calls('/api/v1/auth/refresh')).toBe(0);
    expect(calls(path)).toBe(1);
    expect(auth.user).toBeNull();
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it('ends a session that the split stack revoked once the refresh is refused', async () => {
    const path = '/api/v1/auth/me/sessions/target';
    const calls = routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/refresh': () => json(401, { code: 'INVALID_REFRESH_TOKEN' }),
      [path]: () => json(401, { code: 'AUTH_SESSION_REVOKED' }),
    });
    await mount();
    await act(async () => {
      await expect(auth.request(path, { method: 'DELETE' })).rejects.toMatchObject({ status: 401 });
    });
    expect(calls('/api/v1/auth/refresh')).toBe(1);
    expect(calls(path)).toBe(1);
    expect(auth.user).toBeNull();
    expect(auth.sessionEnd).toBe('expired');
  });

  it.each(['AUTHENTICATION_REQUIRED', 'AUTH_SESSION_REVOKED'])('still tells that MFA is on when the answer to its enrollment was lost (%s)', async (code) => {
    routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/me/mfa': () => json(401, { code }),
    });
    await mount();
    await act(async () => {
      await expect(security.checkMfaEnrollment(new AbortController().signal)).rejects.toMatchObject({ status: 401 });
      security.finishMfaEnrollment('responseLost');
    });
    expect(security.mfaEnrollmentResult).toBe('responseLost');
    expect(auth.sessionEnd).toBe('signedOut');
  });

  it.each([true, false])('retries a legacy mutation only with a session-bound token (sid=%s)', async (hasSid) => {
    const path = '/api/v1/auth/me/mfa/enrollment';
    const upgraded = `header.${b64(hasSid ? { sid: 'family' } : {})}.sig`;
    const calls = routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/refresh': () => json(200, { accessToken: upgraded, refreshToken: 'next', user }),
      [path]: (init) => new Headers(init?.headers).get('Authorization') === `Bearer ${upgraded}`
        ? json(200, { ok: true })
        : json(409, { code: 'SESSION_REFRESH_REQUIRED' }),
    });
    await mount();
    await act(async () => {
      const pending = auth.request(path, { method: 'POST', body: '{}' });
      if (hasSid) await expect(pending).resolves.toEqual({ ok: true });
      else await expect(pending).rejects.toMatchObject({ problem: { code: 'SESSION_REFRESH_REQUIRED' } });
    });
    expect(calls('/api/v1/auth/refresh')).toBe(1);
    expect(calls(path)).toBe(hasSid ? 2 : 1);
  });

  it('shares one refresh request between concurrent callers', async () => {
    const refresh = deferred<Response>();
    const calls = routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/refresh': () => refresh.promise,
    });
    await mount();

    let tokens!: Promise<string[]>;
    await act(async () => {
      tokens = Promise.all([auth.getValidAccessToken(), auth.getValidAccessToken(), auth.getValidAccessToken()]);
    });
    expect(calls('/api/v1/auth/refresh')).toBe(1);

    await act(async () => refresh.resolve(json(200, { accessToken: 'access-2', refreshToken: 'refresh-2', tokenType: 'Bearer', expiresIn: 900, user })));
    expect(await tokens).toEqual(['access-2', 'access-2', 'access-2']);
    expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY) ?? '{}').refreshToken).toBe('refresh-2');
  });

  it.each(['signing out', 'signing in as someone else'])('forgets the name of a deleted board on %s', async (change) => {
    const other = { ...user, id: 'user-other' };
    routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/refresh': () => json(200, { accessToken: expiringToken(), refreshToken: 'refresh-2', tokenType: 'Bearer', expiresIn: 900, user }),
      '/api/v1/auth/logout': () => new Response(null, { status: 204 }),
      '/api/v1/auth/login': () => json(200, { accessToken: expiringToken(), refreshToken: 'refresh-3', user: other }),
    });
    await mount();
    rememberDeletedBoard(user.id, 'Alpha');
    await act(async () => { await auth.getValidAccessToken(); });
    expect(deletedBoardFor(user.id, undefined)).toBe('Alpha');
    await act(async () => { await (change === 'signing out' ? auth.signOut() : auth.signIn('other@devflow.test', 'Password123')); });
    expect(auth.user?.id).toBe(change === 'signing out' ? undefined : other.id);
    expect(Object.values(sessionStorage).join()).not.toContain('Alpha');
  });

  it('forgets that a board was unavailable when the user signs out', async () => {
    routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/logout': () => new Response(null, { status: 204 }),
    });
    await mount();
    rememberUnavailableBoard(user.id);
    expect(isBoardUnavailableFor(user.id, undefined)).toBe(true);
    await act(async () => { await auth.signOut(); });
    expect(isBoardUnavailableFor(user.id, undefined)).toBe(false);
  });

  it('does not resurrect the session when sign-out happens during a refresh', async () => {
    const refresh = deferred<Response>();
    routeFetch({
      '/api/v1/auth/me': () => json(200, user),
      '/api/v1/auth/refresh': () => refresh.promise,
    });
    await mount();

    let outcome!: Promise<unknown>;
    await act(async () => {
      outcome = auth.getValidAccessToken().catch((error: unknown) => error);
    });
    await act(async () => auth.signOut());
    await act(async () => refresh.resolve(json(200, { accessToken: 'access-2', refreshToken: 'refresh-2', tokenType: 'Bearer', expiresIn: 900, user })));

    expect(await outcome).toMatchObject({ status: 401 });
    expect(auth.user).toBeNull();
    expect(auth.sessionEnd).toBe('signedOut');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  it.each([429, 503])('keeps the session when /me answers %i', async (status) => {
    routeFetch({ '/api/v1/auth/me': () => json(status, { status }) });
    await mount();

    expect(auth.ready).toBe(true);
    expect(auth.user).toEqual(user);
    expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
  });

  it('ends the session as expired when the refresh token is rejected', async () => {
    routeFetch({
      '/api/v1/auth/me': () => json(401, { status: 401, code: 'AUTHENTICATION_REQUIRED' }),
      '/api/v1/auth/refresh': () => json(401, { status: 401, detail: 'Refresh token expired' }),
    });
    await mount();

    expect(auth.user).toBeNull();
    expect(auth.sessionEnd).toBe('expired');
    expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
  });

  describe('request', () => {
    it.each(['AUTHENTICATION_REQUIRED', 'AUTH_TOKEN_EXPIRED', 'AUTH_INVALID_TOKEN', 'AUTH_SESSION_REVOKED', 'AUTH_UNKNOWN_SIGNING_KEY'])('refreshes after an explicit pre-controller rejection and asks for a manual retry (%s)', async (code) => {
      const path = '/api/v1/auth/me/mfa/enrollment/confirm';
      const calls = routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => json(200, { accessToken: 'updated', refreshToken: 'updated-refresh', user }),
        [path]: () => json(401, { code }),
      });
      await mount();
      await act(async () => {
        await expect(auth.request(path, { method: 'POST', body: '{}', manualAuthRetry: true })).rejects.toMatchObject({
          status: 401, uncertain: false,
        });
      });
      expect(calls(path)).toBe(1);
      expect(calls('/api/v1/auth/refresh')).toBe(1);
      expect(sessionStorage.getItem(STORAGE_KEY)).toContain('updated-refresh');
    });

    it.each([
      ['unknown code', () => json(401, { code: 'UNRECOGNIZED' })],
      ['missing code', () => json(401, {})],
      ['truncated JSON', () => new Response('{"code":"AUTHENTICATION_REQUIRED"', {
        status: 401, headers: { 'Content-Type': 'application/problem+json' },
      })],
      ['non-JSON', () => new Response('Unauthorized', { status: 401 })],
    ] as const)('preserves an uncertain sensitive 401 with %s without refreshing or replaying', async (_, response) => {
      const path = '/api/v1/auth/me/mfa/enrollment/confirm';
      const calls = routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => json(200, { accessToken: 'updated', refreshToken: 'updated-refresh', user }),
        [path]: response,
      });
      await mount();
      await expect(auth.request(path, { method: 'POST', body: '{}', manualAuthRetry: true })).rejects.toMatchObject({
        status: 401, uncertain: true,
      });
      expect(calls('/api/v1/auth/refresh')).toBe(0);
      expect(calls(path)).toBe(1);
    });

    it('times out when the body stalls after the headers', async () => {
      routeFetch({ '/api/v1/auth/me': () => json(200, user), '/api/v1/boards/b1': stalledBody });
      await mount();
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });

      const outcome = auth.request('/api/v1/boards/b1').catch((error: unknown) => error);
      await vi.advanceTimersByTimeAsync(9_999);
      let settled = false;
      void outcome.then(() => { settled = true; });
      await Promise.resolve();
      expect(settled).toBe(false);

      await vi.advanceTimersByTimeAsync(1);
      expect(await outcome).toMatchObject({ status: 0, uncertain: false });
    });

    it.each([
      ['GET', 'Không kết nối được máy chủ. Kiểm tra mạng rồi thử lại.'],
      ['PATCH', 'Không kết nối được máy chủ. Trạng thái lưu có thể chưa xác định.'],
    ])('mentions an unknown save only for a mutation: %s', async (method, message) => {
      routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/tasks/t1': () => { throw new TypeError('Failed to fetch'); },
      });
      await mount();
      await expect(auth.request('/api/v1/tasks/t1', { method })).rejects.toMatchObject({ status: 0, message });
    });

    it('marks a stalled mutation as uncertain', async () => {
      routeFetch({ '/api/v1/auth/me': () => json(200, user), '/api/v1/tasks/t1/move': stalledBody });
      await mount();
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });

      const outcome = auth.request('/api/v1/tasks/t1/move', { method: 'PATCH', body: '{}' }).catch((error: unknown) => error);
      await vi.advanceTimersByTimeAsync(10_000);
      expect(await outcome).toMatchObject({ status: 0, uncertain: true });
    });

    it('does not resend a mutation that gets 503 DATABASE_BUSY, and reports it as possibly applied', async () => {
      // T-050 (spec "Clients back off under overload"): only idempotent reads retry automatically.
      const calls = routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/tasks/t1/move': () => new Response(
          JSON.stringify({ status: 503, code: 'DATABASE_BUSY', retryAfterSeconds: 2 }),
          { status: 503, headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '2' } },
        ),
      });
      await mount();

      const outcome = await auth.request('/api/v1/tasks/t1/move', { method: 'PATCH', body: '{}' }).catch((error: unknown) => error);
      expect(outcome).toMatchObject({ status: 503, uncertain: true, problem: { code: 'DATABASE_BUSY', retryAfterSeconds: 2 } });
      expect(calls('/api/v1/tasks/t1/move')).toBe(1);
    });

    it('honours a caller abort that arrives after the headers', async () => {
      routeFetch({ '/api/v1/auth/me': () => json(200, user), '/api/v1/boards/b1': stalledBody });
      await mount();

      const controller = new AbortController();
      const outcome = auth.request('/api/v1/boards/b1', { signal: controller.signal }).catch((error: unknown) => error);
      await new Promise((resolve) => setTimeout(resolve, 0));
      controller.abort();
      expect(await outcome).toMatchObject({ status: 0 });
    });

    it('refreshes once on 401 and retries a GET with the new token', async () => {
      const seen: string[] = [];
      routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => json(200, { accessToken: 'access-2', refreshToken: 'refresh-2', tokenType: 'Bearer', expiresIn: 900, user }),
        '/api/v1/boards/b1': (init) => {
          const token = new Headers(init?.headers).get('Authorization') ?? '';
          seen.push(token);
          return token === 'Bearer access-2' ? json(200, { id: 'b1' }) : json(401, { status: 401, code: 'AUTHENTICATION_REQUIRED' });
        },
      });
      await mount();

      let result: unknown;
      await act(async () => { result = await auth.request('/api/v1/boards/b1'); });
      expect(result).toEqual({ id: 'b1' });
      expect(seen).toHaveLength(2);
      expect(seen[1]).toBe('Bearer access-2');
    });
  });

  describe('duplicated tab hand-off (BroadcastChannel)', () => {
    const refreshJwt = (jti: string) => `${b64({ alg: 'HS256' })}.${b64({ sub: 'u1', type: 'refresh', jti })}.sig`;

    function installFakeBroadcastChannel() {
      const peers = new Set<FakeBroadcastChannel>();
      const sent: Array<{ type: string; jti: string }> = [];
      class FakeBroadcastChannel {
        name: string;
        onmessage: ((event: MessageEvent<unknown>) => void) | null = null;
        constructor(name: string) {
          this.name = name;
          peers.add(this);
        }
        postMessage(data: { type: string; jti: string }) {
          sent.push(data);
          for (const peer of peers) {
            if (peer !== this && peer.name === this.name) {
              peer.onmessage?.({ data } as MessageEvent<unknown>);
            }
          }
        }
        close() {
          peers.delete(this);
        }
      }
      vi.stubGlobal('BroadcastChannel', FakeBroadcastChannel);
      return { FakeBroadcastChannel, sent };
    }

    it('listens after a fresh login and rotates the holder on fork', async () => {
      sessionStorage.clear();
      const { FakeBroadcastChannel, sent } = installFakeBroadcastChannel();
      const payload = { accessToken: expiringToken(), refreshToken: refreshJwt('fresh'), user };
      routeFetch({
        '/api/v1/auth/login': () => json(200, payload),
        '/api/v1/auth/refresh': () => json(200, { ...payload, refreshToken: refreshJwt('holder') }),
      });
      await mount();
      await act(async () => auth.signIn(user.email, 'Password123'));
      const duplicate = new FakeBroadcastChannel('devflow-session');
      duplicate.postMessage({ type: 'probe', jti: 'fresh' });
      expect(sent).toContainEqual({ type: 'held', jti: 'fresh' });
      await act(async () => duplicate.postMessage({ type: 'forked', jti: 'fresh' }));
      await settle();
      expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY)!).refreshToken).toBe(refreshJwt('holder'));
      duplicate.close();
    });

    it('splits a fresh session between two mounted providers', async () => {
      sessionStorage.clear();
      installFakeBroadcastChannel();
      let rotations = 0;
      const calls = routeFetch({
        '/api/v1/auth/login': () => json(200, { user, accessToken: expiringToken(), refreshToken: refreshJwt('shared') }),
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => {
          const id = String(++rotations);
          return json(200, { user, accessToken: 'access-' + id, refreshToken: refreshJwt(id) });
        },
      });
      await mount();
      await act(async () => auth.signIn(user.email, 'Password123'));
      const holder = auth;
      let duplicateAuth: Auth | undefined;
      function DuplicateProbe() {
        duplicateAuth = useAuth();
        return null;
      }
      const duplicate = createRoot(document.createElement('div'));
      try {
        await act(async () => duplicate.render(<AuthProvider><DuplicateProbe /></AuthProvider>));
        await settle();
        expect(calls('/api/v1/auth/refresh')).toBe(2);
        expect(await holder.getValidAccessToken()).toBe('access-2');
        expect(await duplicateAuth?.getValidAccessToken()).toBe('access-1');
      } finally {
        await act(async () => duplicate.unmount());
      }
    });

    it('hands a duplicate tab its own refresh token without ever posting the raw token', async () => {
      const { FakeBroadcastChannel, sent } = installFakeBroadcastChannel();
      const rawShared = refreshJwt('jti-shared');
      const rawFork = refreshJwt('jti-fork');
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: expiringToken(), refreshToken: rawShared, user }));

      const calls = routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => json(200, { accessToken: 'access-2', refreshToken: rawFork, tokenType: 'Bearer', expiresIn: 900, user }),
      });

      const holder = new FakeBroadcastChannel('devflow-session');
      const holderMessages: Array<{ type: string; jti: string }> = [];
      holder.onmessage = (event) => {
        const msg = event.data as { type: string; jti: string };
        holderMessages.push(msg);
        if (msg.type === 'probe' && msg.jti === 'jti-shared') {
          holder.postMessage({ type: 'held', jti: 'jti-shared' });
        }
      };

      await mount();
      await settle();
      holder.close();

      expect(calls('/api/v1/auth/refresh')).toBe(1);
      expect(holderMessages).toContainEqual({ type: 'probe', jti: 'jti-shared' });
      expect(holderMessages).toContainEqual({ type: 'forked', jti: 'jti-shared' });
      expect(JSON.stringify(sent)).not.toContain(rawShared);
      expect(JSON.stringify(sent)).not.toContain(rawFork);
      expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY) ?? '{}').refreshToken).toBe(rawFork);
    });

    it('retries a busy holder after Retry-After and stops after success', async () => {
      const { FakeBroadcastChannel } = installFakeBroadcastChannel();
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: expiringToken(), refreshToken: refreshJwt('shared'), user }));
      let attempts = 0;
      const calls = routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => ++attempts === 1
          ? json(503, { code: 'DATABASE_BUSY', retryAfterSeconds: 2 })
          : json(200, { user, accessToken: 'ok', refreshToken: refreshJwt('next') }),
      });
      await mount();
      vi.useFakeTimers();
      const duplicate = new FakeBroadcastChannel('devflow-session');
      await act(async () => duplicate.postMessage({ type: 'forked', jti: 'shared' }));
      await act(async () => vi.advanceTimersByTimeAsync(1999));
      expect(calls('/api/v1/auth/refresh')).toBe(1);
      await act(async () => vi.advanceTimersByTimeAsync(5000));
      expect(calls('/api/v1/auth/refresh')).toBe(2);
      expect(await auth.getValidAccessToken()).toBe('ok');
      duplicate.close();
    });

    it('ignores a delayed profile body after a rotation', async () => {
      const body = deferred<typeof user>();
      routeFetch({
        '/api/v1/auth/me': () => ({ ok: true, json: () => body.promise }) as Response,
        '/api/v1/auth/refresh': () => json(200, { user, accessToken: 'rotated', refreshToken: 'new' }),
      });
      await mount();
      await act(async () => { await auth.getValidAccessToken(); });
      await act(async () => body.resolve(user));
      expect(JSON.parse(sessionStorage.getItem(STORAGE_KEY)!).refreshToken).toBe('new');
    });

    it('does not refresh when no other tab answers within 500 ms', async () => {
      installFakeBroadcastChannel();
      sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: expiringToken(), refreshToken: refreshJwt('jti-solo'), user }));
      const calls = routeFetch({ '/api/v1/auth/me': () => json(200, user) });
      vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });

      root = createRoot(document.createElement('div'));
      await act(async () => { root?.render(<AuthProvider><Probe /></AuthProvider>); });
      await act(async () => { await vi.advanceTimersByTimeAsync(600); });
      expect(calls('/api/v1/auth/refresh')).toBe(0);
    });

    it('keeps the session when refresh returns 503', async () => {
      routeFetch({
        '/api/v1/auth/me': () => json(200, user),
        '/api/v1/auth/refresh': () => json(503, { status: 503, code: 'DATABASE_BUSY', retryAfterSeconds: 2 }),
      });
      await mount();
      const failure = await auth.getValidAccessToken().catch((error: unknown) => error);
      expect(failure).toMatchObject({ status: 503 });
      expect(auth.user).toEqual(user);
      expect(sessionStorage.getItem(STORAGE_KEY)).not.toBeNull();
    });

    it('signs out with expired notice when refresh returns 401 INVALID_TOKEN', async () => {
      routeFetch({
        '/api/v1/auth/me': () => json(401, { status: 401, code: 'AUTHENTICATION_REQUIRED' }),
        '/api/v1/auth/refresh': () => json(401, { status: 401, code: 'INVALID_TOKEN' }),
      });
      await mount();
      expect(auth.user).toBeNull();
      expect(auth.sessionEnd).toBe('expired');
      expect(sessionStorage.getItem(STORAGE_KEY)).toBeNull();
    });
  });
});
