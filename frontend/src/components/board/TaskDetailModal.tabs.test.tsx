// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { useAssistantStore } from '../../stores/assistantStore';
import { ApiError, type TaskDetail } from '../../types/board';
import { TaskDetailModal } from './TaskDetailModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const ID = '11111111-1111-4111-8111-111111111111';
const task: TaskDetail = {
  id: 'task-1', taskKey: 'T-002', boardId: 'board-1', workspaceId: 'ws-1', columnId: 'col-1', title: 'Trang thanh toán lỗi khi build',
  description: 'Mô tả', priority: 'MEDIUM', assigneeId: null, dueDate: null, position: 0, statusCategory: 'IN_PROGRESS', labels: [],
  createdAt: '2026-12-30T08:00:00Z', updatedAt: '2026-12-30T08:00:00Z', version: 1, archived: false, archivedAt: null, archivedBy: null,
  checklistCompleted: 2, checklistTotal: 5,
};
const failing = { state: 'FAILING', askToSave: false, failureId: ID, label: 'UnsupportedClassVersionError', runId: '5001', failedAt: '2026-12-31T07:00:00Z' };
const ready = { state: 'READY', shared: false, lastAttemptFailed: false, failureId: ID,
  analysis: { summary: 'Java ở bước test cũ hơn', steps: ['Đặt cùng Java'], caveats: [], confidence: 'HIGH' } };
const bare = (state: string, extra: object = {}) => ({ state, shared: false, lastAttemptFailed: false, ...extra });
const fix = { failureId: ID, summary: 'Đặt Java 21 cho cả hai job', version: 1, verified: true, canDelete: true,
  confirmedAt: '2026-12-31T06:00:00Z', confirmedBy: null,
  source: { repositoryName: 'org/api', runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), url: null, occurredAt: '2026-12-31T05:00:00Z', taskId: ID } };

describe('TaskDetailModal tabs and AI tab', () => {
  let root: Root;
  let container: HTMLDivElement;
  let answers: Record<string, unknown>;
  let calls: string[];

  beforeEach(() => {
    HTMLDialogElement.prototype.showModal ??= function showModal() { this.setAttribute('open', ''); };
    HTMLDialogElement.prototype.close ??= function close() { this.removeAttribute('open'); };
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    calls = [];
    answers = {};
    window.history.replaceState(null, '', '/');
    useAssistantStore.getState().reset();
    const request = async (path: string, init?: RequestInit) => {
      const method = init?.method ?? 'GET';
      calls.push(`${method} ${path}`);
      const key = path.endsWith('/ci-status') ? 'status'
        : path.endsWith('/ci-analysis') ? (method === 'POST' ? 'ask' : 'analysis')
          : path.endsWith('/resolution') ? 'fix' : path.includes('/resolution?version=') ? 'delete' : path.endsWith('/dismissal') ? 'dismiss' : null;
      if (key) {
        const answer = answers[key];
        if (answer instanceof Error) throw answer;
        return typeof answer === 'function' ? (answer as () => unknown)() : answer;
      }
      if (path === '/api/v1/tasks/task-1') return task;
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    };
    const auth = {
      user: { id: 'user-1', email: 'a@devflow.vn', fullName: 'Minh Anh', avatarUrl: null }, ready: true, sessionGeneration: 1, request: vi.fn(request),
    };
    vi.spyOn(authModule, 'useAuth').mockReturnValue(auth as unknown as ReturnType<typeof authModule.useAuth>);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.useRealTimers();
    vi.restoreAllMocks();
  });

  const settle = () => act(async () => { for (let i = 0; i < 6; i += 1) await Promise.resolve(); });
  const open = async (canEdit = true) => {
    await act(async () => root.render(<TaskDetailModal taskId="task-1" canEdit={canEdit} onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
  };
  const tab = (name: string) => container.querySelector<HTMLButtonElement>(`[data-testid="task-tab-${name}"]`)!;
  const selected = () => container.querySelector('[role="tab"][aria-selected="true"]')!.getAttribute('data-testid');
  const panel = () => container.querySelector('[role="tabpanel"]:not([hidden])')!;
  const button = (text: string) => Array.from(panel().querySelectorAll('button')).find((item) => item.textContent?.trim() === text)!;
  const press = async (item: HTMLElement) => { await act(async () => item.click()); await settle(); };
  const posts = () => calls.filter((call) => call.startsWith('POST'));

  it('opens on Comments without a failure, calls no AI and offers the assistant', async () => {
    answers.status = { state: 'NONE', askToSave: false };
    await open();
    expect(selected()).toBe('task-tab-comments');
    expect(calls.filter((call) => call.includes('/api/v1/ai/'))).toEqual([]);
    expect(container.textContent).toContain('2/5 xong');
    await press(tab('ai'));
    expect(panel().textContent).toContain('Công việc này không có lỗi CI.');
    await press(button('Bàn luận với AI'));
    expect(useAssistantStore.getState()).toMatchObject({ open: true, context: { taskId: 'task-1', taskKey: 'T-002', projectId: 'board-1' } });
  });

  it('opens on AI when CI fails, shows the stored analysis without asking and badges the tab', async () => {
    answers = { status: failing, analysis: ready };
    await open();
    expect(selected()).toBe('task-tab-ai');
    expect(tab('ai').textContent).toContain('CI lỗi');
    expect(panel().textContent).toContain('Run #5001');
    expect(panel().textContent).toContain('Java ở bước test cũ hơn');
    expect(panel().textContent).toContain('AI chưa đọc mã nguồn');
    expect(posts()).toEqual([]);
    await press(button('Không đúng'));
    expect(panel().textContent).toContain('phân tích lại');
  });

  it('lets a link name the tab', async () => {
    window.history.replaceState(null, '', '/boards/board-1?task=task-1&tab=git');
    answers = { status: failing, analysis: ready };
    await open();
    expect(selected()).toBe('task-tab-git');
  });

  it('does not move a member who chose a tab before the answer about CI', async () => {
    let answer!: (value: unknown) => void;
    answers = { status: () => new Promise((resolve) => { answer = resolve; }), analysis: ready };
    await open();
    await press(tab('activity'));
    await act(async () => answer(failing));
    await settle();
    expect(selected()).toBe('task-tab-activity');
  });

  it('moves between tabs with the arrow keys and keeps what was typed', async () => {
    answers.status = { state: 'NONE', askToSave: false };
    await open();
    const box = container.querySelector<HTMLTextAreaElement>('textarea[maxlength="5000"]')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(box, 'Đang viết');
      box.dispatchEvent(new Event('input', { bubbles: true }));
    });
    const key = (name: string) => act(async () => { document.querySelector('[role="tab"][aria-selected="true"]')!.dispatchEvent(new KeyboardEvent('keydown', { key: name, bubbles: true })); });
    await key('ArrowRight');
    expect(selected()).toBe('task-tab-git');
    expect(document.activeElement).toBe(tab('git'));
    await key('End');
    await key('ArrowRight');
    expect(selected()).toBe('task-tab-ai');
    await press(tab('comments'));
    expect(box.value).toBe('Đang viết');
  });

  it('offers a retry when CI cannot be read and requests no analysis', async () => {
    answers.status = new ApiError('down', 503);
    await open();
    await press(tab('ai'));
    expect(panel().textContent).toContain('Không đọc được trạng thái CI');
    expect(calls.filter((call) => call.includes('/api/v1/ai/'))).toEqual([]);
    answers = { status: failing, analysis: ready };
    await press(button('Thử tải lại'));
    expect(panel().textContent).toContain('CI đang lỗi');
    expect(selected()).toBe('task-tab-ai');
  });

  it('heads the analysis with the failure and keeps the cause as a paragraph', async () => {
    answers = { status: failing, analysis: ready };
    await open();
    expect(panel().querySelector('h3')?.textContent).toBe(failing.label);
    expect(Array.from(panel().querySelectorAll('p')).some((p) => p.textContent === ready.analysis.summary)).toBe(true);
  });

  it.each([
    [bare('NONE'), 'Chưa có bản phân tích.', 'Phân tích'],
    [bare('SKIPPED', { reason: 'LIMIT' }), 'Đã hết lượt phân tích tự động', 'Phân tích'],
    [bare('SKIPPED', { reason: 'OFF' }), 'Phân tích tự động đang tắt.', 'Phân tích'],
    [bare('FAILED', { summaryMarkdown: '<b>Log</b>' }), '<b>Log</b>', 'Thử lại'],
  ])('shows %o and asks only on a click', async (analysis, text, action) => {
    answers = { status: failing, analysis, ask: bare('RUNNING') };
    await open();
    expect(panel().textContent).toContain(text);
    expect(posts()).toEqual([]);
    await press(button(action));
    expect(posts()).toEqual(['POST /api/v1/ai/tasks/task-1/ci-analysis']);
    expect(panel().textContent).toContain('AI đang phân tích');
  });

  it('reads again every five seconds while waiting, and stops after five minutes', async () => {
    vi.useFakeTimers();
    answers = { status: failing, analysis: bare('WAITING') };
    await open();
    const reads = () => calls.filter((call) => call.endsWith('/ci-analysis')).length;
    expect(reads()).toBe(1);
    await act(async () => { await vi.advanceTimersByTimeAsync(5_000); });
    expect(reads()).toBe(2);
    await act(async () => { await vi.advanceTimersByTimeAsync(6 * 60_000); });
    const total = reads();
    expect(total).toBeLessThanOrEqual(62);
    await act(async () => { await vi.advanceTimersByTimeAsync(60_000); });
    expect(reads()).toBe(total);
    expect(panel().textContent).toContain('vẫn chưa xong');
  });

  it('keeps the old text and says that the limit is reached', async () => {
    answers = { status: failing, analysis: { ...ready, lastAttemptFailed: true }, ask: new ApiError('limit', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 30 }) };
    await open();
    expect(panel().textContent).toContain('Lần phân tích gần nhất không thành công.');
    await press(button('Phân tích lại'));
    expect(panel().textContent).toContain('hết lượt hỏi AI');
    expect(panel().textContent).toContain('Java ở bước test cũ hơn');
  });

  it('copies the command for another tool, with a field when copying is refused', async () => {
    answers = { status: failing, analysis: ready };
    await open();
    await press(button('Gửi sang công cụ AI khác'));
    expect(panel().querySelector<HTMLTextAreaElement>('[data-testid="task-ai-manual-copy"]')!.value)
      .toBe('lookupTaskFailure(workspaceId="ws-1", taskId="task-1")');
  });

  it('puts the fix of the team first', async () => {
    answers = { status: failing, analysis: bare('TEAM_FIX', { failureId: ID }), fix: { enabled: true, grouped: true, fix }, ask: bare('RUNNING') };
    await open();
    expect(panel().textContent).toContain('Team từng sửa lỗi này');
    expect(panel().textContent).toContain('Đặt Java 21 cho cả hai job');
    expect(panel().textContent).toContain('CI đã xanh sau khi sửa');
    expect(posts()).toEqual([]);
    await press(button('Phân tích mới'));
    expect(posts()).toHaveLength(1);
  });

  it('deletes the fix of the team after a question, and only for who may', async () => {
    const view = (canDelete: boolean) => ({ status: failing, analysis: bare('TEAM_FIX', { failureId: ID }),
      fix: { enabled: true, grouped: true, fix: { ...fix, canDelete } }, delete: undefined });
    answers = view(false);
    await open();
    expect(button('Xoá cách sửa')).toBeUndefined();
    act(() => root.unmount());
    root = createRoot(container);
    answers = view(true);
    await open();
    await press(button('Xoá cách sửa'));
    expect(calls.filter((call) => call.startsWith('DELETE'))).toEqual([]);
    await press(button('Xoá cách sửa'));
    expect(calls.filter((call) => call.startsWith('DELETE'))).toEqual(
      [`DELETE /api/v1/gitci/workspaces/ws-1/failures/${fix.failureId}/resolution?version=${fix.version}`]);
    expect(panel().textContent).toContain('Cách sửa này đã được xoá');
  });

  it('does not show the analysis of another run', async () => {
    answers = { status: { ...failing, pipelineId: ID }, analysis: { ...ready, pipelineId: '99999999-9999-4999-8999-999999999999' } };
    await open();
    expect(panel().textContent).toContain('vừa thay đổi');
    expect(button('Bàn luận với AI')).toBeUndefined();
    expect(posts()).toEqual([]);
  });

  it('keeps the fix when deleting it fails', async () => {
    answers = { status: failing, analysis: bare('TEAM_FIX', { failureId: ID }),
      fix: { enabled: true, grouped: true, fix: { ...fix, canDelete: true } }, delete: new Error('down') };
    await open();
    await press(button('Xoá cách sửa'));
    await press(button('Xoá cách sửa'));
    expect(panel().textContent).toContain('Không xoá được cách sửa');
    expect(panel().textContent).toContain('Đặt Java 21 cho cả hai job');
  });

  it('asks once after recovery and keeps the analysis collapsed', async () => {
    const fixed = { ...failing, state: 'FIXED', askToSave: true, fixedRunUrl: 'https://github.com/org/api/actions/runs/5004/attempts/1' };
    answers = { status: fixed, analysis: ready, dismiss: undefined };
    await open();
    await press(tab('ai'));
    expect(tab('ai').textContent).toContain('Đã sửa');
    expect(panel().textContent).toContain('CI xanh ở Run #5004');
    expect(button('Bàn luận với AI')).toBeUndefined();
    await press(button('Lưu cách sửa'));
    expect(useAssistantStore.getState().context?.initialAction).toBe('DRAFT_FIX');
    answers.status = { ...fixed, askToSave: false };
    await press(button('Bỏ qua'));
    expect(posts()).toEqual([`POST /api/v1/gitci/workspaces/ws-1/failures/${ID}/fix-prompt/dismissal`]);
    expect(panel().textContent).not.toContain('Lưu cách sửa cho team?');
    await press(button('Xem lại bản phân tích'));
    expect(button('Ẩn bản phân tích')).toBeDefined();
  });

  it('stops asking as soon as the assistant has saved a fix', async () => {
    const fixed = { ...failing, state: 'FIXED', askToSave: true };
    answers = { status: fixed, analysis: ready, dismiss: undefined };
    await open();
    await press(tab('ai'));
    expect(panel().textContent).toContain('Lưu cách sửa cho team?');
    answers.status = { ...fixed, askToSave: false };
    await act(async () => { useAssistantStore.getState().fixSaved(); });
    await vi.waitFor(() => expect(panel().textContent).not.toContain('Lưu cách sửa cho team?'));
  });
});
