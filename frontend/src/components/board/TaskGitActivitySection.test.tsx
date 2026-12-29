// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskDetail } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';
import { TaskGitActivitySection } from './TaskGitActivitySection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_ID = '11111111-1111-4111-8111-111111111111';
const TASK_ID = '22222222-2222-4222-8222-222222222222';
const REPO_ID = '33333333-3333-4333-8333-333333333333';
const OTHER_REPO_ID = '44444444-4444-4444-8444-444444444444';
const FAILURE_ID = '55555555-5555-4555-8555-555555555555';
const CLUSTER_ID = '66666666-6666-4666-8666-666666666666';
const LATEST_AT = '2026-12-14T10:11:12Z';
const SHA = 'c'.repeat(40);

const baseTask: TaskDetail = {
  id: TASK_ID,
  taskKey: 'T-026',
  boardId: 'board-1',
  workspaceId: WS_ID,
  columnId: 'col-1',
  title: 'Kiểm thử modal Git & CI',
  description: 'Mô tả ban đầu',
  priority: 'MEDIUM',
  assigneeId: null,
  dueDate: null,
  position: 0,
  statusCategory: 'IN_PROGRESS',
  labels: [],
  createdAt: '2026-11-27T08:00:00Z',
  updatedAt: '2026-11-27T08:00:00Z',
  version: 1,
  archived: false,
  archivedAt: null,
  archivedBy: null,
};

const sampleActivity = (ciStatus: 'FAILED' | 'SUCCESS') => ({
  workspaceId: WS_ID,
  taskId: TASK_ID,
  summary: null,
  totalCommits: 2,
  commits: [
    {
      sha: SHA,
      shortSha: 'ccccccc',
      messagePreview: 'fix: resolve lint error',
      url: `https://github.com/devflow/web/commit/${SHA}`,
      committedAt: '2026-11-27T09:00:00Z',
      repositoryName: 'devflow/web',
    },
  ],
  totalPullRequests: 1,
  pullRequests: [
    {
      prNumber: 77,
      title: 'T-026 Display Git badges',
      status: 'OPEN',
      url: 'https://github.com/devflow/web/pull/77',
      sourceBranch: 'feature/T-026',
      updatedAt: '2026-11-27T09:05:00Z',
      repositoryName: 'devflow/web',
    },
  ],
  totalCiRuns: 1,
  ciRuns: [
    {
      status: ciStatus,
      providerConclusion: ciStatus === 'FAILED' ? 'failure' : 'success',
      runId: '4001',
      runAttempt: 2,
      commitSha: SHA,
      repositoryId: REPO_ID,
      repositoryName: 'devflow/web',
      failureId: ciStatus === 'FAILED' ? FAILURE_ID : null,
      url: 'https://github.com/devflow/web/actions/runs/4001/attempts/2',
      startedAt: '2026-11-27T09:06:00Z',
      finishedAt: '2026-11-27T09:07:00Z',
    },
  ],
});

const sampleCluster = {
  clusterId: CLUSTER_ID,
  label: 'TypeError',
  count: 4,
  latestAt: LATEST_AT,
  method: 'VECTOR',
  similarity: 0.91,
  attempts: [{
    failureId: FAILURE_ID,
    runId: '4001',
    runAttempt: 2,
    occurredAt: LATEST_AT,
    method: 'STACK_HASH',
    similarity: null,
    rawLog: 'private excerpt',
  }],
};

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

describe('TaskGitActivitySection & TaskDetailModal live refresh', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() {
        this.setAttribute('open', '');
      };
    }
    if (!HTMLDialogElement.prototype.close) {
      HTMLDialogElement.prototype.close = function close() {
        this.removeAttribute('open');
      };
    }
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      completeOAuthLogin: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return request;
  }

  function button(text: string) {
    const match = Array.from(container?.querySelectorAll('button') ?? []).find((item) => item.textContent?.trim() === text);
    if (!match) throw new Error(`Missing button: ${text}`);
    return match;
  }

  it('renders commits, PRs, CI runs with safe GitHub links, handles errors and manual retry (UI-10)', async () => {
    let failFirst = true;
    mockAuth(async () => {
      if (failFirst) {
        failFirst = false;
        throw new ApiError('Temporary failure', 503);
      }
      return sampleActivity('FAILED');
    });

    await act(async () => {
      root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />);
    });
    await settle();

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Không tải được danh sách hoạt động Git/CI.');

    // Click retry -> renders full commit/PR/CI breakdown
    const retryBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.includes('Thử tải lại'));
    await act(async () => {
      retryBtn?.click();
    });
    await settle();

    const section = container?.querySelector('[data-testid="task-git-activity-section"]');
    expect(section?.textContent).toContain('Run #4001 (lần 2)');
    expect(section?.textContent).toContain('devflow/web#77');
    expect(section?.textContent).toContain('Commit (1/2)');
    expect(section?.textContent).toContain('CI lỗi');
    expect(section?.textContent).toContain('#77');
    expect(section?.textContent).toContain('ccccccc');

    const links = Array.from(section?.querySelectorAll('a') ?? []);
    expect(links).toHaveLength(3);
    for (const link of links) {
      expect(link.getAttribute('target')).toBe('_blank');
      expect(link.getAttribute('rel')).toBe('noopener noreferrer');
    }
  });

  it('refreshes Git & CI section on gitActivityRefreshVersion without clobbering unsaved task or comment drafts (UI-11)', async () => {
    let activityCalls = 0;
    mockAuth(async (path) => {
      if (path === `/api/v1/tasks/${TASK_ID}`) return baseTask;
      if (path.includes('/comments')) return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      if (path.includes('/members')) return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      if (path.includes('/gitci/') && path.includes('/activity')) {
        activityCalls += 1;
        return sampleActivity(activityCalls === 1 ? 'FAILED' : 'SUCCESS');
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(
        <TaskDetailModal
          taskId={TASK_ID}
          canEdit
          gitActivityRefreshVersion={0}
          onClose={vi.fn()}
          onSaved={vi.fn()}
        />,
      );
    });
    await settle();

    expect(container?.querySelector('[data-testid="task-git-activity-section"]')?.textContent).toContain('CI lỗi');

    // User starts typing unsaved edits in title and comment box
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const commentBox = container?.querySelector('textarea[placeholder*="Viết bình luận"]') as HTMLTextAreaElement;
    await act(async () => {
      setNativeValue(titleInput, 'Bản nháp tiêu đề chưa lưu');
      if (commentBox) setNativeValue(commentBox, 'Bình luận đang gõ dở');
    });

    // Realtime CARD_UPDATED(gitActivity) increments gitActivityRefreshVersion
    await act(async () => {
      root?.render(
        <TaskDetailModal
          taskId={TASK_ID}
          canEdit
          gitActivityRefreshVersion={1}
          onClose={vi.fn()}
          onSaved={vi.fn()}
        />,
      );
    });
    await settle();

    // Git & CI panel updated to CI đạt while unsaved drafts stay completely intact
    expect(container?.querySelector('[data-testid="task-git-activity-section"]')?.textContent).toContain('CI đạt');
    expect(titleInput.value).toBe('Bản nháp tiêu đề chưa lưu');
    if (commentBox) expect(commentBox.value).toBe('Bình luận đang gõ dở');
  });

  it('asks for more commits when the task has more than shown', async () => {
    const request = mockAuth(async () => sampleActivity('FAILED'));
    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    await act(async () => button('Xem thêm commit').click());
    expect(request.mock.calls.map(([path]) => new URLSearchParams(path.split('?')[1]).get('commitsLimit'))).toEqual(['20', '50']);
    expect(container?.textContent).not.toContain('Xem thêm commit');
  });

  it('passes AbortSignal on manual reload and displays retryAfterSeconds on 429', async () => {
    const signals: Array<AbortSignal | undefined> = [];
    let attempt = 0;
    mockAuth(async (_path, init) => {
      signals.push(init?.signal ?? undefined);
      attempt += 1;
      if (attempt === 1) {
        throw new ApiError('Rate limited', 429, { status: 429, detail: 'Slow down', retryAfterSeconds: 18 });
      }
      return new Promise(() => undefined);
    });

    await act(async () => {
      root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />);
    });
    await settle();

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('18 giây');

    const retryBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.includes('Thử tải lại'));
    await act(async () => {
      retryBtn?.click();
    });
    expect(signals).toHaveLength(2);
    expect(signals[1]).toBeInstanceOf(AbortSignal);
    expect(signals[1]?.aborted).toBe(false);

    // Unmounting aborts the manual reload request cleanly
    act(() => {
      root?.unmount();
      root = null;
    });
    expect(signals[1]?.aborted).toBe(true);
  });

  it('opens clusters on demand, shows latest occurrences and advances pages without showing log material', async () => {
    const request = mockAuth(async (path) => {
      if (path.includes('/activity?')) return sampleActivity('FAILED');
      const query = new URLSearchParams(path.split('?')[1]);
      expect(query.get('workspaceId')).toBe(WS_ID);
      expect(query.get('repositoryId')).toBe(REPO_ID);
      expect(query.get('size')).toBe('20');
      return query.get('page') === '0'
        ? { items: [sampleCluster], hasNext: true }
        : { items: [], hasNext: false };
    });

    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    expect(request).toHaveBeenCalledTimes(1);
    await act(async () => button('Xem nhóm lỗi devflow/web').click());

    const panel = () => container?.querySelector('[aria-label="Nhóm lỗi CI của devflow/web"]');
    expect(panel()?.textContent).toContain('TypeError');
    expect(panel()?.textContent).toContain('4 lần lỗi');
    expect(panel()?.querySelector('time')?.dateTime).toBe(LATEST_AT);
    expect(panel()?.textContent).toContain('91%');
    expect(panel()?.textContent).toContain('Run #4001 (lần 2)');
    expect(panel()?.textContent).toContain('Khớp mã băm');
    expect(panel()?.textContent).not.toContain('private excerpt');

    await act(async () => button('Trang sau').click());
    expect(panel()?.textContent).toContain('Trang 2');
    expect(panel()?.textContent).toContain('Trang này không còn nhóm lỗi CI.');
    expect(panel()?.textContent).not.toContain('TypeError');
    expect(button('Trang sau').disabled).toBe(true);
    await act(async () => button('Trang trước').click());
    expect(panel()?.textContent).toContain('TypeError');
  });

  it('submits eligible failures, handles pending and assigned replay, and does not poll', async () => {
    let submission = 0;
    const request = mockAuth(async (path) => {
      if (path.includes('/activity?')) {
        const activity = sampleActivity('FAILED');
        activity.ciRuns.push({ ...activity.ciRuns[0], runId: '4002', failureId: null });
        return activity;
      }
      if (path.endsWith('/clusters') || path.includes('/clusters?')) return { items: [], hasNext: false };
      submission += 1;
      return submission === 1
        ? { failureId: FAILURE_ID, status: 'PENDING' }
        : { failureId: FAILURE_ID, status: 'ASSIGNED', clusterId: CLUSTER_ID, method: 'STACK_HASH', similarity: null };
    });
    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    await act(async () => button('Xem nhóm lỗi devflow/web').click());
    expect(container?.textContent).toContain('Chưa có nhóm lỗi CI');
    expect(container?.querySelector('button[aria-label*="Gửi phân nhóm"][aria-label*="#4002"]')).toBeNull();

    await act(async () => button('Gửi phân nhóm').click());
    expect(container?.textContent).toContain('Đang chờ phân nhóm');
    await settle();
    expect(request).toHaveBeenCalledTimes(3);
    expect(request.mock.calls[2][0]).toBe('/api/v1/gitci/failures/cluster');
    expect(JSON.parse(String(request.mock.calls[2][1]?.body))).toEqual({
      workspaceId: WS_ID, repositoryId: REPO_ID, failureId: FAILURE_ID,
    });

    await act(async () => button('Kiểm tra trạng thái').click());
    expect(container?.textContent).toContain('Đã phân nhóm');
    expect(container?.textContent).toContain('Khớp mã băm');
  });

  it('honors list throttling and shows ineligible submission errors using localized copy', async () => {
    let listCalls = 0;
    mockAuth(async (path) => {
      if (path.includes('/activity?')) return sampleActivity('FAILED');
      if (path.includes('/clusters?')) {
        if (++listCalls === 1) throw new ApiError('Internal detail', 503);
        throw new ApiError('Internal detail', 429, { retryAfterSeconds: 18 });
      }
      throw new ApiError('Internal detail', 409);
    });
    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    await act(async () => button('Xem nhóm lỗi devflow/web').click());
    expect(container?.textContent).toContain('Không tải được nhóm lỗi CI.');
    await act(async () => button('Tải lại nhóm lỗi').click());
    expect(container?.textContent).toContain('18 giây');
    expect(button('Tải lại nhóm lỗi').disabled).toBe(true);
    await act(async () => button('Gửi phân nhóm').click());
    expect(container?.textContent).toContain('Lỗi CI này không đủ điều kiện phân nhóm.');
    expect(container?.textContent).not.toContain('Internal detail');
  });

  it('aborts old repository reads and submissions and ignores their late results', async () => {
    let resolveRead: (value: unknown) => void;
    let resolveWrite: (value: unknown) => void;
    const request = mockAuth(async (path) => {
      if (path.includes('/activity?')) {
        const activity = sampleActivity('FAILED');
        activity.ciRuns.push({
          ...activity.ciRuns[0], runId: '4002', repositoryName: 'devflow/api', repositoryId: OTHER_REPO_ID, failureId: null,
        });
        return activity;
      }
      if (path.includes(REPO_ID)) return new Promise((resolve) => { resolveRead = resolve; });
      if (path.endsWith('/cluster')) return new Promise((resolve) => { resolveWrite = resolve; });
      return { items: [], hasNext: false };
    });
    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    await act(async () => button('Xem nhóm lỗi devflow/web').click());
    expect(container?.textContent).toContain('Đang tải nhóm lỗi CI');
    await act(async () => button('Gửi phân nhóm').click());
    await act(async () => button('Xem nhóm lỗi devflow/api').click());
    expect(request.mock.calls[1][1]?.signal?.aborted).toBe(true);
    expect(request.mock.calls[2][1]?.signal?.aborted).toBe(true);
    await act(async () => {
      resolveRead({ items: [sampleCluster], hasNext: false });
      resolveWrite({ failureId: FAILURE_ID, status: 'PENDING' });
    });
    expect(container?.querySelector('[aria-label="Nhóm lỗi CI của devflow/api"]')).not.toBeNull();
    expect(container?.textContent).not.toContain('TypeError');
    expect(container?.textContent).not.toContain('Đang chờ phân nhóm');
  });

  it('keeps a pending result visible across mutation throttling and never retries automatically', async () => {
    vi.useFakeTimers();
    let submissions = 0;
    const request = mockAuth(async (path) => {
      if (path.includes('/activity?')) return sampleActivity('FAILED');
      if (path.includes('/clusters?')) return { items: [], hasNext: false };
      if (++submissions === 1) return { failureId: FAILURE_ID, status: 'PENDING' };
      throw new ApiError('Rate limited', 429, { retryAfterSeconds: 2 });
    });
    await act(async () => root?.render(<TaskGitActivitySection workspaceId={WS_ID} taskId={TASK_ID} />));
    await act(async () => button('Xem nhóm lỗi devflow/web').click());
    await act(async () => button('Gửi phân nhóm').click());
    await act(async () => button('Kiểm tra trạng thái').click());
    expect(container?.textContent).toContain('Đang chờ phân nhóm');
    expect(container?.textContent).toContain('2 giây');
    expect(button('Kiểm tra trạng thái').disabled).toBe(true);
    await act(async () => vi.advanceTimersByTimeAsync(2000));
    expect(button('Kiểm tra trạng thái').disabled).toBe(false);
    expect(request).toHaveBeenCalledTimes(4);
  });
});
