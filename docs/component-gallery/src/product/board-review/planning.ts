import type { State, Work } from "./model.ts";

export type SprintStatus = "PLANNED" | "ACTIVE" | "COMPLETED";

export type Sprint = {
  id: string;
  boardId: string;
  name: string;
  goal: string;
  startDate: string | null;
  endDate: string | null;
  status: SprintStatus;
  taskIds: string[];
  createdAt: string;
  completedAt: string | null;
};

export type PlanningState = {
  version: number;
  sprints: Sprint[];
  backlogOrder: Record<string, string[]>;
};

export const MAX_SPRINTS_PER_BOARD = 500;
export const MAX_SPRINT_NAME_LEN = 120;
export const MAX_SPRINT_GOAL_LEN = 1000;

function fail(code: string): never {
  throw new Error(code);
}

export function isIsoDate(value: string): boolean {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(value)) return false;
  const parsed = new Date(value + "T00:00:00Z");
  return !Number.isNaN(parsed.getTime()) && parsed.toISOString().slice(0, 10) === value;
}

export function addDaysIso(date: string, days: number): string {
  const parsed = new Date(date + "T00:00:00Z");
  parsed.setUTCDate(parsed.getUTCDate() + days);
  return parsed.toISOString().slice(0, 10);
}

export function diffDaysIso(from: string, to: string): number {
  const a = Date.parse(from + "T00:00:00Z");
  const b = Date.parse(to + "T00:00:00Z");
  return Math.round((b - a) / 86_400_000);
}

function cleanText(raw: string, max: number, errorCode: string): string {
  const value = raw.normalize("NFC").trim();
  if (!value || [...value].length > max) fail(errorCode);
  return value;
}

function requireBoardAccess(state: State, boardId: string, requireActive = true) {
  const board = state.boards.find(item => item.id === boardId);
  const workspace = state.workspaces.find(item => item.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  if (requireActive && board.archived) fail("BOARD_ARCHIVED");
  return { board, workspace };
}

function validateDateRange(startDate: string | null, endDate: string | null, required = false) {
  if (required && (!startDate || !endDate)) fail("INVALID_DATE_RANGE");
  if (startDate && !isIsoDate(startDate)) fail("INVALID_DATE_RANGE");
  if (endDate && !isIsoDate(endDate)) fail("INVALID_DATE_RANGE");
  if (startDate && endDate && startDate > endDate) fail("INVALID_DATE_RANGE");
}

function checkVersion(planning: PlanningState, expectedVersion?: number) {
  if (expectedVersion !== undefined && planning.version !== expectedVersion) fail("CONFLICT");
}

export function seedPlanning(state: State): PlanningState {
  const platformTasks = state.tasks.filter(task => task.boardId === "platform" && !task.archived);
  const mobileTasks = state.tasks.filter(task => task.boardId === "mobile" && !task.archived);
  const doneCols = new Set(
    state.boards.find(b => b.id === "platform")?.columns.filter(c => c.status === "DONE").map(c => c.id) ?? ["done"],
  );
  const activeTaskIds = platformTasks.slice(0, Math.min(8, platformTasks.length)).map(t => t.id);
  const completedTaskIds = platformTasks.filter(t => doneCols.has(t.columnId)).slice(0, 2).map(t => t.id);
  const sprints: Sprint[] = [];
  if (state.boards.some(b => b.id === "platform")) {
    sprints.push(
      {
        id: "sprint-13",
        boardId: "platform",
        name: "Sprint 13",
        goal: "Khóa luồng xác thực và đồng bộ bảng cơ bản",
        startDate: "2026-12-01",
        endDate: "2026-12-15",
        status: "COMPLETED",
        taskIds: completedTaskIds,
        createdAt: "2026-11-30",
        completedAt: "2026-12-15",
      },
      {
        id: "sprint-14",
        boardId: "platform",
        name: "Sprint 14",
        goal: "Ổn định STOMP sync, bộ lọc board và lập kế hoạch sprint",
        startDate: "2026-12-16",
        endDate: "2026-12-30",
        status: "ACTIVE",
        taskIds: activeTaskIds.filter(id => !completedTaskIds.includes(id)),
        createdAt: "2026-12-15",
        completedAt: null,
      },
      {
        id: "sprint-15",
        boardId: "platform",
        name: "Sprint 15",
        goal: "Báo cáo hiệu suất, tự động hóa và xuất board",
        startDate: "2026-12-31",
        endDate: "2027-01-14",
        status: "PLANNED",
        taskIds: [],
        createdAt: "2026-12-20",
        completedAt: null,
      },
    );
  }
  const assignedPlatform = new Set(sprints.filter(s => s.boardId === "platform").flatMap(s => s.taskIds));
  return {
    version: 1,
    sprints,
    backlogOrder: {
      platform: platformTasks.filter(t => !assignedPlatform.has(t.id)).map(t => t.id),
      mobile: mobileTasks.map(t => t.id),
      design: [],
    },
  };
}

export function getBoardBacklog(state: State, planning: PlanningState, boardId: string): Work[] {
  requireBoardAccess(state, boardId, false);
  const activeOrPlannedIds = new Set(
    planning.sprints.filter(s => s.boardId === boardId && s.status !== "COMPLETED").flatMap(s => s.taskIds),
  );
  const doneIds = new Set(
    planning.sprints.filter(s => s.boardId === boardId && s.status === "COMPLETED").flatMap(s => s.taskIds),
  );
  const boardTasks = state.tasks.filter(task => task.boardId === boardId && !task.archived);
  const pool = boardTasks.filter(task => !activeOrPlannedIds.has(task.id) && !doneIds.has(task.id));
  const order = planning.backlogOrder[boardId] ?? [];
  const rankMap = new Map(order.map((id, index) => [id, index]));
  return [...pool].sort((a, b) => {
    const ra = rankMap.get(a.id) ?? Number.MAX_SAFE_INTEGER;
    const rb = rankMap.get(b.id) ?? Number.MAX_SAFE_INTEGER;
    if (ra !== rb) return ra - rb;
    return a.id.localeCompare(b.id, undefined, { numeric: true });
  });
}

export function reorderBacklog(
  state: State,
  planning: PlanningState,
  boardId: string,
  taskId: string,
  toIndex: number,
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const current = getBoardBacklog(state, planning, boardId).map(t => t.id);
  const fromIndex = current.indexOf(taskId);
  if (fromIndex < 0) fail("TASK_NOT_IN_BACKLOG");
  if (!Number.isInteger(toIndex) || toIndex < 0 || toIndex >= current.length) fail("INVALID_POSITION");
  const nextOrder = [...current];
  nextOrder.splice(fromIndex, 1);
  nextOrder.splice(toIndex, 0, taskId);
  return {
    ...planning,
    version: planning.version + 1,
    backlogOrder: { ...planning.backlogOrder, [boardId]: nextOrder },
  };
}

export function createSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  input: { id: string; name: string; goal?: string; startDate?: string | null; endDate?: string | null },
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const boardSprints = planning.sprints.filter(s => s.boardId === boardId);
  if (boardSprints.length >= MAX_SPRINTS_PER_BOARD) fail("SPRINT_LIMIT_REACHED");
  const name = cleanText(input.name, MAX_SPRINT_NAME_LEN, "INVALID_NAME");
  const goal = (input.goal ?? "").normalize("NFC").trim();
  if ([...goal].length > MAX_SPRINT_GOAL_LEN) fail("INVALID_GOAL");
  const startDate = input.startDate || null;
  const endDate = input.endDate || null;
  validateDateRange(startDate, endDate, false);
  if (planning.sprints.some(s => s.id === input.id)) fail("DUPLICATE_ID");
  const sprint: Sprint = {
    id: input.id, boardId, name, goal, startDate, endDate,
    status: "PLANNED", taskIds: [], createdAt: state.date, completedAt: null,
  };
  return { ...planning, version: planning.version + 1, sprints: [...planning.sprints, sprint] };
}

export function updateSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  sprintId: string,
  patch: { name?: string; goal?: string; startDate?: string | null; endDate?: string | null },
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const sprint = planning.sprints.find(s => s.id === sprintId && s.boardId === boardId) ?? fail("NOT_FOUND");
  if (sprint.status === "COMPLETED") fail("INVALID_SPRINT_STATE");
  const name = patch.name !== undefined ? cleanText(patch.name, MAX_SPRINT_NAME_LEN, "INVALID_NAME") : sprint.name;
  const goal = patch.goal !== undefined ? patch.goal.normalize("NFC").trim() : sprint.goal;
  if ([...goal].length > MAX_SPRINT_GOAL_LEN) fail("INVALID_GOAL");
  const startDate = patch.startDate !== undefined ? (patch.startDate || null) : sprint.startDate;
  const endDate = patch.endDate !== undefined ? (patch.endDate || null) : sprint.endDate;
  validateDateRange(startDate, endDate, sprint.status === "ACTIVE");
  return {
    ...planning,
    version: planning.version + 1,
    sprints: planning.sprints.map(s => s.id === sprintId ? { ...s, name, goal, startDate, endDate } : s),
  };
}

export function assignTasksToSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  sprintId: string,
  taskIds: string[],
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  if (!taskIds.length) fail("INVALID_TASK_IDS");
  const target = planning.sprints.find(s => s.id === sprintId && s.boardId === boardId) ?? fail("NOT_FOUND");
  if (target.status === "COMPLETED") fail("INVALID_SPRINT_STATE");
  const uniqueIds = [...new Set(taskIds)];
  for (const id of uniqueIds) {
    const task = state.tasks.find(t => t.id === id && t.boardId === boardId && !t.archived);
    if (!task) fail("TASK_NOT_FOUND");
    const completedSource = planning.sprints.find(s => s.boardId === boardId && s.status === "COMPLETED" && s.taskIds.includes(id));
    if (completedSource) fail("INVALID_SPRINT_STATE");
  }
  const sprints = planning.sprints.map(s => {
    if (s.boardId !== boardId) return s;
    if (s.id === sprintId) return { ...s, taskIds: [...new Set([...s.taskIds, ...uniqueIds])] };
    if (s.status !== "COMPLETED") return { ...s, taskIds: s.taskIds.filter(id => !uniqueIds.includes(id)) };
    return s;
  });
  const backlogOrder = {
    ...planning.backlogOrder,
    [boardId]: (planning.backlogOrder[boardId] ?? []).filter(id => !uniqueIds.includes(id)),
  };
  return { ...planning, version: planning.version + 1, sprints, backlogOrder };
}

export function removeTaskFromSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  sprintId: string,
  taskId: string,
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const target = planning.sprints.find(s => s.id === sprintId && s.boardId === boardId) ?? fail("NOT_FOUND");
  if (target.status === "COMPLETED") fail("INVALID_SPRINT_STATE");
  if (!target.taskIds.includes(taskId)) return planning;
  const sprints = planning.sprints.map(s =>
    s.id === sprintId ? { ...s, taskIds: s.taskIds.filter(id => id !== taskId) } : s,
  );
  const currentBacklog = planning.backlogOrder[boardId] ?? [];
  const backlogOrder = {
    ...planning.backlogOrder,
    [boardId]: currentBacklog.includes(taskId) ? currentBacklog : [taskId, ...currentBacklog],
  };
  return { ...planning, version: planning.version + 1, sprints, backlogOrder };
}

export function startSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  sprintId: string,
  input?: { startDate?: string | null; endDate?: string | null },
  expectedVersion?: number,
): PlanningState {
  requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const target = planning.sprints.find(s => s.id === sprintId && s.boardId === boardId) ?? fail("NOT_FOUND");
  if (target.status !== "PLANNED") fail("INVALID_SPRINT_STATE");
  if (planning.sprints.some(s => s.boardId === boardId && s.status === "ACTIVE")) fail("ACTIVE_SPRINT_EXISTS");
  const startDate = input?.startDate ?? target.startDate ?? state.date;
  const endDate = input?.endDate ?? target.endDate ?? addDaysIso(startDate, 14);
  validateDateRange(startDate, endDate, true);
  return {
    ...planning,
    version: planning.version + 1,
    sprints: planning.sprints.map(s =>
      s.id === sprintId ? { ...s, status: "ACTIVE", startDate, endDate } : s,
    ),
  };
}

export function completeSprint(
  state: State,
  planning: PlanningState,
  boardId: string,
  sprintId: string,
  destination: "BACKLOG" | string,
  expectedVersion?: number,
): { planning: PlanningState; completedCount: number; movedCount: number } {
  const { board } = requireBoardAccess(state, boardId, true);
  checkVersion(planning, expectedVersion);
  const target = planning.sprints.find(s => s.id === sprintId && s.boardId === boardId) ?? fail("NOT_FOUND");
  if (target.status !== "ACTIVE") fail("INVALID_SPRINT_STATE");
  if (destination !== "BACKLOG") {
    const destSprint = planning.sprints.find(s => s.id === destination && s.boardId === boardId);
    if (!destSprint || destSprint.status !== "PLANNED") fail("INVALID_DESTINATION_SPRINT");
  }
  const doneCols = new Set(board.columns.filter(c => c.status === "DONE").map(c => c.id));
  const completedTaskIds: string[] = [];
  const unfinishedTaskIds: string[] = [];
  for (const id of target.taskIds) {
    const task = state.tasks.find(t => t.id === id && t.boardId === boardId);
    if (!task || task.archived) continue;
    if (doneCols.has(task.columnId)) completedTaskIds.push(id);
    else unfinishedTaskIds.push(id);
  }
  const sprints = planning.sprints.map(s => {
    if (s.id === sprintId) {
      return { ...s, status: "COMPLETED" as const, taskIds: completedTaskIds, completedAt: state.date };
    }
    if (destination !== "BACKLOG" && s.id === destination) {
      return { ...s, taskIds: [...new Set([...s.taskIds, ...unfinishedTaskIds])] };
    }
    return s;
  });
  const currentBacklog = planning.backlogOrder[boardId] ?? [];
  const nextBacklog = destination === "BACKLOG"
    ? [...new Set([...unfinishedTaskIds, ...currentBacklog])]
    : currentBacklog.filter(id => !unfinishedTaskIds.includes(id));
  return {
    planning: {
      ...planning,
      version: planning.version + 1,
      sprints,
      backlogOrder: { ...planning.backlogOrder, [boardId]: nextBacklog },
    },
    completedCount: completedTaskIds.length,
    movedCount: unfinishedTaskIds.length,
  };
}

export function validateScheduleUpdate(
  state: State,
  boardId: string,
  taskId: string,
  start: string,
  due: string | null,
): { start: string; due: string | null } {
  requireBoardAccess(state, boardId, true);
  if (!state.tasks.some(t => t.id === taskId && t.boardId === boardId && !t.archived)) fail("TASK_NOT_FOUND");
  if (!isIsoDate(start)) fail("INVALID_START_DATE");
  if (due !== null && due !== "") {
    if (!isIsoDate(due)) fail("INVALID_DUE_DATE");
    if (due < start) fail("INVALID_DATE_RANGE");
    return { start, due };
  }
  return { start, due: null };
}
