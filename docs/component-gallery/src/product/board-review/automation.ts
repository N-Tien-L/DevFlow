import type { State, Work } from "./model.ts";
import { priorities } from "./model.ts";
import { addDaysIso, isIsoDate } from "./planning.ts";

export const triggerTypes = ["TASK_CREATED", "TASK_MOVED_TO_COLUMN", "TASK_ASSIGNED", "PRIORITY_CHANGED"] as const;
export const actionTypes = ["SET_PRIORITY", "ASSIGN_OWNER", "MOVE_TO_COLUMN", "ADD_LABEL", "ADD_COMMENT"] as const;
export const cadences = ["DAILY", "WEEKLY", "MONTHLY"] as const;

export type TriggerType = typeof triggerTypes[number];
export type ActionType = typeof actionTypes[number];
export type Cadence = typeof cadences[number];

export const MAX_RULES_PER_BOARD = 50;
export const MAX_EXECUTIONS_PER_BOARD = 50;
export const MAX_CUSTOM_TEMPLATES_PER_BOARD = 30;
export const MAX_RECURRING_PER_BOARD = 30;
export const MAX_CHECKLIST_ITEMS = 20;

export type AutomationRule = {
  id: string;
  boardId: string;
  name: string;
  triggerType: TriggerType;
  triggerValue: string;
  actionType: ActionType;
  actionValue: string;
  enabled: boolean;
};

export type AutomationExecution = {
  id: string;
  boardId: string;
  ruleId: string;
  ruleName: string;
  eventId: string;
  taskId: string;
  status: "SUCCESS" | "SKIPPED" | "FAILED";
  message: string;
  executedAt: string;
};

export type TaskTemplate = {
  id: string;
  boardId: string;
  builtInKey: "BUG" | "FEATURE" | null;
  name: string;
  titlePrefix: string;
  description: string;
  defaultPriority: Work["priority"];
  defaultType: Work["type"];
  defaultTag: string;
  checklist: string[];
};

export type RecurringSchedule = {
  id: string;
  boardId: string;
  title: string;
  cadence: Cadence;
  columnId: string;
  owner: string;
  priority: Work["priority"];
  nextRunDate: string;
  enabled: boolean;
  lastEventId: string | null;
};

export type AutomationState = {
  rules: AutomationRule[];
  executions: AutomationExecution[];
  processedEvents: string[];
  templates: TaskTemplate[];
  recurring: RecurringSchedule[];
};

function fail(code: string): never {
  throw new Error(code);
}

function cleanText(raw: string, max: number, code: string): string {
  const value = raw.normalize("NFC").trim();
  if (!value || [...value].length > max) fail(code);
  return value;
}

function requireBoardAccess(state: State, boardId: string, requireManager: boolean, requireActive = true) {
  const board = state.boards.find(item => item.id === boardId);
  const workspace = state.workspaces.find(item => item.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  if (requireManager && workspace.role !== "OWNER" && workspace.role !== "ADMIN") fail("FORBIDDEN");
  if (requireActive && board.archived) fail("BOARD_ARCHIVED");
  return { board, workspace };
}

export function nextRunAfter(date: string, cadence: Cadence): string {
  if (cadence === "DAILY") return addDaysIso(date, 1);
  if (cadence === "WEEKLY") return addDaysIso(date, 7);
  const parsed = new Date(date + "T00:00:00Z");
  const day = parsed.getUTCDate();
  parsed.setUTCDate(1);
  parsed.setUTCMonth(parsed.getUTCMonth() + 1);
  const lastDay = new Date(Date.UTC(parsed.getUTCFullYear(), parsed.getUTCMonth() + 1, 0)).getUTCDate();
  parsed.setUTCDate(Math.min(day, lastDay));
  return parsed.toISOString().slice(0, 10);
}

export function builtInTemplatesForBoard(boardId: string): TaskTemplate[] {
  return [
    {
      id: `builtin-${boardId}-bug`,
      boardId,
      builtInKey: "BUG",
      name: "Bug Report",
      titlePrefix: "[Bug] ",
      description: "Các bước tái hiện, kết quả mong đợi và thực tế.",
      defaultPriority: "high",
      defaultType: "BUG",
      defaultTag: "bug",
      checklist: ["Tái hiện lỗi", "Thêm test hồi quy"],
    },
    {
      id: `builtin-${boardId}-feature`,
      boardId,
      builtInKey: "FEATURE",
      name: "Feature Request",
      titlePrefix: "[Feature] ",
      description: "Bối cảnh người dùng và tiêu chí nghiệm thu.",
      defaultPriority: "medium",
      defaultType: "FEATURE",
      defaultTag: "feature",
      checklist: ["Chốt contract API", "Cập nhật UI & test"],
    },
  ];
}

export function seedAutomation(state: State): AutomationState {
  const templates = state.boards.flatMap(b => builtInTemplatesForBoard(b.id));
  const rules: AutomationRule[] = state.boards.some(b => b.id === "platform") ? [
    {
      id: "rule-review-priority",
      boardId: "platform",
      name: "Nâng ưu tiên khi vào In review",
      triggerType: "TASK_MOVED_TO_COLUMN",
      triggerValue: "review",
      actionType: "SET_PRIORITY",
      actionValue: "high",
      enabled: true,
    },
  ] : [];
  const recurring: RecurringSchedule[] = state.boards.some(b => b.id === "platform") ? [
    {
      id: "rec-weekly-triage",
      boardId: "platform",
      title: "Rà soát backlog hàng tuần",
      cadence: "WEEKLY",
      columnId: "backlog",
      owner: "TL",
      priority: "medium",
      nextRunDate: state.date,
      enabled: true,
      lastEventId: null,
    },
  ] : [];
  return {
    rules,
    executions: state.boards.some(b => b.id === "platform") ? [
      {
        id: "exec-seed-1",
        boardId: "platform",
        ruleId: "rule-review-priority",
        ruleName: "Nâng ưu tiên khi vào In review",
        eventId: "seed-evt-1",
        taskId: "T-201",
        status: "SUCCESS",
        message: "Mô phỏng: đã đặt priority = high",
        executedAt: state.date,
      },
    ] : [],
    processedEvents: ["seed-evt-1"],
    templates,
    recurring,
  };
}

export function createRule(
  state: State,
  auto: AutomationState,
  boardId: string,
  input: Omit<AutomationRule, "boardId">,
): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  if (auto.rules.filter(r => r.boardId === boardId).length >= MAX_RULES_PER_BOARD) fail("AUTOMATION_RULE_LIMIT_REACHED");
  if (!triggerTypes.includes(input.triggerType)) fail("INVALID_TRIGGER_TYPE");
  if (!actionTypes.includes(input.actionType)) fail("INVALID_ACTION_TYPE");
  if (auto.rules.some(r => r.id === input.id)) fail("DUPLICATE_ID");
  const rule: AutomationRule = {
    ...input,
    boardId,
    name: cleanText(input.name, 120, "INVALID_NAME"),
    triggerValue: input.triggerValue.trim(),
    actionValue: input.actionValue.trim(),
  };
  return { ...auto, rules: [rule, ...auto.rules] };
}

export function updateRule(
  state: State,
  auto: AutomationState,
  boardId: string,
  ruleId: string,
  patch: Partial<Pick<AutomationRule, "name" | "triggerType" | "triggerValue" | "actionType" | "actionValue" | "enabled">>,
): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const current = auto.rules.find(r => r.id === ruleId && r.boardId === boardId) ?? fail("NOT_FOUND");
  if (patch.triggerType && !triggerTypes.includes(patch.triggerType)) fail("INVALID_TRIGGER_TYPE");
  if (patch.actionType && !actionTypes.includes(patch.actionType)) fail("INVALID_ACTION_TYPE");
  const updated: AutomationRule = {
    ...current,
    ...patch,
    name: patch.name !== undefined ? cleanText(patch.name, 120, "INVALID_NAME") : current.name,
  };
  return { ...auto, rules: auto.rules.map(r => r.id === ruleId ? updated : r) };
}

export function deleteRule(state: State, auto: AutomationState, boardId: string, ruleId: string): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  if (!auto.rules.some(r => r.id === ruleId && r.boardId === boardId)) fail("NOT_FOUND");
  return { ...auto, rules: auto.rules.filter(r => r.id !== ruleId) };
}

export function runSimulatedRuleEvent(
  state: State,
  auto: AutomationState,
  boardId: string,
  event: { eventId: string; ruleId: string; taskId: string },
): { auto: AutomationState; duplicate: boolean } {
  requireBoardAccess(state, boardId, false, true);
  if (auto.processedEvents.includes(event.eventId)) return { auto, duplicate: true };
  const rule = auto.rules.find(r => r.id === event.ruleId && r.boardId === boardId) ?? fail("NOT_FOUND");
  const task = state.tasks.find(t => t.id === event.taskId && t.boardId === boardId && !t.archived) ?? fail("TASK_NOT_FOUND");
  const execution: AutomationExecution = {
    id: `exec-${event.eventId}`,
    boardId,
    ruleId: rule.id,
    ruleName: rule.name,
    eventId: event.eventId,
    taskId: task.id,
    status: rule.enabled ? "SUCCESS" : "SKIPPED",
    message: rule.enabled
      ? `Mô phỏng: ${rule.actionType} → ${rule.actionValue || "default"}`
      : "Rule đang tắt",
    executedAt: state.date,
  };
  const boardExecs = [execution, ...auto.executions.filter(e => e.boardId === boardId)].slice(0, MAX_EXECUTIONS_PER_BOARD);
  const otherExecs = auto.executions.filter(e => e.boardId !== boardId);
  return {
    duplicate: false,
    auto: {
      ...auto,
      executions: [...boardExecs, ...otherExecs],
      processedEvents: [...auto.processedEvents, event.eventId],
    },
  };
}

export function createTemplate(
  state: State,
  auto: AutomationState,
  boardId: string,
  input: Omit<TaskTemplate, "boardId" | "builtInKey">,
): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const customCount = auto.templates.filter(t => t.boardId === boardId && !t.builtInKey).length;
  if (customCount >= MAX_CUSTOM_TEMPLATES_PER_BOARD) fail("TASK_TEMPLATE_LIMIT_REACHED");
  if (!priorities.includes(input.defaultPriority)) fail("INVALID_PRIORITY");
  if (auto.templates.some(t => t.id === input.id)) fail("DUPLICATE_ID");
  const checklist = input.checklist.map(item => item.trim()).filter(Boolean);
  if (checklist.length > MAX_CHECKLIST_ITEMS) fail("INVALID_CHECKLIST");
  const template: TaskTemplate = {
    ...input,
    boardId,
    builtInKey: null,
    name: cleanText(input.name, 120, "INVALID_NAME"),
    titlePrefix: input.titlePrefix.normalize("NFC").slice(0, 80),
    description: input.description.normalize("NFC").slice(0, 10_000),
    checklist,
  };
  return { ...auto, templates: [...auto.templates, template] };
}

export function updateTemplate(
  state: State,
  auto: AutomationState,
  boardId: string,
  templateId: string,
  patch: Partial<Pick<TaskTemplate, "name" | "titlePrefix" | "description" | "defaultPriority" | "defaultType" | "defaultTag" | "checklist">>,
): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const current = auto.templates.find(t => t.id === templateId && t.boardId === boardId) ?? fail("NOT_FOUND");
  if (current.builtInKey) fail("BUILTIN_TEMPLATE_READONLY");
  const updated: TaskTemplate = {
    ...current,
    ...patch,
    name: patch.name !== undefined ? cleanText(patch.name, 120, "INVALID_NAME") : current.name,
  };
  return { ...auto, templates: auto.templates.map(t => t.id === templateId ? updated : t) };
}

export function deleteTemplate(state: State, auto: AutomationState, boardId: string, templateId: string): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const current = auto.templates.find(t => t.id === templateId && t.boardId === boardId) ?? fail("NOT_FOUND");
  if (current.builtInKey) fail("BUILTIN_TEMPLATE_READONLY");
  return { ...auto, templates: auto.templates.filter(t => t.id !== templateId) };
}

export function buildTaskFromTemplate(
  state: State,
  auto: AutomationState,
  boardId: string,
  templateId: string,
  columnId: string,
  newTaskId: string,
  customTitle?: string,
): Work {
  const { board } = requireBoardAccess(state, boardId, false, true);
  const template = auto.templates.find(t => t.id === templateId && t.boardId === boardId) ?? fail("NOT_FOUND");
  const col = board.columns.find(c => c.id === columnId) ?? fail("COLUMN_NOT_FOUND");
  const title = (customTitle?.trim() || `${template.titlePrefix}${template.name}`).trim();
  if (!title) fail("INVALID_TITLE");
  const mappedCol = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[col.status] as Work["column"];
  return {
    id: newTaskId,
    boardId,
    columnId: col.id,
    column: mappedCol,
    title,
    en: title,
    owner: "TL",
    tag: template.defaultTag || "board",
    start: state.date,
    due: null,
    priority: template.defaultPriority,
    type: template.defaultType,
    points: null,
    blocked: false,
    archived: false,
  };
}

export function createRecurring(
  state: State,
  auto: AutomationState,
  boardId: string,
  input: Omit<RecurringSchedule, "boardId" | "lastEventId">,
): AutomationState {
  const { board } = requireBoardAccess(state, boardId, true, true);
  if (auto.recurring.filter(r => r.boardId === boardId).length >= MAX_RECURRING_PER_BOARD) fail("RECURRING_TASK_LIMIT_REACHED");
  if (!cadences.includes(input.cadence)) fail("INVALID_CADENCE");
  if (!board.columns.some(c => c.id === input.columnId)) fail("COLUMN_NOT_FOUND");
  if (!isIsoDate(input.nextRunDate)) fail("INVALID_DATE");
  if (auto.recurring.some(r => r.id === input.id)) fail("DUPLICATE_ID");
  const item: RecurringSchedule = {
    ...input,
    boardId,
    title: cleanText(input.title, 255, "INVALID_TITLE"),
    lastEventId: null,
  };
  return { ...auto, recurring: [item, ...auto.recurring] };
}

export function updateRecurring(
  state: State,
  auto: AutomationState,
  boardId: string,
  recurringId: string,
  patch: Partial<Pick<RecurringSchedule, "title" | "cadence" | "columnId" | "owner" | "priority" | "nextRunDate" | "enabled">>,
): AutomationState {
  const { board } = requireBoardAccess(state, boardId, true, true);
  const current = auto.recurring.find(r => r.id === recurringId && r.boardId === boardId) ?? fail("NOT_FOUND");
  if (patch.cadence && !cadences.includes(patch.cadence)) fail("INVALID_CADENCE");
  if (patch.columnId && !board.columns.some(c => c.id === patch.columnId)) fail("COLUMN_NOT_FOUND");
  if (patch.nextRunDate && !isIsoDate(patch.nextRunDate)) fail("INVALID_DATE");
  const updated: RecurringSchedule = {
    ...current,
    ...patch,
    title: patch.title !== undefined ? cleanText(patch.title, 255, "INVALID_TITLE") : current.title,
  };
  return { ...auto, recurring: auto.recurring.map(r => r.id === recurringId ? updated : r) };
}

export function deleteRecurring(state: State, auto: AutomationState, boardId: string, recurringId: string): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  if (!auto.recurring.some(r => r.id === recurringId && r.boardId === boardId)) fail("NOT_FOUND");
  return { ...auto, recurring: auto.recurring.filter(r => r.id !== recurringId) };
}

export function triggerRecurringOnce(
  state: State,
  auto: AutomationState,
  boardId: string,
  recurringId: string,
  eventId: string,
  newTaskId: string,
): { auto: AutomationState; task: Work | null; duplicate: boolean } {
  const { board } = requireBoardAccess(state, boardId, true, true);
  if (auto.processedEvents.includes(eventId)) return { auto, task: null, duplicate: true };
  const item = auto.recurring.find(r => r.id === recurringId && r.boardId === boardId) ?? fail("NOT_FOUND");
  if (!item.enabled) fail("RECURRING_DISABLED");
  const col = board.columns.find(c => c.id === item.columnId) ?? board.columns[0];
  if (!col) fail("COLUMN_NOT_FOUND");
  const mappedCol = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[col.status] as Work["column"];
  const task: Work = {
    id: newTaskId,
    boardId,
    columnId: col.id,
    column: mappedCol,
    title: item.title,
    en: item.title,
    owner: item.owner,
    tag: "recurring",
    start: state.date,
    due: item.nextRunDate,
    priority: item.priority,
    type: "TASK",
    points: null,
    blocked: false,
    archived: false,
  };
  const nextAuto: AutomationState = {
    ...auto,
    recurring: auto.recurring.map(r =>
      r.id === recurringId ? { ...r, nextRunDate: nextRunAfter(r.nextRunDate, r.cadence), lastEventId: eventId } : r,
    ),
    processedEvents: [...auto.processedEvents, eventId],
    executions: [
      {
        id: `exec-${eventId}`,
        boardId,
        ruleId: item.id,
        ruleName: `Recurring: ${item.title}`,
        eventId,
        taskId: task.id,
        status: "SUCCESS" as const,
        message: `Mô phỏng lịch lặp (${item.cadence})`,
        executedAt: state.date,
      },
      ...auto.executions,
    ].slice(0, MAX_EXECUTIONS_PER_BOARD * 3),
  };
  return { auto: nextAuto, task, duplicate: false };
}
