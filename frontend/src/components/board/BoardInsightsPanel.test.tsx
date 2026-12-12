// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import {
  ApiError,
  type BoardActivityPageResponse,
  type BoardProgressResponse,
  type WorkspaceMember,
} from '../../types/board';
import { DELETED_USER_ID } from '../../utils/activityFormat';
import { BoardInsightsPanel } from './BoardInsightsPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

const BOARD_ID = 'board-t052';

const sampleProgress = (days = 14): BoardProgressResponse => ({
  boardId: BOARD_ID,
  workspaceId: 'ws-1',
  generatedAt: '2026-12-06T08:00:00Z',
  windowDays: days,
  totalTasks: 8,
  doneTasks: 4,
  pendingTasks: 4,
  todoTasks: 2,
  inProgressTasks: 1,
  inReviewTasks: 1,
  overdueTasks: 1,
  unassignedTasks: 2,
  completionRatePercent: 50,
  columns: [
    { columnId: 'c1', name: 'To Do', statusCategory: 'TODO', taskCount: 2 },
    { columnId: 'c2', name: 'In Progress', statusCategory: 'IN_PROGRESS', taskCount: 1 },
    { columnId: 'c3', name: 'In Review', statusCategory: 'IN_REVIEW', taskCount: 1 },
    { columnId: 'c4', name: 'Done', statusCategory: 'DONE', taskCount: 4 },
  ],
  priorities: [
    { priority: 'URGENT', totalCount: 1, doneCount: 0, pendingCount: 1 },
    { priority: 'HIGH', totalCount: 3, doneCount: 2, pendingCount: 1 },
    { priority: 'MEDIUM', totalCount: 3, doneCount: 1, pendingCount: 2 },
    { priority: 'LOW', totalCount: 1, doneCount: 1, pendingCount: 0 },
  ],
  dailySeries: Array.from({ length: days }, (_, idx) => ({
    date: `2026-11-${String(10 + idx).padStart(2, '0')}`,
    createdCount: idx === days - 1 ? 3 : 0,
    completedCount: idx === days - 1 ? 2 : 0,
    gitAutoMovesCount: idx === days - 1 ? 1 : 0,
  })),
});

const sampleActivity: BoardActivityPageResponse = {
  items: [
    {
      id: 'act-1',
      action: 'MOVE',
      resourceType: 'TASK',
      resourceId: 'task-99',
      resourceLabel: 'T-052 · Progress Dashboard',
      actorId: null,
      cause: 'GIT',
      changedFields: ['columnId', 'position'],
      sourceColumnId: 'c2',
      sourceColumnName: 'In Progress',
      destinationColumnId: 'c3',
      destinationColumnName: 'In Review',
      commentId: null,
      commentOperation: null,
      createdAt: '2026-12-06T07:55:00Z',
    },
    {
      id: 'act-2',
      action: 'UPDATE',
      resourceType: 'TASK',
      resourceId: 'task-99',
      resourceLabel: 'T-052 · Progress Dashboard',
      actorId: 'user-1',
      cause: 'MANUAL',
      changedFields: ['title', 'priority'],
      sourceColumnId: null,
      sourceColumnName: null,
      destinationColumnId: null,
      destinationColumnName: null,
      commentId: null,
      commentOperation: null,
      createdAt: '2026-12-06T07:40:00Z',
    },
    {
      id: 'act-3',
      action: 'UPDATE',
      resourceType: 'TASK',
      resourceId: 'task-98',
      resourceLabel: 'T-051 · Cross-module check',
      actorId: DELETED_USER_ID,
      cause: 'MANUAL',
      changedFields: ['comments'],
      sourceColumnId: null,
      sourceColumnName: null,
      destinationColumnId: null,
      destinationColumnName: null,
      commentId: null,
      commentOperation: null,
      createdAt: '2026-12-06T07:30:00Z',
    },
  ],
  page: 0,
  size: 20,
  totalElements: 3,
  totalPages: 1,
};

describe('BoardInsightsPanel', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  const membersById = new Map<string, WorkspaceMember>([
    ['user-1', { userId: 'user-1', fullName: 'Xuân Lê', avatarUrl: null }],
  ]);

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

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Xuân Lê', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn(handler) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  it('renders progress KPIs, SVG chart, window switching, and clickable board activity feed', async () => {
    const requestedPaths: string[] = [];
    const onSelectTask = vi.fn();

    mockAuth(async (path) => {
      requestedPaths.push(path);
      if (path.includes('/progress?days=30')) return sampleProgress(30);
      if (path.includes('/progress')) return sampleProgress(14);
      if (path.includes('/activity')) return sampleActivity;
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <BoardInsightsPanel
          boardId={BOARD_ID}
          boardName="Sprint Board"
          membersById={membersById}
          refreshVersion={0}
          onSelectTask={onSelectTask}
          onClose={vi.fn()}
        />,
      );
    });
    await settle();

    const panel = container?.querySelector('[data-testid="board-insights-panel"]');
    expect(panel?.textContent).toContain('50%');
    expect(panel?.textContent).toContain('(4/8)');
    expect(panel?.textContent).toContain('quá hạn');
    expect(panel?.querySelector('svg[role="img"]')).not.toBeNull();

    // Switch window to 30 days
    const btn30 = Array.from(panel?.querySelectorAll('button') ?? []).find((b) => b.textContent?.trim() === '30 ngày');
    await act(async () => { btn30?.click(); });
    await settle();
    expect(requestedPaths.some((p) => p.includes('/progress?days=30'))).toBe(true);
    expect(panel?.textContent).toContain('30 ngày');

    // Switch to Activity tab
    const activityTab = Array.from(panel?.querySelectorAll<HTMLButtonElement>('button[role="tab"]') ?? [])
      .find((b) => b.textContent?.includes('Lịch sử hoạt động'));
    await act(async () => { activityTab?.click(); });
    await settle();

    expect(panel?.textContent).toContain('Tự động hóa Git');
    expect(panel?.textContent).toContain('In Progress -> In Review');
    expect(panel?.textContent).toContain('Xuân Lê');
    expect(panel?.textContent).toContain('Người dùng đã xóa');

    // Click task pill opens TaskDetailModal
    const taskBtn = Array.from(panel?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('T-052 · Progress Dashboard'));
    await act(async () => { taskBtn?.click(); });
    expect(onSelectTask).toHaveBeenCalledWith('task-99');
  });

  it('surfaces retryAfterSeconds on 429 and aborts in-flight fetch on unmount', async () => {
    const signals: Array<AbortSignal | undefined> = [];
    mockAuth(async (_path, init) => {
      signals.push(init?.signal ?? undefined);
      throw new ApiError('Rate limited', 429, { status: 429, retryAfterSeconds: 25 });
    });

    await act(async () => {
      root?.render(
        <BoardInsightsPanel
          boardId={BOARD_ID}
          boardName="Sprint Board"
          membersById={membersById}
          refreshVersion={0}
          onSelectTask={vi.fn()}
          onClose={vi.fn()}
        />,
      );
    });
    await settle();

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('25 giây');
    expect(signals[0]).toBeDefined();

    act(() => root?.unmount());
    root = null;
    expect(signals[0]?.aborted).toBe(true);
  });
});
