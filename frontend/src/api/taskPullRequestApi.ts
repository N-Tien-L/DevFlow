import type { ApiRequest } from './boardApi';

export interface LinkedPullRequest {
  id: string;
  prNumber: number;
  title: string;
  status: string;
  repositoryName: string;
  url: string | null;
}

export interface TaskPullRequestPage {
  workspaceId: string;
  taskId: string;
  page: number;
  hasMore: boolean;
  pullRequests: LinkedPullRequest[];
}

export type Availability = 'AVAILABLE' | 'NOT_CONFIGURED' | 'UNAVAILABLE';
export type ReviewState = 'APPROVED' | 'CHANGES_REQUESTED' | 'PENDING';

export interface PullRequestCheck {
  id: string;
  name: string;
  status: string;
  conclusion: string | null;
  durationMillis: number | null;
  logUrl: string | null;
  checkUrl: string | null;
}

export interface TaskPullRequestDetails {
  workspaceId: string;
  taskId: string;
  prId: string;
  headSha: string | null;
  reviewAvailability: Availability;
  checksAvailability: Availability;
  reviewers: { login: string; state: ReviewState }[];
  checks: PullRequestCheck[];
}

const availability = (value: unknown) => value === 'AVAILABLE' || value === 'NOT_CONFIGURED' || value === 'UNAVAILABLE';
const reviewState = (value: unknown) => value === 'APPROVED' || value === 'CHANGES_REQUESTED' || value === 'PENDING';
const nullableString = (value: unknown) => value === null || typeof value === 'string';
const object = (value: unknown): value is Record<string, unknown> => typeof value === 'object' && value !== null;

function taskPath(workspaceId: string, taskId: string) {
  return `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/tasks/${encodeURIComponent(taskId)}`;
}

export async function readPullRequestPage(
  request: ApiRequest, workspaceId: string, taskId: string, page: number, signal: AbortSignal,
): Promise<TaskPullRequestPage> {
  const raw = await request<unknown>(`${taskPath(workspaceId, taskId)}/pull-request?page=${page}`, { signal });
  if (!object(raw) || raw.workspaceId !== workspaceId || raw.taskId !== taskId || raw.page !== page
    || typeof raw.hasMore !== 'boolean' || !Array.isArray(raw.pullRequests) || raw.pullRequests.length > 20
    || !raw.pullRequests.every((row: unknown) => object(row) && typeof row.id === 'string'
      && typeof row.prNumber === 'number' && Number.isSafeInteger(row.prNumber) && row.prNumber > 0
      && typeof row.title === 'string' && typeof row.status === 'string'
      && typeof row.repositoryName === 'string' && nullableString(row.url))) {
    throw new Error('Phản hồi danh sách Pull Request không hợp lệ.');
  }
  return raw as unknown as TaskPullRequestPage;
}

export async function readPullRequestDetails(
  request: ApiRequest, workspaceId: string, taskId: string, prId: string, signal: AbortSignal,
): Promise<TaskPullRequestDetails> {
  const raw = await request<unknown>(
    `${taskPath(workspaceId, taskId)}/pull-requests/${encodeURIComponent(prId)}/checks`, { signal },
  );
  if (!object(raw) || raw.workspaceId !== workspaceId || raw.taskId !== taskId || raw.prId !== prId
    || !nullableString(raw.headSha) || !availability(raw.reviewAvailability) || !availability(raw.checksAvailability)
    || !Array.isArray(raw.reviewers) || raw.reviewers.length > 1000
    || !raw.reviewers.every((row: unknown) => object(row) && typeof row.login === 'string' && reviewState(row.state))
    || !Array.isArray(raw.checks) || raw.checks.length > 500 || !raw.checks.every((row: unknown) => object(row)
      && typeof row.id === 'string' && /^[1-9][0-9]{0,18}$/.test(row.id)
      && typeof row.name === 'string' && typeof row.status === 'string' && nullableString(row.conclusion)
      && (row.durationMillis === null || (typeof row.durationMillis === 'number'
        && Number.isSafeInteger(row.durationMillis) && row.durationMillis >= 0))
      && nullableString(row.logUrl) && nullableString(row.checkUrl))) {
    throw new Error('Phản hồi chi tiết Pull Request không hợp lệ.');
  }
  return raw as unknown as TaskPullRequestDetails;
}

/** Compare the original strings so default ports, escapes and traversal never normalize into a match. */
export function scopedGitHubCheckLink(
  url: string | null, pr: LinkedPullRequest, checkId: string, kind: 'job' | 'check',
): string | null {
  if (!url || url.trim() !== url || !pr.url || pr.url.trim() !== pr.url) return null;
  const base = pr.url && /^https:\/\/github\.com\/([a-z0-9_.-]+)\/([a-z0-9_.-]+)\/pull\/([1-9][0-9]*)$/i.exec(pr.url);
  const parts = url && /^https:\/\/github\.com\/([a-z0-9_.-]+)\/([a-z0-9_.-]+)(\/[^\s]*)$/i.exec(url);
  if (!base || !parts || !/^[1-9][0-9]{0,18}$/.test(checkId) || base[3] !== String(pr.prNumber)
    || ['.', '..'].includes(base[1]) || ['.', '..'].includes(base[2])
    || base[1].toLowerCase() !== parts[1].toLowerCase() || base[2].toLowerCase() !== parts[2].toLowerCase()) return null;
  const path = parts[3];
  if (kind === 'check') return path === `/runs/${checkId}` ? url : null;
  const job = /^(?:\/actions\/runs\/[1-9][0-9]{0,18}\/job\/|\/runs\/[1-9][0-9]{0,18}\/jobs\/)([1-9][0-9]{0,18})$/.exec(path);
  return job?.[1] === checkId ? url : null;
}
