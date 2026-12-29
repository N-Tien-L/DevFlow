import { executeBoardBulkAction, listTasks, moveTask, type ApiRequest } from '../api/boardApi';
import { retryAfterSeconds } from '../api/problemDetail';
import { ApiError } from '../types/board';

export interface MovedTask {
  taskId: string;
  fromColumnId: string;
  fromPosition: number;
}

export interface RestoreResult {
  totalCount: number;
  succeededCount: number;
  failedCount: number;
  /** False when the tasks are back in their columns, but not all at their old places. */
  ordered: boolean;
}

const MAX_WAITS = 3;

function pause(seconds: number, signal: AbortSignal) {
  return new Promise<void>((resolve) => {
    if (signal.aborted) { resolve(); return; }
    const done = () => { clearTimeout(timer); signal.removeEventListener('abort', done); resolve(); };
    const timer = setTimeout(done, seconds * 1000);
    signal.addEventListener('abort', done);
  });
}

/**
 * Brings many tasks back to the columns and places they had. One request per column moves them back, which puts
 * them at the end; then only those that belong further up are moved singly, from the top down.
 */
export async function restoreMovedTasks(
  request: ApiRequest, boardId: string, entries: MovedTask[], signal: AbortSignal,
): Promise<RestoreResult> {
  const result: RestoreResult = { totalCount: 0, succeededCount: 0, failedCount: 0, ordered: true };
  const byColumn = new Map<string, MovedTask[]>();
  for (const entry of [...entries].sort((left, right) => left.fromPosition - right.fromPosition)) {
    byColumn.set(entry.fromColumnId, [...(byColumn.get(entry.fromColumnId) ?? []), entry]);
  }
  const returned = new Map<string, MovedTask[]>();
  for (const [columnId, moved] of byColumn) {
    if (signal.aborted) return result;
    const answer = await executeBoardBulkAction(
      request, boardId, { action: 'MOVE', taskIds: moved.map((entry) => entry.taskId), destinationColumnId: columnId }, signal,
    );
    result.totalCount += answer.totalCount;
    result.succeededCount += answer.succeededCount;
    result.failedCount += answer.failedCount;
    const failed = new Set(answer.results.filter((item) => item.status === 'FAILED').map((item) => item.taskId));
    returned.set(columnId, moved.filter((entry) => !failed.has(entry.taskId)));
  }

  let waits = 0;
  const place = async (entry: MovedTask) => {
    for (;;) {
      try {
        await moveTask(request, entry.taskId, entry.fromColumnId, entry.fromPosition, signal);
        return;
      } catch (reason) {
        if (signal.aborted || !(reason instanceof ApiError)) throw reason;
        // Somebody deleted or archived it in the meantime, so it has no place any more.
        if (reason.status === 404) return;
        if (reason.status !== 429 || waits >= MAX_WAITS) throw reason;
        waits += 1;
        await pause(retryAfterSeconds(reason) ?? 5, signal);
        if (signal.aborted) throw reason;
      }
    }
  };
  try {
    for (const [columnId, moved] of returned) {
      if (signal.aborted) return result;
      if (moved.length === 0) continue;
      const others = (await listTasks(request, columnId, 0, signal)).totalElements - moved.length;
      for (const [index, entry] of moved.entries()) {
        if (signal.aborted) return result;
        // The tasks above it are placed already, so this one now stands at others + index.
        if (entry.fromPosition < others + index) await place(entry);
      }
    }
  } catch (reason) {
    if (signal.aborted) throw reason;
    result.ordered = false;
  }
  return result;
}
