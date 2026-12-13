import { describe, expect, it, vi } from 'vitest';
import {
  createBoard,
  createColumn,
  createTask,
  createTaskLink,
  deleteBoard,
  deleteColumn,
  deleteTask,
  deleteTaskLink,
  listTaskLinks,
  patchTaskEstimation,
  updateBoard,
  updateColumn,
  type ApiRequest,
} from './boardApi';

describe('boardApi CRUD helpers', () => {
  it('createBoard trims name and preserves optional description', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'board-1' }) as unknown as ApiRequest;
    await createBoard(request, { workspaceId: 'ws-1', name: '  Sprint 12  ', description: 'Mục tiêu sprint' });
    expect(request).toHaveBeenCalledWith('/api/v1/boards', {
      method: 'POST',
      body: JSON.stringify({ workspaceId: 'ws-1', name: 'Sprint 12', description: 'Mục tiêu sprint' }),
    });
  });

  it('createBoard omits description when undefined', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'board-1' }) as unknown as ApiRequest;
    await createBoard(request, { workspaceId: 'ws-1', name: 'Core' });
    expect(request).toHaveBeenCalledWith('/api/v1/boards', {
      method: 'POST',
      body: JSON.stringify({ workspaceId: 'ws-1', name: 'Core' }),
    });
  });

  it('updateBoard omits undefined fields so restore sends only archived', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'board-1' }) as unknown as ApiRequest;
    await updateBoard(request, 'board-1', { archived: false });
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1', {
      method: 'PATCH',
      body: JSON.stringify({ archived: false }),
    });
  });

  it('updateBoard preserves explicit null description for clearing', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'board-1' }) as unknown as ApiRequest;
    await updateBoard(request, 'board-1', { name: '  Tên mới  ', description: null });
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Tên mới', description: null }),
    });
  });

  it('deleteBoard calls DELETE /api/v1/boards/:boardId', async () => {
    const request = vi.fn().mockResolvedValue(undefined) as unknown as ApiRequest;
    await deleteBoard(request, 'board-9');
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-9', { method: 'DELETE' });
  });

  it('createColumn trims name and sends statusCategory', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'col-1' }) as unknown as ApiRequest;
    await createColumn(request, 'board-1', { name: '  Cần làm ', statusCategory: 'TODO' });
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/columns', {
      method: 'POST',
      body: JSON.stringify({ name: 'Cần làm', statusCategory: 'TODO' }),
    });
  });

  it('updateColumn omits undefined fields', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'col-1' }) as unknown as ApiRequest;
    await updateColumn(request, 'col-1', { name: '  Đang xử lý ' });
    expect(request).toHaveBeenCalledWith('/api/v1/columns/col-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Đang xử lý' }),
    });
  });

  it('deleteColumn calls DELETE /api/v1/columns/:columnId', async () => {
    const request = vi.fn().mockResolvedValue(undefined) as unknown as ApiRequest;
    await deleteColumn(request, 'col-2');
    expect(request).toHaveBeenCalledWith('/api/v1/columns/col-2', { method: 'DELETE' });
  });

  it('createTask supports optional assigneeId and dueDate', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'task-1' }) as unknown as ApiRequest;
    await createTask(request, 'col-1', {
      title: 'Tích hợp API',
      description: 'Chi tiết',
      priority: 'HIGH',
      assigneeId: 'user-1',
      dueDate: '2026-12-20T10:00:00.000Z',
    });
    expect(request).toHaveBeenCalledWith('/api/v1/columns/col-1/tasks', {
      method: 'POST',
      body: JSON.stringify({
        title: 'Tích hợp API',
        description: 'Chi tiết',
        priority: 'HIGH',
        assigneeId: 'user-1',
        dueDate: '2026-12-20T10:00:00.000Z',
      }),
    });
  });

  it('deleteTask calls DELETE /api/v1/tasks/:taskId', async () => {
    const request = vi.fn().mockResolvedValue(undefined) as unknown as ApiRequest;
    await deleteTask(request, 'task-7');
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-7', { method: 'DELETE' });
  });

  it('createTask supports additive issueType and storyPoints', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'task-2' }) as unknown as ApiRequest;
    await createTask(request, 'col-1', {
      title: 'Fix login race',
      issueType: 'BUG',
      storyPoints: 5,
    });
    expect(request).toHaveBeenCalledWith('/api/v1/columns/col-1/tasks', {
      method: 'POST',
      body: JSON.stringify({
        title: 'Fix login race',
        issueType: 'BUG',
        storyPoints: 5,
      }),
    });
  });

  it('patchTaskEstimation sends If-Match, omits undefined fields, and preserves explicit null storyPoints', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'task-1', version: 4 }) as unknown as ApiRequest;
    await patchTaskEstimation(request, { id: 'task-1', version: 3 }, { issueType: 'FEATURE' });
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1', {
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-1-v3"' },
      body: JSON.stringify({ issueType: 'FEATURE' }),
      signal: undefined,
    });

    await patchTaskEstimation(request, { id: 'task-1', version: 4 }, { storyPoints: null });
    expect(request).toHaveBeenLastCalledWith('/api/v1/tasks/task-1', {
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-1-v4"' },
      body: JSON.stringify({ storyPoints: null }),
      signal: undefined,
    });
  });

  it('listTaskLinks, createTaskLink, and deleteTaskLink target /api/v1/tasks/:taskId/links', async () => {
    const request = vi.fn().mockResolvedValue({}) as unknown as ApiRequest;
    await listTaskLinks(request, 'task-1');
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/links', { signal: undefined });

    await createTaskLink(request, 'task-1', { direction: 'BLOCKS', targetTaskId: 'task-2' });
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/links', {
      method: 'POST',
      body: JSON.stringify({ direction: 'BLOCKS', targetTaskId: 'task-2' }),
      signal: undefined,
    });

    await deleteTaskLink(request, 'task-1', 'link-9');
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/links/link-9', {
      method: 'DELETE',
      signal: undefined,
    });
  });
});
