import { isTaskPriority, type TaskPriority } from './board';

export const SUGGESTED_FIX_CONFIDENCES = ['LOW', 'MEDIUM', 'HIGH'] as const;
export type SuggestedFixConfidence = (typeof SUGGESTED_FIX_CONFIDENCES)[number];

/**
 * Mirrors the backend `SuggestedFix` record (T-060). Every string field is untrusted model output: render and copy it
 * strictly as plain text, never as HTML and never as an executable diff.
 */
export interface SuggestedFix {
  workspaceId: string;
  taskId: string;
  pipelineId: string;
  providerRunId: string | null;
  runAttempt: number | null;
  summary: string;
  steps: string[];
  diff: string | null;
  confidence: SuggestedFixConfidence;
  caveats: string[];
}

export const SUGGESTED_FIX_MAX_STEPS = 8;
export const BOARD_DRAFT_COLUMN_CATEGORIES = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'] as const;
export type BoardDraftColumnCategory = (typeof BOARD_DRAFT_COLUMN_CATEGORIES)[number];

export const BOARD_DRAFT_MAX_DESCRIPTION_LENGTH = 4_000;
export const BOARD_DRAFT_MAX_SOURCE_SUMMARY_LENGTH = 300;
export const BOARD_DRAFT_MAX_BOARD_NAME_LENGTH = 100;
export const BOARD_DRAFT_MIN_COLUMNS = 2;
export const BOARD_DRAFT_MAX_COLUMNS = 6;
export const BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH = 100;
export const BOARD_DRAFT_MIN_TASKS = 1;
export const BOARD_DRAFT_MAX_TASKS = 12;
export const BOARD_DRAFT_MAX_TASK_TITLE_LENGTH = 200;
export const BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH = 1_000;
export const BOARD_DRAFT_MAX_CHECKLIST_ITEMS = 5;
export const BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH = 200;
export const BOARD_DRAFT_PRIORITIES: readonly TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];

/** Mirrors the backend `ProposedBoardColumn` record (T-073). */
export interface ProposedBoardColumn {
  name: string;
  statusCategory: BoardDraftColumnCategory;
}

/** Mirrors the backend `ProposedBoardTask` record (T-073). */
export interface ProposedBoardTask {
  columnIndex: number;
  title: string;
  description: string | null;
  priority: TaskPriority | null;
  checklist: string[];
}

/**
 * Mirrors the backend `BoardDraftProposal` record (T-073): a reviewable, editable board scaffold generated from a
 * project brief. Nothing is created until the user explicitly saves via Board's atomic endpoint.
 */
export interface BoardDraftProposal {
  workspaceId: string;
  sourceDescriptionSummary: string;
  boardName: string;
  columns: ProposedBoardColumn[];
  tasks: ProposedBoardTask[];
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isStringArray(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((item) => typeof item === 'string' && item.trim().length > 0);
}

function isNonNegativeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isNullableString(value: unknown): value is string | null | undefined {
  return value === null || value === undefined || typeof value === 'string';
}

export function isSuggestedFixConfidence(value: unknown): value is SuggestedFixConfidence {
  return typeof value === 'string' && (SUGGESTED_FIX_CONFIDENCES as readonly string[]).includes(value);
}

export function isBoardDraftColumnCategory(value: unknown): value is BoardDraftColumnCategory {
  return typeof value === 'string' && (BOARD_DRAFT_COLUMN_CATEGORIES as readonly string[]).includes(value);
}

/** Validates a board draft proposal response; returns null when malformed or violating Board save invariants. */
export function parseBoardDraftProposal(raw: unknown, expectedWorkspaceId?: string): BoardDraftProposal | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.workspaceId !== 'string' || raw.workspaceId.length === 0 ||
    typeof raw.sourceDescriptionSummary !== 'string' || raw.sourceDescriptionSummary.trim().length === 0 ||
    raw.sourceDescriptionSummary.length > BOARD_DRAFT_MAX_SOURCE_SUMMARY_LENGTH ||
    typeof raw.boardName !== 'string' || raw.boardName.trim().length === 0 ||
    raw.boardName.length > BOARD_DRAFT_MAX_BOARD_NAME_LENGTH ||
    !Array.isArray(raw.columns) ||
    raw.columns.length < BOARD_DRAFT_MIN_COLUMNS ||
    raw.columns.length > BOARD_DRAFT_MAX_COLUMNS ||
    !Array.isArray(raw.tasks) ||
    raw.tasks.length < BOARD_DRAFT_MIN_TASKS ||
    raw.tasks.length > BOARD_DRAFT_MAX_TASKS
  ) {
    return null;
  }
  if (expectedWorkspaceId && raw.workspaceId !== expectedWorkspaceId) return null;

  const columns: ProposedBoardColumn[] = [];
  const seenNames = new Set<string>();
  for (const entry of raw.columns) {
    if (!isRecord(entry)) return null;
    if (
      typeof entry.name !== 'string' ||
      entry.name.trim().length === 0 ||
      entry.name.length > BOARD_DRAFT_MAX_COLUMN_NAME_LENGTH ||
      !isBoardDraftColumnCategory(entry.statusCategory)
    ) {
      return null;
    }
    const normalized = entry.name.trim().toLowerCase();
    if (seenNames.has(normalized)) return null;
    seenNames.add(normalized);
    columns.push({ name: entry.name, statusCategory: entry.statusCategory });
  }

  const tasks: ProposedBoardTask[] = [];
  for (const entry of raw.tasks) {
    if (!isRecord(entry)) return null;
    const priority = entry.priority ?? null;
    const checklist = entry.checklist ?? [];
    if (
      !isNonNegativeInt(entry.columnIndex) ||
      entry.columnIndex >= columns.length ||
      typeof entry.title !== 'string' ||
      entry.title.trim().length === 0 ||
      entry.title.length > BOARD_DRAFT_MAX_TASK_TITLE_LENGTH ||
      !(
        entry.description === null ||
        entry.description === undefined ||
        (typeof entry.description === 'string' && entry.description.length <= BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH)
      ) ||
      !(priority === null || (typeof priority === 'string' && isTaskPriority(priority))) ||
      !(
        Array.isArray(checklist) &&
        checklist.length <= BOARD_DRAFT_MAX_CHECKLIST_ITEMS &&
        checklist.every(
          (item) =>
            typeof item === 'string' &&
            item.trim().length > 0 &&
            item.length <= BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH,
        )
      )
    ) {
      return null;
    }
    tasks.push({
      columnIndex: entry.columnIndex,
      title: entry.title,
      description: typeof entry.description === 'string' ? entry.description : null,
      priority: priority as TaskPriority | null,
      checklist: checklist as string[],
    });
  }

  return {
    workspaceId: raw.workspaceId,
    sourceDescriptionSummary: raw.sourceDescriptionSummary,
    boardName: raw.boardName,
    columns,
    tasks,
  };
}

export const CI_ANALYSIS_STATES = ['NONE', 'WAITING', 'RUNNING', 'READY', 'TEAM_FIX', 'SKIPPED', 'FAILED'] as const;
export type CiAnalysisState = (typeof CI_ANALYSIS_STATES)[number];

/** Model output: render and copy it strictly as plain text. */
export interface CiAnalysisContent {
  summary: string;
  steps: string[];
  diff: string | null;
  confidence: SuggestedFixConfidence;
  caveats: string[];
}

export interface CiAnalysis {
  state: CiAnalysisState;
  reason: string | null;
  pipelineId: string | null;
  failureId: string | null;
  summaryMarkdown: string | null;
  shared: boolean;
  updatedAt: string | null;
  lastAttemptFailed: boolean;
  analysis: CiAnalysisContent | null;
}

export interface CiAnalysisStateItem {
  pipelineId: string;
  state: CiAnalysisState;
  reason: string | null;
  summaryMarkdown: string | null;
}

export interface CiAnalysisSettingsInput {
  enabled: boolean;
  dailyLimit: number;
  language: 'vi' | 'en';
}

export interface CiAnalysisSettings extends CiAnalysisSettingsInput {
  available: boolean;
  usedToday: number;
  canEdit: boolean;
}

export const ASSISTANT_ACTIONS = [
  'CREATE_CHECKLIST', 'EXPLAIN_MORE', 'DRAFT_FIX', 'SUMMARIZE_CHANGES', 'SUMMARIZE_TASK', 'WHAT_BLOCKS', 'DRAFT_COMMENT',
] as const;
export type AssistantAction = (typeof ASSISTANT_ACTIONS)[number];
export const ASSISTANT_RESULT_KINDS = ['CHECKLIST', 'TEXT', 'FIX', 'COMMENT'] as const;
export type AssistantResultKind = (typeof ASSISTANT_RESULT_KINDS)[number];

export interface AssistantFixDraft {
  sign: string;
  cause: string;
  summary: string;
  reference?: string;
}

/** A card that a person confirms; nothing is saved by the server. */
export interface AssistantActionResult {
  action: AssistantAction;
  kind: AssistantResultKind;
  text?: string;
  items?: string[];
  fix?: AssistantFixDraft;
  /** Names a checklist answer in a report of what became of it. Absent while answers are not recorded. */
  answerId?: string;
}

const optionalString = (value: unknown): string | null => (typeof value === 'string' && value !== '' ? value : null);
const isCiAnalysisState = (value: unknown): value is CiAnalysisState => CI_ANALYSIS_STATES.includes(value as CiAnalysisState);

function parseCiAnalysisContent(raw: unknown): CiAnalysisContent | null {
  if (
    !isRecord(raw) || typeof raw.summary !== 'string' || raw.summary.trim() === '' || !isStringArray(raw.steps) ||
    !isStringArray(raw.caveats) || !isSuggestedFixConfidence(raw.confidence) || !isNullableString(raw.diff)
  ) return null;
  return { summary: raw.summary, steps: raw.steps, caveats: raw.caveats, confidence: raw.confidence, diff: optionalString(raw.diff) };
}

export function parseCiAnalysis(raw: unknown): CiAnalysis | null {
  if (!isRecord(raw) || !isCiAnalysisState(raw.state) || typeof raw.shared !== 'boolean' || typeof raw.lastAttemptFailed !== 'boolean') {
    return null;
  }
  const analysis = raw.analysis == null ? null : parseCiAnalysisContent(raw.analysis);
  if ((raw.analysis != null && !analysis) || (raw.state === 'READY' && !analysis)) return null;
  return {
    state: raw.state,
    reason: optionalString(raw.reason),
    pipelineId: optionalString(raw.pipelineId),
    failureId: optionalString(raw.failureId),
    summaryMarkdown: optionalString(raw.summaryMarkdown),
    shared: raw.shared,
    updatedAt: optionalString(raw.updatedAt),
    lastAttemptFailed: raw.lastAttemptFailed,
    analysis,
  };
}

export function parseCiAnalysisStates(raw: unknown): CiAnalysisStateItem[] | null {
  if (!isRecord(raw) || !Array.isArray(raw.items)) return null;
  const items: CiAnalysisStateItem[] = [];
  for (const item of raw.items) {
    if (!isRecord(item) || typeof item.pipelineId !== 'string' || !isCiAnalysisState(item.state)) return null;
    items.push({
      pipelineId: item.pipelineId, state: item.state,
      reason: optionalString(item.reason), summaryMarkdown: optionalString(item.summaryMarkdown),
    });
  }
  return items;
}

export function parseCiAnalysisSettings(raw: unknown): CiAnalysisSettings | null {
  if (
    !isRecord(raw) || typeof raw.available !== 'boolean' || typeof raw.enabled !== 'boolean' || typeof raw.canEdit !== 'boolean' ||
    !isNonNegativeInt(raw.dailyLimit) || !isNonNegativeInt(raw.usedToday) || (raw.language !== 'vi' && raw.language !== 'en')
  ) return null;
  return {
    available: raw.available, enabled: raw.enabled, dailyLimit: raw.dailyLimit, language: raw.language,
    usedToday: raw.usedToday, canEdit: raw.canEdit,
  };
}

export function parseAssistantActionResult(raw: unknown, action: AssistantAction): AssistantActionResult | null {
  if (!isRecord(raw) || raw.action !== action || !ASSISTANT_RESULT_KINDS.includes(raw.kind as AssistantResultKind)) return null;
  const kind = raw.kind as AssistantResultKind;
  if (kind === 'CHECKLIST') {
    const answerId = optionalString(raw.answerId);
    return isStringArray(raw.items) && raw.items.length > 0
      ? { action, kind, items: raw.items, ...(answerId ? { answerId } : {}) } : null;
  }
  if (kind === 'FIX') {
    const fix = raw.fix;
    if (!isRecord(fix) || typeof fix.summary !== 'string' || fix.summary.trim() === '') return null;
    return {
      action, kind,
      fix: {
        sign: optionalString(fix.sign) ?? '', cause: optionalString(fix.cause) ?? '', summary: fix.summary,
        ...(optionalString(fix.reference) ? { reference: fix.reference as string } : {}),
      },
    };
  }
  return typeof raw.text === 'string' && raw.text.trim() !== '' ? { action, kind, text: raw.text } : null;
}
