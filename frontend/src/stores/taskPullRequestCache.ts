import { create } from 'zustand';
import type { ApiRequest } from '../api/boardApi';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { readPullRequestDetails, readPullRequestPage, type TaskPullRequestDetails, type TaskPullRequestPage } from '../api/taskPullRequestApi';
import { ApiError } from '../types/board';

const TTL_MS = 60_000;
const MAX_TASKS = 50;

interface TaskKey {
  id: string;
  workspaceId: string;
  taskId: string;
  boardId: string;
}

interface Entry<T> {
  data?: T;
  error?: unknown;
  pending?: AbortController;
  expiresAt: number;
  retryAt?: number;
}

interface TaskEntries {
  key: TaskKey;
  revision: number;
  pages: Map<number, Entry<TaskPullRequestPage>>;
  details: Map<string, Entry<DetailSnapshot>>;
  accessError?: unknown;
}

interface DetailSnapshot {
  result: TaskPullRequestDetails;
  reviewsExpireAt: number;
  checksExpireAt: number;
  reviewsNeedRetry: boolean;
  checksNeedRetry: boolean;
}

export const useTaskPullRequestCache = create<{ tasks: Map<string, TaskEntries> }>(() => ({ tasks: new Map() }));

export function getTaskPullRequestKey(generation: number, userId: string, workspaceId: string, taskId: string, boardId: string): TaskKey {
  return { id: JSON.stringify([generation, userId, workspaceId, taskId]), workspaceId, taskId, boardId };
}

function cancel(task: TaskEntries) {
  for (const entry of task.pages.values()) entry.pending?.abort();
  for (const entry of task.details.values()) entry.pending?.abort();
}

function rateLimitedEntries<K, T>(entries: Map<K, Entry<T>>): Map<K, Entry<T>> {
  const now = Date.now();
  const cooldowns = new Map<K, Entry<T>>();
  for (const [id, { error, retryAt }] of entries) {
    if (retryAt !== undefined && retryAt > now) cooldowns.set(id, { error, retryAt, expiresAt: 0 });
  }
  return cooldowns;
}

export function clearTaskPullRequests() {
  for (const task of useTaskPullRequestCache.getState().tasks.values()) cancel(task);
  useTaskPullRequestCache.setState({ tasks: new Map() });
}

function removeMatching(matches: (task: TaskEntries) => boolean, accessError?: unknown) {
  const tasks = new Map(useTaskPullRequestCache.getState().tasks);
  for (const [id, task] of tasks) {
    if (!matches(task)) continue;
    cancel(task);
    if (accessError) {
      tasks.set(id, { ...task, pages: new Map(), details: new Map(), accessError });
    } else {
      tasks.delete(id);
    }
  }
  useTaskPullRequestCache.setState({ tasks });
}

export function removeTaskPullRequests(workspaceId: string, taskId: string) {
  removeMatching(({ key }) => key.workspaceId === workspaceId && key.taskId === taskId);
}

export function removeWorkspacePullRequests(workspaceId: string) {
  removeMatching(({ key }) => key.workspaceId === workspaceId);
}

export function removeBoardPullRequests(boardId: string) {
  removeMatching(({ key }) => key.boardId === boardId);
}

export function removePullRequestsForBoardAccessLoss(boardId: string, knownWorkspaceId?: string) {
  const workspaces = new Set(knownWorkspaceId ? [knownWorkspaceId] : []);
  for (const { key } of useTaskPullRequestCache.getState().tasks.values()) {
    if (key.boardId === boardId) workspaces.add(key.workspaceId);
  }
  removeMatching(({ key }) => workspaces.has(key.workspaceId));
}

export function retainWorkspacePullRequests(workspaceIds: ReadonlySet<string>) {
  removeMatching(({ key }) => !workspaceIds.has(key.workspaceId));
}

export function invalidateTaskPullRequests(workspaceId: string, taskId: string) {
  const tasks = new Map(useTaskPullRequestCache.getState().tasks);
  for (const [id, task] of tasks) {
    if (task.key.workspaceId !== workspaceId || task.key.taskId !== taskId || task.accessError) continue;
    cancel(task);
    tasks.set(id, {
      ...task,
      revision: task.revision + 1,
      pages: rateLimitedEntries(task.pages),
      details: rateLimitedEntries(task.details),
    });
  }
  useTaskPullRequestCache.setState({ tasks });
}

function touch(key: TaskKey, reauthorize: boolean): TaskEntries {
  const tasks = new Map(useTaskPullRequestCache.getState().tasks);
  const previous = tasks.get(key.id);
  const boardChanged = previous && previous.key.boardId !== key.boardId;
  if (boardChanged) cancel(previous);
  const task = previous && !boardChanged && !(reauthorize && previous.accessError)
    ? previous : { key, revision: previous?.revision ?? 0, pages: new Map(), details: new Map() };
  tasks.delete(key.id);
  tasks.set(key.id, task);
  if (tasks.size > MAX_TASKS) {
    const oldest = tasks.entries().next().value;
    if (oldest) {
      cancel(oldest[1]);
      tasks.delete(oldest[0]);
    }
  }
  useTaskPullRequestCache.setState({ tasks });
  return task;
}

function publish() {
  useTaskPullRequestCache.setState((state) => ({ tasks: new Map(state.tasks) }));
}

async function load<T, Raw, EntryId>(
  key: TaskKey,
  id: EntryId,
  entriesFor: (task: TaskEntries) => Map<EntryId, Entry<T>>,
  read: (signal: AbortSignal) => Promise<Raw>,
  complete: (data: Raw, previous: Entry<T> | undefined, now: number) => Entry<T>,
  retry: boolean,
  reauthorize = false,
  retainOnError?: (data: T, now: number) => T | undefined,
): Promise<void> {
  const task = touch(key, reauthorize);
  if (task.accessError) return;
  const entries = entriesFor(task);
  const previous = entries.get(id);
  const now = Date.now();
  if (previous?.pending || (previous?.retryAt && previous.retryAt > now)
    || (!retry && previous && previous.expiresAt > now)) return;

  const controller = new AbortController();
  const pending = {
    data: previous?.data && retainOnError ? retainOnError(previous.data, now) : undefined,
    pending: controller,
    expiresAt: 0,
  };
  entries.set(id, pending);
  publish();
  const current = () => !controller.signal.aborted
    && useTaskPullRequestCache.getState().tasks.get(key.id) === task && entries.get(id) === pending;
  try {
    const data = await read(controller.signal);
    if (!current()) return;
    entries.set(id, complete(data, previous, Date.now()));
  } catch (error) {
    if (!current()) return;
    const code = problemCode(error);
    if (code === 'WORKSPACE_NOT_FOUND' || code === 'TASK_NOT_FOUND') {
      removeMatching(({ key: scoped }) => scoped.workspaceId === key.workspaceId
        && (code === 'WORKSPACE_NOT_FOUND' || scoped.taskId === key.taskId), error);
      return;
    }
    const wait = retryAfterSeconds(error);
    const retryable = !(error instanceof ApiError) || error.status === 0 || error.status === 429 || error.status >= 500;
    const completedAt = Date.now();
    const data = retryable && previous?.data && retainOnError ? retainOnError(previous.data, completedAt) : undefined;
    entries.set(id, { data, error, expiresAt: 0, retryAt: wait ? completedAt + wait * 1000 : undefined });
  }
  publish();
}

export function loadPullRequestPage(key: TaskKey, page: number, request: ApiRequest, retry = false) {
  return load(key, page, (task) => task.pages,
    (signal) => readPullRequestPage(request, key.workspaceId, key.taskId, page, signal),
    (data, _, now) => ({ data, expiresAt: now + TTL_MS }), retry, true);
}

export function loadPullRequestDetails(key: TaskKey, prId: string, request: ApiRequest, retry = false) {
  return load(key, prId, (task) => task.details,
    (signal) => readPullRequestDetails(request, key.workspaceId, key.taskId, prId, signal),
    mergeDetails, retry, false, freshDetails);
}

function freshDetails(snapshot: DetailSnapshot, now: number): DetailSnapshot {
  const { result, reviewsExpireAt, checksExpireAt } = snapshot;
  const expiredReviews = reviewsExpireAt !== 0 && reviewsExpireAt <= now;
  const expiredChecks = checksExpireAt !== 0 && checksExpireAt <= now;
  if (!expiredReviews && !expiredChecks) return snapshot;
  return {
    result: {
      ...result,
      reviewAvailability: expiredReviews ? 'UNAVAILABLE' : result.reviewAvailability,
      reviewers: expiredReviews ? [] : result.reviewers,
      checksAvailability: expiredChecks ? 'UNAVAILABLE' : result.checksAvailability,
      checks: expiredChecks ? [] : result.checks,
    },
    reviewsExpireAt: expiredReviews ? 0 : reviewsExpireAt,
    checksExpireAt: expiredChecks ? 0 : checksExpireAt,
    reviewsNeedRetry: snapshot.reviewsNeedRetry || expiredReviews,
    checksNeedRetry: snapshot.checksNeedRetry || expiredChecks,
  };
}

export function visiblePullRequestDetails(entry: Entry<DetailSnapshot> | undefined, now: number) {
  return entry?.data && freshDetails(entry.data, now).result;
}

export function nextPullRequestDetailsExpiry(entry: Entry<DetailSnapshot> | undefined, now: number) {
  const deadlines = [entry?.data?.reviewsExpireAt ?? 0, entry?.data?.checksExpireAt ?? 0].filter((at) => at > now);
  return deadlines.length ? Math.min(...deadlines) : null;
}

function mergeDetails(result: TaskPullRequestDetails, previous: Entry<DetailSnapshot> | undefined, now: number) {
  const old = previous?.data;
  const headUnavailable = result.headSha === null
    && result.reviewAvailability === 'UNAVAILABLE' && result.checksAvailability === 'UNAVAILABLE';
  const canRetain = old && old.result.headSha !== null && (headUnavailable || result.headSha === old.result.headSha);
  const keepReviews = canRetain && old.reviewsExpireAt > now && old.result.reviewAvailability === 'AVAILABLE'
    && result.reviewAvailability === 'UNAVAILABLE';
  const keepChecks = canRetain && old.checksExpireAt > now && old.result.checksAvailability === 'AVAILABLE'
    && result.checksAvailability === 'UNAVAILABLE';
  const reviewsExpireAt = keepReviews ? old.reviewsExpireAt : result.reviewAvailability === 'UNAVAILABLE' ? 0 : now + TTL_MS;
  const checksExpireAt = keepChecks ? old.checksExpireAt : result.checksAvailability === 'UNAVAILABLE' ? 0 : now + TTL_MS;
  const data = {
    result: {
      ...result,
      headSha: keepReviews || keepChecks ? old.result.headSha : result.headSha,
      reviewAvailability: keepReviews ? old.result.reviewAvailability : result.reviewAvailability,
      reviewers: keepReviews ? old.result.reviewers : result.reviewers,
      checksAvailability: keepChecks ? old.result.checksAvailability : result.checksAvailability,
      checks: keepChecks ? old.result.checks : result.checks,
    },
    reviewsExpireAt,
    checksExpireAt,
    reviewsNeedRetry: result.reviewAvailability === 'UNAVAILABLE',
    checksNeedRetry: result.checksAvailability === 'UNAVAILABLE',
  };
  const deadlines = [reviewsExpireAt, checksExpireAt].filter(Boolean);
  return { data, expiresAt: !headUnavailable && deadlines.length ? Math.min(...deadlines) : 0 };
}
