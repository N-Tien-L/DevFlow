import type { ApiRequest } from './boardApi';
import {
  parseAiChecklistProposal,
  parseSuggestedFix,
  type AiChecklistProposal,
  type SuggestedFix,
} from '../types/ai';
import { ApiError } from '../types/board';

/**
 * Per-call wait for the two AI remediation endpoints only (T-060 D4). Model calls take longer than the 10 s global
 * timeout, so these two requests opt in; every other call keeps `REQUEST_TIMEOUT_MS`.
 */
export const AI_REQUEST_TIMEOUT_MS = 30_000;

export interface AiRequestOptions {
  /** Optional exact CI attempt to ground the request; omitted means the task's newest linked failed attempt. */
  pipelineId?: string;
  signal?: AbortSignal;
}

type AiBody = { pipelineId?: string };

function requestBody(options: AiRequestOptions): string {
  const body: AiBody = {};
  const pipelineId = options.pipelineId?.trim();
  if (pipelineId) body.pipelineId = pipelineId;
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
  if (!fix) throw malformed('Máy chủ trả về gợi ý sửa lỗi không đúng định dạng.');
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
  if (!proposal) throw malformed('Máy chủ trả về checklist gợi ý không đúng định dạng.');
  return proposal;
}
