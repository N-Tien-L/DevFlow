import type { Task } from "../../fixtures";
import type { WorkspaceFixture } from "../identity/contract";
import { roleOf } from "../workspace/model.ts";
import { mobileTask } from "../workspace/search.ts";

export const statuses = ["TODO", "IN_PROGRESS", "IN_REVIEW", "DONE"] as const;
export const priorities = ["low", "medium", "high", "urgent"] as const;
export const types = ["TASK", "BUG", "FEATURE", "CHORE"] as const;
export const bulkLimit = 50;
type Status = typeof statuses[number];
type Priority = typeof priorities[number];
type IssueType = typeof types[number];
type Column = { id: string; name: string; status: Status; wip: number | null };
export type Work = Omit<Task, "priority"> & {
  boardId: string; columnId: string; priority: Priority; type: IssueType;
  points: number | null; blocked: boolean; archived: boolean;
  /** Multiple assignees matching production contract (owner = assigneeIds[0] ?? ""). */
  assigneeIds?: string[];
};
export type Criteria = {
  text?: string; owner?: string; priority?: Priority; label?: string; labelIds?: readonly string[];
  due?: "OVERDUE" | "TODAY" | "THIS_WEEK"; type?: IssueType; blocked?: boolean;
};
type Preset = { id: string; name: string; scope: "BOARD" | "PERSONAL"; criteria: Criteria };
type Board = { id: string; workspaceId: string; name: string; description: string; archived: boolean; columns: Column[]; presets: Preset[] };
type BatchResult = { id: string; ok: boolean; warning?: string; error?: string };
type Activity = { boardId: string; action: string; taskId?: string; date: string };
export type State = ReturnType<typeof fixture>;
export type Command = { kind: "move"; columnId: string } | { kind: "assign"; owner: string }
  | { kind: "priority"; value: Priority } | { kind: "archive"; archived: boolean };
export type Action =
  | { kind: "edit"; name: string; description: string }
  | { kind: "archive"; archived: boolean }
  | { kind: "delete"; name: string }
  | ({ kind: "column" } & Column)
  | { kind: "reorder"; id: string; position: number }
  | { kind: "removeColumn"; id: string }
  | ({ kind: "preset" } & Preset)
  | { kind: "removePreset"; id: string }
  | { kind: "bulk"; token: string; ids: string[]; command: Command; unavailableId?: string }
  | { kind: "realtime"; id: string; due: string };

const startingColumns: Column[] = [
  { id: "backlog", name: "Backlog", status: "TODO", wip: null },
  { id: "progress", name: "In progress", status: "IN_PROGRESS", wip: null },
  { id: "review", name: "In review", status: "IN_REVIEW", wip: null },
  { id: "done", name: "Done", status: "DONE", wip: null },
];

export function fixture(workspaces: WorkspaceFixture[], tasks: Task[], date: string) {
  const boards: Board[] = workspaces.flatMap(space => space.boards.map(board => ({
    id: board.id, name: board.name, description: board.description ?? "", workspaceId: space.id,
    archived: false, columns: startingColumns.map(column => ({ ...column })), presets: [],
  })));
  const main = boards.find(board => board.id === "platform");
  const mobile = boards.find(board => board.id === "mobile");
  const enrich = (task: Task, boardId: string, index: number): Work => ({
    ...task, boardId, columnId: task.column, archived: false,
    type: types[index % types.length], blocked: index % 7 === 3, points: 1 + index % 5,
  });
  const mobileTasks = mobile ? [
    mobileTask,
    ...Array.from({ length: 21 }, (_, index): Task => ({
      ...mobileTask, id: "T-" + (302 + index),
      title: "Kiểm tra thiết bị mẫu " + (index + 1), en: "Check sample device " + (index + 1),
      due: dateOffset(date, index - 10), priority: "low",
    })),
  ] : [];
  const activity: Activity[] = main ? [1, 2, 3, 4, 12, 28].map((days, index) => ({
    boardId: main.id, action: "created", taskId: tasks[index]?.id, date: dateOffset(date, -days),
  })) : [];
  return {
    date, boards,
    workspaces: workspaces.map((space): { id: string; name: string; role: ReturnType<typeof roleOf>; defaultBoardId: string | null } => ({
      id: space.id, name: space.name, role: roleOf(space),
      defaultBoardId: space.access?.defaultBoardId ?? space.boards[0]?.id ?? null,
    })),
    tasks: [...(main ? tasks.map((task, index) => enrich(task, main.id, index)) : []),
      ...(mobile ? mobileTasks.map((task, index) => enrich(task, mobile.id, index)) : [])],
    receipts: {} as Record<string, { boardId: string; results: BatchResult[] }>,
    activity,
  };
}

function fail(code: string): never {
  throw new Error(code);
}

function access(state: State, boardId: string) {
  const board = state.boards.find(item => item.id === boardId);
  const workspace = state.workspaces.find(item => item.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  return { board, workspace };
}

function active(board: Board) {
  if (board.archived) fail("BOARD_ARCHIVED");
}

function cleanName(name: string, max: number) {
  const value = name.normalize("NFC").trim();
  if (!value || [...value].length > max) fail("INVALID_NAME");
  return value;
}

const members = ["", "TL", "XL", "AL"];
export function preview(state: State, boardId: string, ids: string[], command: Command) {
  const { board } = access(state, boardId);
  active(board);
  if (ids.length > bulkLimit) fail("BULK_LIMIT_EXCEEDED");
  if (!ids.length) fail("INVALID_TASK_IDS");
  if (command.kind === "move" && !board.columns.some(column => column.id === command.columnId)) fail("NOT_FOUND");
  if (command.kind === "assign" && !members.includes(command.owner)) fail("INVALID_ASSIGNEE");
  if (command.kind === "priority" && !priorities.includes(command.value)) fail("INVALID_PRIORITY");
  return { boardId, boardName: board.name, ids: [...new Set(ids)], command };
}

export function mutate(state: State, boardId: string, action: Action): State {
  const { board, workspace } = access(state, boardId);
  if (action.kind !== "archive" && action.kind !== "delete") active(board);
  if (action.kind === "bulk" && Object.hasOwn(state.receipts, action.token)) {
    if (state.receipts[action.token].boardId !== boardId) fail("INVALID_TOKEN");
    return state;
  }

  const next = structuredClone(state);
  const target = next.boards.find(item => item.id === boardId)!;
  const tasks = next.tasks.filter(task => task.boardId === boardId);
  const record = (kind: string, taskId?: string) => next.activity.unshift({ boardId, action: kind, taskId, date: state.date });
  const column = (id: string) => target.columns.find(item => item.id === id) ?? fail("NOT_FOUND");

  switch (action.kind) {
    case "edit":
      target.name = cleanName(action.name, 255);
      if ([...action.description].length > 10_000) fail("INVALID_DESCRIPTION");
      target.description = action.description.trim();
      break;
    case "archive":
      target.archived = action.archived;
      break;
    case "delete":
      if (action.name !== target.name) fail("NAME_MISMATCH");
      next.boards = next.boards.filter(item => item.id !== boardId);
      next.tasks = next.tasks.filter(task => task.boardId !== boardId);
      next.activity = next.activity.filter(event => event.boardId !== boardId);
      for (const [token, receipt] of Object.entries(next.receipts)) {
        if (receipt.boardId === boardId) delete next.receipts[token];
      }
      break;
    case "column": {
      if (!statuses.includes(action.status)) fail("STATUS_CATEGORY_REQUIRED");
      if (action.wip !== null && (!Number.isInteger(action.wip) || action.wip < 1 || action.wip > 500)) fail("INVALID_WIP_LIMIT");
      const entry = { id: action.id, name: cleanName(action.name, 100), status: action.status, wip: action.wip };
      const index = target.columns.findIndex(item => item.id === action.id);
      if (index < 0) {
        if (target.columns.length >= 100) fail("COLUMN_LIMIT_REACHED");
        target.columns.push(entry);
      } else {
        if (target.columns[index].status !== action.status && tasks.some(task => task.columnId === action.id)) fail("COLUMN_NOT_EMPTY");
        target.columns[index] = entry;
      }
      break;
    }
    case "removeColumn":
      column(action.id);
      if (tasks.some(task => task.columnId === action.id)) fail("COLUMN_NOT_EMPTY");
      target.columns = target.columns.filter(item => item.id !== action.id);
      break;
    case "reorder": {
      const moving = column(action.id);
      if (!Number.isInteger(action.position) || action.position < 0 || action.position >= target.columns.length) fail("INVALID_POSITION");
      target.columns = target.columns.filter(item => item.id !== action.id);
      target.columns.splice(action.position, 0, moving);
      break;
    }
    case "preset": {
      if (action.scope === "BOARD" && workspace.role === "MEMBER") fail("FORBIDDEN");
      const name = cleanName(action.name, 80);
      const sameScope = target.presets.filter(preset => preset.scope === action.scope);
      if (sameScope.length >= 25) fail("FILTER_PRESET_LIMIT_REACHED");
      if (sameScope.some(preset => preset.name.toLowerCase() === name.toLowerCase()) ||
          target.presets.some(preset => preset.id === action.id)) fail("FILTER_PRESET_NAME_CONFLICT");
      if ([...(action.criteria.text ?? "")].length > 200) fail("INVALID_FILTER_CRITERIA");
      const labelIds = [...new Set(action.criteria.labelIds ?? (action.criteria.label ? [action.criteria.label] : []))];
      if (labelIds.length > 20) fail("INVALID_FILTER_CRITERIA");
      target.presets.push({ id: action.id, name, scope: action.scope, criteria: { ...action.criteria, labelIds } });
      break;
    }
    case "removePreset": {
      const preset = target.presets.find(item => item.id === action.id) ?? fail("NOT_FOUND");
      if (preset.scope === "BOARD" && workspace.role === "MEMBER") fail("FORBIDDEN");
      target.presets = target.presets.filter(item => item.id !== action.id);
      break;
    }
    case "realtime": {
      const task = tasks.find(item => item.id === action.id) ?? fail("NOT_FOUND");
      task.due = action.due;
      record("realtime", task.id);
      return next;
    }
    case "bulk": {
      const { ids, command } = preview(state, boardId, action.ids, action.command);
      const results = ids.map((id): BatchResult => {
        const task = tasks.find(item => item.id === id);
        if (!task) return { id, ok: false, error: "TASK_NOT_FOUND" };
        if (id === action.unavailableId) return { id, ok: false, error: "TEMPORARILY_UNAVAILABLE" };
        if (task.archived && command.kind !== "archive") return { id, ok: false, error: "TASK_ARCHIVED" };
        let warning: string | undefined;
        switch (command.kind) {
          case "move": {
            const destination = column(command.columnId);
            if (task.columnId === destination.id) return { id, ok: true };
            const count = tasks.filter(item => !item.archived && item.columnId === destination.id).length;
            if (destination.wip !== null && count >= destination.wip) warning = "WIP_EXCEEDED";
            task.columnId = destination.id;
            task.column = startingColumns[statuses.indexOf(destination.status)].id as Task["column"];
            break;
          }
          case "assign":
            task.owner = command.owner;
            task.assigneeIds = command.owner && command.owner !== "unassigned" ? [command.owner] : [];
            break;
          case "priority":
            task.priority = command.value;
            break;
          case "archive":
            task.archived = command.archived;
            break;
        }
        record(command.kind, id);
        return { id, ok: true, warning };
      });
      next.receipts[action.token] = { boardId, results };
      return next;
    }
  }
  if (action.kind === "delete" || action.kind === "archive") {
    const space = next.workspaces.find(item => item.id === workspace.id)!;
    if (space.defaultBoardId === boardId && (action.kind === "delete" || action.archived)) {
      space.defaultBoardId = next.boards.find(item => item.workspaceId === space.id && !item.archived)?.id ?? null;
    }
  }
  if (action.kind !== "delete") record(action.kind);
  return next;
}

export type Sort = "key" | "title" | "column" | "priority" | "owner" | "type" | "points" | "due" | "status";
export type Query = {
  boardId?: string; workspaceId?: string; mine?: boolean; criteria?: Criteria; status?: Status;
  dueFrom?: string; dueTo?: string; sort?: Sort; descending?: boolean; page?: number; size?: number;
};

function dateOffset(date: string, days: number) {
  const offset = new Date(date + "T00:00:00Z");
  offset.setUTCDate(offset.getUTCDate() + days);
  return offset.toISOString().slice(0, 10);
}

function filter(task: Work, criteria: Criteria, date: string, status?: Status) {
  const { text, owner, priority, label, labelIds, due, type, blocked } = criteria;
  const haystack = `${task.id} ${task.title} ${task.en}`.toLowerCase();
  if (text && !haystack.includes(text.trim().toLowerCase())) return false;
  const assignees = task.assigneeIds ?? (task.owner ? [task.owner] : []);
  if (owner) {
    if (owner === "unassigned" ? assignees.length > 0 : !assignees.includes(owner)) return false;
  }
  if (priority && task.priority !== priority || type && task.type !== type) return false;
  const selectedLabels = labelIds ?? (label ? [label] : []);
  if (selectedLabels.length && !selectedLabels.includes(task.tag)) return false;
  if (blocked && !task.blocked) return false;
  if (!due) return true;
  if (!task.due) return false;
  if (due === "OVERDUE") return status !== "DONE" && task.due < date;
  if (due === "TODAY") return task.due === date;
  const day = new Date(date + "T00:00:00Z").getUTCDay();
  const monday = dateOffset(date, -((day + 6) % 7));
  return task.due >= monday && task.due <= dateOffset(monday, 6);
}

export function list(state: State, query: Query) {
  const { boardId, workspaceId, mine, status, dueFrom, dueTo, sort = "column", descending, page = 0, size = 20 } = query;
  if (!Number.isInteger(page) || !Number.isInteger(size) || page < 0 || size < 1 || size > 50 || page * size > 10_000) fail("INVALID_PAGE");
  if (boardId) access(state, boardId);
  if (workspaceId && !state.workspaces.some(space => space.id === workspaceId && space.role)) fail("NOT_FOUND");
  for (const date of [dueFrom, dueTo]) {
    if (date && (!/^\d{4}-\d{2}-\d{2}$/.test(date) || Number.isNaN(Date.parse(date)) || dateOffset(date, 0) !== date)) fail("INVALID_DATE_RANGE");
  }
  if (dueFrom && dueTo && dueFrom > dueTo) fail("INVALID_DATE_RANGE");
  const spaces = new Set(state.workspaces.filter(space => space.role && (!workspaceId || space.id === workspaceId)).map(space => space.id));
  const boards = new Map(state.boards.filter(board => spaces.has(board.workspaceId) &&
    (!boardId || board.id === boardId) && (!mine || !board.archived)).map(board => [board.id, board]));
  const columnOf = (task: Work) => boards.get(task.boardId)?.columns.find(column => column.id === task.columnId);
  const rows = state.tasks.filter(task => boards.has(task.boardId) && !task.archived &&
    (!mine || (task.assigneeIds ?? (task.owner ? [task.owner] : [])).includes("TL")) &&
    (!status || columnOf(task)?.status === status) && (!dueFrom || (task.due && task.due >= dueFrom)) &&
    (!dueTo || (task.due && task.due <= dueTo)) && filter(task, query.criteria ?? {}, state.date, columnOf(task)?.status));
  function value(task: Work) {
    switch (sort) {
      case "key": return Number(task.id.slice(2));
      case "title": return task.en;
      case "priority": return priorities.indexOf(task.priority);
      case "column": return boards.get(task.boardId)?.columns.findIndex(column => column.id === task.columnId) ?? -1;
      case "status": return statuses.indexOf(columnOf(task)?.status ?? "TODO");
      default: return task[sort] || null;
    }
  }
  rows.sort((a, b) => {
    const x = value(a), y = value(b);
    if (x === y) return sort === "column" ? 0 : a.id.localeCompare(b.id, undefined, { numeric: true });
    if (x === null) return 1;
    if (y === null) return -1;
    const direction = descending ? -1 : 1;
    return direction * (typeof x === "number" && typeof y === "number" ? x - y : String(x).localeCompare(String(y)));
  });
  return { total: rows.length, rows: rows.slice(page * size, (page + 1) * size) };
}

export function insights(state: State, boardId: string, days: number, page: number, size: number) {
  const { board } = access(state, boardId);
  if (!Number.isInteger(days) || days < 7 || days > 90) fail("INVALID_WINDOW");
  if (!Number.isInteger(page) || !Number.isInteger(size) || page < 0 || page > 10_000 || size < 1 || size > 50) fail("INVALID_PAGE");
  if (boardId === "design") return { available: false } as const;
  const from = dateOffset(state.date, 1 - days);
  const activity = state.activity.filter(event => event.boardId === boardId && event.date >= from && event.date <= state.date);
  const activeTasks = state.tasks.filter(task => task.boardId === boardId && !task.archived);
  const ids = activeTasks.map(task => task.id);
  const groups = statuses.map(status => {
    const columns = new Set(board.columns.filter(column => column.status === status).map(column => column.id));
    return { status, ids: activeTasks.filter(task => columns.has(task.columnId)).map(task => task.id) };
  });
  return { available: true, ids, groups, total: ids.length, from, asOf: state.date,
    activity: activity.slice(page * size, (page + 1) * size), totalActivity: activity.length } as const;
}
