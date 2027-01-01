// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAssistantStore } from '../stores/assistantStore';
import type { ChatConnectionStatus, ChatMessageRequest, ChatFrame } from '../types/chat';
import ChatPanel from './ChatPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mocks = vi.hoisted(() => ({
  status: 'connected' as string,
  sendMessage: vi.fn((request: ChatMessageRequest) => Boolean(request)),
  request: vi.fn(),
  onFrame: undefined as ((frame: ChatFrame) => void) | undefined,
}));

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ user: { id: 'user-1', fullName: 'An' }, request: mocks.request, getValidAccessToken: vi.fn() }),
}));
vi.mock('../hooks/useChatWebSocket', () => ({
  useChatWebSocket: ({ onFrame }: { onFrame: (frame: ChatFrame) => void }) => { mocks.onFrame = onFrame; return { status: mocks.status as ChatConnectionStatus, sendMessage: mocks.sendMessage, cancelStream: vi.fn(), reconnect: vi.fn() }; },
}));

const context = { taskId: 't1', taskKey: 'T-002', title: 'Trang thanh toán', workspaceId: 'w1', projectId: 'b1' };

describe('ChatPanel with project questions', () => {
  let root: Root;
  let container: HTMLDivElement;
  let projectAsk: boolean;
  let taskHelp: boolean;
  let planning: boolean;

  const render = async () => act(async () => {
    root.render(<MemoryRouter initialEntries={['/boards/b1']}><ChatPanel /></MemoryRouter>);
  });
  const text = () => container.textContent ?? '';
  const click = (label: string) => act(async () => {
    Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.trim() === label
      || item.getAttribute('aria-label') === label)!.click();
  });
  const ask = async (question: string) => {
    const input = container.querySelector('textarea')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(input, question);
      input.dispatchEvent(new Event('input', { bubbles: true }));
    });
    // The chat input has no form.
    if (input.form) await act(async () => { input.form!.requestSubmit(); });
    else await click('Hỏi');
  };

  beforeEach(() => {
    window.localStorage.clear();
    useAssistantStore.getState().reset();
    mocks.sendMessage.mockClear();
    mocks.status = 'connected';
    projectAsk = true;
    taskHelp = false;
    planning = false;
    mocks.request.mockReset().mockImplementation(async (path: string) => {
      if (path.endsWith('/ai/features')) return { projectAsk, taskHelp, planning };
      if (path.includes('/project-home')) return { gitKnown: true, overdue: 2, ciFailing: 0, blocked: 0, unassigned: 0, changes: [] };
      if (path.endsWith('/project-questions')) return { kind: 'CHAT', gitKnown: true, ai: { state: 'NOT_USED' } };
      if (path.endsWith('/boards/b1')) return { id: 'b1', workspaceId: 'w1', name: 'FreshCart', archived: false, columns: [] };
      if (path.endsWith('/blockers')) return { taskId: 't1', done: false, gitKnown: true, blockedBy: [], overdue: true, dueAt: null, unassigned: false, ciFailed: false, openPr: null };
      if (path.includes('/saved-summary')) return { state: 'NONE', stale: false };
      if (path.includes('/ci-status')) return { state: 'NONE', askToSave: false };
      if (path.includes('/workspaces')) return [];
      throw new Error(`unexpected ${path}`);
    });
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => { root.unmount(); });
    container.remove();
  });

  it('opens on what needs attention instead of the chat', async () => {
    await render();
    await click('Hỏi dự án');
    expect(container.querySelector('h2')?.textContent).toBe('Hỏi dự án');
    expect(text()).toContain('việc quá hạn');
    expect(text()).toContain('FreshCart');
  });

  it('keeps the earlier chat when the feature is off', async () => {
    projectAsk = false;
    await render();
    await click('Mở khung trợ lý AI DevFlow');
    expect(container.querySelector('h2')?.textContent).toBe('Trợ lý AI DevFlow');
    expect(mocks.request.mock.calls.some(([path]) => String(path).includes('/project-home'))).toBe(false);
  });

  it('sends a greeting to the chat once it is connected and comes back home', async () => {
    mocks.status = 'connecting';
    await render();
    await click('Hỏi dự án');
    await ask('xin chào');
    expect(mocks.sendMessage).not.toHaveBeenCalled();
    mocks.status = 'connected';
    await render();
    expect(mocks.sendMessage).toHaveBeenCalledTimes(1);
    expect(mocks.sendMessage.mock.calls[0][0]).toMatchObject({ message: 'xin chào', workspaceId: 'w1' });
    await click('Về màn hình đầu');
    expect(text()).toContain('việc quá hạn');
  });

  it('opens the planning table with the typed text and keeps it there', async () => {
    planning = true;
    const original = mocks.request.getMockImplementation()!;
    mocks.request.mockImplementation(async (path: string, init?: { body?: string }) => {
      if (path.endsWith('/project-questions') && init?.body) {
        const body = JSON.parse(init.body) as { question?: string };
        if (body.question === 'Chia task cho tính năng thanh toán') {
          return { kind: 'PLAN', gitKnown: true, ai: { state: 'NOT_USED' } };
        }
      }
      return original(path, init);
    });
    await render();
    await click('Hỏi dự án');
    await ask('Chia task cho tính năng thanh toán');
    expect(useAssistantStore.getState().planner).toEqual({
      workspaceId: 'w1', boardId: 'b1', request: 'Chia task cho tính năng thanh toán',
    });
    await act(async () => { useAssistantStore.getState().closePlanner(); });
    expect(Array.from(container.querySelectorAll('textarea')).some((item) => item.value === 'Chia task cho tính năng thanh toán')).toBe(true);
  });

  it('does not attach the old task to a chat message after widening the scope', async () => {
    taskHelp = true;
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    await click('FreshCart');
    await ask('chia việc nhỏ');
    await render();
    expect(mocks.sendMessage).toHaveBeenCalledTimes(1);
    expect(mocks.sendMessage.mock.calls[0][0]).toMatchObject({ workspaceId: 'w1', message: 'chia việc nhỏ' });
    expect(mocks.sendMessage.mock.calls[0][0]).not.toHaveProperty('contextTaskId');
  });

  it('keeps the answers while a greeting is in the chat', async () => {
    const original = mocks.request.getMockImplementation()!;
    let first = true;
    mocks.request.mockImplementation(async (path: string) => {
      if (!path.endsWith('/project-questions') || !first) return original(path);
      first = false;
      return { kind: 'MISSING', missing: 'PERSON', gitKnown: true, ai: { state: 'NOT_USED' } };
    });
    await render();
    await click('Hỏi dự án');
    await ask('việc của Lan');
    await ask('xin chào');
    expect(container.querySelector('article')!.closest('[hidden]')).not.toBeNull();
    await click('Về màn hình đầu');
    expect(container.querySelector('article')!.closest('[hidden]')).toBeNull();
  });

  it('still shows the task assistant for a task', async () => {
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    expect(text()).toContain('T-002');
    expect(text()).not.toContain('Cần chú ý');
  });

  it('shows what blocks the task, and asks the project from a task and back', async () => {
    taskHelp = true;
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    expect(text()).toContain('Đang bị chặn bởi gì?');
    expect(text()).toContain('Thẻ đã quá hạn.');
    await click('Cả workspace');
    expect(text()).toContain('Cần chú ý');
    expect(text()).not.toContain('Đang bị chặn bởi gì?');
    await click('T-002');
    expect(text()).toContain('Đang bị chặn bởi gì?');
    // The project panel stays mounted, so its answers are still there.
    expect(container.querySelector('[hidden]')?.textContent).toContain('Cần chú ý');
  });

  it('keeps the earlier task assistant when task help is off', async () => {
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    expect(text()).not.toContain('Đang bị chặn bởi gì?');
    expect(text()).not.toContain('Cả workspace');
  });

  it('says that an answer is about the task and asks the project instead', async () => {
    taskHelp = true;
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    await ask('Việc nào quá hạn?');
    const { conversationId } = mocks.sendMessage.mock.calls[0][0] as { conversationId: string };
    await act(async () => { mocks.onFrame!({ conversationId, seq: 0, type: 'CHUNK', content: 'Trả lời' }); mocks.onFrame!({ conversationId, seq: 1, type: 'END', content: '' }); });
    expect(text()).toContain('Trả lời theo thẻ T-002.');
    await click('Hỏi cả dự án');
    const asked = mocks.request.mock.calls.find(([path]) => String(path).endsWith('/project-questions'))!;
    expect(JSON.parse((asked[1] as { body: string }).body)).toMatchObject({ question: 'Việc nào quá hạn?' });
  });

  it('opens the planner from the panel and from a task, and only when the server offers it', async () => {
    await render();
    await click('Hỏi dự án');
    expect(text()).not.toContain('Lập kế hoạch công việc');
    await act(async () => { root.unmount(); });

    planning = true;
    root = createRoot(container);
    await render();
    await click('Hỏi dự án');
    await click('Lập kế hoạch công việc');
    expect(useAssistantStore.getState().planner).toEqual({ workspaceId: 'w1', boardId: 'b1' });
    await act(async () => { useAssistantStore.getState().closePlanner(); });

    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    await click('Chia thành nhiều thẻ');
    expect(useAssistantStore.getState().planner?.request).toContain(context.title);
    expect(useAssistantStore.getState().planner?.taskId).toBe(context.taskId);
    expect(mocks.request.mock.calls.some(([path]) => String(path).endsWith('/ai/plans'))).toBe(false);
  });

  it('asks a widened question once and reads the facts of the task again when reopened', async () => {
    taskHelp = true;
    const count = (end: string) => mocks.request.mock.calls.filter(([path]) => String(path).endsWith(end)).length;
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    await ask('Việc nào quá hạn?');
    const { conversationId } = mocks.sendMessage.mock.calls[0][0] as { conversationId: string };
    await act(async () => { mocks.onFrame!({ conversationId, seq: 0, type: 'ERROR', content: 'x' }); });
    expect(text()).not.toContain('Trả lời theo thẻ T-002.');
    await ask('Việc nào quá hạn?');
    const second = (mocks.sendMessage.mock.calls[1][0] as { conversationId: string }).conversationId;
    await act(async () => {
      mocks.onFrame!({ conversationId: second, seq: 0, type: 'CHUNK', content: 'Trả lời' });
      mocks.onFrame!({ conversationId: second, seq: 1, type: 'END', content: '' });
    });
    await click('Hỏi cả dự án');
    expect(document.activeElement?.tagName).toBe('TEXTAREA');
    expect(count('/project-questions')).toBe(1);

    await act(async () => { useAssistantStore.getState().close(); useAssistantStore.getState().clearContext(); });
    await act(async () => { useAssistantStore.setState({ open: true }); });
    expect(count('/project-questions')).toBe(1);

    const before = count('/blockers');
    await act(async () => { useAssistantStore.getState().close(); });
    await act(async () => { useAssistantStore.getState().openWithContext({ ...context, taskId: 't9' }); });
    await act(async () => { useAssistantStore.getState().close(); });
    await act(async () => { useAssistantStore.setState({ open: true }); });
    expect(count('/blockers')).toBe(before + 2);
  });

  it('keeps one frame when the scope changes between the task and the project', async () => {
    taskHelp = true;
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    expect(text()).not.toContain('Sẵn sàng');
    expect(container.querySelector('#devflow-chat-context')).toBeNull();
    const look = () => [container.querySelector('textarea')!.className, Array.from(container.querySelectorAll('button')).find((item) => item.textContent === 'Hỏi')!.className];
    const inTask = look();
    await click('FreshCart');
    expect(look()).toEqual(inTask);
  });

  it('says so when the task assistant has no connection', async () => {
    taskHelp = true;
    mocks.status = 'offline';
    await render();
    await act(async () => { useAssistantStore.getState().openWithContext(context); });
    expect(text()).toContain('Kết nối lại');
  });
});
