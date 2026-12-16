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

/** Mirrors the backend `AiChecklistProposal` record: a reviewable proposal, never persisted by AI. */
export interface AiChecklistProposal {
  workspaceId: string;
  taskId: string;
  items: string[];
}

export const SUGGESTED_FIX_MAX_STEPS = 8;
export const AI_CHECKLIST_MAX_ITEMS = 10;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function isStringArray(value: unknown): value is string[] {
  return Array.isArray(value) && value.every((item) => typeof item === 'string' && item.trim().length > 0);
}

export function isSuggestedFixConfidence(value: unknown): value is SuggestedFixConfidence {
  return typeof value === 'string' && (SUGGESTED_FIX_CONFIDENCES as readonly string[]).includes(value);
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
  return { workspaceId: raw.workspaceId, taskId: raw.taskId, items: raw.items };
}
