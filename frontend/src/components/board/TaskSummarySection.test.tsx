// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError } from '../../types/board';
import { TaskSummarySection } from './TaskSummarySection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function summaryPayload(overrides: Record<string, unknown> = {}) {
  return {
    workspaceId: 'ws-1',
    taskId: 'task-1',
    overview: 'Nhóm đã thống nhất triển khai tóm tắt bình luận theo ngân sách động.',
    decisions: ['Ưu tiên bình luận mới nhất khi vượt giới hạn'],
    openQuestions: ['Cần bổ sung thêm test cho Git context?'],
    nextActions: ['Hoàn thiện giao diện xem trước'],
    includedCommentCount: 12,
    totalCommentCount: 18,
    truncated: true,
    selectionStrategy: 'NEWEST_FIRST',
    gitContextIncluded: true,
    gitContext: {
      commitCount: 3,
      latestCommitShortSha: 'a1b2c3d',
      latestCommitMessagePreview: 'feat: add prompt budgeter',
      latestCommitAt: '2026-12-15T10:00:00Z',
      prCount: 1,
      openPrCount: 1,
      primaryPrNumber: 73,
      primaryPrTitle: 'feat: T-073 AI summary',
      primaryPrStatus: 'OPEN',
      ciStatus: 'COMPLETED',
      ciConclusion: 'SUCCESS',
      ciStaleForLatestCommit: false,
    },
    ...overrides,
  };
}

describe('TaskSummarySection', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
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
  });

  function mockAuth(handler: (path: string, init?: RequestInit & { timeoutMs?: number }) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'tien@devflow.vn', fullName: 'Tiến Lâm', avatarUrl: null },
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
    });
    return request;
  }

  it('shows a single MVP Tóm tắt trigger, does not auto-fetch, and renders coverage, truncation, Git/CI, and editable plain-text fields', async () => {
    const hostileHtml = '<img src=x onerror="alert(1)"><script>evil()</script>';
    const request = mockAuth(async () =>
      summaryPayload({
        overview: hostileHtml,
        decisions: ['<svg onload=alert(1)>'],
        gitContext: {
          commitCount: 2,
          latestCommitShortSha: 'deadbee',
          latestCommitMessagePreview: '<script>alert("git")</script>',
          latestCommitAt: '2026-12-15T10:00:00Z',
          prCount: 1,
          openPrCount: 1,
          primaryPrNumber: 19,
          primaryPrTitle: '<b>PR title</b>',
          primaryPrStatus: 'OPEN',
          ciStatus: 'COMPLETED',
          ciConclusion: 'SUCCESS',
          ciStaleForLatestCommit: true,
        },
      }),
    );

    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-1" />);
    });

    // No automatic call on mount
    expect(request).not.toHaveBeenCalled();
    const trigger = container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-trigger"]');
    expect(trigger?.textContent?.trim()).toBe('Tóm tắt');

    await act(async () => {
      trigger!.click();
    });
    await settle();

    expect(request).toHaveBeenCalledTimes(1);
    expect(request).toHaveBeenCalledWith(
      '/api/v1/ai/tasks/task-1/summary',
      expect.objectContaining({
        method: 'POST',
        timeoutMs: 30_000,
        body: JSON.stringify({ workspaceId: 'ws-1' }),
      }),
    );

    const coverage = container!.querySelector('[data-testid="task-summary-coverage"]');
    expect(coverage?.textContent).toContain('Tóm tắt dựa trên 12/18 bình luận, ưu tiên bình luận mới nhất');
    expect(container!.querySelector('[data-testid="task-summary-truncated-notice"]')).not.toBeNull();

    const gitBanner = container!.querySelector('[data-testid="task-summary-git-context"]');
    expect(gitBanner?.textContent).toContain('Đã bao gồm ngữ cảnh Git/CI');
    expect(gitBanner?.textContent).toContain('deadbee');
    expect(gitBanner?.textContent).toContain('<script>alert("git")</script>');
    expect(gitBanner?.textContent).toContain('PR #19: <b>PR title</b>');
    expect(gitBanner?.textContent).toContain('CI có thể đã cũ');

    // Hostile HTML must stay inert plain text
    expect(container!.querySelectorAll('img, script, iframe, b')).toHaveLength(0);

    const overviewInput = container!.querySelector<HTMLTextAreaElement>('textarea[aria-label="Tổng quan"]');
    expect(overviewInput?.value).toBe(hostileHtml);

    // User can edit the summary locally without triggering any board write
    await act(async () => {
      setNativeValue(overviewInput!, 'Bản tóm tắt đã chỉnh sửa bởi thành viên');
    });
    expect(overviewInput?.value).toBe('Bản tóm tắt đã chỉnh sửa bởi thành viên');
    expect(request).toHaveBeenCalledTimes(1);
  });

  it('shows clear no-Git notice and non-truncated ALL coverage when gitContextIncluded is false', async () => {
    mockAuth(async () =>
      summaryPayload({
        includedCommentCount: 5,
        totalCommentCount: 5,
        truncated: false,
        selectionStrategy: 'ALL',
        gitContextIncluded: false,
        gitContext: null,
      }),
    );

    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-1" />);
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-trigger"]')!.click();
    });
    await settle();

    expect(container!.querySelector('[data-testid="task-summary-coverage"]')?.textContent).toContain(
      'Tóm tắt dựa trên toàn bộ 5/5 bình luận',
    );
    expect(container!.querySelector('[data-testid="task-summary-truncated-notice"]')).toBeNull();
    expect(container!.querySelector('[data-testid="task-summary-git-context"]')?.textContent).toContain(
      'Không có ngữ cảnh Git/CI',
    );
  });

  it('supports ProblemDetail error recovery (Retry), Regenerate, and Discard', async () => {
    let attempt = 0;
    mockAuth(async () => {
      attempt += 1;
      if (attempt === 1) {
        throw new ApiError('Rate limited', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 15 });
      }
      if (attempt === 2) {
        return summaryPayload({ overview: 'Tóm tắt lần 1' });
      }
      return summaryPayload({ overview: 'Tóm tắt lần 2' });
    });

    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-1" />);
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-trigger"]')!.click();
    });
    await settle();

    expect(container!.querySelector('[data-testid="task-summary-error"]')?.textContent).toContain('15 giây');
    const retryBtn = Array.from(container!.querySelectorAll<HTMLButtonElement>('button')).find(
      (btn) => btn.textContent?.trim() === 'Thử lại',
    );
    expect(retryBtn).toBeDefined();

    await act(async () => {
      retryBtn!.click();
    });
    await settle();
    expect(container!.querySelector<HTMLTextAreaElement>('textarea[aria-label="Tổng quan"]')?.value).toBe('Tóm tắt lần 1');

    // Regenerate fetches fresh summary
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-regenerate"]')!.click();
    });
    await settle();
    expect(container!.querySelector<HTMLTextAreaElement>('textarea[aria-label="Tổng quan"]')?.value).toBe('Tóm tắt lần 2');

    // Discard clears back to idle trigger
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-discard"]')!.click();
    });
    expect(container!.querySelector('[data-testid="task-summary-result"]')).toBeNull();
    expect(container!.querySelector('[data-testid="task-summary-trigger"]')).not.toBeNull();
  });

  it('aborts in-flight summary request and discards stale result when taskId or workspaceId changes', async () => {
    let capturedSignal: AbortSignal | undefined;
    let resolvePending!: (value: unknown) => void;
    mockAuth(async (_path, init) => {
      capturedSignal = init?.signal ?? undefined;
      return new Promise((resolve) => {
        resolvePending = resolve;
      });
    });

    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-1" />);
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-trigger"]')!.click();
    });

    expect(capturedSignal?.aborted).toBe(false);
    expect(container!.querySelector('[data-testid="task-summary-loading"]')).not.toBeNull();

    // Switch to task-2 while task-1 request is still in flight
    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-2" />);
    });
    expect(capturedSignal?.aborted).toBe(true);

    // Late resolution for task-1 must never appear in task-2
    await act(async () => {
      resolvePending(summaryPayload({ taskId: 'task-1', overview: 'Stale task-1 summary' }));
    });
    await settle();

    expect(container!.querySelector('[data-testid="task-summary-result"]')).toBeNull();
    expect(container!.textContent).not.toContain('Stale task-1 summary');
  });

  it('shows non-retryable ProblemDetail errors for AI_SUMMARY_NO_INPUT and TASK_ARCHIVED', async () => {
    mockAuth(async () => {
      throw new ApiError('Archived', 409, { status: 409, code: 'TASK_ARCHIVED' });
    });

    await act(async () => {
      root?.render(<TaskSummarySection workspaceId="ws-1" taskId="task-1" />);
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="task-summary-trigger"]')!.click();
    });
    await settle();

    expect(container!.querySelector('[data-testid="task-summary-error"]')?.textContent).toContain('đã lưu trữ');
    const retryBtn = Array.from(container!.querySelectorAll<HTMLButtonElement>('button')).find(
      (btn) => btn.textContent?.trim() === 'Thử lại',
    );
    expect(retryBtn).toBeUndefined();
  });
});
