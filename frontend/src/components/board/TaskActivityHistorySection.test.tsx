// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import type { BoardActivityPageResponse, WorkspaceMember } from '../../types/board';
import { DELETED_USER_ID } from '../../utils/activityFormat';
import { TaskActivityHistorySection } from './TaskActivityHistorySection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

describe('TaskActivityHistorySection', () => {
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

  it('renders task timeline with GIT, manual, deleted actors and loads next page', async () => {
    const page0: BoardActivityPageResponse = {
      items: [
        {
          id: 't-act-1',
          action: 'MOVE',
          resourceType: 'TASK',
          resourceId: 'task-1',
          resourceLabel: 'T-052 · History',
          actorId: null,
          cause: 'GIT',
          changedFields: ['columnId', 'position'],
          sourceColumnId: 'c1',
          sourceColumnName: 'To Do',
          destinationColumnId: 'c2',
          destinationColumnName: 'In Progress',
          commentId: null,
          commentOperation: null,
          createdAt: '2026-12-06T07:50:00Z',
        },
        {
          id: 't-act-2',
          action: 'UPDATE',
          resourceType: 'TASK',
          resourceId: 'task-1',
          resourceLabel: 'T-052 · History',
          actorId: 'user-1',
          cause: 'MANUAL',
          changedFields: ['title', 'dueDate'],
          sourceColumnId: null,
          sourceColumnName: null,
          destinationColumnId: null,
          destinationColumnName: null,
          commentId: null,
          commentOperation: null,
          createdAt: '2026-12-06T07:45:00Z',
        },
      ],
      page: 0,
      size: 10,
      totalElements: 3,
      totalPages: 2,
    };

    const page1: BoardActivityPageResponse = {
      items: [
        {
          id: 't-act-3',
          action: 'CREATE',
          resourceType: 'TASK',
          resourceId: 'task-1',
          resourceLabel: 'T-052 · History',
          actorId: DELETED_USER_ID,
          cause: 'MANUAL',
          changedFields: ['title'],
          sourceColumnId: null,
          sourceColumnName: null,
          destinationColumnId: null,
          destinationColumnName: null,
          commentId: null,
          commentOperation: null,
          createdAt: '2026-12-06T07:00:00Z',
        },
      ],
      page: 1,
      size: 10,
      totalElements: 3,
      totalPages: 2,
    };

    const signals: Array<AbortSignal | undefined> = [];
    mockAuth(async (path, init) => {
      signals.push(init?.signal ?? undefined);
      if (path.includes('page=1')) return page1;
      return page0;
    });

    await act(async () => {
      root?.render(
        <TaskActivityHistorySection
          taskId="task-1"
          membersById={membersById}
          refreshKey="1:0:0"
        />,
      );
    });
    await settle();

    const section = container?.querySelector('[data-testid="task-activity-history-section"]');
    expect(section?.textContent).toContain('Tự động hóa Git');
    expect(section?.textContent).toContain('To Do -> In Progress');
    expect(section?.textContent).toContain('Xuân Lê');
    expect(section?.textContent).toContain('tiêu đề, hạn chót');

    // Load page 1
    const loadMoreBtn = Array.from(section?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('Xem thêm lịch sử'));
    expect(loadMoreBtn).toBeDefined();
    await act(async () => { loadMoreBtn?.click(); });
    await settle();

    expect(section?.textContent).toContain('Người dùng đã xóa');
    expect(section?.textContent).toContain('đã tạo công việc');

    act(() => root?.unmount());
    root = null;
    expect(signals[signals.length - 1]?.aborted).toBe(true);
  });
});
