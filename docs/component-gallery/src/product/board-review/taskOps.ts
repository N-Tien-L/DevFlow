import type { Criteria, State, Work } from "./model.ts";
import { priorities, types } from "./model.ts";

export const TASK_TITLE_MAX_LENGTH = 255;
export const TASK_DESCRIPTION_MAX_LENGTH = 10_000;
export const COMMENT_MAX_LENGTH = 5_000;
export const MAX_TASK_ASSIGNEES = 10;

export function getTaskAssigneeIds(task: Pick<Work, "owner" | "assigneeIds">): string[] {
  if (task.assigneeIds !== undefined) return task.assigneeIds;
  return task.owner ? [task.owner] : [];
}

/** Deduplicate and preserve selection order. Matches production contract: assigneeIds wins over legacy owner. */
export function normalizeAssigneeIds(assigneeIds?: readonly string[], legacyOwner?: string): string[] {
  const source = assigneeIds !== undefined ? assigneeIds : (legacyOwner ? [legacyOwner] : []);
  const seen = new Set<string>();
  const out: string[] = [];
  for (const raw of source) {
    const id = raw.trim();
    if (!id || seen.has(id)) continue;
    seen.add(id);
    out.push(id);
  }
  return out;
}

export function codePointLength(value: string): number {
  return [...value].length;
}

export function sanitizeMarkdownText(raw: string): string {
  return raw
    .replace(/<script[\s\S]*?>[\s\S]*?<\/script>/gi, "")
    .replace(/<iframe[\s\S]*?>[\s\S]*?<\/iframe>/gi, "")
    .replace(/\son\w+\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)/gi, "")
    .replace(/javascript\s*:/gi, "blocked:")
    .replace(/<\/?[a-z][^>]*>/gi, "");
}

export interface TaskDraft {
  title: string;
  description: string;
  columnId: string;
  owner: string;
  assigneeIds?: string[];
  priority: Work["priority"];
  type: Work["type"];
  points: number | null;
  start: string;
  due: string | null;
}

export interface TaskDraftErrors {
  title?: string;
  description?: string;
  columnId?: string;
  owner?: string;
  priority?: string;
  dates?: string;
  points?: string;
}

export const ALLOWED_MEMBERS = ["", "TL", "XL", "AL", "MK"] as const;
export const VALID_STORY_POINTS = [0, 1, 2, 3, 5, 8, 13, 21] as const;

export function parseStoryPointsInput(raw: string): { value: number | null; error?: string } {
  const trimmed = raw.trim();
  if (!trimmed) return { value: null };
  if (!/^\d+$/.test(trimmed)) return { value: null, error: "INVALID_STORY_POINTS" };
  const num = Number(trimmed);
  if (!Number.isSafeInteger(num) || !(VALID_STORY_POINTS as readonly number[]).includes(num)) {
    return { value: null, error: "INVALID_STORY_POINTS" };
  }
  return { value: num };
}

export function validateTaskDraft(
  state: State,
  boardId: string,
  draft: TaskDraft,
): { ok: true } | { ok: false; code: string; errors: TaskDraftErrors } {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) return { ok: false, code: "NOT_FOUND", errors: { columnId: "NOT_FOUND" } };
  if (board.archived) return { ok: false, code: "BOARD_ARCHIVED", errors: {} };

  const errors: TaskDraftErrors = {};
  const title = draft.title.trim();
  if (!title) errors.title = "TITLE_REQUIRED";
  else if (codePointLength(title) > TASK_TITLE_MAX_LENGTH) errors.title = "TITLE_TOO_LONG";

  if (codePointLength(draft.description) > TASK_DESCRIPTION_MAX_LENGTH) {
    errors.description = "DESCRIPTION_TOO_LONG";
  }

  if (!board.columns.some(c => c.id === draft.columnId)) {
    errors.columnId = "COLUMN_NOT_FOUND";
  }

  const normalizedAssignees = normalizeAssigneeIds(draft.assigneeIds, draft.owner);
  if (normalizedAssignees.length > MAX_TASK_ASSIGNEES) {
    errors.owner = "ASSIGNEE_LIMIT_EXCEEDED";
  } else if (normalizedAssignees.some(id => !(ALLOWED_MEMBERS as readonly string[]).includes(id))) {
    errors.owner = "INVALID_ASSIGNEE";
  }

  if (!(priorities as readonly string[]).includes(draft.priority)) {
    errors.priority = "INVALID_PRIORITY";
  }

  if (!(types as readonly string[]).includes(draft.type)) {
    errors.columnId = errors.columnId ?? "ISSUE_TYPE_REQUIRED";
  }

  if (draft.points !== null && !(VALID_STORY_POINTS as readonly number[]).includes(draft.points)) {
    errors.points = "INVALID_STORY_POINTS";
  }

  if (draft.start && draft.due) {
    const startMs = Date.parse(draft.start);
    const dueMs = Date.parse(draft.due);
    if (Number.isNaN(startMs) || Number.isNaN(dueMs) || startMs > dueMs) {
      errors.dates = "INVALID_DATE_RANGE";
    }
  }

  const firstKey = Object.keys(errors)[0] as keyof TaskDraftErrors | undefined;
  if (firstKey) {
    return { ok: false, code: errors[firstKey]!, errors };
  }
  return { ok: true };
}

export function formatEtag(version: number): string {
  return `"v${version}"`;
}

export function parseEtag(etag: string): number | null {
  const match = /^"?v?(\d+)"?$/.exec(etag.trim());
  return match ? Number(match[1]) : null;
}

export function hasActiveFilter(criteria?: Criteria): boolean {
  if (!criteria) return false;
  if (criteria.text?.trim()) return true;
  if (criteria.owner) return true;
  if (criteria.priority) return true;
  if (criteria.due) return true;
  if (criteria.type) return true;
  if (criteria.blocked) return true;
  if (criteria.label) return true;
  if (criteria.labelIds && criteria.labelIds.length > 0) return true;
  return false;
}

export function isDragLocked(opts: {
  hasFilter: boolean;
  columnLoaded?: boolean;
  archived?: boolean;
  readOnly?: boolean;
}): { locked: boolean; reason?: "FILTERED" | "PARTIAL_LOAD" | "BOARD_ARCHIVED" | "READ_ONLY" } {
  if (opts.archived) return { locked: true, reason: "BOARD_ARCHIVED" };
  if (opts.readOnly) return { locked: true, reason: "READ_ONLY" };
  if (opts.hasFilter) return { locked: true, reason: "FILTERED" };
  if (opts.columnLoaded === false) return { locked: true, reason: "PARTIAL_LOAD" };
  return { locked: false };
}

export type UndoEntry =
  | {
      id: string;
      kind: "move";
      boardId: string;
      taskIds: string[];
      previousPositions: Record<string, { columnId: string; column: Work["column"]; orderIndex: number }>;
      expiresAt: number;
    }
  | {
      id: string;
      kind: "archive";
      boardId: string;
      taskIds: string[];
      previousArchived: Record<string, boolean>;
      expiresAt: number;
    };

export type VersionMap = Record<string, number>;
export type DeletedSet = Record<string, string | true>;

export interface TaskOpsState {
  versions: VersionMap;
  deleted: DeletedSet;
  descriptions: Record<string, string>;
  seenEvents: string[];
  lastUndo: UndoEntry | null;
}

function isDeletedOnBoard(ops: TaskOpsState, boardId: string, taskId: string): boolean {
  const entry = ops.deleted[taskId];
  return entry === true || entry === boardId;
}

export function seedTaskOps(state: State): TaskOpsState {
  const versions: VersionMap = {};
  const descriptions: Record<string, string> = {};
  for (const task of state.tasks) {
    versions[task.id] = 1;
    descriptions[task.id] = task.id === "T-201"
      ? "Đối chiếu trạng thái thẻ sau khi STOMP kết nối lại. Kiểm tra CI #882 trước khi duyệt PR #142."
      : "";
  }
  return {
    versions,
    deleted: {},
    descriptions,
    seenEvents: [],
    lastUndo: null,
  };
}

export function checkVersionConflict(
  ops: TaskOpsState,
  taskId: string,
  expectedEtag: string,
): { ok: true; currentVersion: number } | { ok: false; code: "REMOTE_DELETED" | "VERSION_CONFLICT"; currentVersion?: number } {
  if (ops.deleted[taskId]) return { ok: false, code: "REMOTE_DELETED" };
  const currentVersion = ops.versions[taskId] ?? 1;
  const expected = parseEtag(expectedEtag);
  if (expected === null || expected !== currentVersion) {
    return { ok: false, code: "VERSION_CONFLICT", currentVersion };
  }
  return { ok: true, currentVersion };
}

export function applyTaskUpdateWithVersion(
  state: State,
  ops: TaskOpsState,
  boardId: string,
  taskId: string,
  expectedEtag: string,
  draft: TaskDraft,
): { state: State; ops: TaskOpsState; version: number; etag: string } {
  const existing = state.tasks.find(t => t.id === taskId && t.boardId === boardId);
  if (!existing || ops.deleted[taskId]) throw new Error("REMOTE_DELETED");
  const conflict = checkVersionConflict(ops, taskId, expectedEtag);
  if (!conflict.ok) throw new Error(conflict.code);
  const valid = validateTaskDraft(state, boardId, draft);
  if (!valid.ok) throw new Error(valid.code);

  const board = state.boards.find(b => b.id === boardId)!;
  const col = board.columns.find(c => c.id === draft.columnId)!;
  const legacyCol = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[col.status] as Work["column"];
  const cleanTitle = draft.title.normalize("NFC").trim();
  const cleanDesc = sanitizeMarkdownText(draft.description);
  const nextAssignees = normalizeAssigneeIds(draft.assigneeIds, draft.owner);
  const nextVersion = conflict.currentVersion + 1;

  const nextState: State = {
    ...state,
    tasks: state.tasks.map(t =>
      t.id === taskId && t.boardId === boardId
        ? {
            ...t,
            title: cleanTitle,
            en: cleanTitle,
            columnId: draft.columnId,
            column: legacyCol,
            owner: nextAssignees[0] ?? "",
            assigneeIds: nextAssignees,
            priority: draft.priority,
            type: draft.type,
            points: draft.points,
            start: draft.start,
            due: draft.due,
          }
        : t,
    ),
  };
  const nextOps: TaskOpsState = {
    ...ops,
    versions: { ...ops.versions, [taskId]: nextVersion },
    descriptions: { ...ops.descriptions, [taskId]: cleanDesc },
  };
  return { state: nextState, ops: nextOps, version: nextVersion, etag: formatEtag(nextVersion) };
}

export interface RealtimeEvent {
  eventId: string;
  boardId: string;
  taskId: string;
  version: number;
  kind: "UPDATED" | "DELETED" | "SNAPSHOT";
  patch?: Partial<Pick<Work, "title" | "en" | "columnId" | "priority" | "due" | "owner" | "archived">>;
  snapshotTasks?: Work[];
}

export function reconcileRealtimeEvent(
  state: State,
  ops: TaskOpsState,
  activeBoardId: string,
  event: RealtimeEvent,
): { applied: boolean; reason?: "DUPLICATE" | "WRONG_BOARD" | "STALE_VERSION"; state: State; ops: TaskOpsState } {
  if (event.boardId !== activeBoardId) {
    return { applied: false, reason: "WRONG_BOARD", state, ops };
  }
  if (ops.seenEvents.includes(event.eventId)) {
    return { applied: false, reason: "DUPLICATE", state, ops };
  }
  if (event.kind === "SNAPSHOT" && event.snapshotTasks) {
    const others = state.tasks.filter(t => t.boardId !== activeBoardId);
    const nextVersions = { ...ops.versions };
    for (const t of event.snapshotTasks) {
      nextVersions[t.id] = Math.max(nextVersions[t.id] ?? 1, event.version);
    }
    return {
      applied: true,
      state: { ...state, tasks: [...others, ...event.snapshotTasks] },
      ops: { ...ops, versions: nextVersions, seenEvents: [...ops.seenEvents, event.eventId] },
    };
  }
  const currentVersion = ops.versions[event.taskId] ?? 1;
  if (event.version < currentVersion) {
    return { applied: false, reason: "STALE_VERSION", state, ops };
  }
  if (event.kind === "DELETED") {
    return {
      applied: true,
      state: { ...state, tasks: state.tasks.filter(t => !(t.boardId === activeBoardId && t.id === event.taskId)) },
      ops: {
        ...ops,
        deleted: { ...ops.deleted, [event.taskId]: activeBoardId },
        versions: { ...ops.versions, [event.taskId]: event.version },
        seenEvents: [...ops.seenEvents, event.eventId],
      },
    };
  }
  return {
    applied: true,
    state: {
      ...state,
      tasks: state.tasks.map(t =>
        t.boardId === activeBoardId && t.id === event.taskId ? { ...t, ...event.patch } : t,
      ),
    },
    ops: {
      ...ops,
      versions: { ...ops.versions, [event.taskId]: event.version },
      seenEvents: [...ops.seenEvents, event.eventId],
    },
  };
}

export function archiveOrRestoreTasks(
  state: State,
  ops: TaskOpsState,
  boardId: string,
  taskIds: string[],
  archived: boolean,
): { state: State; ops: TaskOpsState; undo: UndoEntry } {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  if (board.archived) throw new Error("BOARD_ARCHIVED");

  const prev: Record<string, boolean> = {};
  const idSet = new Set(taskIds);
  const nextTasks = state.tasks.map(t => {
    if (t.boardId === boardId && idSet.has(t.id) && !ops.deleted[t.id]) {
      prev[t.id] = t.archived;
      return { ...t, archived };
    }
    return t;
  });
  const undo: UndoEntry = {
    id: crypto.randomUUID(),
    kind: "archive",
    boardId,
    taskIds: Object.keys(prev),
    previousArchived: prev,
    expiresAt: Date.now() + 8_000,
  };
  return {
    state: { ...state, tasks: nextTasks },
    ops: { ...ops, lastUndo: undo },
    undo,
  };
}

export function deleteTaskPermanently(
  state: State,
  ops: TaskOpsState,
  boardId: string,
  taskId: string,
): { state: State; ops: TaskOpsState } {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  if (board.archived) throw new Error("BOARD_ARCHIVED");
  const task = state.tasks.find(t => t.boardId === boardId && t.id === taskId);
  if (ops.deleted[taskId] || !task) throw new Error("NOT_FOUND");
  // Any member may delete, but only a task that is still active (TaskManagementService.requireActiveTask).
  if (task.archived) throw new Error("TASK_ARCHIVED");
  return {
    state: { ...state, tasks: state.tasks.filter(t => !(t.boardId === boardId && t.id === taskId)) },
    ops: {
      ...ops,
      deleted: { ...ops.deleted, [taskId]: boardId },
      lastUndo: ops.lastUndo?.taskIds.includes(taskId)
        ? { ...ops.lastUndo, taskIds: ops.lastUndo.taskIds.filter(id => id !== taskId) }
        : ops.lastUndo,
    },
  };
}

export function applyUndo(
  state: State,
  ops: TaskOpsState,
  entry: UndoEntry,
): { state: State; ops: TaskOpsState; restoredIds: string[]; skippedDeletedIds: string[] } {
  const board = state.boards.find(b => b.id === entry.boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  if (board.archived) throw new Error("BOARD_ARCHIVED");

  const restoredIds: string[] = [];
  const skippedDeletedIds: string[] = [];
  const idSet = new Set(entry.taskIds);

  const nextTasks = state.tasks.map(t => {
    if (t.boardId !== entry.boardId || !idSet.has(t.id)) return t;
    if (ops.deleted[t.id]) {
      skippedDeletedIds.push(t.id);
      return t;
    }
    if (entry.kind === "archive" && Object.hasOwn(entry.previousArchived, t.id)) {
      restoredIds.push(t.id);
      return { ...t, archived: entry.previousArchived[t.id] };
    }
    if (entry.kind === "move" && Object.hasOwn(entry.previousPositions, t.id)) {
      const prev = entry.previousPositions[t.id];
      restoredIds.push(t.id);
      return { ...t, columnId: prev.columnId, column: prev.column };
    }
    return t;
  });

  // Ensure any task IDs that are no longer in state.tasks are reported as skipped (never resurrected)
  for (const id of entry.taskIds) {
    if (!restoredIds.includes(id) && !skippedDeletedIds.includes(id)) {
      skippedDeletedIds.push(id);
    }
  }

  return {
    state: { ...state, tasks: nextTasks },
    ops: { ...ops, lastUndo: null },
    restoredIds,
    skippedDeletedIds,
  };
}

export function listArchivedTasks(state: State, boardId: string, page = 0, size = 10) {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  const all = state.tasks.filter(t => t.boardId === boardId && t.archived);
  const start = page * size;
  return {
    total: all.length,
    page,
    size,
    rows: all.slice(start, start + size),
  };
}

export function checkTaskDeepLink(
  state: State,
  ops: TaskOpsState,
  boardId: string,
  taskId: string,
): "ACTIVE" | "ARCHIVED" | "DELETED" | "NOT_FOUND" | "FORBIDDEN" {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) return "FORBIDDEN";
  if (isDeletedOnBoard(ops, boardId, taskId)) return "DELETED";
  const task = state.tasks.find(t => t.boardId === boardId && t.id === taskId);
  if (!task) return "NOT_FOUND";
  return task.archived ? "ARCHIVED" : "ACTIVE";
}
