// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { beforeEach, afterEach, expect, it, vi } from 'vitest';
import { SessionList, type SessionListProps } from './SessionList';

const row = {
  sessionId: 'opaque-123',
  deviceLabel: 'Firefox',
  startedAt: '2026-01-01T00:00:00Z',
  lastIssuedAt: '2026-01-02T01:00:00Z',
  current: false,
};
let props: SessionListProps;
let root: Root;
let host: HTMLDivElement;
const show = (changes: Partial<SessionListProps> = {}) =>
  act(() => {
    root.render(<SessionList {...props} {...changes} />);
  });
const button = (label: string) => {
  const el = Array.from(host.querySelectorAll('button')).find((b) => b.textContent?.trim() === label);
  if (!el) throw Error('Missing ' + label);
  return el;
};
const click = (label: string) =>
  act(() => {
    button(label).click();
  });
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
  host = document.createElement('div');
  document.body.append(host);
  root = createRoot(host);
  props = {
    sessions: [row],
    loading: false,
    error: null,
    hasMore: false,
    revoking: false,
    onMore: vi.fn(),
    onRetry: vi.fn(),
    onRevoke: vi.fn(),
  };
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});
it('shows loading status', () => {
  show({ loading: true, sessions: [] });
  expect(host.querySelector('[role="status"]')?.textContent).toMatch(/đang tải/i);
});
it('shows empty list', () => {
  show({ sessions: [] });
  expect(host.textContent).toContain('Chưa có phiên');
});
it('offers retry on error', () => {
  show({ error: 'Thử sau' });
  expect(host.querySelector('[role="alert"]')?.textContent).toContain('Thử sau');
  click('Thử lại');
  expect(props.onRetry).toHaveBeenCalledTimes(1);
});
it('handles missing data and discloses no ID', () => {
  show({ sessions: [{ ...row, deviceLabel: null, current: null }] });
  expect(host.textContent).toContain('Không rõ thiết bị');
  expect(host.textContent).not.toContain(row.sessionId);
  expect(host.querySelector('h2')?.textContent).toContain('Phiên đăng nhập');
  expect(host.querySelectorAll('time')).toHaveLength(2);
});
it('paginates once and disables while loading', () => {
  show({ hasMore: true });
  click('Xem thêm');
  show({ hasMore: true, loading: true });
  click('Xem thêm');
  expect(props.onMore).toHaveBeenCalledTimes(1);
  expect(host.textContent).toContain('Firefox');
});
it('supports escape and restores focus', () => {
  show();
  const trigger = button('Thu hồi');
  trigger.focus();
  click('Thu hồi');
  const dialog = host.querySelector('[role="dialog"]');
  expect(dialog?.getAttribute('aria-modal')).toBe('true');
  expect(document.activeElement).toBe(button('Hủy'));
  act(() => {
    button('Hủy').dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
  });
  expect(host.querySelector('[role="dialog"]')).toBeNull();
  expect(document.activeElement).toBe(trigger);
  expect(props.onRevoke).not.toHaveBeenCalled();
});
it('warns for self and requires confirmation', () => {
  show({ sessions: [{ ...row, current: true }] });
  expect(host.textContent).toContain('Phiên hiện tại');
  click('Thu hồi');
  expect(host.querySelector('[role="dialog"]')?.textContent).toMatch(/đăng xuất/i);
  expect(props.onRevoke).not.toHaveBeenCalled();
  click('Xác nhận thu hồi');
  expect(props.onRevoke).toHaveBeenCalledWith(row.sessionId);
  expect(props.onRevoke).toHaveBeenCalledTimes(1);
});
it('disables revocation while busy', () => {
  show({ revoking: true });
  expect(button('Thu hồi').disabled).toBe(true);
});
it('removes stale confirmation when session disappears', () => {
  show();
  click('Thu hồi');
  show({ sessions: [] });
  expect(host.querySelector('[role="dialog"]')).toBeNull();
  expect(props.onRevoke).not.toHaveBeenCalled();
});
it('does not restore a stale dialog when a removed session reappears', () => {
  show();
  click('Thu hồi');
  expect(host.textContent).toContain('sẽ bị đăng xuất. Việc này có thể diễn ra ngay hoặc chậm nhất sau khoảng một giờ');
  show({ sessions: [] });
  show();
  expect(host.querySelector('[role="dialog"]')).toBeNull();
});
it('cycles focus within the confirmation and cancels without revoking', () => {
  show();
  click('Thu hồi');
  const tab = (shiftKey = false) =>
    act(() => {
      document.activeElement?.dispatchEvent(
        new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, shiftKey }),
      );
    });
  tab(true);
  expect(document.activeElement).toBe(button('Xác nhận thu hồi'));
  tab();
  expect(document.activeElement).toBe(button('Hủy'));
  click('Hủy');
  expect(props.onRevoke).not.toHaveBeenCalled();
});
