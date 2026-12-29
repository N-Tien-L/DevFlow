import { describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from './boardApi';
import {
  chunkTaskIds,
  fetchCiFailureClusters,
  fetchTaskGitActivity,
  fetchTaskGitSummaries,
  GIT_SUMMARY_BATCH_SIZE,
  submitCiFailureCluster,
} from './gitciApi';
import { ApiError } from '../types/board';

const WS_ID = '11111111-1111-4111-8111-111111111111';

function uuid(index: number): string {
  return `00000000-0000-4000-8000-${String(index).padStart(12, '0')}`;
}

describe('gitciApi', () => {
  it('deduplicates, drops blank IDs, and splits into chunks of 50 (OPS-06)', () => {
    const ids = Array.from({ length: 130 }, (_, i) => uuid(i + 1));
    ids.push(uuid(1), '   ', '');

    const chunks = chunkTaskIds(ids);
    expect(GIT_SUMMARY_BATCH_SIZE).toBe(50);
    expect(chunks.map((c) => c.length)).toEqual([50, 50, 30]);
  });

  it('fetches 130 tasks in 3 GET chunks with concurrency <= 3 and merges valid summaries', async () => {
    const ids = Array.from({ length: 130 }, (_, i) => uuid(i + 1));
    let active = 0;
    let maxActive = 0;
    const calledUrls: string[] = [];

    const request = vi.fn(async (path: string) => {
      calledUrls.push(path);
      active += 1;
      maxActive = Math.max(maxActive, active);
      await new Promise((resolve) => setTimeout(resolve, 10));
      active -= 1;

      const parsedQuery = new URLSearchParams(path.split('?')[1]);
      const chunkIds = (parsedQuery.get('taskIds') ?? '').split(',');
      return {
        workspaceId: WS_ID,
        items: [
          {
            taskId: chunkIds[0],
            commitCount: 1,
            latestCommit: null,
            prCount: 0,
            openPrCount: 0,
            primaryPr: null,
            ci: null,
          },
        ],
      };
    }) as unknown as ApiRequest;

    const map = await fetchTaskGitSummaries(request, WS_ID, ids);

    expect(calledUrls).toHaveLength(3);
    expect(maxActive).toBeLessThanOrEqual(3);
    expect(map.size).toBe(3);
    expect(map.get(uuid(1))?.commitCount).toBe(1);
    expect(map.get(uuid(51))?.commitCount).toBe(1);
    expect(map.get(uuid(101))?.commitCount).toBe(1);
  });

  it('skips network calls when workspaceId or taskIds is empty and honors AbortSignal', async () => {
    const request = vi.fn() as unknown as ApiRequest;
    expect((await fetchTaskGitSummaries(request, '', [uuid(1)])).size).toBe(0);
    expect((await fetchTaskGitSummaries(request, WS_ID, [])).size).toBe(0);
    expect(request).not.toHaveBeenCalled();

    const controller = new AbortController();
    controller.abort();
    expect((await fetchTaskGitSummaries(request, WS_ID, [uuid(1)], controller.signal)).size).toBe(0);
    expect(request).not.toHaveBeenCalled();
  });

  it('fetches single-task activity with bounded default limits', async () => {
    const taskId = uuid(7);
    const request = vi.fn(async () => ({
      workspaceId: WS_ID,
      taskId,
      summary: null,
      totalCommits: 0,
      commits: [],
      totalPullRequests: 0,
      pullRequests: [],
      totalCiRuns: 0,
      ciRuns: [],
    })) as unknown as ApiRequest;

    const result = await fetchTaskGitActivity(request, WS_ID, taskId);
    expect(result?.taskId).toBe(taskId);
    expect(request).toHaveBeenCalledWith(
      `/api/v1/gitci/workspaces/${WS_ID}/tasks/${taskId}/activity?commitsLimit=20&prsLimit=20&ciRunsLimit=10`,
      { signal: undefined },
    );
  });

  it('requests a bounded repository page and keeps only cluster metadata', async () => {
    const scope = { workspaceId: WS_ID, repositoryId: uuid(1) };
    const signal = new AbortController().signal;
    const time = '2026-12-14T10:11:12.123456Z';
    const attempt = {
      failureId: uuid(2), runId: '9007199254740993', runAttempt: 2, occurredAt: time,
      method: 'STACK_HASH', similarity: null,
    };
    const item = {
      clusterId: uuid(3), label: 'TypeError', count: 6, latestAt: time, method: 'VECTOR',
      similarity: 0.91, attempts: [attempt],
    };
    const request = vi.fn().mockResolvedValue({
      items: [{ ...item, embedding: [1, 0], attempts: [{ ...attempt, log: 'private excerpt' }] }],
      hasNext: true,
    });

    await expect(fetchCiFailureClusters(request, scope, 1, signal)).resolves.toEqual({
      items: [item], hasNext: true,
    });
    expect(request.mock.calls[0]).toEqual([
      `/api/v1/gitci/failures/clusters?workspaceId=${WS_ID}&repositoryId=${scope.repositoryId}&page=1&size=20`,
      { signal },
    ]);
    await expect(fetchCiFailureClusters(request, scope, 10001, signal)).rejects.toThrow();
    expect(request).toHaveBeenCalledTimes(1);

    request.mockResolvedValueOnce({
      items: [{ ...item, label: 'TypeError: private excerpt\n    at file:///tmp/build.ts' }],
      hasNext: false,
    });
    await expect(fetchCiFailureClusters(request, scope, 0)).resolves.toEqual({
      items: [{ ...item, label: 'Lỗi CI' }], hasNext: false,
    });
  });

  it('rejects invalid pages and scores without treating them as empty results', async () => {
    const scope = { workspaceId: WS_ID, repositoryId: uuid(1) };
    const item = {
      clusterId: uuid(3), label: 'TypeError', count: 1, latestAt: '2026-12-14T10:11:12Z',
      method: 'STACK_HASH', similarity: null,
      attempts: [{
        failureId: uuid(2), runId: '42', runAttempt: 1, occurredAt: '2026-12-14T10:11:12Z',
        method: 'SEED', similarity: null,
      }],
    };
    const invalid = [
      { items: [], hasNext: 'false' },
      { items: [{ ...item, clusterId: 'invalid' }], hasNext: false },
      { items: [{ ...item, latestAt: '2026-02-30T10:11:12Z' }], hasNext: false },
      { items: [{ ...item, similarity: 0.9 }], hasNext: false },
      { items: [{ ...item, method: 'VECTOR', similarity: 1.1 }], hasNext: false },
      { items: [{ ...item, attempts: [{ ...item.attempts[0], runId: '<script>' }] }], hasNext: false },
    ];
    for (const body of invalid) {
      await expect(fetchCiFailureClusters(vi.fn().mockResolvedValue(body), scope, 0)).rejects.toThrow();
    }
  });

  it('submits only scope IDs, accepts pending and assigned replays, and preserves ProblemDetail errors', async () => {
    const input = { workspaceId: WS_ID, repositoryId: uuid(1), failureId: uuid(2) };
    const signal = new AbortController().signal;
    const pending = { failureId: input.failureId, status: 'PENDING' };
    const assigned = {
      failureId: input.failureId, status: 'ASSIGNED', clusterId: uuid(3), method: 'STACK_HASH', similarity: null,
    };
    const throttled = new ApiError('Rate limited', 429, { retryAfterSeconds: 12 });
    const request = vi.fn()
      .mockResolvedValueOnce(pending)
      .mockResolvedValueOnce({ ...assigned, rawLog: 'private excerpt' })
      .mockResolvedValueOnce({ ...assigned, failureId: uuid(4) })
      .mockRejectedValueOnce(throttled);

    const inputWithExtraData = { ...input, log: 'private excerpt' };
    await expect(submitCiFailureCluster(request, inputWithExtraData, signal)).resolves.toEqual(pending);
    expect(request.mock.calls[0]).toEqual([
      '/api/v1/gitci/failures/cluster', { method: 'POST', body: JSON.stringify(input), signal },
    ]);
    await expect(submitCiFailureCluster(request, input)).resolves.toEqual(assigned);
    await expect(submitCiFailureCluster(request, input)).rejects.toThrow();
    await expect(submitCiFailureCluster(request, input)).rejects.toBe(throttled);
  });
});
