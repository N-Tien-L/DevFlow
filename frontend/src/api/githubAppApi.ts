import type { ApiRequest } from './boardApi';
import type {
  GitHubAppConnectionSelection,
  GitHubAppInstallation,
  GitHubAppManualConnection,
  GitHubAppRepository,
  GitHubAppReturnContext,
  GitHubAppSavedConnection,
  GitHubAppStep,
} from '../types/githubApp';
import {
  GITHUB_APP_RETURN_MAX_TTL_MS,
  isGitHubAppUuid,
  isPositiveGitHubAppId,
  parseGitHubAppInstallations,
  parseGitHubAppManualConnection,
  parseGitHubAppRepositories,
  parseGitHubAppReturnContext,
  parseGitHubAppSavedConnection,
  parseGitHubAppStep,
  requireSafeGitHubAppAuthorizationUrl,
} from '../types/githubApp';

export const GITHUB_APP_RETURN_STORAGE_KEY = 'devflow.githubApp.return.v1';

const INSTALL_RETURN_TTL_MS = 10 * 60_000;
const DRAFT_RETURN_TTL_MS = 15 * 60_000;

export type GitHubAppNavigate = (url: string) => void;

export interface BeginGitHubAppInstallationInput {
  actorId: string;
  workspaceId: string;
  boardId?: string;
  existing?: boolean;
}

export interface BeginDraftPrAuthorizationInput {
  actorId: string;
  boardId: string;
  taskId: string;
  pipelineId: string;
}

export interface GitHubAppRecoveryResult {
  workspaceId: string;
  redirectUrl: string | null;
  destination: string | null;
}

function sessionStore(): Storage | null {
  try {
    if (typeof window === 'undefined') return null;
    return window.sessionStorage;
  } catch {
    return null;
  }
}

function currentOrigin(): string | undefined {
  try {
    return typeof window === 'undefined' ? undefined : window.location.origin;
  } catch {
    return undefined;
  }
}

function assertUuid(value: unknown, message: string): asserts value is string {
  if (!isGitHubAppUuid(value)) throw new Error(message);
}

function assertPositiveId(value: unknown, message: string): asserts value is number {
  if (!isPositiveGitHubAppId(value)) throw new Error(message);
}

function throwIfAborted(signal?: AbortSignal): void {
  if (signal?.aborted) {
    throw new DOMException('GitHub App request was cancelled.', 'AbortError');
  }
}

export function storeGitHubAppReturnContext(context: GitHubAppReturnContext): void {
  const parsed = parseGitHubAppReturnContext(context, context.actor);
  if (!parsed) throw new Error('Invalid GitHub App return context.');
  const storage = sessionStore();
  if (!storage) throw new Error('Browser session storage is unavailable.');
  storage.setItem(GITHUB_APP_RETURN_STORAGE_KEY, JSON.stringify(parsed));
}

export function readGitHubAppReturnContext(
  actorId: string,
  now = Date.now(),
): GitHubAppReturnContext | null {
  const storage = sessionStore();
  if (!storage) return null;
  let rawText: string | null;
  try {
    rawText = storage.getItem(GITHUB_APP_RETURN_STORAGE_KEY);
  } catch {
    return null;
  }
  if (!rawText) return null;
  let raw: unknown;
  try {
    raw = JSON.parse(rawText);
  } catch {
    clearGitHubAppReturnContext();
    return null;
  }
  const parsed = parseGitHubAppReturnContext(raw, actorId, now);
  if (!parsed) {
    clearGitHubAppReturnContext();
    return null;
  }
  return parsed;
}

export function clearGitHubAppReturnContext(): void {
  try {
    sessionStore()?.removeItem(GITHUB_APP_RETURN_STORAGE_KEY);
  } catch {
    // Storage may be unavailable; clearing is best effort.
  }
}

export function redirectToGitHubAppUrl(
  raw: string,
  expectedOrigin = currentOrigin(),
): void {
  const url = requireSafeGitHubAppAuthorizationUrl(raw, expectedOrigin);
  if (typeof window === 'undefined') {
    throw new Error('Cannot redirect outside a browser.');
  }
  window.location.assign(url);
}

export async function startGitHubAppInstallation(
  request: ApiRequest,
  workspaceId: string,
  existing = false,
  signal?: AbortSignal,
): Promise<GitHubAppStep> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  if (typeof existing !== 'boolean') throw new Error('Invalid GitHub App setup option.');
  const query = existing ? '?existing=true' : '';
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/start${query}`,
    { method: 'POST', signal },
  );
  const step = parseGitHubAppStep(raw, {
    allowNullUrl: false,
    expectedWorkspaceId: workspaceId,
    expectedOrigin: currentOrigin(),
  });
  if (!step) throw new Error('The server returned an invalid GitHub App step.');
  return step;
}

export async function continueGitHubAppAuthorization(
  request: ApiRequest,
  signal?: AbortSignal,
): Promise<GitHubAppStep> {
  const raw = await request<unknown>('/api/v1/gitci/github-app/continue', {
    method: 'POST',
    signal,
  });
  const step = parseGitHubAppStep(raw, {
    allowNullUrl: true,
    expectedOrigin: currentOrigin(),
  });
  if (!step) throw new Error('The server returned an invalid GitHub App continuation.');
  return step;
}

export async function fetchGitHubAppInstallations(
  request: ApiRequest,
  workspaceId: string,
  signal?: AbortSignal,
): Promise<GitHubAppInstallation[]> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/installations`,
    { signal },
  );
  const parsed = parseGitHubAppInstallations(raw);
  if (!parsed) throw new Error('The server returned an invalid GitHub App installation list.');
  return parsed;
}

export async function fetchGitHubAppRepositories(
  request: ApiRequest,
  workspaceId: string,
  installationId: number,
  signal?: AbortSignal,
): Promise<GitHubAppRepository[]> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  assertPositiveId(installationId, 'Invalid GitHub App installation ID.');
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/repositories?installationId=${encodeURIComponent(String(installationId))}`,
    { signal },
  );
  const parsed = parseGitHubAppRepositories(raw);
  if (!parsed) throw new Error('The server returned an invalid GitHub App repository list.');
  return parsed;
}

export async function cancelGitHubAppAuthorization(
  request: ApiRequest,
  workspaceId: string,
  signal?: AbortSignal,
): Promise<void> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/cancel`,
    { method: 'POST', signal },
  );
}

export async function saveGitHubAppConnection(
  request: ApiRequest,
  workspaceId: string,
  selection: GitHubAppConnectionSelection,
  signal?: AbortSignal,
): Promise<GitHubAppSavedConnection> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  if (typeof selection !== 'object' || selection === null) {
    throw new Error('Invalid GitHub App connection selection.');
  }
  assertPositiveId(selection.installationId, 'Invalid GitHub App installation ID.');
  assertPositiveId(selection.repositoryId, 'Invalid GitHub repository ID.');
  assertUuid(selection.boardId, 'Invalid GitHub App board ID.');
  if (selection.upgradeRepositoryId !== undefined) {
    assertUuid(selection.upgradeRepositoryId, 'Invalid GitHub App upgrade repository ID.');
  }
  const body = {
    installationId: selection.installationId,
    repositoryId: selection.repositoryId,
    boardId: selection.boardId,
    ...(selection.upgradeRepositoryId !== undefined
      ? { upgradeRepositoryId: selection.upgradeRepositoryId }
      : {}),
  };
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/connections`,
    { method: 'POST', body: JSON.stringify(body), signal },
  );
  const parsed = parseGitHubAppSavedConnection(raw);
  if (!parsed) throw new Error('The server returned an invalid saved GitHub App connection.');
  return parsed;
}

export async function rollbackGitHubAppConnectionToManual(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  signal?: AbortSignal,
): Promise<GitHubAppManualConnection> {
  assertUuid(workspaceId, 'Invalid GitHub App workspace ID.');
  assertUuid(repositoryId, 'Invalid GitHub App repository ID.');
  const raw = await request<unknown>(
    `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/github-app/connections/${encodeURIComponent(repositoryId)}/manual`,
    { method: 'POST', signal },
  );
  const parsed = parseGitHubAppManualConnection(raw);
  if (!parsed) throw new Error('The server returned an invalid manual GitHub connection.');
  return parsed;
}

export async function requestDraftPrGrant(
  request: ApiRequest,
  taskId: string,
  pipelineId: string,
  signal?: AbortSignal,
): Promise<GitHubAppStep> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(pipelineId, 'Invalid draft pull request pipeline ID.');
  const raw = await request<unknown>(
    `/api/v1/gitci/tasks/${encodeURIComponent(taskId)}/draft-pr-grant`,
    { method: 'POST', body: JSON.stringify({ pipelineId }), signal },
  );
  const step = parseGitHubAppStep(raw, {
    allowNullUrl: false,
    expectedOrigin: currentOrigin(),
  });
  if (!step) throw new Error('The server returned an invalid draft pull request grant step.');
  return step;
}

export async function beginGitHubAppInstallation(
  request: ApiRequest,
  input: BeginGitHubAppInstallationInput,
  signal?: AbortSignal,
  navigate: GitHubAppNavigate = redirectToGitHubAppUrl,
): Promise<void> {
  assertUuid(input.actorId, 'Invalid GitHub App actor ID.');
  assertUuid(input.workspaceId, 'Invalid GitHub App workspace ID.');
  if (input.boardId !== undefined) assertUuid(input.boardId, 'Invalid GitHub App board ID.');
  if (input.existing !== undefined && typeof input.existing !== 'boolean') {
    throw new Error('Invalid GitHub App setup option.');
  }

  const step = await startGitHubAppInstallation(
    request,
    input.workspaceId,
    input.existing ?? false,
    signal,
  );
  throwIfAborted(signal);
  if (!step.url) throw new Error('The server did not provide a GitHub App redirect URL.');
  const url = requireSafeGitHubAppAuthorizationUrl(step.url, currentOrigin());
  const context: GitHubAppReturnContext = {
    workspaceId: step.workspaceId,
    intent: 'INSTALL',
    actor: input.actorId,
    expiresAt: Date.now() + INSTALL_RETURN_TTL_MS,
  };
  if (input.boardId !== undefined) context.boardId = input.boardId;

  storeGitHubAppReturnContext(context);
  try {
    navigate(url);
  } catch (reason) {
    clearGitHubAppReturnContext();
    throw reason;
  }
}

export async function beginDraftPrAuthorization(
  request: ApiRequest,
  input: BeginDraftPrAuthorizationInput,
  signal?: AbortSignal,
  navigate: GitHubAppNavigate = redirectToGitHubAppUrl,
): Promise<void> {
  assertUuid(input.actorId, 'Invalid GitHub App actor ID.');
  assertUuid(input.boardId, 'Invalid GitHub App board ID.');
  assertUuid(input.taskId, 'Invalid GitHub App task ID.');
  assertUuid(input.pipelineId, 'Invalid draft pull request pipeline ID.');

  const step = await requestDraftPrGrant(
    request,
    input.taskId,
    input.pipelineId,
    signal,
  );
  throwIfAborted(signal);
  if (!step.url) throw new Error('The server did not provide a GitHub authorization URL.');
  const url = requireSafeGitHubAppAuthorizationUrl(step.url, currentOrigin());

  storeGitHubAppReturnContext({
    workspaceId: step.workspaceId,
    intent: 'DRAFT',
    actor: input.actorId,
    boardId: input.boardId,
    taskId: input.taskId,
    expiresAt: Date.now() + DRAFT_RETURN_TTL_MS,
  });
  try {
    navigate(url);
  } catch (reason) {
    clearGitHubAppReturnContext();
    throw reason;
  }
}

export function githubAppReturnDestination(context: GitHubAppReturnContext): string {
  if (!context || !isGitHubAppUuid(context.workspaceId)) {
    throw new Error('Invalid GitHub App return context.');
  }
  if (context.intent === 'INSTALL') {
    return `/workspaces/${encodeURIComponent(context.workspaceId)}/repositories`;
  }
  if (
    context.intent === 'DRAFT' &&
    isGitHubAppUuid(context.boardId) &&
    isGitHubAppUuid(context.taskId)
  ) {
    return `/boards/${encodeURIComponent(context.boardId)}?task=${encodeURIComponent(context.taskId)}`;
  }
  throw new Error('Invalid GitHub App return destination.');
}

export async function recoverGitHubAppReturn(
  request: ApiRequest,
  context: GitHubAppReturnContext,
  signal?: AbortSignal,
): Promise<GitHubAppRecoveryResult> {
  if (!context || !isGitHubAppUuid(context.workspaceId) || !isGitHubAppUuid(context.actor)) {
    throw new Error('Invalid GitHub App return context.');
  }
  const step = await continueGitHubAppAuthorization(request, signal);
  throwIfAborted(signal);
  if (step.workspaceId !== context.workspaceId) {
    throw new Error('GitHub App continuation workspace changed.');
  }
  if (step.url !== null) {
    if (context.intent !== 'INSTALL') {
      throw new Error('Unexpected GitHub App authorization redirect.');
    }
    return {
      workspaceId: step.workspaceId,
      redirectUrl: requireSafeGitHubAppAuthorizationUrl(step.url, currentOrigin()),
      destination: null,
    };
  }
  return {
    workspaceId: step.workspaceId,
    redirectUrl: null,
    destination: githubAppReturnDestination(context),
  };
}

export const GITHUB_APP_RETURN_MAX_TTL = GITHUB_APP_RETURN_MAX_TTL_MS;
