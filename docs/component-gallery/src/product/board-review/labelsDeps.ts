import type { Criteria, State, Work } from "./model.ts";

export const LABEL_NAME_MAX_LENGTH = 50;
export const DEFAULT_LABEL_COLORS = [
  "#2563eb", "#059669", "#d97706", "#dc2626", "#7c3aed", "#0891b2", "#475569", "#db2777",
] as const;

export interface LabelDef {
  id: string;
  boardId: string;
  name: string;
  color: string;
}

export interface DependencyEdge {
  id: string;
  boardId: string;
  blockerId: string;
  blockedId: string;
}

export interface LabelsDepsState {
  labels: LabelDef[];
  /** taskId -> array of labelIds (idempotent, deduplicated) */
  taskLabels: Record<string, string[]>;
  dependencies: DependencyEdge[];
  simulate429?: boolean;
}

function assertBoardWritable(state: State, boardId: string) {
  const board = state.boards.find(b => b.id === boardId);
  const ws = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !ws?.role) throw new Error("NOT_FOUND");
  if (board.archived) throw new Error("BOARD_ARCHIVED");
  return { board, ws };
}

function isValidHexColor(color: string): boolean {
  return /^#[0-9a-fA-F]{6}$/.test(color.trim());
}

export function seedLabelsDeps(state: State): LabelsDepsState {
  const labels: LabelDef[] = [];
  const taskLabels: Record<string, string[]> = {};
  const seenByBoard = new Map<string, Map<string, LabelDef>>();

  for (const task of state.tasks) {
    let map = seenByBoard.get(task.boardId);
    if (!map) {
      map = new Map();
      seenByBoard.set(task.boardId, map);
    }
    const rawTag = task.tag?.trim();
    if (!rawTag) continue;
    const key = rawTag.toLowerCase();
    let def = map.get(key);
    if (!def) {
      def = {
        id: `lbl-${task.boardId}-${key.replace(/[^a-z0-9]+/g, "-")}`,
        boardId: task.boardId,
        name: rawTag,
        color: DEFAULT_LABEL_COLORS[map.size % DEFAULT_LABEL_COLORS.length],
      };
      map.set(key, def);
      labels.push(def);
    }
    taskLabels[task.id] = [def.id];
  }

  // Seed one realistic dependency on platform if tasks exist
  const dependencies: DependencyEdge[] = [];
  const hasT201 = state.tasks.some(t => t.boardId === "platform" && t.id === "T-201");
  const hasT198 = state.tasks.some(t => t.boardId === "platform" && t.id === "T-198");
  if (hasT201 && hasT198) {
    dependencies.push({ id: "dep-T-198-T-201", boardId: "platform", blockerId: "T-198", blockedId: "T-201" });
  }

  return { labels, taskLabels, dependencies, simulate429: false };
}

export const MAX_LABELS_PER_BOARD = 50;
export const MAX_LABELS_PER_TASK = 10;
export const MAX_LINKS_PER_DIRECTION = 25;

export function createLabel(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  name: string,
  color: string,
): { ld: LabelsDepsState; label: LabelDef } {
  assertBoardWritable(state, boardId);
  if (ld.simulate429) throw new Error("RATE_LIMITED");
  const cleanName = name.normalize("NFC").trim();
  if (!cleanName || [...cleanName].length > LABEL_NAME_MAX_LENGTH) throw new Error("INVALID_LABEL_NAME");
  if (!isValidHexColor(color)) throw new Error("INVALID_LABEL_COLOR");
  const dup = ld.labels.some(l => l.boardId === boardId && l.name.toLowerCase() === cleanName.toLowerCase());
  if (dup) throw new Error("LABEL_NAME_TAKEN");

  if (ld.labels.filter(l => l.boardId === boardId).length >= MAX_LABELS_PER_BOARD) throw new Error("LABEL_LIMIT_REACHED");

  const label: LabelDef = {
    id: `lbl-${boardId}-${crypto.randomUUID().slice(0, 8)}`,
    boardId,
    name: cleanName,
    color: color.trim().toLowerCase(),
  };
  return { ld: { ...ld, labels: [...ld.labels, label] }, label };
}

export function updateLabel(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  labelId: string,
  name: string,
  color: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  if (ld.simulate429) throw new Error("RATE_LIMITED");
  const existing = ld.labels.find(l => l.id === labelId && l.boardId === boardId);
  if (!existing) throw new Error("NOT_FOUND");
  const cleanName = name.normalize("NFC").trim();
  if (!cleanName || [...cleanName].length > LABEL_NAME_MAX_LENGTH) throw new Error("INVALID_LABEL_NAME");
  if (!isValidHexColor(color)) throw new Error("INVALID_LABEL_COLOR");
  const dup = ld.labels.some(
    l => l.boardId === boardId && l.id !== labelId && l.name.toLowerCase() === cleanName.toLowerCase(),
  );
  if (dup) throw new Error("LABEL_NAME_TAKEN");

  return {
    ...ld,
    labels: ld.labels.map(l => (l.id === labelId ? { ...l, name: cleanName, color: color.trim().toLowerCase() } : l)),
  };
}

export function deleteLabel(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  labelId: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  if (ld.simulate429) throw new Error("RATE_LIMITED");
  const nextTaskLabels: Record<string, string[]> = {};
  for (const [taskId, ids] of Object.entries(ld.taskLabels)) {
    nextTaskLabels[taskId] = ids.filter(id => id !== labelId);
  }
  return {
    ...ld,
    labels: ld.labels.filter(l => !(l.boardId === boardId && l.id === labelId)),
    taskLabels: nextTaskLabels,
  };
}

export function attachLabel(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  taskId: string,
  labelId: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  if (!ld.labels.some(l => l.id === labelId && l.boardId === boardId)) throw new Error("NOT_FOUND");
  if (!state.tasks.some(t => t.id === taskId && t.boardId === boardId)) throw new Error("NOT_FOUND");
  const current = ld.taskLabels[taskId] ?? [];
  if (current.includes(labelId)) return ld; // Idempotent
  if (current.length >= MAX_LABELS_PER_TASK) throw new Error("TASK_LABEL_LIMIT_REACHED");
  return { ...ld, taskLabels: { ...ld.taskLabels, [taskId]: [...current, labelId] } };
}

export function detachLabel(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  taskId: string,
  labelId: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  const current = ld.taskLabels[taskId] ?? [];
  if (!current.includes(labelId)) return ld; // Idempotent
  return { ...ld, taskLabels: { ...ld.taskLabels, [taskId]: current.filter(id => id !== labelId) } };
}

export function getTaskLabels(ld: LabelsDepsState, task: Pick<Work, "id" | "boardId" | "tag">): LabelDef[] {
  const ids = ld.taskLabels[task.id] ?? [];
  const defs = ids.map(id => ld.labels.find(l => l.id === id && l.boardId === task.boardId)).filter(Boolean) as LabelDef[];
  return defs;
}

/** OR across selected labels (matches either label ID or legacy label name for preset compatibility), AND with other criteria. */
export function taskMatchesLabelsOr(
  ld: LabelsDepsState,
  task: Work,
  criteria: Criteria,
): boolean {
  const selected = criteria.labelIds ?? (criteria.label ? [criteria.label] : []);
  if (!selected.length) return true;
  const attached = getTaskLabels(ld, task);
  const idSet = new Set(attached.map(l => l.id));
  const nameSet = new Set(attached.map(l => l.name.toLowerCase()));
  if (task.tag) nameSet.add(task.tag.toLowerCase());
  return selected.some(sel => idSet.has(sel) || nameSet.has(sel.toLowerCase()));
}

/** Returns true if adding edge blockerId -> blockedId would create a cycle in the board dependency graph. */
function wouldCreateCycle(edges: DependencyEdge[], boardId: string, blockerId: string, blockedId: string): boolean {
  // Adding blockerId -> blockedId creates a cycle iff blockerId is reachable from blockedId.
  const adj = new Map<string, string[]>();
  for (const e of edges) {
    if (e.boardId !== boardId) continue;
    const list = adj.get(e.blockerId) ?? [];
    list.push(e.blockedId);
    adj.set(e.blockerId, list);
  }
  const visited = new Set<string>();
  const stack = [blockedId];
  while (stack.length > 0) {
    const node = stack.pop()!;
    if (node === blockerId) return true;
    if (visited.has(node)) continue;
    visited.add(node);
    for (const next of adj.get(node) ?? []) {
      stack.push(next);
    }
  }
  return false;
}

export function addDependency(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  blockerId: string,
  blockedId: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  if (blockerId === blockedId) throw new Error("TASK_SELF_LINK");
  const blocker = state.tasks.find(t => t.id === blockerId && t.boardId === boardId && !t.archived);
  const blocked = state.tasks.find(t => t.id === blockedId && t.boardId === boardId && !t.archived);
  if (!blocker || !blocked) throw new Error("FORBIDDEN");
  if (ld.dependencies.some(e => e.boardId === boardId && e.blockerId === blockerId && e.blockedId === blockedId)) {
    throw new Error("TASK_LINK_ALREADY_EXISTS");
  }
  const links = ld.dependencies.filter(e => e.boardId === boardId);
  if (links.filter(e => e.blockerId === blockerId).length >= MAX_LINKS_PER_DIRECTION ||
      links.filter(e => e.blockedId === blockedId).length >= MAX_LINKS_PER_DIRECTION) {
    throw new Error("TASK_LINK_LIMIT_REACHED");
  }
  if (wouldCreateCycle(ld.dependencies, boardId, blockerId, blockedId)) {
    throw new Error("TASK_DEPENDENCY_CYCLE");
  }
  const edge: DependencyEdge = {
    id: `dep-${blockerId}-${blockedId}`,
    boardId,
    blockerId,
    blockedId,
  };
  return { ...ld, dependencies: [...ld.dependencies, edge] };
}

export function removeDependency(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
  blockerId: string,
  blockedId: string,
): LabelsDepsState {
  assertBoardWritable(state, boardId);
  return {
    ...ld,
    dependencies: ld.dependencies.filter(
      e => !(e.boardId === boardId && e.blockerId === blockerId && e.blockedId === blockedId),
    ),
  };
}

export function getTaskDependencies(ld: LabelsDepsState, boardId: string, taskId: string) {
  const blockedBy = ld.dependencies.filter(e => e.boardId === boardId && e.blockedId === taskId).map(e => e.blockerId);
  const blocking = ld.dependencies.filter(e => e.boardId === boardId && e.blockerId === taskId).map(e => e.blockedId);
  return { blockedBy, blocking };
}

export function computeBlockedCounts(
  state: State,
  ld: LabelsDepsState,
  boardId: string,
): Record<string, { blockedBy: number; blocking: number; isBlocked: boolean }> {
  const activeIds = new Set(state.tasks.filter(t => t.boardId === boardId && !t.archived).map(t => t.id));
  const map: Record<string, { blockedBy: number; blocking: number; isBlocked: boolean }> = {};
  for (const e of ld.dependencies) {
    if (e.boardId !== boardId) continue;
    if (!activeIds.has(e.blockerId) || !activeIds.has(e.blockedId)) continue;
    map[e.blockedId] ??= { blockedBy: 0, blocking: 0, isBlocked: false };
    map[e.blockerId] ??= { blockedBy: 0, blocking: 0, isBlocked: false };
    map[e.blockedId].blockedBy += 1;
    map[e.blockedId].isBlocked = true;
    map[e.blockerId].blocking += 1;
  }
  return map;
}
