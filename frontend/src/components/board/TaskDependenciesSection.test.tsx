// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskLinksResponse } from '../../types/board';
import { TaskDependenciesSection } from './TaskDependenciesSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

const BOARD_TASKS = [
  { id: 'task-1', taskKey: 'T-001', title: 'Current task', statusCategory: 'IN_PROGRESS' as const },
  { id: 'task-2', taskKey: 'T-002', title: 'Auth API', statusCategory: 'TODO' as const },
  { id: 'task-3', taskKey: 'T-003', title: 'Frontend checkout', statusCategory: 'TODO' as const },
];

describe('TaskDependenciesSection', () => {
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

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Xuan Le', avatarUrl: null },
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

  it('lists blocks/blockedBy links, adds a link, removes a link, and updates blocked state', async () => {
    let linksState: TaskLinksResponse = {
      taskId: 'task-1',
      blockedByCount: 1,
      blocked: true,
      blocks: [],
      blockedBy: [
        {
          linkId: 'link-1',
          taskId: 'task-2',
          taskKey: 'T-002',
          title: 'Auth API',
          columnId: 'col-1',
          statusCategory: 'TODO',
          issueType: 'FEATURE',
          storyPoints: 5,
          archived: false,
          createdAt: '2026-12-13T00:00:00Z',
        },
      ],
    };

    const request = mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/links' && (!init?.method || init.method === 'GET')) {
        return linksState;
      }
      if (path === '/api/v1/tasks/task-1/links' && init?.method === 'POST') {
        linksState = {
          ...linksState,
          blocks: [
            {
              linkId: 'link-2',
              taskId: 'task-3',
              taskKey: 'T-003',
              title: 'Frontend checkout',
              columnId: 'col-2',
              statusCategory: 'TODO',
              issueType: 'TASK',
              storyPoints: 3,
              archived: false,
              createdAt: '2026-12-13T00:01:00Z',
            },
          ],
        };
        return { id: 'link-2', target: { columnId: 'col-2' } };
      }
      if (path === '/api/v1/tasks/task-1/links/link-1' && init?.method === 'DELETE') {
        linksState = { ...linksState, blockedByCount: 0, blocked: false, blockedBy: [] };
        return undefined;
      }
      throw new Error(`Unexpected ${path}`);
    });

    const onBlockedStateChange = vi.fn();
    const onLinksChanged = vi.fn();
    await act(async () => {
      root?.render(
        <TaskDependenciesSection
          taskId="task-1"
          canEdit
          boardTasks={BOARD_TASKS}
          onBlockedStateChange={onBlockedStateChange}
          onLinksChanged={onLinksChanged}
        />,
      );
    });
    await settle();

    expect(container?.querySelector('[data-testid="task-blocked-badge"]')?.textContent).toContain('Blocked');
    expect(container?.querySelector('[data-testid="task-links-blocked-by"]')?.textContent).toContain('T-002');
    expect(onBlockedStateChange).toHaveBeenCalledWith(1, true);

    // Add task-1 BLOCKS task-3
    const directionSelect = container?.querySelector('select[aria-label="Hướng phụ thuộc"]') as HTMLSelectElement;
    const targetSelect = container?.querySelector('select[aria-label="Chọn công việc liên kết"]') as HTMLSelectElement;
    await act(async () => {
      directionSelect.value = 'BLOCKS';
      directionSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await act(async () => {
      targetSelect.value = 'task-3';
      targetSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thêm liên kết'));
    await act(async () => {
      addBtn?.click();
    });
    await settle();

    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/links', expect.objectContaining({
      method: 'POST',
      body: JSON.stringify({ direction: 'BLOCKS', targetTaskId: 'task-3' }),
    }));
    expect(container?.querySelector('[data-testid="task-links-blocks"]')?.textContent).toContain('T-003');
    expect(onLinksChanged).toHaveBeenCalledTimes(1);
    expect(onLinksChanged).toHaveBeenLastCalledWith('col-2');

    // Delete link-1 unblocks task-1
    const removeBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Gỡ liên kết với T-002"]');
    await act(async () => {
      removeBtn?.click();
    });
    await settle();

    expect(container?.querySelector('[data-testid="task-blocked-badge"]')).toBeNull();
    expect(onBlockedStateChange).toHaveBeenLastCalledWith(0, false);
    expect(onLinksChanged).toHaveBeenLastCalledWith('col-1');
  });

  it('surfaces cycle rejection ProblemDetail error cleanly and hides controls when read-only', async () => {
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/links' && (!init?.method || init.method === 'GET')) {
        return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path === '/api/v1/tasks/task-1/links' && init?.method === 'POST') {
        throw new ApiError('Unprocessable Entity', 422, {
          status: 422,
          code: 'TASK_DEPENDENCY_CYCLE',
          detail: 'Adding this dependency would create a circular dependency cycle.',
        });
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDependenciesSection taskId="task-1" canEdit boardTasks={BOARD_TASKS} />);
    });
    await settle();

    const targetSelect = container?.querySelector('select[aria-label="Chọn công việc liên kết"]') as HTMLSelectElement;
    await act(async () => {
      targetSelect.value = 'task-2';
      targetSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thêm liên kết'));
    await act(async () => {
      addBtn?.click();
    });
    await settle();

    expect(container?.querySelector('[data-testid="task-link-error"]')?.textContent)
      .toContain('vòng lặp phụ thuộc');

    // Read-only mode hides the add-link controls
    await act(async () => {
      root?.render(<TaskDependenciesSection taskId="task-1" canEdit={false} boardTasks={BOARD_TASKS} />);
    });
    await settle();
    expect(container?.querySelector('select[aria-label="Hướng phụ thuộc"]')).toBeNull();
  });

  it('disables remove button with tooltip for archived linked tasks and aborts in-flight mutations on unmount', async () => {
    let capturedPostSignal: AbortSignal | undefined;
    let resolvePost: ((value: unknown) => void) | null = null;
    const onLinksChanged = vi.fn();

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/links' && (!init?.method || init.method === 'GET')) {
        return {
          taskId: 'task-1',
          blockedByCount: 0,
          blocked: false,
          blocks: [],
          blockedBy: [
            {
              linkId: 'link-arch',
              taskId: 'task-archived',
              taskKey: 'T-099',
              title: 'Archived Blocker',
              columnId: 'col-1',
              statusCategory: 'TODO',
              issueType: 'TASK',
              storyPoints: null,
              archived: true,
              createdAt: '2026-12-13T00:00:00Z',
            },
          ],
        };
      }
      if (path === '/api/v1/tasks/task-1/links' && init?.method === 'POST') {
        capturedPostSignal = init.signal ?? undefined;
        return new Promise((resolve) => { resolvePost = resolve; });
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(
        <TaskDependenciesSection
          taskId="task-1"
          canEdit
          boardTasks={BOARD_TASKS}
          onLinksChanged={onLinksChanged}
        />,
      );
    });
    await settle();

    const removeArchivedBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Gỡ liên kết với T-099"]');
    expect(removeArchivedBtn?.disabled).toBe(true);
    expect(removeArchivedBtn?.title).toContain('Khôi phục');

    // Start link creation and unmount while in-flight -> AbortSignal fires and no stale callback runs
    const targetSelect = container?.querySelector('select[aria-label="Chọn công việc liên kết"]') as HTMLSelectElement;
    await act(async () => {
      targetSelect.value = 'task-2';
      targetSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Thêm liên kết'));
    await act(async () => {
      addBtn?.click();
    });
    expect(capturedPostSignal).toBeDefined();
    expect(capturedPostSignal?.aborted).toBe(false);

    act(() => root?.unmount());
    root = null;
    expect(capturedPostSignal?.aborted).toBe(true);

    resolvePost?.({ id: 'link-late', target: { columnId: 'col-1' } });
    await settle();
    expect(onLinksChanged).not.toHaveBeenCalled();
  });
});
