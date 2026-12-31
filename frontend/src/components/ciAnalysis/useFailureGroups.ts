import { useCallback, useEffect, useRef, useState } from 'react';
import { fetchCiAnalysisStates } from '../../api/aiApi';
import { getTaskDetail } from '../../api/boardApi';
import { fetchCiFailureGroups } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { mapWithConcurrency } from '../../board/boardSyncCoordinator';
import type { CiAnalysisStateItem } from '../../types/ai';
import type { CiFailureGroup } from '../../types/gitci';

/** The tasks that a closed row names. The others are read when the row is opened. */
export const NAMED_TASKS = 3;

export type GroupState = 'FAILING' | 'FIXED';

export interface FailureList {
  items: CiFailureGroup[];
  page: number;
  hasMore: boolean;
  repositoryCount: number;
  loaded: boolean;
  loading: boolean;
  error: unknown;
}

const EMPTY: FailureList = { items: [], page: -1, hasMore: false, repositoryCount: 0, loaded: false, loading: true, error: null };

/**
 * The failure groups of a board, a page at a time, with what the AI knows about them (one request per page) and the keys
 * of the tasks that they affect. A part that cannot be read leaves the rows in place.
 */
export function useFailureGroups(workspaceId: string, boardId: string) {
  const { request } = useAuth();
  const [lists, setLists] = useState<Record<GroupState, FailureList>>({ FAILING: EMPTY, FIXED: EMPTY });
  /** By pipeline; a `null` stands for a state that could not be read. */
  const [states, setStates] = useState<ReadonlyMap<string, CiAnalysisStateItem | null>>(() => new Map());
  const [keys, setKeys] = useState<ReadonlyMap<string, string>>(() => new Map());
  const asked = useRef(new Set<string>());
  const controllerRef = useRef(new AbortController());

  const readStates = useCallback(async (pipelineIds: string[]) => {
    const { signal } = controllerRef.current;
    if (pipelineIds.length === 0) return;
    try {
      const items = await fetchCiAnalysisStates(request, workspaceId, pipelineIds, signal);
      if (signal.aborted) return;
      setStates((previous) => {
        const next = new Map(previous);
        // A run that the AI does not name has no analysis: only its summary.
        for (const pipelineId of pipelineIds) {
          next.set(pipelineId, items.find((item) => item.pipelineId === pipelineId) ?? { pipelineId, state: 'NONE', reason: null, summaryMarkdown: null });
        }
        return next;
      });
    } catch {
      if (signal.aborted) return;
      setStates((previous) => new Map([...previous, ...pipelineIds.map((id) => [id, null] as const)]));
    }
  }, [request, workspaceId]);

  const readKeys = useCallback(async (taskIds: string[]) => {
    const { signal } = controllerRef.current;
    const missing = [...new Set(taskIds)].filter((id) => !asked.current.has(id));
    missing.forEach((id) => asked.current.add(id));
    await mapWithConcurrency(missing, 3, async (taskId) => {
      try {
        const task = await getTaskDetail(request, taskId, signal);
        if (!signal.aborted) setKeys((previous) => new Map(previous).set(taskId, task.taskKey));
      } catch {
        asked.current.delete(taskId);
      }
    });
  }, [request]);

  const load = useCallback(async (state: GroupState, page: number) => {
    const { signal } = controllerRef.current;
    setLists((previous) => ({ ...previous, [state]: { ...previous[state], loading: true, error: null } }));
    try {
      const result = await fetchCiFailureGroups(request, workspaceId, boardId, state, page, 20, signal);
      if (signal.aborted) return;
      setLists((previous) => {
        const before = page === 0 ? [] : previous[state].items;
        const seen = new Set(before.map((item) => item.failureId));
        return {
          ...previous,
          [state]: {
            items: [...before, ...result.items.filter((item) => !seen.has(item.failureId))],
            page, hasMore: result.hasMore, repositoryCount: result.repositoryCount, loaded: true, loading: false, error: null,
          },
        };
      });
      void readStates(result.items.map((item) => item.pipelineId));
      void readKeys(result.items.flatMap((item) => item.taskIds.slice(0, NAMED_TASKS)));
    } catch (error) {
      if (!signal.aborted) setLists((previous) => ({ ...previous, [state]: { ...previous[state], loading: false, error } }));
    }
  }, [boardId, readKeys, readStates, request, workspaceId]);

  const reload = useCallback(() => {
    void load('FAILING', 0);
    void load('FIXED', 0);
  }, [load]);

  useEffect(() => {
    if (!workspaceId) return undefined;
    controllerRef.current = new AbortController();
    asked.current.clear();
    reload();
    return () => controllerRef.current.abort();
  }, [reload, workspaceId]);

  const retryStates = () => {
    const failed = [...states].flatMap(([id, item]) => (item ? [] : [id]));
    setStates((previous) => new Map([...previous].filter(([, item]) => item)));
    // The server takes at most 50 at a time.
    for (let from = 0; from < failed.length; from += 50) void readStates(failed.slice(from, from + 50));
  };

  return { lists, states, keys, readKeys, load, reload, retryStates, statesFailed: [...states.values()].some((item) => item === null) };
}
