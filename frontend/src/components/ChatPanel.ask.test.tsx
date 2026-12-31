// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useAssistantStore } from '../stores/assistantStore';
import type { ChatConnectionStatus, ChatMessageRequest } from '../types/chat';
import ChatPanel from './ChatPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const mocks = vi.hoisted(() => ({
  status: 'connected' as string,
  sendMessage: vi.fn((request: ChatMessageRequest) => Boolean(request)),
  request: vi.fn(),
}));

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({ user: { id: 'user-1', fullName: 'An' }, request: mocks.request, getValidAccessToken: vi.fn() }),
}));
vi.mock('../hooks/useChatWebSocket', () => ({
  useChatWebSocket: () => ({ status: mocks.status as ChatConnectionStatus, sendMessage: mocks.sendMessage, cancelStream: vi.fn(), reconnect: vi.fn() }),
}));

const context = { taskId: 't1', taskKey: 'T-002', title: 'Trang thanh toán', workspaceId: 'w1', projectId: 'b1' };

describe('ChatPanel with project questions', () => {
  let root: Root;
  let container: HTMLDivElement;
  let projectAsk: boolean;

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
    await act(async () => { input.form!.requestSubmit(); });
  };

  beforeEach(() => {
    window.localStorage.clear();
    useAssistantStore.getState().reset();
    mocks.sendMessage.mockClear();
    mocks.status = 'connected';
    projectAsk = true;
    mocks.request.mockReset().mockImplementation(async (path: string) => {
      if (path.endsWith('/ai/features')) return { projectAsk };
      if (path.includes('/project-home')) return { gitKnown: true, overdue: 2, ciFailing: 0, blocked: 0, unassigned: 0, changes: [] };
      if (path.endsWith('/project-questions')) return { kind: 'CHAT', gitKnown: true, ai: { state: 'NOT_USED' } };
      if (path.endsWith('/boards/b1')) return { id: 'b1', workspaceId: 'w1', name: 'FreshCart', archived: false, columns: [] };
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
});
