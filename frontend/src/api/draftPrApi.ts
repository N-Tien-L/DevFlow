import type { ApiRequest } from './boardApi';
import type { DraftPrPreview, DraftPrPublishView, DraftPrSettings, LatestDraftPr } from '../types/draftPr';
import {
  isDraftPrDigest,
  parseDraftPrPreview,
  parseDraftPrPublishView,
  parseDraftPrSettings,
  parseLatestDraftPr,
} from '../types/draftPr';
import { isGitHubAppUuid } from '../types/githubApp';

const DRAFT_PR_PREVIEW_TIMEOUT_MS = 90_000;
const DRAFT_PR_CONFIRM_TIMEOUT_MS = 90_000;
const DRAFT_PR_STATUS_TIMEOUT_MS = 15_000;
const DRAFT_PR_RESUME_TIMEOUT_MS = 90_000;

function assertUuid(value: unknown, message: string): asserts value is string {
  if (!isGitHubAppUuid(value)) throw new Error(message);
}

function assertDigest(value: unknown): asserts value is string {
  if (!isDraftPrDigest(value)) throw new Error('Invalid draft preview digest.');
}

function settingsPath(workspaceId: string, repositoryId: string): string {
  return `/api/v1/gitci/workspaces/${encodeURIComponent(workspaceId)}/repositories/${encodeURIComponent(repositoryId)}/draft-pr-settings`;
}

function previewsPath(taskId: string): string {
  return `/api/v1/gitci/tasks/${encodeURIComponent(taskId)}/draft-pr-previews`;
}

export async function fetchDraftPrSettings(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  signal?: AbortSignal,
): Promise<DraftPrSettings> {
  assertUuid(workspaceId, 'Invalid draft pull request workspace ID.');
  assertUuid(repositoryId, 'Invalid draft pull request repository ID.');
  const raw = await request<unknown>(settingsPath(workspaceId, repositoryId), { signal });
  const parsed = parseDraftPrSettings(raw);
  if (!parsed) throw new Error('The server returned invalid draft pull request settings.');
  return parsed;
}

export async function updateDraftPrSettings(
  request: ApiRequest,
  workspaceId: string,
  repositoryId: string,
  enabled: boolean,
  signal?: AbortSignal,
): Promise<DraftPrSettings> {
  assertUuid(workspaceId, 'Invalid draft pull request workspace ID.');
  assertUuid(repositoryId, 'Invalid draft pull request repository ID.');
  if (typeof enabled !== 'boolean') throw new Error('Invalid draft pull request setting.');
  const raw = await request<unknown>(settingsPath(workspaceId, repositoryId), {
    method: 'PATCH',
    body: JSON.stringify({ enabled }),
    signal,
  });
  const parsed = parseDraftPrSettings(raw);
  if (!parsed) throw new Error('The server returned invalid draft pull request settings.');
  return parsed;
}

export async function createDraftPrPreview(
  request: ApiRequest,
  taskId: string,
  pipelineId: string,
  signal?: AbortSignal,
): Promise<DraftPrPreview> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(pipelineId, 'Invalid draft pull request pipeline ID.');
  const raw = await request<unknown>(previewsPath(taskId), {
    method: 'POST',
    body: JSON.stringify({ pipelineId }),
    timeoutMs: DRAFT_PR_PREVIEW_TIMEOUT_MS,
    signal,
  });
  const parsed = parseDraftPrPreview(raw);
  if (!parsed) throw new Error('The server returned an invalid draft pull request preview.');
  return parsed;
}

export async function cancelDraftPrPreview(
  request: ApiRequest,
  taskId: string,
  previewId: string,
  signal?: AbortSignal,
): Promise<void> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(previewId, 'Invalid draft pull request preview ID.');
  await request<unknown>(
    `${previewsPath(taskId)}/${encodeURIComponent(previewId)}/cancel`,
    { method: 'POST', signal },
  );
}

export async function confirmDraftPrPreview(
  request: ApiRequest,
  taskId: string,
  previewId: string,
  digest: string,
  signal?: AbortSignal,
): Promise<DraftPrPublishView> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(previewId, 'Invalid draft pull request preview ID.');
  assertDigest(digest);
  const raw = await request<unknown>(
    `${previewsPath(taskId)}/${encodeURIComponent(previewId)}/confirm`,
    {
      method: 'POST',
      body: JSON.stringify({ digest }),
      timeoutMs: DRAFT_PR_CONFIRM_TIMEOUT_MS,
      signal,
    },
  );
  const parsed = parseDraftPrPublishView(raw, previewId);
  if (!parsed) throw new Error('The server returned an invalid draft pull request operation.');
  return parsed;
}

export async function fetchDraftPrPublishStatus(
  request: ApiRequest,
  taskId: string,
  previewId: string,
  signal?: AbortSignal,
): Promise<DraftPrPublishView> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(previewId, 'Invalid draft pull request preview ID.');
  const raw = await request<unknown>(
    `${previewsPath(taskId)}/${encodeURIComponent(previewId)}/status`,
    { cache: 'no-store', timeoutMs: DRAFT_PR_STATUS_TIMEOUT_MS, signal },
  );
  const parsed = parseDraftPrPublishView(raw, previewId);
  if (!parsed) throw new Error('The server returned an invalid draft pull request operation.');
  return parsed;
}

export async function fetchLatestDraftPr(
  request: ApiRequest,
  taskId: string,
  signal?: AbortSignal,
): Promise<LatestDraftPr | null> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  const raw = await request<unknown>(`${previewsPath(taskId)}/latest`, { cache: 'no-store', signal });
  if (raw === undefined) return null;
  const parsed = parseLatestDraftPr(raw);
  if (!parsed) throw new Error('The server returned invalid Draft PR recovery data.');
  return parsed;
}

export async function resumeDraftPrPublish(
  request: ApiRequest,
  taskId: string,
  previewId: string,
  digest: string,
  signal?: AbortSignal,
): Promise<DraftPrPublishView> {
  assertUuid(taskId, 'Invalid draft pull request task ID.');
  assertUuid(previewId, 'Invalid draft pull request preview ID.');
  assertDigest(digest);
  const raw = await request<unknown>(
    `${previewsPath(taskId)}/${encodeURIComponent(previewId)}/resume`,
    {
      method: 'POST',
      body: JSON.stringify({ digest }),
      timeoutMs: DRAFT_PR_RESUME_TIMEOUT_MS,
      signal,
    },
  );
  const parsed = parseDraftPrPublishView(raw, previewId);
  if (!parsed) throw new Error('The server returned an invalid draft pull request operation.');
  return parsed;
}
