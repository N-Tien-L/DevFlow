// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { GITHUB_APP_RETURN_STORAGE_KEY } from '../api/githubAppApi';
import { ApiError, type UserSummary } from '../types/board';
import { useDraftPr } from './useDraftPr';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const BOARD = '22222222-2222-4222-8222-222222222222';
const TASK = '33333333-3333-4333-8333-333333333333';
const REPO = '44444444-4444-4444-8444-444444444444';
const PIPELINE = '55555555-5555-4555-8555-555555555555';
const FAILURE = '88888888-8888-4888-8888-888888888888';
const PREVIEW = '66666666-6666-4666-8666-666666666666';
const ACTOR = '77777777-7777-4777-8777-777777777777';
const DIGEST = 'a'.repeat(64);

const ACTIVITY_PATH = `/api/v1/gitci/workspaces/${WS}/tasks/${TASK}/activity?commitsLimit=20&prsLimit=20&ciRunsLimit=10`;
const SETTINGS_PATH = `/api/v1/gitci/workspaces/${WS}/repositories/${REPO}/draft-pr-settings`;
const PREVIEWS_PATH = `/api/v1/gitci/tasks/${TASK}/draft-pr-previews`;
const LATEST_PATH = `${PREVIEWS_PATH}/latest`;
const GRANT_PATH = `/api/v1/gitci/tasks/${TASK}/draft-pr-grant`;

const USER: UserSummary = { id: ACTOR, email: 'member@example.invalid', fullName: 'Thành viên', avatarUrl: null };

type RequestInitLite = { method?: string; body?: string; signal?: AbortSignal };
type Handler = (path: string, init?: RequestInitLite) => Promise<unknown>;

function makeAuth(request: unknown, user: UserSummary | null = USER, sessionGeneration = 1) {
  return {
    user,
    ready: true,
    sessionGeneration,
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

function previewPayload(overrides: Record<string, unknown> = {}) {
  return {
    id: PREVIEW,
    digest: DIGEST,
    diff: '--- a/src/file.ts\n+++ b/src/file.ts\n@@ -1 +1 @@\n-old\n+<img src=x onerror="alert(1)">\n',
    files: ['src/file.ts'],
    branch: 'draft/fix-file',
    baseSha: 'b'.repeat(40),
    expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
    ...overrides,
  };
}

function happyRoutes(overrides: {
  create?: () => unknown;
} = {}): Handler {
  return async (path, init) => {
    if (path === ACTIVITY_PATH) return activityPayload();
    if (path === SETTINGS_PATH) {
      throw new ApiError('manager access required', 403, { status: 403, code: 'DRAFT_PR_ACCESS_DENIED' });
    }
    if (path === PREVIEWS_PATH && init?.method === 'POST') {
      return overrides.create ? overrides.create() : previewPayload();
    }
    if (path === `${PREVIEWS_PATH}/${PREVIEW}/cancel` && init?.method === 'POST') return undefined;
    throw new Error(`Unexpected path: ${path}`);
  };
}

function expectNoSensitiveStorage(diff: string) {
  for (const storage of [window.sessionStorage, window.localStorage]) {
    for (let index = 0; index < storage.length; index += 1) {
      const key = storage.key(index);
      if (!key) continue;
      const value = storage.getItem(key) ?? '';
      expect(value).not.toContain(diff);
      expect(value).not.toContain(DIGEST);
      expect(value).not.toContain('draft/fix-file');
    }
  }
}

describe('useDraftPr preview and grant workflow', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let latest: ReturnType<typeof useDraftPr> | null = null;
  let authValue: ReturnType<typeof authModule.useAuth>;
  let navigate: (url: string) => void;

  function Harness() {
    latest = useDraftPr(WS, TASK, { navigate });
    return <pre data-testid="preview-probe">{latest.preview?.diff ?? ''}</pre>;
  }

  async function mount() {
    await act(async () => {
      root?.render(<Harness />);
      await Promise.resolve();
    });
  }

  function installRequest(
    handler: Handler,
    user: UserSummary | null = USER,
    generation = 1,
    latest: unknown = undefined,
  ) {
    const request = vi.fn<Handler>((path, init) =>
      path === LATEST_PATH ? Promise.resolve(latest) : handler(path, init));
    authValue = makeAuth(request, user, generation);
    return request;
  }

  beforeEach(() => {
    window.history.replaceState({}, '', `/boards/${BOARD}?task=${TASK}`);
    window.sessionStorage.clear();
    window.localStorage.clear();
    navigate = vi.fn();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    latest = null;
    authValue = makeAuth(vi.fn(async () => { throw new Error('Unexpected request'); }));
    vi.spyOn(authModule, 'useAuth').mockImplementation(() => authValue);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.useRealTimers();
    vi.restoreAllMocks();
    vi.unstubAllGlobals();
    window.sessionStorage.clear();
    window.localStorage.clear();
  });

  it('allows a member to preview the exact linked attempt without reading manager settings', async () => {
    const request = installRequest(happyRoutes());
    await mount();

    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
    expect(latest!.preview).toBeNull();

    await act(async () => {
      await latest!.startPreview();
    });

    expect(request.mock.calls.map(([path]) => path)).toEqual([
      LATEST_PATH,
      ACTIVITY_PATH,
      PREVIEWS_PATH,
    ]);
    expect(JSON.parse(request.mock.calls[2][1]?.body ?? '')).toEqual({ pipelineId: PIPELINE });
    expect(latest!.preview?.diff).toContain('<img src=x onerror="alert(1)">');
    expect(latest!.repositoryName).toBe('acme/app');
    expect(request.mock.calls.some(([path]) => String(path).endsWith('/confirm'))).toBe(false);
    expectNoSensitiveStorage(String(latest!.preview?.diff));

    await act(async () => {
      await latest!.cancelPreview();
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.feedback?.message).toContain('Đã hủy bản xem trước');
    expect(request.mock.calls.some(([path]) => String(path).endsWith('/confirm'))).toBe(false);
  });

  it.each([
    ['DRAFT_PR_DISABLED', 'Draft PR đang tắt'],
    ['DRAFT_PR_INELIGIBLE', 'không còn đủ điều kiện'],
  ])('explains the preview admission response %s', async (code, copy) => {
    const request = installRequest(happyRoutes({
      create: () => {
        throw new ApiError('preview rejected', 409, { status: 409, code });
      },
    }));
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.feedback?.message).toContain(copy);
    expect(latest!.canAuthorize).toBe(false);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH, PREVIEWS_PATH]);
  });

  it('skips a newer run without a linked pipeline ID and accepts one without a cluster failure ID', async () => {
    const activity = activityPayload();
    const eligibleRun = { ...activity.ciRuns[0], failureId: null };
    const request = installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) {
        return {
          ...activity,
          totalCiRuns: 2,
          ciRuns: [{ ...activity.ciRuns[0], runId: '23456', pipelineId: null }, eligibleRun],
        };
      }
      return happyRoutes()(path, init);
    });
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });

    expect(JSON.parse(request.mock.calls[2][1]?.body ?? '')).toEqual({ pipelineId: PIPELINE });
    expect(latest!.preview?.id).toBe(PREVIEW);
  });

  it('maps an unusable patch to safe actionable copy', async () => {
    installRequest(happyRoutes({
      create: () => {
        throw new ApiError('provider-private-detail', 422, { status: 422, code: 'DRAFT_PATCH_UNUSABLE' });
      },
    }));
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });
    expect(latest!.preview).toBeNull();
    expect(latest!.feedback?.message).toContain('không tạo được bản vá dùng được');
    expect(latest!.feedback?.message).not.toContain('provider-private-detail');
  });

  it('maps GitHub write permission denial', async () => {
    installRequest(happyRoutes({
      create: () => {
        throw new ApiError('private', 403, { status: 403, code: 'DRAFT_PR_ACCESS_DENIED' });
      },
    }));
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });
    expect(latest!.preview).toBeNull();
    expect(latest!.grantRequired).toBe(false);
    expect(latest!.feedback?.message).toContain('không có quyền ghi');
  });

  it('starts one GitHub authorization for the same attempt after a preview returns grant required', async () => {
    window.history.replaceState({}, '', `/boards/${BOARD}?workspace=${WS}`);
    const grantBodies: string[] = [];
    const oauthParams = new URLSearchParams({
      client_id: 'synthetic',
      redirect_uri: `${window.location.origin}/api/v1/gitci/github-app/callback`,
      code_challenge_method: 'S256',
      code_challenge: 'y'.repeat(43),
      state: 'x'.repeat(43),
    });
    const authorizeUrl = `https://github.com/login/oauth/authorize?${oauthParams}`;
    const request = installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') {
        throw new ApiError('grant', 403, { status: 403, code: 'DRAFT_PR_GRANT_REQUIRED' });
      }
      if (path === GRANT_PATH && init?.method === 'POST') {
        grantBodies.push(String(init.body));
        return { workspaceId: WS, url: authorizeUrl };
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });

    expect(latest!.grantRequired).toBe(true);
    expect(latest!.canAuthorize).toBe(true);

    await act(async () => {
      await latest!.authorizeGitHub();
    });

    expect(grantBodies).toHaveLength(1);
    expect(JSON.parse(grantBodies[0])).toEqual({ pipelineId: PIPELINE });
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH, PREVIEWS_PATH, GRANT_PATH]);
    expect(JSON.parse(request.mock.calls[2][1]?.body ?? '')).toEqual({ pipelineId: PIPELINE });
    expect(navigate).toHaveBeenCalledWith(authorizeUrl);
    const stored = window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY);
    expect(stored).toContain('"intent":"DRAFT"');
    expect(stored).toContain(TASK);
    expect(JSON.parse(stored!)).toMatchObject({ actor: ACTOR, workspaceId: WS, boardId: BOARD, taskId: TASK });
    expect(latest!.feedback?.message).toContain('Đang chuyển đến GitHub');
  });

  it('leaves a pending authorization context for the callback page to consume', async () => {
    window.sessionStorage.setItem(GITHUB_APP_RETURN_STORAGE_KEY, JSON.stringify({
      workspaceId: WS,
      intent: 'DRAFT',
      actor: ACTOR,
      boardId: BOARD,
      taskId: TASK,
      expiresAt: Date.now() + 5 * 60_000,
    }));
    const request = installRequest(happyRoutes());
    await mount();

    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);

    await act(async () => {
      await latest!.startPreview();
    });

    expect(latest!.preview).not.toBeNull();
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).toContain(TASK);
  });

  it('clears the diff and disables confirmation when the preview expires', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    installRequest(happyRoutes({
      create: () => previewPayload({ expiresAt: new Date(Date.now() + 1_000).toISOString() }),
    }));
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });
    expect(latest!.preview).not.toBeNull();

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_100);
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.previewExpired).toBe(true);
    expect(latest!.feedback?.message).toContain('hết hạn');
  });

  it('rejects a retained confirmation callback after the account changes', async () => {
    const request = installRequest(happyRoutes());
    await mount();
    await act(async () => { await latest!.startPreview(); });
    const confirm = latest!.confirmPreview;
    const newAccountRequest = installRequest(happyRoutes(), { ...USER, id: BOARD }, 2);
    await mount();

    expect(latest!.preview).toBeNull();
    await act(async () => { await confirm(); });
    expect(request.mock.calls.some(([path]) => path.endsWith('/confirm'))).toBe(false);
    expect(newAccountRequest.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
  });

  it('blocks cancellation and confirmation at expiry even before the timer clears the rendered preview', async () => {
    vi.useFakeTimers();
    const request = installRequest(happyRoutes({
      create: () => previewPayload({ expiresAt: new Date(Date.now() + 1_000).toISOString() }),
    }));
    await mount();
    await act(async () => { await latest!.startPreview(); });
    const { cancelPreview, confirmPreview } = latest!;
    vi.setSystemTime(Date.now() + 1_001);
    await act(async () => {
      await cancelPreview();
      await confirmPreview();
    });
    expect(latest!.preview).toBeNull();
    expect(latest!.previewExpired).toBe(true);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH, PREVIEWS_PATH]);
  });

  it('does not expose a deferred preview response that expires before it resolves', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    const privateDiff = 'PRIVATE_DIFF_MUST_NOT_RENDER';
    let resolveCreate!: (value: unknown) => void;
    const createResult = new Promise<unknown>((resolve) => {
      resolveCreate = resolve;
    });
    const request = installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return createResult;
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();

    let pending!: Promise<void>;
    await act(async () => {
      pending = latest!.startPreview();
      await Promise.resolve();
    });

    vi.setSystemTime(Date.now() + 20 * 60_000);
    await act(async () => {
      resolveCreate(previewPayload({
        diff: privateDiff,
        expiresAt: new Date(Date.now() - 1_000).toISOString(),
      }));
      await pending;
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.previewExpired).toBe(true);
    expect(latest!.feedback?.message).toContain('hết hạn');
    expect(container?.textContent).not.toContain(privateDiff);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH, PREVIEWS_PATH]);
  });

  it('does not restore an expired preview handle from page restoration', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    const request = installRequest(async (path) => {
      throw new Error(`Unexpected path: ${path}`);
    }, USER, 1, {
      previewId: PREVIEW,
      operationId: PREVIEW,
      stage: 'CLAIMED',
      pullRequestNumber: null,
      pullRequestUrl: null,
      succeeded: false,
      digest: DIGEST,
      expiresAt: new Date(Date.now() - 1_000).toISOString(),
      canStartNewPreview: false,
      resolutionRequired: false,
      priorOperation: null,
    });
    await mount();

    expect(latest!.preview).toBeNull();
    expect(latest!.previewExpired).toBe(true);
    expect(latest!.canResume).toBe(false);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
  });

  it('reconciles a lost confirm response by polling status without replaying confirm', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    let confirmCalls = 0;
    let statusCalls = 0;
    const request = installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload();
      if (path === `${PREVIEWS_PATH}/${PREVIEW}/confirm` && init?.method === 'POST') {
        confirmCalls += 1;
        throw new ApiError('timeout', 0, undefined, true);
      }
      if (path === `${PREVIEWS_PATH}/${PREVIEW}/status`) {
        statusCalls += 1;
        return {
          operationId: PREVIEW,
          previewId: PREVIEW,
          stage: 'SUCCEEDED',
          pullRequestNumber: 7,
          pullRequestUrl: 'https://github.com/acme/app/pull/7',
          succeeded: true,
        };
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    await act(async () => { await latest!.startPreview(); });
    await act(async () => { await latest!.confirmPreview(); });

    expect(confirmCalls).toBe(1);
    expect(statusCalls).toBe(0);
    expect(latest!.hasSubmitted).toBe(true);
    expect(latest!.polling).toBe(true);

    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });

    expect(confirmCalls).toBe(1);
    expect(statusCalls).toBe(1);
    expect(latest!.operation?.succeeded).toBe(true);
    expect(latest!.hasSubmitted).toBe(false);
    expect(latest!.feedback?.message).toContain('Đã tạo pull request nháp');
    expect(request.mock.calls.filter(([path]) => path === `${PREVIEWS_PATH}/${PREVIEW}/confirm`)).toHaveLength(1);
  });

  it('clears a lost confirm when status reports it was never accepted', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    let confirmCalls = 0;
    let statusCalls = 0;
    installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload();
      if (path === `${PREVIEWS_PATH}/${PREVIEW}/confirm` && init?.method === 'POST') {
        confirmCalls += 1;
        throw new ApiError('timeout', 0, undefined, true);
      }
      if (path === `${PREVIEWS_PATH}/${PREVIEW}/status`) {
        statusCalls += 1;
        throw new ApiError('not found', 404, { status: 404, code: 'DRAFT_PR_NOT_FOUND' });
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    await act(async () => { await latest!.startPreview(); });
    await act(async () => { await latest!.confirmPreview(); });
    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });

    expect(confirmCalls).toBe(1);
    expect(statusCalls).toBe(1);
    expect(latest!.hasSubmitted).toBe(false);
    expect(latest!.operation).toBeNull();
    expect(latest!.feedback?.message).toContain('Không tìm thấy thao tác xuất bản');
  });

  it('allows a safe preview retry after a lost preview response without publishing', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    let createCalls = 0;
    let confirmCalls = 0;
    installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') {
        createCalls += 1;
        if (createCalls === 1) throw new ApiError('timeout', 0, undefined, true);
        return previewPayload();
      }
      if (path === `${PREVIEWS_PATH}/${PREVIEW}/confirm`) {
        confirmCalls += 1;
        throw new Error('confirm must not be called');
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    await act(async () => { await latest!.startPreview(); });

    expect(createCalls).toBe(1);
    expect(latest!.preview).toBeNull();
    expect(latest!.canStartPreview).toBe(true);
    expect(latest!.feedback?.message).toContain('có thể thử lại');

    await act(async () => { await latest!.startPreview(); });

    expect(createCalls).toBe(2);
    expect(latest!.preview?.id).toBe(PREVIEW);
    expect(latest!.hasSubmitted).toBe(false);
    expect(confirmCalls).toBe(0);
  });

  it('aborts and ignores late responses when the session or actor scope changes', async () => {
    let resolveActivity!: (value: unknown) => void;
    let seenSignal: AbortSignal | undefined;
    const request = installRequest(async (path, init) => {
      if (path === ACTIVITY_PATH) {
        seenSignal = init?.signal;
        return new Promise((resolve) => { resolveActivity = resolve; });
      }
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();

    let action!: Promise<void>;
    await act(async () => {
      action = latest!.startPreview();
      await Promise.resolve();
    });
    expect(seenSignal?.aborted).toBe(false);

    authValue = makeAuth(request, null, 2);
    await act(async () => {
      root?.render(<Harness />);
      await Promise.resolve();
    });

    expect(seenSignal?.aborted).toBe(true);
    await act(async () => {
      resolveActivity(activityPayload());
      await action;
    });

    expect(latest!.preview).toBeNull();
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH]);
  });
});
