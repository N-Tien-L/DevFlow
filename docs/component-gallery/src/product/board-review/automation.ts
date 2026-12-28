import type { State, Work } from "./model.ts";
import { priorities, statuses, types } from "./model.ts";
import { addDaysIso, isIsoDate } from "./planning.ts";

export const triggerTypes = ["TASK_CREATED", "TASK_MOVED_TO_COLUMN", "TASK_MOVED_TO_CATEGORY", "TASK_PRIORITY_CHANGED", "TASK_ASSIGNED", "CHECKLIST_COMPLETED"] as const;
export const actionTypes = ["MOVE_TO_COLUMN", "SET_PRIORITY", "ASSIGN_USER", "ADD_LABEL", "ADD_COMMENT"] as const;
export const cadences = ["DAILY", "WEEKLY", "MONTHLY"] as const;

export type TriggerType = typeof triggerTypes[number];
export type ActionType = typeof actionTypes[number];
export type Cadence = typeof cadences[number];

export const MAX_RULES_PER_BOARD = 50;
export const MAX_EXECUTIONS_PER_BOARD = 50;
export const MAX_CUSTOM_TEMPLATES_PER_BOARD = 30;
export const MAX_RECURRING_PER_BOARD = 30;
export const MAX_CHECKLIST_ITEMS = 20;
export const MAX_CHECKLIST_ITEM_LENGTH = 200;
export const MAX_COMMENT_LENGTH = 1000;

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
  status: "SUCCEEDED" | "FAILED" | "SKIPPED_DEPTH_LIMIT";
  /** Machine code from the engine; null when the action ran normally. */
  reason: string | null;
  executedAt: string;
};

export type TaskTemplate = {
  id: string;
  boardId: string;
  builtInKey: "BUG" | "FEATURE" | null;
  name: string;
  description: string;
  defaultPriority: Work["priority"];
  defaultType: Work["type"];
  defaultPoints: number | null;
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
  type: Work["type"];
  templateId: string | null;
  interval: number;
  /** 1 (Monday) to 7 (Sunday), weekly only. */
  dayOfWeek: number | null;
  /** 1 to 28, monthly only. */
  dayOfMonth: number | null;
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

function checkSchedule(auto: AutomationState, item: RecurringSchedule) {
  checkRecurrence(item);
  if (!types.includes(item.type)) fail("INVALID_TASK_TYPE");
  if (item.templateId && !auto.templates.some(template => template.id === item.templateId && template.boardId === item.boardId)) fail("INVALID_TEMPLATE");
}

function requireBoardAccess(state: State, boardId: string, requireManager: boolean, requireActive = true) {
  const board = state.boards.find(item => item.id === boardId);
  const workspace = state.workspaces.find(item => item.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  if (requireManager && workspace.role !== "OWNER" && workspace.role !== "ADMIN") fail("FORBIDDEN");
  if (requireActive && board.archived) fail("BOARD_ARCHIVED");
  return { board, workspace };
}

export type Recurrence = Pick<RecurringSchedule, "cadence" | "interval" | "dayOfWeek" | "dayOfMonth">;

export function checkRecurrence({ cadence, interval, dayOfWeek, dayOfMonth }: Recurrence) {
  const within = (value: number | null, max: number) => value !== null && Number.isInteger(value) && value >= 1 && value <= max;
  const ok = cadence === "DAILY" ? within(interval, 30) && dayOfWeek === null && dayOfMonth === null
    : cadence === "WEEKLY" ? within(interval, 12) && within(dayOfWeek, 7) && dayOfMonth === null
      : cadence === "MONTHLY" && within(interval, 12) && within(dayOfMonth, 28) && dayOfWeek === null;
  if (!ok) fail("INVALID_RECURRENCE_CONFIG");
}

function shiftMonths(date: string, months: number, day: number): string {
  const [year, month] = date.split("-").map(Number);
  return new Date(Date.UTC(year, month - 1 + months, day)).toISOString().slice(0, 10);
}

export function nextRunAfter(date: string, rule: Recurrence): string {
  if (rule.cadence === "DAILY") return addDaysIso(date, rule.interval);
  if (rule.cadence === "WEEKLY") return addDaysIso(date, 7 * rule.interval);
  return shiftMonths(date, rule.interval, rule.dayOfMonth ?? 1);
}

/** First run when the user leaves the date empty. */
export function firstRun(today: string, rule: Recurrence): string {
  if (rule.cadence === "DAILY") return addDaysIso(today, rule.interval);
  if (rule.cadence === "WEEKLY") {
    const weekday = new Date(today + "T00:00:00Z").getUTCDay() || 7;
    return addDaysIso(today, ((rule.dayOfWeek ?? 1) - weekday + 7) % 7 || 7);
  }
  const sameMonth = shiftMonths(today, 0, rule.dayOfMonth ?? 1);
  return sameMonth > today ? sameMonth : shiftMonths(today, rule.interval, rule.dayOfMonth ?? 1);
}

/** A trigger or action keeps one value; its type decides what the value means. */
function checkTrigger(state: State, boardId: string, type: TriggerType, value: string) {
  const board = state.boards.find(item => item.id === boardId)!;
  if (!triggerTypes.includes(type)) fail("INVALID_TRIGGER_TYPE");
  const ok = type === "TASK_MOVED_TO_COLUMN" ? board.columns.some(column => column.id === value)
    : type === "TASK_MOVED_TO_CATEGORY" ? statuses.some(status => status === value)
      : type === "TASK_PRIORITY_CHANGED" ? priorities.some(priority => priority === value)
        : type === "TASK_ASSIGNED" || !value;
  if (!ok) fail("INVALID_TRIGGER_CONFIG");
}

function checkAction(state: State, boardId: string, type: ActionType, value: string) {
  const board = state.boards.find(item => item.id === boardId)!;
  if (!actionTypes.includes(type)) fail("INVALID_ACTION_TYPE");
  const ok = type === "MOVE_TO_COLUMN" ? board.columns.some(column => column.id === value)
    : type === "SET_PRIORITY" ? priorities.some(priority => priority === value)
      : type === "ADD_COMMENT" ? !!value && [...value].length <= MAX_COMMENT_LENGTH
        : !!value;
  if (!ok) fail("INVALID_ACTION_CONFIG");
}

export function builtInTemplatesForBoard(boardId: string): TaskTemplate[] {
  return [
    {
      id: `builtin-${boardId}-bug`,
      boardId,
      builtInKey: "BUG",
      name: "Bug Report",
      description: "Các bước tái hiện, kết quả mong đợi và thực tế.",
      defaultPriority: "high",
      defaultType: "BUG",
      defaultPoints: null,
      checklist: ["Tái hiện lỗi", "Thêm test hồi quy"],
    },
    {
      id: `builtin-${boardId}-feature`,
      boardId,
      builtInKey: "FEATURE",
      name: "Feature Request",
      description: "Bối cảnh người dùng và tiêu chí nghiệm thu.",
      defaultPriority: "medium",
      defaultType: "FEATURE",
      defaultPoints: null,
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
      type: "TASK",
      templateId: null,
      interval: 1,
      dayOfWeek: 1,
      dayOfMonth: null,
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
        status: "SUCCEEDED",
        reason: null,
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
  checkTrigger(state, boardId, input.triggerType, input.triggerValue.trim());
  checkAction(state, boardId, input.actionType, input.actionValue.trim());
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
  const updated: AutomationRule = {
    ...current,
    ...patch,
    name: patch.name !== undefined ? cleanText(patch.name, 120, "INVALID_NAME") : current.name,
  };
  if (patch.triggerType || patch.triggerValue !== undefined) checkTrigger(state, boardId, updated.triggerType, updated.triggerValue);
  if (patch.actionType || patch.actionValue !== undefined) checkAction(state, boardId, updated.actionType, updated.actionValue);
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
  // A disabled rule is never picked up, so the engine writes no log row.
  if (!rule.enabled) return { auto, duplicate: false };
  const already = rule.actionType === "SET_PRIORITY" && task.priority === rule.actionValue ? "ALREADY_AT_PRIORITY"
    : rule.actionType === "MOVE_TO_COLUMN" && task.columnId === rule.actionValue ? "ALREADY_IN_COLUMN"
      : rule.actionType === "ASSIGN_USER" && task.owner === rule.actionValue ? "ALREADY_ASSIGNED" : null;
  const execution: AutomationExecution = {
    id: `exec-${event.eventId}`,
    boardId,
    ruleId: rule.id,
    ruleName: rule.name,
    eventId: event.eventId,
    taskId: task.id,
    status: "SUCCEEDED",
    reason: already,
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

function cleanChecklist(items: string[]): string[] {
  const checklist = items.map(item => item.normalize("NFC").trim()).filter(Boolean);
  if (checklist.length > MAX_CHECKLIST_ITEMS) fail("TEMPLATE_CHECKLIST_LIMIT_EXCEEDED");
  if (checklist.some(item => [...item].length > MAX_CHECKLIST_ITEM_LENGTH)) fail("TEMPLATE_CHECKLIST_ITEM_INVALID");
  return checklist;
}

function cleanTemplate(auto: AutomationState, template: TaskTemplate): TaskTemplate {
  const name = cleanText(template.name, 120, "INVALID_NAME");
  if (auto.templates.some(item => item.boardId === template.boardId && item.id !== template.id
    && item.name.toLowerCase() === name.toLowerCase())) fail("TASK_TEMPLATE_NAME_TAKEN");
  const description = template.description.normalize("NFC").trim();
  if ([...description].length > 10_000) fail("INVALID_DESCRIPTION");
  if (!priorities.includes(template.defaultPriority)) fail("INVALID_PRIORITY");
  const points = template.defaultPoints;
  if (points !== null && (!Number.isInteger(points) || points < 0 || points > 100)) fail("INVALID_STORY_POINTS");
  return { ...template, name, description, checklist: cleanChecklist(template.checklist) };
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
  if (auto.templates.some(t => t.id === input.id)) fail("DUPLICATE_ID");
  const template = cleanTemplate(auto, { ...input, boardId, builtInKey: null });
  return { ...auto, templates: [...auto.templates, template] };
}

export function updateTemplate(
  state: State,
  auto: AutomationState,
  boardId: string,
  templateId: string,
  patch: Partial<Pick<TaskTemplate, "name" | "description" | "defaultPriority" | "defaultType" | "defaultPoints" | "checklist">>,
): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const current = auto.templates.find(t => t.id === templateId && t.boardId === boardId) ?? fail("NOT_FOUND");
  if (current.builtInKey) fail("BUILT_IN_TEMPLATE_IMMUTABLE");
  const updated = cleanTemplate(auto, { ...current, ...patch });
  return { ...auto, templates: auto.templates.map(t => t.id === templateId ? updated : t) };
}

export function deleteTemplate(state: State, auto: AutomationState, boardId: string, templateId: string): AutomationState {
  requireBoardAccess(state, boardId, true, true);
  const current = auto.templates.find(t => t.id === templateId && t.boardId === boardId) ?? fail("NOT_FOUND");
  if (current.builtInKey) fail("BUILT_IN_TEMPLATE_IMMUTABLE");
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
  const title = customTitle?.trim() || template.name;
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
    tag: "board",
    start: state.date,
    due: null,
    priority: template.defaultPriority,
    type: template.defaultType,
    points: template.defaultPoints,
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
  if (!board.columns.some(c => c.id === input.columnId)) fail("INVALID_COLUMN");
  if (!isIsoDate(input.nextRunDate)) fail("INVALID_DATE");
  if (auto.recurring.some(r => r.id === input.id)) fail("DUPLICATE_ID");
  const item: RecurringSchedule = {
    ...input,
    boardId,
    title: cleanText(input.title, 255, "INVALID_TITLE"),
    lastEventId: null,
  };
  checkSchedule(auto, item);
  return { ...auto, recurring: [item, ...auto.recurring] };
}

export function updateRecurring(
  state: State,
  auto: AutomationState,
  boardId: string,
  recurringId: string,
  patch: Partial<Pick<RecurringSchedule, "title" | "cadence" | "interval" | "dayOfWeek" | "dayOfMonth" | "columnId" | "owner" | "priority" | "type" | "templateId" | "nextRunDate" | "enabled">>,
): AutomationState {
  const { board } = requireBoardAccess(state, boardId, true, true);
  const current = auto.recurring.find(r => r.id === recurringId && r.boardId === boardId) ?? fail("NOT_FOUND");
  if (patch.columnId && !board.columns.some(c => c.id === patch.columnId)) fail("INVALID_COLUMN");
  if (patch.nextRunDate && !isIsoDate(patch.nextRunDate)) fail("INVALID_DATE");
  const updated: RecurringSchedule = {
    ...current,
    ...patch,
    title: patch.title !== undefined ? cleanText(patch.title, 255, "INVALID_TITLE") : current.title,
  };
  checkSchedule(auto, updated);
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
    tag: "board",
    start: state.date,
    due: item.nextRunDate,
    priority: item.priority,
    type: item.type,
    points: null,
    blocked: false,
    archived: false,
  };
  const nextAuto: AutomationState = {
    ...auto,
    recurring: auto.recurring.map(r =>
      r.id === recurringId ? { ...r, nextRunDate: nextRunAfter(r.nextRunDate, r), lastEventId: eventId } : r,
    ),
    processedEvents: [...auto.processedEvents, eventId],
  };
  return { auto: nextAuto, task, duplicate: false };
}
