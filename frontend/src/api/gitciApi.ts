import type { ApiRequest } from './boardApi';
import { mapWithConcurrency } from '../board/boardSyncCoordinator';
import { translate } from '../i18n/translate';
import { ApiError } from '../types/board';
import {
  isGitCiId,
  parseCiFailureClusterPage,
  parseCiFailureGroupPage,
  parseCiTeamFix,
  parseCiTeamFixState,
  parseTaskCiStatus,
  type CiFailureGroupPage,
  type CiFix,
  type CiTeamFixState,
  type TaskCiStatus,
  parseCiFailureClusterSubmission,
  parseCreatedGitHubRepository,
  parseGitHubRepositoryCheck,
  parseGitHubRepositoryList,
  parseRotatedGitHubRepositorySecret,
  parseTaskGitActivity,
  parseTaskGitSummaryBatch,
  type CiFailureClusterPage,
  type CiFailureClusterRequest,
  type CiFailureClusterScope,
  type CiFailureClusterSubmission,
  type CreatedGitHubRepository,
  type GitHubRepositoryCheck,
  type GitHubRepositoryConnection,
  type RotatedGitHubRepositorySecret,
  type TaskGitActivityResponse,
  type TaskGitSummary,
} from '../types/gitci';

export const GIT_SUMMARY_BATCH_SIZE = 50;
const GIT_SUMMARY_CONCURRENCY = 3;
const CI_FAILURE_CLUSTER_PAGE_SIZE = 20;
export const CI_FAILURE_CLUSTER_MAX_PAGE = 10_000;

export function chunkTaskIds(taskIds: readonly string[], chunkSize = GIT_SUMMARY_BATCH_SIZE): string[][] {
  const unique = [...new Set(taskIds.filter((id) => id.trim().length > 0))];
  const chunks: string[][] = [];
  for (let i = 0; i < unique.length; i += chunkSize) {
    chunks.push(unique.slice(i, i + chunkSize));
  }
  return chunks;
}

/**
 * Fetches Git & CI badge summaries for an arbitrary list of task IDs using bounded
 * idempotent GET chunks (<= 50 UUIDs per request, concurrency 3) so AuthProvider's
 * single-flight 401 refresh + retry applies automatically.
 */
export async function fetchTaskGitSummaries(
  request: ApiRequest,
  workspaceId: string,
  taskIds: readonly string[],
  signal?: AbortSignal,
): Promise<Map<string, TaskGitSummary>> {
  const chunks = chunkTaskIds(taskIds, GIT_SUMMARY_BATCH_SIZE);
  const result = new Map<string, TaskGitSummary>();
  if (!workspaceId || chunks.length === 0) return result;

  await mapWithConcurrency(chunks, GIT_SUMMARY_CONCURRENCY, async (chunk) => {
    if (signal?.aborted) return;
    const query = encodeURIComponent(chunk.join(','));
    const raw = await request<unknown>(
      `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/task-summaries?taskIds=${query}`,
      { signal },
    );
    if (signal?.aborted) return;
    for (const item of parseTaskGitSummaryBatch(raw, workspaceId)) {
      result.set(item.taskId, item);
    }
  });
  return result;
}

/** Fetches the bounded read-only commit/PR/CI breakdown for a single task modal. */
export async function fetchTaskGitActivity(
  request: ApiRequest,
  workspaceId: string,
  taskId: string,
  signal?: AbortSignal,
  commitsLimit = 20,
): Promise<TaskGitActivityResponse | null> {
  if (!workspaceId || !taskId) return null;
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/tasks/${encodeURIComponent(taskId)}/activity?commitsLimit=${commitsLimit}&prsLimit=20&ciRunsLimit=10`,
    { signal },
  );
  return parseTaskGitActivity(raw, workspaceId, taskId);
}

export async function fetchCiFailureClusters(
  request: ApiRequest,
  { workspaceId, repositoryId }: CiFailureClusterScope,
  page: number,
  signal?: AbortSignal,
): Promise<CiFailureClusterPage> {
  if (!isGitCiId(workspaceId) || !isGitCiId(repositoryId) ||
      !Number.isInteger(page) || page < 0 || page > CI_FAILURE_CLUSTER_MAX_PAGE) {
    throw new Error('Invalid CI failure cluster query.');
  }
  const query = new URLSearchParams({
    workspaceId,
    repositoryId,
    page: String(page),
    size: String(CI_FAILURE_CLUSTER_PAGE_SIZE),
  });
  const raw = await request<unknown>('/api/v1/gitci/failures/clusters?' + query, { signal });
  const parsed = parseCiFailureClusterPage(raw, CI_FAILURE_CLUSTER_PAGE_SIZE);
  if (!parsed) throw new Error('The server returned an invalid CI failure cluster page.');
  return parsed;
}

export async function submitCiFailureCluster(
  request: ApiRequest,
  { workspaceId, repositoryId, failureId }: CiFailureClusterRequest,
  signal?: AbortSignal,
): Promise<CiFailureClusterSubmission> {
  if (!isGitCiId(workspaceId) || !isGitCiId(repositoryId) || !isGitCiId(failureId)) {
    throw new Error('Invalid CI failure cluster submission.');
  }
  const raw = await request<unknown>('/api/v1/gitci/failures/cluster', {
    method: 'POST',
    body: JSON.stringify({ workspaceId, repositoryId, failureId }),
    signal,
  });
  const parsed = parseCiFailureClusterSubmission(raw, failureId);
  if (!parsed) throw new Error('The server returned an invalid CI failure cluster submission.');
  return parsed;
}

/** Registers a self-serve GitHub connection; the response carries the one-time secret. */
export async function registerGitHubRepository(
  request: ApiRequest,
  workspaceId: string,
  input: { repository: string; boardId: string },
  signal?: AbortSignal,
): Promise<CreatedGitHubRepository> {
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories`,
    {
      method: 'POST',
      body: JSON.stringify({ repository: input.repository.trim(), boardId: input.boardId }),
      signal,
    },
  );
  const parsed = parseCreatedGitHubRepository(raw);
  if (!parsed) throw new Error('The server returned an invalid repository connection.');
  return parsed;
}

/** Secret-free connection list with status and recent delivery health. */
export async function fetchGitHubRepositories(
  request: ApiRequest,
  workspaceId: string,
  signal?: AbortSignal,
): Promise<GitHubRepositoryConnection[]> {
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories`,
    { signal },
  );
  return parseGitHubRepositoryList(raw);
}

/** Rotates the connection secret; the previous secret remains valid for a bounded overlap. */
export async function rotateGitHubRepositorySecret(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  signal?: AbortSignal,
): Promise<RotatedGitHubRepositorySecret> {
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories/${encodeURIComponent(repositoryId)}/rotate-secret`,
    { method: 'POST', signal },
  );
  const parsed = parseRotatedGitHubRepositorySecret(raw);
  if (!parsed) throw new Error('The server returned an invalid rotated secret.');
  return parsed;
}

/** Owner only. Checks the server setup, the stored secret and the latest delivery; it cannot trigger one. */
export async function testGitHubRepository(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  signal?: AbortSignal,
): Promise<GitHubRepositoryCheck> {
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories/${encodeURIComponent(repositoryId)}/test`,
    { method: 'POST', signal },
  );
  const parsed = parseGitHubRepositoryCheck(raw);
  if (!parsed || parsed.repositoryId !== repositoryId) throw new Error('The server returned an invalid connection check.');
  return parsed;
}

/** Owner only. Erases the secrets and stops deliveries; commits, pull requests and CI history stay on tasks. */
export async function disconnectGitHubRepository(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  signal?: AbortSignal,
): Promise<void> {
  await request<void>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories/${encodeURIComponent(repositoryId)}`,
    { method: 'DELETE', signal },
  );
}

const workspacePath = (workspaceId: string) => `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}`;

function valid<T>(value: T | null): T {
  // Status 0 keeps the retry affordance: nothing is known to have been written.
  if (value === null) throw new ApiError(translate('apiGitCi.badCiAnswer'), 0);
  return value;
}

/** How CI stands for a task. */
export async function fetchTaskCiStatus(request: ApiRequest, workspaceId: string, taskId: string, signal?: AbortSignal): Promise<TaskCiStatus> {
  return valid(parseTaskCiStatus(await request<unknown>(
    `${workspacePath(workspaceId)}/tasks/${encodeURIComponent(taskId)}/ci-status`, { signal })));
}

/** Ends the question "save the fix?" for everybody. */
export async function dismissCiFixPrompt(request: ApiRequest, workspaceId: string, failureId: string, signal?: AbortSignal): Promise<void> {
  await request<void>(`${workspacePath(workspaceId)}/failures/${encodeURIComponent(failureId)}/fix-prompt/dismissal`,
    { method: 'POST', signal });
}

export async function fetchCiFailureGroups(
  request: ApiRequest, workspaceId: string, boardId: string, state: 'FAILING' | 'FIXED', page = 0, size = 20, signal?: AbortSignal,
): Promise<CiFailureGroupPage> {
  const query = new URLSearchParams({ state, page: String(page), size: String(size) });
  return valid(parseCiFailureGroupPage(await request<unknown>(
    `${workspacePath(workspaceId)}/boards/${encodeURIComponent(boardId)}/failure-groups?${query}`, { signal })));
}

const teamFixPath = (workspaceId: string, failureId: string) =>
  `${workspacePath(workspaceId)}/failures/${encodeURIComponent(failureId)}/resolution`;

export async function fetchCiTeamFix(request: ApiRequest, workspaceId: string, failureId: string, signal?: AbortSignal): Promise<CiTeamFixState> {
  return valid(parseCiTeamFixState(await request<unknown>(teamFixPath(workspaceId, failureId), { signal })));
}

export interface CiTeamFixInput {
  sign?: string;
  cause?: string;
  summary: string;
  reference?: string;
  /** The version that the person has read; absent when the group had no fix. */
  version?: number;
}

/** Saves the fix without approval. */
export async function saveCiTeamFix(
  request: ApiRequest, workspaceId: string, failureId: string, input: CiTeamFixInput, signal?: AbortSignal,
): Promise<CiFix> {
  return valid(parseCiTeamFix(await request<unknown>(teamFixPath(workspaceId, failureId),
    { method: 'PUT', body: JSON.stringify(input), signal })));
}

export async function deleteCiTeamFix(
  request: ApiRequest, workspaceId: string, failureId: string, version: number, signal?: AbortSignal,
): Promise<void> {
  await request<void>(`${teamFixPath(workspaceId, failureId)}?version=${version}`, { method: 'DELETE', signal });
}
