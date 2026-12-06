import { useCallback, useEffect, useRef, useState } from 'react';
import type { ApiRequest } from '../api/boardApi';
import { fetchTaskGitSummaries } from '../api/gitciApi';
import { ApiError } from '../types/board';
import type { TaskGitSummary } from '../types/gitci';

function formatGitSummaryError(reason: unknown): string {
  if (reason instanceof ApiError) {
    if (reason.status === 429) {
      return `Tải thông tin Git/CI bị giới hạn tốc độ. Thử lại sau ${reason.problem?.retryAfterSeconds ?? 5} giây.`;
    }
    if (reason.status === 401) return 'Phiên đăng nhập hết hạn; chưa tải được thông tin Git/CI.';
    if (reason.status === 403 || reason.status === 404) return 'Không còn quyền xem dữ liệu Git/CI của workspace này.';
    if (reason.status >= 500 || reason.status === 0) return 'Không tải được trạng thái Git/CI lúc này. Bảng Kanban vẫn hoạt động bình thường.';
    return reason.message;
  }
  return 'Không tải được trạng thái Git/CI lúc này. Bảng Kanban vẫn hoạt động bình thường.';
}

function isAbortError(reason: unknown): boolean {
  return (
    (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError') ||
    (reason instanceof ApiError && reason.message === 'Yêu cầu đã bị hủy.')
  );
}

export interface UseBoardGitSummariesResult {
  summariesByTaskId: ReadonlyMap<string, TaskGitSummary>;
  loading: boolean;
  error: string | null;
  stale: boolean;
  refreshAll(taskIds: readonly string[]): void;
  refreshSubset(taskIds: readonly string[], options?: { debounced?: boolean }): void;
}

/**
 * Manages board-scoped Git & CI badge summaries with strict context-generation guards,
 * per-task monotonic sequence ordering (preventing older full refreshes or overlapping subset
 * fetches from dropping or regressing newer updates), debounced realtime subset refreshes,
 * and degraded-mode isolation so GitCI read failures never block Kanban interactions.
 */
export function useBoardGitSummaries({
  request,
  workspaceId,
  boardId,
  sessionGeneration,
  enabled,
}: {
  request: ApiRequest;
  workspaceId: string;
  boardId?: string;
  sessionGeneration: number;
  enabled: boolean;
}): UseBoardGitSummariesResult {
  const [summariesByTaskId, setSummariesByTaskId] = useState<ReadonlyMap<string, TaskGitSummary>>(() => new Map());
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [stale, setStale] = useState(false);

  const contextGenerationRef = useRef(0);
  const requestSeqRef = useRef(0);
  const taskWriteSeqRef = useRef(new Map<string, number>());
  const fullControllerRef = useRef<AbortController | null>(null);
  const activeControllersRef = useRef(new Set<AbortController>());
  const subsetTimerRef = useRef<number | undefined>(undefined);
  const pendingSubsetRef = useRef(new Set<string>());
  const hasLoadedOnceRef = useRef(false);

  const abortAllRequests = useCallback(() => {
    fullControllerRef.current = null;
    for (const controller of activeControllersRef.current) {
      controller.abort();
    }
    activeControllersRef.current.clear();
  }, []);

  useEffect(() => {
    contextGenerationRef.current += 1;
    requestSeqRef.current = 0;
    taskWriteSeqRef.current.clear();
    abortAllRequests();
    if (subsetTimerRef.current !== undefined) {
      window.clearTimeout(subsetTimerRef.current);
      subsetTimerRef.current = undefined;
    }
    pendingSubsetRef.current.clear();
    hasLoadedOnceRef.current = false;
    setSummariesByTaskId(new Map());
    setLoading(false);
    setError(null);
    setStale(false);
  }, [abortAllRequests, boardId, enabled, sessionGeneration, workspaceId]);

  const executeFetch = useCallback(async (taskIds: readonly string[], mode: 'replace' | 'merge') => {
    if (!enabled || !workspaceId || !boardId) return;
    const uniqueIds = [...new Set(taskIds.filter((id) => id.trim().length > 0))];
    const generation = contextGenerationRef.current;
    const seq = ++requestSeqRef.current;

    if (uniqueIds.length === 0) {
      if (mode === 'replace') {
        fullControllerRef.current?.abort();
        fullControllerRef.current = null;
        setSummariesByTaskId((current) => {
          const next = new Map<string, TaskGitSummary>();
          for (const [id, existing] of current) {
            if ((taskWriteSeqRef.current.get(id) ?? 0) > seq) next.set(id, existing);
          }
          for (const [id, lastWrite] of taskWriteSeqRef.current) {
            if (lastWrite <= seq) taskWriteSeqRef.current.delete(id);
          }
          return next;
        });
        setError(null);
        setStale(false);
      }
      return;
    }

    // A newer full refresh supersedes any older in-flight full refresh, while overlapping subset
    // refreshes run concurrently without aborting each other (stale responses are filtered per task
    // by monotonic request sequence).
    if (mode === 'replace' && fullControllerRef.current) {
      fullControllerRef.current.abort();
      activeControllersRef.current.delete(fullControllerRef.current);
      fullControllerRef.current = null;
    }
    const controller = new AbortController();
    activeControllersRef.current.add(controller);
    if (mode === 'replace') fullControllerRef.current = controller;

    if (mode === 'replace') setLoading(true);
    try {
      const fetched = await fetchTaskGitSummaries(request, workspaceId, uniqueIds, controller.signal);
      if (controller.signal.aborted || generation !== contextGenerationRef.current) return;
      hasLoadedOnceRef.current = true;
      setSummariesByTaskId((current) => {
        if (mode === 'replace') {
          const idSet = new Set(uniqueIds);
          const next = new Map<string, TaskGitSummary>();
          // Preserve entries already written by a newer subset request started after this full refresh.
          for (const [id, existing] of current) {
            if ((taskWriteSeqRef.current.get(id) ?? 0) > seq && idSet.has(id)) {
              next.set(id, existing);
            }
          }
          for (const id of uniqueIds) {
            if ((taskWriteSeqRef.current.get(id) ?? 0) > seq) continue;
            taskWriteSeqRef.current.set(id, seq);
            const item = fetched.get(id);
            if (item) next.set(id, item);
          }
          for (const [id, lastWrite] of taskWriteSeqRef.current) {
            if (!idSet.has(id) && lastWrite <= seq) taskWriteSeqRef.current.delete(id);
          }
          return next;
        }
        const next = new Map(current);
        for (const id of uniqueIds) {
          if ((taskWriteSeqRef.current.get(id) ?? 0) > seq) continue;
          taskWriteSeqRef.current.set(id, seq);
          const item = fetched.get(id);
          if (item) next.set(id, item);
          else next.delete(id);
        }
        return next;
      });
      setError(null);
      setStale(false);
    } catch (reason) {
      if (controller.signal.aborted || generation !== contextGenerationRef.current || isAbortError(reason)) return;
      if (reason instanceof ApiError && (reason.status === 401 || reason.status === 403 || reason.status === 404)) {
        taskWriteSeqRef.current.clear();
        setSummariesByTaskId(new Map());
        setStale(false);
        setError(formatGitSummaryError(reason));
        return;
      }
      setError(formatGitSummaryError(reason));
      if (hasLoadedOnceRef.current) setStale(true);
    } finally {
      activeControllersRef.current.delete(controller);
      if (mode === 'replace' && fullControllerRef.current === controller) {
        fullControllerRef.current = null;
        if (generation === contextGenerationRef.current) setLoading(false);
      }
    }
  }, [boardId, enabled, request, workspaceId]);

  const refreshAll = useCallback((taskIds: readonly string[]) => {
    void executeFetch(taskIds, 'replace');
  }, [executeFetch]);

  const refreshSubset = useCallback((taskIds: readonly string[], options?: { debounced?: boolean }) => {
    if (!enabled || !workspaceId || !boardId) return;
    for (const id of taskIds) {
      if (id.trim().length > 0) pendingSubsetRef.current.add(id);
    }
    if (pendingSubsetRef.current.size === 0) return;

    const flush = () => {
      subsetTimerRef.current = undefined;
      const batch = [...pendingSubsetRef.current];
      pendingSubsetRef.current.clear();
      if (batch.length > 0) void executeFetch(batch, 'merge');
    };

    if (options?.debounced === false) {
      if (subsetTimerRef.current !== undefined) {
        window.clearTimeout(subsetTimerRef.current);
        subsetTimerRef.current = undefined;
      }
      flush();
      return;
    }

    if (subsetTimerRef.current !== undefined) window.clearTimeout(subsetTimerRef.current);
    subsetTimerRef.current = window.setTimeout(flush, 150);
  }, [boardId, enabled, executeFetch, workspaceId]);

  useEffect(() => () => {
    abortAllRequests();
    if (subsetTimerRef.current !== undefined) window.clearTimeout(subsetTimerRef.current);
  }, [abortAllRequests]);

  return { summariesByTaskId, loading, error, stale, refreshAll, refreshSubset };
}
