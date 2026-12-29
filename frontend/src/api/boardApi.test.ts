import { describe, expect, it, vi } from 'vitest';
import {
  confirmTaskAttachment,
  createBoard,
  createBoardFilterPreset,
  createBoardFromDraft,
  createColumn,
  createTask,
  createTaskChecklistItem,
  createTaskLink,
  deleteBoard,
  deleteBoardFilterPreset,
  deleteColumn,
  deleteTask,
  deleteTaskAttachment,
  deleteTaskChecklistItem,
  deleteTaskLink,
  executeBoardBulkAction,
  getBoardSchedule,
  getTaskAttachmentDownloadUrl,
  getTaskWatchers,
  inferAttachmentContentType,
  listBoardFilterPresets,
  listTaskAttachments,
  listTaskChecklistItems,
  listTaskLinks,
  moveTask,
  patchTaskEstimation,
  patchTaskSchedule,
  presignTaskAttachment,
  subscribeTaskWatcher,
  unsubscribeTaskWatcher,
  updateBoard,
  updateColumn,
  updateTaskChecklistItem,
  uploadFileToPresignedUrl,
  uploadTaskAttachment,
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

  it('checklist API helpers hit task-scoped checklist endpoints and trim titles', async () => {
    const request = vi.fn().mockResolvedValue([]) as unknown as ApiRequest;
    const controller = new AbortController();

    await listTaskChecklistItems(request, 'task-1', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items', { signal: controller.signal });

    await createTaskChecklistItem(request, 'task-1', '  Viết unit test  ');
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items', {
      method: 'POST',
      body: JSON.stringify({ title: 'Viết unit test' }),
    });

    await updateTaskChecklistItem(request, 'task-1', 'item-9', { completed: true });
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items/item-9', {
      method: 'PATCH',
      body: JSON.stringify({ completed: true }),
    });

    await updateTaskChecklistItem(request, 'task-1', 'item-9', { title: '  Đổi tên  ', position: 0 });
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items/item-9', {
      method: 'PATCH',
      body: JSON.stringify({ title: 'Đổi tên', position: 0 }),
    });

    await deleteTaskChecklistItem(request, 'task-1', 'item-9', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items/item-9', {
      method: 'DELETE',
      signal: controller.signal,
    });
  });

  it('watcher API helpers call GET/POST/DELETE /api/v1/tasks/:taskId/watchers', async () => {
    const request = vi.fn().mockResolvedValue({ taskId: 'task-1', watcherCount: 1, watching: true, watcherIds: ['u-1'] }) as unknown as ApiRequest;
    const controller = new AbortController();

    await getTaskWatchers(request, 'task-1', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/watchers', { signal: controller.signal });

    await subscribeTaskWatcher(request, 'task-1', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/watchers', {
      method: 'POST',
      signal: controller.signal,
    });

    await unsubscribeTaskWatcher(request, 'task-1', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/watchers', {
      method: 'DELETE',
      signal: controller.signal,
    });
  });

  it('supports presign, direct PUT upload, confirm, list, download, and delete attachment APIs', async () => {
    const originalFetch = globalThis.fetch;
    const fetchMock = vi.fn(async () => new Response(null, { status: 200 }));
    globalThis.fetch = fetchMock as unknown as typeof fetch;
    try {
      const request = vi.fn(async (path: string) => {
        if (path.endsWith('/attachments/presign')) {
          return {
            attachmentId: 'att-1',
            uploadUrl: 'http://localhost:9000/bucket/key?sig=abc',
            expiresAt: '2026-12-13T04:10:00Z',
            requiredHeaders: { 'Content-Type': 'text/markdown', 'Content-Length': '5' },
            sanitizedFilename: 'notes.md',
            contentType: 'text/markdown',
            byteSize: 5,
          };
        }
        if (path.endsWith('/attachments')) {
          return {
            id: 'att-1',
            taskId: 'task-1',
            filename: 'notes.md',
            contentType: 'text/markdown',
            byteSize: 5,
            uploaderId: 'user-1',
            createdAt: '2026-12-13T04:05:00Z',
            image: false,
          };
        }
        return {};
      }) as unknown as ApiRequest;

      const file = new File(['hello'], 'notes.md', { type: '' });
      expect(inferAttachmentContentType(file)).toBe('text/markdown');
      expect(inferAttachmentContentType({ name: 'bundle.zip', type: 'application/x-zip-compressed' }))
        .toBe('application/zip');
      expect(inferAttachmentContentType({ name: 'report.CSV', type: 'application/vnd.ms-excel' }))
        .toBe('text/csv');
      expect(inferAttachmentContentType({ name: 'legacy.xls', type: 'application/vnd.ms-excel' }))
        .toBe('application/vnd.ms-excel');

      const stages: string[] = [];
      const confirmed = await uploadTaskAttachment(request, 'task-1', file, {
        onStageChange: (stage) => stages.push(stage),
      });
      expect(stages).toEqual(['presigning', 'uploading', 'confirming']);
      expect(confirmed.id).toBe('att-1');

      expect(fetchMock).toHaveBeenCalledTimes(1);
      const [, putInit] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
      expect((putInit.headers as Record<string, string>)['Content-Type']).toBe('text/markdown');
      expect((putInit.headers as Record<string, string>)['Content-Length']).toBeUndefined();
      expect(putInit.credentials).toBe('omit');

      await listTaskAttachments(request, 'task-1');
      await presignTaskAttachment(request, 'task-1', { filename: 'a.png', contentType: 'image/png', byteSize: 10 });
      await confirmTaskAttachment(request, 'task-1', 'att-1');
      await getTaskAttachmentDownloadUrl(request, 'att-1', 'inline');
      await deleteTaskAttachment(request, 'att-1');
      await uploadFileToPresignedUrl('http://localhost:9000/bucket/k', file, { 'Content-Type': 'text/markdown' });

      expect(request).toHaveBeenCalledWith('/api/v1/attachments/att-1/download?disposition=inline', { signal: undefined });
      expect(request).toHaveBeenCalledWith('/api/v1/attachments/att-1', { method: 'DELETE', signal: undefined });

      // Non-http(s) upload URLs are rejected before calling fetch
      await expect(
        uploadFileToPresignedUrl('javascript:alert(1)', file, { 'Content-Type': 'text/markdown' }),
      ).rejects.toMatchObject({ status: 400 });
      await expect(
        uploadFileToPresignedUrl('file:///etc/passwd', file, { 'Content-Type': 'text/markdown' }),
      ).rejects.toMatchObject({ status: 400 });
      await expect(
        uploadFileToPresignedUrl('not-a-valid-url', file, { 'Content-Type': 'text/markdown' }),
      ).rejects.toMatchObject({ status: 400 });
      expect(fetchMock).toHaveBeenCalledTimes(2);
    } finally {
      globalThis.fetch = originalFetch;
    }
  });

  it('filter preset and bulk action API helpers target T-068 routes and forward AbortSignal', async () => {
    const request = vi.fn().mockResolvedValue({}) as unknown as ApiRequest;
    const controller = new AbortController();

    await listBoardFilterPresets(request, 'board-1', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/filter-presets', { signal: controller.signal });

    await createBoardFilterPreset(request, 'board-1', {
      name: '  Urgent Bugs  ',
      scope: 'BOARD',
      criteria: {
        text: 'auth',
        assigneeId: 'unassigned',
        priority: 'URGENT',
        labelIds: ['lbl-1'],
        due: 'OVERDUE',
        issueType: 'BUG',
        blockedOnly: true,
      },
    }, controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/filter-presets', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Urgent Bugs',
        scope: 'BOARD',
        criteria: {
          text: 'auth',
          assigneeId: 'unassigned',
          priority: 'URGENT',
          labelIds: ['lbl-1'],
          due: 'OVERDUE',
          issueType: 'BUG',
          blockedOnly: true,
        },
      }),
      signal: controller.signal,
    });

    await deleteBoardFilterPreset(request, 'board-1', 'preset-9', controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/filter-presets/preset-9', {
      method: 'DELETE',
      signal: controller.signal,
    });

    await executeBoardBulkAction(request, 'board-1', {
      action: 'MOVE',
      taskIds: ['t-1', 't-2'],
      destinationColumnId: 'col-2',
    }, controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/bulk-actions', {
      method: 'POST',
      body: JSON.stringify({
        action: 'MOVE',
        taskIds: ['t-1', 't-2'],
        destinationColumnId: 'col-2',
      }),
      signal: controller.signal,
    });

    await moveTask(request, 't-1', 'col-1', 0, controller.signal);
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/t-1/move', {
      method: 'PATCH',
      body: JSON.stringify({ columnId: 'col-1', position: 0 }),
      signal: controller.signal,
    });
  });

  it('supports WIP limits on columns, task schedule PATCH with If-Match, and GET board schedule (T-074)', async () => {
    const request = vi.fn().mockResolvedValue({}) as unknown as ApiRequest;
    const controller = new AbortController();

    await createColumn(request, 'board-1', { name: 'Đang làm', statusCategory: 'IN_PROGRESS', wipLimit: 3 });
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/columns', {
      method: 'POST',
      body: JSON.stringify({ name: 'Đang làm', statusCategory: 'IN_PROGRESS', wipLimit: 3 }),
    });

    await updateColumn(request, 'col-1', { wipLimit: null });
    expect(request).toHaveBeenCalledWith('/api/v1/columns/col-1', {
      method: 'PATCH',
      body: JSON.stringify({ wipLimit: null }),
    });

    await patchTaskSchedule(
      request,
      { id: 'task-9', version: 4 },
      { startDate: '2026-12-10T09:00:00.000Z', dueDate: null },
      controller.signal,
    );
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-9/schedule', {
      method: 'PATCH',
      headers: { 'If-Match': '"task-task-9-v4"' },
      body: JSON.stringify({ startDate: '2026-12-10T09:00:00.000Z', dueDate: null }),
      signal: controller.signal,
    });

    await getBoardSchedule(request, 'board-1', { from: '2026-12-01', to: '2026-12-31' }, controller.signal);
    expect(request).toHaveBeenCalledWith(
      '/api/v1/boards/board-1/schedule?from=2026-12-01&to=2026-12-31',
      { signal: controller.signal },
    );
  });

  it('createBoardFromDraft posts reviewed draft with Idempotency-Key header, AbortSignal, and trimmed fields (T-073)', async () => {
    const request = vi.fn().mockResolvedValue({ id: 'board-new' }) as unknown as ApiRequest;
    const controller = new AbortController();

    await createBoardFromDraft(
      request,
      'ws-1',
      {
        name: '  Roadmap Q1  ',
        columns: [
          { name: '  Backlog  ', statusCategory: 'TODO' },
          { name: 'Done', statusCategory: 'DONE' },
        ],
        tasks: [
          { columnIndex: 0, title: '  Viết spec  ', description: '  Chi tiết  ' },
          { columnIndex: 1, title: 'Hoàn tất setup', description: '   ' },
        ],
      },
      { idempotencyKey: 'key-uuid-1', signal: controller.signal },
    );

    expect(request).toHaveBeenCalledWith('/api/v1/workspaces/ws-1/boards/from-draft', {
      method: 'POST',
      headers: { 'Idempotency-Key': 'key-uuid-1' },
      body: JSON.stringify({
        name: 'Roadmap Q1',
        columns: [
          { name: 'Backlog', statusCategory: 'TODO' },
          { name: 'Done', statusCategory: 'DONE' },
        ],
        tasks: [
          { columnIndex: 0, title: 'Viết spec', description: 'Chi tiết' },
          { columnIndex: 1, title: 'Hoàn tất setup', description: null },
        ],
      }),
      signal: controller.signal,
    });

    await createBoardFromDraft(request, 'ws/2', {
      name: 'Plain Board',
      columns: [
        { name: 'Todo', statusCategory: 'TODO' },
        { name: 'Done', statusCategory: 'DONE' },
      ],
      tasks: [{ columnIndex: 0, title: 'Init' }],
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/workspaces/ws%2F2/boards/from-draft', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Plain Board',
        columns: [
          { name: 'Todo', statusCategory: 'TODO' },
          { name: 'Done', statusCategory: 'DONE' },
        ],
        tasks: [{ columnIndex: 0, title: 'Init', description: null }],
      }),
    });
  });
});
