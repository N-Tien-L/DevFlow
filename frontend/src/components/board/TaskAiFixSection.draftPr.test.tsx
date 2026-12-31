// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import * as githubAppApi from '../../api/githubAppApi';
import { ApiError, type UserSummary } from '../../types/board';
import { TaskAiFixSection } from './TaskAiFixSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const BOARD = '22222222-2222-4222-8222-222222222222';
const TASK = '33333333-3333-4333-8333-333333333333';
const REPO = '44444444-4444-4444-8444-444444444444';
const PIPELINE = '55555555-5555-4555-8555-555555555555';
const PREVIEW = '66666666-6666-4666-8666-666666666666';
const OPERATION = '77777777-7777-4777-8777-777777777777';
const ACTOR = '88888888-8888-4888-8888-888888888888';
const FAILURE = '99999999-9999-4999-8999-999999999999';
const DIGEST = 'd'.repeat(64);

const USER: UserSummary = { id: ACTOR, email: 'member@example.invalid', fullName: 'Thành viên', avatarUrl: null };
type RequestInitLite = { method?: string; body?: string; signal?: AbortSignal };
type Handler = (path: string, init?: RequestInitLite) => Promise<unknown>;

const ACTIVITY_PATH = `/api/v1/gitci/workspaces/${WS}/tasks/${TASK}/activity?commitsLimit=20&prsLimit=20&ciRunsLimit=10`;
const PREVIEWS_PATH = `/api/v1/gitci/tasks/${TASK}/draft-pr-previews`;
const GRANT_PATH = `/api/v1/gitci/tasks/${TASK}/draft-pr-grant`;
const CONFIRM_PATH = `${PREVIEWS_PATH}/${PREVIEW}/confirm`;
const LATEST_PATH = `${PREVIEWS_PATH}/latest`;
const STATUS_PATH = `${PREVIEWS_PATH}/${PREVIEW}/status`;
const FIX_PATH = `/api/v1/ai/tasks/${TASK}/suggested-fix`;

function makeAuth(request: unknown) {
  return {
    user: USER,
    ready: true,
    sessionGeneration: 1,
    sessionEnd: null,
    signIn: vi.fn(),
    signOut: vi.fn(),
    endDeletedAccountSession: vi.fn(),
    completeOAuthLogin: vi.fn(),
    endUnlinkedSession: vi.fn(),
    getValidAccessToken: vi.fn(),
    request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
  };
}

function fixPayload() {
  return {
    workspaceId: WS,
    taskId: TASK,
    pipelineId: PIPELINE,
    providerRunId: '987',
    runAttempt: 2,
    summary: 'Thiếu import nên build thất bại.',
    steps: ['Thêm import còn thiếu'],
    diff: '--- a/src/A.ts\n+++ b/src/A.ts\n@@ -1 +1 @@\n-old\n+new\n',
    confidence: 'MEDIUM',
    caveats: [],
  };
}

function activityPayload() {
  return {
    workspaceId: WS,
    taskId: TASK,
    summary: null,
    totalCommits: 0,
    commits: [],
    totalPullRequests: 0,
    pullRequests: [],
    totalCiRuns: 1,
    ciRuns: [{
      status: 'FAILED',
      providerConclusion: 'failure',
      runId: '12345',
      runAttempt: 1,
      commitSha: 'b'.repeat(40),
      repositoryId: REPO,
      repositoryName: 'acme/app',
      pipelineId: PIPELINE,
      failureId: FAILURE,
      url: null,
      startedAt: null,
      finishedAt: null,
    }],
  };
}

function previewPayload() {
  return {
    id: PREVIEW,
    digest: DIGEST,
    diff: '--- a/src/A.ts\n+++ b/src/A.ts\n@@ -1 +1 @@\n-<b>old</b>\n+<img src=x onerror="alert(1)">\n',
    files: ['src/A.ts'],
    branch: 'draft/fix-a',
    baseSha: 'b'.repeat(40),
    expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
  };
}

function successView() {
  return {
    operationId: OPERATION,
    previewId: PREVIEW,
    stage: 'SUCCEEDED',
    pullRequestNumber: 12,
    pullRequestUrl: 'https://github.com/acme/app/pull/12',
    succeeded: true,
  };
}

describe('TaskAiFixSection Draft PR integration', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    window.history.replaceState({}, '', `/boards/${BOARD}?task=${TASK}`);
    window.sessionStorage.clear();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
    window.sessionStorage.clear();
  });

  function install(handler: Handler) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue(makeAuth(request));
    return request;
  }

  function button(label: string) {
    return Array.from(container!.querySelectorAll<HTMLButtonElement>('button'))
      .find((item) => item.textContent?.trim() === label);
  }

  async function mount() {
    await act(async () => {
      root?.render(<TaskAiFixSection workspaceId={WS} taskId={TASK} canEdit onChecklistChanged={vi.fn()} />);
      await Promise.resolve();
    });
    await act(async () => {
      await new Promise<void>((resolve) => setTimeout(resolve, 10));
    });
  }

  it('keeps the existing fix visible and shows the reviewed diff and CI warning before confirmation', async () => {
    let confirmBody = '';
    const request = install(async (path, init) => {
      if (path === LATEST_PATH) return undefined;
      if (path === FIX_PATH) return fixPayload();
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload();
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        confirmBody = String(init.body);
        return successView();
      }
      if (path.startsWith(PREVIEWS_PATH) && init?.method === 'GET') {
        throw new ApiError('unexpected status', 404);
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();

    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, FIX_PATH]);
    expect(container!.textContent).toContain('Thiếu import nên build thất bại.');
    expect(container!.textContent).toContain('Tạo bản xem trước Draft PR');

    await act(async () => button('Tạo bản xem trước Draft PR')!.click());
    await act(async () => { await new Promise<void>((resolve) => setTimeout(resolve, 10)); });

    const previewSection = container!.querySelector('[data-testid="draft-pr-preview"]');
    expect(previewSection).not.toBeNull();
    expect(previewSection!.querySelector('pre code')?.textContent).toContain('<img src=x onerror="alert(1)">');
    expect(previewSection!.querySelectorAll('img, script, iframe')).toHaveLength(0);
    expect(container!.textContent).toContain('draft/fix-a');
    expect(container!.textContent).toContain('GitHub Actions/CI');
    expect(container!.textContent).toContain('Thiếu import nên build thất bại.');
    expect(button('Tạo checklist AI')).toBeDefined();
    expect(request.mock.calls.some(([path]) => path === CONFIRM_PATH)).toBe(false);

    await act(async () => button('Xác nhận tạo Draft PR')!.click());
    await act(async () => { await new Promise<void>((resolve) => setTimeout(resolve, 10)); });

    expect(JSON.parse(confirmBody)).toEqual({ digest: DIGEST });
    const link = container!.querySelector<HTMLAnchorElement>('a[href="https://github.com/acme/app/pull/12"]');
    expect(link).not.toBeNull();
    expect(link!.rel).toContain('noopener');
    expect(container!.textContent).toContain('Thiếu import nên build thất bại.');
  });

  it('reopens the task after an uncertain confirmation and recovers the verified link without replay', async () => {
    let confirmed = false;
    const pending = {
      ...successView(), stage: 'PR_PENDING', succeeded: false,
      pullRequestNumber: null, pullRequestUrl: null,
    };
    const request = install(async (path, init) => {
      if (path === FIX_PATH) return fixPayload();
      if (path === LATEST_PATH) return confirmed
        ? { ...pending, digest: null, expiresAt: '2025-01-01T00:00:00Z' }
        : undefined;
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload();
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        confirmed = true;
        throw new ApiError('response lost', 0, undefined, true);
      }
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return successView();
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    await act(async () => button('Tạo bản xem trước Draft PR')!.click());
    await act(async () => button('Xác nhận tạo Draft PR')!.click());
    expect(container!.textContent).toContain('Chưa xác nhận được phản hồi xuất bản');

    await act(async () => root?.render(null));
    await mount();
    expect(container!.querySelector('[data-stage="PR_PENDING"]')).not.toBeNull();
    expect(container!.querySelector('[data-testid="draft-pr-preview"]')).toBeNull();
    expect(button('Xác nhận tạo Draft PR')).toBeUndefined();
    expect(button('Tiếp tục xuất bản')).toBeUndefined();
    expect(request.mock.calls.filter(([path]) => path === LATEST_PATH)).toHaveLength(2);
    await act(async () => button('Kiểm tra trạng thái')!.click());
    const link = container!.querySelector<HTMLAnchorElement>('a[href="https://github.com/acme/app/pull/12"]');
    expect(link?.rel).toBe('noopener noreferrer');
    expect(request.mock.calls.filter(([path, init]) => path.startsWith(PREVIEWS_PATH) && init?.method === 'POST')
      .map(([path]) => path))
      .toEqual([PREVIEWS_PATH, CONFIRM_PATH]);
    expect(window.sessionStorage.length).toBe(0);
    expect(window.localStorage.length).toBe(0);
  });

  it('offers GitHub authorization after the preview endpoint requests a grant', async () => {
    const params = new URLSearchParams({
      client_id: 'synthetic',
      redirect_uri: `${window.location.origin}/api/v1/gitci/github-app/callback`,
      code_challenge_method: 'S256',
      code_challenge: 'y'.repeat(43),
      state: 'x'.repeat(43),
    });
    const authorizeUrl = `https://github.com/login/oauth/authorize?${params}`;
    const navigate = vi.spyOn(githubAppApi, 'redirectToGitHubAppUrl').mockImplementation(() => {});
    const request = install(async (path, init) => {
      if (path === LATEST_PATH) return undefined;
      if (path === FIX_PATH) return fixPayload();
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') {
        throw new ApiError('grant required', 403, { status: 403, code: 'DRAFT_PR_GRANT_REQUIRED' });
      }
      if (path === GRANT_PATH && init?.method === 'POST') return { workspaceId: WS, url: authorizeUrl };
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    expect(button('Cấp quyền GitHub')).toBeUndefined();

    await act(async () => button('Tạo bản xem trước Draft PR')!.click());
    expect(button('Cấp quyền GitHub')?.disabled).toBe(false);
    await act(async () => button('Cấp quyền GitHub')!.click());

    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, FIX_PATH, ACTIVITY_PATH, PREVIEWS_PATH, GRANT_PATH]);
    for (const [, init] of request.mock.calls.slice(3)) {
      expect(JSON.parse(init?.body ?? '')).toEqual({ pipelineId: PIPELINE });
    }
    expect(navigate).toHaveBeenCalledExactlyOnceWith(authorizeUrl);
  });

  it.each([false, true])(
    'uses the task route without auto-triggering preview or claiming authorization (pending context: %s)',
    async (pendingContext) => {
      if (pendingContext) window.sessionStorage.setItem('devflow.githubApp.return.v1', JSON.stringify({
        workspaceId: WS,
        intent: 'DRAFT',
        actor: ACTOR,
        boardId: BOARD,
        taskId: TASK,
        expiresAt: Date.now() + 5 * 60_000,
      }));
      const request = install(async (path) => {
        if (path === LATEST_PATH) return undefined;
        if (path === FIX_PATH) return fixPayload();
        throw new Error(`Unexpected path: ${path}`);
      });
      await mount();

      expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, FIX_PATH]);
      expect(container!.textContent).not.toContain('Bạn đã quay lại từ GitHub');
      expect(button('Tạo bản xem trước Draft PR')?.disabled).toBe(false);
    },
  );
});
