import { afterEach, describe, expect, it, vi } from 'vitest';
import { ApiError } from '../types/board';
import { clearTaskPullRequests, getTaskPullRequestKey, invalidateTaskPullRequests, loadPullRequestDetails, loadPullRequestPage, visiblePullRequestDetails, useTaskPullRequestCache } from './taskPullRequestCache';

const key = getTaskPullRequestKey(1, 'user', 'workspace', 'task', 'board');
const other = getTaskPullRequestKey(1, 'user', 'workspace', 'other', 'board');
const page = { workspaceId: 'workspace', taskId: 'task', page: 0, hasMore: false, pullRequests: [] };

function deferred<T>() {
  let finish!: (value: T) => void;
  const promise = new Promise<T>((resolve) => { finish = resolve; });
  return { finish, promise };
}

describe('task pull request cache', () => {
  afterEach(() => {
    clearTaskPullRequests();
    vi.useRealTimers();
  });

  it('deduplicates pending reads and expires 60 seconds after completion', async () => {
    vi.useFakeTimers();
    const pending = deferred<typeof page>();
    const request = vi.fn().mockReturnValueOnce(pending.promise).mockResolvedValue(page);
    const first = loadPullRequestPage(key, 0, request);
    await loadPullRequestPage(key, 0, request);
    expect(request).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(20_000);
    pending.finish(page);
    await first;
    vi.advanceTimersByTime(59_999);
    await loadPullRequestPage(key, 0, request);
    expect(request).toHaveBeenCalledTimes(1);
    vi.advanceTimersByTime(1);
    await loadPullRequestPage(key, 0, request);
    expect(request).toHaveBeenCalledTimes(2);
  });

  it('invalidates only the affected task and fences late responses from replaced scopes', async () => {
    const pending = deferred<typeof page>();
    const request = vi.fn().mockReturnValueOnce(pending.promise).mockResolvedValue(page);
    const first = loadPullRequestPage(key, 0, request);
    const unaffected = vi.fn().mockResolvedValue({ ...page, taskId: 'other' });
    await loadPullRequestPage(other, 0, unaffected);
    invalidateTaskPullRequests('workspace', 'task');
    await loadPullRequestPage(other, 0, unaffected);
    expect(unaffected).toHaveBeenCalledTimes(1);
    await loadPullRequestPage(key, 0, request);
    pending.finish({ ...page, hasMore: true });
    await first;
    expect(useTaskPullRequestCache.getState().tasks.get(key.id)?.pages.get(0)?.data?.hasMore).toBe(false);

    invalidateTaskPullRequests('workspace', 'task');
    const oldSession = deferred<typeof page>();
    const late = loadPullRequestPage(key, 0, vi.fn().mockReturnValue(oldSession.promise));
    clearTaskPullRequests();
    const next = getTaskPullRequestKey(2, 'another-user', 'workspace', 'task', 'board');
    await loadPullRequestPage(next, 0, vi.fn().mockResolvedValue(page));
    oldSession.finish({ ...page, hasMore: true });
    await late;
    expect(useTaskPullRequestCache.getState().tasks.has(key.id)).toBe(false);
    expect(useTaskPullRequestCache.getState().tasks.get(next.id)?.pages.get(0)?.data?.hasMore).toBe(false);
  });

  it('retries wholly unavailable or rejected details and clears only the inaccessible workspace', async () => {
    const detail = { workspaceId: 'workspace', taskId: 'task', prId: 'pr', headSha: null, reviewers: [], checks: [] };
    const read = vi.fn().mockResolvedValueOnce({
      ...detail, reviewAvailability: 'UNAVAILABLE', checksAvailability: 'UNAVAILABLE',
    }).mockRejectedValueOnce(new Error('offline')).mockResolvedValue({
      ...detail, reviewAvailability: 'AVAILABLE', checksAvailability: 'AVAILABLE',
    });
    await loadPullRequestDetails(key, 'pr', read);
    await loadPullRequestDetails(key, 'pr', read);
    await loadPullRequestDetails(key, 'pr', read);
    await loadPullRequestDetails(key, 'pr', read);
    expect(read).toHaveBeenCalledTimes(3);
    const otherWorkspace = getTaskPullRequestKey(1, 'user', 'another-workspace', 'task', 'other-board');
    const another = vi.fn().mockResolvedValue({ ...page, workspaceId: 'another-workspace' });
    await loadPullRequestPage(otherWorkspace, 0, another);

    const denied = vi.fn().mockRejectedValue(new ApiError('denied', 404, { status: 404, code: 'WORKSPACE_NOT_FOUND' }));
    await loadPullRequestPage(key, 0, denied);
    expect(useTaskPullRequestCache.getState().tasks.get(key.id)?.details.size).toBe(0);
    await loadPullRequestPage(otherWorkspace, 0, another);
    expect(another).toHaveBeenCalledTimes(1);
  });

  it('evicts the least recently used task when the session grows beyond 50 tasks', async () => {
    const scope = (taskId: string) => getTaskPullRequestKey(1, 'user', 'workspace', taskId, 'board');
    const request = (taskId: string) => vi.fn().mockResolvedValue({ ...page, taskId });
    for (let i = 0; i < 50; i++) await loadPullRequestPage(scope(String(i)), 0, request(String(i)));
    const recentlyUsed = request('0');
    await loadPullRequestPage(scope('0'), 0, recentlyUsed);
    await loadPullRequestPage(scope('50'), 0, request('50'));
    const { tasks } = useTaskPullRequestCache.getState();
    expect(recentlyUsed).not.toHaveBeenCalled();
    expect(tasks.size).toBe(50);
    expect(tasks.has(scope('0').id)).toBe(true);
    expect(tasks.has(scope('1').id)).toBe(false);
  });

  it('keeps successful sections through a network error and complementary retry until their own expiry', async () => {
    vi.useFakeTimers();
    const data = { workspaceId: 'workspace', taskId: 'task', prId: 'pr', headSha: 'a'.repeat(40) };
    const approved = { login: 'reviewer', state: 'APPROVED' };
    const check = { id: '1', name: 'build', status: 'completed', conclusion: 'success', durationMillis: 10,
      logUrl: null, checkUrl: null };
    const read = vi.fn()
      .mockResolvedValueOnce({ ...data, reviewAvailability: 'AVAILABLE', reviewers: [approved],
        checksAvailability: 'UNAVAILABLE', checks: [] })
      .mockRejectedValueOnce(new ApiError('offline', 0))
      .mockResolvedValueOnce({ ...data, reviewAvailability: 'UNAVAILABLE', reviewers: [],
        checksAvailability: 'AVAILABLE', checks: [check] })
      .mockResolvedValueOnce({ ...data, headSha: 'b'.repeat(40), reviewAvailability: 'AVAILABLE', reviewers: [],
        checksAvailability: 'UNAVAILABLE', checks: [] });
    const entry = () => useTaskPullRequestCache.getState().tasks.get(key.id)?.details.get('pr');
    const visible = () => visiblePullRequestDetails(entry(), Date.now());
    await loadPullRequestDetails(key, 'pr', read);
    vi.advanceTimersByTime(30_000);
    await loadPullRequestDetails(key, 'pr', read, true);
    expect(entry()?.error).toBeInstanceOf(ApiError);
    expect(visible()?.reviewers).toEqual([approved]);
    await loadPullRequestDetails(key, 'pr', read, true);
    expect(visible()?.reviewers).toEqual([approved]);
    expect(visible()?.checks).toEqual([check]);
    expect(entry()?.data?.reviewsNeedRetry).toBe(true);
    expect(entry()?.data?.checksNeedRetry).toBe(false);
    vi.advanceTimersByTime(30_000);
    expect(visible()?.reviewers).toEqual([]);
    expect(visible()?.reviewAvailability).toBe('UNAVAILABLE');
    expect(visible()?.checks).toEqual([check]);
    await loadPullRequestDetails(key, 'pr', read, true);
    expect(visible()?.headSha).toBe('b'.repeat(40));
    expect(visible()?.checks).toEqual([]);
  });

  it.each(['WORKSPACE_NOT_FOUND', 'TASK_NOT_FOUND'])('fences revoked data and reads fresh after restoring %s', async (code) => {
    const pending = deferred<typeof page>();
    const slow = vi.fn().mockReturnValue(pending.promise);
    const old = loadPullRequestPage(key, 0, slow);
    const denied = vi.fn().mockRejectedValue(new ApiError('denied', 404, { status: 404, code }));
    await loadPullRequestPage(key, 1, denied);
    expect(useTaskPullRequestCache.getState().tasks.get(key.id)?.pages.size).toBe(0);
    const restored = vi.fn().mockResolvedValue(page);
    await loadPullRequestPage(key, 0, restored);
    pending.finish({ ...page, hasMore: true });
    await old;
    expect(restored).toHaveBeenCalledTimes(1);
    expect(useTaskPullRequestCache.getState().tasks.get(key.id)?.pages.get(0)?.data?.hasMore).toBe(false);
  });

  it.each(['APP outage', 'new head', 'disabled integration'])('keeps fresh rows during unknown-head retry until %s', async (next) => {
    vi.useFakeTimers();
    const approved = { login: 'reviewer', state: 'APPROVED' };
    const headSha = 'a'.repeat(40);
    const outage = { workspaceId: 'workspace', taskId: 'task', prId: 'pr', headSha: null,
      reviewAvailability: 'UNAVAILABLE', checksAvailability: 'UNAVAILABLE', reviewers: [], checks: [] };
    const read = vi.fn()
      .mockResolvedValueOnce({ ...outage, headSha, reviewAvailability: 'AVAILABLE', reviewers: [approved] })
      .mockResolvedValueOnce(outage)
      .mockResolvedValueOnce(next === 'new head' ? { ...outage, headSha: 'b'.repeat(40), checksAvailability: 'AVAILABLE' }
        : next === 'disabled integration' ? { ...outage, reviewAvailability: 'NOT_CONFIGURED', checksAvailability: 'NOT_CONFIGURED' } : outage);
    const entry = () => useTaskPullRequestCache.getState().tasks.get(key.id)?.details.get('pr');
    const visible = () => visiblePullRequestDetails(entry(), Date.now());
    await loadPullRequestDetails(key, 'pr', read);
    vi.advanceTimersByTime(59_999);
    await loadPullRequestDetails(key, 'pr', read, true);
    expect(visible()?.headSha).toBe(headSha);
    expect(visible()?.reviewers).toEqual([approved]);
    expect(entry()?.data?.reviewsNeedRetry).toBe(true);
    if (next === 'APP outage') {
      vi.advanceTimersByTime(1);
      expect(visible()?.reviewers).toEqual([]);
    }
    // A retry failure must not make a subsequent activation treat the entry as a fresh read.
    await loadPullRequestDetails(key, 'pr', read);
    expect(read).toHaveBeenCalledTimes(3);
    expect(visible()?.reviewers).toEqual([]);
    expect(visible()?.headSha).toBe(next === 'new head' ? 'b'.repeat(40) : null);
  });

  it('keeps a 429 cooldown after invalidation without retaining earlier detail payloads', async () => {
    vi.useFakeTimers();
    const waiting = new ApiError('limited', 429, { status: 429, retryAfterSeconds: 10 });
    const detail = { workspaceId: 'workspace', taskId: 'task', prId: 'pr', headSha: 'a'.repeat(40),
      reviewAvailability: 'AVAILABLE', checksAvailability: 'UNAVAILABLE', reviewers: [{ login: 'old', state: 'APPROVED' }], checks: [] };
    const request = vi.fn().mockResolvedValueOnce(detail).mockRejectedValueOnce(waiting)
      .mockResolvedValue({ ...detail, reviewers: [] });
    const entry = () => useTaskPullRequestCache.getState().tasks.get(key.id)?.details.get('pr');
    await loadPullRequestDetails(key, 'pr', request);
    await loadPullRequestDetails(key, 'pr', request, true);
    expect(entry()?.data?.result.reviewers).toHaveLength(1);
    const retryAt = entry()?.retryAt;
    const list = vi.fn().mockResolvedValueOnce(page).mockRejectedValueOnce(waiting);
    await loadPullRequestPage(key, 0, list);
    await loadPullRequestPage(key, 0, list, true);
    invalidateTaskPullRequests('workspace', 'task');
    expect(entry()?.data).toBeUndefined();
    expect(entry()?.error).toBe(waiting);
    expect(entry()?.retryAt).toBe(retryAt);
    expect(useTaskPullRequestCache.getState().tasks.get(key.id)?.pages.get(0)?.data).toBeUndefined();
    await loadPullRequestPage(key, 0, list);
    expect(list).toHaveBeenCalledTimes(2);
    await loadPullRequestDetails(key, 'pr', request);
    expect(request).toHaveBeenCalledTimes(2);
    vi.advanceTimersByTime(10_000);
    await loadPullRequestDetails(key, 'pr', request);
    expect(request).toHaveBeenCalledTimes(3);
    expect(entry()?.data?.result.reviewers).toEqual([]);
  });
});
