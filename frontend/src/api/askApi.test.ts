import { describe, expect, it, vi } from 'vitest';
import { askProject, explainProject, fetchAiFeatures, fetchProjectHome } from './askApi';
import type { ApiRequest } from './boardApi';
import { AI_REQUEST_TIMEOUT_MS } from './aiApi';

const answering = (value: unknown) => vi.fn().mockResolvedValue(value);
const as = (mock: ReturnType<typeof answering>) => mock as unknown as ApiRequest;

describe('askApi', () => {
  it('posts the question with the long AI wait and drops null fields once', async () => {
    const request = answering({
      kind: 'LIST', gitKnown: true, changes: null, notUnderstood: null, ai: { state: 'NOT_USED', retryAfterSeconds: null },
      list: {
        filter: { assignee: 'none', status: null }, changed: [], total: 1, overdue: 0, drops: [],
        tasks: [{ id: 't1', key: null, title: 'A', boardId: 'b1', status: 'TODO', assignees: null, dueAt: null, blockedBy: [] }],
        choices: { people: [], sprints: [], labels: [] },
      },
    });
    const signal = new AbortController().signal;
    const answer = await askProject(as(request), { workspaceId: 'w1', question: 'x' }, signal);

    expect(request).toHaveBeenCalledWith('/api/v1/ai/project-questions', {
      method: 'POST', body: JSON.stringify({ workspaceId: 'w1', question: 'x' }), timeoutMs: AI_REQUEST_TIMEOUT_MS, signal,
    });
    expect(answer.changes).toBeUndefined();
    expect(answer.list?.filter).toEqual({ assignee: 'none' });
    expect(answer.list?.tasks[0]).toMatchObject({ assignees: [], blockedBy: [] });
    expect(answer.list?.tasks[0]).not.toHaveProperty('key');
    expect(answer.ai).toEqual({ state: 'NOT_USED' });
  });

  it('rejects a response that is not an answer', async () => {
    await expect(askProject(as(answering({ kind: 'SOMETHING' })), { workspaceId: 'w1' })).rejects.toThrow();
    await expect(askProject(as(answering({ kind: 'LIST' })), { workspaceId: 'w1' })).rejects.toThrow();
    await expect(explainProject(as(answering({ taskKeys: [] })), { workspaceId: 'w1' })).rejects.toThrow();
    await expect(fetchProjectHome(as(answering('<html>')), { workspaceId: 'w1' })).rejects.toThrow();
  });

  it('reads the home view of a board in the reader\'s time zone', async () => {
    const request = answering({ gitKnown: false, overdue: 2, ciFailing: 0, blocked: 1, unassigned: 0, changes: [] });
    const home = await fetchProjectHome(as(request), { workspaceId: 'w1', boardId: 'b1', timeZone: 'Asia/Ho_Chi_Minh' });
    expect(request).toHaveBeenCalledWith('/api/v1/ai/project-home?workspaceId=w1&boardId=b1&timeZone=Asia%2FHo_Chi_Minh', { signal: undefined });
    expect(home).toMatchObject({ gitKnown: false, overdue: 2, blocked: 1 });
  });

  it('treats any failure of the feature list as switched off', async () => {
    expect(await fetchAiFeatures(as(answering({ projectAsk: true, taskHelp: true, planning: true })))).toEqual({ projectAsk: true, taskHelp: true, planning: true });
    expect(await fetchAiFeatures(as(answering({ projectAsk: true })))).toEqual({ projectAsk: true, taskHelp: false, planning: false });
    expect(await fetchAiFeatures(vi.fn().mockRejectedValue(new Error('404')) as unknown as ApiRequest)).toEqual({ projectAsk: false, taskHelp: false, planning: false });
    expect(await fetchAiFeatures(as(answering(undefined)))).toEqual({ projectAsk: false, taskHelp: false, planning: false });
  });
});
