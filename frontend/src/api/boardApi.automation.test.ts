import { describe, expect, it, vi } from 'vitest';
import {
  createBoardAutomationRule,
  createBoardRecurringTask,
  createBoardTaskTemplate,
  createTaskFromTemplate,
  deleteBoardAutomationRule,
  deleteBoardRecurringTask,
  deleteBoardTaskTemplate,
  listBoardAutomationExecutions,
  listBoardAutomationRules,
  listBoardRecurringTasks,
  listBoardTaskTemplates,
  updateBoardAutomationRule,
  updateBoardRecurringTask,
  updateBoardTaskTemplate,
} from './boardApi';

describe('boardApi automation, templates, and recurring helpers (T-075)', () => {
  it('calls automation rules and execution log endpoints with exact paths and payloads', async () => {
    const request = vi.fn().mockResolvedValue({});
    const controller = new AbortController();

    await listBoardAutomationRules(request, 'board-1', controller.signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/automation-rules', {
      signal: controller.signal,
    });

    await listBoardAutomationExecutions(request, 'board-1', controller.signal);
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/automation-rules/executions', {
      signal: controller.signal,
    });

    await createBoardAutomationRule(request, 'board-1', {
      name: '  Auto High  ',
      triggerType: 'TASK_MOVED_TO_CATEGORY',
      triggerConfig: { statusCategory: 'IN_REVIEW' },
      actionType: 'SET_PRIORITY',
      actionConfig: { priority: 'HIGH' },
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/automation-rules', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Auto High',
        enabled: true,
        triggerType: 'TASK_MOVED_TO_CATEGORY',
        triggerConfig: { statusCategory: 'IN_REVIEW' },
        actionType: 'SET_PRIORITY',
        actionConfig: { priority: 'HIGH' },
      }),
    });

    await updateBoardAutomationRule(request, 'board-1', 'rule-1', { enabled: false });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/automation-rules/rule-1', {
      method: 'PATCH',
      body: JSON.stringify({ enabled: false }),
    });

    await deleteBoardAutomationRule(request, 'board-1', 'rule-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/automation-rules/rule-1', {
      method: 'DELETE',
    });
  });

  it('calls task templates and from-template endpoints accurately', async () => {
    const request = vi.fn().mockResolvedValue({});

    await listBoardTaskTemplates(request, 'board-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/task-templates', { signal: undefined });

    await createBoardTaskTemplate(request, 'board-1', {
      name: '  Release  ',
      descriptionTemplate: '## Steps',
      defaultIssueType: 'CHORE',
      defaultPriority: 'HIGH',
      defaultStoryPoints: 5,
      checklistItems: ['Smoke test'],
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/task-templates', {
      method: 'POST',
      body: JSON.stringify({
        name: 'Release',
        descriptionTemplate: '## Steps',
        defaultIssueType: 'CHORE',
        defaultPriority: 'HIGH',
        defaultStoryPoints: 5,
        checklistItems: ['Smoke test'],
      }),
    });

    await updateBoardTaskTemplate(request, 'board-1', 'tpl-1', { defaultStoryPoints: 8 });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/task-templates/tpl-1', {
      method: 'PATCH',
      body: JSON.stringify({ defaultStoryPoints: 8 }),
    });

    await deleteBoardTaskTemplate(request, 'board-1', 'tpl-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/task-templates/tpl-1', {
      method: 'DELETE',
    });

    await createTaskFromTemplate(request, 'col-1', {
      templateId: 'tpl-bug',
      title: 'Fix crash',
      priority: 'URGENT',
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/columns/col-1/tasks/from-template', {
      method: 'POST',
      body: JSON.stringify({
        templateId: 'tpl-bug',
        title: 'Fix crash',
        priority: 'URGENT',
      }),
    });
  });

  it('calls recurring task endpoints with normalized cadence fields', async () => {
    const request = vi.fn().mockResolvedValue({});

    await listBoardRecurringTasks(request, 'board-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/recurring-tasks', { signal: undefined });

    await createBoardRecurringTask(request, 'board-1', {
      columnId: 'col-1',
      templateId: 'tpl-bug',
      title: '  Weekly Triage  ',
      cadence: 'WEEKLY',
      intervalValue: 1,
      dayOfWeek: 2,
    });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/recurring-tasks', {
      method: 'POST',
      body: JSON.stringify({
        columnId: 'col-1',
        templateId: 'tpl-bug',
        title: 'Weekly Triage',
        description: null,
        priority: 'MEDIUM',
        issueType: 'TASK',
        storyPoints: null,
        assigneeId: null,
        cadence: 'WEEKLY',
        intervalValue: 1,
        dayOfWeek: 2,
        dayOfMonth: null,
        enabled: true,
      }),
    });

    await updateBoardRecurringTask(request, 'board-1', 'rec-1', { enabled: false });
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/recurring-tasks/rec-1', {
      method: 'PATCH',
      body: JSON.stringify({ enabled: false }),
    });

    await deleteBoardRecurringTask(request, 'board-1', 'rec-1');
    expect(request).toHaveBeenLastCalledWith('/api/v1/boards/board-1/recurring-tasks/rec-1', {
      method: 'DELETE',
    });
  });
});
