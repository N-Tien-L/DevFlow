// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { parseProblemDetail } from '../../api/problemDetail';
import { ApiError } from '../../types/board';
import { NotificationSettingsSection } from './NotificationSettingsSection';

const auth = vi.hoisted(() => ({
  request: vi.fn(),
  sessionGeneration: 1,
  user: { id: 'user-1' },
}));
vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => auth }));

const channel = { inApp: true, email: 'OFF' };
const preferences = {
  version: 0, zoneId: 'UTC', digestTime: '08:00',
  channels: {
    ASSIGNMENT: channel, COMMENT: channel, MENTION: channel, CI_FAILURE: channel, DEADLINE_RISK: channel,
  },
};
const emptyPreview = {
  zoneId: 'UTC', localDate: '2026-12-14', scheduledAt: '2026-12-14T08:00:00Z',
  total: 0, truncated: false, items: [],
};

let root: Root;
let container: HTMLDivElement;
const render = () => act(async () => root.render(<NotificationSettingsSection />));

function button(label: string) {
  const element = Array.from(container.querySelectorAll('button')).find((item) => item.textContent === label);
  if (!element) throw new Error(`Missing button "${label}"`);
  return element;
}

function input(label: string) {
  const element = Array.from(container.querySelectorAll('label'))
    .find((item) => item.textContent?.toLowerCase() === label.toLowerCase())?.control;
  if (!(element instanceof HTMLInputElement)) throw new Error(`Missing input "${label}"`);
  return element;
}

function select(label: string) {
  const element = Array.from(container.querySelectorAll('label'))
    .find((item) => item.textContent?.toLowerCase() === label.toLowerCase())?.control;
  if (!(element instanceof HTMLSelectElement)) throw new Error(`Missing select "${label}"`);
  return element;
}

async function changeZone(zone: string) {
  await act(async () => {
    const element = input('Time zone');
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, zone);
    element.dispatchEvent(new Event('input', { bubbles: true }));
  });
}

async function chooseEmail(label: string, value: string) {
  await act(async () => {
    const element = select(label);
    element.value = value;
    element.dispatchEvent(new Event('change', { bubbles: true }));
  });
}

describe('notification settings', () => {
  beforeEach(() => {
    vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', true);
    auth.request.mockReset();
    auth.user = { id: 'user-1' };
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

  it('saves independent delivery choices and uses the returned version on the next save', async () => {
    auth.request.mockResolvedValueOnce(preferences).mockImplementation(async (_path, init: RequestInit) => {
      const body = JSON.parse(String(init.body));
      return { ...body, version: body.version + 1 };
    });
    await render();

    expect(container.querySelectorAll('input[type="checkbox"]')).toHaveLength(5);
    expect(container.querySelectorAll('select')).toHaveLength(5);
    await act(async () => input('Comments in-app').click());
    await chooseEmail('Mentions email', 'DAILY');
    await chooseEmail('Assignments email', 'IMMEDIATE');
    await act(async () => button('Save preferences').click());

    expect(JSON.parse(auth.request.mock.calls[1][1].body)).toEqual({
      ...preferences,
      channels: {
        ...preferences.channels,
        COMMENT: { inApp: false, email: 'OFF' },
        MENTION: { inApp: true, email: 'DAILY' },
        ASSIGNMENT: { inApp: true, email: 'IMMEDIATE' },
      },
    });
    expect(container.textContent).toContain('Notification preferences saved.');
    await chooseEmail('Mentions email', 'OFF');
    await act(async () => button('Save preferences').click());
    expect(JSON.parse(auth.request.mock.calls[2][1].body).version).toBe(1);
  });

  it('validates time zone and send time before submitting', async () => {
    auth.request.mockResolvedValueOnce(preferences);
    await render();

    await changeZone('+02:00');
    await act(async () => {
      const time = input('Daily send time');
      Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(time, '');
      time.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => button('Save preferences').click());

    expect(input('Time zone').getAttribute('aria-invalid')).toBe('true');
    expect(input('Daily send time').getAttribute('aria-invalid')).toBe('true');
    expect(auth.request).toHaveBeenCalledTimes(1);
  });

  it('keeps stale edits visible until the user explicitly reloads the saved copy', async () => {
    auth.request.mockResolvedValueOnce(preferences)
      .mockRejectedValueOnce(new ApiError('Conflict', 409))
      .mockResolvedValueOnce({ ...preferences, version: 7, zoneId: 'Asia/Ho_Chi_Minh' });
    await render();

    await chooseEmail('Mentions email', 'DAILY');
    await act(async () => button('Save preferences').click());
    expect(container.querySelector('[role="alert"]')?.textContent).toContain('changed in another session');
    expect(select('Mentions email').value).toBe('DAILY');
    expect(button('Save preferences').disabled).toBe(true);

    await act(async () => button('Discard edits and reload').click());
    expect(input('Time zone').value).toBe('Asia/Ho_Chi_Minh');
    expect(select('Mentions email').value).toBe('OFF');
  });

  it('honors separate preview throttling and renders empty and truncated results', async () => {
    vi.useFakeTimers();
    auth.request.mockResolvedValueOnce(preferences)
      .mockRejectedValueOnce(new ApiError('Too many requests', 429, parseProblemDetail({}, 429, new Headers({ 'Retry-After': '2' }))))
      .mockResolvedValueOnce(emptyPreview)
      .mockResolvedValueOnce({
        ...emptyPreview, total: 2, truncated: true,
        items: [{ category: 'MENTION', occurredAt: '2026-12-13T07:00:00Z', workspaceId: 'w1', taskId: 't1' }],
      });
    await render();

    await act(async () => button('Preview daily digest').click());
    expect(button('Preview daily digest').disabled).toBe(true);
    expect(container.textContent).toContain('Try again in 2s');
    expect(button('Save preferences').disabled).toBe(false);

    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });
    await act(async () => button('Preview daily digest').click());
    expect(container.textContent).toContain('No activity is eligible for this digest.');

    await act(async () => button('Preview daily digest').click());
    expect(container.textContent).toContain('Showing 1 of 2 items.');
    expect(container.querySelector('li time')?.getAttribute('datetime')).toBe('2026-12-13T07:00:00Z');
  });

  it('honors Retry-After on saves and gives preview its own request state', async () => {
    vi.useFakeTimers();
    auth.request.mockResolvedValueOnce(preferences)
      .mockRejectedValueOnce(new ApiError('Too many requests', 429, { status: 429, retryAfterSeconds: 2 }))
      .mockResolvedValueOnce(emptyPreview)
      .mockResolvedValueOnce({ ...preferences, version: 1 });
    await render();
    await chooseEmail('Mentions email', 'DAILY');
    await act(async () => button('Save preferences').click());

    expect(button('Save preferences').disabled).toBe(true);
    expect(button('Preview daily digest').disabled).toBe(false);
    await act(async () => button('Preview daily digest').click());
    expect(container.textContent).toContain('No activity is eligible for this digest.');
    expect(select('Mentions email').value).toBe('DAILY');
    await act(async () => { await vi.advanceTimersByTimeAsync(2_000); });
    await act(async () => button('Save preferences').click());
    expect(container.textContent).toContain('Notification preferences saved.');
    expect(container.textContent).not.toContain('No activity is eligible');
  });

  it('aborts pending work on account change and ignores the previous account response', async () => {
    let resolvePreview: (value: typeof emptyPreview) => void = () => {};
    auth.request.mockResolvedValueOnce(preferences)
      .mockReturnValueOnce(new Promise((resolve) => { resolvePreview = resolve; }))
      .mockResolvedValueOnce({ ...preferences, zoneId: 'Asia/Ho_Chi_Minh' });
    await render();
    await chooseEmail('Mentions email', 'DAILY');
    await act(async () => button('Preview daily digest').click());
    const signal: AbortSignal = auth.request.mock.calls[1][1].signal;

    auth.user = { id: 'user-2' };
    auth.sessionGeneration = 2;
    await render();
    await act(async () => resolvePreview(emptyPreview));

    expect(signal.aborted).toBe(true);
    expect(input('Time zone').value).toBe('Asia/Ho_Chi_Minh');
    expect(select('Mentions email').value).toBe('OFF');
    expect(container.textContent).not.toContain('No activity is eligible');
  });
});
