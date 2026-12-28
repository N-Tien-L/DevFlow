// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { I18nProvider } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import { NotificationMuteMenu } from './NotificationMuteMenu';

const auth = vi.hoisted(() => ({
  request: vi.fn(),
  sessionGeneration: 1,
  user: { id: 'user-1' },
}));
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }));

let root: Root;
let container: HTMLDivElement;
const render = (scope: 'TASK' | 'BOARD', targetId = 'target') => act(async () =>
  root.render(<NotificationMuteMenu workspaceId="workspace" scope={scope} targetId={targetId} />));

function button(label: string) {
  const element = Array.from(container.querySelectorAll('button')).find((item) => item.textContent === label);
  if (!element) throw new Error(`Missing button "${label}"`);
  return element;
}

describe('notification mute menu', () => {
  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    auth.request.mockReset();
    auth.sessionGeneration = 1;
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('loads on open, and shows the inherited board mute after clearing the direct task mute', async () => {
    const inherited = { muted: false, effectiveMuted: true };
    auth.request.mockResolvedValueOnce({ muted: true, effectiveMuted: true })
      .mockResolvedValueOnce(undefined).mockResolvedValueOnce(inherited);
    await render('TASK');
    expect(auth.request).not.toHaveBeenCalled();

    await act(async () => button('Thông báo công việc').click());
    expect(container.textContent).toContain('Đang tắt thông báo công việc.');
    await act(async () => button('Bật thông báo công việc').click());

    expect(JSON.parse(auth.request.mock.calls[1][1].body)).toEqual({
      workspaceId: 'workspace', scope: 'TASK', targetId: 'target', muted: false,
    });
    expect(container.textContent).toContain('Đã tắt thông báo cho cả bảng.');
    expect(button('Tắt riêng cho công việc này')).toBeDefined();
  });

  it('is written in English when the interface is English', async () => {
    auth.request.mockResolvedValueOnce({ muted: false, effectiveMuted: false });
    await act(async () => root.render(
      <I18nProvider initialLocale="en"><NotificationMuteMenu workspaceId="w" scope="BOARD" targetId="t" /></I18nProvider>,
    ));
    await act(async () => button('Board notifications').click());

    expect(container.textContent).toContain('Notifications for this board are on.');
    expect(button('Turn off board notifications')).toBeDefined();
  });

  it('persists board mute and unmute and reloads current state when reopened', async () => {
    const off = { muted: false, effectiveMuted: false };
    const on = { muted: true, effectiveMuted: true };
    auth.request.mockResolvedValueOnce(off)
      .mockResolvedValueOnce(undefined).mockResolvedValueOnce(on)
      .mockResolvedValueOnce(undefined).mockResolvedValueOnce(off)
      .mockResolvedValueOnce(on);
    await render('BOARD');
    await act(async () => button('Thông báo bảng').click());
    await act(async () => button('Tắt thông báo bảng').click());
    expect(JSON.parse(auth.request.mock.calls[1][1].body).muted).toBe(true);
    await act(async () => button('Bật thông báo bảng').click());
    expect(JSON.parse(auth.request.mock.calls[3][1].body).muted).toBe(false);
    await act(async () => button('Thông báo bảng').click());
    await act(async () => button('Thông báo bảng').click());
    expect(button('Bật thông báo bảng')).toBeDefined();
  });

  it('honors Retry-After without pretending the mute succeeded', async () => {
    vi.useFakeTimers();
    auth.request.mockResolvedValueOnce({ muted: false, effectiveMuted: false })
      .mockRejectedValueOnce(new ApiError('Too many requests', 429, { status: 429, retryAfterSeconds: 1 }));
    await render('BOARD');
    await act(async () => button('Thông báo bảng').click());
    await act(async () => button('Tắt thông báo bảng').click());

    expect(button('Tắt thông báo bảng').disabled).toBe(true);
    expect(container.textContent).toContain('Thử lại sau 1 giây');
    await act(async () => { await vi.advanceTimersByTimeAsync(1_000); });
    expect(button('Tắt thông báo bảng').disabled).toBe(false);
    expect(auth.request).toHaveBeenCalledTimes(2);
  });

  it('aborts a pending read when the target changes', async () => {
    let resolveMute: (value: { muted: boolean; effectiveMuted: boolean }) => void = () => {};
    auth.request.mockReturnValueOnce(new Promise((resolve) => { resolveMute = resolve; }));
    await render('TASK', 'old-task');
    await act(async () => button('Thông báo công việc').click());
    const signal: AbortSignal = auth.request.mock.calls[0][1].signal;

    await render('TASK', 'new-task');
    await act(async () => resolveMute({ muted: true, effectiveMuted: true }));
    expect(signal.aborted).toBe(true);
    expect(button('Thông báo công việc').getAttribute('aria-expanded')).toBe('false');
    expect(container.textContent).not.toContain('Đang tắt thông báo công việc.');
  });

  it('closes on Escape, keeps focus on the trigger and stops a pending read', async () => {
    auth.request.mockReturnValueOnce(new Promise(() => {}));
    await render('TASK');
    const trigger = button('Thông báo công việc');
    await act(async () => {
      trigger.focus();
      trigger.click();
    });
    const signal: AbortSignal = auth.request.mock.calls[0][1].signal;
    const escape = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });

    await act(async () => { trigger.dispatchEvent(escape); });
    expect(escape.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe(trigger);
    expect(trigger.getAttribute('aria-expanded')).toBe('false');
    expect(signal.aborted).toBe(true);
  });
});
