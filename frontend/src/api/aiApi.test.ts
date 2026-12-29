// @vitest-environment jsdom
import { act, createElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AuthProvider, useAuth } from '../auth/AuthProvider';
import { ApiError } from '../types/board';
import {
  AI_REQUEST_TIMEOUT_MS,
  proposeBoardDraft,
  requestAiChecklist,
  requestSuggestedFix,
  summarizeTask,
} from './aiApi';
import type { ApiRequest, ApiRequestInit } from './boardApi';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORAGE_KEY = 'devflow.session.v1';
const user = { id: 'u1', email: 'an@devflow.dev', fullName: 'An', avatarUrl: null };

const suggestedFixPayload = {
  workspaceId: 'ws-1',
  taskId: 'task-1',
  pipelineId: '12345',
  providerRunId: '987',
  runAttempt: 2,
  summary: 'Thiếu import nên build thất bại.',
  steps: ['Thêm import còn thiếu', 'Chạy lại gradlew test'],
  diff: '--- a/A.java\n+++ b/A.java\n@@ -1 +1 @@\n-old\n+new\n',
  confidence: 'MEDIUM',
  caveats: ['Chưa xác nhận với môi trường CI thật.'],
};

const checklistPayload = {
  workspaceId: 'ws-1',
  taskId: 'task-1',
  items: ['Kiểm tra log build', 'Bổ sung unit test'],
};

function recordingRequest(result: unknown) {
  const calls: { path: string; init?: ApiRequestInit }[] = [];
  const request = vi.fn(async (path: string, init?: ApiRequestInit) => {
    calls.push({ path, init });
    return result;
  }) as unknown as ApiRequest;
  return { request, calls };
}

describe('aiApi', () => {
  it('posts a suggested-fix request with the AI per-call timeout and parses the fix', async () => {
    const { request, calls } = recordingRequest(suggestedFixPayload);

    await expect(requestSuggestedFix(request, 'task-1', { pipelineId: '12345', language: 'vi' })).resolves.toEqual(suggestedFixPayload);

    expect(AI_REQUEST_TIMEOUT_MS).toBe(65_000);
    expect(calls[0].path).toBe('/api/v1/ai/tasks/task-1/suggested-fix');
    expect(calls[0].init).toMatchObject({ method: 'POST', timeoutMs: 65_000 });
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ pipelineId: '12345', language: 'vi' });
  });

  it('posts an AI checklist request with no pipelineId as an empty JSON body', async () => {
    const { request, calls } = recordingRequest(checklistPayload);

    await expect(requestAiChecklist(request, 'task-1')).resolves.toEqual(checklistPayload);

    expect(calls[0].path).toBe('/api/v1/ai/tasks/task-1/checklist');
    expect(calls[0].init).toMatchObject({ method: 'POST', timeoutMs: 65_000 });
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({});
  });

  it('keeps the ProblemDetail code and retryAfterSeconds a 429 reports', async () => {
    const request = vi.fn(async () => {
      throw new ApiError('AI đang bận.', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 42 });
    }) as unknown as ApiRequest;

    await expect(requestSuggestedFix(request, 'task-1')).rejects.toMatchObject({
      status: 429,
      problem: { code: 'AI_RATE_LIMITED', retryAfterSeconds: 42 },
    });
  });

  it('passes the caller AbortSignal to both AI calls', async () => {
    const controller = new AbortController();
    const request = vi.fn(async (_path: string, init?: ApiRequestInit) => {
      expect(init?.signal).toBe(controller.signal);
      throw new DOMException('aborted', 'AbortError');
    }) as unknown as ApiRequest;

    await expect(requestSuggestedFix(request, 'task-1', { signal: controller.signal })).rejects.toBeInstanceOf(DOMException);
    await expect(requestAiChecklist(request, 'task-1', { signal: controller.signal })).rejects.toBeInstanceOf(DOMException);
  });

  it('turns a malformed body into a retryable error instead of returning bad data', async () => {
    const { request } = recordingRequest({ workspaceId: 'ws-1', taskId: 'task-1', summary: 42 });

    await expect(requestSuggestedFix(request, 'task-1')).rejects.toMatchObject({ status: 0 });
    await expect(requestAiChecklist(request, 'task-1')).rejects.toMatchObject({ status: 0 });
  });

  it('posts a task summary request with AI_REQUEST_TIMEOUT_MS, optional workspaceId, and parses the response', async () => {
    const summaryPayload = {
      workspaceId: 'ws-1',
      taskId: 'task-1',
      overview: 'Tóm tắt ngắn gọn luồng thảo luận.',
      decisions: ['Chốt thiết kế API'],
      openQuestions: [],
      nextActions: ['Viết test tích hợp'],
      includedCommentCount: 12,
      totalCommentCount: 18,
      truncated: true,
      selectionStrategy: 'NEWEST_FIRST',
      gitContextIncluded: false,
      gitContext: null,
    };
    const { request, calls } = recordingRequest(summaryPayload);
    const controller = new AbortController();

    await expect(
      summarizeTask(request, 'task-1', { workspaceId: 'ws-1', signal: controller.signal }),
    ).resolves.toEqual(summaryPayload);

    expect(calls[0].path).toBe('/api/v1/ai/tasks/task-1/summary');
    expect(calls[0].init).toMatchObject({
      method: 'POST',
      timeoutMs: AI_REQUEST_TIMEOUT_MS,
      signal: controller.signal,
    });
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ workspaceId: 'ws-1' });
  });

  it('posts an empty JSON object for summarizeTask when workspaceId is omitted and rejects malformed summaries', async () => {
    const valid = {
      workspaceId: 'ws-1',
      taskId: 'task/1',
      overview: 'Tổng quan',
      decisions: [],
      openQuestions: [],
      nextActions: [],
      includedCommentCount: 2,
      totalCommentCount: 2,
      truncated: false,
      selectionStrategy: 'ALL',
      gitContextIncluded: false,
      gitContext: null,
    };
    const { request, calls } = recordingRequest(valid);

    await expect(summarizeTask(request, 'task/1')).resolves.toEqual(valid);
    expect(calls[0].path).toBe('/api/v1/ai/tasks/task%2F1/summary');
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({});

    const malformed = recordingRequest({ ...valid, selectionStrategy: 'UNKNOWN' });
    await expect(summarizeTask(malformed.request, 'task/1')).rejects.toMatchObject({ status: 0 });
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
      tasks: [{ columnIndex: 0, title: 'Lập kế hoạch phát hành', description: 'Chốt mốc release' }],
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
