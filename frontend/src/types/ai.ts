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
  /** Present only when the server can take a report of what became of this answer. */
  answerId?: string;
}

export type AiAnswerOutcome = 'ACCEPTED' | 'CHANGED' | 'REJECTED';

/** Mirrors the backend `AiChecklistProposal` record: a reviewable proposal, never persisted by AI. */
export interface AiChecklistProposal {
  workspaceId: string;
  taskId: string;
  items: string[];
  answerId?: string;
}

export const SUGGESTED_FIX_MAX_STEPS = 8;
export const AI_CHECKLIST_MAX_ITEMS = 10;

export const TASK_SUMMARY_SELECTION_STRATEGIES = ['ALL', 'NEWEST_FIRST'] as const;
export type TaskSummarySelectionStrategy = (typeof TASK_SUMMARY_SELECTION_STRATEGIES)[number];

export const TASK_SUMMARY_MAX_OVERVIEW_LENGTH = 600;
export const TASK_SUMMARY_MAX_ITEMS_PER_SECTION = 6;
export const TASK_SUMMARY_MAX_ITEM_LENGTH = 240;

/**
 * Mirrors the backend `TaskSummaryGitContext` record (T-073). Untrusted text fields must be rendered strictly as
 * plain text.
 */
export interface TaskSummaryGitContext {
  commitCount: number;
  latestCommitShortSha: string | null;
  latestCommitMessagePreview: string | null;
  latestCommitAt: string | null;
  prCount: number;
  openPrCount: number;
  primaryPrNumber: number | null;
  primaryPrTitle: string | null;
  primaryPrStatus: string | null;
  ciStatus: string | null;
  ciConclusion: string | null;
  ciStaleForLatestCommit: boolean;
}

/**
 * Mirrors the backend `TaskSummaryProposal` record (T-073): an editable, read-only summary proposal that is never
 * persisted to the board automatically.
 */
export interface TaskSummaryProposal {
  workspaceId: string;
  taskId: string;
  overview: string;
  decisions: string[];
  openQuestions: string[];
  nextActions: string[];
  includedCommentCount: number;
  totalCommentCount: number;
  truncated: boolean;
  selectionStrategy: TaskSummarySelectionStrategy;
  gitContextIncluded: boolean;
  gitContext: TaskSummaryGitContext | null;
}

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

function isNullableInt(value: unknown): value is number | null | undefined {
  return value === null || value === undefined || (typeof value === 'number' && Number.isInteger(value));
}

function isBoundedStringArray(value: unknown, maxItems: number, maxLength: number): value is string[] {
  return (
    Array.isArray(value) &&
    value.length <= maxItems &&
    value.every((item) => typeof item === 'string' && item.trim().length > 0 && item.length <= maxLength)
  );
}

export function isSuggestedFixConfidence(value: unknown): value is SuggestedFixConfidence {
  return typeof value === 'string' && (SUGGESTED_FIX_CONFIDENCES as readonly string[]).includes(value);
}

export function isTaskSummarySelectionStrategy(value: unknown): value is TaskSummarySelectionStrategy {
  return typeof value === 'string' && (TASK_SUMMARY_SELECTION_STRATEGIES as readonly string[]).includes(value);
}

export function isBoardDraftColumnCategory(value: unknown): value is BoardDraftColumnCategory {
  return typeof value === 'string' && (BOARD_DRAFT_COLUMN_CATEGORIES as readonly string[]).includes(value);
}

/** Validates a `TaskSummaryGitContext` object; returns null if malformed. */
export function parseTaskSummaryGitContext(raw: unknown): TaskSummaryGitContext | null {
  if (!isRecord(raw)) return null;
  if (
    !isNonNegativeInt(raw.commitCount) ||
    !isNullableString(raw.latestCommitShortSha) ||
    !isNullableString(raw.latestCommitMessagePreview) ||
    !isNullableString(raw.latestCommitAt) ||
    !isNonNegativeInt(raw.prCount) ||
    !isNonNegativeInt(raw.openPrCount) ||
    !isNullableInt(raw.primaryPrNumber) ||
    !isNullableString(raw.primaryPrTitle) ||
    !isNullableString(raw.primaryPrStatus) ||
    !isNullableString(raw.ciStatus) ||
    !isNullableString(raw.ciConclusion) ||
    typeof raw.ciStaleForLatestCommit !== 'boolean'
  ) {
    return null;
  }
  return {
    commitCount: raw.commitCount,
    latestCommitShortSha: typeof raw.latestCommitShortSha === 'string' ? raw.latestCommitShortSha : null,
    latestCommitMessagePreview:
      typeof raw.latestCommitMessagePreview === 'string' ? raw.latestCommitMessagePreview : null,
    latestCommitAt: typeof raw.latestCommitAt === 'string' ? raw.latestCommitAt : null,
    prCount: raw.prCount,
    openPrCount: raw.openPrCount,
    primaryPrNumber: typeof raw.primaryPrNumber === 'number' ? raw.primaryPrNumber : null,
    primaryPrTitle: typeof raw.primaryPrTitle === 'string' ? raw.primaryPrTitle : null,
    primaryPrStatus: typeof raw.primaryPrStatus === 'string' ? raw.primaryPrStatus : null,
    ciStatus: typeof raw.ciStatus === 'string' ? raw.ciStatus : null,
    ciConclusion: typeof raw.ciConclusion === 'string' ? raw.ciConclusion : null,
    ciStaleForLatestCommit: raw.ciStaleForLatestCommit,
  };
}

/** Validates a task summary proposal response; returns null when malformed or mismatched with expected scope. */
export function parseTaskSummaryProposal(
  raw: unknown,
  expectedTaskId?: string,
  expectedWorkspaceId?: string,
): TaskSummaryProposal | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.workspaceId !== 'string' || raw.workspaceId.length === 0 ||
    typeof raw.taskId !== 'string' || raw.taskId.length === 0 ||
    typeof raw.overview !== 'string' || raw.overview.trim().length === 0 ||
    raw.overview.length > TASK_SUMMARY_MAX_OVERVIEW_LENGTH ||
    !isBoundedStringArray(raw.decisions, TASK_SUMMARY_MAX_ITEMS_PER_SECTION, TASK_SUMMARY_MAX_ITEM_LENGTH) ||
    !isBoundedStringArray(raw.openQuestions, TASK_SUMMARY_MAX_ITEMS_PER_SECTION, TASK_SUMMARY_MAX_ITEM_LENGTH) ||
    !isBoundedStringArray(raw.nextActions, TASK_SUMMARY_MAX_ITEMS_PER_SECTION, TASK_SUMMARY_MAX_ITEM_LENGTH) ||
    !isNonNegativeInt(raw.includedCommentCount) ||
    !isNonNegativeInt(raw.totalCommentCount) ||
    raw.includedCommentCount > raw.totalCommentCount ||
    typeof raw.truncated !== 'boolean' ||
    !isTaskSummarySelectionStrategy(raw.selectionStrategy) ||
    typeof raw.gitContextIncluded !== 'boolean'
  ) {
    return null;
  }
  if (expectedTaskId && raw.taskId !== expectedTaskId) return null;
  if (expectedWorkspaceId && raw.workspaceId !== expectedWorkspaceId) return null;

  let gitContext: TaskSummaryGitContext | null = null;
  if (raw.gitContextIncluded) {
    gitContext = parseTaskSummaryGitContext(raw.gitContext);
    if (!gitContext) return null;
  } else if (raw.gitContext !== null && raw.gitContext !== undefined) {
    return null;
  }

  return {
    workspaceId: raw.workspaceId,
    taskId: raw.taskId,
    overview: raw.overview,
    decisions: [...raw.decisions],
    openQuestions: [...raw.openQuestions],
    nextActions: [...raw.nextActions],
    includedCommentCount: raw.includedCommentCount,
    totalCommentCount: raw.totalCommentCount,
    truncated: raw.truncated,
    selectionStrategy: raw.selectionStrategy,
    gitContextIncluded: raw.gitContextIncluded,
    gitContext,
  };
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
      )
    ) {
      return null;
    }
    tasks.push({
      columnIndex: entry.columnIndex,
      title: entry.title,
      description: typeof entry.description === 'string' ? entry.description : null,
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

/** An unusable ID only costs the report, never the answer. */
function answerIdOf(raw: Record<string, unknown>): { answerId?: string } {
  return typeof raw.answerId === 'string' && raw.answerId.length > 0 ? { answerId: raw.answerId } : {};
}

/** Validates a suggested-fix response; returns null when the body is malformed, so callers never see half-typed data. */
export function parseSuggestedFix(raw: unknown, expectedTaskId?: string): SuggestedFix | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.workspaceId !== 'string' || raw.workspaceId.length === 0 ||
    typeof raw.taskId !== 'string' || raw.taskId.length === 0 ||
    typeof raw.pipelineId !== 'string' || raw.pipelineId.length === 0 ||
    typeof raw.summary !== 'string' || raw.summary.trim().length === 0 ||
    !isStringArray(raw.steps) || raw.steps.length === 0 || raw.steps.length > SUGGESTED_FIX_MAX_STEPS ||
    !isStringArray(raw.caveats) ||
    !isSuggestedFixConfidence(raw.confidence) ||
    !(raw.diff === null || raw.diff === undefined || typeof raw.diff === 'string') ||
    !(raw.providerRunId === null || raw.providerRunId === undefined || typeof raw.providerRunId === 'string') ||
    !(raw.runAttempt === null || raw.runAttempt === undefined || (typeof raw.runAttempt === 'number' && Number.isInteger(raw.runAttempt)))
  ) {
    return null;
  }
  if (expectedTaskId && raw.taskId !== expectedTaskId) return null;
  return {
    workspaceId: raw.workspaceId,
    taskId: raw.taskId,
    pipelineId: raw.pipelineId,
    providerRunId: typeof raw.providerRunId === 'string' ? raw.providerRunId : null,
    runAttempt: typeof raw.runAttempt === 'number' ? raw.runAttempt : null,
    summary: raw.summary,
    steps: raw.steps,
    diff: typeof raw.diff === 'string' ? raw.diff : null,
    confidence: raw.confidence,
    caveats: raw.caveats,
    ...answerIdOf(raw),
  };
}

/** Validates a checklist proposal response; returns null when the body is malformed. */
export function parseAiChecklistProposal(raw: unknown, expectedTaskId?: string): AiChecklistProposal | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.workspaceId !== 'string' || raw.workspaceId.length === 0 ||
    typeof raw.taskId !== 'string' || raw.taskId.length === 0 ||
    !isStringArray(raw.items) || raw.items.length === 0 || raw.items.length > AI_CHECKLIST_MAX_ITEMS
  ) {
    return null;
  }
  if (expectedTaskId && raw.taskId !== expectedTaskId) return null;
  return { workspaceId: raw.workspaceId, taskId: raw.taskId, items: raw.items, ...answerIdOf(raw) };
}
