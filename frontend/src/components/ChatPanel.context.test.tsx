// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAssistantStore } from '../stores/assistantStore';
import { ApiError } from '../types/board';
import type { ChatMessageRequest } from '../types/chat';
import ChatPanel from './ChatPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mocks = vi.hoisted(() => ({
  sendMessage: vi.fn((request: ChatMessageRequest) => Boolean(request)),
  request: vi.fn(),
}));

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ user: { id: 'user-1', fullName: 'An' }, request: mocks.request, getValidAccessToken: vi.fn() }),
}));
vi.mock('../hooks/useChatWebSocket', () => ({
  useChatWebSocket: () => ({ status: 'connected', sendMessage: mocks.sendMessage, cancelStream: vi.fn(), reconnect: vi.fn() }),
}));

const TASK = '11111111-1111-4111-8111-111111111111';
const OTHER = '22222222-2222-4222-8222-222222222222';
const FAILURE = '33333333-3333-4333-8333-333333333333';
const WS = '44444444-4444-4444-8444-444444444444';
const context = { taskId: TASK, taskKey: 'T-002', title: 'Trang thanh toán', workspaceId: WS, projectId: 'board-1' };

const checklist = (action: string) => ({ action, kind: 'CHECKLIST', items: ['Một', 'Hai', 'Ba'] });
const stored = (version: number) => ({
  failureId: FAILURE, summary: 'Cách cũ của team', version, verified: false, canDelete: true, confirmedAt: '2026-12-31T06:00:00Z',
  source: { repositoryName: 'org/api', runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), url: null, occurredAt: '2026-12-31T05:00:00Z', taskId: null },
});

describe('ChatPanel with a task', () => {
  let root: Root;
  let container: HTMLDivElement;
  /** Answers by "METHOD path suffix"; a function is called each time. */
  let routes: Record<string, unknown>;
  let calls: { method: string; path: string; body: Record<string, unknown> | null }[];

  beforeEach(async () => {
    useAssistantStore.getState().reset();
    mocks.sendMessage.mockClear();
    calls = [];
    routes = {
      'ci-status': { state: 'FAILING', askToSave: false, failureId: FAILURE },
      [`GET /tasks/${TASK}`]: { archived: false },
      'GET /boards/board-1': { id: 'board-1', workspaceId: WS, name: 'B', archived: false, columns: [] },
      'GET /auth/workspaces': [],
    };
    mocks.request.mockImplementation(async (path: string, init?: { method?: string; body?: string }) => {
      const method = init?.method ?? 'GET';
      const body = init?.body ? JSON.parse(init.body) : null;
      calls.push({ method, path, body });
      const key = Object.keys(routes).find((route) => {
        const [verb, suffix] = route.includes(' ') ? route.split(' ') : ['GET', route];
        return verb === method && path.endsWith(suffix);
      });
      const value = key ? routes[key] : new ApiError('unexpected', 404);
      const result = typeof value === 'function' ? await (value as (b: unknown) => unknown)(body) : value;
      if (result instanceof Error) throw result;
      return result;
    });
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
    await act(async () => { root.render(<MemoryRouter initialEntries={['/boards/board-1']}><ChatPanel /></MemoryRouter>); });
  });

  afterEach(async () => {
    await act(async () => { root.unmount(); });
    container.remove();
  });

  const text = () => container.textContent ?? '';
  const button = (label: string) => Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.trim() === label
    || item.getAttribute('aria-label') === label)!;
  const press = async (label: string) => { await act(async () => { button(label).click(); }); };
  const open = async (extra: object = {}) => {
    await act(async () => { useAssistantStore.getState().openWithContext({ ...context, ...extra }); });
  };
  const offered = () => Array.from(container.querySelectorAll('[role="group"] button')).map((item) => item.textContent);
  const writes = () => calls.filter((call) => call.method !== 'GET');
  const type = async (element: HTMLInputElement | HTMLTextAreaElement, value: string) => {
    const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    await act(async () => {
      Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(element, value);
      element.dispatchEvent(new Event('input', { bubbles: true }));
    });
  };

  it('starts the action of a button although an earlier answer is still coming', async () => {
    routes[`POST /ai/tasks/${TASK}/assistant-actions`] = checklist('CREATE_CHECKLIST');
    await open();
    await type(container.querySelector('textarea')!, 'Vì sao lỗi?');
    await press('Gửi tin nhắn');
    await open({ initialAction: 'CREATE_CHECKLIST' });
    expect(writes().map((call) => call.body?.action)).toEqual(['CREATE_CHECKLIST']);
  });

  it('names the task and the failure, sends only the task ID, and forgets it when removed', async () => {
    await open();
    expect(text()).toContain('Đang bàn về T-002, phân tích lỗi CI');
    expect(text()).toContain('Bạn muốn làm gì tiếp theo?');
    const input = container.querySelector('textarea')!;
    await type(input, 'Vì sao lỗi?');
    await press('Gửi tin nhắn');
    expect(mocks.sendMessage.mock.calls[0][0]).toMatchObject({ workspaceId: WS, contextTaskId: TASK, message: 'Vì sao lỗi?' });
    await press('Dừng câu trả lời');
    await press('Bỏ ngữ cảnh task');
    expect(text()).not.toContain('Đang bàn về');
    await type(input, 'Còn bao nhiêu việc?');
    await press('Gửi tin nhắn');
    expect(mocks.sendMessage.mock.calls[1][0]).not.toHaveProperty('contextTaskId');
  });

  it.each([
    ['FAILING', ['Tạo checklist', 'Giải thích kỹ hơn', 'Lưu cách sửa']],
    ['FIXED', ['Lưu cách sửa', 'Tóm tắt thay đổi']],
    ['NONE', ['Tạo checklist', 'Còn gì đang chặn?', 'Soạn bình luận cập nhật']],
  ])('offers the actions of %s', async (state, expected) => {
    routes['ci-status'] = { state, askToSave: false };
    await open();
    expect(offered()).toEqual(expected);
    expect(text()).not.toContain('Chưa đọc được dữ liệu CI');
  });

  it('says that CI data is missing when it cannot be read', async () => {
    routes['ci-status'] = new ApiError('down', 503);
    await open();
    expect(offered()).toEqual(['Tạo checklist', 'Còn gì đang chặn?', 'Soạn bình luận cập nhật']);
    expect(text()).toContain('Chưa đọc được dữ liệu CI');
  });

  it('runs the asked action once, saves only ticked items and retries only the rest', async () => {
    routes['POST /assistant-actions'] = checklist('CREATE_CHECKLIST');
    let failing = true;
    routes['POST /checklist-items'] = (body: { title: string }) => (body.title === 'Ba' && failing ? new ApiError('down', 503) : {});
    await open({ initialAction: 'CREATE_CHECKLIST' });
    await press('Đóng bảng trợ lý AI');
    expect(useAssistantStore.getState().open).toBe(false);
    await act(async () => { useAssistantStore.setState({ open: true }); });
    expect(writes()).toHaveLength(1);
    expect(writes()[0].body).toMatchObject({ action: 'CREATE_CHECKLIST' });
    expect(offered()).not.toContain('Tạo checklist');

    await act(async () => { container.querySelector<HTMLInputElement>('[aria-label="Chọn mục 2"]')!.click(); });
    await press('Lưu 2 mục vào T-002');
    expect(text()).toContain('Đã thêm: Một.');
    failing = false;
    await press('Lưu 1 mục vào T-002');
    expect(writes().filter((call) => call.path.endsWith('/checklist-items')).map((call) => call.body?.title)).toEqual(['Một', 'Ba', 'Ba']);
    expect(text()).toContain('Đã thêm 2 mục vào T-002.');
  });

  const ANSWER = '55555555-5555-4555-8555-555555555555';
  const NEXT = '66666666-6666-4666-8666-666666666666';
  const reports = () => calls.filter((call) => call.path.includes('/answers/'))
    .map((call) => [call.method, call.path, call.body?.outcome]);
  const reportOf = (answer: string, outcome: string) => ['PUT', `/api/v1/ai/workspaces/${WS}/answers/${answer}/outcome`, outcome];
  const proposeWithId = async (answerId: string | undefined = ANSWER) => {
    routes['POST /assistant-actions'] = { ...checklist('CREATE_CHECKLIST'), ...(answerId ? { answerId } : {}) };
    routes['POST /checklist-items'] = {};
    routes['PUT /outcome'] = null;
    await open({ initialAction: 'CREATE_CHECKLIST' });
  };
  const click = async (selector: string) => { await act(async () => { container.querySelector<HTMLElement>(selector)!.click(); }); };

  it('reports a checklist saved as proposed', async () => {
    await proposeWithId();
    await press('Lưu 3 mục vào T-002');
    expect(reports()).toEqual([reportOf(ANSWER, 'ACCEPTED')]);
    expect(writes().at(-1)!.path).toContain('/answers/');
  });

  it('reports a checklist saved with an unticked or edited item as changed', async () => {
    await proposeWithId();
    await click('[aria-label="Chọn mục 2"]');
    await press('Lưu 2 mục vào T-002');
    expect(reports()).toEqual([reportOf(ANSWER, 'CHANGED')]);

    await act(async () => { useAssistantStore.getState().openWithContext({ ...context, taskId: OTHER, initialAction: 'CREATE_CHECKLIST' }); });
    await type(container.querySelector<HTMLTextAreaElement>('textarea[aria-label="Mục 1"]')!, 'Khác');
    await press('Lưu 3 mục vào T-002');
    expect(reports()[1]).toEqual(reportOf(ANSWER, 'CHANGED'));
  });

  it('reports a discarded checklist as rejected', async () => {
    await proposeWithId();
    await press('Bỏ');
    expect(reports()).toEqual([reportOf(ANSWER, 'REJECTED')]);
  });

  it('reports the earlier answer and a saved revision as changed', async () => {
    await proposeWithId();
    await press('Nhờ AI sửa');
    await type(container.querySelector<HTMLInputElement>('input[type="text"]')!, 'Tách bước hai');
    routes['POST /assistant-actions'] = { ...checklist('CREATE_CHECKLIST'), answerId: NEXT };
    await press('Gửi yêu cầu');
    expect(reports()).toEqual([reportOf(ANSWER, 'CHANGED')]);
    expect(writes().filter((call) => call.path.endsWith('/assistant-actions'))[1].body).toMatchObject({ titleOnly: true });
    const save = Array.from(container.querySelectorAll('button')).filter((item) => item.textContent === 'Lưu 3 mục vào T-002').at(-1)!;
    await act(async () => { save.click(); });
    expect(reports()[1]).toEqual(reportOf(NEXT, 'CHANGED'));
  });

  it('keeps the saved items and shows no error when the report fails', async () => {
    await proposeWithId();
    routes['PUT /outcome'] = new ApiError('down', 503);
    await press('Lưu 3 mục vào T-002');
    expect(reports()).toHaveLength(1);
    expect(text()).toContain('Đã thêm 3 mục vào T-002.');
    expect(container.querySelector('[role="alert"]')).toBeNull();
  });

  it('sends no report for an answer without an ID', async () => {
    await proposeWithId('');
    await press('Lưu 3 mục vào T-002');
    expect(reports()).toEqual([]);
  });

  it('asks for a description or the title when the task holds only a title', async () => {
    routes['POST /assistant-actions'] = (body: { titleOnly?: boolean }) => (body.titleOnly
      ? checklist('CREATE_CHECKLIST')
      : new ApiError('detail', 409, { status: 409, code: 'AI_CHECKLIST_NEEDS_DETAIL' }));
    await open({ initialAction: 'CREATE_CHECKLIST' });
    expect(text()).toContain('Task này mới có tiêu đề.');
    expect(container.querySelector('a[href="/boards/board-1?task=' + TASK + '"]')?.textContent).toBe('Thêm mô tả');
    await press('Dùng tiêu đề');
    expect(writes()[1].body).toMatchObject({ action: 'CREATE_CHECKLIST', titleOnly: true });
    expect(text()).toContain('Lưu 3 mục vào T-002');
    expect(text()).not.toContain('Dùng tiêu đề');
  });

  it('sends a requested change with the draft it is about', async () => {
    routes[`POST /ai/tasks/${TASK}/assistant-actions`] = checklist('CREATE_CHECKLIST');
    await open({ initialAction: 'CREATE_CHECKLIST' });
    await press('Nhờ AI sửa');
    await type(container.querySelector<HTMLInputElement>('input[type="text"]')!, 'Tách bước hai');
    await press('Gửi yêu cầu');
    const { revision } = writes()[1].body as { revision: { question: string; answer: string } };
    expect(revision.question).toBe('Tách bước hai');
    expect(revision.answer).toContain('Ba');
  });

  it('stores nothing when a card is discarded', async () => {
    routes['POST /assistant-actions'] = { action: 'DRAFT_COMMENT', kind: 'COMMENT', text: 'Đang sửa Java' };
    routes['ci-status'] = { state: 'NONE', askToSave: false };
    await open();
    await press('Soạn bình luận cập nhật');
    await press('Bỏ');
    expect(text()).toContain('Đã bỏ, không lưu gì.');
    expect(writes()).toHaveLength(1);
  });

  it('keeps a read-only task from being saved and still allows copying', async () => {
    routes['POST /assistant-actions'] = checklist('CREATE_CHECKLIST');
    routes[`GET /tasks/${TASK}`] = { archived: true };
    await open({ initialAction: 'CREATE_CHECKLIST' });
    expect(button('Lưu 3 mục vào T-002').disabled).toBe(true);
    expect(button('Sao chép').disabled).toBe(false);
  });

  it('never puts a late answer of an earlier task into a new conversation', async () => {
    let answer!: (value: unknown) => void;
    routes['POST /assistant-actions'] = () => new Promise((resolve) => { answer = resolve; });
    await open({ initialAction: 'EXPLAIN_MORE' });
    await act(async () => { useAssistantStore.getState().openWithContext({ ...context, taskId: OTHER, taskKey: 'T-009' }); });
    await act(async () => { answer({ action: 'EXPLAIN_MORE', kind: 'TEXT', text: 'Lời của task cũ' }); });
    expect(text()).not.toContain('Lời của task cũ');
    expect(text()).toContain('T-009');
  });

  it('sends the version of the current fix and keeps the typed text after a conflict', async () => {
    routes['POST /assistant-actions'] = { action: 'DRAFT_FIX', kind: 'FIX', fix: { sign: 'Lỗi', cause: 'Java cũ', summary: 'Đặt Java 21 cho cả hai job' } };
    let version = 2;
    routes['GET /resolution'] = () => ({ enabled: true, grouped: true, fix: stored(version) });
    routes['PUT /resolution'] = (body: { version: number }) => {
      if (body.version === version) return { ...stored(version + 1), verified: false };
      return new ApiError('changed', 409, { status: 409, code: 'CI_RESOLUTION_CHANGED' });
    };
    await open({ initialAction: 'DRAFT_FIX' });
    expect(text()).toContain('chưa kiểm chứng');
    const fields = () => Array.from(container.querySelectorAll<HTMLTextAreaElement>('section textarea'));
    await type(fields()[1], 'Đặt Java 21 cho job test');
    version = 3;
    await press('Lưu cho team');
    expect(text()).toContain('vừa được người khác thay đổi');
    expect(fields()[1].value).toBe('Đặt Java 21 cho job test');
    await press('Lưu cho team');
    expect(writes().filter((call) => call.method === 'PUT').map((call) => call.body?.version)).toEqual([2, 3]);
    expect(text()).toContain('Đã lưu cách sửa cho team.');
  });

  it('stands above an open modal dialog and goes back when closed', async () => {
    const prototype = HTMLDialogElement.prototype;
    const { showModal, close } = prototype;
    prototype.showModal = function open(this: HTMLDialogElement) { this.setAttribute('open', ''); };
    prototype.close = function shut(this: HTMLDialogElement) { this.removeAttribute('open'); };
    const task = document.createElement('dialog');
    task.setAttribute('open', '');
    document.body.append(task);
    try {
      await open();
      const panel = document.querySelector('#devflow-ai-chat-panel')!;
      expect(panel.closest('dialog')?.parentElement).toBe(document.body);
      await act(async () => { useAssistantStore.getState().close(); });
      expect(panel.closest('dialog')).toBeNull();
      expect(container.contains(panel)).toBe(true);
    } finally {
      task.remove();
      Object.assign(prototype, { showModal, close });
    }
  });

  it('sends the browser time zone with an assistant action', async () => {
    routes['POST /assistant-actions'] = { action: 'DRAFT_COMMENT', kind: 'COMMENT', text: 'Đang sửa Java' };
    routes['ci-status'] = { state: 'NONE', askToSave: false };
    const { resolvedOptions } = Intl.DateTimeFormat.prototype;
    const zone = vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions').mockImplementation(
      function (this: Intl.DateTimeFormat) {
        return { ...resolvedOptions.call(this), timeZone: 'Asia/Ho_Chi_Minh' };
      });
    try {
      await open();
      await press('Soạn bình luận cập nhật');
      expect(writes().at(-1)?.body).toMatchObject({ action: 'DRAFT_COMMENT', timeZone: 'Asia/Ho_Chi_Minh' });
    } finally {
      zone.mockRestore();
    }
  });

  it('omits an unknown browser time zone from an assistant action', async () => {
    routes['POST /assistant-actions'] = { action: 'EXPLAIN_MORE', kind: 'TEXT', text: 'Giải thích' };
    const { resolvedOptions } = Intl.DateTimeFormat.prototype;
    const zone = vi.spyOn(Intl.DateTimeFormat.prototype, 'resolvedOptions').mockImplementation(
      function (this: Intl.DateTimeFormat) {
        return { ...resolvedOptions.call(this), timeZone: 'Etc/Unknown' };
      });
    try {
      await open({ initialAction: 'EXPLAIN_MORE' });
      expect(writes().at(-1)?.body?.action).toBe('EXPLAIN_MORE');
      expect(writes().at(-1)?.body).not.toHaveProperty('timeZone');
    } finally {
      zone.mockRestore();
    }
  });

  it('offers a retry after a refused action', async () => {
    routes['POST /assistant-actions'] = new ApiError('limit', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 30 });
    await open({ initialAction: 'EXPLAIN_MORE' });
    expect(text()).toContain('Thử lại sau 30 giây.');
    routes['POST /assistant-actions'] = { action: 'EXPLAIN_MORE', kind: 'TEXT', text: 'Giải thích' };
    await press('Thử lại');
    expect(text()).toContain('Giải thích');
  });
});
