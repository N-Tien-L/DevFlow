/**
 * Batch 6 · GAP-035, GAP-036, GAP-037
 * Pure domain models & local fixture adapters matching origin/develop contracts.
 * Independent from task owner/assigneeIds (reads tasks with 0, 1, or many assignees).
 */

export type CollabRole = "OWNER" | "ADMIN" | "MEMBER";

export const MAX_CHECKLIST_ITEMS = 50;
export const MAX_TASK_ATTACHMENTS = 10;
export const MAX_FILE_BYTES = 10 * 1024 * 1024; // 10 MB
export const WORKSPACE_STORAGE_QUOTA_BYTES = 50 * 1024 * 1024; // 50 MB
export const ACTIVITY_PAGE_SIZE = 10;
export const MAX_VISIBLE_PRESENCE_AVATARS = 5;

export const ALLOWED_MIME_TYPES = new Set([
  "image/png",
  "image/jpeg",
  "image/gif",
  "image/webp",
  "application/pdf",
  "application/zip",
  "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
  "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
  "text/plain",
  "text/csv",
  "text/markdown",
  "application/json",
]);

export const BLOCKED_EXTENSIONS = new Set([
  ".exe",
  ".sh",
  ".bat",
  ".cmd",
  ".js",
  ".mjs",
  ".html",
  ".htm",
  ".svg",
  ".php",
]);

export type CollabErrorCode =
  | "CHECKLIST_LIMIT_REACHED"
  | "BOARD_ARCHIVED"
  | "SAVE_FAILED"
  | "UNSUPPORTED_FILE_TYPE"
  | "EMPTY_FILE"
  | "INVALID_FILE_SIZE"
  | "TASK_ATTACHMENT_LIMIT_REACHED"
  | "WORKSPACE_STORAGE_QUOTA_EXCEEDED"
  | "PRESIGN_FAILED"
  | "UPLOAD_FAILED"
  | "CONFIRM_FAILED"
  | "PRESIGNED_URL_EXPIRED"
  | "FORBIDDEN"
  | "VALIDATION_FAILED";

export type CollabOutcome<T> =
  | { ok: true; data: T }
  | { ok: false; code: CollabErrorCode; message: string };

// =============================================================================
// GAP-035 · Checklist & Watchers
// =============================================================================

export interface ChecklistItem {
  id: string;
  taskId: string;
  title: string;
  completed: boolean;
  position: number;
  source: "AI" | "MANUAL";
  updatedAt: string;
}

export interface TaskWatcher {
  userId: string;
  name: string;
  initials: string;
}

export function createInitialChecklist(taskId: string): ChecklistItem[] {
  if (taskId === "T-201") {
    return [
      {
        id: "chk-ai-1",
        taskId,
        title: "Keep active filters while offline",
        completed: true,
        position: 0,
        source: "AI",
        updatedAt: "2026-12-22T08:00:00Z",
      },
      {
        id: "chk-ai-2",
        taskId,
        title: "Restore correct column after STOMP reconnect",
        completed: false,
        position: 1,
        source: "AI",
        updatedAt: "2026-12-22T08:05:00Z",
      },
      {
        id: "chk-man-1",
        taskId,
        title: "Verify duplicate event sequence is ignored",
        completed: false,
        position: 2,
        source: "MANUAL",
        updatedAt: "2026-12-22T08:30:00Z",
      },
    ];
  }
  return [
    {
      id: `chk-${taskId}-1`,
      taskId,
      title: "Review acceptance criteria",
      completed: false,
      position: 0,
      source: "MANUAL",
      updatedAt: "2026-12-22T09:00:00Z",
    },
  ];
}

export function reindexChecklist(items: ChecklistItem[]): ChecklistItem[] {
  return items.map((item, index) => ({ ...item, position: index }));
}

export function checklistSummary(items: ChecklistItem[]): { completed: number; total: number } {
  const completed = items.filter((i) => i.completed).length;
  return { completed, total: items.length };
}

export function addChecklistItem(
  items: ChecklistItem[],
  input: {
    taskId: string;
    title: string;
    boardArchived?: boolean;
    simulateError?: boolean;
    source?: "AI" | "MANUAL";
  },
): CollabOutcome<ChecklistItem[]> {
  if (input.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  const title = input.title.trim();
  if (!title) {
    return { ok: false, code: "VALIDATION_FAILED", message: "Checklist item title cannot be empty." };
  }
  if (items.length >= MAX_CHECKLIST_ITEMS) {
    return {
      ok: false,
      code: "CHECKLIST_LIMIT_REACHED",
      message: `Maximum of ${MAX_CHECKLIST_ITEMS} checklist items reached.`,
    };
  }
  if (input.simulateError) {
    return { ok: false, code: "SAVE_FAILED", message: "Simulated save error. Rolled back." };
  }
  const created: ChecklistItem = {
    id: `chk-${Date.now()}-${items.length + 1}`,
    taskId: input.taskId,
    title: title.slice(0, 200),
    completed: false,
    position: items.length,
    source: input.source ?? "MANUAL",
    updatedAt: new Date().toISOString(),
  };
  return { ok: true, data: reindexChecklist([...items, created]) };
}

export function updateChecklistItem(
  items: ChecklistItem[],
  itemId: string,
  patch: { title?: string; completed?: boolean },
  options?: { boardArchived?: boolean; simulateError?: boolean },
): CollabOutcome<ChecklistItem[]> {
  if (options?.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  if (options?.simulateError) {
    return { ok: false, code: "SAVE_FAILED", message: "Simulated save error. Rolled back." };
  }
  const nextTitle = patch.title !== undefined ? patch.title.trim() : undefined;
  if (nextTitle !== undefined && !nextTitle) {
    return { ok: false, code: "VALIDATION_FAILED", message: "Checklist item title cannot be empty." };
  }
  const updated = items.map((item) =>
    item.id === itemId
      ? {
          ...item,
          title: nextTitle !== undefined ? nextTitle.slice(0, 200) : item.title,
          completed: patch.completed !== undefined ? patch.completed : item.completed,
          updatedAt: new Date().toISOString(),
        }
      : item,
  );
  return { ok: true, data: updated };
}

export function reorderChecklistItem(
  items: ChecklistItem[],
  itemId: string,
  direction: "up" | "down",
  options?: { boardArchived?: boolean; simulateError?: boolean },
): CollabOutcome<ChecklistItem[]> {
  if (options?.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  if (options?.simulateError) {
    return { ok: false, code: "SAVE_FAILED", message: "Simulated save error. Rolled back." };
  }
  const idx = items.findIndex((i) => i.id === itemId);
  if (idx === -1) return { ok: true, data: items };
  const target = direction === "up" ? idx - 1 : idx + 1;
  if (target < 0 || target >= items.length) return { ok: true, data: items };
  const copy = [...items];
  const [moved] = copy.splice(idx, 1);
  copy.splice(target, 0, moved);
  return { ok: true, data: reindexChecklist(copy) };
}

export function deleteChecklistItem(
  items: ChecklistItem[],
  itemId: string,
  options?: { boardArchived?: boolean; simulateError?: boolean },
): CollabOutcome<ChecklistItem[]> {
  if (options?.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  if (options?.simulateError) {
    return { ok: false, code: "SAVE_FAILED", message: "Simulated save error. Rolled back." };
  }
  return { ok: true, data: reindexChecklist(items.filter((i) => i.id !== itemId)) };
}

export function toggleSelfWatcher(
  watchers: TaskWatcher[],
  self: TaskWatcher,
  options?: { boardArchived?: boolean },
): CollabOutcome<{ watchers: TaskWatcher[]; watching: boolean }> {
  if (options?.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  const exists = watchers.some((w) => w.userId === self.userId);
  const next = exists ? watchers.filter((w) => w.userId !== self.userId) : [...watchers, self];
  return { ok: true, data: { watchers: next, watching: !exists } };
}

// =============================================================================
// GAP-036 · Safe Task Attachments
// =============================================================================

export interface TaskAttachment {
  id: string;
  taskId: string;
  clientUploadId: string;
  fileName: string;
  mimeType: string;
  sizeBytes: number;
  uploadedBy: string;
  uploadedAt: string;
  previewText?: string;
}

export type FailStage = "none" | "presign" | "upload" | "confirm" | "expired_url";

export function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(2)} MB`;
}

export function fileExtension(fileName: string): string {
  const idx = fileName.lastIndexOf(".");
  return idx >= 0 ? fileName.slice(idx).toLowerCase() : "";
}

export function validateAttachmentCandidate(
  existing: TaskAttachment[],
  workspaceUsedBytes: number,
  candidate: { fileName: string; mimeType: string; sizeBytes: number },
  options?: { boardArchived?: boolean },
): CollabOutcome<true> {
  if (options?.boardArchived) {
    return { ok: false, code: "BOARD_ARCHIVED", message: "Board is archived and read-only." };
  }
  const ext = fileExtension(candidate.fileName);
  if (BLOCKED_EXTENSIONS.has(ext) || !ALLOWED_MIME_TYPES.has(candidate.mimeType)) {
    return {
      ok: false,
      code: "UNSUPPORTED_FILE_TYPE",
      message: `File type not allowed (${candidate.fileName}). Executable and active HTML/SVG files are blocked.`,
    };
  }
  if (candidate.sizeBytes <= 0) {
    return { ok: false, code: "EMPTY_FILE", message: "File is empty." };
  }
  if (candidate.sizeBytes > MAX_FILE_BYTES) {
    return {
      ok: false,
      code: "INVALID_FILE_SIZE",
      message: `File exceeds ${formatBytes(MAX_FILE_BYTES)} limit.`,
    };
  }
  if (existing.length >= MAX_TASK_ATTACHMENTS) {
    return {
      ok: false,
      code: "TASK_ATTACHMENT_LIMIT_REACHED",
      message: `Task already has ${MAX_TASK_ATTACHMENTS} attachments.`,
    };
  }
  if (workspaceUsedBytes + candidate.sizeBytes > WORKSPACE_STORAGE_QUOTA_BYTES) {
    return {
      ok: false,
      code: "WORKSPACE_STORAGE_QUOTA_EXCEEDED",
      message: `Workspace storage quota (${formatBytes(WORKSPACE_STORAGE_QUOTA_BYTES)}) exceeded.`,
    };
  }
  return { ok: true, data: true };
}

export function runSimulatedUploadFlow(
  existing: TaskAttachment[],
  workspaceUsedBytes: number,
  input: {
    taskId: string;
    clientUploadId: string;
    fileName: string;
    mimeType: string;
    sizeBytes: number;
    uploadedBy: string;
    previewText?: string;
    failStage?: FailStage;
    boardArchived?: boolean;
  },
): CollabOutcome<{ attachment: TaskAttachment; attachments: TaskAttachment[]; deduplicated: boolean }> {
  // Idempotent retry: return existing attachment if clientUploadId already confirmed.
  const already = existing.find((a) => a.clientUploadId === input.clientUploadId);
  if (already) {
    return { ok: true, data: { attachment: already, attachments: existing, deduplicated: true } };
  }

  const valid = validateAttachmentCandidate(
    existing,
    workspaceUsedBytes,
    { fileName: input.fileName, mimeType: input.mimeType, sizeBytes: input.sizeBytes },
    { boardArchived: input.boardArchived },
  );
  if (!valid.ok) return valid;

  const failStage = input.failStage ?? "none";
  if (failStage === "presign") {
    return { ok: false, code: "PRESIGN_FAILED", message: "Failed to request upload URL (presign)." };
  }
  if (failStage === "expired_url") {
    return { ok: false, code: "PRESIGNED_URL_EXPIRED", message: "Presigned upload URL expired. Retry to issue a new URL." };
  }
  if (failStage === "upload") {
    return { ok: false, code: "UPLOAD_FAILED", message: "Binary upload interrupted. Safe to retry without duplicating." };
  }
  if (failStage === "confirm") {
    return { ok: false, code: "CONFIRM_FAILED", message: "Upload succeeded but confirm failed. Retry confirm." };
  }

  const attachment: TaskAttachment = {
    id: `att-${Date.now()}-${existing.length + 1}`,
    taskId: input.taskId,
    clientUploadId: input.clientUploadId,
    fileName: input.fileName.replace(/[\\/\0]/g, "_").slice(0, 120),
    mimeType: input.mimeType,
    sizeBytes: input.sizeBytes,
    uploadedBy: input.uploadedBy,
    uploadedAt: new Date().toISOString(),
    previewText: input.previewText,
  };
  return {
    ok: true,
    data: {
      attachment,
      attachments: [attachment, ...existing],
      deduplicated: false,
    },
  };
}

export function createInitialAttachments(taskId: string): TaskAttachment[] {
  if (taskId === "T-201") {
    return [
      {
        id: "att-seed-1",
        taskId,
        clientUploadId: "seed-upload-1",
        fileName: "board-sync-trace.log",
        mimeType: "text/plain",
        sizeBytes: 2480,
        uploadedBy: "Xuan Le",
        uploadedAt: "2026-12-22T09:14:00Z",
        previewText: "[09:13:58] STOMP disconnect\n[09:14:01] Reconnected, missed seq=42\n[09:14:02] Snapshot reload expected",
      },
    ];
  }
  return [];
}

// =============================================================================
// GAP-037 · Activity History & Board Presence
// =============================================================================

export interface ActivityEntry {
  id: string;
  taskId: string;
  actor: string;
  action: string;
  detail: string;
  at: string;
}

export function createInitialActivity(taskId: string): ActivityEntry[] {
  const base = taskId === "T-201" ? 14 : 3;
  return Array.from({ length: base }, (_, i) => ({
    id: `act-${taskId}-${base - i}`,
    taskId,
    actor: i % 3 === 0 ? "Xuan Le" : i % 3 === 1 ? "Tien Lam" : "Anh Ly",
    action: i === 0 ? "STATUS_CHANGED" : i % 2 === 0 ? "COMMENT_ADDED" : "GIT_LINKED",
    detail:
      i === 0
        ? "Moved card to In progress"
        : i % 2 === 0
          ? `Posted update #${base - i} on ${taskId}`
          : `Synced event #${base - i} for ${taskId}`,
    at: new Date(Date.UTC(2026, 11, 22, 10, 0) - i * 25 * 60 * 1000).toISOString(),
  }));
}

export function paginateActivity(
  entries: ActivityEntry[],
  taskId: string,
  page: number,
  size = ACTIVITY_PAGE_SIZE,
): { items: ActivityEntry[]; page: number; total: number; hasNext: boolean } {
  const scoped = entries.filter((e) => e.taskId === taskId);
  const safePage = Math.max(0, page);
  const start = safePage * size;
  return {
    items: scoped.slice(start, start + size),
    page: safePage,
    total: scoped.length,
    hasNext: start + size < scoped.length,
  };
}

export type PresenceStatus = "CONNECTED" | "DISCONNECTED" | "RECONNECTING";

export interface PresenceUser {
  userId: string;
  name: string;
  initials: string;
  color: string;
  boardId: string;
}

export interface BoardPresenceState {
  boardId: string;
  status: PresenceStatus;
  stale: boolean;
  users: PresenceUser[];
  seenEventIds: string[];
  requestSeq: number;
}

export type PresenceEvent =
  | { type: "SNAPSHOT"; boardId: string; requestSeq: number; users: PresenceUser[] }
  | { type: "JOIN"; boardId: string; eventId: string; user: PresenceUser }
  | { type: "LEAVE"; boardId: string; eventId: string; userId: string }
  | { type: "DISCONNECT"; boardId: string }
  | { type: "RECONNECTING"; boardId: string }
  | { type: "CLEAR"; boardId: string };

export function createInitialPresenceState(boardId: string): BoardPresenceState {
  return {
    boardId,
    status: "CONNECTED",
    stale: false,
    users:
      boardId === "platform"
        ? [
            { userId: "u-xl", name: "Xuan Le", initials: "XL", color: "bg-[#0369a1]", boardId },
            { userId: "u-tl", name: "Tien Lam", initials: "TL", color: "bg-indigo-700", boardId },
            { userId: "u-mk", name: "Minh Khoa", initials: "MK", color: "bg-[#047857]", boardId },
          ]
        : [{ userId: "u-tl", name: "Tien Lam", initials: "TL", color: "bg-indigo-700", boardId }],
    seenEventIds: [],
    requestSeq: 1,
  };
}

/**
 * Pure reducer enforcing board scoping, event deduplication, disconnect stale marking,
 * and dropping late snapshot responses from an older requestSeq or different boardId.
 */
export function reduceBoardPresence(
  state: BoardPresenceState,
  event: PresenceEvent,
): BoardPresenceState {
  if (event.type === "CLEAR") {
    return {
      boardId: event.boardId,
      status: "RECONNECTING",
      stale: true,
      users: [],
      seenEventIds: [],
      requestSeq: state.requestSeq + 1,
    };
  }
  if (event.boardId !== state.boardId) {
    return state;
  }
  if (event.type === "SNAPSHOT") {
    if (event.requestSeq < state.requestSeq) {
      return state; // drop late snapshot
    }
    const unique = Array.from(new Map(event.users.map((u) => [u.userId, u])).values());
    return {
      ...state,
      status: "CONNECTED",
      stale: false,
      users: unique,
      requestSeq: event.requestSeq,
    };
  }
  if (event.type === "DISCONNECT") {
    return { ...state, status: "DISCONNECTED", stale: true };
  }
  if (event.type === "RECONNECTING") {
    return { ...state, status: "RECONNECTING", stale: true };
  }
  if (state.seenEventIds.includes(event.eventId)) {
    return state; // deduplicate
  }
  const seenEventIds = [...state.seenEventIds.slice(-99), event.eventId];
  if (event.type === "JOIN") {
    const exists = state.users.some((u) => u.userId === event.user.userId);
    return {
      ...state,
      seenEventIds,
      users: exists ? state.users : [...state.users, event.user],
    };
  }
  if (event.type === "LEAVE") {
    return {
      ...state,
      seenEventIds,
      users: state.users.filter((u) => u.userId !== event.userId),
    };
  }
  return state;
}
