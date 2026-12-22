import type { ApiRequest } from './boardApi';
import { parseProblemDetail, problemMessage } from './problemDetail';
import { ApiError } from '../types/board';
import type {
  AuditLogExportDownload,
  AuditLogExportOptions,
  AuditLogPageResponse,
  AuditLogQuery,
  UpdateWorkspaceSettingsPatch,
  WorkspaceSettingsResponse,
} from '../types/audit';

const DEFAULT_EXPORT_TIMEOUT_MS = 60_000;

function workspacePath(workspaceId: string): string {
  return `/api/v1/workspaces/${encodeURIComponent(workspaceId)}`;
}

export function getWorkspaceSettings(request: ApiRequest, workspaceId: string, signal?: AbortSignal) {
  return request<WorkspaceSettingsResponse>(`${workspacePath(workspaceId)}/settings`, { signal });
}

/**
 * Sends only explicitly supplied fields. Omitting `defaultBoardId` preserves the stored value;
 * passing `null` clears it.
 */
export function updateWorkspaceSettings(
  request: ApiRequest,
  workspaceId: string,
  patch: UpdateWorkspaceSettingsPatch,
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name;
  if (patch.defaultBoardId !== undefined) payload.defaultBoardId = patch.defaultBoardId;
  return request<WorkspaceSettingsResponse>(workspacePath(workspaceId), {
    method: 'PATCH',
    body: JSON.stringify(payload),
    signal,
  });
}

/** Deletes a workspace after exact-name confirmation. The confirmation name is never trimmed or altered. */
export function deleteWorkspace(
  request: ApiRequest,
  workspaceId: string,
  confirmationName: string,
  signal?: AbortSignal,
) {
  return request<void>(workspacePath(workspaceId), {
    method: 'DELETE',
    body: JSON.stringify({ confirmationName }),
    signal,
  });
}

function applyAuditParams(params: URLSearchParams, query: AuditLogQuery) {
  params.set('workspaceId', query.workspaceId);
  if (query.source) params.set('source', query.source);
  if (query.actor) params.set('actor', query.actor);
  if (query.action) params.set('action', query.action);
  if (query.from) params.set('from', query.from);
  if (query.to) params.set('to', query.to);
  if (query.cutoff) params.set('cutoff', query.cutoff);
}

function auditQueryString(query: AuditLogQuery): string {
  const params = new URLSearchParams();
  applyAuditParams(params, query);
  if (query.page !== undefined) params.set('page', String(query.page));
  return params.toString();
}

export function listAuditLogs(
  request: ApiRequest,
  query: AuditLogQuery,
  signal?: AbortSignal,
) {
  return request<AuditLogPageResponse>(`/api/v1/audit-logs?${auditQueryString(query)}`, { signal });
}

export function buildAuditExportQuery(query: Omit<AuditLogQuery, 'page'>): string {
  const params = new URLSearchParams();
  applyAuditParams(params, query);
  return params.toString();
}

function parseContentDispositionFilename(header: string | null, fallback: string): string {
  if (!header) return fallback;
  const quoted = /filename="([^"]+)"/i.exec(header);
  const raw = quoted?.[1] ?? /filename=([^;\s]+)/i.exec(header)?.[1];
  if (!raw) return fallback;
  const safe = raw.replace(/[^a-zA-Z0-9._-]/g, '');
  return safe || fallback;
}

function readBlobWithAbort(response: Response, signal: AbortSignal): Promise<Blob> {
  if (signal.aborted) {
    return Promise.reject(new DOMException('The operation was aborted.', 'AbortError'));
  }
  return new Promise<Blob>((resolve, reject) => {
    const onAbort = () => reject(new DOMException('The operation was aborted.', 'AbortError'));
    signal.addEventListener('abort', onAbort, { once: true });
    response.blob().then(
      (value) => {
        signal.removeEventListener('abort', onAbort);
        // A stream may finish after the caller aborted; the result is stale and must be discarded.
        if (signal.aborted) reject(new DOMException('The operation was aborted.', 'AbortError'));
        else resolve(value);
      },
      (error) => {
        signal.removeEventListener('abort', onAbort);
        reject(error);
      },
    );
  });
}

/**
 * Authenticated export download. Never sends `page`, checks `!response.ok` into `parseProblemDetail`,
 * and supports caller abort. Returns the blob without creating any object URL so the page owns revocation.
 */
export async function downloadAuditLogExport(
  getValidAccessToken: (options?: { minValidityMs?: number; signal?: AbortSignal }) => Promise<string>,
  options: AuditLogExportOptions,
): Promise<AuditLogExportDownload> {
  const token = await getValidAccessToken({ signal: options.signal });
  if (options.signal?.aborted) {
    throw new DOMException('The operation was aborted.', 'AbortError');
  }
  const params = new URLSearchParams();
  params.set('workspaceId', options.workspaceId);
  params.set('format', options.format);
  if (options.source) params.set('source', options.source);
  if (options.actor) params.set('actor', options.actor);
  if (options.action) params.set('action', options.action);
  if (options.from) params.set('from', options.from);
  if (options.to) params.set('to', options.to);
  if (options.cutoff) params.set('cutoff', options.cutoff);
  // Deliberately never writes `page`: the API rejects it with 400 INVALID_EXPORT_PARAMETER.
  const path = `/api/v1/audit-logs/export?${params.toString()}`;

  const controller = new AbortController();
  let timedOut = false;
  const onExternalAbort = () => controller.abort();
  if (options.signal) {
    if (options.signal.aborted) controller.abort();
    else options.signal.addEventListener('abort', onExternalAbort, { once: true });
  }
  const timeoutMs = options.timeoutMs ?? DEFAULT_EXPORT_TIMEOUT_MS;
  const timeoutId = globalThis.setTimeout(() => {
    timedOut = true;
    controller.abort();
  }, timeoutMs);

  try {
    let response: Response;
    try {
      response = await fetch(path, {
        method: 'GET',
        headers: {
          Authorization: `Bearer ${token}`,
          Accept: options.format === 'csv'
            ? 'text/csv, application/problem+json'
            : 'application/json, application/problem+json',
        },
        credentials: 'same-origin',
        signal: controller.signal,
      });
    } catch (reason) {
      if (options.signal?.aborted) throw reason;
      if (timedOut) throw new ApiError('Xuất nhật ký quá thời gian chờ. Vui lòng thử lại.', 0);
      throw new ApiError('Không kết nối được máy chủ để xuất nhật ký.', 0);
    }

    if (!response.ok) {
      const contentType = response.headers.get('content-type') ?? '';
      let body: unknown;
      if (contentType.includes('json')) {
        try {
          body = await response.json();
        } catch {
          body = undefined;
        }
      }
      const problem = parseProblemDetail(body, response.status, response.headers);
      throw new ApiError(problemMessage(problem), response.status, problem);
    }

    let blob: Blob;
    try {
      blob = await readBlobWithAbort(response, controller.signal);
    } catch (reason) {
      if (options.signal?.aborted) throw reason;
      if (timedOut) throw new ApiError('Xuất nhật ký quá thời gian chờ. Vui lòng thử lại.', 0);
      throw new ApiError('Không thể tải trọn vẹn tệp nhật ký. Vui lòng thử lại.', 0);
    }

    const fallback = `workspace-audit.${options.format}`;
    const filename = parseContentDispositionFilename(response.headers.get('content-disposition'), fallback);
    const contentType = response.headers.get('content-type')
      ?? (options.format === 'csv' ? 'text/csv; charset=UTF-8' : 'application/json; charset=UTF-8');
    return { blob, filename, contentType };
  } finally {
    globalThis.clearTimeout(timeoutId);
    options.signal?.removeEventListener('abort', onExternalAbort);
  }
}

const BLOB_URL_REVOKE_DELAY_MS = 10_000;

/** Triggers a browser download and revokes the blob object URL once the browser has started reading it. */
export function triggerAuditExportDownload(blob: Blob, filename: string) {
  const objectUrl = URL.createObjectURL(blob);
  const anchor = document.createElement('a');
  try {
    anchor.href = objectUrl;
    anchor.download = filename;
    anchor.rel = 'noopener';
    anchor.style.display = 'none';
    document.body.appendChild(anchor);
    anchor.click();
  } finally {
    anchor.remove();
    globalThis.setTimeout(() => URL.revokeObjectURL(objectUrl), BLOB_URL_REVOKE_DELAY_MS);
  }
}
