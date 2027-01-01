import { AI_REQUEST_TIMEOUT_MS } from './aiApi';
import { dropNulls } from './askApi';
import type { ApiRequest } from './boardApi';
import { ApiError, isTaskPriority, type ColumnStatusCategory } from '../types/board';
import type {
  CreatedPlanTask,
  PlannedTasksRequest,
  PlannedTasksResult,
  ProposedPlanTask,
  SimilarTask,
  TaskPlan,
  TaskPlanRequest,
} from '../types/planning';
import { translate as t } from '../i18n/translate';

const STATUSES: ReadonlySet<unknown> = new Set<ColumnStatusCategory>(['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE']);

/** Set on answers that arrived but cannot be read. */
export const PLAN_UNREADABLE = 'PLAN_UNREADABLE';

type Json = Record<string, unknown>;

const isObject = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value);
const text = (value: unknown): string => (typeof value === 'string' ? value : '');
const lines = (value: unknown): string[] => (Array.isArray(value) ? value.filter((v): v is string => text(v).trim() !== '') : []);

// `uncertain`: an unreadable answer to a create may follow tasks that were created.
function malformed(uncertain = false): ApiError {
  return new ApiError(t('planning.error.badAnswer'), 502, { status: 502, code: PLAN_UNREADABLE }, uncertain);
}

/** A list with at least one entry, every entry readable; nothing is dropped silently. */
function entries<T>(value: unknown, read: (entry: unknown) => T): T[] {
  if (!Array.isArray(value) || value.length === 0) throw malformed();
  return value.map(read);
}

function similarTask(value: unknown): SimilarTask {
  if (!isObject(value) || !text(value.id) || !text(value.boardId) || !text(value.title)) throw malformed();
  return {
    id: text(value.id), key: text(value.key), title: text(value.title),
    boardId: text(value.boardId), boardName: text(value.boardName),
    status: STATUSES.has(value.status) ? (value.status as ColumnStatusCategory) : undefined,
  };
}

function question(value: unknown): string {
  if (!text(value).trim()) throw malformed();
  return text(value);
}

function proposedTask(value: unknown): ProposedPlanTask {
  if (!isObject(value) || !text(value.title).trim()) throw malformed();
  const priority = text(value.priority);
  return {
    title: text(value.title),
    description: text(value.description),
    priority: isTaskPriority(priority) ? priority : undefined,
    checklist: lines(value.checklist),
  };
}

/** Uses a model, hence the longer wait. Creates nothing. */
export async function planWork(request: ApiRequest, body: TaskPlanRequest, signal?: AbortSignal): Promise<TaskPlan> {
  const raw = dropNulls(await request<unknown>('/api/v1/ai/plans', {
    method: 'POST', body: JSON.stringify(body), timeoutMs: AI_REQUEST_TIMEOUT_MS, signal,
  }));
  if (!isObject(raw)) throw malformed();
  const partialSearch = raw.partialSearch === true;
  if (raw.kind === 'SIMILAR') return { kind: 'SIMILAR', similar: entries(raw.similar, similarTask), partialSearch };
  if (raw.kind === 'QUESTIONS') return { kind: 'QUESTIONS', questions: entries(raw.questions, question), partialSearch };
  if (raw.kind === 'TASKS') return { kind: 'TASKS', tasks: entries(raw.tasks, proposedTask), partialSearch };
  throw malformed();
}

/** All tasks or none. The same `planId` with the same content answers with the tasks that already exist. */
export async function createPlannedTasks(
  request: ApiRequest, boardId: string, body: PlannedTasksRequest,
): Promise<PlannedTasksResult> {
  const raw = dropNulls(await request<unknown>(`/api/v1/boards/${encodeURIComponent(boardId)}/planned-tasks`, {
    method: 'POST', body: JSON.stringify(body),
  }));
  if (!isObject(raw) || !Array.isArray(raw.tasks) || raw.tasks.length === 0) throw malformed(true);
  const tasks = raw.tasks.map((task: unknown): CreatedPlanTask => {
    if (!isObject(task) || !text(task.id)) throw malformed(true);
    return { id: text(task.id), key: text(task.key), title: text(task.title) };
  });
  return { replayed: raw.replayed === true, tasks };
}
