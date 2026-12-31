import { AI_REQUEST_TIMEOUT_MS } from './aiApi';
import { dropNulls } from './askApi';
import type { ApiRequest } from './boardApi';
import { ApiError } from '../types/board';
import type { BlockerStatus, BlockingTask, SavedTaskSummary, TaskBlockers } from '../types/taskHelp';
import type { Locale } from '../i18n/I18nProvider';
import { translate as t } from '../i18n/translate';

const BLOCKER_STATUSES: ReadonlySet<unknown> = new Set<BlockerStatus>(['TODO', 'IN_PROGRESS', 'IN_REVIEW']);
const SUMMARY_STATES: ReadonlySet<unknown> = new Set<SavedTaskSummary['state']>(['NONE', 'READY', 'GENERATING']);

type Json = Record<string, unknown>;

const isObject = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value);
const text = (value: unknown): string => (typeof value === 'string' ? value : '');
const optionalText = (value: unknown): string | undefined => text(value).trim() ? text(value) : undefined;
const lines = (value: unknown): string[] => (Array.isArray(value) ? value.filter((v): v is string => text(v).trim() !== '') : []);
const taskPath = (taskId: string) => `/api/v1/ai/tasks/${encodeURIComponent(taskId)}`;

function malformed(): ApiError {
  return new ApiError(t('taskHelp.error.badAnswer'), 0);
}

function isHttpUrl(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  try {
    return ['https:', 'http:'].includes(new URL(value).protocol);
  } catch {
    return false;
  }
}

// A blocking task that cannot be read is an error, never dropped: the card would say that nothing blocks.
function blockingTask(value: unknown): BlockingTask {
  if (!isObject(value) || !text(value.id) || !text(value.boardId)) throw malformed();
  return {
    id: text(value.id), boardId: text(value.boardId), key: text(value.key), title: text(value.title),
    status: BLOCKER_STATUSES.has(value.status) ? (value.status as BlockerStatus) : undefined,
  };
}

export async function fetchTaskBlockers(request: ApiRequest, taskId: string, signal?: AbortSignal): Promise<TaskBlockers> {
  const raw = dropNulls(await request<unknown>(`${taskPath(taskId)}/blockers`, { signal }));
  if (!isObject(raw) || typeof raw.done !== 'boolean' || !Array.isArray(raw.blockedBy)) throw malformed();
  const pr = isObject(raw.openPr) && typeof raw.openPr.number === 'number' ? raw.openPr : undefined;
  return {
    taskId,
    done: raw.done,
    gitKnown: raw.gitKnown !== false,
    blockedBy: raw.blockedBy.map(blockingTask),
    overdue: raw.overdue === true,
    dueAt: optionalText(raw.dueAt),
    unassigned: raw.unassigned === true,
    ciFailed: raw.ciFailed === true,
    openPr: pr && { number: pr.number as number, title: text(pr.title), url: isHttpUrl(pr.url) ? pr.url : undefined },
  };
}

function parseSummary(value: unknown): SavedTaskSummary {
  const raw = dropNulls(value);
  if (!isObject(raw) || !SUMMARY_STATES.has(raw.state)) throw malformed();
  const overview = optionalText(raw.overview);
  if (raw.state === 'READY' && !overview) throw malformed();
  return {
    state: raw.state as SavedTaskSummary['state'],
    stale: raw.stale === true,
    overview,
    decisions: lines(raw.decisions),
    openQuestions: lines(raw.openQuestions),
    nextActions: lines(raw.nextActions),
    createdAt: optionalText(raw.createdAt),
  };
}

/** Reads the shared summary; never uses AI. */
export async function fetchSavedTaskSummary(
  request: ApiRequest, taskId: string, language: Locale, signal?: AbortSignal,
): Promise<SavedTaskSummary> {
  return parseSummary(await request<unknown>(`${taskPath(taskId)}/saved-summary?language=${language}`, { signal }));
}

/** Slow, and uses one AI turn unless the stored text is still fresh. */
export async function createTaskSummary(
  request: ApiRequest, taskId: string, language: Locale, signal?: AbortSignal,
): Promise<SavedTaskSummary> {
  return parseSummary(await request<unknown>(`${taskPath(taskId)}/saved-summary`, {
    method: 'POST', body: JSON.stringify({ language }), timeoutMs: AI_REQUEST_TIMEOUT_MS, signal,
  }));
}
