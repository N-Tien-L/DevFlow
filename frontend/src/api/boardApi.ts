import type {
  BoardActivityPageResponse,
  BoardPageResponse,
  BoardProgressResponse,
  BoardResponse,
  ColumnResponse,
  TaskPageResponse,
  TaskDetail,
  TaskListItem,
  TaskCommentPage,
  TaskComment,
  WorkspaceMemberPage,
  WorkspaceSummary,
} from '../types/board';

export type ApiRequest = <T>(path: string, init?: RequestInit) => Promise<T>;

export function listWorkspaces(request: ApiRequest) {
  return request<WorkspaceSummary[]>('/api/v1/auth/workspaces');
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

export function listBoards(request: ApiRequest, workspaceId: string, page = 0) {
  return request<BoardPageResponse>(`/api/v1/workspaces/${workspaceId}/boards?page=${page}&size=100&includeArchived=true`);
}

export function getBoard(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<BoardResponse>(`/api/v1/boards/${boardId}`, { signal });
}

export function listColumns(request: ApiRequest, boardId: string, signal?: AbortSignal) {
  return request<ColumnResponse[]>(`/api/v1/boards/${boardId}/columns`, { signal });
}

export function listTasks(request: ApiRequest, columnId: string, page: number, signal?: AbortSignal) {
  return request<TaskPageResponse>(`/api/v1/columns/${columnId}/tasks?page=${page}&size=100`, { signal });
}

export function moveTask(request: ApiRequest, taskId: string, columnId: string, position: number) {
  return request(`/api/v1/tasks/${taskId}/move`, {
    method: 'PATCH',
    body: JSON.stringify({ columnId, position }),
  });
}

export function reorderColumn(request: ApiRequest, columnId: string, position: number) {
  return request<ColumnResponse[]>(`/api/v1/columns/${columnId}/reorder`, {
    method: 'PATCH',
    body: JSON.stringify({ position }),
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
  dueDate: string | null;
}) {
  return request<TaskDetail>(`/api/v1/tasks/${task.id}`, {
    method: 'PUT',
    headers: {
      'If-Match': `"task-${task.id}-v${task.version}"`,
    },
    body: JSON.stringify(input),
  });
}

export function listWorkspaceMembers(request: ApiRequest, workspaceId: string, query = '', page = 0) {
  const params = new URLSearchParams({ q: query, page: String(page), size: '20' });
  return request<WorkspaceMemberPage>(`/api/v1/auth/workspaces/${workspaceId}/members?${params}`);
}

export function listTaskComments(request: ApiRequest, taskId: string, page = 0, signal?: AbortSignal) {
  return request<TaskCommentPage>(`/api/v1/tasks/${taskId}/comments?page=${page}&size=20`, { signal });
}

export function createTaskComment(request: ApiRequest, taskId: string, content: string) {
  return request<TaskComment>(`/api/v1/tasks/${taskId}/comments`, {
    method: 'POST',
    body: JSON.stringify({ content }),
  });
}

export function createTask(
  request: ApiRequest,
  columnId: string,
  input: {
    title: string;
    description?: string | null;
    priority?: 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT';
  }
) {
  return request<TaskListItem>(`/api/v1/columns/${columnId}/tasks`, {
    method: 'POST',
    body: JSON.stringify(input),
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
