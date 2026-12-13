import { describe, expect, it, vi } from 'vitest';
import {
  assignTasksToSprint,
  completeSprint,
  createSprint,
  getBoardBacklog,
  getBurndownReport,
  getCfdReport,
  getCycleTimeReport,
  getLeadTimeReport,
  getWorkloadReport,
  listBoardSprints,
  removeTasksFromSprint,
  reorderBacklogTask,
  startSprint,
  updateSprint,
  type ApiRequest,
} from './boardApi';

describe('boardApi backlog, sprints, and advanced reports', () => {
  it('calls backlog and sprint lifecycle endpoints with expected methods and payloads', async () => {
    const spy = vi.fn().mockResolvedValue({});
    const request: ApiRequest = (path, init) => spy(path, init) as Promise<never>;
    const signal = new AbortController().signal;

    await getBoardBacklog(request, 'b-1', signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/backlog', { signal });

    await reorderBacklogTask(request, 'b-1', { taskId: 't-3', previousTaskId: 't-1', nextTaskId: 't-2' }, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/backlog/rank', {
      method: 'PATCH',
      body: JSON.stringify({ taskId: 't-3', previousTaskId: 't-1', nextTaskId: 't-2' }),
      signal,
    });

    await listBoardSprints(request, 'b-1', signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/sprints', { signal });

    await createSprint(request, 'b-1', {
      name: '  Sprint 1  ',
      goal: 'Ship backlog',
      startDate: '2026-12-01',
      endDate: '2026-12-14',
    }, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/sprints', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Sprint 1',
        goal: 'Ship backlog',
        startDate: '2026-12-01',
        endDate: '2026-12-14',
      }),
      signal,
    });

    await updateSprint(request, 's-1', { name: ' Sprint 1A ', goal: null });
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1', {
      method: 'PATCH',
      body: JSON.stringify({ name: 'Sprint 1A', goal: null }),
    });

    await assignTasksToSprint(request, 's-1', ['t-1', 't-2']);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1/tasks', {
      method: 'POST',
      body: JSON.stringify({ taskIds: ['t-1', 't-2'] }),
    });

    await removeTasksFromSprint(request, 's-1', ['t-2']);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1/tasks', {
      method: 'DELETE',
      body: JSON.stringify({ taskIds: ['t-2'] }),
    });

    await startSprint(request, 's-1');
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1/start', {
      method: 'POST',
    });

    await completeSprint(request, 's-1', {
      unfinishedAction: 'MOVE_TO_NEXT_SPRINT',
      targetSprintId: 's-2',
    });
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1/complete', {
      method: 'POST',
      body: JSON.stringify({ unfinishedAction: 'MOVE_TO_NEXT_SPRINT', targetSprintId: 's-2' }),
    });

    await completeSprint(request, 's-1', { unfinishedAction: 'MOVE_TO_BACKLOG' });
    expect(spy).toHaveBeenLastCalledWith('/api/v1/sprints/s-1/complete', {
      method: 'POST',
      body: JSON.stringify({ unfinishedAction: 'MOVE_TO_BACKLOG' }),
    });
  });

  it('calls all 5 advanced report endpoints with expected query parameters and AbortSignal', async () => {
    const spy = vi.fn().mockResolvedValue({});
    const request: ApiRequest = (path, init) => spy(path, init) as Promise<never>;
    const signal = new AbortController().signal;

    await getCycleTimeReport(request, 'b-1', { days: 14, sprintId: 's-1' }, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/reports/cycle-time?days=14&sprintId=s-1', { signal });

    await getLeadTimeReport(request, 'b-1', { days: 30 }, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/reports/lead-time?days=30', { signal });

    await getCfdReport(request, 'b-1', { days: 21 }, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/reports/cfd?days=21', { signal });

    await getBurndownReport(request, 'b-1', 's-1', signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/reports/burndown?sprintId=s-1', { signal });

    await getBurndownReport(request, 'b-1', undefined, signal);
    expect(spy).toHaveBeenLastCalledWith('/api/v1/boards/b-1/reports/burndown', { signal });

    await getWorkloadReport(request, 'b-1', { sprintId: 's-1', maxTasks: 6, maxPoints: 15 }, signal);
    expect(spy).toHaveBeenLastCalledWith(
      '/api/v1/boards/b-1/reports/workload?sprintId=s-1&maxTasks=6&maxPoints=15',
      { signal },
    );
  });
});
