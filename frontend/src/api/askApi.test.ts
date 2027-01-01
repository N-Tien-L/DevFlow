import { describe, expect, it, vi } from 'vitest';
import { askProject, explainProject, fetchAiFeatures, fetchDeadlineRisks, fetchProjectHome } from './askApi';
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
    const request = answering({
      gitKnown: false, overdue: 2, ciFailing: 0, blocked: 1, unassigned: 0, atRisk: 1,
      atRiskTasks: [{
        id: 't1', key: 'T-017', title: 'Thanh toán VNPay', boardId: 'b1', severity: 'MEDIUM',
        reasons: [{ code: 'NOT_FINISHED', hours: 55 }, { code: 'LARGE', hours: 55 }],
      }],
      changes: [],
    });
    const home = await fetchProjectHome(as(request), { workspaceId: 'w1', boardId: 'b1', timeZone: 'Asia/Ho_Chi_Minh' });
    expect(request).toHaveBeenCalledWith('/api/v1/ai/project-home?workspaceId=w1&boardId=b1&timeZone=Asia%2FHo_Chi_Minh', { signal: undefined });
    expect(home).toMatchObject({
      gitKnown: false, overdue: 2, blocked: 1, atRisk: 1,
      atRiskTasks: [{ id: 't1', key: 'T-017', title: 'Thanh toán VNPay', boardId: 'b1', severity: 'MEDIUM', reasons: [{ code: 'NOT_FINISHED', hours: 55 }, { code: 'LARGE', hours: 55 }] }],
    });
  });

  it('reads the deadline risk labels of a board and drops unusable items', async () => {
    const request = answering({
      gitKnown: true,
      items: [
        { taskId: 't1', severity: 'HIGH', reasons: [{ code: 'OVERDUE', hours: 3 }, { code: 'CI_FAILED', hours: 3 }] },
        { taskId: 't2', severity: 'NOPE', reasons: [{ code: 'OVERDUE', hours: 3 }] },
        { taskId: 't3', severity: 'LOW', reasons: [{ code: 'UNKNOWN_CODE', hours: 3 }] },
      ],
    });
    const signal = new AbortController().signal;
    const risks = await fetchDeadlineRisks(as(request), { workspaceId: 'w1', boardId: 'b1', timeZone: 'Asia/Ho_Chi_Minh' }, signal);

    expect(request).toHaveBeenCalledWith('/api/v1/ai/deadline-risks?workspaceId=w1&boardId=b1&timeZone=Asia%2FHo_Chi_Minh', { signal });
    expect(risks).toEqual({
      gitKnown: true,
      items: [{ taskId: 't1', severity: 'HIGH', reasons: [{ code: 'OVERDUE', hours: 3 }, { code: 'CI_FAILED', hours: 3 }] }],
    });
    await expect(fetchDeadlineRisks(as(answering({ gitKnown: true })), { workspaceId: 'w1' })).rejects.toThrow();
  });

  it('treats any failure of the feature list as switched off', async () => {
    expect(await fetchAiFeatures(as(answering({ projectAsk: true, taskHelp: true, planning: true })))).toEqual({ projectAsk: true, taskHelp: true, planning: true, riskLabels: false });
    expect(await fetchAiFeatures(as(answering({ projectAsk: true, riskLabels: true })))).toEqual({ projectAsk: true, taskHelp: false, planning: false, riskLabels: true });
    expect(await fetchAiFeatures(vi.fn().mockRejectedValue(new Error('404')) as unknown as ApiRequest)).toEqual({ projectAsk: false, taskHelp: false, planning: false, riskLabels: false });
    expect(await fetchAiFeatures(as(answering(undefined)))).toEqual({ projectAsk: false, taskHelp: false, planning: false, riskLabels: false });
  });
});
