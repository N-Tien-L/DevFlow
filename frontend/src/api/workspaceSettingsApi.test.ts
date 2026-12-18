// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from './boardApi';
import {
  buildAuditExportQuery,
  deleteWorkspace,
  downloadAuditLogExport,
  getWorkspaceSettings,
  listAuditLogs,
  triggerAuditExportDownload,
  updateWorkspaceSettings,
} from './workspaceSettingsApi';
import { ApiError } from '../types/board';

describe('workspaceSettingsApi', () => {
  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
    vi.restoreAllMocks();
  });

  it('reads and patches workspace settings using explicit presence fields only', async () => {
    const request = vi.fn(async () => ({
      id: 'ws-1',
      name: 'Acme',
      slug: 'acme',
      defaultBoardId: null,
    })) as unknown as ApiRequest;
    const signal = new AbortController().signal;

    await getWorkspaceSettings(request, 'ws 1', signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/workspaces/ws%201/settings', { signal });

    await updateWorkspaceSettings(request, 'ws-1', { name: 'Acme 2' }, signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/workspaces/ws-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Acme 2' }),
      signal,
    });

    await updateWorkspaceSettings(request, 'ws-1', { defaultBoardId: null }, signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/workspaces/ws-1', {
      method: 'PATCH',
      body: JSON.stringify({ defaultBoardId: null }),
      signal,
    });

    await updateWorkspaceSettings(request, 'ws-1', { name: 'Both', defaultBoardId: 'b-1' }, signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/workspaces/ws-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Both', defaultBoardId: 'b-1' }),
      signal,
    });
  });

  it('deletes a workspace with an unmodified confirmationName and forwards the signal', async () => {
    const request = vi.fn(async () => undefined) as unknown as ApiRequest;
    const signal = new AbortController().signal;

    await deleteWorkspace(request, 'ws-1', ' Công ty ', signal);
    expect(request).toHaveBeenCalledWith('/api/v1/workspaces/ws-1', {
      method: 'DELETE',
      body: JSON.stringify({ confirmationName: ' Công ty ' }),
      signal,
    });
  });

  it('serializes audit list filters and preserves page only for the list endpoint', async () => {
    const request = vi.fn(async () => ({
      items: [],
      page: 2,
      size: 50,
      hasNext: false,
      pageLimitReached: false,
      cutoff: '2026-12-16T00:00:00Z',
    })) as unknown as ApiRequest;
    const signal = new AbortController().signal;

    await listAuditLogs(request, {
      workspaceId: 'ws-1',
      source: 'AUTH',
      actor: '00000000-0000-0000-0000-000000000000',
      action: 'WORKSPACE_SETTINGS_UPDATED',
      from: '2026-01-01T00:00:00Z',
      to: '2026-12-31T23:59:59Z',
      cutoff: '2026-12-16T00:00:00.123456Z',
      page: 2,
    }, signal);

    const path = (request as unknown as ReturnType<typeof vi.fn>).mock.calls[0][0] as string;
    expect(path.startsWith('/api/v1/audit-logs?')).toBe(true);
    const params = new URLSearchParams(path.split('?')[1]);
    expect(params.get('workspaceId')).toBe('ws-1');
    expect(params.get('source')).toBe('AUTH');
    expect(params.get('actor')).toBe('00000000-0000-0000-0000-000000000000');
    expect(params.get('action')).toBe('WORKSPACE_SETTINGS_UPDATED');
    expect(params.get('from')).toBe('2026-01-01T00:00:00Z');
    expect(params.get('to')).toBe('2026-12-31T23:59:59Z');
    expect(params.get('cutoff')).toBe('2026-12-16T00:00:00.123456Z');
    expect(params.get('page')).toBe('2');
    expect((request as unknown as ReturnType<typeof vi.fn>).mock.calls[0][1]).toEqual({ signal });

    const exportQuery = buildAuditExportQuery({
      workspaceId: 'ws-1',
      source: 'BOARD',
      cutoff: '2026-12-16T00:00:00Z',
    });
    const exportParams = new URLSearchParams(exportQuery);
    expect(exportParams.get('workspaceId')).toBe('ws-1');
    expect(exportParams.get('source')).toBe('BOARD');
    expect(exportParams.get('cutoff')).toBe('2026-12-16T00:00:00Z');
    expect(exportParams.has('page')).toBe(false);
  });

  it('downloads an authenticated CSV/JSON export without page and parses its filename', async () => {
    const fetchMock = vi.fn(async () => new Response('id,action\r\n', {
      status: 200,
      headers: {
        'Content-Type': 'text/csv; charset=UTF-8',
        'Content-Disposition': 'attachment; filename="workspace-audit.csv"',
      },
    }));
    vi.stubGlobal('fetch', fetchMock);
    const getToken = vi.fn(async () => 'jwt-token');

    const result = await downloadAuditLogExport(getToken, {
      workspaceId: 'ws-1',
      format: 'csv',
      source: 'AUTH',
      action: 'WORKSPACE_SETTINGS_UPDATED',
      cutoff: '2026-12-16T00:00:00Z',
    });

    expect(getToken).toHaveBeenCalledWith({ signal: undefined });
    expect(result.filename).toBe('workspace-audit.csv');
    expect(result.blob.type).toMatch(/^text\/csv\b/);
    expect(result.blob.size).toBe('id,action\r\n'.length);
    const [path, init] = fetchMock.mock.calls[0] as unknown as [string, RequestInit];
    expect(path.startsWith('/api/v1/audit-logs/export?')).toBe(true);
    const params = new URLSearchParams(path.split('?')[1]);
    expect(params.get('workspaceId')).toBe('ws-1');
    expect(params.get('format')).toBe('csv');
    expect(params.get('source')).toBe('AUTH');
    expect(params.get('action')).toBe('WORKSPACE_SETTINGS_UPDATED');
    expect(params.get('cutoff')).toBe('2026-12-16T00:00:00Z');
    expect(params.has('page')).toBe(false);
    expect(init.headers).toMatchObject({ Authorization: 'Bearer jwt-token' });
    expect(init.signal).toBeInstanceOf(AbortSignal);
  });

  it('maps non-OK export responses to ApiError with ProblemDetail and retry-after', async () => {
    const cases: Array<{ status: number; body: unknown; headers?: Record<string, string>; expectedCode: string; expectedRetry?: number }> = [
      {
        status: 400,
        body: { code: 'INVALID_EXPORT_PARAMETER', title: 'Bad export', detail: 'page is not allowed' },
        expectedCode: 'INVALID_EXPORT_PARAMETER',
      },
      {
        status: 403,
        body: { code: 'WORKSPACE_PERMISSION_DENIED', title: 'Forbidden' },
        expectedCode: 'WORKSPACE_PERMISSION_DENIED',
      },
      {
        status: 422,
        body: { code: 'AUDIT_EXPORT_LIMIT_EXCEEDED', title: 'Too large' },
        expectedCode: 'AUDIT_EXPORT_LIMIT_EXCEEDED',
      },
      {
        status: 429,
        body: { code: 'AUDIT_EXPORT_BUSY', title: 'Busy', retryAfterSeconds: 7 },
        expectedCode: 'AUDIT_EXPORT_BUSY',
        expectedRetry: 7,
      },
      {
        status: 503,
        body: { code: 'AUDIT_EXPORT_BUSY', title: 'Busy' },
        headers: { 'Retry-After': '5' },
        expectedCode: 'AUDIT_EXPORT_BUSY',
        expectedRetry: 5,
      },
    ];

    for (const testCase of cases) {
      const fetchMock = vi.fn(async () => new Response(JSON.stringify(testCase.body), {
        status: testCase.status,
        headers: { 'Content-Type': 'application/problem+json', ...(testCase.headers ?? {}) },
      }));
      vi.stubGlobal('fetch', fetchMock);
      const rejection = downloadAuditLogExport(async () => 'token', {
        workspaceId: 'ws-1',
        format: 'json',
      });
      await expect(rejection).rejects.toMatchObject({
        name: 'ApiError',
        status: testCase.status,
        problem: expect.objectContaining({
          code: testCase.expectedCode,
          ...(testCase.expectedRetry !== undefined ? { retryAfterSeconds: testCase.expectedRetry } : {}),
        }),
      });
    }
  });

  it('preserves caller aborts and maps network failures to ApiError(0)', async () => {
    const fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);

    const controller = new AbortController();
    let fetchStarted: () => void = () => undefined;
    const started = new Promise<void>((resolve) => { fetchStarted = resolve; });
    fetchMock.mockImplementationOnce((_input: unknown, init: RequestInit) => {
      fetchStarted();
      return new Promise<Response>((_resolve, reject) => {
        const onAbort = () => reject(new DOMException('Aborted', 'AbortError'));
        if (init.signal?.aborted) onAbort();
        else init.signal?.addEventListener('abort', onAbort, { once: true });
      });
    });
    const pending = downloadAuditLogExport(async () => 'token', {
      workspaceId: 'ws-1',
      format: 'csv',
      signal: controller.signal,
    });
    await started;
    controller.abort();
    await expect(pending).rejects.toSatisfy((reason: unknown) => !(reason instanceof ApiError));

    fetchMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));
    await expect(downloadAuditLogExport(async () => 'token', { workspaceId: 'ws-1', format: 'csv' }))
      .rejects.toMatchObject({ name: 'ApiError', status: 0 });
  });

  it('triggers a download and revokes the object URL after the browser reads it', () => {
    vi.useFakeTimers();
    const createObjectURL = vi.fn(() => 'blob:audit-export-1');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);

    triggerAuditExportDownload(new Blob(['id'], { type: 'text/csv' }), 'workspace-audit.csv');

    expect(createObjectURL).toHaveBeenCalledOnce();
    expect(clickSpy).toHaveBeenCalledOnce();
    expect(revokeObjectURL).not.toHaveBeenCalled();

    vi.advanceTimersByTime(9_999);
    expect(revokeObjectURL).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1);
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:audit-export-1');
  });
});
