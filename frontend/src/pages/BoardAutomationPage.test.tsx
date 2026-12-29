// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { Link, MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import * as boardApi from '../api/boardApi';
import type {
  BoardAutomationExecution,
  BoardAutomationRule,
  BoardResponse,
  RecurringTaskSchedule,
  TaskTemplate,
} from '../types/board';
import BoardAutomationPage from './BoardAutomationPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 25)));

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const makeBoard = (id: string, name: string): BoardResponse => ({
  id,
  workspaceId: 'ws-1',
  name,
  description: null,
  archived: false,
  createdAt: '2026-12-01T00:00:00Z',
  updatedAt: '2026-12-01T00:00:00Z',
  columns: [
    { id: `${id}-col-todo`, boardId: id, name: 'Cần làm', position: 0, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
    { id: `${id}-col-rev`, boardId: id, name: 'Chờ duyệt', position: 1, statusCategory: 'IN_REVIEW', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z' },
  ],
});

const builtInTemplates: TaskTemplate[] = [
  {
    id: 'tpl-bug',
    boardId: 'board-1',
    name: 'Bug Report',
    descriptionTemplate: '## Mô tả lỗi',
    defaultIssueType: 'BUG',
    defaultPriority: 'HIGH',
    defaultStoryPoints: 3,
    checklistItems: ['Tái hiện lỗi', 'Viết regression test'],
    builtIn: true,
    builtInKey: 'BUG',
    createdBy: null,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
  {
    id: 'tpl-feature',
    boardId: 'board-1',
    name: 'Feature Request',
    descriptionTemplate: '## Mục tiêu tính năng',
    defaultIssueType: 'FEATURE',
    defaultPriority: 'MEDIUM',
    defaultStoryPoints: 5,
    checklistItems: ['Chốt thiết kế'],
    builtIn: true,
    builtInKey: 'FEATURE',
    createdBy: null,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
];

const sampleRule: BoardAutomationRule = {
  id: 'rule-1',
  boardId: 'board-1',
  name: 'Review -> Ưu tiên Cao',
  enabled: true,
  triggerType: 'TASK_MOVED_TO_CATEGORY',
  triggerConfig: { columnId: null, statusCategory: 'IN_REVIEW', priority: null, assigneeId: null },
  actionType: 'SET_PRIORITY',
  actionConfig: { columnId: null, priority: 'HIGH', assigneeId: null, labelId: null, content: null },
  createdBy: 'user-1',
  createdAt: '2026-12-10T08:00:00Z',
  updatedAt: '2026-12-10T08:00:00Z',
};

const sampleExecutions: BoardAutomationExecution[] = [
  {
    id: 'exec-1',
    boardId: 'board-1',
    ruleId: 'rule-1',
    ruleName: 'Review -> Ưu tiên Cao',
    triggerTaskId: 'task-1',
    depth: 0,
    status: 'SUCCEEDED',
    reason: null,
    executedAt: '2026-12-12T09:00:00Z',
  },
  {
    id: 'exec-2',
    boardId: 'board-1',
    ruleId: 'rule-1',
    ruleName: 'Review -> Ưu tiên Cao',
    triggerTaskId: 'task-2',
    depth: 2,
    status: 'SKIPPED_DEPTH_LIMIT',
    reason: 'MAX_DEPTH_EXCEEDED',
    executedAt: '2026-12-12T09:05:00Z',
  },
];

const sampleRecurring: RecurringTaskSchedule = {
  id: 'rec-1',
  boardId: 'board-1',
  columnId: 'board-1-col-todo',
  templateId: 'tpl-bug',
  title: 'Kiểm tra bug hàng tuần',
  description: null,
  priority: 'HIGH',
  issueType: 'BUG',
  storyPoints: 3,
  assigneeId: 'user-1',
  cadence: 'WEEKLY',
  intervalValue: 1,
  dayOfWeek: 1,
  dayOfMonth: null,
  nextRunAt: '2026-12-21T09:00:00Z',
  lastRunAt: null,
  enabled: true,
  createdBy: 'user-1',
  createdAt: '2026-12-10T08:00:00Z',
  updatedAt: '2026-12-10T08:00:00Z',
};

describe('BoardAutomationPage', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
  });

  function setupMocks(role: 'ADMIN' | 'MEMBER') {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'dev@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn() as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    vi.spyOn(boardApi, 'getBoard').mockImplementation(async (_req, id) =>
      makeBoard(id, id === 'board-2' ? 'Board Hai' : 'Board Một'),
    );
    vi.spyOn(boardApi, 'listWorkspaces').mockResolvedValue([
      { id: 'ws-1', name: 'DevFlow WS', slug: 'devflow', role, createdAt: '2026-11-01T00:00:00Z' },
    ]);
    vi.spyOn(boardApi, 'listWorkspaceMembers').mockResolvedValue({
      items: [{ userId: 'user-1', fullName: 'Lê Viết Xuân', avatarUrl: null, role }],
      page: 0,
      size: 20,
      totalElements: 1,
      totalPages: 1,
    });
    vi.spyOn(boardApi, 'listBoardLabels').mockResolvedValue([
      { id: 'lbl-1', boardId: 'board-1', name: 'Urgent', color: '#DC2626' },
    ]);
    vi.spyOn(boardApi, 'listBoardAutomationRules').mockResolvedValue([sampleRule]);
    vi.spyOn(boardApi, 'listBoardAutomationExecutions').mockResolvedValue(sampleExecutions);
    vi.spyOn(boardApi, 'listBoardTaskTemplates').mockResolvedValue(builtInTemplates);
    vi.spyOn(boardApi, 'listBoardRecurringTasks').mockResolvedValue([sampleRecurring]);
  }

  it('keeps rules visible for an unknown execution status', async () => {
    setupMocks('ADMIN');
    vi.mocked(boardApi.listBoardAutomationExecutions).mockResolvedValue([
      { ...sampleExecutions[0], status: 'UNKNOWN' } as unknown as BoardAutomationExecution,
    ]);
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/board-1/automation']}>
          <Routes><Route path="/boards/:boardId/automation" element={<BoardAutomationPage />} /></Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    expect(container?.textContent).toContain('Chưa rõ trạng thái');
    expect(container?.textContent).toContain('Review -> Ưu tiên Cao');
  });

  it('allows ADMIN to create rules, inspect execution logs, manage custom templates, and toggle recurring schedules', async () => {
    setupMocks('ADMIN');
    const createRuleSpy = vi.spyOn(boardApi, 'createBoardAutomationRule').mockResolvedValue({
      ...sampleRule,
      id: 'rule-2',
      name: 'Quy tắc mới',
    });
    const createTplSpy = vi.spyOn(boardApi, 'createBoardTaskTemplate').mockResolvedValue({
      id: 'tpl-custom',
      boardId: 'board-1',
      name: 'Release Checklist',
      descriptionTemplate: null,
      defaultIssueType: 'TASK',
      defaultPriority: 'MEDIUM',
      defaultStoryPoints: null,
      checklistItems: ['Run smoke test'],
      builtIn: false,
      builtInKey: null,
      createdBy: 'user-1',
      createdAt: '2026-12-12T08:00:00Z',
      updatedAt: '2026-12-12T08:00:00Z',
    });
    const toggleRecSpy = vi.spyOn(boardApi, 'updateBoardRecurringTask').mockResolvedValue({
      ...sampleRecurring,
      enabled: false,
    });

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/board-1/automation']}>
          <Routes>
            <Route path="/boards/:boardId/automation" element={<BoardAutomationPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();

    // Rules & execution history visible
    expect(container?.textContent).toContain('Board Một · Tự động hóa');
    expect(container?.textContent).toContain('Review -> Ưu tiên Cao');
    expect(container?.textContent).toContain('Chặn giới hạn đệ quy');
    expect(container?.textContent).toContain('Đạt giới hạn độ sâu đệ quy');
    expect(container?.textContent).not.toContain('Bạn đang ở chế độ chỉ xem');

    // Open create rule form and submit
    const openRuleBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Tạo quy tắc mới'),
    );
    await act(async () => {
      openRuleBtn?.click();
    });
    const ruleNameInput = container?.querySelector('input[placeholder*="Chuyển Review"]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(ruleNameInput, 'Quy tắc mới');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();
    expect(createRuleSpy).toHaveBeenCalledTimes(1);
    expect(container?.textContent).toContain('Quy tắc mới');

    // Switch to Templates tab -> built-ins have "Mẫu mặc định" badge and no delete buttons
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('#automation-tab-templates')?.click();
    });
    expect(container?.textContent).toContain('Bug Report');
    expect(container?.textContent).toContain('Feature Request');
    expect(container?.textContent).toContain('Mẫu mặc định');
    expect(container?.querySelector('button[aria-label="Xóa mẫu Bug Report"]')).toBeNull();

    // Create custom template
    const openTplBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Tạo mẫu tùy chỉnh'),
    );
    await act(async () => {
      openTplBtn?.click();
    });
    const tplNameInput = container?.querySelector('input[placeholder*="phát hành"]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(tplNameInput, 'Release Checklist');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();
    expect(createTplSpy).toHaveBeenCalledTimes(1);
    expect(container?.textContent).toContain('Release Checklist');

    // Switch to Recurring tab and toggle schedule
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('#automation-tab-recurring')?.click();
    });
    expect(container?.textContent).toContain('Kiểm tra bug hàng tuần');
    const pauseBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.trim() === 'Tạm dừng',
    );
    await act(async () => {
      pauseBtn?.click();
    });
    await settle();
    expect(toggleRecSpy).toHaveBeenCalledWith(expect.anything(), 'board-1', 'rec-1', { enabled: false });
  });

  it('renders read-only mode for MEMBER and resets state when switching boardId', async () => {
    setupMocks('MEMBER');

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/board-1/automation']}>
          <Link to="/boards/board-2/automation" data-testid="switch-board-2">
            Switch Board 2
          </Link>
          <Routes>
            <Route path="/boards/:boardId/automation" element={<BoardAutomationPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();

    expect(container?.textContent).toContain('Bạn đang ở chế độ chỉ xem (Thành viên)');
    expect(container?.textContent).not.toContain('Tạo quy tắc mới');

    // Switch to Templates tab then navigate to board-2 -> key={boardId} resets activeTab back to 'rules'
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('#automation-tab-templates')?.click();
    });
    expect(container?.querySelector('#automation-panel-templates')).not.toBeNull();

    await act(async () => {
      container?.querySelector<HTMLAnchorElement>('[data-testid="switch-board-2"]')?.click();
    });
    await settle();

    expect(boardApi.getBoard).toHaveBeenCalledWith(expect.anything(), 'board-2', expect.anything());
    expect(container?.textContent).toContain('Board Hai · Tự động hóa');
    expect(container?.querySelector('#automation-panel-rules')).not.toBeNull();
  });

  it('localizes all execution reasons without leaking English, clears deleted template links, normalizes orphaned rule targets, and validates recurring dayOfMonth inline', async () => {
    setupMocks('ADMIN');
    const customTpl: TaskTemplate = {
      id: 'tpl-custom-1',
      boardId: 'board-1',
      name: 'Ops Checklist',
      descriptionTemplate: '## Ops',
      defaultIssueType: 'CHORE',
      defaultPriority: 'URGENT',
      defaultStoryPoints: 2,
      checklistItems: ['Step 1'],
      builtIn: false,
      builtInKey: null,
      createdBy: 'user-1',
      createdAt: '2026-12-02T00:00:00Z',
      updatedAt: '2026-12-02T00:00:00Z',
    };
    const orphanedRule: BoardAutomationRule = {
      id: 'rule-orphan',
      boardId: 'board-1',
      name: 'Broken Label Rule',
      enabled: false,
      triggerType: 'TASK_MOVED_TO_COLUMN',
      triggerConfig: { columnId: 'deleted-col-id', statusCategory: null, priority: null, assigneeId: null },
      actionType: 'ADD_LABEL',
      actionConfig: { columnId: null, priority: null, assigneeId: null, labelId: 'deleted-label-id', content: null },
      createdBy: 'user-1',
      createdAt: '2026-12-10T08:00:00Z',
      updatedAt: '2026-12-10T08:00:00Z',
    };
    vi.spyOn(boardApi, 'listBoardAutomationRules').mockResolvedValue([orphanedRule]);
    vi.spyOn(boardApi, 'listBoardAutomationExecutions').mockResolvedValue([
      {
        id: 'exec-err',
        boardId: 'board-1',
        ruleId: 'rule-orphan',
        ruleName: 'Broken Label Rule',
        triggerTaskId: 'task-9',
        depth: 0,
        status: 'FAILED',
        reason: 'ACTION_EXECUTION_ERROR',
        executedAt: '2026-12-12T09:05:00Z',
      },
      {
        id: 'exec-unknown',
        boardId: 'board-1',
        ruleId: 'rule-orphan',
        ruleName: 'Broken Label Rule',
        triggerTaskId: 'task-10',
        depth: 0,
        status: 'FAILED',
        reason: 'SOME_UNMAPPED_REASON',
        executedAt: '2026-12-12T09:06:00Z',
      },
    ]);
    vi.spyOn(boardApi, 'listBoardTaskTemplates').mockResolvedValue([...builtInTemplates, customTpl]);
    vi.spyOn(boardApi, 'listBoardRecurringTasks').mockResolvedValue([
      { ...sampleRecurring, id: 'rec-linked', templateId: customTpl.id, title: 'Linked Ops' },
    ]);
    vi.spyOn(boardApi, 'deleteBoardTaskTemplate').mockResolvedValue(undefined);
    const createRecSpy = vi.spyOn(boardApi, 'createBoardRecurringTask');

    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={['/boards/board-1/automation']}>
          <Routes>
            <Route path="/boards/:boardId/automation" element={<BoardAutomationPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();

    // 1. The log has its own tab: execution reasons are localized Vietnamese, never raw English codes
    const LOG = 'Không thể thực thi hành động tự động do lỗi hệ thống';
    const historyTab = container!.querySelector<HTMLButtonElement>('#automation-tab-history')!;
    const rulesTab = container!.querySelector<HTMLButtonElement>('#automation-tab-rules')!;
    expect(rulesTab.getAttribute('aria-selected')).toBe('true');
    expect(container!.textContent).not.toContain(LOG);
    await act(async () => container!.querySelector<HTMLButtonElement>('button[aria-label="Sửa quy tắc Broken Label Rule"]')!.click());
    const ruleName = () => Array.from(container!.querySelectorAll<HTMLInputElement>('#automation-panel-rules input'))
      .find((input) => input.value.startsWith('Broken Label Rule'));
    await act(async () => setNativeValue(ruleName()!, 'Broken Label Rule đã sửa'));

    await act(async () => historyTab.click());
    expect(historyTab.getAttribute('aria-selected')).toBe('true');
    const log = container!.querySelector('#automation-panel-history[role="tabpanel"]');
    expect(log?.textContent).toContain(LOG);
    expect(log?.textContent).not.toContain('ACTION_EXECUTION_ERROR');
    expect(log?.textContent).not.toContain('SOME_UNMAPPED_REASON');

    await act(async () => rulesTab.click());
    expect(container!.querySelector('#automation-panel-history')).toBeNull();
    expect(container!.textContent).not.toContain(LOG);
    expect(ruleName()?.value).toBe('Broken Label Rule đã sửa');

    // 2. Editing a rule with deleted column & label normalizes select values cleanly to ''
    const editOrphanBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa quy tắc Broken Label Rule"]');
    await act(async () => {
      editOrphanBtn?.click();
    });
    const triggerColSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Cột kích hoạt"]');
    const actionLabelSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Nhãn hành động"]');
    expect(triggerColSelect?.value).toBe('');
    expect(actionLabelSelect?.value).toBe('');

    // 3. Deleting custom template clears templateId on linked recurring schedules in local state
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('#automation-tab-templates')?.click();
    });
    const deleteTplBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa mẫu Ops Checklist"]');
    await act(async () => {
      deleteTplBtn?.click();
    });
    await settle();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('#automation-tab-recurring')?.click();
    });
    const editLinkedRecBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa lịch Linked Ops"]');
    await act(async () => {
      editLinkedRecBtn?.click();
    });
    const tplSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Mẫu liên kết định kỳ"]');
    expect(tplSelect?.value).toBe('');

    // 4. Selecting Bug Report template applies its defaultIssueType/defaultPriority & validates MONTHLY dayOfMonth inline
    const openNewRecBtn = Array.from(container?.querySelectorAll('button') ?? []).find(
      (btn) => btn.textContent?.includes('Tạo lịch định kỳ'),
    );
    await act(async () => {
      openNewRecBtn?.click();
    });
    const recTplSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Mẫu liên kết định kỳ"]');
    const recPrioritySelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Độ ưu tiên định kỳ"]');
    const recIssueTypeSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Loại công việc định kỳ"]');
    await act(async () => {
      if (recTplSelect) {
        recTplSelect.value = 'tpl-bug';
        recTplSelect.dispatchEvent(new Event('change', { bubbles: true }));
      }
    });
    expect(recIssueTypeSelect?.value).toBe('BUG');
    expect(recPrioritySelect?.value).toBe('HIGH');

    const titleInput = container?.querySelector<HTMLInputElement>('input[placeholder*="phát hành cuối tuần"]');
    const cadenceSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Chu kỳ lặp"]');
    await act(async () => {
      if (titleInput) setNativeValue(titleInput, 'Monthly Check');
      if (cadenceSelect) {
        cadenceSelect.value = 'MONTHLY';
        cadenceSelect.dispatchEvent(new Event('change', { bubbles: true }));
      }
    });
    const dayOfMonthInput = container?.querySelector<HTMLInputElement>('input[max="28"]');
    await act(async () => {
      if (dayOfMonthInput) setNativeValue(dayOfMonthInput, '31');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    expect(container?.textContent).toContain('Ngày trong tháng phải là số nguyên từ 1 đến 28.');
    expect(createRecSpy).not.toHaveBeenCalled();
  });
});
