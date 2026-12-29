import type { ApiRequest } from './boardApi';
import {
  parseAiChecklistProposal,
  parseBoardDraftProposal,
  parseSuggestedFix,
  parseTaskSummaryProposal,
  type AiAnswerOutcome,
  type AiChecklistProposal,
  type BoardDraftProposal,
  type SuggestedFix,
  type TaskSummaryProposal,
} from '../types/ai';
import { ApiError } from '../types/board';
import type { Locale } from '../i18n/types';
import { translate as t } from '../i18n/translate';

/**
 * Per-call wait for AI endpoints (T-060 D4, T-073 D10). Model calls take longer than the 10 s global timeout, so
 * AI requests opt in; every other call keeps `REQUEST_TIMEOUT_MS`. The split gateway answers within 60 s, and an
 * answer that arrives after the wait is paid for and lost.
 */
export const AI_REQUEST_TIMEOUT_MS = 65_000;

export interface AiRequestOptions {
  /** Optional exact CI attempt to ground the request; omitted means the task's newest linked failed attempt. */
  pipelineId?: string;
  /** Language of the answer. Only the suggested fix reads it. */
  language?: Locale;
  signal?: AbortSignal;
}

export interface TaskSummaryOptions {
  /** Optional workspace scope verified server-side before loading task comments or Git/CI context. */
  workspaceId?: string;
  signal?: AbortSignal;
}

export interface BoardDraftOptions {
  signal?: AbortSignal;
}

type AiBody = { pipelineId?: string; language?: Locale };

function requestBody(options: AiRequestOptions): string {
  const body: AiBody = {};
  const pipelineId = options.pipelineId?.trim();
  if (pipelineId) body.pipelineId = pipelineId;
  if (options.language) body.language = options.language;
  return JSON.stringify(body);
}

function init(options: AiRequestOptions): Parameters<ApiRequest>[1] {
  return {
    method: 'POST',
    body: requestBody(options),
    timeoutMs: AI_REQUEST_TIMEOUT_MS,
    ...(options.signal ? { signal: options.signal } : {}),
  };
}

function malformed(message: string): ApiError {
  // status 0 keeps the panel's retry affordance: nothing was written, so the member can simply try again.
  return new ApiError(message, 0);
}

/** `POST /api/v1/ai/tasks/{taskId}/suggested-fix` — structured remediation for the task's linked CI failure. */
export async function requestSuggestedFix(
  request: ApiRequest,
  taskId: string,
  options: AiRequestOptions = {},
): Promise<SuggestedFix> {
  const raw = await request<unknown>(`/api/v1/ai/tasks/${encodeURIComponent(taskId)}/suggested-fix`, init(options));
  const fix = parseSuggestedFix(raw, taskId);
  if (!fix) throw malformed(t('apiAi.badFix'));
  return fix;
}

/** `POST /api/v1/ai/tasks/{taskId}/checklist` — a reviewable proposal; the AI path never writes checklist items. */
export async function requestAiChecklist(
  request: ApiRequest,
  taskId: string,
  options: AiRequestOptions = {},
): Promise<AiChecklistProposal> {
  const raw = await request<unknown>(`/api/v1/ai/tasks/${encodeURIComponent(taskId)}/checklist`, init(options));
  const proposal = parseAiChecklistProposal(raw, taskId);
  if (!proposal) throw malformed(t('apiAi.badChecklist'));
  return proposal;
}

/** `PUT /api/v1/ai/workspaces/{workspaceId}/answers/{answerId}/outcome` — what a person did with an answer. No AI quota. */
export async function reportAiAnswerOutcome(
  request: ApiRequest,
  workspaceId: string,
  answerId: string,
  outcome: AiAnswerOutcome,
): Promise<void> {
  await request<void>(
    `/api/v1/ai/workspaces/${encodeURIComponent(workspaceId)}/answers/${encodeURIComponent(answerId)}/outcome`,
    { method: 'PUT', body: JSON.stringify({ outcome }) },
  );
}

/** `POST /api/v1/ai/tasks/{taskId}/summary` — structured, editable summary of a task's thread and optional Git/CI context. */
export async function summarizeTask(
  request: ApiRequest,
  taskId: string,
  options: TaskSummaryOptions = {},
): Promise<TaskSummaryProposal> {
  const workspaceId = options.workspaceId?.trim();
  const body = workspaceId ? { workspaceId } : {};
  const raw = await request<unknown>(`/api/v1/ai/tasks/${encodeURIComponent(taskId)}/summary`, {
    method: 'POST',
    body: JSON.stringify(body),
    timeoutMs: AI_REQUEST_TIMEOUT_MS,
    ...(options.signal ? { signal: options.signal } : {}),
  });
  const proposal = parseTaskSummaryProposal(raw, taskId, workspaceId || undefined);
  if (!proposal) throw malformed(t('apiAi.badSummary'));
  return proposal;
}

/** `POST /api/v1/ai/board-drafts` — reviewable board scaffold generated from a project description; never persists anything. */
export async function proposeBoardDraft(
  request: ApiRequest,
  workspaceId: string,
  description: string,
  options: BoardDraftOptions = {},
): Promise<BoardDraftProposal> {
  const trimmedWorkspaceId = workspaceId.trim();
  const raw = await request<unknown>('/api/v1/ai/board-drafts', {
    method: 'POST',
    body: JSON.stringify({
      workspaceId: trimmedWorkspaceId,
      description: description.trim(),
    }),
    timeoutMs: AI_REQUEST_TIMEOUT_MS,
    ...(options.signal ? { signal: options.signal } : {}),
  });
  const proposal = parseBoardDraftProposal(raw, trimmedWorkspaceId);
  if (!proposal) throw malformed(t('apiAi.badDraft'));
  return proposal;
}
