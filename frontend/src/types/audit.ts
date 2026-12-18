/** Workspace administrative settings (`GET /api/v1/workspaces/{id}/settings`, `PATCH /api/v1/workspaces/{id}`). */
export interface WorkspaceSettingsResponse {
  id: string;
  name: string;
  slug: string;
  defaultBoardId: string | null;
}

/** Explicit patch: omit keys that must stay unchanged; `defaultBoardId: null` clears the setting. */
export interface UpdateWorkspaceSettingsPatch {
  name?: string;
  defaultBoardId?: string | null;
}

export type AuditEventSource = 'AUTH' | 'BOARD';

export type AuditActorKind = 'USER' | 'DELETED_USER' | 'SYSTEM_GIT';

/** One privacy-safe unified workspace audit row (T-064). */
export interface AuditLogItem {
  id: string;
  source: AuditEventSource;
  action: string;
  resourceType: string;
  resourceId: string | null;
  actorKind: AuditActorKind;
  actorId: string | null;
  changedFields: string[];
  occurredAt: string;
}

export interface AuditLogPageResponse {
  items: AuditLogItem[];
  page: number;
  size: number;
  hasNext: boolean;
  pageLimitReached: boolean;
  cutoff: string;
}

export interface AuditLogQuery {
  workspaceId: string;
  source?: AuditEventSource | '';
  actor?: string;
  action?: string;
  from?: string;
  to?: string;
  cutoff?: string;
  page?: number;
}

export interface AuditLogExportOptions extends Omit<AuditLogQuery, 'page'> {
  format: 'csv' | 'json';
  signal?: AbortSignal;
  timeoutMs?: number;
}

export interface AuditLogExportDownload {
  blob: Blob;
  filename: string;
  contentType: string;
}

export const AUDIT_AUTH_ACTIONS = [
  'WORKSPACE_SETTINGS_UPDATED',
  'WORKSPACE_MEMBER_ROLE_CHANGED',
  'WORKSPACE_MEMBER_REMOVED',
  'WORKSPACE_OWNERSHIP_TRANSFERRED',
  'WORKSPACE_INVITATION_CREATED',
  'WORKSPACE_INVITATION_REVOKED',
  'WORKSPACE_INVITATION_ACCEPTED',
] as const;

export const AUDIT_BOARD_ACTIONS = [
  'BOARD_CREATED',
  'BOARD_UPDATED',
  'BOARD_ARCHIVED',
  'BOARD_RESTORED',
  'BOARD_DELETED',
  'COLUMN_CREATED',
  'COLUMN_UPDATED',
  'COLUMN_DELETED',
  'COLUMN_REORDERED',
  'TASK_CREATED',
  'TASK_UPDATED',
  'TASK_ARCHIVED',
  'TASK_RESTORED',
  'TASK_DELETED',
  'TASK_REORDERED',
  'TASK_MOVED',
  'TASK_LINK_CREATED',
  'TASK_LINK_DELETED',
  'TASK_COMMENT_EDITED',
  'TASK_COMMENT_DELETED',
] as const;

export type AuditAuthAction = (typeof AUDIT_AUTH_ACTIONS)[number];
export type AuditBoardAction = (typeof AUDIT_BOARD_ACTIONS)[number];
export type AuditAction = AuditAuthAction | AuditBoardAction;
