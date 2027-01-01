// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider, useAuth } from '../auth/AuthProvider';
import { ApiError } from '../types/board';
import {
  AI_REQUEST_TIMEOUT_MS,
  proposeBoardDraft,
  runAssistantAction,
} from './aiApi';
import type { ApiRequest, ApiRequestInit } from './boardApi';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORAGE_KEY = 'devflow.session.v1';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };

function recordingRequest(result: unknown) {
  const calls: { path: string; init?: ApiRequestInit }[] = [];
  const request = vi.fn(async (path: string, init?: ApiRequestInit) => {
    calls.push({ path, init });
    return result;
  }) as unknown as ApiRequest;
  return { request, calls };
}

describe('aiApi', () => {
  const card = { action: 'EXPLAIN_MORE', kind: 'TEXT', text: 'Giải thích' } as const;

  it('posts an assistant action with the AI per-call timeout and the caller AbortSignal', async () => {
    const { request, calls } = recordingRequest(card);
    const controller = new AbortController();

    await expect(runAssistantAction(request, 'task/1', { action: 'EXPLAIN_MORE', language: 'vi' }, controller.signal)).resolves.toEqual(card);

    expect(AI_REQUEST_TIMEOUT_MS).toBe(65_000);
    expect(calls[0].path).toBe('/api/v1/ai/tasks/task%2F1/assistant-actions');
    expect(calls[0].init).toMatchObject({ method: 'POST', timeoutMs: 65_000, signal: controller.signal });
  });

  it('keeps the ProblemDetail code and retryAfterSeconds a 429 reports', async () => {
    const limited = new ApiError('limit', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 30 });
    const request = vi.fn(async () => { throw limited; }) as unknown as ApiRequest;

    await expect(runAssistantAction(request, 'task-1', { action: 'EXPLAIN_MORE' })).rejects.toBe(limited);
  });

  it('turns a malformed body into a retryable error instead of returning bad data', async () => {
    const { request } = recordingRequest({ ...card, action: 'DRAFT_FIX' });

    await expect(runAssistantAction(request, 'task-1', { action: 'EXPLAIN_MORE' })).rejects.toMatchObject({ status: 0 });
  });

  it('posts a board draft request with AI_REQUEST_TIMEOUT_MS, trimmed description, AbortSignal, and strict validation', async () => {
    const draftPayload = {
      workspaceId: 'ws-1',
      sourceDescriptionSummary: 'Quản lý phát hành sản phẩm',
      boardName: 'Release Tracker',
      columns: [
        { name: 'Backlog', statusCategory: 'TODO' },
        { name: 'Done', statusCategory: 'DONE' },
      ],
      tasks: [
        {
          columnIndex: 0,
          title: 'Lập kế hoạch phát hành',
          description: 'Chốt mốc release',
          priority: 'HIGH',
          checklist: ['Chốt mốc release'],
        },
      ],
    };
    const { request, calls } = recordingRequest(draftPayload);
    const controller = new AbortController();

    await expect(
      proposeBoardDraft(request, 'ws-1', '  Xây dựng bảng theo dõi phát hành  ', { signal: controller.signal }),
    ).resolves.toEqual(draftPayload);

    expect(calls[0].path).toBe('/api/v1/ai/board-drafts');
    expect(calls[0].init).toMatchObject({
      method: 'POST',
      timeoutMs: AI_REQUEST_TIMEOUT_MS,
      signal: controller.signal,
    });
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({
      workspaceId: 'ws-1',
      description: 'Xây dựng bảng theo dõi phát hành',
    });

    const malformed = recordingRequest({ ...draftPayload, workspaceId: 'ws-other' });
    await expect(proposeBoardDraft(malformed.request, 'ws-1', 'valid brief')).rejects.toMatchObject({ status: 0 });
  });
});

describe('AuthProvider per-call timeout', () => {
  let root: Root | null = null;
  let auth: ReturnType<typeof useAuth>;

  const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

  function json(status: number, body: unknown) {
    return new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });
  }

  /** Headers arrive at once, the body never does; aborting the signal errors the body, like real fetch. */
  let lastFetchInit: RequestInit | undefined;
  function stalledBody(init?: RequestInit) {
    lastFetchInit = init;
    const stream = new ReadableStream<Uint8Array>({
      start(controller) {
        init?.signal?.addEventListener('abort', () => controller.error(new DOMException('aborted', 'AbortError')), { once: true });
      },
    });
    return new Response(stream, { status: 200, headers: { 'Content-Type': 'application/json' } });
  }

  beforeEach(() => {
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'access-1', refreshToken: 'refresh-1', user }));
    function Probe() {
      auth = useAuth();
      return null;
    }
    vi.stubGlobal('fetch', vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
      if (String(input) === '/api/v1/auth/me') return json(200, user);
      // Any other path answers headers then stalls, which is what the per-call timeout races against.
      return stalledBody(init);
    }) as unknown as typeof fetch);
    root = createRoot(document.createElement('div'));
    act(() => {
      if (root) root.render(createElement(AuthProvider, null, createElement(Probe)));
    });
    return settle();
  });

  afterEach(async () => {
    vi.useRealTimers();
    await act(async () => root?.unmount());
    root = null;
    sessionStorage.clear();
    vi.unstubAllGlobals();
  });

  it('defaults to the 10 s timeout when timeoutMs is omitted', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });

    const outcome = auth.request('/api/v1/tasks/task-1').catch((error: unknown) => error);
    await vi.advanceTimersByTimeAsync(9_999);
    let settled = false;
    void outcome.then(() => { settled = true; });
    await Promise.resolve();
    expect(settled).toBe(false);

    await vi.advanceTimersByTimeAsync(1);
    expect(await outcome).toMatchObject({ status: 0 });
    expect(lastFetchInit).not.toHaveProperty('timeoutMs');
  });

  it('uses the 30 s per-call timeout only when timeoutMs is passed', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });

    const outcome = auth.request('/api/v1/ai/tasks/task-1/suggested-fix', { method: 'POST', body: '{}', timeoutMs: 30_000 })
      .catch((error: unknown) => error);
    await vi.advanceTimersByTimeAsync(10_001);
    let settled = false;
    void outcome.then(() => { settled = true; });
    await Promise.resolve();
    expect(settled).toBe(false);

    await vi.advanceTimersByTimeAsync(19_999);
    expect(await outcome).toMatchObject({ status: 0 });
    expect(lastFetchInit).not.toHaveProperty('timeoutMs');
  });
});
