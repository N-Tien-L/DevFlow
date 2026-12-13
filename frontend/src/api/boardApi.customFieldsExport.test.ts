// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  createBoardCustomField,
  deleteBoardCustomField,
  downloadBoardExport,
  getTaskCustomFields,
  listBoardCustomFields,
  triggerBlobDownload,
  updateBoardCustomField,
  updateTaskCustomFields,
} from './boardApi';
import { ApiError } from '../types/board';

describe('boardApi custom fields and export helpers', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('calls custom field definition and task value endpoints with normalized payloads', async () => {
    const request = vi.fn(async () => ({})) as unknown as Parameters<typeof listBoardCustomFields>[0];

    await listBoardCustomFields(request, 'board-1');
    expect(request).toHaveBeenCalledWith('/api/v1/boards/board-1/custom-fields', { signal: undefined });

    await createBoardCustomField(request, 'board-1', {
      name: '  Mức độ  ',
      fieldType: 'SELECT',
      options: [' P1 ', ' P2 '],
      required: true,
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/custom-fields', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Mức độ',
        fieldType: 'SELECT',
        required: true,
        options: ['P1', 'P2'],
      }),
    });

    await updateBoardCustomField(request, 'board-1', 'field-1', {
      name: '  Ưu tiên  ',
      required: false,
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/custom-fields/field-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Ưu tiên', required: false }),
    });

    await deleteBoardCustomField(request, 'board-1', 'field-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/custom-fields/field-1', {
      method: 'DELETE',
    });

    await getTaskCustomFields(request, 'task-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/tasks/task-1/custom-fields', { signal: undefined });

    await updateTaskCustomFields(request, 'task-1', [
      { fieldId: 'f-1', value: 'Prod' },
      { fieldId: 'f-2', value: 42.5 },
      { fieldId: 'f-3', value: null },
    ]);
    expect(request).toHaveBeenLastCalledWith('/api/v1/tasks/task-1/custom-fields', {
      method: 'PUT',
      body: JSON.stringify({
        values: [
          { fieldId: 'f-1', value: 'Prod' },
          { fieldId: 'f-2', value: 42.5 },
          { fieldId: 'f-3', value: null },
        ],
      }),
    });
  });

  it('downloads authenticated CSV and PDF exports with JWT header and filename sanitization', async () => {
    const getToken = vi.fn(async () => 'jwt-secret-token');
    const csvBlob = new Blob(['\uFEFFBoard,Test'], { type: 'text/csv;charset=UTF-8' });
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(csvBlob, {
        status: 200,
        headers: {
          'Content-Type': 'text/csv;charset=UTF-8',
          'Content-Disposition': 'attachment; filename="board-ke-hoach.csv"',
        },
      }),
    );

    const downloaded = await downloadBoardExport(getToken, 'board-1', 'csv', {
      days: 30,
      includeArchived: true,
    });

    expect(getToken).toHaveBeenCalledOnce();
    expect(fetchMock).toHaveBeenCalledWith(
      '/api/v1/boards/board-1/export/csv?days=30&includeArchived=true',
      expect.objectContaining({
        method: 'GET',
        headers: expect.objectContaining({
          Authorization: 'Bearer jwt-secret-token',
        }),
      }),
    );
    expect(downloaded.filename).toBe('board-ke-hoach.csv');
    expect(downloaded.blob.size).toBeGreaterThan(0);
  });

  it('parses ProblemDetail and Retry-After on 429 export failures and handles network errors', async () => {
    const getToken = vi.fn(async () => 'jwt-token');
    vi.spyOn(globalThis, 'fetch').mockResolvedValueOnce(
      new Response(
        JSON.stringify({ status: 429, code: 'RATE_LIMIT_EXCEEDED', detail: 'Too many requests' }),
        {
          status: 429,
          headers: { 'Content-Type': 'application/problem+json', 'Retry-After': '15' },
        },
      ),
    );

    await expect(downloadBoardExport(getToken, 'board-1', 'pdf')).rejects.toMatchObject({
      name: 'ApiError',
      status: 429,
      problem: expect.objectContaining({ code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 15 }),
    });

    vi.spyOn(globalThis, 'fetch').mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(downloadBoardExport(getToken, 'board-1', 'csv')).rejects.toBeInstanceOf(ApiError);
  });

  it('creates an object URL, triggers anchor download, and immediately revokes the URL', () => {
    const createObjectURL = vi.fn(() => 'blob:devflow-export-1');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);

    triggerBlobDownload(new Blob(['hello'], { type: 'text/csv' }), 'board-demo.csv');

    expect(createObjectURL).toHaveBeenCalledOnce();
    expect(clickSpy).toHaveBeenCalledOnce();
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:devflow-export-1');
  });
});
