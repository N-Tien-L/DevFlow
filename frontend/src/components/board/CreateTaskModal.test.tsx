// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import * as boardApiModule from '../../api/boardApi';
import { ApiError, type TaskListItem } from '../../types/board';
import { CreateTaskModal } from './CreateTaskModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const baseColumns = [
  { id: 'col-1', boardId: 'board-1', name: 'Cần làm', position: 0, statusCategory: 'TODO' as const, createdAt: '2026-11-20T08:00:00Z', updatedAt: '2026-11-20T08:00:00Z' },
  { id: 'col-2', boardId: 'board-1', name: 'Đang làm', position: 1, statusCategory: 'IN_PROGRESS' as const, createdAt: '2026-11-20T08:00:00Z', updatedAt: '2026-11-20T08:00:00Z' },
];

const baseMembers = [{ userId: 'user-2', fullName: 'Tiến Lâm', avatarUrl: null }];

const createdTask: TaskListItem = {
  id: 'task-9',
  taskKey: 'T-099',
  columnId: 'col-1',
  title: 'Viết tài liệu API',
  priority: 'HIGH',
  assigneeId: 'user-2',
  dueDate: null,
  position: 5,
  statusCategory: 'TODO',
  labels: [],
  updatedAt: '2026-12-11T08:00:00Z',
};

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function setSelectValue(element: HTMLSelectElement, value: string) {
  element.value = value;
  element.dispatchEvent(new Event('change', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

describe('CreateTaskModal', () => {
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
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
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

  it('creates a task with all fields and calls onCreated on success', async () => {
    const onCreated = vi.fn();
    const onClose = vi.fn();
    vi.spyOn(boardApiModule, 'createTask').mockResolvedValue(createdTask);

    mockAuth(async () => ({}));
    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={onClose}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const dialog = container?.querySelector('dialog');
    expect(dialog).not.toBeNull();
    expect(dialog?.hasAttribute('open')).toBe(true);
    expect(container?.textContent).toContain('Tạo công việc');

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Viết tài liệu API');
    });

    const prioritySelect = container?.querySelectorAll('select')[1] as HTMLSelectElement;
    await act(async () => {
      setSelectValue(prioritySelect, 'HIGH');
    });

    const assigneeCheckboxes = container?.querySelectorAll('#create-task-assignees input[type="checkbox"]');
    const member2Checkbox = assigneeCheckboxes?.[0] as HTMLInputElement;
    await act(async () => {
      member2Checkbox.click();
    });

    const dueInput = container?.querySelector('#create-task-due-input') as HTMLInputElement;
    await act(async () => {
      setNativeValue(dueInput, '2026-12-11T10:00');
    });

    const descriptionTextarea = container?.querySelector('textarea') as HTMLTextAreaElement;
    await act(async () => {
      setNativeValue(descriptionTextarea, 'Ghi chú kỹ thuật chi tiết.');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(boardApiModule.createTask).toHaveBeenCalledWith(
      expect.anything(),
      'col-1',
      expect.objectContaining({
        title: 'Viết tài liệu API',
        description: 'Ghi chú kỹ thuật chi tiết.',
        priority: 'HIGH',
        assigneeId: 'user-2',
        assigneeIds: ['user-2'],
        dueDate: new Date('2026-12-11T10:00').toISOString(),
      }),
    );
    expect(onCreated).toHaveBeenCalledWith(createdTask);
    expect(onClose).not.toHaveBeenCalled();
    expect(dialog?.hasAttribute('open')).toBe(false);
  });

  it('blocks submit and shows inline error when title is empty', async () => {
    const onCreated = vi.fn();
    vi.spyOn(boardApiModule, 'createTask').mockResolvedValue(createdTask);
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Vui lòng nhập tiêu đề công việc.');
    expect(boardApiModule.createTask).not.toHaveBeenCalled();
    expect(onCreated).not.toHaveBeenCalled();
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
  });

  it('surfaces TASK_LIMIT_REACHED server error and keeps dialog open', async () => {
    const onCreated = vi.fn();
    vi.spyOn(boardApiModule, 'createTask').mockRejectedValue(
      new ApiError('TASK_LIMIT_REACHED', 409, {
        type: 'about:blank',
        title: 'Task limit reached',
        status: 409,
        code: 'TASK_LIMIT_REACHED',
        detail: 'Cột đích đã đạt giới hạn.',
        instance: '/api/v1/columns/col-1/tasks',
        correlationId: 'c-1',
      }),
    );
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Tiêu đề hợp lệ');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Cột đích đã đạt giới hạn số lượng công việc.');
    expect(onCreated).not.toHaveBeenCalled();
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
  });

  it('starts countdown and shows message on 429 RATE_LIMIT_EXCEEDED', async () => {
    const onCreated = vi.fn();
    vi.spyOn(boardApiModule, 'createTask').mockRejectedValue(
      new ApiError('Yêu cầu thất bại (429).', 429, {
        type: 'about:blank',
        title: 'Too Many Requests',
        status: 429,
        code: 'RATE_LIMIT_EXCEEDED',
        detail: 'Bạn thao tác quá nhanh.',
        instance: '/api/v1/columns/col-1/tasks',
        correlationId: 'c-1',
        retryAfterSeconds: 3,
      }),
    );
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Tiêu đề hợp lệ');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Bạn thao tác quá nhanh. Vui lòng thử lại sau 3 giây.');
    expect(container?.textContent).toContain('Thử lại sau 3 giây');
    expect(onCreated).not.toHaveBeenCalled();
  });

  it('localizes English server fieldErrors, disables title/description while submitting, and handles uncertain errors', async () => {
    let rejectPending!: (reason: unknown) => void;
    const spy = vi.spyOn(boardApiModule, 'createTask').mockImplementationOnce(
      () => new Promise<TaskListItem>((_, reject) => { rejectPending = reject; }),
    );
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={vi.fn()}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const descInput = container?.querySelector('textarea') as HTMLTextAreaElement;
    await act(async () => {
      setNativeValue(titleInput, 'Tiêu đề hợp lệ');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    expect(titleInput.disabled).toBe(true);
    expect(descInput.disabled).toBe(true);

    await act(async () => {
      rejectPending(new ApiError('Bad Request', 400, {
        status: 400,
        code: 'VALIDATION_FAILED',
        errors: { title: 'must not be blank' },
      }));
    });
    await settle();

    expect(container?.textContent).toContain('Tiêu đề công việc không hợp lệ');
    expect(container?.textContent).not.toContain('must not be blank');
    expect(titleInput.getAttribute('aria-invalid')).toBe('true');

    // Second submit triggers uncertain network error
    spy.mockRejectedValueOnce(new ApiError('Network dropped', 0, undefined, true));
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();
    expect(container?.textContent).toContain('mất kết nối');
  });

  it('falls back to first remaining column when initial column is removed via STOMP', async () => {
    const onCreated = vi.fn();
    const spy = vi.spyOn(boardApiModule, 'createTask').mockResolvedValue({ ...createdTask, columnId: 'col-2' });
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    // Re-render with col-1 removed while modal stays open
    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={[baseColumns[1]]}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Task cho cột còn lại');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(spy).toHaveBeenCalledWith(expect.anything(), 'col-2', expect.objectContaining({ title: 'Task cho cột còn lại' }));
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('submits selected issueType and Fibonacci storyPoints on task creation (T-066)', async () => {
    const onCreated = vi.fn();
    const spy = vi.spyOn(boardApiModule, 'createTask').mockResolvedValue({
      ...createdTask,
      issueType: 'BUG',
      storyPoints: 5,
    });
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const issueTypeSelect = container?.querySelector('#create-task-issue-type') as HTMLSelectElement;
    const storyPointsSelect = container?.querySelector('#create-task-story-points') as HTMLSelectElement;

    await act(async () => {
      setNativeValue(titleInput, 'Sửa lỗi phiên đăng nhập');
      setSelectValue(issueTypeSelect, 'BUG');
      setSelectValue(storyPointsSelect, '5');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(spy).toHaveBeenCalledWith(
      expect.anything(),
      'col-1',
      expect.objectContaining({
        title: 'Sửa lỗi phiên đăng nhập',
        issueType: 'BUG',
        storyPoints: 5,
      }),
    );
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('validates startDate <= dueDate inline and submits valid startDate on create (T-074)', async () => {
    const onCreated = vi.fn();
    const spy = vi.spyOn(boardApiModule, 'createTask').mockResolvedValue({
      ...createdTask,
      startDate: new Date('2026-12-08T09:00').toISOString(),
      dueDate: new Date('2026-12-12T17:00').toISOString(),
    });
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    const startInput = container?.querySelector('#create-task-start-input') as HTMLInputElement;
    const dueInput = container?.querySelector('#create-task-due-input') as HTMLInputElement;

    // Inverted range blocked inline without network call.
    await act(async () => {
      setNativeValue(titleInput, 'Lên kế hoạch phát hành');
      setNativeValue(startInput, '2026-12-15T10:00');
      setNativeValue(dueInput, '2026-12-10T10:00');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Ngày bắt đầu phải trước hoặc bằng hạn hoàn thành.');
    expect(spy).not.toHaveBeenCalled();

    // Valid range succeeds and sends startDate + dueDate.
    await act(async () => {
      setNativeValue(startInput, '2026-12-08T09:00');
      setNativeValue(dueInput, '2026-12-12T17:00');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(spy).toHaveBeenCalledWith(
      expect.anything(),
      'col-1',
      expect.objectContaining({
        title: 'Lên kế hoạch phát hành',
        startDate: new Date('2026-12-08T09:00').toISOString(),
        dueDate: new Date('2026-12-12T17:00').toISOString(),
      }),
    );
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('loads built-in Bug/Feature templates, pre-fills defaults, and creates atomically via createTaskFromTemplate (T-075)', async () => {
    const onCreated = vi.fn();
    vi.spyOn(boardApiModule, 'listBoardTaskTemplates').mockResolvedValue([
      {
        id: 'tpl-bug-1',
        boardId: 'board-1',
        name: 'Bug Report',
        descriptionTemplate: '## Mô tả lỗi\nChi tiết bước tái hiện',
        defaultIssueType: 'BUG',
        defaultPriority: 'HIGH',
        defaultStoryPoints: 3,
        checklistItems: ['Tái hiện lỗi', 'Viết test'],
        builtIn: true,
        builtInKey: 'BUG',
        createdBy: null,
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
      },
      {
        id: 'tpl-feature-1',
        boardId: 'board-1',
        name: 'Feature Request',
        descriptionTemplate: '## Mục tiêu tính năng',
        defaultIssueType: 'FEATURE',
        defaultPriority: 'MEDIUM',
        defaultStoryPoints: 5,
        checklistItems: ['Thiết kế API'],
        builtIn: true,
        builtInKey: 'FEATURE',
        createdBy: null,
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
      },
    ]);
    const fromTemplateSpy = vi.spyOn(boardApiModule, 'createTaskFromTemplate').mockResolvedValue({
      ...createdTask,
      boardId: 'board-1',
      workspaceId: 'ws-1',
      description: '## Mô tả lỗi\nChi tiết bước tái hiện',
      createdAt: '2026-12-12T08:00:00Z',
      version: 0,
      archived: false,
      archivedAt: null,
      archivedBy: null,
      issueType: 'BUG',
      priority: 'HIGH',
      storyPoints: 3,
      checklistTotal: 2,
      checklistCompleted: 0,
    });
    mockAuth(async () => ({}));

    await act(async () => {
      root?.render(
        <CreateTaskModal
          columns={baseColumns}
          initialColumnId="col-1"
          workspaceMembers={baseMembers}
          onClose={vi.fn()}
          onCreated={onCreated}
        />,
      );
    });
    await settle();

    expect(container?.textContent).toContain('Dùng mẫu (Bug / Feature / Tùy chỉnh)');
    const bugButton = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Bug Report'),
    );
    expect(bugButton).not.toBeUndefined();

    await act(async () => {
      bugButton?.click();
    });

    expect(container?.textContent).toContain('2 mục checklist');
    const issueTypeSelect = container?.querySelector('#create-task-issue-type') as HTMLSelectElement;
    const storyPointsSelect = container?.querySelector('#create-task-story-points') as HTMLSelectElement;
    expect(issueTypeSelect.value).toBe('BUG');
    expect(storyPointsSelect.value).toBe('3');

    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Sửa lỗi 500 khi đăng nhập');
    });

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(fromTemplateSpy).toHaveBeenCalledWith(
      expect.anything(),
      'col-1',
      expect.objectContaining({
        templateId: 'tpl-bug-1',
        title: 'Sửa lỗi 500 khi đăng nhập',
        issueType: 'BUG',
        priority: 'HIGH',
        storyPoints: 3,
      }),
    );
    expect(onCreated).toHaveBeenCalledTimes(1);
  });
});
