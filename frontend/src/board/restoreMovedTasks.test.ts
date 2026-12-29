import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import { ApiError } from '../types/board';
import { restoreMovedTasks } from './restoreMovedTasks';

/** A server that orders tasks as the real one does: a bulk move appends, a single move inserts. */
function server(columns: Record<string, string[]>, refuse: (move: number) => ApiError | null = () => null) {
  let moves = 0;
  const take = (id: string) => { for (const list of Object.values(columns)) if (list.includes(id)) list.splice(list.indexOf(id), 1); };
  const request = async (path: string, init?: RequestInit) => {
    const body = init?.body ? JSON.parse(String(init.body)) : null;
    if (path.endsWith('/bulk-actions')) {
      for (const id of body.taskIds) { take(id); columns[body.destinationColumnId].push(id); }
      return { totalCount: body.taskIds.length, succeededCount: body.taskIds.length, failedCount: 0, results: [] };
    }
    if (path.endsWith('/move')) {
      moves += 1;
      const problem = refuse(moves);
      if (problem) throw problem;
      const id = path.split('/').at(-2)!;
      take(id);
      columns[body.columnId].splice(body.position, 0, id);
      return {};
    }
    return { items: [], totalElements: columns[path.split('/')[4]].length };
  };
  return { request: request as unknown as ApiRequest, moves: () => moves };
}
const moved = (column: string, ids: string[], from = 0) => ids.map((taskId, index) => ({ taskId, fromColumnId: column, fromPosition: from + index }));
const run = (request: ApiRequest, entries: ReturnType<typeof moved>) => restoreMovedTasks(request, 'board', entries, new AbortController().signal);

describe('restoreMovedTasks', () => {
  afterEach(() => vi.useRealTimers());

  it('puts the first six of nine tasks back in front of the other three', async () => {
    const columns = { todo: ['7', '8', '9'], done: ['1', '2', '3', '4', '5', '6'] };
    const { request } = server(columns);
    const result = await run(request, moved('todo', ['1', '2', '3', '4', '5', '6']));
    expect(columns).toEqual({ todo: ['1', '2', '3', '4', '5', '6', '7', '8', '9'], done: [] });
    expect(result).toMatchObject({ succeededCount: 6, failedCount: 0, ordered: true });
  });

  it('restores scattered places in several columns and moves only what is out of place', async () => {
    const columns = { a: ['a2', 'a4'], b: ['b1'], done: ['a1', 'a3', 'a5', 'b2', 'b3', 'b4'] };
    const { request, moves } = server(columns);
    await run(request, [
      { taskId: 'a5', fromColumnId: 'a', fromPosition: 4 }, { taskId: 'a1', fromColumnId: 'a', fromPosition: 0 },
      { taskId: 'a3', fromColumnId: 'a', fromPosition: 2 }, ...moved('b', ['b2', 'b3', 'b4'], 1),
    ]);
    expect(columns).toEqual({ a: ['a1', 'a2', 'a3', 'a4', 'a5'], b: ['b1', 'b2', 'b3', 'b4'], done: [] });
    expect(moves()).toBe(2);
  });

  it('waits when the server asks for it, and goes on', async () => {
    vi.useFakeTimers();
    const columns = { todo: ['x'], done: ['1', '2'] };
    const { request } = server(columns, (move) => move === 2 ? new ApiError('Slow down', 429, { status: 429, retryAfterSeconds: 20 }) : null);
    const running = run(request, moved('todo', ['1', '2']));
    await vi.advanceTimersByTimeAsync(19_000);
    expect(columns.todo).toEqual(['1', 'x', '2']);
    await vi.advanceTimersByTimeAsync(2_000);
    expect(await running).toMatchObject({ ordered: true });
    expect(columns.todo).toEqual(['1', '2', 'x']);
  });

  it('says when the places could not be restored', async () => {
    const columns = { todo: ['x'], done: ['1', '2'] };
    const { request } = server(columns, () => new ApiError('Down', 503));
    expect(await run(request, moved('todo', ['1', '2']))).toMatchObject({ succeededCount: 2, ordered: false });
    expect(columns.todo).toEqual(['x', '1', '2']);
  });
});
