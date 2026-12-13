// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import { ApiError, type BacklogResponse, type BoardResponse, type SprintResponse } from '../types/board';
import BacklogSprintPage from './BacklogSprintPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD: BoardResponse = {
  id: 'b-1',
  workspaceId: 'ws-1',
  name: 'Scrum Board',
  description: 'Core board',
  archived: false,
  createdAt: '2026-12-01T00:00:00Z',
  updatedAt: '2026-12-01T00:00:00Z',
  columns: [],
};

const makeTask = (id: string, key: string, title: string, rank: string, pts: number, sprintId: string | null = null) => ({
  id,
  taskKey: key,
  columnId: 'c-1',
  columnName: 'To Do',
  statusCategory: 'TODO' as const,
  title,
  priority: 'MEDIUM' as const,
  issueType: 'TASK' as const,
  storyPoints: pts,
  assigneeId: 'u-1',
  dueDate: null,
  sprintId,
  backlogRank: rank,
  labels: [],
  blockedByCount: 0,
  blocked: false,
  checklistCompleted: 0,
  checklistTotal: 0,
  attachmentCount: 0,
  createdAt: '2026-12-01T00:00:00Z',
  updatedAt: '2026-12-01T00:00:00Z',
});

describe('BacklogSprintPage', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    vi.spyOn(boardSyncModule, 'useBoardSync').mockReturnValue({
      status: 'connected',
      retry: vi.fn(),
    });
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

  function mockAuth(requestImpl: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'lead@devflow.vn', fullName: 'Tech Lead', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn().mockResolvedValue('token'),
      request: vi.fn(requestImpl) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  async function renderPage() {
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/b-1/backlog']}>
          <Routes>
            <Route path="/boards/:boardId/backlog" element={<BacklogSprintPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await act(async () => {
      await Promise.resolve();
    });
  }

  it('reorders backlog tasks durably and surfaces ACTIVE_SPRINT_EXISTS in Vietnamese', async () => {
    const backlog: BacklogResponse = {
      boardId: 'b-1',
      workspaceId: 'ws-1',
      totalCount: 3,
      totalStoryPoints: 16,
      items: [
        makeTask('t-1', 'T-001', 'Task Alpha', '000010', 3),
        makeTask('t-2', 'T-002', 'Task Beta', '000020', 5),
        makeTask('t-3', 'T-003', 'Task Gamma', '000030', 8),
      ],
    };

    const sprints: SprintResponse[] = [
      {
        id: 's-active',
        boardId: 'b-1',
        name: 'Sprint 1',
        goal: 'Ship MVP',
        status: 'ACTIVE',
        startDate: '2026-12-01',
        endDate: '2026-12-14',
        startedAt: '2026-12-01T00:00:00Z',
        completedAt: null,
        createdBy: 'u-1',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        totalTaskCount: 2,
        doneTaskCount: 1,
        totalStoryPoints: 8,
        doneStoryPoints: 5,
        tasks: [makeTask('t-10', 'T-010', 'Open Sprint Task', '000040', 3, 's-active')],
      },
      {
        id: 's-planned',
        boardId: 'b-1',
        name: 'Sprint 2',
        goal: 'Next iteration',
        status: 'PLANNED',
        startDate: '2026-12-15',
        endDate: '2026-12-28',
        startedAt: null,
        completedAt: null,
        createdBy: 'u-1',
        createdAt: '2026-12-02T00:00:00Z',
        updatedAt: '2026-12-02T00:00:00Z',
        totalTaskCount: 0,
        doneTaskCount: 0,
        totalStoryPoints: 0,
        doneStoryPoints: 0,
        tasks: [],
      },
    ];

    const calls: { path: string; method?: string; body?: string }[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method, body: typeof init?.body === 'string' ? init.body : undefined });
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/backlog') return backlog;
      if (path === '/api/v1/boards/b-1/sprints') return sprints;
      if (path.startsWith('/api/v1/auth/workspaces/ws-1/members')) {
        return { items: [{ userId: 'u-1', fullName: 'Tech Lead', avatarUrl: null }], page: 0, size: 20, totalElements: 1, totalPages: 1 };
      }
      if (path === '/api/v1/boards/b-1/backlog/rank' && init?.method === 'PATCH') {
        return { taskId: 't-3', boardId: 'b-1', backlogRank: '00001i', rebalanced: false };
      }
      if (path === '/api/v1/sprints/s-planned/start' && init?.method === 'POST') {
        throw new ApiError('raw english active sprint conflict', 409, {
          status: 409,
          code: 'ACTIVE_SPRINT_EXISTS',
          detail: 'This board already has an active sprint.',
        });
      }
      return {};
    });

    await renderPage();

    expect(container?.textContent).toContain('3 công việc · 16 story points');
    expect(container?.textContent).toContain('Task Alpha');
    expect(container?.textContent).toContain('Task Gamma');

    // Move Task Gamma up between Alpha and Beta
    const moveUpGamma = container?.querySelector('button[aria-label="Di chuyển lên: Task Gamma"]') as HTMLButtonElement;
    expect(moveUpGamma).not.toBeNull();
    await act(async () => {
      moveUpGamma.click();
    });

    const rankCall = calls.find((c) => c.path === '/api/v1/boards/b-1/backlog/rank');
    expect(rankCall?.method).toBe('PATCH');
    expect(JSON.parse(rankCall?.body ?? '{}')).toEqual({
      taskId: 't-3',
      previousTaskId: 't-1',
      nextTaskId: 't-2',
    });

    const listItems = Array.from(container?.querySelectorAll('[data-testid^="backlog-item-"]') ?? []);
    expect(listItems.map((el) => el.getAttribute('data-testid'))).toEqual([
      'backlog-item-t-1',
      'backlog-item-t-3',
      'backlog-item-t-2',
    ]);

    // Attempting to start planned Sprint 2 while Sprint 1 is active shows Vietnamese conflict copy
    const startBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Bắt đầu sprint'),
    ) as HTMLButtonElement;
    expect(startBtn).not.toBeNull();
    await act(async () => {
      startBtn.click();
    });

    const alert = container?.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('đã có một sprint đang chạy');
    expect(alert?.textContent).not.toContain('already has an active sprint');
  });

  it('completes active sprint with unfinished-task disposition selector and creates new sprints', async () => {
    const backlog: BacklogResponse = {
      boardId: 'b-1',
      workspaceId: 'ws-1',
      totalCount: 0,
      totalStoryPoints: 0,
      items: [],
    };
    const sprints: SprintResponse[] = [
      {
        id: 's-active',
        boardId: 'b-1',
        name: 'Sprint 1',
        goal: null,
        status: 'ACTIVE',
        startDate: '2026-12-01',
        endDate: '2026-12-14',
        startedAt: '2026-12-01T00:00:00Z',
        completedAt: null,
        createdBy: 'u-1',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        totalTaskCount: 2,
        doneTaskCount: 1,
        totalStoryPoints: 8,
        doneStoryPoints: 5,
        tasks: [],
      },
      {
        id: 's-next',
        boardId: 'b-1',
        name: 'Sprint 2',
        goal: null,
        status: 'PLANNED',
        startDate: '2026-12-15',
        endDate: '2026-12-28',
        startedAt: null,
        completedAt: null,
        createdBy: 'u-1',
        createdAt: '2026-12-02T00:00:00Z',
        updatedAt: '2026-12-02T00:00:00Z',
        totalTaskCount: 0,
        doneTaskCount: 0,
        totalStoryPoints: 0,
        doneStoryPoints: 0,
        tasks: [],
      },
    ];

    const calls: { path: string; method?: string; body?: string }[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method, body: typeof init?.body === 'string' ? init.body : undefined });
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/backlog') return backlog;
      if (path === '/api/v1/boards/b-1/sprints' && !init?.method) return sprints;
      if (path.startsWith('/api/v1/auth/workspaces/ws-1/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === '/api/v1/sprints/s-active/complete' && init?.method === 'POST') {
        return {
          sprint: { ...sprints[0], status: 'COMPLETED' },
          completedTaskCount: 1,
          completedStoryPoints: 5,
          movedTaskCount: 1,
          movedStoryPoints: 3,
          unfinishedAction: 'MOVE_TO_NEXT_SPRINT',
          targetSprintId: 's-next',
        };
      }
      if (path === '/api/v1/boards/b-1/sprints' && init?.method === 'POST') {
        return { ...sprints[1], id: 's-3', name: 'Sprint 3' };
      }
      return {};
    });

    await renderPage();

    // Open Complete Sprint modal
    const completeBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Hoàn thành sprint'),
    ) as HTMLButtonElement;
    expect(completeBtn).not.toBeNull();
    await act(async () => {
      completeBtn.click();
    });

    const dialog = container?.querySelector('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(dialog?.textContent).toContain('Chuyển sang Sprint kế tiếp');
    expect(dialog?.textContent).toContain('Chuyển về Product Backlog');

    // Submit with default MOVE_TO_NEXT_SPRINT -> s-next
    const confirmBtn = Array.from(dialog?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Xác nhận hoàn thành'),
    ) as HTMLButtonElement;
    await act(async () => {
      confirmBtn.click();
    });

    const completeCall = calls.find((c) => c.path === '/api/v1/sprints/s-active/complete');
    expect(completeCall?.method).toBe('POST');
    expect(JSON.parse(completeCall?.body ?? '{}')).toEqual({
      unfinishedAction: 'MOVE_TO_NEXT_SPRINT',
      targetSprintId: 's-next',
    });

    // Open Create Sprint modal and submit
    const createBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Tạo sprint mới'),
    ) as HTMLButtonElement;
    await act(async () => {
      createBtn.click();
    });
    const createDialog = container?.querySelector('[role="dialog"]');
    expect(createDialog).not.toBeNull();
    const submitCreate = Array.from(createDialog?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.trim() === 'Tạo sprint',
    ) as HTMLButtonElement;
    await act(async () => {
      submitCreate.click();
    });

    const postSprint = calls.find((c) => c.path === '/api/v1/boards/b-1/sprints' && c.method === 'POST');
    expect(postSprint).toBeDefined();
    expect(JSON.parse(postSprint?.body ?? '{}').name).toBe('Sprint 3');
  });

  it('rolls back optimistic backlog order on PATCH /backlog/rank failure and surfaces localized error', async () => {
    const backlog: BacklogResponse = {
      boardId: 'b-1',
      workspaceId: 'ws-1',
      totalCount: 2,
      totalStoryPoints: 8,
      items: [
        makeTask('t-1', 'T-001', 'Task Alpha', '000010', 3),
        makeTask('t-2', 'T-002', 'Task Beta', '000020', 5),
      ],
    };

    mockAuth(async (path, init) => {
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/backlog') return backlog;
      if (path === '/api/v1/boards/b-1/sprints') return [];
      if (path.startsWith('/api/v1/auth/workspaces/ws-1/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === '/api/v1/boards/b-1/backlog/rank' && init?.method === 'PATCH') {
        throw new ApiError('raw rate limit failure', 429, {
          status: 429,
          code: 'RATE_LIMIT_EXCEEDED',
          retryAfterSeconds: 7,
        });
      }
      return {};
    });

    await renderPage();

    const moveUpBeta = container?.querySelector('button[aria-label="Di chuyển lên: Task Beta"]') as HTMLButtonElement;
    expect(moveUpBeta).not.toBeNull();
    await act(async () => {
      moveUpBeta.click();
    });

    // Order rolled back to original Alpha, Beta.
    const listItems = Array.from(container?.querySelectorAll('[data-testid^="backlog-item-"]') ?? []);
    expect(listItems.map((el) => el.getAttribute('data-testid'))).toEqual([
      'backlog-item-t-1',
      'backlog-item-t-2',
    ]);
    const alert = container?.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('7 giây');
    expect(alert?.textContent).not.toContain('raw rate limit failure');
  });

  it('renders inline modal errors inside both Create Sprint and Complete Sprint dialogs', async () => {
    const backlog: BacklogResponse = {
      boardId: 'b-1',
      workspaceId: 'ws-1',
      totalCount: 0,
      totalStoryPoints: 0,
      items: [],
    };
    const sprints: SprintResponse[] = [
      {
        id: 's-active',
        boardId: 'b-1',
        name: 'Sprint Active',
        goal: null,
        status: 'ACTIVE',
        startDate: '2026-12-01',
        endDate: '2026-12-14',
        startedAt: '2026-12-01T00:00:00Z',
        completedAt: null,
        createdBy: 'u-1',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
        totalTaskCount: 1,
        doneTaskCount: 0,
        totalStoryPoints: 5,
        doneStoryPoints: 0,
        tasks: [],
      },
    ];

    mockAuth(async (path, init) => {
      if (path === '/api/v1/boards/b-1') return BOARD;
      if (path === '/api/v1/boards/b-1/backlog') return backlog;
      if (path === '/api/v1/boards/b-1/sprints' && !init?.method) return sprints;
      if (path.startsWith('/api/v1/auth/workspaces/ws-1/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path === '/api/v1/boards/b-1/sprints' && init?.method === 'POST') {
        throw new ApiError('raw date error', 400, {
          status: 400,
          code: 'INVALID_DATE_RANGE',
        });
      }
      if (path === '/api/v1/sprints/s-active/complete' && init?.method === 'POST') {
        throw new ApiError('raw state conflict', 409, {
          status: 409,
          code: 'INVALID_SPRINT_STATE',
        });
      }
      return {};
    });

    await renderPage();

    // 1. Create Sprint modal error is rendered INSIDE the dialog.
    const createBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Tạo sprint mới'),
    ) as HTMLButtonElement;
    await act(async () => {
      createBtn.click();
    });
    const createDialog = container?.querySelector('[role="dialog"]') as HTMLElement;
    expect(createDialog).not.toBeNull();
    const submitCreate = Array.from(createDialog.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Tạo sprint',
    ) as HTMLButtonElement;
    await act(async () => {
      submitCreate.click();
    });

    const createModalAlert = createDialog.querySelector('[data-testid="modal-error"]');
    expect(createModalAlert).not.toBeNull();
    expect(createModalAlert?.textContent).toContain('Ngày kết thúc phải sau hoặc trùng với ngày bắt đầu');
    expect(createModalAlert?.textContent).not.toContain('raw date error');

    // Close Create modal -> open Complete Sprint modal -> error clears and shows inline on failure.
    const cancelCreate = Array.from(createDialog.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'Hủy',
    ) as HTMLButtonElement;
    await act(async () => {
      cancelCreate.click();
    });

    const completeBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Hoàn thành sprint'),
    ) as HTMLButtonElement;
    await act(async () => {
      completeBtn.click();
    });
    const completeDialog = container?.querySelector('[role="dialog"]') as HTMLElement;
    expect(completeDialog.querySelector('[data-testid="modal-error"]')).toBeNull();

    const confirmComplete = Array.from(completeDialog.querySelectorAll('button')).find(
      (btn) => btn.textContent?.includes('Xác nhận hoàn thành'),
    ) as HTMLButtonElement;
    await act(async () => {
      confirmComplete.click();
    });

    const completeModalAlert = completeDialog.querySelector('[data-testid="modal-error"]');
    expect(completeModalAlert).not.toBeNull();
    expect(completeModalAlert?.textContent).toContain('Trạng thái sprint không cho phép thao tác này');
    expect(completeModalAlert?.textContent).not.toContain('raw state conflict');
  });
});
