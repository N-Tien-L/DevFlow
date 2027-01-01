import {
  ApiError,
  type ArchivedCardPage,
  type AutomationActionConfig,
  type AutomationActionType,
  type AutomationTriggerConfig,
  type AutomationTriggerType,
  type BacklogResponse,
  type BoardActivityPageResponse,
  type BoardAutomationExecution,
  type BoardAutomationRule,
  type BoardBulkActionRequest,
  type BoardBulkActionResponse,
  type BoardCustomField,
  type BoardExportDownload,
  type BoardExportFormat,
  type BoardFilterCriteria,
  type BoardFilterPreset,
  type BoardFilterPresetListResponse,
  type BoardLabel,
  type BoardPageResponse,
  type BoardPresenceResponse,
  type BoardProgressResponse,
  type BoardResponse,
  type BoardScheduleResponse,
  type BurndownReportResponse,
  type CfdReportResponse,
  type ColumnResponse,
  type ColumnStatusCategory,
  type CommentReactionEmoji,
  type CommentReactionsResponse,
  type CompleteSprintResponse,
  type CustomFieldType,
  type DurationReportResponse,
  type FilterPresetScope,
  type MyTaskPageResponse,
  type MyTasksQuery,
  type PresignTaskAttachmentResponse,
  type RecurringCadence,
  type RecurringTaskSchedule,
  type ReorderBacklogTaskResponse,
  type SprintResponse,
  type SprintUnfinishedAction,
  type TaskAttachment,
  type TaskAttachmentDownloadResponse,
  type TaskAttachmentListResponse,
  type TaskCustomFieldValueSubmission,
  type TaskCustomFieldsResponse,
  type TaskTemplate,
  type TaskPageResponse,
  type TaskDetail,
  type TaskIssueType,
  type TaskLinkDirection,
  type TaskLinkResponse,
  type TaskLinksResponse,
  type TaskListItem,
  type TaskPriority,
  type TaskChecklistItem,
  type TaskWatchersResponse,
  type TaskCommentPage,
  type TaskComment,
  type TaskCommentMention,
  type WorkloadReportResponse,
  type WorkspaceMemberPage,
  type WorkspaceSummary,
  type WorkspaceTaskSearchPageResponse,
} from '../types/board';
import { parseProblemDetail, problemMessage } from './problemDetail';
import { translate as t } from '../i18n/translate';

/**
 * Authenticated request options. `timeoutMs` overrides the provider's default 10 s wait for that one call only
 * (the AI endpoints use `AI_REQUEST_TIMEOUT_MS`); it is stripped before `fetch` sees the init.
 */
export type ApiRequestInit = RequestInit & {
  timeoutMs?: number;
  onResponseHeaders?: (headers: Headers) => void;
  manualAuthRetry?: boolean;
};
export type ApiRequest = <T>(path: string, init?: ApiRequestInit) => Promise<T>;

export function listWorkspaces(request: ApiRequest, signal?: AbortSignal) {
  return request<WorkspaceSummary[]>('/api/v1/auth/workspaces', { signal });
}

/** Joins the workspace behind an invitation token; an existing member keeps their role (still 200). */
export function acceptInvitation(request: ApiRequest, token: string) {
  return request<WorkspaceSummary>('/api/v1/auth/invitations/accept', {
    method: 'POST',
    body: JSON.stringify({ token: token.trim() }),
  });
}

export function createWorkspace(request: ApiRequest, name: string) {
  return request<WorkspaceSummary>('/api/v1/auth/workspaces', {
    method: 'POST',
    body: JSON.stringify({ name: name.trim() }),
  });
}

export function listBoards(request: ApiRequest, workspaceId: string, page = 0, signal?: AbortSignal) {
  return request<BoardPageResponse>(`/api/v1/workspaces/${workspaceId}/boards?page=${page}&size=100&includeArchived=true`, { signal });
}

export function createBoard(
  request: ApiRequest,
  input: {
    workspaceId: string;
    name: string;
    description?: string | null;
  },
) {
  const payload: { workspaceId: string; name: string; description?: string | null } = {
    workspaceId: input.workspaceId,
    name: input.name.trim(),
  };
  if (input.description !== undefined) {
    payload.description = input.description;
  }
  return request<BoardResponse>('/api/v1/boards', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export interface DraftColumnInput {
  name: string;
  statusCategory: ColumnStatusCategory;
}

export interface DraftTaskInput {
  columnIndex: number;
  title: string;
  description?: string | null;
  priority?: TaskPriority | null;
  checklist?: string[] | null;
}

export interface CreateBoardFromDraftInput {
  name: string;
  columns: DraftColumnInput[];
  tasks: DraftTaskInput[];
}

export function createBoardFromDraft(
  request: ApiRequest,
  workspaceId: string,
  payload: CreateBoardFromDraftInput,
  options?: { idempotencyKey?: string; signal?: AbortSignal },
) {
  const body = {
    name: payload.name.trim(),
    columns: payload.columns.map((column) => ({
      name: column.name.trim(),
      statusCategory: column.statusCategory,
    })),
    tasks: payload.tasks.map((task) => {
      const trimmedDescription = task.description?.trim();
      const checklist = task.checklist?.map((item) => item.trim()).filter(Boolean) ?? [];
      return {
        columnIndex: task.columnIndex,
        title: task.title.trim(),
        description: trimmedDescription ? trimmedDescription : null,
        ...(task.priority ? { priority: task.priority } : {}),
        ...(checklist.length > 0 ? { checklist } : {}),
      };
    }),
  };
  const idempotencyKey = options?.idempotencyKey?.trim();
  const init: ApiRequestInit = {
    method: 'POST',
    body: JSON.stringify(body),
    ...(idempotencyKey ? { headers: { 'Idempotency-Key': idempotencyKey } } : {}),
    ...(options?.signal ? { signal: options.signal } : {}),
  };
  return request<BoardResponse>(
    `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/boards/from-draft`,
    init,
  );
}

export function updateBoard(
  request: ApiRequest,
  boardId: string,
  patch: {
    name?: string;
    description?: string | null;
    archived?: boolean;
  },
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.description !== undefined) payload.description = patch.description;
  if (patch.archived !== undefined) payload.archived = patch.archived;
  return request<BoardResponse>(`/api/v1/boards/${boardId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export function deleteBoard(request: ApiRequest, boardId: string) {
  return request<void>(`/api/v1/boards/${boardId}`, {
    method: 'DELETE',
  });
}

export function getBoard(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardResponse>(`/api/v1/boards/${boardId}`, { signal });
}

export function listColumns(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<ColumnResponse[]>(`/api/v1/boards/${boardId}/columns`, { signal });
}

export function createColumn(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    statusCategory: ColumnStatusCategory;
    wipLimit?: number | null;
  },
) {
  const payload: Record<string, unknown> = {
    name: input.name.trim(),
    statusCategory: input.statusCategory,
  };
  if (input.wipLimit !== undefined) payload.wipLimit = input.wipLimit;
  return request<ColumnResponse>(`/api/v1/boards/${boardId}/columns`, {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export function updateColumn(
  request: ApiRequest,
  columnId: string,
  patch: {
    name?: string;
    statusCategory?: ColumnStatusCategory;
    wipLimit?: number | null;
  },
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.statusCategory !== undefined) payload.statusCategory = patch.statusCategory;
  if (patch.wipLimit !== undefined) payload.wipLimit = patch.wipLimit;
  return request<ColumnResponse>(`/api/v1/columns/${columnId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export function deleteColumn(request: ApiRequest, columnId: string) {
  return request<void>(`/api/v1/columns/${columnId}`, {
    method: 'DELETE',
  });
}

export function listTasks(request: ApiRequest, columnId: string, page: number, signal?: AbortSignal) {
  return request<TaskPageResponse>(`/api/v1/columns/${columnId}/tasks?page=${page}&size=100`, { signal });
}

export function moveTask(
  request: ApiRequest,
  taskId: string,
  columnId: string,
  position: number,
  signal?: AbortSignal,
) {
  return request(`/api/v1/tasks/${taskId}/move`, {
    method: 'PATCH',
    body: JSON.stringify({ columnId, position }),
    ...(signal ? { signal } : {}),
  });
}

export function reorderColumn(request: ApiRequest, columnId: string, position: number) {
  return request<ColumnResponse[]>(`/api/v1/columns/${columnId}/reorder`, {
    method: 'PATCH',
    body: JSON.stringify({ position }),
  });
}

export function listArchivedCards(request: ApiRequest, boardId: string, page: number, signal?: AbortSignal) {
  return request<ArchivedCardPage>(`/api/v1/boards/${boardId}/tasks/archived?page=${page}&size=20`, { signal });
}

export function setTaskArchived(
  request: ApiRequest, task: Pick<TaskDetail, 'id' | 'version'>, archived: boolean, signal?: AbortSignal,
) {
  return request<TaskDetail>(`/api/v1/tasks/${task.id}/archive`, {
    method: archived ? 'PUT' : 'DELETE',
    headers: { 'If-Match': `"task-${task.id}-v${task.version}"` },
    signal,
  });
}

export function getTaskDetail(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskDetail>(`/api/v1/tasks/${taskId}`, { signal });
}

export function updateTaskDetail(request: ApiRequest, task: TaskDetail, input: {
  title: string;
  description: string | null;
  priority: TaskDetail['priority'];
  assigneeId: string | null;
  assigneeIds?: string[];
  startDate?: string | null;
  dueDate: string | null;
  issueType?: TaskIssueType;
  storyPoints?: number | null;
}) {
  return request<TaskDetail>(`/api/v1/tasks/${task.id}`, {
    method: 'PUT',
    headers: {
      'If-Match': `"task-${task.id}-v${task.version}"`,
    },
    body: JSON.stringify(input),
  });
}

export function patchTaskSchedule(
  request: ApiRequest,
  task: Pick<TaskDetail, 'id' | 'version'>,
  patch: {
    startDate?: string | null;
    dueDate?: string | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.startDate !== undefined) payload.startDate = patch.startDate;
  if (patch.dueDate !== undefined) payload.dueDate = patch.dueDate;
  return request<TaskDetail>(`/api/v1/tasks/${task.id}/schedule`, {
    method: 'PATCH',
    headers: {
      'If-Match': `"task-${task.id}-v${task.version}"`,
    },
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function getBoardSchedule(
  request: ApiRequest,
  boardId: string,
  params?: { from?: string; to?: string },
  signal?: AbortSignal,
) {
  const search = new URLSearchParams();
  if (params?.from) search.set('from', params.from);
  if (params?.to) search.set('to', params.to);
  const query = search.toString();
  return request<BoardScheduleResponse>(
    `/api/v1/boards/${boardId}/schedule${query ? `?${query}` : ''}`,
    { signal },
  );
}

export function patchTaskEstimation(
  request: ApiRequest,
  task: Pick<TaskDetail, 'id' | 'version'>,
  patch: {
    issueType?: TaskIssueType;
    storyPoints?: number | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.issueType !== undefined) payload.issueType = patch.issueType;
  if (patch.storyPoints !== undefined) payload.storyPoints = patch.storyPoints;
  return request<TaskDetail>(`/api/v1/tasks/${task.id}`, {
    method: 'PATCH',
    headers: {
      'If-Match': `"task-${task.id}-v${task.version}"`,
    },
    body: JSON.stringify(payload),
    signal,
  });
}

export function listTaskLinks(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskLinksResponse>(`/api/v1/tasks/${taskId}/links`, { signal });
}

export function createTaskLink(
  request: ApiRequest,
  taskId: string,
  input: {
    direction: TaskLinkDirection;
    targetTaskId: string;
  },
  signal?: AbortSignal,
) {
  return request<TaskLinkResponse>(`/api/v1/tasks/${taskId}/links`, {
    method: 'POST',
    body: JSON.stringify({
      direction: input.direction,
      targetTaskId: input.targetTaskId,
    }),
    signal,
  });
}

export function deleteTaskLink(request: ApiRequest, taskId: string, linkId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/tasks/${taskId}/links/${linkId}`, {
    method: 'DELETE',
    signal,
  });
}

export function listWorkspaceMembers(
  request: ApiRequest,
  workspaceId: string,
  query = '',
  page = 0,
  signal?: AbortSignal,
) {
  const params = new URLSearchParams({ q: query, page: String(page), size: '20' });
  return request<WorkspaceMemberPage>(`/api/v1/auth/workspaces/${workspaceId}/members?${params}`, { signal });
}

/** A file entry that the UI can show and open; anything else is left out. */
export function isTaskAttachment(value: unknown): value is TaskAttachment {
  const file = value as Partial<TaskAttachment> | null;
  return typeof file === 'object' && file !== null && typeof file.id === 'string' && typeof file.filename === 'string'
    && typeof file.byteSize === 'number' && typeof file.createdAt === 'string' && typeof file.uploaderId === 'string'
    && (file.commentId == null || typeof file.commentId === 'string');
}

function checkedComment(comment: TaskComment): TaskComment {
  const files: unknown = comment?.attachments;
  if (files === undefined) return comment;
  return { ...comment, attachments: Array.isArray(files) ? files.filter(isTaskAttachment) : [] };
}

export async function listTaskComments(request: ApiRequest, taskId: string, page = 0, signal?: AbortSignal) {
  const result = await request<TaskCommentPage>(`/api/v1/tasks/${taskId}/comments?page=${page}&size=20`, { signal });
  return Array.isArray(result?.items) ? { ...result, items: result.items.map(checkedComment) } : result;
}

export async function createTaskComment(
  request: ApiRequest,
  taskId: string,
  content: string,
  mentions: TaskCommentMention[] = [],
  attachmentIds: string[] = [],
) {
  return checkedComment(await request<TaskComment>(`/api/v1/tasks/${taskId}/comments`, {
    method: 'POST',
    body: JSON.stringify({ content, mentions, ...(attachmentIds.length ? { attachmentIds } : {}) }),
  }));
}

export async function editTaskComment(request: ApiRequest, comment: TaskComment, content: string, signal?: AbortSignal) {
  return checkedComment(await request<TaskComment>(`/api/v1/tasks/${comment.taskId}/comments/${comment.id}`, {
    method: 'PATCH',
    headers: { 'If-Match': `"comment-${comment.id}-v${comment.version}"` },
    body: JSON.stringify({ content }),
    signal,
  }));
}

export function deleteTaskComment(request: ApiRequest, comment: TaskComment, signal?: AbortSignal) {
  return request<void>(`/api/v1/tasks/${comment.taskId}/comments/${comment.id}`, {
    method: 'DELETE',
    headers: { 'If-Match': `"comment-${comment.id}-v${comment.version}"` },
    signal,
  });
}

export function createTask(
  request: ApiRequest,
  columnId: string,
  input: {
    title: string;
    description?: string | null;
    priority?: TaskPriority;
    assigneeId?: string | null;
    assigneeIds?: string[];
    startDate?: string | null;
    dueDate?: string | null;
    issueType?: TaskIssueType;
    storyPoints?: number | null;
  },
) {
  return request<TaskListItem>(`/api/v1/columns/${columnId}/tasks`, {
    method: 'POST',
    body: JSON.stringify(input),
  });
}

export function deleteTask(request: ApiRequest, taskId: string) {
  return request<void>(`/api/v1/tasks/${taskId}`, {
    method: 'DELETE',
  });
}

export function listBoardLabels(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardLabel[]>(`/api/v1/boards/${boardId}/labels`, { signal });
}

export function createBoardLabel(
  request: ApiRequest,
  boardId: string,
  input: { name: string; color: string },
) {
  return request<BoardLabel>(`/api/v1/boards/${boardId}/labels`, {
    method: 'POST',
    body: JSON.stringify({ name: input.name.trim(), color: input.color.trim().toUpperCase() }),
  });
}

export function updateBoardLabel(
  request: ApiRequest,
  boardId: string,
  labelId: string,
  patch: { name?: string; color?: string },
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.color !== undefined) payload.color = patch.color.trim().toUpperCase();
  return request<BoardLabel>(`/api/v1/boards/${boardId}/labels/${labelId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export function deleteBoardLabel(request: ApiRequest, boardId: string, labelId: string) {
  return request<void>(`/api/v1/boards/${boardId}/labels/${labelId}`, { method: 'DELETE' });
}

export function attachTaskLabel(request: ApiRequest, taskId: string, labelId: string) {
  return request<void>(`/api/v1/tasks/${taskId}/labels/${labelId}`, { method: 'PUT' });
}

export function detachTaskLabel(request: ApiRequest, taskId: string, labelId: string) {
  return request<void>(`/api/v1/tasks/${taskId}/labels/${labelId}`, { method: 'DELETE' });
}

export function listTaskChecklistItems(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskChecklistItem[]>(`/api/v1/tasks/${taskId}/checklist-items`, { signal });
}

export function createTaskChecklistItem(request: ApiRequest, taskId: string, title: string, signal?: AbortSignal) {
  return request<TaskChecklistItem>(`/api/v1/tasks/${taskId}/checklist-items`, {
    method: 'POST',
    body: JSON.stringify({ title: title.trim() }),
    ...(signal ? { signal } : {}),
  });
}

export function updateTaskChecklistItem(
  request: ApiRequest,
  taskId: string,
  itemId: string,
  patch: { title?: string; completed?: boolean; position?: number },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.title !== undefined) payload.title = patch.title.trim();
  if (patch.completed !== undefined) payload.completed = patch.completed;
  if (patch.position !== undefined) payload.position = patch.position;
  return request<TaskChecklistItem>(`/api/v1/tasks/${taskId}/checklist-items/${itemId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function deleteTaskChecklistItem(request: ApiRequest, taskId: string, itemId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/tasks/${taskId}/checklist-items/${itemId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function getTaskWatchers(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskWatchersResponse>(`/api/v1/tasks/${taskId}/watchers`, { signal });
}

export function subscribeTaskWatcher(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskWatchersResponse>(`/api/v1/tasks/${taskId}/watchers`, {
    method: 'POST',
    ...(signal ? { signal } : {}),
  });
}

export function unsubscribeTaskWatcher(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/tasks/${taskId}/watchers`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function getBoardProgress(
  request: ApiRequest,
  boardId: string,
  days = 14,
  signal?: AbortSignal,
) {
  return request<BoardProgressResponse>(`/api/v1/boards/${boardId}/progress?days=${days}`, { signal });
}

export function listBoardActivity(
  request: ApiRequest,
  boardId: string,
  page = 0,
  size = 20,
  signal?: AbortSignal,
) {
  return request<BoardActivityPageResponse>(
    `/api/v1/boards/${boardId}/activity?page=${page}&size=${size}`,
    { signal },
  );
}

export function listTaskActivity(
  request: ApiRequest,
  taskId: string,
  page = 0,
  size = 15,
  signal?: AbortSignal,
) {
  return request<BoardActivityPageResponse>(
    `/api/v1/tasks/${taskId}/activity?page=${page}&size=${size}`,
    { signal },
  );
}

export function searchWorkspaceTasks(
  request: ApiRequest,
  workspaceId: string,
  query: string,
  page = 0,
  size = 20,
  signal?: AbortSignal,
) {
  const params = new URLSearchParams({
    q: query.trim(),
    page: String(page),
    size: String(size),
  });
  return request<WorkspaceTaskSearchPageResponse>(
    `/api/v1/workspaces/${workspaceId}/tasks/search?${params.toString()}`,
    { signal },
  );
}

export function listMyTasks(request: ApiRequest, query: MyTasksQuery = {}, signal?: AbortSignal) {
  const params = new URLSearchParams();
  if (query.workspaceId) params.set('workspaceId', query.workspaceId);
  if (query.priority) params.set('priority', query.priority);
  if (query.status) params.set('status', query.status);
  if (query.dueFrom) params.set('dueFrom', query.dueFrom);
  if (query.dueTo) params.set('dueTo', query.dueTo);
  if (query.timeZone) params.set('timeZone', query.timeZone);
  params.set('sort', query.sort ?? 'dueDate');
  params.set('direction', query.direction ?? 'asc');
  params.set('page', String(query.page ?? 0));
  params.set('size', String(query.size ?? 20));
  return request<MyTaskPageResponse>(`/api/v1/tasks/me?${params.toString()}`, { signal });
}

const FALLBACK_MIME_BY_EXTENSION: Record<string, string> = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  gif: 'image/gif',
  webp: 'image/webp',
  pdf: 'application/pdf',
  zip: 'application/zip',
  docx: 'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  xlsx: 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  txt: 'text/plain',
  log: 'text/plain',
  csv: 'text/csv',
  md: 'text/markdown',
  json: 'application/json',
};

export function inferAttachmentContentType(file: Pick<File, 'name' | 'type'>): string {
  const explicit = file.type.trim().toLowerCase();
  const dot = file.name.lastIndexOf('.');
  const ext = dot > 0 && dot < file.name.length - 1 ? file.name.slice(dot + 1).toLowerCase() : '';
  if (explicit === 'application/x-zip-compressed' && ext === 'zip') {
    return 'application/zip';
  }
  if (explicit === 'application/vnd.ms-excel' && ext === 'csv') {
    return 'text/csv';
  }
  if (explicit) return explicit;
  if (ext && FALLBACK_MIME_BY_EXTENSION[ext]) {
    return FALLBACK_MIME_BY_EXTENSION[ext];
  }
  return 'application/octet-stream';
}

export function listTaskAttachments(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskAttachmentListResponse>(`/api/v1/tasks/${taskId}/attachments`, { signal });
}

export function presignTaskAttachment(
  request: ApiRequest,
  taskId: string,
  input: { filename: string; contentType: string; byteSize: number },
  signal?: AbortSignal,
) {
  return request<PresignTaskAttachmentResponse>(`/api/v1/tasks/${taskId}/attachments/presign`, {
    method: 'POST',
    body: JSON.stringify(input),
    signal,
  });
}

export function confirmTaskAttachment(
  request: ApiRequest,
  taskId: string,
  attachmentId: string,
  signal?: AbortSignal,
) {
  return request<TaskAttachment>(`/api/v1/tasks/${taskId}/attachments`, {
    method: 'POST',
    body: JSON.stringify({ attachmentId }),
    signal,
  });
}

export function getTaskAttachmentDownloadUrl(
  request: ApiRequest,
  attachmentId: string,
  disposition: 'attachment' | 'inline' = 'attachment',
  signal?: AbortSignal,
) {
  const params = new URLSearchParams({ disposition });
  return request<TaskAttachmentDownloadResponse>(
    `/api/v1/attachments/${attachmentId}/download?${params.toString()}`,
    { signal },
  );
}

export function deleteTaskAttachment(request: ApiRequest, attachmentId: string, signal?: AbortSignal) {
  return request<void>(`/api/v1/attachments/${attachmentId}`, {
    method: 'DELETE',
    signal,
  });
}

function assertSafeHttpUrl(url: string) {
  let parsed: URL;
  try {
    parsed = new URL(url);
  } catch {
    throw new ApiError(t('apiBoard.badUploadUrl'), 400, {
      status: 400,
      code: 'INVALID_UPLOAD_URL',
    });
  }
  if (parsed.protocol !== 'https:' && parsed.protocol !== 'http:') {
    throw new ApiError(t('apiBoard.badUploadUrl'), 400, {
      status: 400,
      code: 'INVALID_UPLOAD_URL',
    });
  }
}

export async function uploadFileToPresignedUrl(
  uploadUrl: string,
  file: Blob,
  requiredHeaders: Record<string, string>,
  signal?: AbortSignal,
) {
  assertSafeHttpUrl(uploadUrl);
  const headers: Record<string, string> = {};
  for (const [key, value] of Object.entries(requiredHeaders)) {
    if (key.toLowerCase() !== 'content-length') {
      headers[key] = value;
    }
  }
  const response = await fetch(uploadUrl, {
    method: 'PUT',
    headers,
    body: file,
    credentials: 'omit',
    signal,
  });
  if (!response.ok) {
    throw new ApiError(
      t('apiBoard.uploadFailed'),
      response.status,
      { status: response.status, code: 'STORAGE_UPLOAD_FAILED' },
    );
  }
}

export async function uploadTaskAttachment(
  request: ApiRequest,
  taskId: string,
  file: File,
  options?: {
    signal?: AbortSignal;
    onStageChange?: (stage: 'presigning' | 'uploading' | 'confirming') => void;
  },
): Promise<TaskAttachment> {
  const signal = options?.signal;
  options?.onStageChange?.('presigning');
  const presigned = await presignTaskAttachment(
    request,
    taskId,
    {
      filename: file.name,
      contentType: inferAttachmentContentType(file),
      byteSize: file.size,
    },
    signal,
  );
  options?.onStageChange?.('uploading');
  await uploadFileToPresignedUrl(presigned.uploadUrl, file, presigned.requiredHeaders, signal);
  options?.onStageChange?.('confirming');
  return confirmTaskAttachment(request, taskId, presigned.attachmentId, signal);
}

export function listBoardFilterPresets(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardFilterPresetListResponse>(`/api/v1/boards/${boardId}/filter-presets`, { signal });
}

export function createBoardFilterPreset(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    scope: FilterPresetScope;
    criteria: BoardFilterCriteria;
  },
  signal?: AbortSignal,
) {
  return request<BoardFilterPreset>(`/api/v1/boards/${boardId}/filter-presets`, {
    method: 'POST',
    body: JSON.stringify({
      name: input.name.trim(),
      scope: input.scope,
      criteria: input.criteria,
    }),
    ...(signal ? { signal } : {}),
  });
}

export function deleteBoardFilterPreset(
  request: ApiRequest,
  boardId: string,
  presetId: string,
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/boards/${boardId}/filter-presets/${presetId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function executeBoardBulkAction(
  request: ApiRequest,
  boardId: string,
  input: BoardBulkActionRequest,
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {
    action: input.action,
    taskIds: input.taskIds,
  };
  if (input.destinationColumnId !== undefined) payload.destinationColumnId = input.destinationColumnId;
  if (input.assigneeId !== undefined) payload.assigneeId = input.assigneeId;
  if (input.priority !== undefined) payload.priority = input.priority;
  if (input.archived !== undefined) payload.archived = input.archived;
  return request<BoardBulkActionResponse>(`/api/v1/boards/${boardId}/bulk-actions`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

// --- Backlog & Sprints (T-069) ---

export function getBoardBacklog(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BacklogResponse>(`/api/v1/boards/${boardId}/backlog`, { signal });
}

export function reorderBacklogTask(
  request: ApiRequest,
  boardId: string,
  input: {
    taskId: string;
    previousTaskId?: string | null;
    nextTaskId?: string | null;
  },
  signal?: AbortSignal,
) {
  return request<ReorderBacklogTaskResponse>(`/api/v1/boards/${boardId}/backlog/rank`, {
    method: 'PATCH',
    body: JSON.stringify({
      taskId: input.taskId,
      previousTaskId: input.previousTaskId ?? null,
      nextTaskId: input.nextTaskId ?? null,
    }),
    ...(signal ? { signal } : {}),
  });
}

export function listBoardSprints(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<SprintResponse[]>(`/api/v1/boards/${boardId}/sprints`, { signal });
}

export function createSprint(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    goal?: string | null;
    startDate?: string | null;
    endDate?: string | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = { name: input.name.trim() };
  if (input.goal !== undefined) payload.goal = input.goal;
  if (input.startDate !== undefined) payload.startDate = input.startDate || null;
  if (input.endDate !== undefined) payload.endDate = input.endDate || null;
  return request<SprintResponse>(`/api/v1/boards/${boardId}/sprints`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function updateSprint(
  request: ApiRequest,
  sprintId: string,
  patch: {
    name?: string;
    goal?: string | null;
    startDate?: string | null;
    endDate?: string | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.goal !== undefined) payload.goal = patch.goal;
  if (patch.startDate !== undefined) payload.startDate = patch.startDate || null;
  if (patch.endDate !== undefined) payload.endDate = patch.endDate || null;
  return request<SprintResponse>(`/api/v1/sprints/${sprintId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function assignTasksToSprint(
  request: ApiRequest,
  sprintId: string,
  taskIds: string[],
  signal?: AbortSignal,
) {
  return request<SprintResponse>(`/api/v1/sprints/${sprintId}/tasks`, {
    method: 'POST',
    body: JSON.stringify({ taskIds }),
    ...(signal ? { signal } : {}),
  });
}

export function removeTasksFromSprint(
  request: ApiRequest,
  sprintId: string,
  taskIds: string[],
  signal?: AbortSignal,
) {
  return request<SprintResponse>(`/api/v1/sprints/${sprintId}/tasks`, {
    method: 'DELETE',
    body: JSON.stringify({ taskIds }),
    ...(signal ? { signal } : {}),
  });
}

export function startSprint(
  request: ApiRequest,
  sprintId: string,
  input?: {
    startDate?: string | null;
    endDate?: string | null;
    goal?: string | null;
  },
  signal?: AbortSignal,
) {
  const hasBody = input && (input.startDate !== undefined || input.endDate !== undefined || input.goal !== undefined);
  return request<SprintResponse>(`/api/v1/sprints/${sprintId}/start`, {
    method: 'POST',
    ...(hasBody ? { body: JSON.stringify(input) } : {}),
    ...(signal ? { signal } : {}),
  });
}

export function completeSprint(
  request: ApiRequest,
  sprintId: string,
  input: {
    unfinishedAction: SprintUnfinishedAction;
    targetSprintId?: string | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = { unfinishedAction: input.unfinishedAction };
  if (input.unfinishedAction === 'MOVE_TO_NEXT_SPRINT' && input.targetSprintId) {
    payload.targetSprintId = input.targetSprintId;
  }
  return request<CompleteSprintResponse>(`/api/v1/sprints/${sprintId}/complete`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

// --- Advanced Progress & Workload Reports (T-069) ---

export function getCycleTimeReport(
  request: ApiRequest,
  boardId: string,
  options: { days?: number; sprintId?: string } = {},
  signal?: AbortSignal,
) {
  const params = new URLSearchParams();
  if (options.days !== undefined) params.set('days', String(options.days));
  if (options.sprintId) params.set('sprintId', options.sprintId);
  const qs = params.toString();
  return request<DurationReportResponse>(`/api/v1/boards/${boardId}/reports/cycle-time${qs ? `?${qs}` : ''}`, { signal });
}

export function getLeadTimeReport(
  request: ApiRequest,
  boardId: string,
  options: { days?: number; sprintId?: string } = {},
  signal?: AbortSignal,
) {
  const params = new URLSearchParams();
  if (options.days !== undefined) params.set('days', String(options.days));
  if (options.sprintId) params.set('sprintId', options.sprintId);
  const qs = params.toString();
  return request<DurationReportResponse>(`/api/v1/boards/${boardId}/reports/lead-time${qs ? `?${qs}` : ''}`, { signal });
}

export function getCfdReport(
  request: ApiRequest,
  boardId: string,
  options: { days?: number; sprintId?: string } = {},
  signal?: AbortSignal,
) {
  const params = new URLSearchParams();
  if (options.days !== undefined) params.set('days', String(options.days));
  if (options.sprintId) params.set('sprintId', options.sprintId);
  const qs = params.toString();
  return request<CfdReportResponse>(`/api/v1/boards/${boardId}/reports/cfd${qs ? `?${qs}` : ''}`, { signal });
}

export function getBurndownReport(
  request: ApiRequest,
  boardId: string,
  sprintId?: string,
  signal?: AbortSignal,
) {
  const params = new URLSearchParams();
  if (sprintId) params.set('sprintId', sprintId);
  const qs = params.toString();
  return request<BurndownReportResponse>(`/api/v1/boards/${boardId}/reports/burndown${qs ? `?${qs}` : ''}`, { signal });
}

export function getWorkloadReport(
  request: ApiRequest,
  boardId: string,
  options: { sprintId?: string; maxTasks?: number; maxPoints?: number } = {},
  signal?: AbortSignal,
) {
  const params = new URLSearchParams();
  if (options.sprintId) params.set('sprintId', options.sprintId);
  if (options.maxTasks !== undefined) params.set('maxTasks', String(options.maxTasks));
  if (options.maxPoints !== undefined) params.set('maxPoints', String(options.maxPoints));
  const qs = params.toString();
  return request<WorkloadReportResponse>(`/api/v1/boards/${boardId}/reports/workload${qs ? `?${qs}` : ''}`, { signal });
}

// --- Board Automation Rules, Task Templates & Recurring Tasks (T-075) ---

export function listBoardAutomationRules(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardAutomationRule[]>(`/api/v1/boards/${boardId}/automation-rules`, { signal });
}

export function listBoardAutomationExecutions(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardAutomationExecution[]>(`/api/v1/boards/${boardId}/automation-rules/executions`, { signal });
}

export function createBoardAutomationRule(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    enabled?: boolean;
    triggerType: AutomationTriggerType;
    triggerConfig?: Partial<AutomationTriggerConfig> | null;
    actionType: AutomationActionType;
    actionConfig?: Partial<AutomationActionConfig> | null;
  },
  signal?: AbortSignal,
) {
  return request<BoardAutomationRule>(`/api/v1/boards/${boardId}/automation-rules`, {
    method: 'POST',
    body: JSON.stringify({
      name: input.name.trim(),
      enabled: input.enabled ?? true,
      triggerType: input.triggerType,
      triggerConfig: input.triggerConfig ?? {},
      actionType: input.actionType,
      actionConfig: input.actionConfig ?? {},
    }),
    ...(signal ? { signal } : {}),
  });
}

export function updateBoardAutomationRule(
  request: ApiRequest,
  boardId: string,
  ruleId: string,
  patch: {
    name?: string;
    enabled?: boolean;
    triggerType?: AutomationTriggerType;
    triggerConfig?: Partial<AutomationTriggerConfig> | null;
    actionType?: AutomationActionType;
    actionConfig?: Partial<AutomationActionConfig> | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.enabled !== undefined) payload.enabled = patch.enabled;
  if (patch.triggerType !== undefined) payload.triggerType = patch.triggerType;
  if (patch.triggerConfig !== undefined) payload.triggerConfig = patch.triggerConfig;
  if (patch.actionType !== undefined) payload.actionType = patch.actionType;
  if (patch.actionConfig !== undefined) payload.actionConfig = patch.actionConfig;
  return request<BoardAutomationRule>(`/api/v1/boards/${boardId}/automation-rules/${ruleId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function deleteBoardAutomationRule(
  request: ApiRequest,
  boardId: string,
  ruleId: string,
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/boards/${boardId}/automation-rules/${ruleId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function listBoardTaskTemplates(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<TaskTemplate[]>(`/api/v1/boards/${boardId}/task-templates`, { signal });
}

export function createBoardTaskTemplate(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    descriptionTemplate?: string | null;
    defaultIssueType?: TaskIssueType;
    defaultPriority?: TaskPriority;
    defaultStoryPoints?: number | null;
    checklistItems?: string[];
  },
  signal?: AbortSignal,
) {
  return request<TaskTemplate>(`/api/v1/boards/${boardId}/task-templates`, {
    method: 'POST',
    body: JSON.stringify({
      name: input.name.trim(),
      descriptionTemplate: input.descriptionTemplate ?? null,
      defaultIssueType: input.defaultIssueType ?? 'TASK',
      defaultPriority: input.defaultPriority ?? 'MEDIUM',
      defaultStoryPoints: input.defaultStoryPoints ?? null,
      checklistItems: input.checklistItems ?? [],
    }),
    ...(signal ? { signal } : {}),
  });
}

export function updateBoardTaskTemplate(
  request: ApiRequest,
  boardId: string,
  templateId: string,
  patch: {
    name?: string;
    descriptionTemplate?: string | null;
    defaultIssueType?: TaskIssueType;
    defaultPriority?: TaskPriority;
    defaultStoryPoints?: number | null;
    checklistItems?: string[];
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.descriptionTemplate !== undefined) payload.descriptionTemplate = patch.descriptionTemplate;
  if (patch.defaultIssueType !== undefined) payload.defaultIssueType = patch.defaultIssueType;
  if (patch.defaultPriority !== undefined) payload.defaultPriority = patch.defaultPriority;
  if (patch.defaultStoryPoints !== undefined) payload.defaultStoryPoints = patch.defaultStoryPoints;
  if (patch.checklistItems !== undefined) payload.checklistItems = patch.checklistItems;
  return request<TaskTemplate>(`/api/v1/boards/${boardId}/task-templates/${templateId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function deleteBoardTaskTemplate(
  request: ApiRequest,
  boardId: string,
  templateId: string,
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/boards/${boardId}/task-templates/${templateId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function createTaskFromTemplate(
  request: ApiRequest,
  columnId: string,
  input: {
    templateId: string;
    title?: string | null;
    description?: string | null;
    priority?: TaskPriority;
    assigneeId?: string | null;
    dueDate?: string | null;
    issueType?: TaskIssueType;
    storyPoints?: number | null;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = { templateId: input.templateId };
  if (input.title !== undefined) payload.title = input.title;
  if (input.description !== undefined) payload.description = input.description;
  if (input.priority !== undefined) payload.priority = input.priority;
  if (input.assigneeId !== undefined) payload.assigneeId = input.assigneeId;
  if (input.dueDate !== undefined) payload.dueDate = input.dueDate;
  if (input.issueType !== undefined) payload.issueType = input.issueType;
  if (input.storyPoints !== undefined) payload.storyPoints = input.storyPoints;
  return request<TaskDetail>(`/api/v1/columns/${columnId}/tasks/from-template`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function listBoardRecurringTasks(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<RecurringTaskSchedule[]>(`/api/v1/boards/${boardId}/recurring-tasks`, { signal });
}

export function createBoardRecurringTask(
  request: ApiRequest,
  boardId: string,
  input: {
    columnId: string;
    templateId?: string | null;
    title: string;
    description?: string | null;
    priority?: TaskPriority;
    issueType?: TaskIssueType;
    storyPoints?: number | null;
    assigneeId?: string | null;
    cadence: RecurringCadence;
    intervalValue: number;
    dayOfWeek?: number | null;
    dayOfMonth?: number | null;
    nextRunAt?: string | null;
    enabled?: boolean;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {
    columnId: input.columnId,
    templateId: input.templateId ?? null,
    title: input.title.trim(),
    description: input.description ?? null,
    priority: input.priority ?? 'MEDIUM',
    issueType: input.issueType ?? 'TASK',
    storyPoints: input.storyPoints ?? null,
    assigneeId: input.assigneeId ?? null,
    cadence: input.cadence,
    intervalValue: input.intervalValue,
    dayOfWeek: input.cadence === 'WEEKLY' ? (input.dayOfWeek ?? 1) : null,
    dayOfMonth: input.cadence === 'MONTHLY' ? (input.dayOfMonth ?? 1) : null,
    enabled: input.enabled ?? true,
  };
  if (input.nextRunAt) payload.nextRunAt = input.nextRunAt;
  return request<RecurringTaskSchedule>(`/api/v1/boards/${boardId}/recurring-tasks`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function updateBoardRecurringTask(
  request: ApiRequest,
  boardId: string,
  recurringTaskId: string,
  patch: {
    columnId?: string;
    templateId?: string | null;
    title?: string;
    description?: string | null;
    priority?: TaskPriority;
    issueType?: TaskIssueType;
    storyPoints?: number | null;
    assigneeId?: string | null;
    cadence?: RecurringCadence;
    intervalValue?: number;
    dayOfWeek?: number | null;
    dayOfMonth?: number | null;
    nextRunAt?: string | null;
    enabled?: boolean;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.columnId !== undefined) payload.columnId = patch.columnId;
  if (patch.templateId !== undefined) payload.templateId = patch.templateId;
  if (patch.title !== undefined) payload.title = patch.title.trim();
  if (patch.description !== undefined) payload.description = patch.description;
  if (patch.priority !== undefined) payload.priority = patch.priority;
  if (patch.issueType !== undefined) payload.issueType = patch.issueType;
  if (patch.storyPoints !== undefined) payload.storyPoints = patch.storyPoints;
  if (patch.assigneeId !== undefined) payload.assigneeId = patch.assigneeId;
  if (patch.cadence !== undefined) payload.cadence = patch.cadence;
  if (patch.intervalValue !== undefined) payload.intervalValue = patch.intervalValue;
  if (patch.dayOfWeek !== undefined) payload.dayOfWeek = patch.dayOfWeek;
  if (patch.dayOfMonth !== undefined) payload.dayOfMonth = patch.dayOfMonth;
  if (patch.nextRunAt !== undefined && patch.nextRunAt !== null) payload.nextRunAt = patch.nextRunAt;
  if (patch.enabled !== undefined) payload.enabled = patch.enabled;
  return request<RecurringTaskSchedule>(`/api/v1/boards/${boardId}/recurring-tasks/${recurringTaskId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function deleteBoardRecurringTask(
  request: ApiRequest,
  boardId: string,
  recurringTaskId: string,
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/boards/${boardId}/recurring-tasks/${recurringTaskId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

// --- Custom Fields & Board Export (T-076) ---

export function listBoardCustomFields(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardCustomField[]>(`/api/v1/boards/${boardId}/custom-fields`, { signal });
}

export function createBoardCustomField(
  request: ApiRequest,
  boardId: string,
  input: {
    name: string;
    fieldType: CustomFieldType;
    options?: string[];
    required?: boolean;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {
    name: input.name.trim(),
    fieldType: input.fieldType,
    required: Boolean(input.required),
  };
  if (input.fieldType === 'SELECT' && input.options) {
    payload.options = input.options.map((option) => option.trim());
  }
  return request<BoardCustomField>(`/api/v1/boards/${boardId}/custom-fields`, {
    method: 'POST',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function updateBoardCustomField(
  request: ApiRequest,
  boardId: string,
  fieldId: string,
  patch: {
    name?: string;
    options?: string[];
    required?: boolean;
    position?: number;
  },
  signal?: AbortSignal,
) {
  const payload: Record<string, unknown> = {};
  if (patch.name !== undefined) payload.name = patch.name.trim();
  if (patch.options !== undefined) payload.options = patch.options.map((option) => option.trim());
  if (patch.required !== undefined) payload.required = patch.required;
  if (patch.position !== undefined) payload.position = patch.position;
  return request<BoardCustomField>(`/api/v1/boards/${boardId}/custom-fields/${fieldId}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
    ...(signal ? { signal } : {}),
  });
}

export function deleteBoardCustomField(
  request: ApiRequest,
  boardId: string,
  fieldId: string,
  signal?: AbortSignal,
) {
  return request<void>(`/api/v1/boards/${boardId}/custom-fields/${fieldId}`, {
    method: 'DELETE',
    ...(signal ? { signal } : {}),
  });
}

export function getTaskCustomFields(request: ApiRequest, taskId: string, signal?: AbortSignal) {
  return request<TaskCustomFieldsResponse>(`/api/v1/tasks/${taskId}/custom-fields`, { signal });
}

export function updateTaskCustomFields(
  request: ApiRequest,
  taskId: string,
  values: TaskCustomFieldValueSubmission[],
  signal?: AbortSignal,
) {
  return request<TaskCustomFieldsResponse>(`/api/v1/tasks/${taskId}/custom-fields`, {
    method: 'PUT',
    body: JSON.stringify({ values }),
    ...(signal ? { signal } : {}),
  });
}

function parseContentDispositionFilename(header: string | null, fallback: string): string {
  if (!header) return fallback;
  const quoted = /filename="([^"]+)"/i.exec(header);
  const raw = quoted?.[1] ?? /filename=([^;\s]+)/i.exec(header)?.[1];
  if (!raw) return fallback;
  const safe = raw.replace(/[^a-zA-Z0-9._-]/g, '');
  return safe || fallback;
}

const BOARD_EXPORT_TIMEOUT_MS = 60_000;
const BLOB_URL_REVOKE_DELAY_MS = 10_000;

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
        resolve(value);
      },
      (err) => {
        signal.removeEventListener('abort', onAbort);
        reject(err);
      },
    );
  });
}

export async function downloadBoardExport(
  getValidAccessToken: (options?: { minValidityMs?: number; signal?: AbortSignal }) => Promise<string>,
  boardId: string,
  format: BoardExportFormat,
  options: { days?: number; includeArchived?: boolean; signal?: AbortSignal; timeoutMs?: number } = {},
): Promise<BoardExportDownload> {
  const token = await getValidAccessToken({ signal: options.signal });
  if (options.signal?.aborted) {
    throw new DOMException('The operation was aborted.', 'AbortError');
  }
  const params = new URLSearchParams();
  if (options.days !== undefined) params.set('days', String(options.days));
  if (options.includeArchived !== undefined) params.set('includeArchived', String(options.includeArchived));
  const qs = params.toString();
  const path = `/api/v1/boards/${boardId}/export/${format}${qs ? `?${qs}` : ''}`;

  const controller = new AbortController();
  let timedOut = false;
  const onExternalAbort = () => controller.abort();
  if (options.signal) {
    if (options.signal.aborted) {
      controller.abort();
    } else {
      options.signal.addEventListener('abort', onExternalAbort, { once: true });
    }
  }
  const timeoutMs = options.timeoutMs ?? BOARD_EXPORT_TIMEOUT_MS;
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
          Accept: format === 'csv'
            ? 'text/csv, application/problem+json'
            : 'application/pdf, application/problem+json',
        },
        signal: controller.signal,
      });
    } catch (reason) {
      if (options.signal?.aborted) {
        throw reason;
      }
      if (timedOut) {
        throw new ApiError(t('apiBoard.exportTimeout'), 0);
      }
      throw new ApiError(t('apiBoard.exportOffline'), 0);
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
      if (options.signal?.aborted) {
        throw reason;
      }
      if (timedOut) {
        throw new ApiError(t('apiBoard.exportTimeout'), 0);
      }
      throw new ApiError(t('apiBoard.exportIncomplete'), 0);
    }

    const fallback = `board.${format}`;
    const filename = parseContentDispositionFilename(response.headers.get('content-disposition'), fallback);
    const contentType = response.headers.get('content-type')
      ?? (format === 'csv' ? 'text/csv; charset=UTF-8' : 'application/pdf');
    return { blob, filename, contentType };
  } finally {
    globalThis.clearTimeout(timeoutId);
    options.signal?.removeEventListener('abort', onExternalAbort);
  }
}

export function triggerBlobDownload(blob: Blob, filename: string) {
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
    window.setTimeout(() => URL.revokeObjectURL(objectUrl), BLOB_URL_REVOKE_DELAY_MS);
  }
}

export function getBoardPresence(
  request: ApiRequest,
  boardId: string,
  signal?: AbortSignal,
): Promise<BoardPresenceResponse> {
  return request<BoardPresenceResponse>(`/api/v1/boards/${encodeURIComponent(boardId)}/presence`, { signal });
}

export function addCommentReaction(
  request: ApiRequest,
  taskId: string,
  commentId: string,
  emoji: CommentReactionEmoji,
  signal?: AbortSignal,
): Promise<CommentReactionsResponse> {
  return request<CommentReactionsResponse>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/comments/${encodeURIComponent(commentId)}/reactions`,
    {
      method: 'POST',
      body: JSON.stringify({ emoji }),
      signal,
    },
  );
}

export function removeCommentReaction(
  request: ApiRequest,
  taskId: string,
  commentId: string,
  emoji: CommentReactionEmoji,
  signal?: AbortSignal,
): Promise<CommentReactionsResponse> {
  return request<CommentReactionsResponse>(
    `/api/v1/tasks/${encodeURIComponent(taskId)}/comments/${encodeURIComponent(commentId)}/reactions/${encodeURIComponent(emoji)}`,
    {
      method: 'DELETE',
      signal,
    },
  );
}
