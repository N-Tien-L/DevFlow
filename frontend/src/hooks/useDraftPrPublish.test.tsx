// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { ApiError, type UserSummary } from '../types/board';
import { useDraftPr } from './useDraftPr';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const BOARD = '22222222-2222-4222-8222-222222222222';
const TASK = '33333333-3333-4333-8333-333333333333';
const REPO = '44444444-4444-4444-8444-444444444444';
const PIPELINE = '55555555-5555-4555-8555-555555555555';
const PREVIEW = '66666666-6666-4666-8666-666666666666';
const OPERATION = '77777777-7777-4777-8777-777777777777';
const ACTOR = '88888888-8888-4888-8888-888888888888';
const DIGEST = 'c'.repeat(64);

const ACTIVITY_PATH = `/api/v1/gitci/workspaces/${WS}/tasks/${TASK}/activity?commitsLimit=20&prsLimit=20&ciRunsLimit=10`;
const PREVIEWS_PATH = `/api/v1/gitci/tasks/${TASK}/draft-pr-previews`;
const LATEST_PATH = `${PREVIEWS_PATH}/latest`;
const CONFIRM_PATH = `${PREVIEWS_PATH}/${PREVIEW}/confirm`;
const CANCEL_PATH = `${PREVIEWS_PATH}/${PREVIEW}/cancel`;
const STATUS_PATH = `${PREVIEWS_PATH}/${PREVIEW}/status`;
const RESUME_PATH = `${PREVIEWS_PATH}/${PREVIEW}/resume`;

const USER: UserSummary = { id: ACTOR, email: 'member@example.invalid', fullName: 'Thành viên', avatarUrl: null };
type RequestInitLite = { method?: string; body?: string; signal?: AbortSignal };
type Handler = (path: string, init?: RequestInitLite) => Promise<unknown>;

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
      failureId: null,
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
    diff: '--- a/src/file.ts\n+++ b/src/file.ts\n',
    files: ['src/file.ts'],
    branch: 'draft/fix-file',
    baseSha: 'b'.repeat(40),
    expiresAt: new Date(Date.now() + 15 * 60_000).toISOString(),
    ...overrides,
  };
}

function view(overrides: Record<string, unknown> = {}) {
  return {
    operationId: OPERATION,
    previewId: PREVIEW,
    stage: 'COMMIT_PENDING',
    pullRequestNumber: null,
    pullRequestUrl: null,
    succeeded: false,
    ...overrides,
  };
}

function successView() {
  return view({
    stage: 'SUCCEEDED',
    pullRequestNumber: 12,
    pullRequestUrl: 'https://github.com/acme/app/pull/12',
    succeeded: true,
  });
}

function reconcileView() {
  return view({ stage: 'RECONCILIATION_REQUIRED' });
}

describe('useDraftPr publish workflow', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let latest: ReturnType<typeof useDraftPr> | null = null;
  let authValue: ReturnType<typeof authModule.useAuth>;
  const navigate = vi.fn();

  function Harness() {
    latest = useDraftPr(WS, TASK, { navigate });
    return null;
  }

  async function mount() {
    await act(async () => {
      root?.render(<Harness />);
      await Promise.resolve();
    });
  }

  function installRequest(handler: Handler) {
    const request = vi.fn(handler);
    authValue = makeAuth(request);
    return request;
  }

  function basePreviewHandler(extra: Handler): Handler {
    return async (path, init) => {
      if (path === LATEST_PATH) return undefined;
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload();
      return extra(path, init);
    };
  }

  async function createPreview() {
    await mount();
    await act(async () => {
      await latest!.startPreview();
    });
    expect(latest!.preview).not.toBeNull();
  }

  beforeEach(() => {
    window.history.replaceState({}, '', `/boards/${BOARD}?task=${TASK}`);
    window.sessionStorage.clear();
    window.localStorage.clear();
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
  });

  it('loads a resumable operation without taking a write lease and requires a fresh status and explicit resume', async () => {
    const safe = view({ stage: 'REF_READY' });
    const request = installRequest(async (path, init) => {
      if (path === LATEST_PATH) return {
        ...safe, digest: DIGEST, expiresAt: new Date(Date.now() + 60_000).toISOString(),
      };
      if (path === STATUS_PATH) return safe;
      if (path === RESUME_PATH && init?.method === 'POST') return successView();
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    expect(latest!.operation?.stage).toBe('REF_READY');
    expect(latest!.preview).toBeNull();
    expect(latest!.canResume).toBe(false);
    await act(async () => { await latest!.resumePublish(); });
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(true);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, STATUS_PATH]);
    await act(async () => { await latest!.resumePublish(); });
    expect(request.mock.calls[2][1]?.body).toBe(JSON.stringify({ digest: DIGEST }));
    expect(latest!.operation?.succeeded).toBe(true);
  });

  it('checks again when reopening races with admission and only an unsubmitted handle is visible', async () => {
    let resolveLookup!: (value: unknown) => void;
    let reads = 0;
    const expiresAt = new Date(Date.now() + 60_000).toISOString();
    const request = installRequest(async (path) => {
      if (path !== LATEST_PATH) throw new Error(`Unexpected path: ${path}`);
      if (++reads === 1) return new Promise((resolve) => { resolveLookup = resolve; });
      return { ...reconcileView(), digest: DIGEST, expiresAt };
    });
    await mount();
    await act(async () => { await latest!.startPreview(); });
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
    await act(async () => {
      resolveLookup({
        previewId: PREVIEW, operationId: null, stage: null, succeeded: false,
        pullRequestNumber: null, pullRequestUrl: null, digest: null, expiresAt,
      });
    });
    expect(latest!.preview).toBeNull();
    expect(latest!.hasSubmitted).toBe(false);
    await act(async () => { await latest!.checkLatest(); });
    expect(latest!.operation?.stage).toBe('RECONCILIATION_REQUIRED');
    expect(latest!.canResume).toBe(false);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, LATEST_PATH]);
  });

  it('checks an expired recovered operation at a restartable stage without permitting resume', async () => {
    const safe = view({ stage: 'REF_READY' });
    const request = installRequest(async (path) => {
      if (path === LATEST_PATH) return { ...safe, digest: null, expiresAt: '2025-01-01T00:00:00Z' };
      if (path === STATUS_PATH) return safe;
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    expect(latest!.previewExpired).toBe(true);
    expect(latest!.canCheckStatus).toBe(true);
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(false);
    await act(async () => { await latest!.resumePublish(); });
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, STATUS_PATH]);
  });

  it('restores an expired no-effect operation, keeps it inspectable and opens a fresh preview without replay', async () => {
    const nextId = 'bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb';
    const rejected = view({ stage: 'CLAIMED' });
    const request = installRequest(async (path, init) => {
      if (path === LATEST_PATH) return {
        ...rejected,
        digest: null,
        expiresAt: '2025-01-01T00:00:00Z',
        canStartNewPreview: true,
        resolutionRequired: false,
        priorOperation: null,
      };
      if (path === STATUS_PATH) return { ...rejected, canStartNewPreview: true };
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload({ id: nextId });
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();

    expect(latest!.operation?.stage).toBe('CLAIMED');
    expect(latest!.previewExpired).toBe(true);
    expect(latest!.hasSubmitted).toBe(false);
    expect(latest!.canStartPreview).toBe(true);
    expect(latest!.canCheckStatus).toBe(true);
    expect(latest!.showResume).toBe(false);

    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.operation?.stage).toBe('CLAIMED');

    await act(async () => { await latest!.startPreview(); });
    expect(latest!.preview?.id).toBe(nextId);
    expect(latest!.operation).toBeNull();
    expect(latest!.priorOperation?.stage).toBe('CLAIMED');
    expect(latest!.hasSubmitted).toBe(false);
    expect(latest!.canCheckStatus).toBe(true);
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(0);
    expect(request.mock.calls.filter(([path, init]) =>
      path === PREVIEWS_PATH && init?.method === 'POST')).toHaveLength(1);
    expect(request.mock.calls.map(([path]) => path)).toEqual([
      LATEST_PATH, STATUS_PATH, ACTIVITY_PATH, PREVIEWS_PATH,
    ]);
  });

  it('keeps a verified result available until the requester explicitly creates a fresh review', async () => {
    const nextId = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
    const request = installRequest(async (path, init) => {
      if (path === LATEST_PATH) return {
        ...successView(), digest: null, expiresAt: '2025-01-01T00:00:00Z',
      };
      if (path === ACTIVITY_PATH) return activityPayload();
      if (path === PREVIEWS_PATH && init?.method === 'POST') return previewPayload({ id: nextId });
      throw new Error(`Unexpected path: ${path}`);
    });
    await mount();
    expect(latest!.operation?.succeeded).toBe(true);
    expect(latest!.canStartPreview).toBe(true);
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
    await act(async () => { await latest!.startPreview(); });
    expect(latest!.preview?.id).toBe(nextId);
    expect(latest!.operation).toBeNull();
    expect(request.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH, ACTIVITY_PATH, PREVIEWS_PATH]);
  });

  it('ignores a previous actor’s late recovery result and clears a visible result on another actor change', async () => {
    let resolveFirst!: (value: unknown) => void;
    const oldRequest = installRequest(async () => new Promise((resolve) => { resolveFirst = resolve; }));
    await mount();
    const staleStart = latest!.startPreview;
    const recovery = { ...successView(), digest: null, expiresAt: '2025-01-01T00:00:00Z' };
    const newRequest = installRequest(async (path) => path === LATEST_PATH ? {
      ...recovery, pullRequestUrl: 'https://github.com/other/app/pull/12',
    } : undefined);
    authValue = { ...authValue, user: { ...USER, id: PIPELINE }, sessionGeneration: 2 };
    await mount();
    expect(oldRequest.mock.calls[0]?.[1]?.signal?.aborted).toBe(true);
    await act(async () => {
      resolveFirst(recovery);
      await staleStart();
    });
    expect(latest!.operation?.pullRequestUrl).toBe('https://github.com/other/app/pull/12');
    expect(newRequest.mock.calls.map(([path]) => path)).toEqual([LATEST_PATH]);
    installRequest(async () => undefined);
    authValue = { ...authValue, user: { ...USER, id: BOARD }, sessionGeneration: 3 };
    await mount();
    expect(latest!.operation).toBeNull();
    expect(latest!.hasSubmitted).toBe(false);
  });

  it('prevents double submission and sends only the reviewed digest', async () => {
    let confirmCalls = 0;
    let confirmBody = '';
    let resolveConfirm!: (value: unknown) => void;
    installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        confirmCalls += 1;
        confirmBody = String(init.body);
        return new Promise((resolve) => { resolveConfirm = resolve; });
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    let first!: Promise<void>;
    await act(async () => {
      first = latest!.confirmPreview();
      void latest!.confirmPreview();
      await Promise.resolve();
    });

    expect(confirmCalls).toBe(1);
    expect(JSON.parse(confirmBody)).toEqual({ digest: DIGEST });

    await act(async () => {
      resolveConfirm(successView());
      await first;
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.operation?.succeeded).toBe(true);
    expect(latest!.operation?.pullRequestUrl).toBe('https://github.com/acme/app/pull/12');
  });

  it('clears a stale preview without publishing', async () => {
    installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        throw new ApiError('stale', 409, { status: 409, code: 'DRAFT_PREVIEW_STALE' });
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    await act(async () => {
      await latest!.confirmPreview();
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.operation).toBeNull();
    expect(latest!.feedback?.message).toContain('đã cũ hoặc hết hạn');
  });

  it('keeps a provider-rejected operation recoverable instead of treating the patch as unusable', async () => {
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        throw new ApiError('provider rejected', 409, {
          status: 409,
          code: 'DRAFT_PR_PROVIDER_REJECTED',
        });
      }
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') {
        return view({ stage: 'RECONCILIATION_REQUIRED' });
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    await act(async () => { await latest!.confirmPreview(); });
    expect(latest!.preview).toBeNull();
    expect(latest!.hasSubmitted).toBe(true);
    expect(latest!.canCheckStatus).toBe(true);
    expect(latest!.feedback?.message).not.toContain('bản vá dùng được');

    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.operation?.stage).toBe('RECONCILIATION_REQUIRED');
    expect(request.mock.calls.filter(([path]) => path === CONFIRM_PATH)).toHaveLength(1);
  });

  it('blocks repeated confirmation after a provider 429 and reads the admitted operation before offering resume', async () => {
    vi.useFakeTimers();
    const request = installRequest(basePreviewHandler(async (path) => {
      if (path === CONFIRM_PATH) {
        throw new ApiError('provider limited', 429, { status: 429, code: 'GITHUB_APP_RATE_LIMITED' });
      }
      if (path === STATUS_PATH) return view({ stage: 'TREE_READY' });
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    const confirm = latest!.confirmPreview;
    await act(async () => { await confirm(); });
    expect(latest!.preview).toBeNull();
    expect(latest!.canCheckStatus).toBe(false);
    await act(async () => { await vi.advanceTimersByTimeAsync(10_100); });
    await act(async () => { await confirm(); });
    expect(request.mock.calls.filter(([path]) => path === CONFIRM_PATH)).toHaveLength(1);
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(true);
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(0);
  });

  it('does not auto-replay an uncertain confirmation and recovers through explicit status', async () => {
    let statusCalls = 0;
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') {
        throw new ApiError('timeout', 0, undefined, true);
      }
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') {
        statusCalls += 1;
        return successView();
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    await act(async () => {
      await latest!.confirmPreview();
    });

    expect(latest!.hasSubmitted).toBe(true);
    expect(latest!.operation).toBeNull();
    expect(latest!.feedback?.message).toContain('Không tự động gửi lại');
    expect(request.mock.calls.filter(([path]) => path === CONFIRM_PATH)).toHaveLength(1);

    await act(async () => {
      await latest!.checkStatus();
    });

    expect(statusCalls).toBe(1);
    expect(latest!.operation?.succeeded).toBe(true);
    expect(latest!.hasSubmitted).toBe(false);
  });

  it.each(['CLAIMED', 'TREE_READY', 'COMMIT_READY', 'REF_READY'])(
    'allows explicit resume from %s only after reading status',
    async (stage) => {
      const resumeBodies: string[] = [];
      const request = installRequest(basePreviewHandler(async (path, init) => {
        if (path === CONFIRM_PATH && init?.method === 'POST') return view({ stage });
        if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return view({ stage });
        if (path === RESUME_PATH && init?.method === 'POST') {
          resumeBodies.push(String(init.body));
          return successView();
        }
        throw new Error(`Unexpected path: ${path}`);
      }));
      await createPreview();

      await act(async () => { await latest!.confirmPreview(); });
      expect(latest!.canResume).toBe(false);
      await act(async () => { await latest!.resumePublish(); });
      expect(resumeBodies).toHaveLength(0);

      await act(async () => { await latest!.checkStatus(); });
      expect(request.mock.calls.filter(([path]) => path === STATUS_PATH)).toHaveLength(1);
      expect(latest!.canResume).toBe(true);
      expect(resumeBodies).toHaveLength(0);

      await act(async () => { await latest!.resumePublish(); });
      expect(resumeBodies.map((body) => JSON.parse(body))).toEqual([{ digest: DIGEST }]);
      expect(latest!.operation?.succeeded).toBe(true);
    },
  );

  it('allows resume after bounded automatic status reads when the last stage is safe', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') return view({ stage: 'CLAIMED' });
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return view({ stage: 'TREE_READY' });
      if (path === RESUME_PATH && init?.method === 'POST') return successView();
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    await act(async () => { await latest!.confirmPreview(); });
    expect(latest!.polling).toBe(true);

    await act(async () => { await vi.advanceTimersByTimeAsync(2_100); });
    expect(latest!.canResume).toBe(false);
    for (let index = 0; index < 8; index += 1) {
      await act(async () => { await vi.advanceTimersByTimeAsync(2_100); });
    }

    expect(request.mock.calls.filter(([path]) => path === STATUS_PATH)).toHaveLength(8);
    expect(latest!.polling).toBe(false);
    expect(latest!.operation?.stage).toBe('TREE_READY');
    expect(latest!.canResume).toBe(true);
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(0);

    await act(async () => { await latest!.resumePublish(); });
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(1);
    expect(latest!.operation?.succeeded).toBe(true);
  });

  it('does not offer resume when status reports reconciliation without a verified PR', async () => {
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') return reconcileView();
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return reconcileView();
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    await act(async () => { await latest!.confirmPreview(); });
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(false);
    await act(async () => { await latest!.resumePublish(); });
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(0);
  });

  it('requires a fresh read after an uncertain resume and rejects a stale resume callback', async () => {
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') return view({ stage: 'REF_READY' });
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return view({ stage: 'REF_READY' });
      if (path === RESUME_PATH && init?.method === 'POST') {
        throw new ApiError('timeout', 0, undefined, true);
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    await act(async () => { await latest!.confirmPreview(); });
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(true);
    const resume = latest!.resumePublish;
    await act(async () => { await resume(); });
    expect(latest!.canResume).toBe(false);
    expect(latest!.feedback?.message).toContain('Không tự động gửi lại');
    await act(async () => { await resume(); });
    expect(request.mock.calls.filter(([path]) => path === RESUME_PATH)).toHaveLength(1);
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(true);
  });

  it('stops automatic status polling at the bound', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    let statusCalls = 0;
    installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') return view({ stage: 'CLAIMED' });
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') {
        statusCalls += 1;
        return view({ stage: 'PR_PENDING' });
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    await act(async () => {
      await latest!.confirmPreview();
    });

    for (let index = 0; index < 8; index += 1) {
      await act(async () => { await vi.advanceTimersByTimeAsync(2_100); });
    }

    expect(statusCalls).toBe(8);
    await act(async () => { await vi.advanceTimersByTimeAsync(2_100); });
    expect(latest!.polling).toBe(false);
    expect(latest!.feedback?.message).toContain('Chưa có kết quả cuối');

    await act(async () => { await vi.advanceTimersByTimeAsync(2_100); });
    expect(statusCalls).toBe(8);
  });

  it('handles cancellation ambiguity without claiming cancellation', async () => {
    installRequest(basePreviewHandler(async (path, init) => {
      if (path === CANCEL_PATH && init?.method === 'POST') {
        throw new ApiError('timeout', 0, undefined, true);
      }
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return successView();
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    await act(async () => {
      await latest!.cancelPreview();
    });

    expect(latest!.preview).toBeNull();
    expect(latest!.hasSubmitted).toBe(true);
    expect(latest!.feedback?.message).toContain('Chưa xác nhận được việc hủy');

    await act(async () => {
      await latest!.checkStatus();
    });
    expect(latest!.operation?.succeeded).toBe(true);
  });

  it('shows operation status when cancellation loses to admission', async () => {
    let finish!: (view: ReturnType<typeof successView>) => void;
    const status = new Promise<ReturnType<typeof successView>>((resolve) => { finish = resolve; });
    const request = installRequest(basePreviewHandler(async (path, init) => {
      if (path === CANCEL_PATH && init?.method === 'POST') {
        throw new ApiError('admitted', 409, { status: 409, code: 'DRAFT_PR_CONFLICT' });
      }
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return status;
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();

    let pending!: Promise<void>;
    await act(async () => {
      pending = latest!.cancelPreview();
    });

    expect(latest!.feedback?.message).toContain('đã được tiếp nhận');
    await act(async () => { finish(successView()); await pending; });
    expect(latest!.operation?.succeeded).toBe(true);
    expect(latest!.feedback?.message).not.toContain('Đã hủy bản xem trước');
    expect(request.mock.calls.some(([path]) => path === STATUS_PATH)).toBe(true);
  });

  it('blocks resume when preview expiry occurs during recovery', async () => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2025-01-01T00:00:00.000Z'));
    let resumeCalls = 0;
    installRequest(basePreviewHandler(async (path, init) => {
      if (path === CONFIRM_PATH && init?.method === 'POST') return view({ stage: 'REF_READY' });
      if (path === STATUS_PATH && (init?.method ?? 'GET') === 'GET') return view({ stage: 'REF_READY' });
      if (path === RESUME_PATH && init?.method === 'POST') {
        resumeCalls += 1;
        return successView();
      }
      throw new Error(`Unexpected path: ${path}`);
    }));
    await createPreview();
    await act(async () => { await latest!.confirmPreview(); });
    await act(async () => { await latest!.checkStatus(); });
    expect(latest!.canResume).toBe(true);
    await act(async () => { await vi.advanceTimersByTimeAsync(900_001); });
    expect(latest!.canResume).toBe(false);
    await act(async () => { await latest!.resumePublish(); });
    expect(resumeCalls).toBe(0);
  });
});
