// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskDetail } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

const initialTask: TaskDetail = {
  id: 'task-1',
  taskKey: 'T-066',
  boardId: 'board-1',
  workspaceId: 'ws-1',
  columnId: 'col-1',
  title: 'Dependency and estimation task',
  description: 'Details',
  priority: 'MEDIUM',
  assigneeId: null,
  dueDate: null,
  position: 0,
  statusCategory: 'TODO',
  labels: [],
  issueType: 'TASK',
  storyPoints: null,
  blockedByCount: 0,
  blocked: false,
  createdAt: '2026-12-13T08:00:00Z',
  updatedAt: '2026-12-13T08:00:00Z',
  version: 2,
  archived: false,
  archivedAt: null,
  archivedBy: null,
};

describe('TaskDetailModal estimation controls & dependencies', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() { this.setAttribute('open', ''); };
    }
    if (!HTMLDialogElement.prototype.close) {
      HTMLDialogElement.prototype.close = function close() { this.removeAttribute('open'); };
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

  it('patches issueType and storyPoints with If-Match ETag and clears storyPoints back to null', async () => {
    let current = { ...initialTask };
    const onSaved = vi.fn();

    const request = mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) {
        return current;
      }
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PATCH') {
        const body = JSON.parse(String(init.body)) as { issueType?: TaskDetail['issueType']; storyPoints?: number | null };
        current = {
          ...current,
          issueType: body.issueType ?? current.issueType,
          storyPoints: 'storyPoints' in body ? (body.storyPoints ?? null) : current.storyPoints,
          version: current.version + 1,
        };
        return current;
      }
      if (path === '/api/v1/tasks/task-1/links') {
        return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/labels')) return [];
      return {};
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={onSaved} />);
    });
    await settle();

    expect(container?.querySelector('[data-testid="task-dependencies-section"]')).not.toBeNull();

    const issueTypeSelect = container?.querySelector('#task-issue-type-select') as HTMLSelectElement;
    await act(async () => {
      issueTypeSelect.value = 'BUG';
      issueTypeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();

    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1', expect.objectContaining({
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-1-v2"' },
      body: JSON.stringify({ issueType: 'BUG' }),
    }));
    expect(onSaved).toHaveBeenLastCalledWith(expect.objectContaining({ issueType: 'BUG', version: 3 }));

    const storyPointsSelect = container?.querySelector('#task-story-points-select') as HTMLSelectElement;
    await act(async () => {
      storyPointsSelect.value = '5';
      storyPointsSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();

    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1', expect.objectContaining({
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-1-v3"' },
      body: JSON.stringify({ storyPoints: 5 }),
    }));
    expect(container?.querySelector('[data-testid="task-story-points-badge"]')?.textContent).toBe('5 pts');

    // Clear story points back to null
    await act(async () => {
      storyPointsSelect.value = '';
      storyPointsSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();

    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1', expect.objectContaining({
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-1-v4"' },
      body: JSON.stringify({ storyPoints: null }),
    }));
    expect(container?.querySelector('[data-testid="task-story-points-badge"]')).toBeNull();
  });

  it('reloads task and notifies onSaved when estimation PATCH hits 412 on a clean draft', async () => {
    let fetchCount = 0;
    const onSaved = vi.fn();
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) {
        fetchCount += 1;
        return fetchCount === 1
          ? initialTask
          : { ...initialTask, version: 5, issueType: 'CHORE', storyPoints: 8 };
      }
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PATCH') {
        throw new ApiError('Precondition Failed', 412, { status: 412, code: 'TASK_CHANGED' });
      }
      if (path === '/api/v1/tasks/task-1/links') {
        return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/labels')) return [];
      return {};
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={onSaved} />);
    });
    await settle();

    const issueTypeSelect = container?.querySelector('#task-issue-type-select') as HTMLSelectElement;
    await act(async () => {
      issueTypeSelect.value = 'FEATURE';
      issueTypeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();

    expect(fetchCount).toBe(2);
    expect(onSaved).toHaveBeenLastCalledWith(expect.objectContaining({ version: 5, issueType: 'CHORE', storyPoints: 8 }));
    expect(container?.textContent).toContain('phiên bản mới đã được tải lại');
    expect(container?.querySelector('[data-testid="task-story-points-badge"]')?.textContent).toBe('8 pts');
  });

  it('maps estimation ProblemDetail codes to localized Vietnamese copy without leaking raw English messages', async () => {
    let patchError: ApiError = new ApiError('Raw English story points error', 400, {
      status: 400,
      code: 'INVALID_STORY_POINTS',
      detail: 'storyPoints must be one of 1, 2, 3, 5, 8, 13, 21, or null.',
    });

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) return initialTask;
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PATCH') throw patchError;
      if (path === '/api/v1/tasks/task-1/links') {
        return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/labels')) return [];
      return {};
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const storyPointsSelect = container?.querySelector('#task-story-points-select') as HTMLSelectElement;
    await act(async () => {
      storyPointsSelect.value = '5';
      storyPointsSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();
    expect(container?.textContent).toContain('1, 2, 3, 5, 8, 13, 21');
    expect(container?.textContent).not.toContain('Raw English');

    patchError = new ApiError('Raw English ETag error', 400, {
      status: 400,
      code: 'INVALID_IF_MATCH',
      detail: 'If-Match must contain the current strong ETag.',
    });
    await act(async () => {
      storyPointsSelect.value = '8';
      storyPointsSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();
    expect(container?.textContent).toContain('ETag');
    expect(container?.textContent).not.toContain('Raw English');
  });

  it('guards unsaved edits with discard confirmation when clicking a linked task and avoids refetching links on detailRefreshVersion', async () => {
    let linksFetches = 0;
    const onSelectTask = vi.fn();
    const onClose = vi.fn();

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) return initialTask;
      if (path === '/api/v1/tasks/task-1/links') {
        linksFetches += 1;
        return {
          taskId: 'task-1',
          blockedByCount: 1,
          blocked: true,
          blocks: [],
          blockedBy: [
            {
              linkId: 'link-1',
              taskId: 'task-2',
              taskKey: 'T-067',
              title: 'Blocking prerequisite',
              columnId: 'col-1',
              statusCategory: 'TODO',
              issueType: 'FEATURE',
              storyPoints: 5,
              archived: false,
              createdAt: '2026-12-13T08:00:00Z',
            },
          ],
        };
      }
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/labels')) return [];
      return {};
    });

    await act(async () => {
      root?.render(
        <TaskDetailModal
          taskId="task-1"
          canEdit
          detailRefreshVersion={0}
          linksRefreshVersion={0}
          onSelectTask={onSelectTask}
          onClose={onClose}
          onSaved={vi.fn()}
        />,
      );
    });
    await settle();
    expect(linksFetches).toBe(1);

    // Bumping detailRefreshVersion alone must NOT refetch /links.
    await act(async () => {
      root?.render(
        <TaskDetailModal
          taskId="task-1"
          canEdit
          detailRefreshVersion={1}
          linksRefreshVersion={0}
          onSelectTask={onSelectTask}
          onClose={onClose}
          onSaved={vi.fn()}
        />,
      );
    });
    await settle();
    expect(linksFetches).toBe(1);

    // Edit title to create unsaved draft
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set;
    await act(async () => {
      setter?.call(titleInput, 'Edited unsaved title');
      titleInput.dispatchEvent(new Event('input', { bubbles: true }));
    });

    // Click linked task -> opens discard dialog instead of switching immediately
    const linkedTaskBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Blocking prerequisite'));
    expect(linkedTaskBtn).toBeDefined();
    await act(async () => {
      linkedTaskBtn?.click();
    });
    expect(onSelectTask).not.toHaveBeenCalled();
    expect(container?.querySelector('[role="alertdialog"]')?.textContent).toContain('Bỏ nội dung chưa lưu?');

    // Cancel keeps draft and stays on task-1
    const keepEditingBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Tiếp tục sửa'));
    await act(async () => {
      keepEditingBtn?.click();
    });
    expect(onSelectTask).not.toHaveBeenCalled();
    expect(titleInput.value).toBe('Edited unsaved title');

    // Click linked task again and confirm discard -> switches to task-2 without closing modal
    await act(async () => {
      linkedTaskBtn?.click();
    });
    const discardBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Bỏ thay đổi'));
    await act(async () => {
      discardBtn?.click();
    });
    expect(onSelectTask).toHaveBeenCalledTimes(1);
    expect(onSelectTask).toHaveBeenCalledWith('task-2');
    expect(onClose).not.toHaveBeenCalled();
  });

  it('defers STOMP detail refresh while estimation PATCH is in flight so a dirty draft never shows a false conflict banner', async () => {
    const updatedTask: TaskDetail = { ...initialTask, issueType: 'BUG', version: initialTask.version + 1 };
    let patchInFlight = false;
    let resolvePatch: ((value: TaskDetail) => void) | null = null;
    const onSaved = vi.fn();

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) {
        return patchInFlight ? updatedTask : initialTask;
      }
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PATCH') {
        patchInFlight = true;
        return new Promise<TaskDetail>((resolve) => { resolvePatch = resolve; });
      }
      if (path === '/api/v1/tasks/task-1/links') {
        return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      }
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/labels')) return [];
      return {};
    });

    await act(async () => {
      root?.render(
        <TaskDetailModal taskId="task-1" canEdit detailRefreshVersion={0} onClose={vi.fn()} onSaved={onSaved} />,
      );
    });
    await settle();

    // Create a dirty title draft
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const setter = Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set;
    await act(async () => {
      setter?.call(titleInput, 'Unsaved edited title');
      titleInput.dispatchEvent(new Event('input', { bubbles: true }));
    });

    // Trigger estimation PATCH (held in-flight)
    const issueTypeSelect = container?.querySelector('#task-issue-type-select') as HTMLSelectElement;
    await act(async () => {
      issueTypeSelect.value = 'BUG';
      issueTypeSelect.dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(patchInFlight).toBe(true);

    // STOMP echo bumps detailRefreshVersion while PATCH is still in-flight (server already at v+1)
    await act(async () => {
      root?.render(
        <TaskDetailModal taskId="task-1" canEdit detailRefreshVersion={1} onClose={vi.fn()} onSaved={onSaved} />,
      );
    });
    await settle();

    // Resolve the in-flight PATCH; deferred detail refresh runs against updated taskRef (v+1)
    await act(async () => {
      resolvePatch?.(updatedTask);
    });
    await settle();
    await settle();

    expect(onSaved).toHaveBeenLastCalledWith(expect.objectContaining({ issueType: 'BUG', version: initialTask.version + 1 }));
    expect(titleInput.value).toBe('Unsaved edited title');
    expect(container?.textContent).not.toContain('Nạp bản mới và giữ phần đang sửa');
    expect(container?.textContent).not.toContain('Công việc đã được cập nhật ở nơi khác');
  });
});
