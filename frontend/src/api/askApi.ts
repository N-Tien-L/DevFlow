import type { ApiRequest } from './boardApi';
import { AI_REQUEST_TIMEOUT_MS } from './aiApi';
import { ApiError } from '../types/board';
import type {
  AiFeatures,
  AnswerList,
  AnswerTask,
  ProjectAnswer,
  ProjectChange,
  ProjectExplanation,
  ProjectHome,
  ProjectQuestionRequest,
  SprintFigures,
} from '../types/ask';
import { translate as t } from '../i18n/translate';

const QUESTIONS = '/api/v1/ai/project-questions';
const KINDS: ReadonlySet<string> = new Set(['LIST', 'CHANGES', 'JUDGEMENT', 'CHOICE', 'MISSING', 'UNKNOWN', 'CHAT', 'GREETING', 'PLAN']);

type Json = Record<string, unknown>;

/** The server writes `null` for absent fields; they are dropped here once, so the rest of the app sees `undefined`. */
export function dropNulls(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(dropNulls);
  if (typeof value !== 'object' || value === null) return value;
  return Object.fromEntries(Object.entries(value).filter(([, v]) => v !== null).map(([k, v]) => [k, dropNulls(v)]));
}

const isObject = (value: unknown): value is Json => typeof value === 'object' && value !== null && !Array.isArray(value);
const objects = (value: unknown): Json[] => (Array.isArray(value) ? value.filter(isObject) : []);
const strings = (value: unknown): string[] => (Array.isArray(value) ? value.filter((v): v is string => typeof v === 'string') : []);
const count = (value: unknown): number => (typeof value === 'number' && Number.isFinite(value) ? value : 0);

function malformed(): ApiError {
  return new ApiError(t('ask.error.badAnswer'), 0);
}

const tasks = (value: unknown) =>
  objects(value).map((task) => ({ ...task, assignees: strings(task.assignees), formerAssignees: count(task.formerAssignees), blockedBy: strings(task.blockedBy) }) as unknown as AnswerTask);

const changes = (value: unknown) => objects(value) as unknown as ProjectChange[];

function parseList(raw: Json): AnswerList {
  const choices = isObject(raw.choices) ? raw.choices : {};
  return {
    filter: (isObject(raw.filter) ? raw.filter : {}) as AnswerList['filter'],
    changed: strings(raw.changed) as AnswerList['changed'],
    total: count(raw.total),
    overdue: count(raw.overdue),
    tasks: tasks(raw.tasks),
    drops: objects(raw.drops) as unknown as AnswerList['drops'],
    choices: {
      people: objects(choices.people) as unknown as AnswerList['choices']['people'],
      sprints: objects(choices.sprints) as unknown as AnswerList['choices']['sprints'],
      labels: strings(choices.labels),
    },
  };
}

function parseAnswer(value: unknown): ProjectAnswer {
  const raw = dropNulls(value);
  if (!isObject(raw) || typeof raw.kind !== 'string' || !KINDS.has(raw.kind)) throw malformed();
  if ((raw.kind === 'LIST' && !isObject(raw.list)) || (raw.kind === 'CHANGES' && !isObject(raw.changes))
    || (raw.kind === 'JUDGEMENT' && !isObject(raw.figures))) throw malformed();
  const answer: ProjectAnswer = {
    ...(raw as unknown as ProjectAnswer),
    gitKnown: raw.gitKnown !== false,
    ai: isObject(raw.ai) ? (raw.ai as unknown as ProjectAnswer['ai']) : { state: 'NOT_USED' },
  };
  if (isObject(raw.list)) answer.list = parseList(raw.list);
  if (isObject(raw.changes)) {
    answer.changes = { completed: count(raw.changes.completed), ciFailed: count(raw.changes.ciFailed), items: changes(raw.changes.items), more: raw.changes.more === true };
  }
  if (isObject(raw.figures)) answer.figures = { ...(raw.figures as unknown as SprintFigures), atRisk: tasks(raw.figures.atRisk) };
  return answer;
}

/** Answers a question or a filter. Text that no rule understands goes to a model, hence the longer wait. */
export async function askProject(request: ApiRequest, body: ProjectQuestionRequest, signal?: AbortSignal): Promise<ProjectAnswer> {
  return parseAnswer(await request<unknown>(QUESTIONS, {
    method: 'POST', body: JSON.stringify(body), timeoutMs: AI_REQUEST_TIMEOUT_MS, signal,
  }));
}

/** Slow, and uses one AI turn. */
export async function explainProject(
  request: ApiRequest, body: ProjectQuestionRequest, signal?: AbortSignal,
): Promise<ProjectExplanation> {
  const raw = dropNulls(await request<unknown>(`${QUESTIONS}/explanation`, {
    method: 'POST', body: JSON.stringify(body), timeoutMs: AI_REQUEST_TIMEOUT_MS, signal,
  }));
  if (!isObject(raw) || typeof raw.text !== 'string' || !raw.text.trim()) throw malformed();
  return { text: raw.text, taskKeys: strings(raw.taskKeys) };
}

export async function fetchProjectHome(
  request: ApiRequest,
  scope: { workspaceId: string; boardId?: string; timeZone?: string },
  signal?: AbortSignal,
): Promise<ProjectHome> {
  const query = new URLSearchParams({ workspaceId: scope.workspaceId });
  if (scope.boardId) query.set('boardId', scope.boardId);
  if (scope.timeZone) query.set('timeZone', scope.timeZone);
  const raw = dropNulls(await request<unknown>(`/api/v1/ai/project-home?${query}`, { signal }));
  if (!isObject(raw) || typeof raw.overdue !== 'number') throw malformed();
  return {
    gitKnown: raw.gitKnown !== false,
    overdue: count(raw.overdue),
    ciFailing: count(raw.ciFailing),
    blocked: count(raw.blocked),
    unassigned: count(raw.unassigned),
    changes: changes(raw.changes),
  };
}

/** Any failure means the feature is off, so the previous chat panel is shown. */
export async function fetchAiFeatures(request: ApiRequest, signal?: AbortSignal): Promise<AiFeatures> {
  try {
    const raw = await request<unknown>('/api/v1/ai/features', { signal });
    return {
      projectAsk: isObject(raw) && raw.projectAsk === true,
      taskHelp: isObject(raw) && raw.taskHelp === true,
      planning: isObject(raw) && raw.planning === true,
    };
  } catch {
    return { projectAsk: false, taskHelp: false, planning: false };
  }
}
