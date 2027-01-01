import type { ApiRequest } from './boardApi';
import {
  parseAssistantActionResult,
  parseBoardDraftProposal,
  parseCiAnalysis,
  parseCiAnalysisSettings,
  parseCiAnalysisStates,
  type AssistantAction,
  type AssistantActionResult,
  type CiAnalysis,
  type CiAnalysisSettings,
  type CiAnalysisSettingsInput,
  type CiAnalysisStateItem,
  type BoardDraftProposal,
} from '../types/ai';
import { ApiError } from '../types/board';
import type { Locale } from '../i18n/types';
import type { ChatTurn } from '../types/chat';
import { translate as t } from '../i18n/translate';

/**
 * Per-call wait for AI endpoints (T-060 D4, T-073 D10). Model calls take longer than the 10 s global timeout, so
 * AI requests opt in; every other call keeps `REQUEST_TIMEOUT_MS`. The split gateway answers within 60 s, and an
 * answer that arrives after the wait is paid for and lost.
 */
export const AI_REQUEST_TIMEOUT_MS = 65_000;

export interface BoardDraftOptions {
  signal?: AbortSignal;
  /** Only when planning is on. `deadline` is a calendar day, yyyy-mm-dd. */
  planning?: { teamSize?: number; deadline?: string; language: Locale; timeZone?: string };
}

function malformed(message: string): ApiError {
  // status 0 keeps the panel's retry affordance: nothing was written, so the member can simply try again.
  return new ApiError(message, 0);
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
      ...options.planning,
    }),
    timeoutMs: AI_REQUEST_TIMEOUT_MS,
    ...(options.signal ? { signal: options.signal } : {}),
  });
  const proposal = parseBoardDraftProposal(raw, trimmedWorkspaceId);
  if (!proposal) throw malformed(t('apiAi.badDraft'));
  return proposal;
}

const analysisPath = (taskId: string) => `/api/v1/ai/tasks/${encodeURIComponent(taskId)}/ci-analysis`;
const aiWorkspacePath = (workspaceId: string) => `/api/v1/ai/workspaces/${encodeURIComponent(workspaceId)}`;

/** The stored analysis of the task's failed run. Reading it never calls the model. */
export async function fetchCiAnalysis(request: ApiRequest, taskId: string, signal?: AbortSignal): Promise<CiAnalysis> {
  const analysis = parseCiAnalysis(await request<unknown>(analysisPath(taskId), { signal }));
  if (!analysis) throw malformed(t('apiAi.badAnalysis'));
  return analysis;
}

/** Asks for a new analysis; the answer comes later and is read with `fetchCiAnalysis`. */
export async function requestCiAnalysis(request: ApiRequest, taskId: string, signal?: AbortSignal): Promise<CiAnalysis> {
  const analysis = parseCiAnalysis(await request<unknown>(analysisPath(taskId), { method: 'POST', signal }));
  if (!analysis) throw malformed(t('apiAi.badAnalysis'));
  return analysis;
}

export async function fetchCiAnalysisStates(
  request: ApiRequest, workspaceId: string, pipelineIds: readonly string[], signal?: AbortSignal,
): Promise<CiAnalysisStateItem[]> {
  if (pipelineIds.length === 0) return [];
  const query = encodeURIComponent(pipelineIds.slice(0, 50).join(','));
  const items = parseCiAnalysisStates(await request<unknown>(
    `${aiWorkspacePath(workspaceId)}/ci-analysis-states?pipelineIds=${query}`, { signal }));
  if (!items) throw malformed(t('apiAi.badAnalysis'));
  return items;
}

export async function fetchCiAnalysisSettings(request: ApiRequest, workspaceId: string, signal?: AbortSignal): Promise<CiAnalysisSettings> {
  const settings = parseCiAnalysisSettings(await request<unknown>(`${aiWorkspacePath(workspaceId)}/ci-analysis-settings`, { signal }));
  if (!settings) throw malformed(t('apiAi.badSettings'));
  return settings;
}

export async function saveCiAnalysisSettings(
  request: ApiRequest, workspaceId: string, input: CiAnalysisSettingsInput, signal?: AbortSignal,
): Promise<CiAnalysisSettings> {
  const settings = parseCiAnalysisSettings(await request<unknown>(`${aiWorkspacePath(workspaceId)}/ci-analysis-settings`,
    { method: 'PUT', body: JSON.stringify(input), signal }));
  if (!settings) throw malformed(t('apiAi.badSettings'));
  return settings;
}

/** One action of the assistant. The result is a card that a person confirms. */
export async function runAssistantAction(
  request: ApiRequest,
  taskId: string,
  input: { action: AssistantAction; language?: Locale; history?: ChatTurn[]; revision?: ChatTurn; timeZone?: string; titleOnly?: boolean },
  signal?: AbortSignal,
): Promise<AssistantActionResult> {
  const raw = await request<unknown>(`/api/v1/ai/tasks/${encodeURIComponent(taskId)}/assistant-actions`, {
    method: 'POST', body: JSON.stringify(input), timeoutMs: AI_REQUEST_TIMEOUT_MS, ...(signal ? { signal } : {}),
  });
  const result = parseAssistantActionResult(raw, input.action);
  if (!result) throw malformed(t('apiAi.badAction'));
  return result;
}

export type AnswerOutcome = 'ACCEPTED' | 'CHANGED' | 'REJECTED';

/** What a person did with an answer. It calls no model. */
export async function reportAnswerOutcome(
  request: ApiRequest, workspaceId: string, answerId: string, outcome: AnswerOutcome,
): Promise<void> {
  await request<void>(`${aiWorkspacePath(workspaceId)}/answers/${encodeURIComponent(answerId)}/outcome`,
    { method: 'PUT', body: JSON.stringify({ outcome }) });
}
