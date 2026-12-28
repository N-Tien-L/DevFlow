import {
  createInitialActivity,
  createInitialAttachments,
  createInitialChecklist,
  type ActivityEntry,
  type ChecklistItem,
  type TaskAttachment,
  type TaskWatcher,
} from "./model.ts";

export interface TaskCollabSnapshot {
  items: ChecklistItem[];
  watchers: TaskWatcher[];
  attachments: TaskAttachment[];
  activity: ActivityEntry[];
}

const store = new Map<string, TaskCollabSnapshot>();

export function collabScopeKey(workspaceId: string, boardId: string, taskId: string): string {
  return `${workspaceId}::${boardId}::${taskId}`;
}

export function getTaskCollabSnapshot(
  workspaceId: string,
  boardId: string,
  taskId: string,
): TaskCollabSnapshot {
  const key = collabScopeKey(workspaceId, boardId, taskId);
  const existing = store.get(key);
  if (existing) return existing;
  const fresh: TaskCollabSnapshot = {
    items: createInitialChecklist(taskId),
    watchers: [{ userId: "u-xl", name: "Xuan Le", initials: "XL" }],
    attachments: createInitialAttachments(taskId),
    activity: createInitialActivity(taskId),
  };
  store.set(key, fresh);
  return fresh;
}

export function patchTaskCollabSnapshot(
  workspaceId: string,
  boardId: string,
  taskId: string,
  updater: (current: TaskCollabSnapshot) => TaskCollabSnapshot,
): TaskCollabSnapshot {
  const key = collabScopeKey(workspaceId, boardId, taskId);
  const current = getTaskCollabSnapshot(workspaceId, boardId, taskId);
  const next = updater(current);
  store.set(key, next);
  return next;
}

export function resetTaskCollabStore() {
  store.clear();
}
