import { describe, expect, it, vi } from 'vitest';
import { fetchCiAnalysis, fetchCiAnalysisSettings, fetchCiAnalysisStates, requestCiAnalysis, runAssistantAction, saveCiAnalysisSettings } from './aiApi';
import { createTaskComment, listTaskComments, type ApiRequest } from './boardApi';
import { deleteCiTeamFix, dismissCiFixPrompt, fetchCiFailureGroups, fetchCiTeamFix, fetchTaskCiStatus, saveCiTeamFix } from './gitciApi';

const ID = '11111111-1111-4111-8111-111111111111';
const server = (answer: unknown) => {
  const spy = vi.fn(async (...args: unknown[]) => { void args; return answer; });
  return { request: spy as unknown as ApiRequest, spy };
};
const analysis = { state: 'READY', shared: false, lastAttemptFailed: false,
  analysis: { summary: 'Java cũ', steps: ['Đổi Java'], caveats: [], confidence: 'HIGH' } };
const fix = { failureId: ID, summary: 'Đặt Java 21 cho cả hai job', version: 0, verified: true, canDelete: false,
  confirmedAt: '2026-12-31T08:00:00Z',
  source: { repositoryName: 'org/api', runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), url: null, occurredAt: '2026-12-31T07:00:00Z', taskId: ID } };

describe('clients of the CI and AI flow', () => {
  it('reads every state of an analysis and refuses a malformed one', async () => {
    for (const state of ['NONE', 'WAITING', 'RUNNING', 'TEAM_FIX', 'SKIPPED', 'FAILED']) {
      await expect(fetchCiAnalysis(server({ state, shared: false, lastAttemptFailed: false }).request, 't'))
        .resolves.toMatchObject({ state, analysis: null });
    }
    await expect(fetchCiAnalysis(server(analysis).request, 't')).resolves.toMatchObject({ state: 'READY', analysis: { diff: null } });
    for (const bad of [null, {}, { ...analysis, analysis: null }, { ...analysis, state: 'OTHER' }, { ...analysis, analysis: { summary: 'x' } }]) {
      await expect(fetchCiAnalysis(server(bad).request, 't')).rejects.toMatchObject({ status: 0 });
    }
    const ask = server({ state: 'RUNNING', shared: false, lastAttemptFailed: false });
    await requestCiAnalysis(ask.request, 't');
    expect(ask.spy).toHaveBeenCalledWith('/api/v1/ai/tasks/t/ci-analysis', expect.objectContaining({ method: 'POST' }));
  });

  it('reads states and settings', async () => {
    const states = server({ items: [{ pipelineId: 'p', state: 'SKIPPED', reason: 'LIMIT' }] });
    await expect(fetchCiAnalysisStates(states.request, 'w', ['p'])).resolves.toEqual([{ pipelineId: 'p', state: 'SKIPPED', reason: 'LIMIT', summaryMarkdown: null }]);
    await expect(fetchCiAnalysisStates(states.request, 'w', [])).resolves.toEqual([]);
    const settings = { available: true, enabled: true, dailyLimit: 50, language: 'vi' as const, usedToday: 1, canEdit: true };
    await expect(fetchCiAnalysisSettings(server(settings).request, 'w')).resolves.toEqual(settings);
    await expect(saveCiAnalysisSettings(server({}).request, 'w', { enabled: true, dailyLimit: 5, language: 'en' })).rejects.toMatchObject({ status: 0 });
  });

  it('accepts an assistant result only when it fits the action', async () => {
    const ok = server({ action: 'DRAFT_FIX', kind: 'FIX', fix: { sign: '', cause: 'c', summary: 'Đổi phiên bản Java' } });
    await expect(runAssistantAction(ok.request, 't', { action: 'DRAFT_FIX' })).resolves.toMatchObject({ kind: 'FIX' });
    await expect(runAssistantAction(ok.request, 't', { action: 'CREATE_CHECKLIST' })).rejects.toMatchObject({ status: 0 });
    await expect(runAssistantAction(server({ action: 'CREATE_CHECKLIST', kind: 'CHECKLIST', items: [] }).request, 't', { action: 'CREATE_CHECKLIST' }))
      .rejects.toMatchObject({ status: 0 });
  });

  it('reads the CI status, groups and the team fix, and writes without approval', async () => {
    await expect(fetchTaskCiStatus(server({ state: 'FAILING', askToSave: false, failureId: ID, runUrl: 'javascript:1' }).request, 'w', 't'))
      .resolves.toMatchObject({ state: 'FAILING', runUrl: null });
    await expect(fetchTaskCiStatus(server({ state: 'BROKEN' }).request, 'w', 't')).rejects.toMatchObject({ status: 0 });
    await expect(fetchCiFailureGroups(server({ items: [{}], hasMore: false, repositoryCount: 1 }).request, 'w', 'b', 'FIXED'))
      .rejects.toMatchObject({ status: 0 });
    await expect(fetchCiTeamFix(server({ enabled: true, grouped: true, fix }).request, 'w', ID)).resolves.toMatchObject({ fix: { verified: true } });
    await expect(fetchCiTeamFix(server({ enabled: false }).request, 'w', ID)).resolves.toEqual({ enabled: false, grouped: false, fix: null });
    const save = server(fix);
    await saveCiTeamFix(save.request, 'w', ID, { summary: fix.summary, version: 0 });
    expect(save.spy.mock.calls[0]).toEqual([`/api/v1/gitci/workspaces/w/failures/${ID}/resolution`, expect.objectContaining({ method: 'PUT' })]);
    const other = server(undefined);
    await deleteCiTeamFix(other.request, 'w', ID, 2);
    await dismissCiFixPrompt(other.request, 'w', ID);
    expect(other.spy.mock.calls.map((call) => call[0])).toEqual([
      `/api/v1/gitci/workspaces/w/failures/${ID}/resolution?version=2`,
      `/api/v1/gitci/workspaces/w/failures/${ID}/fix-prompt/dismissal`,
    ]);
  });

  it('names files of a comment and drops entries that are not files', async () => {
    const send = server({ id: 'c', content: '', attachments: [{ nope: true }] });
    await expect(createTaskComment(send.request, 't', '', [], ['a'])).resolves.toMatchObject({ attachments: [] });
    expect(JSON.parse((send.spy.mock.calls[0][1] as { body: string }).body)).toEqual({ content: '', mentions: [], attachmentIds: ['a'] });
    const page = server({ items: [{ id: 'c' }], page: 0, totalPages: 1, totalElements: 1 });
    await expect(listTaskComments(page.request, 't')).resolves.toMatchObject({ items: [{ id: 'c' }] });
  });
});
