// @vitest-environment jsdom
import { act, type ReactNode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import type { TaskDetail } from '../../types/board';
import { ApiError } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';

const TASK = {
  id: 'task-1', boardId: 'board-1', workspaceId: 'ws-1', columnId: 'col-1', columnName: 'Todo', taskKey: 'T-101',
  title: 'Tên cũ', description: 'Mô tả cũ', priority: 'LOW', assigneeId: null, assigneeIds: [], startDate: null,
  dueDate: '2026-12-30T10:00:00Z', position: 0, statusCategory: 'TODO', labels: [], createdAt: '2026-11-20T08:00:00Z',
  updatedAt: '2026-11-25T08:00:00Z', version: 2, archived: false, archivedAt: null, archivedBy: null,
} as unknown as TaskDetail;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 30)));

describe('TaskDetailModal drafts', () => {
  let root: Root;
  let container: HTMLDivElement;
  let server: TaskDetail;
  let saves: Array<Record<string, unknown>>;
  let answer: (() => void) | null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    HTMLDialogElement.prototype.showModal ??= function showModal() { this.setAttribute('open', ''); };
    HTMLDialogElement.prototype.close ??= function close() { this.removeAttribute('open'); };
    server = TASK;
    saves = [];
    answer = null;
    const request = async (path: string, init?: RequestInit) => {
      if (path.startsWith('/api/v1/tasks/') && init?.method === 'PUT') {
        saves.push(JSON.parse(String(init.body)));
        answer?.();
        server = { ...server, ...saves.at(-1), version: server.version + 1 } as TaskDetail;
        return server;
      }
      if (/^\/api\/v1\/tasks\/[^/]+$/.test(path)) return { ...server, id: path.split('/').at(-1) };
      if (path.endsWith('/checklist-items')) return [{ id: 'item-1', taskId: 'task-1', title: 'Đã có', completed: false, position: 0 }];
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    };
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'a@devflow.vn', fullName: 'A', avatarUrl: null }, ready: true, sessionGeneration: 1,
      request,
    } as unknown as ReturnType<typeof authModule.useAuth>);
  });
  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
  });

  const show = async (node: ReactNode) => { await act(async () => root.render(node)); await settle(); };
  const testId = (id: string) => container.querySelector<HTMLButtonElement>(`[data-testid="${id}"]`);
  const button = (text: string) => Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.trim() === text)!;
  const named = (name: string) => container.querySelector<HTMLButtonElement>(`button[aria-label="${name}"]`)!;
  const press = async (item: HTMLElement) => { await act(async () => item.click()); await settle(); };
  const type = (selector: string, value: string) => act(async () => {
    const field = container.querySelector<HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement>(selector)!;
    Object.getOwnPropertyDescriptor(Object.getPrototypeOf(field), 'value')!.set!.call(field, value);
    field.dispatchEvent(new Event(field instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
  });
  const asks = () => container.querySelector('[role="alertdialog"]') !== null;
  const editAll = async () => {
    await press(testId('task-edit-title')!);
    await press(testId('task-edit-description')!);
    await type('#task-title-input', 'Tên mới');
    await type('#task-description', 'Mô tả dở dang');
    await type('#task-priority-select', 'URGENT');
  };

  it('saves only the part whose button was pressed and keeps the other drafts', async () => {
    await show(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    await editAll();
    await press(button('Lưu tiêu đề'));
    expect(saves).toEqual([expect.objectContaining({ title: 'Tên mới', description: 'Mô tả cũ', priority: 'LOW', dueDate: TASK.dueDate })]);
    expect(container.querySelector('#task-title-input')).toBeNull();
    expect(document.activeElement).toBe(testId('task-edit-title'));
    expect(container.querySelector<HTMLTextAreaElement>('#task-description')!.value).toBe('Mô tả dở dang');
    expect(container.querySelector<HTMLSelectElement>('#task-priority-select')!.value).toBe('URGENT');

    await press(button('Lưu thuộc tính'));
    expect(saves.at(-1)).toMatchObject({ title: 'Tên mới', description: 'Mô tả cũ', priority: 'URGENT' });
    expect(container.querySelector<HTMLTextAreaElement>('#task-description')!.value).toBe('Mô tả dở dang');
    await press(button('Lưu mô tả'));
    expect(saves.at(-1)).toMatchObject({ title: 'Tên mới', description: 'Mô tả dở dang', priority: 'URGENT' });
    expect(container.textContent).not.toContain('Chưa lưu');
  });

  it('saves the part of the field in which Enter was pressed', async () => {
    await show(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    await editAll();
    await act(async () => container.querySelector('#task-due-input')!
      .dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })));
    await settle();
    expect(saves).toEqual([expect.objectContaining({ title: 'Tên cũ', description: 'Mô tả cũ', priority: 'URGENT' })]);
    expect(container.querySelector<HTMLInputElement>('#task-title-input')!.value).toBe('Tên mới');
  });

  it('sends one part after a conflict was merged as well', async () => {
    answer = () => {
      answer = null;
      server = { ...server, version: 3, dueDate: '2027-01-05T10:00:00Z' };
      throw new ApiError('Conflict', 412);
    };
    await show(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    await editAll();
    await press(button('Lưu tiêu đề'));
    await press(button('Nạp bản mới và giữ phần đang sửa'));
    await press(button('Lưu tiêu đề'));
    expect(saves.at(-1)).toMatchObject({ title: 'Tên mới', description: 'Mô tả cũ', priority: 'LOW', dueDate: '2027-01-05T10:00:00Z' });
    expect(container.querySelector<HTMLTextAreaElement>('#task-description')!.value).toBe('Mô tả dở dang');
  });

  it('has only "Cancel" to give up a title', async () => {
    await show(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    await press(testId('task-edit-title')!);
    await type('#task-title-input', 'Tên mới');
    expect(testId('task-edit-title')).toBeNull();
    await press(button('Hủy'));
    expect(container.querySelector('#task-title-input')).toBeNull();
    expect(document.activeElement).toBe(testId('task-edit-title'));
  });

  it('asks before text of the checklist is lost, and blocks archiving until then', async () => {
    const onSelectTask = vi.fn();
    const onClose = vi.fn();
    await show(<TaskDetailModal taskId="task-1" canEdit taskOrder={['task-1', 'task-2']} onSelectTask={onSelectTask}
      workspaceRole="OWNER" onArchiveChanged={vi.fn()} onClose={onClose} onSaved={vi.fn()} />);
    const add = 'input[placeholder="Thêm mục kiểm tra mới…"]';
    await type(add, 'Mục chưa thêm');
    await press(named('Công việc sau'));
    expect(asks()).toBe(true);
    await press(button('Tiếp tục sửa'));
    expect(container.querySelector<HTMLInputElement>(add)!.value).toBe('Mục chưa thêm');
    await press(named('Đóng cửa sổ chi tiết'));
    expect(asks()).toBe(true);
    expect(onSelectTask).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    await press(button('Tiếp tục sửa'));
    await type(add, '');
    await press(named('Công việc sau'));
    expect(onSelectTask).toHaveBeenCalledWith('task-2');
  });

  it('steps to the present neighbour when the list changed while the question was open', async () => {
    const onSelectTask = vi.fn();
    const view = (order: string[]) => (
      <TaskDetailModal taskId="task-1" canEdit taskOrder={order} onSelectTask={onSelectTask} onClose={vi.fn()} onSaved={vi.fn()} />
    );
    await show(view(['task-1', 'task-2', 'task-3']));
    await press(testId('task-edit-title')!);
    await type('#task-title-input', 'Tên mới');
    await press(named('Công việc sau'));
    await show(view(['task-1', 'task-3']));
    await press(button('Bỏ thay đổi'));
    expect(onSelectTask).toHaveBeenCalledExactlyOnceWith('task-3');
  });

  it('holds the Back button and links while something is unsaved', async () => {
    const page = <TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />;
    const router = createMemoryRouter([{ path: '*', element: page }], { initialEntries: ['/my-tasks', '/boards/board-1?task=task-1'], initialIndex: 1 });
    const at = () => router.state.location.pathname + router.state.location.search;
    await show(<RouterProvider router={router} />);
    await press(testId('task-edit-title')!);
    await type('#task-title-input', 'Tên mới');

    await act(async () => { await router.navigate(-1); });
    await settle();
    expect(asks()).toBe(true);
    await press(button('Tiếp tục sửa'));
    expect(at()).toBe('/boards/board-1?task=task-1');
    expect(container.querySelector<HTMLInputElement>('#task-title-input')!.value).toBe('Tên mới');

    // Another task or a closed one would drop the draft too, a different view of the board would not.
    for (const target of ['/boards/board-1?task=task-2', '/boards/board-1']) {
      await act(async () => { await router.navigate(target); });
      await settle();
      expect(asks()).toBe(true);
      await press(button('Tiếp tục sửa'));
    }
    await act(async () => { await router.navigate('/boards/board-1?task=task-1&view=list'); });
    expect(asks()).toBe(false);

    await act(async () => { await router.navigate('/my-tasks'); });
    await settle();
    await press(button('Bỏ thay đổi'));
    expect(at()).toBe('/my-tasks');
  });
});
