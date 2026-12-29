import { translate } from '../i18n/translate';

export const PULL_REQUEST_STATUSES = ['OPEN', 'MERGED', 'CLOSED'] as const;
export type PullRequestStatus = typeof PULL_REQUEST_STATUSES[number];

export const CI_STATUSES = [
  'PENDING',
  'RUNNING',
  'SUCCESS',
  'FAILED',
  'CANCELLED',
  'SKIPPED',
  'TIMED_OUT',
  'ACTION_REQUIRED',
  'NEUTRAL',
  'STALE',
  'UNKNOWN',
] as const;
export type CiStatus = typeof CI_STATUSES[number];

export interface TaskGitCommitSummary {
  sha: string;
  shortSha: string;
  messagePreview: string;
  url: string | null;
  committedAt: string;
  repositoryName: string;
}

export interface TaskGitPrSummary {
  prNumber: number;
  title: string;
  status: PullRequestStatus;
  url: string | null;
  sourceBranch: string;
  updatedAt: string;
  repositoryName: string;
}

export interface TaskGitCiSummary {
  status: CiStatus;
  providerConclusion: string | null;
  failedRunCount: number;
  runId: string;
  runAttempt: number;
  commitSha: string;
  repositoryName: string;
  url: string | null;
  finishedAt: string | null;
  staleForLatestCommit: boolean;
}

export interface TaskGitSummary {
  taskId: string;
  commitCount: number;
  latestCommit: TaskGitCommitSummary | null;
  prCount: number;
  openPrCount: number;
  primaryPr: TaskGitPrSummary | null;
  ci: TaskGitCiSummary | null;
}

export interface TaskGitCiRunItem {
  status: CiStatus;
  providerConclusion: string | null;
  runId: string;
  runAttempt: number;
  commitSha: string;
  repositoryId: string | null;
  repositoryName: string;
  failureId: string | null;
  url: string | null;
  startedAt: string | null;
  finishedAt: string | null;
}

export interface TaskGitActivityResponse {
  workspaceId: string;
  taskId: string;
  summary: TaskGitSummary | null;
  totalCommits: number;
  commits: TaskGitCommitSummary[];
  totalPullRequests: number;
  pullRequests: TaskGitPrSummary[];
  totalCiRuns: number;
  ciRuns: TaskGitCiRunItem[];
}

export interface CiFailureClusterScope {
  workspaceId: string;
  repositoryId: string;
}

export interface CiFailureClusterRequest extends CiFailureClusterScope {
  failureId: string;
}

export type CiFailureMatchMethod = 'SEED' | 'STACK_HASH' | 'VECTOR';

interface CiFailureMatch {
  method: CiFailureMatchMethod;
  similarity: number | null;
}

interface CiFailureClusterAttempt extends CiFailureMatch {
  failureId: string;
  runId: string;
  runAttempt: number;
  occurredAt: string;
}

export interface CiFailureClusterItem extends CiFailureMatch {
  clusterId: string;
  label: string;
  count: number;
  latestAt: string;
  attempts: CiFailureClusterAttempt[];
}

export interface CiFailureClusterPage {
  items: CiFailureClusterItem[];
  hasNext: boolean;
}

export type CiFailureClusterSubmission =
  | { status: 'PENDING'; failureId: string }
  | ({ status: 'ASSIGNED'; failureId: string; clusterId: string } & CiFailureMatch);

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const UTC_INSTANT_RE = /^\d{4}-\d{2}-\d{2}T(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d{1,9})?Z$/;
const SAFE_FAILURE_LABEL_RE = /^(?:(?:[A-Za-z_$][\w$]{0,63}\.){0,8}(?:[A-Za-z_$][\w$]{0,63})?(?:Exception|Error)|TS\d{4,5}|CS\d{4}|E\d{4}|ENOENT|EACCES|EPERM|ECONNREFUSED|ETIMEDOUT|EADDRINUSE|ENOSPC)$/;
const SAFE_GITHUB_PATH_RE =
  /^\/([A-Za-z0-9_.-]+)\/([A-Za-z0-9_.-]+)\/(commit\/([0-9a-f]{40}|[0-9a-f]{64})|pull\/[1-9][0-9]*|actions\/runs\/[1-9][0-9]*\/attempts\/[1-9][0-9]*)$/;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function isGitCiId(value: unknown): value is string {
  return typeof value === 'string' && value.length === 36 && UUID_RE.test(value);
}

function isUtcInstant(value: unknown): value is string {
  if (typeof value !== 'string' || !UTC_INSTANT_RE.test(value) || !value.endsWith('Z')) return false;
  const time = Date.parse(value);
  return Number.isFinite(time) && new Date(time).toISOString().slice(0, 10) === value.slice(0, 10);
}

function isNonNegativeInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value >= 0;
}

function isPositiveInt(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && value > 0;
}

function isPullRequestStatus(value: unknown): value is PullRequestStatus {
  return typeof value === 'string' && PULL_REQUEST_STATUSES.includes(value as PullRequestStatus);
}

function isCiStatus(value: unknown): value is CiStatus {
  return typeof value === 'string' && CI_STATUSES.includes(value as CiStatus);
}

/**
 * Defense-in-depth client allowlist ensuring external badge links strictly target
 * HTTPS github.com commit, PR, or Actions run-attempt paths without credentials or queries.
 */
export function isSafeGitHubUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 2048) return false;
  let parsed: URL;
  try {
    parsed = new URL(raw);
  } catch {
    return false;
  }
  if (
    parsed.protocol !== 'https:' ||
    parsed.hostname.toLowerCase() !== 'github.com' ||
    parsed.port !== '' ||
    parsed.username !== '' ||
    parsed.password !== '' ||
    parsed.search !== '' ||
    parsed.hash !== ''
  ) {
    return false;
  }
  const match = SAFE_GITHUB_PATH_RE.exec(parsed.pathname);
  if (!match) return false;
  const [, owner, repo] = match;
  if (owner === '.' || owner === '..' || repo === '.' || repo === '..') return false;
  return true;
}

export function hasGitOrCiActivity(summary: TaskGitSummary | undefined): boolean {
  return Boolean(summary && (summary.commitCount > 0 || summary.prCount > 0 || summary.ci !== null));
}

function parseCommit(raw: unknown): TaskGitCommitSummary | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.sha !== 'string' ||
    typeof raw.shortSha !== 'string' ||
    typeof raw.messagePreview !== 'string' ||
    typeof raw.committedAt !== 'string' ||
    typeof raw.repositoryName !== 'string'
  ) {
    return null;
  }
  return {
    sha: raw.sha,
    shortSha: raw.shortSha,
    messagePreview: raw.messagePreview,
    url: isSafeGitHubUrl(raw.url) ? raw.url : null,
    committedAt: raw.committedAt,
    repositoryName: raw.repositoryName,
  };
}

function parsePr(raw: unknown): TaskGitPrSummary | null {
  if (!isRecord(raw)) return null;
  if (
    !isPositiveInt(raw.prNumber) ||
    typeof raw.title !== 'string' ||
    !isPullRequestStatus(raw.status) ||
    typeof raw.sourceBranch !== 'string' ||
    typeof raw.updatedAt !== 'string' ||
    typeof raw.repositoryName !== 'string'
  ) {
    return null;
  }
  return {
    prNumber: raw.prNumber,
    title: raw.title,
    status: raw.status,
    url: isSafeGitHubUrl(raw.url) ? raw.url : null,
    sourceBranch: raw.sourceBranch,
    updatedAt: raw.updatedAt,
    repositoryName: raw.repositoryName,
  };
}

function parseCi(raw: unknown): TaskGitCiSummary | null {
  if (!isRecord(raw)) return null;
  if (
    !isCiStatus(raw.status) ||
    !isNonNegativeInt(raw.failedRunCount) ||
    typeof raw.runId !== 'string' ||
    !isPositiveInt(raw.runAttempt) ||
    typeof raw.commitSha !== 'string' ||
    typeof raw.repositoryName !== 'string' ||
    typeof raw.staleForLatestCommit !== 'boolean'
  ) {
    return null;
  }
  return {
    status: raw.status,
    providerConclusion: typeof raw.providerConclusion === 'string' ? raw.providerConclusion : null,
    failedRunCount: raw.failedRunCount,
    runId: raw.runId,
    runAttempt: raw.runAttempt,
    commitSha: raw.commitSha,
    repositoryName: raw.repositoryName,
    url: isSafeGitHubUrl(raw.url) ? raw.url : null,
    finishedAt: typeof raw.finishedAt === 'string' ? raw.finishedAt : null,
    staleForLatestCommit: raw.staleForLatestCommit,
  };
}

function parseCiRunItem(raw: unknown): TaskGitCiRunItem | null {
  if (!isRecord(raw)) return null;
  if (
    !isCiStatus(raw.status) ||
    typeof raw.runId !== 'string' ||
    !isPositiveInt(raw.runAttempt) ||
    typeof raw.commitSha !== 'string' ||
    typeof raw.repositoryName !== 'string'
  ) {
    return null;
  }
  // Preserve activity from servers and cached payloads that predate cluster IDs.
  const repositoryId = isGitCiId(raw.repositoryId) ? raw.repositoryId : null;
  return {
    status: raw.status,
    providerConclusion: typeof raw.providerConclusion === 'string' ? raw.providerConclusion : null,
    runId: raw.runId,
    runAttempt: raw.runAttempt,
    commitSha: raw.commitSha,
    repositoryId,
    repositoryName: raw.repositoryName,
    failureId: repositoryId && isGitCiId(raw.failureId) ? raw.failureId : null,
    url: isSafeGitHubUrl(raw.url) ? raw.url : null,
    startedAt: typeof raw.startedAt === 'string' ? raw.startedAt : null,
    finishedAt: typeof raw.finishedAt === 'string' ? raw.finishedAt : null,
  };
}

function parseCiFailureMatch(raw: Record<string, unknown>): CiFailureMatch | null {
  const { method, similarity } = raw;
  if (method === 'VECTOR') {
    if (typeof similarity !== 'number' || !Number.isFinite(similarity) || similarity < -1 || similarity > 1) return null;
    return { method, similarity };
  }
  if ((method === 'SEED' || method === 'STACK_HASH') && similarity === null) return { method, similarity: null };
  return null;
}

function parseCiFailureClusterAttempt(raw: unknown): CiFailureClusterAttempt | null {
  if (!isRecord(raw)) return null;
  const { failureId, runId, runAttempt, occurredAt } = raw;
  const match = parseCiFailureMatch(raw);
  if (
    !match || !isGitCiId(failureId) ||
    typeof runId !== 'string' || !/^[1-9]\d{0,19}$/.test(runId) || runId.trim() !== runId ||
    !isPositiveInt(runAttempt) || !Number.isSafeInteger(runAttempt) ||
    !isUtcInstant(occurredAt)
  ) return null;
  return { failureId, runId, runAttempt, occurredAt, ...match };
}

function parseCiFailureClusterItem(raw: unknown): CiFailureClusterItem | null {
  if (!isRecord(raw)) return null;
  const { clusterId, label, count, latestAt, attempts } = raw;
  const match = parseCiFailureMatch(raw);
  if (
    !match || !isGitCiId(clusterId) || typeof label !== 'string' ||
    !isPositiveInt(count) || !Number.isSafeInteger(count) || !isUtcInstant(latestAt) ||
    !Array.isArray(attempts) || attempts.length > 5 || attempts.length > count
  ) return null;
  const related: CiFailureClusterAttempt[] = [];
  for (const attempt of attempts) {
    const parsed = parseCiFailureClusterAttempt(attempt);
    if (!parsed) return null;
    related.push(parsed);
  }
  return {
    clusterId, count, latestAt,
    label: label.trim() === label && SAFE_FAILURE_LABEL_RE.test(label) ? label : translate('gitSummary.ciFailure'),
    attempts: related,
    ...match,
  };
}

export function parseCiFailureClusterPage(raw: unknown, size: number): CiFailureClusterPage | null {
  if (!isRecord(raw) || !Array.isArray(raw.items) || raw.items.length > size || typeof raw.hasNext !== 'boolean') {
    return null;
  }
  const items: CiFailureClusterItem[] = [];
  for (const item of raw.items) {
    const parsed = parseCiFailureClusterItem(item);
    if (!parsed) return null;
    items.push(parsed);
  }
  return { items, hasNext: raw.hasNext };
}

export function parseCiFailureClusterSubmission(raw: unknown, expectedFailureId: string): CiFailureClusterSubmission | null {
  if (!isRecord(raw) || !isGitCiId(raw.failureId) || raw.failureId.toLowerCase() !== expectedFailureId.toLowerCase()) {
    return null;
  }
  const { failureId, status, clusterId } = raw;
  if (status === 'PENDING' && clusterId == null && raw.method == null && raw.similarity == null) {
    return { status, failureId };
  }
  const match = parseCiFailureMatch(raw);
  if (status !== 'ASSIGNED' || !isGitCiId(clusterId) || !match) return null;
  return { status, failureId, clusterId, ...match };
}

function parseSummary(raw: unknown): TaskGitSummary | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.taskId !== 'string' ||
    !UUID_RE.test(raw.taskId) ||
    !isNonNegativeInt(raw.commitCount) ||
    !isNonNegativeInt(raw.prCount) ||
    !isNonNegativeInt(raw.openPrCount)
  ) {
    return null;
  }
  const latestCommit = raw.latestCommit == null ? null : parseCommit(raw.latestCommit);
  const primaryPr = raw.primaryPr == null ? null : parsePr(raw.primaryPr);
  const ci = raw.ci == null ? null : parseCi(raw.ci);
  if (raw.commitCount === 0 && raw.prCount === 0 && ci === null) return null;
  return {
    taskId: raw.taskId,
    commitCount: raw.commitCount,
    latestCommit,
    prCount: raw.prCount,
    openPrCount: raw.openPrCount,
    primaryPr,
    ci,
  };
}

/** Validates an untrusted batch payload from /api/v1/gitci/workspaces/{ws}/task-summaries. */
export function parseTaskGitSummaryBatch(raw: unknown, expectedWorkspaceId?: string): TaskGitSummary[] {
  if (!isRecord(raw) || typeof raw.workspaceId !== 'string' || !Array.isArray(raw.items)) return [];
  if (expectedWorkspaceId && raw.workspaceId !== expectedWorkspaceId) return [];
  if (raw.items.length > 200) return [];
  const parsed: TaskGitSummary[] = [];
  for (const item of raw.items) {
    const summary = parseSummary(item);
    if (summary) parsed.push(summary);
  }
  return parsed;
}

/** Validates an untrusted single-task activity payload for TaskDetailModal. */
export function parseTaskGitActivity(
  raw: unknown,
  expectedWorkspaceId?: string,
  expectedTaskId?: string,
): TaskGitActivityResponse | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.workspaceId !== 'string' ||
    typeof raw.taskId !== 'string' ||
    !isNonNegativeInt(raw.totalCommits) ||
    !isNonNegativeInt(raw.totalPullRequests) ||
    !isNonNegativeInt(raw.totalCiRuns) ||
    !Array.isArray(raw.commits) ||
    !Array.isArray(raw.pullRequests) ||
    !Array.isArray(raw.ciRuns)
  ) {
    return null;
  }
  if (expectedWorkspaceId && raw.workspaceId !== expectedWorkspaceId) return null;
  if (expectedTaskId && raw.taskId !== expectedTaskId) return null;
  return {
    workspaceId: raw.workspaceId,
    taskId: raw.taskId,
    summary: raw.summary == null ? null : parseSummary(raw.summary),
    totalCommits: raw.totalCommits,
    commits: raw.commits.map(parseCommit).filter((c): c is TaskGitCommitSummary => c !== null),
    totalPullRequests: raw.totalPullRequests,
    pullRequests: raw.pullRequests.map(parsePr).filter((p): p is TaskGitPrSummary => p !== null),
    totalCiRuns: raw.totalCiRuns,
    ciRuns: raw.ciRuns.map(parseCiRunItem).filter((r): r is TaskGitCiRunItem => r !== null),
  };
}

export const GITHUB_CONNECTION_STATUSES = ['PENDING', 'VERIFIED', 'DEGRADED', 'VERIFIED_LEGACY'] as const;
export type GitHubConnectionStatus = typeof GITHUB_CONNECTION_STATUSES[number];

export interface GitHubRepositoryConnection {
  id: string;
  workspaceId: string;
  boardId: string | null;
  repository: string;
  repositoryUrl: string;
  callbackUrl: string | null;
  status: GitHubConnectionStatus;
  verified: boolean;
  managedSecret: boolean;
  lastDeliveryAt: string | null;
  recentFailureCount: number;
  previousSecretValidUntil: string | null;
}

export interface CreatedGitHubRepository {
  repository: GitHubRepositoryConnection;
  webhookSecret: string;
}

export interface RotatedGitHubRepositorySecret {
  repository: GitHubRepositoryConnection;
  webhookSecret: string;
  previousSecretValidUntil: string | null;
}

export const GITHUB_CHECK_RESULTS = [
  'RECEIVER_DISABLED', 'CALLBACK_URL_MISSING', 'SECRET_UNREADABLE', 'WAITING_FOR_PING', 'LAST_DELIVERY_FAILED', 'READY',
] as const;
export type GitHubCheckResult = typeof GITHUB_CHECK_RESULTS[number];

/** What the server can prove about a connection: its own setup and the latest delivery GitHub made. */
export interface GitHubRepositoryCheck {
  repositoryId: string;
  result: GitHubCheckResult;
  lastDeliveryAt: string | null;
  lastDeliveryEvent: string | null;
  checkedAt: string;
}

function isConnectionStatus(value: unknown): value is GitHubConnectionStatus {
  return typeof value === 'string' && GITHUB_CONNECTION_STATUSES.includes(value as GitHubConnectionStatus);
}

/** Server-supplied callback URLs only ever point at the GitCI webhook route. */
export function isSafeCallbackUrl(raw: unknown): raw is string {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 2048) return false;
  try {
    const parsed = new URL(raw);
    return (parsed.protocol === 'https:' || parsed.protocol === 'http:')
      && parsed.username === '' && parsed.password === ''
      && parsed.pathname === '/api/v1/gitci/webhook/github'
      && parsed.searchParams.getAll('repositoryId').length === 1;
  } catch {
    return false;
  }
}

function parseConnection(raw: unknown): GitHubRepositoryConnection | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.id !== 'string' || !UUID_RE.test(raw.id) ||
    typeof raw.workspaceId !== 'string' || !UUID_RE.test(raw.workspaceId) ||
    (raw.boardId !== null && typeof raw.boardId !== 'string') ||
    typeof raw.repository !== 'string' || raw.repository.length === 0 || raw.repository.length > 140 ||
    typeof raw.repositoryUrl !== 'string' || !raw.repositoryUrl.startsWith('https://github.com/') ||
    !isConnectionStatus(raw.status) ||
    typeof raw.verified !== 'boolean' ||
    typeof raw.managedSecret !== 'boolean' ||
    !isNonNegativeInt(raw.recentFailureCount) ||
    (raw.lastDeliveryAt !== null && typeof raw.lastDeliveryAt !== 'string') ||
    (raw.previousSecretValidUntil !== null && typeof raw.previousSecretValidUntil !== 'string')
  ) {
    return null;
  }
  return {
    id: raw.id,
    workspaceId: raw.workspaceId,
    boardId: typeof raw.boardId === 'string' ? raw.boardId : null,
    repository: raw.repository,
    repositoryUrl: raw.repositoryUrl,
    callbackUrl: isSafeCallbackUrl(raw.callbackUrl) ? raw.callbackUrl : null,
    status: raw.status,
    verified: raw.verified,
    managedSecret: raw.managedSecret,
    lastDeliveryAt: typeof raw.lastDeliveryAt === 'string' ? raw.lastDeliveryAt : null,
    recentFailureCount: raw.recentFailureCount,
    previousSecretValidUntil: typeof raw.previousSecretValidUntil === 'string' ? raw.previousSecretValidUntil : null,
  };
}

export function parseGitHubRepositoryList(raw: unknown): GitHubRepositoryConnection[] {
  if (!isRecord(raw) || !Array.isArray(raw.repositories)) return [];
  return raw.repositories.map(parseConnection).filter((row): row is GitHubRepositoryConnection => row !== null);
}

export function parseCreatedGitHubRepository(raw: unknown): CreatedGitHubRepository | null {
  if (!isRecord(raw)) return null;
  const repository = parseConnection(raw.repository);
  const secret = raw.webhookSecret;
  if (!repository || typeof secret !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(secret)) return null;
  return { repository, webhookSecret: secret };
}

export function parseRotatedGitHubRepositorySecret(raw: unknown): RotatedGitHubRepositorySecret | null {
  if (!isRecord(raw)) return null;
  const repository = parseConnection(raw.repository);
  const secret = raw.webhookSecret;
  if (!repository || typeof secret !== 'string' || !/^[A-Za-z0-9_-]{43}$/.test(secret)) return null;
  return {
    repository,
    webhookSecret: secret,
    previousSecretValidUntil: typeof raw.previousSecretValidUntil === 'string' ? raw.previousSecretValidUntil : null,
  };
}

export function parseGitHubRepositoryCheck(raw: unknown): GitHubRepositoryCheck | null {
  if (!isRecord(raw)) return null;
  if (
    typeof raw.repositoryId !== 'string' || !UUID_RE.test(raw.repositoryId) ||
    !GITHUB_CHECK_RESULTS.includes(raw.result as GitHubCheckResult) ||
    typeof raw.checkedAt !== 'string'
  ) {
    return null;
  }
  return {
    repositoryId: raw.repositoryId,
    result: raw.result as GitHubCheckResult,
    lastDeliveryAt: typeof raw.lastDeliveryAt === 'string' ? raw.lastDeliveryAt : null,
    lastDeliveryEvent: typeof raw.lastDeliveryEvent === 'string' ? raw.lastDeliveryEvent : null,
    checkedAt: raw.checkedAt,
  };
}

export interface CiResolutionSource {
  repositoryName: string;
  runId: string;
  runAttempt: number;
  commitSha: string;
  url: string | null;
  occurredAt: string;
  taskId: string | null;
}

/** How a person says that a failed run was solved. The person fields are null after the account is deleted. */
export interface CiResolution {
  failureId: string;
  summary: string;
  status: 'PENDING' | 'APPROVED';
  version: number;
  confirmedBy: string | null;
  confirmedAt: string;
  approvedBy: string | null;
  approvedAt: string | null;
  source: CiResolutionSource;
}

export interface CiFailureResolution {
  grouped: boolean;
  canApprove: boolean;
  own: CiResolution | null;
  similar: CiResolution[];
}

export interface CiWaitingResolutions {
  items: CiResolution[];
  hasMore: boolean;
}

/** What the server answers while an operator has not turned the feature on. */
export const CI_RESOLUTIONS_OFF = 'off';

const nullableId = (value: unknown): value is string | null | undefined => value == null || isGitCiId(value);

export function parseCiResolution(raw: unknown): CiResolution | null {
  if (!isRecord(raw) || !isRecord(raw.source)) return null;
  const { failureId, summary, status, version, confirmedBy, confirmedAt, approvedBy, approvedAt, source } = raw;
  const { repositoryName, runId, runAttempt, commitSha, url, occurredAt, taskId } = source;
  if (
    !isGitCiId(failureId) || typeof summary !== 'string' || summary.trim() === '' ||
    (status !== 'PENDING' && status !== 'APPROVED') || !isNonNegativeInt(version) ||
    !nullableId(confirmedBy) || !isUtcInstant(confirmedAt) || !nullableId(approvedBy) ||
    (status === 'APPROVED' ? !isUtcInstant(approvedAt) : approvedAt != null) ||
    typeof repositoryName !== 'string' || typeof runId !== 'string' || !isPositiveInt(runAttempt) ||
    typeof commitSha !== 'string' || !isUtcInstant(occurredAt) || !nullableId(taskId)
  ) {
    return null;
  }
  return {
    failureId, summary, status, version, confirmedAt,
    confirmedBy: confirmedBy ?? null,
    approvedBy: approvedBy ?? null,
    approvedAt: isUtcInstant(approvedAt) ? approvedAt : null,
    source: { repositoryName, runId, runAttempt, commitSha, occurredAt, url: isSafeGitHubUrl(url) ? url : null, taskId: taskId ?? null },
  };
}

function parseCiResolutionList(raw: unknown, status: CiResolution['status']): CiResolution[] | null {
  if (!Array.isArray(raw)) return null;
  const items = raw.map(parseCiResolution).filter((item) => item?.status === status);
  return items.length === raw.length ? items as CiResolution[] : null;
}

export function parseCiFailureResolution(raw: unknown, failureId: string): CiFailureResolution | typeof CI_RESOLUTIONS_OFF | null {
  if (!isRecord(raw)) return null;
  if (raw.enabled === false) return CI_RESOLUTIONS_OFF;
  const similar = parseCiResolutionList(raw.similar, 'APPROVED');
  const own = raw.own == null ? null : parseCiResolution(raw.own);
  if (
    raw.enabled !== true || typeof raw.grouped !== 'boolean' || typeof raw.canApprove !== 'boolean' || !similar ||
    (raw.own != null && own?.failureId.toLowerCase() !== failureId.toLowerCase())
  ) {
    return null;
  }
  return { grouped: raw.grouped, canApprove: raw.canApprove, own, similar };
}

export function parseCiWaitingResolutions(raw: unknown): CiWaitingResolutions | typeof CI_RESOLUTIONS_OFF | null {
  if (!isRecord(raw)) return null;
  if (raw.enabled === false) return CI_RESOLUTIONS_OFF;
  const items = parseCiResolutionList(raw.items, 'PENDING');
  return raw.enabled === true && items && typeof raw.hasMore === 'boolean' ? { items, hasMore: raw.hasMore } : null;
}
