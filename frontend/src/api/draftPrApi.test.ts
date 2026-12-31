import { describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from './boardApi';
import {
  cancelDraftPrPreview,
  confirmDraftPrPreview,
  createDraftPrPreview,
  fetchLatestDraftPr,
  fetchDraftPrPublishStatus,
  fetchDraftPrSettings,
  resumeDraftPrPublish,
  updateDraftPrSettings,
} from './draftPrApi';
import {
  MAX_DRAFT_PATCH_BYTES,
  MAX_DRAFT_PATCH_FILES,
  parseDraftPrPreview,
  parseDraftPrPublishView,
  parseDraftPrSettings,
} from '../types/draftPr';

const WS = '11111111-1111-4111-8111-111111111111';
const REPO = '22222222-2222-4222-8222-222222222222';
const TASK = '33333333-3333-4333-8333-333333333333';
const PIPELINE = '44444444-4444-4444-8444-444444444444';
const PREVIEW = '55555555-5555-4555-8555-555555555555';
const OPERATION = '66666666-6666-4666-8666-666666666666';
const DIGEST = 'a'.repeat(64);
const BASE_SHA = 'b'.repeat(40);

function makeRequest() {
  const mock = vi.fn();
  return { mock, request: mock as unknown as ApiRequest };
}

function previewPayload(overrides: Record<string, unknown> = {}) {
  return {
    id: PREVIEW,
    digest: DIGEST,
    diff: 'diff --git a/src/app.ts b/src/app.ts\n+literal <b>markup</b>\n',
    files: ['src/app.ts'],
    branch: 'main',
    baseSha: BASE_SHA,
    expiresAt: '2030-01-01T00:00:00Z',
    ...overrides,
  };
}

function publishPayload(overrides: Record<string, unknown> = {}) {
  return {
    operationId: OPERATION,
    previewId: PREVIEW,
    stage: 'SUCCEEDED',
    pullRequestNumber: 12,
    pullRequestUrl: 'https://github.com/acme/widget/pull/12',
    succeeded: true,
    ...overrides,
  };
}

describe('draftPrApi', () => {
  it('reads the latest requester-scoped handle without caching and handles 204', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const expiresAt = '2030-01-01T00:00:00Z';
    const response = { ...publishPayload(), digest: null, expiresAt };
    mock.mockResolvedValueOnce({ ...response, diff: 'private' }).mockResolvedValueOnce(undefined);

    await expect(fetchLatestDraftPr(request, TASK, signal)).resolves.toEqual({
      previewId: PREVIEW, operation: publishPayload(), digest: null, expiresAt,
    });
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/latest`,
      { cache: 'no-store', signal },
    ]);
    await expect(fetchLatestDraftPr(request, TASK)).resolves.toBeNull();
  });

  it('accepts an unsubmitted handle without review data and rejects inconsistent recovery state', async () => {
    const { mock, request } = makeRequest();
    const expiresAt = '2030-01-01T00:00:00Z';
    const response = {
      previewId: PREVIEW, operationId: null, stage: null, succeeded: false,
      pullRequestNumber: null, pullRequestUrl: null, digest: null, expiresAt,
    };
    mock.mockResolvedValueOnce(response)
      .mockResolvedValueOnce({ ...response, digest: DIGEST })
      .mockResolvedValueOnce({ ...publishPayload(), digest: null, expiresAt, pullRequestUrl: 'https://evil.invalid/acme/app/pull/12' });
    await expect(fetchLatestDraftPr(request, TASK)).resolves.toEqual({
      previewId: PREVIEW, operation: null, digest: null, expiresAt,
    });
    await expect(fetchLatestDraftPr(request, TASK)).rejects.toThrow('invalid');
    await expect(fetchLatestDraftPr(request, TASK)).rejects.toThrow('invalid');
  });

  it('preserves fresh-review recovery fields and base drift metadata', async () => {
    const { mock, request } = makeRequest();
    const expiresAt = '2030-01-01T00:00:00Z';
    const prior = publishPayload({
      stage: 'CLAIMED',
      succeeded: false,
      pullRequestNumber: null,
      pullRequestUrl: null,
      resolutionRequired: false,
    });
    mock.mockResolvedValueOnce({
      previewId: PREVIEW,
      operationId: null,
      stage: null,
      pullRequestNumber: null,
      pullRequestUrl: null,
      succeeded: false,
      digest: null,
      expiresAt,
      canStartNewPreview: true,
      resolutionRequired: false,
      priorOperation: prior,
    });

    await expect(fetchLatestDraftPr(request, TASK)).resolves.toEqual({
      previewId: PREVIEW,
      operation: null,
      digest: null,
      expiresAt,
      canStartNewPreview: true,
      resolutionRequired: false,
      priorOperation: prior,
    });
    expect(parseDraftPrPublishView(publishPayload({ baseDrift: true }))?.baseDrift).toBe(true);
  });

  it('reads and updates exact repository Draft PR settings', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const settings = { enabled: false, available: true, optInRevision: 4 };
    mock.mockResolvedValueOnce(settings);
    mock.mockResolvedValueOnce({ ...settings, enabled: true, optInRevision: 5 });

    await expect(fetchDraftPrSettings(request, WS, REPO, signal)).resolves.toEqual(settings);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/repositories/${REPO}/draft-pr-settings`,
      { signal },
    ]);

    await expect(updateDraftPrSettings(request, WS, REPO, true, signal)).resolves.toEqual({
      ...settings,
      enabled: true,
      optInRevision: 5,
    });
    expect(mock.mock.calls[1]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/repositories/${REPO}/draft-pr-settings`,
      {
        method: 'PATCH',
        body: JSON.stringify({ enabled: true }),
        signal,
      },
    ]);
  });

  it('validates Draft PR settings payloads and arguments', async () => {
    expect(parseDraftPrSettings({ enabled: false, available: true, optInRevision: 0 })).toEqual({
      enabled: false,
      available: true,
      optInRevision: 0,
    });
    expect(parseDraftPrSettings({ enabled: 'false', available: true, optInRevision: 0 })).toBeNull();
    expect(parseDraftPrSettings({ enabled: false, available: true, optInRevision: -1 })).toBeNull();

    const { mock, request } = makeRequest();
    await expect(fetchDraftPrSettings(request, 'bad', REPO)).rejects.toThrow();
    await expect(updateDraftPrSettings(request, WS, REPO, 'yes' as unknown as boolean)).rejects.toThrow();
    expect(mock).not.toHaveBeenCalled();
  });

  it('creates a preview with only pipelineId and preserves literal diff text', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const payload = previewPayload();
    mock.mockResolvedValueOnce(payload);

    const result = await createDraftPrPreview(request, TASK, PIPELINE, signal);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews`,
      {
        method: 'POST',
        body: JSON.stringify({ pipelineId: PIPELINE }),
        timeoutMs: 90_000,
        signal,
      },
    ]);
    expect(result).toEqual(payload);
    expect(result.diff).toContain('<b>markup</b>');
  });

  it('enforces preview file and exact UTF-8 byte limits without truncation', () => {
    const exactTenFiles = Array.from({ length: MAX_DRAFT_PATCH_FILES }, (_, index) => `src/f${index}.ts`);
    expect(parseDraftPrPreview(previewPayload({ files: exactTenFiles }))).not.toBeNull();
    expect(parseDraftPrPreview(previewPayload({
      files: [...exactTenFiles, 'src/eleven.ts'],
    }))).toBeNull();

    const exactBytes = 'x'.repeat(MAX_DRAFT_PATCH_BYTES);
    expect(parseDraftPrPreview(previewPayload({ diff: exactBytes }))).not.toBeNull();
    expect(parseDraftPrPreview(previewPayload({
      diff: exactBytes + 'y',
    }))).toBeNull();

    const html = '+<script>alert("literal")</script>\n';
    expect(parseDraftPrPreview(previewPayload({ diff: html }))?.diff).toBe(html);
  });

  it('rejects malformed previews, unsafe paths, duplicate files, and invalid revisions', () => {
    expect(parseDraftPrPreview(previewPayload({ digest: DIGEST.toUpperCase() }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ baseSha: 'abc' }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ expiresAt: '2030-02-30T00:00:00Z' }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ diff: '' }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ branch: 'main\nother' }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ files: ['src/app.ts', 'src/app.ts'] }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ files: ['../secret.ts'] }))).toBeNull();
    expect(parseDraftPrPreview(previewPayload({ files: ['/absolute.ts'] }))).toBeNull();
  });

  it('cancels previews with a single POST and no body', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    mock.mockResolvedValueOnce(undefined);
    await cancelDraftPrPreview(request, TASK, PREVIEW, signal);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/${PREVIEW}/cancel`,
      { method: 'POST', signal },
    ]);
  });

  it('confirms, resumes, and reads status using exact digest-only mutations', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const view = publishPayload();
    mock.mockResolvedValueOnce(view);
    mock.mockResolvedValueOnce(view);
    mock.mockResolvedValueOnce({ ...view, pullRequestUrl: null });

    await expect(confirmDraftPrPreview(request, TASK, PREVIEW, DIGEST, signal)).resolves.toEqual(view);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/${PREVIEW}/confirm`,
      {
        method: 'POST',
        body: JSON.stringify({ digest: DIGEST }),
        timeoutMs: 90_000,
        signal,
      },
    ]);

    await expect(resumeDraftPrPublish(request, TASK, PREVIEW, DIGEST, signal)).resolves.toEqual(view);
    expect(mock.mock.calls[1]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/${PREVIEW}/resume`,
      {
        method: 'POST',
        body: JSON.stringify({ digest: DIGEST }),
        timeoutMs: 90_000,
        signal,
      },
    ]);

    await expect(fetchDraftPrPublishStatus(request, TASK, PREVIEW, signal)).resolves.toEqual({
      ...view,
      pullRequestUrl: null,
    });
    expect(mock.mock.calls[2]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/${PREVIEW}/status`,
      { cache: 'no-store', timeoutMs: 15_000, signal },
    ]);
  });

  it('rejects invalid digest and preview response mismatch before exposing state', async () => {
    const { mock, request } = makeRequest();
    await expect(confirmDraftPrPreview(request, TASK, PREVIEW, DIGEST.toUpperCase())).rejects.toThrow();
    expect(mock).not.toHaveBeenCalled();

    mock.mockResolvedValueOnce(publishPayload({ previewId: OPERATION }));
    await expect(fetchDraftPrPublishStatus(request, TASK, PREVIEW)).rejects.toThrow();
  });

  it('validates only exact verified GitHub pull request links', () => {
    expect(parseDraftPrPublishView(publishPayload())).toEqual(publishPayload());
    expect(parseDraftPrPublishView(publishPayload({ pullRequestUrl: null }))).toEqual(
      publishPayload({ pullRequestUrl: null }),
    );
    expect(parseDraftPrPublishView(publishPayload({
      stage: 'PR_PENDING',
      succeeded: false,
      pullRequestNumber: null,
      pullRequestUrl: null,
    }))).not.toBeNull();

    const rejectedUrls = [
      'https://github.com.evil.test/acme/widget/pull/12',
      'http://github.com/acme/widget/pull/12',
      'https://user:pass@github.com/acme/widget/pull/12',
      'https://github.com:444/acme/widget/pull/12',
      'https://github.com/acme/widget/pull/12?tab=1',
      'https://github.com/acme/widget/pull/12#discussion',
      'https://github.com/acme/widget/pull/13',
      `https://github.com/acme/widget/commit/${'c'.repeat(40)}`,
      'https://github.com/acme/../pull/12',
    ];
    for (const pullRequestUrl of rejectedUrls) {
      expect(parseDraftPrPublishView(publishPayload({ pullRequestUrl }))).toBeNull();
    }

    expect(parseDraftPrPublishView(publishPayload({
      stage: 'PR_PENDING',
      succeeded: false,
      pullRequestNumber: null,
    }))).toBeNull();
    expect(parseDraftPrPublishView(publishPayload({ succeeded: false }))).toBeNull();
    expect(parseDraftPrPublishView(publishPayload({
      pullRequestNumber: null,
    }))).toBeNull();
  });

  it('propagates failures without automatic retry or replacement content', async () => {
    const { mock, request } = makeRequest();
    const failure = new Error('github unavailable');
    mock.mockRejectedValueOnce(failure);

    await expect(confirmDraftPrPreview(request, TASK, PREVIEW, DIGEST)).rejects.toBe(failure);
    expect(mock).toHaveBeenCalledTimes(1);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-previews/${PREVIEW}/confirm`,
      {
        method: 'POST',
        body: JSON.stringify({ digest: DIGEST }),
        timeoutMs: 90_000,
        signal: undefined,
      },
    ]);
  });
});
