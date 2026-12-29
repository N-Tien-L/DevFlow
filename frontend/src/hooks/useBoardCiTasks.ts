import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { listTasks, type ApiRequest } from '../api/boardApi';
import { fetchTaskGitSummaries } from '../api/gitciApi';
import { mapWithConcurrency } from '../board/boardSyncCoordinator';
import type { ColumnResponse, TaskListItem } from '../types/board';
import type { TaskGitCiSummary, TaskGitSummary } from '../types/gitci';

const COLUMN_CONCURRENCY = 4;

/** A task of the board with at least one linked CI run. */
export interface CiTask {
  task: TaskListItem;
  summary: TaskGitSummary;
  ci: TaskGitCiSummary;
}

interface ColumnPart {
  rows: CiTask[];
  taskIds: string[];
  total: number;
  nextPage: number;
  totalPages: number;
  /** The column changed between two of its pages, so a task may have slipped past the reading. */
  drifted: boolean;
  error?: unknown;
}

const EMPTY: ColumnPart = { rows: [], taskIds: [], total: 0, nextPage: 0, totalPages: 1, drifted: false };

const ranAt = ({ ci }: CiTask) => (ci.finishedAt ? Date.parse(ci.finishedAt) : Number.POSITIVE_INFINITY);

/** The latest run first; a run without an end is still going. */
function byLatestRun(left: CiTask, right: CiTask) {
  const [a, b] = [ranAt(left), ranAt(right)];
  return a === b ? left.task.taskKey.localeCompare(right.task.taskKey, undefined, { numeric: true }) : b > a ? 1 : -1;
}

/**
 * The CI results of a board, read as the board reads them: a page of each column, then the summaries of its tasks.
 * One column that fails keeps what it had and leaves the others alone.
 */
export function useBoardCiTasks({ request, workspaceId, columns, enabled }: {
  request: ApiRequest;
  workspaceId: string;
  columns: readonly ColumnResponse[];
  enabled: boolean;
}) {
  const [parts, setParts] = useState<ReadonlyMap<string, ColumnPart>>(() => new Map());
  const [loading, setLoading] = useState(true);
  const partsRef = useRef(parts);
  partsRef.current = parts;
  const controllerRef = useRef<AbortController | null>(null);
  const startedRef = useRef<unknown>(null);

  const run = useCallback(async (mode: 'reload' | 'more') => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const { signal } = controller;
    setLoading(true);
    const wanted = columns.filter((column) => {
      const part = partsRef.current.get(column.id);
      return mode === 'reload' || !part || part.nextPage < part.totalPages;
    });
    await mapWithConcurrency(wanted, COLUMN_CONCURRENCY, async (column) => {
      const known = partsRef.current.get(column.id) ?? EMPTY;
      let part = mode === 'reload' ? EMPTY : known;
      // A reload reads again as many pages as were shown.
      const end = mode === 'reload' ? Math.max(1, known.nextPage) : known.nextPage + 1;
      try {
        while (!signal.aborted && part.nextPage < end && part.nextPage < part.totalPages) {
          const page = await listTasks(request, column.id, part.nextPage, signal);
          if (signal.aborted) return;
          const summaries = await fetchTaskGitSummaries(request, workspaceId, page.items.map((task) => task.id), signal);
          const rows = page.items.flatMap((task) => {
            const summary = summaries.get(task.id);
            return summary?.ci ? [{ task, summary, ci: summary.ci }] : [];
          });
          const seen = new Set(part.taskIds);
          part = {
            drifted: part.drifted || (part.nextPage > 0 && (page.totalElements !== part.total || page.items.some((task) => seen.has(task.id)))),
            rows: [...part.rows, ...rows],
            taskIds: [...part.taskIds, ...page.items.map((task) => task.id)],
            total: page.totalElements,
            nextPage: part.nextPage + 1,
            totalPages: page.totalPages,
          };
        }
      } catch (error) {
        part = { ...known, error };
      }
      if (!signal.aborted) setParts((current) => new Map(current).set(column.id, part));
    });
    if (!signal.aborted) setLoading(false);
  }, [columns, request, workspaceId]);

  useEffect(() => {
    // Once for each set of columns: coming back from a detail keeps the list, a board that was read again reads it anew.
    if (!enabled || startedRef.current === run) return;
    startedRef.current = run;
    void run('reload');
  }, [enabled, run]);

  // Without a board nobody may see what was read from it.
  useEffect(() => {
    if (workspaceId) return;
    controllerRef.current?.abort();
    setParts(new Map());
  }, [workspaceId]);

  useEffect(() => () => {
    controllerRef.current?.abort();
    startedRef.current = null;
  }, []);

  return useMemo(() => {
    const read = columns.flatMap((column) => parts.get(column.id) ?? []);
    const failed = columns.filter((column) => parts.get(column.id)?.error !== undefined);
    // A task that moved while its pages were read can come twice.
    const rows = [...new Map(read.flatMap((part) => part.rows).map((row) => [row.task.id, row])).values()].sort(byLatestRun);
    const settled = columns.every((column) => parts.has(column.id));
    const hasMore = read.some((part) => part.error === undefined && part.nextPage < part.totalPages);
    const taskCount = new Set(read.flatMap((part) => part.taskIds)).size;
    const total = read.reduce((sum, part) => sum + part.total, 0);
    return {
      rows,
      loading,
      /** Every column has answered or failed at least once. */
      settled,
      read: taskCount,
      total,
      hasMore,
      /** Tasks moved while they were read: the list may lack some even when every page was read. */
      drifted: read.some((part) => part.drifted) || (settled && !hasMore && failed.length === 0 && taskCount !== total),
      failedColumns: failed.map((column) => column.name),
      error: failed.length > 0 ? parts.get(failed[0].id)?.error : undefined,
      reload: () => void run('reload'),
      loadMore: () => void run('more'),
    };
  }, [columns, loading, parts, run]);
}
