import type { State } from "./model.ts";
import { isIsoDate } from "./planning.ts";

export const customFieldTypes = ["TEXT", "NUMBER", "SELECT", "DATE"] as const;
export type CustomFieldType = typeof customFieldTypes[number];

export const MAX_FIELDS_PER_BOARD = 20;
export const MAX_FIELD_NAME_LEN = 80;
export const MAX_SELECT_OPTIONS = 30;
export const MAX_OPTION_LEN = 100;
export const MAX_TEXT_VALUE_LEN = 500;
export const MAX_NUMBER_SCALE = 4;
export const MAX_NUMBER_VALUE = 999_999_999_999.9999;

export type CustomFieldDef = {
  id: string;
  boardId: string;
  name: string;
  fieldType: CustomFieldType;
  options: string[];
  required: boolean;
};

export type CustomFieldValue = string | number | null;

export type CustomFieldsState = {
  definitions: CustomFieldDef[];
  values: Record<string, Record<string, CustomFieldValue>>;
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

function cleanOptions(options: string[]): string[] {
  const seen = new Set<string>();
  const cleaned: string[] = [];
  for (const raw of options) {
    const opt = raw.normalize("NFC").trim();
    if (!opt) continue;
    if ([...opt].length > MAX_OPTION_LEN) fail("INVALID_SELECT_OPTIONS");
    const key = opt.toLowerCase();
    if (seen.has(key)) continue;
    seen.add(key);
    cleaned.push(opt);
  }
  if (!cleaned.length || cleaned.length > MAX_SELECT_OPTIONS) fail("INVALID_SELECT_OPTIONS");
  return cleaned;
}

export function seedCustomFields(state: State): CustomFieldsState {
  if (!state.boards.some(b => b.id === "platform")) return { definitions: [], values: {} };
  const definitions: CustomFieldDef[] = [
    { id: "cf-component", boardId: "platform", name: "Module", fieldType: "SELECT", options: ["board", "auth", "ai", "gitci", "notification"], required: false },
    { id: "cf-estimate-hours", boardId: "platform", name: "Estimate (h)", fieldType: "NUMBER", options: [], required: false },
    { id: "cf-target-date", boardId: "platform", name: "QA target", fieldType: "DATE", options: [], required: false },
    { id: "cf-notes", boardId: "platform", name: "Release note", fieldType: "TEXT", options: [], required: false },
  ];
  return {
    definitions,
    values: {
      "T-201": { "cf-component": "board", "cf-estimate-hours": 4, "cf-target-date": "2026-12-23", "cf-notes": "Cần kiểm tra lại sau reconnect" },
    },
  };
}

export function createCustomField(
  state: State,
  cf: CustomFieldsState,
  boardId: string,
  input: { id: string; name: string; fieldType: CustomFieldType; options?: string[]; required?: boolean },
): CustomFieldsState {
  requireBoardAccess(state, boardId, true, true);
  if (!customFieldTypes.includes(input.fieldType)) fail("INVALID_CUSTOM_FIELD_TYPE");
  const existing = cf.definitions.filter(d => d.boardId === boardId);
  if (existing.length >= MAX_FIELDS_PER_BOARD) fail("CUSTOM_FIELD_LIMIT_REACHED");
  const name = cleanText(input.name, MAX_FIELD_NAME_LEN, "INVALID_NAME");
  if (existing.some(d => d.name.toLowerCase() === name.toLowerCase())) fail("CUSTOM_FIELD_NAME_CONFLICT");
  if (cf.definitions.some(d => d.id === input.id)) fail("DUPLICATE_ID");
  const options = input.fieldType === "SELECT" ? cleanOptions(input.options ?? []) : [];
  return {
    ...cf,
    definitions: [...cf.definitions, { id: input.id, boardId, name, fieldType: input.fieldType, options, required: !!input.required }],
  };
}

export function updateCustomField(
  state: State,
  cf: CustomFieldsState,
  boardId: string,
  fieldId: string,
  patch: { name?: string; options?: string[]; required?: boolean },
): CustomFieldsState {
  requireBoardAccess(state, boardId, true, true);
  const current = cf.definitions.find(d => d.id === fieldId && d.boardId === boardId) ?? fail("CUSTOM_FIELD_NOT_FOUND");
  const name = patch.name !== undefined ? cleanText(patch.name, MAX_FIELD_NAME_LEN, "INVALID_NAME") : current.name;
  if (cf.definitions.some(d => d.boardId === boardId && d.id !== fieldId && d.name.toLowerCase() === name.toLowerCase())) {
    fail("CUSTOM_FIELD_NAME_CONFLICT");
  }
  const options = current.fieldType === "SELECT" && patch.options !== undefined
    ? cleanOptions(patch.options)
    : current.options;
  const required = patch.required !== undefined ? patch.required : current.required;
  return {
    ...cf,
    definitions: cf.definitions.map(d => d.id === fieldId ? { ...d, name, options, required } : d),
  };
}

export function deleteCustomField(
  state: State,
  cf: CustomFieldsState,
  boardId: string,
  fieldId: string,
): CustomFieldsState {
  requireBoardAccess(state, boardId, true, true);
  if (!cf.definitions.some(d => d.id === fieldId && d.boardId === boardId)) fail("CUSTOM_FIELD_NOT_FOUND");
  const nextValues: CustomFieldsState["values"] = {};
  for (const [taskId, map] of Object.entries(cf.values)) {
    const copy = { ...map };
    delete copy[fieldId];
    if (Object.keys(copy).length) nextValues[taskId] = copy;
  }
  return {
    definitions: cf.definitions.filter(d => d.id !== fieldId),
    values: nextValues,
  };
}

export function validateFieldValue(def: CustomFieldDef, raw: unknown): CustomFieldValue {
  if (raw === null || raw === undefined || raw === "") {
    if (def.required) fail("CUSTOM_FIELD_REQUIRED");
    return null;
  }
  switch (def.fieldType) {
    case "TEXT": {
      if (typeof raw !== "string") fail("INVALID_FIELD_VALUE");
      const text = raw.normalize("NFC").trim();
      if (!text) {
        if (def.required) fail("CUSTOM_FIELD_REQUIRED");
        return null;
      }
      if ([...text].length > MAX_TEXT_VALUE_LEN) fail("INVALID_FIELD_VALUE");
      return text;
    }
    case "NUMBER": {
      if (typeof raw === "boolean") fail("INVALID_FIELD_VALUE");
      const str = typeof raw === "number" ? String(raw) : typeof raw === "string" ? raw.trim() : "";
      if (!str || !/^-?\d+(\.\d+)?$/.test(str)) fail("INVALID_FIELD_VALUE");
      const decimals = str.split(".")[1]?.length ?? 0;
      if (decimals > MAX_NUMBER_SCALE) fail("INVALID_FIELD_VALUE");
      const num = Number(str);
      if (!Number.isFinite(num) || num < -MAX_NUMBER_VALUE || num > MAX_NUMBER_VALUE) fail("INVALID_FIELD_VALUE");
      return num === 0 ? 0 : num;
    }
    case "SELECT": {
      if (typeof raw !== "string") fail("INVALID_FIELD_VALUE");
      const option = raw.normalize("NFC").trim();
      if (!def.options.includes(option)) fail("INVALID_SELECT_OPTION");
      return option;
    }
    case "DATE": {
      if (typeof raw !== "string" || !isIsoDate(raw.trim())) fail("INVALID_FIELD_VALUE");
      return raw.trim();
    }
  }
}

export function setTaskCustomFields(
  state: State,
  cf: CustomFieldsState,
  boardId: string,
  taskId: string,
  updates: Record<string, unknown>,
): CustomFieldsState {
  // Members, Admins, and Owners may edit values on active boards.
  requireBoardAccess(state, boardId, false, true);
  const task = state.tasks.find(t => t.id === taskId && t.boardId === boardId && !t.archived);
  if (!task) fail("TASK_NOT_FOUND");
  const currentMap = { ...(cf.values[taskId] ?? {}) };
  const boardDefs = new Map(cf.definitions.filter(d => d.boardId === boardId).map(d => [d.id, d]));
  // Validate everything first so an error never partially overwrites valid values.
  const validated: Record<string, CustomFieldValue> = {};
  for (const [fieldId, raw] of Object.entries(updates)) {
    const def = boardDefs.get(fieldId);
    if (!def) fail("CUSTOM_FIELD_NOT_FOUND");
    validated[fieldId] = validateFieldValue(def, raw);
  }
  for (const [fieldId, value] of Object.entries(validated)) {
    if (value === null) delete currentMap[fieldId];
    else currentMap[fieldId] = value;
  }
  return {
    ...cf,
    values: { ...cf.values, [taskId]: currentMap },
  };
}
