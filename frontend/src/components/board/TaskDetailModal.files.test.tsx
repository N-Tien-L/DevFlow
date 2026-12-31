// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import * as boardApi from '../../api/boardApi';
import { ApiError, type TaskAttachment, type TaskComment, type TaskDetail } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const task: TaskDetail = {
  id: 'task-1', taskKey: 'T-007', boardId: 'board-1', workspaceId: 'ws-1', columnId: 'col-1', title: 'Chỉnh nút', description: null,
  priority: 'MEDIUM', assigneeId: null, dueDate: null, position: 0, statusCategory: 'IN_PROGRESS', labels: [],
  createdAt: '2026-12-30T08:00:00Z', updatedAt: '2026-12-30T08:00:00Z', version: 1, archived: false, archivedAt: null, archivedBy: null,
};
const file = (id: string, extra: Partial<TaskAttachment> = {}): TaskAttachment => ({
  id, taskId: 'task-1', filename: `${id}.pdf`, contentType: 'application/pdf', byteSize: 10, uploaderId: 'user-2',
  createdAt: '2026-12-29T08:00:00Z', image: false, ...extra,
});
const comment: TaskComment = {
  id: 'c-1', taskId: 'task-1', authorId: 'user-1', content: 'Nút bị lệch', createdAt: '2026-12-30T08:00:00Z',
  updatedAt: '2026-12-30T08:00:00Z', editedAt: null, version: 0,
};

describe('files of comments', () => {
  let root: Root;
  let container: HTMLDivElement;
  let listed: TaskAttachment[] | Error;

  beforeEach(() => {
    HTMLDialogElement.prototype.showModal ??= function showModal() { this.setAttribute('open', ''); };
    HTMLDialogElement.prototype.close ??= function close() { this.removeAttribute('open'); };
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    listed = [file('old'), file('linked', { commentId: 'c-1' })];
    const request = async (path: string) => {
      if (path === '/api/v1/tasks/task-1') return task;
      if (path === '/api/v1/tasks/task-1/attachments') {
        if (listed instanceof Error) throw listed;
        return { items: listed, maxFileBytes: 1000, workspaceQuotaBytes: 1, workspaceUsedBytes: 0, maxAttachmentsPerTask: 20 };
      }
      if (path.includes('/comments?')) return { items: [{ ...comment, attachments: [file('linked', { commentId: 'c-1' })] }], page: 0, totalPages: 1, totalElements: 1 };
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    };
    const auth = {
      user: { id: 'user-1', email: 'a@devflow.vn', fullName: 'Minh Anh', avatarUrl: null }, ready: true, sessionGeneration: 1, request: vi.fn(request),
    };
    vi.spyOn(authModule, 'useAuth').mockReturnValue(auth as unknown as ReturnType<typeof authModule.useAuth>);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
  });

  const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));
  const open = async () => {
    await act(async () => root.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
  };
  const box = () => container.querySelector<HTMLTextAreaElement>('textarea[maxlength="5000"]')!;
  const paste = (...files: File[]) => act(async () => {
    const event = new Event('paste', { bubbles: true, cancelable: true });
    Object.defineProperty(event, 'clipboardData', { value: { files } });
    box().dispatchEvent(event);
  });
  const send = async () => {
    await act(async () => Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.trim() === 'Gửi')!.click());
    await settle();
  };

  it('shows earlier files among the comments by time, and a comment with its own', async () => {
    await open();
    const thread = container.querySelector('section[aria-label="Bình luận"] ul')!;
    expect(Array.from(thread.children).map((item) => item.textContent)).toEqual([
      expect.stringContaining('đã đính kèm tệp'), expect.stringContaining('Nút bị lệch'),
    ]);
    expect(thread.textContent!.match(/linked\.pdf/g)).toHaveLength(1);
  });

  it('uploads a pasted image and sends it with a comment without text', async () => {
    const upload = vi.spyOn(boardApi, 'uploadTaskAttachment').mockResolvedValue(file('new'));
    const create = vi.spyOn(boardApi, 'createTaskComment').mockResolvedValue({ ...comment, id: 'c-2', content: '' });
    await open();
    await paste(new File(['x'], 'shot.png', { type: 'image/png' }));
    expect(container.textContent).toContain('shot.png');
    expect(upload).not.toHaveBeenCalled();
    await send();
    expect(create).toHaveBeenCalledWith(expect.anything(), 'task-1', '', [], ['new']);
    expect(container.textContent).not.toContain('shot.png');
  });

  it('keeps the text and the other files when one is refused', async () => {
    vi.spyOn(boardApi, 'uploadTaskAttachment').mockImplementation(async (_request, _task, item) => {
      if (item.name === 'bad.exe') throw new ApiError('no', 400, { status: 400, code: 'EXECUTABLE_FILE_REJECTED' });
      return file('ok-up');
    });
    const create = vi.spyOn(boardApi, 'createTaskComment');
    await open();
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(box(), 'Xem ảnh');
      box().dispatchEvent(new Event('input', { bubbles: true }));
    });
    await paste(new File(['x'], 'ok.png'), new File(['x'], 'bad.exe'), new File(['x'.repeat(2000)], 'big.png'));
    expect(container.textContent).toContain('vượt quá giới hạn');
    await send();
    expect(create).not.toHaveBeenCalled();
    expect(box().value).toBe('Xem ảnh');
    expect(container.textContent).toContain('bad.exe:');
    expect(container.querySelector('[aria-label="Bỏ tệp ok.png"]')).not.toBeNull();
    expect(container.querySelector('[aria-label="Bỏ tệp bad.exe"]')).toBeNull();
  });

  it('keeps a file for another try when the upload fails for another reason', async () => {
    vi.spyOn(boardApi, 'uploadTaskAttachment').mockRejectedValueOnce(new ApiError('down', 503)).mockResolvedValue(file('new'));
    const create = vi.spyOn(boardApi, 'createTaskComment').mockResolvedValue({ ...comment, id: 'c-2', content: '' });
    await open();
    await paste(new File(['x'], 'shot.png', { type: 'image/png' }));
    await send();
    expect(container.querySelector('[aria-label="Bỏ tệp shot.png"]')).not.toBeNull();
    await send();
    expect(create).toHaveBeenCalledWith(expect.anything(), 'task-1', '', [], ['new']);
  });

  it('does not delete a file of a comment that was published although its answer was lost', async () => {
    vi.spyOn(boardApi, 'uploadTaskAttachment').mockImplementation(async (_request, _task, item) => file(item.name === 'a.png' ? 'used' : 'unused'));
    vi.spyOn(boardApi, 'createTaskComment').mockRejectedValue(new ApiError('timeout', 0, null, true));
    const remove = vi.spyOn(boardApi, 'deleteTaskAttachment').mockResolvedValue(undefined);
    await open();
    await paste(new File(['x'], 'a.png'), new File(['x'], 'b.png'));
    await send();
    listed = [file('used', { commentId: 'c-9' }), file('unused')];
    for (const name of ['a.png', 'b.png']) {
      await act(async () => container.querySelector<HTMLButtonElement>(`[aria-label="Bỏ tệp ${name}"]`)!.click());
      await settle();
    }
    expect(remove.mock.calls.map((call) => call[1])).toEqual(['unused']);
  });

  it('takes at most ten files', async () => {
    await open();
    await paste(...Array.from({ length: 11 }, (_, index) => new File(['x'], `f${index}.png`)));
    expect(container.querySelectorAll('[aria-label^="Bỏ tệp"]')).toHaveLength(10);
    expect(container.textContent).toContain('tối đa 10 tệp');
  });

  it('keeps the comments when the files cannot be listed and offers a retry', async () => {
    listed = new ApiError('down', 503);
    await open();
    expect(container.textContent).toContain('Nút bị lệch');
    expect(container.textContent).toContain('Không tải được tệp đính kèm.');
    listed = [file('old')];
    await act(async () => Array.from(container.querySelectorAll('[role="alert"]')).find((item) => item.textContent?.includes('tệp đính kèm'))!.querySelector('button')!.click());
    await settle();
    expect(container.textContent).toContain('old.pdf');
  });
});
