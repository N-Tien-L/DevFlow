// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter, MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import App from '../App';
import * as authModule from '../auth/AuthProvider';
import { I18nProvider } from '../i18n/I18nProvider';
import { useNotificationStore } from '../stores/notificationStore';
import type { NotificationResponse } from '../types/notification';
import NotificationsPage from './NotificationsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const TASK = '99999999-9999-4999-8999-999999999999';
const item = (id: string, changes: Partial<NotificationResponse> = {}): NotificationResponse => ({
  id, eventId: `event-${id}`, workspaceId: 'ws-1', type: 'custom.type', title: `Title ${id}`, content: `Content ${id}`,
  referenceId: TASK, isRead: false, createdAt: new Date().toISOString(), readAt: null, ...changes,
});

let root: Root;
let host: HTMLDivElement;
const request = vi.fn();
const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));
const button = (text: string) => {
  const found = Array.from(host.querySelectorAll('button')).find((element) => element.textContent?.includes(text));
  if (!found) throw new Error(`No button "${text}"`);
  return found;
};
const click = async (text: string) => { await act(async () => button(text).click()); await settle(); };
const Location = () => <output>{useLocation().pathname + useLocation().search}</output>;

function serve(answers: Record<string, () => unknown>) {
  request.mockImplementation(async (path: string, init?: { method?: string }) => {
    const key = `${init?.method ?? 'GET'} ${path.split('?')[0]}`;
    if (!answers[key]) throw new Error(`Unexpected request ${key}`);
    return answers[key]();
  });
}
const list = (...content: NotificationResponse[]) => () => ({ content, page: 0, size: 20, hasNext: false });
const calls = (method: string, path: string) => request.mock.calls.filter(([url, init]) =>
  String(url).split('?')[0] === path && (init?.method ?? 'GET') === method).length;

async function mount(wide = false) {
  vi.stubGlobal('matchMedia', () => ({ matches: wide, addEventListener: vi.fn(), removeEventListener: vi.fn() }));
  await act(async () => root.render(
    <I18nProvider><MemoryRouter initialEntries={['/notifications']}><NotificationsPage /><Location /></MemoryRouter></I18nProvider>,
  ));
  await settle();
}

beforeEach(() => {
  request.mockReset();
  useNotificationStore.getState().reset();
  vi.spyOn(authModule, 'useAuth').mockReturnValue({
    user: { id: 'u-1' }, ready: true, sessionGeneration: 1, request,
  } as unknown as ReturnType<typeof authModule.useAuth>);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

const digest = (changes: Partial<NotificationResponse> = {}) => item('d', {
  type: 'risk.deadline_digest', referenceId: null, workspaceId: null, isRead: true, ...changes,
  details: {
    total: 12,
    tasks: [
      { id: '88888888-8888-4888-8888-888888888888', workspaceId: 'ws-1', key: 'T-012', title: 'Ship it', reasons: [{ code: 'NOT_STARTED', hours: 40 }] },
      { id: TASK, workspaceId: 'ws-2', key: 'T-014', title: 'Test it', reasons: [{ code: 'NOT_FINISHED', hours: 20 }, { code: 'BLOCKED', hours: 20 }] },
    ],
  },
});

it('lists the tasks of a collected deadline alert and opens the chosen one', async () => {
  serve({
    'GET /api/v1/notifications': list(digest()),
    [`GET /api/v1/tasks/${TASK}`]: () => ({ id: TASK, boardId: 'board-1' }),
  });
  await mount(true);
  expect(host.querySelector('h3')?.textContent).toBe('12 công việc có nguy cơ trễ hạn');
  expect(host.textContent).toContain('T-012, T-014 và 10 việc khác');
  expect(button('T-014 Test it').textContent).toContain('còn 20 giờ và chưa xong, đang bị chặn');

  await click('T-014 Test it');
  expect(host.querySelector('output')?.textContent).toBe(`/boards/board-1?task=${TASK}`);
});

it('opens an item below its row on a narrow screen and keeps it there once read', async () => {
  serve({
    'GET /api/v1/notifications': list(item('a'), item('b', { isRead: true })),
    'PATCH /api/v1/notifications/a/read': () => item('a', { isRead: true }),
    'POST /api/v1/notifications/a/read': () => item('a', { isRead: true }),
  });
  await mount();
  expect(host.querySelector('h3')).toBeNull();

  await click('Chưa đọc');
  expect(host.textContent).not.toContain('Title b');
  await click('Title a');
  expect(host.querySelector('li h3')?.textContent).toBe('Title a');
  await click('Đánh dấu đã đọc');
  expect(host.querySelector('li h3')?.textContent).toBe('Title a');
  expect(useNotificationStore.getState().notifications[0].isRead).toBe(true);
});

it('shows the first item beside the list on a wide screen and opens its task', async () => {
  serve({
    'GET /api/v1/notifications': list(item('a', { isRead: true }), item('b', { isRead: true })),
    [`GET /api/v1/tasks/${TASK}`]: () => ({ id: TASK, boardId: 'board-1' }),
  });
  await mount(true);
  expect(host.querySelector('section[aria-label="Nội dung thông báo"] h3')?.textContent).toBe('Title a');
  await click('Title b');
  expect(host.querySelector('section[aria-label="Nội dung thông báo"] h3')?.textContent).toBe('Title b');
  await click('Mở công việc');
  expect(host.querySelector('output')?.textContent).toBe(`/boards/board-1?task=${TASK}`);
});

it('reports a task that cannot be opened and stays on the page', async () => {
  serve({
    'GET /api/v1/notifications': list(item('a', { isRead: true })),
    [`GET /api/v1/tasks/${TASK}`]: () => { throw new Error('gone'); },
  });
  await mount(true);
  await click('Mở công việc');
  expect(host.querySelector('[role="alert"]')?.textContent).toContain('Không mở được công việc này');
  expect(host.querySelector('output')?.textContent).toBe('/notifications');
});

it.each(['selection', 'filter'] as const)('drops a slow task lookup after a new %s', async (change) => {
  for (const fails of [false, true]) {
    let settleLookup!: () => void;
    serve({
      'GET /api/v1/notifications': list(item('a', { isRead: true }), item('b', { isRead: true })),
      [`GET /api/v1/tasks/${TASK}`]: () => new Promise((resolve, reject) => {
        settleLookup = () => (fails ? reject(new Error('gone')) : resolve({ id: TASK, boardId: 'board-1' }));
      }),
    });
    await mount(true);
    await click('Mở công việc');
    await click(change === 'selection' ? 'Title b' : 'Chưa đọc');
    await act(async () => settleLookup());
    await settle();
    expect(host.querySelector('output')?.textContent).toBe('/notifications');
    expect(host.querySelector('[role="alert"]')).toBeNull();
    await act(async () => root.unmount());
    useNotificationStore.getState().reset();
    root = createRoot(host);
  }
});

it('opens the mute panel in the flow of the row on a narrow screen', async () => {
  serve({
    'GET /api/v1/notifications': list(item('a', { isRead: true })),
    [`GET /api/v1/notifications/preferences/workspaces/ws-1/tasks/${TASK}/mute`]: () => { throw new Error('offline'); },
  });
  await mount();
  await click('Title a');
  const trigger = host.querySelector<HTMLButtonElement>('li button[aria-expanded]')!;
  await act(async () => trigger.click());
  await settle();
  const panel = document.getElementById(trigger.getAttribute('aria-controls')!)!;
  expect(panel.className.split(' ')).not.toContain('absolute');
});

it('asks once after a failed load, then again only when the user retries', async () => {
  serve({ 'GET /api/v1/notifications': () => { throw new Error('offline'); } });
  await mount();
  expect(calls('GET', '/api/v1/notifications')).toBe(1);
  expect(host.querySelector('[role="alert"]')?.textContent).toContain('offline');
  serve({ 'GET /api/v1/notifications': list() });
  await click('Thử tải lại');
  expect(calls('GET', '/api/v1/notifications')).toBe(2);
  expect(host.textContent).toContain('Bạn chưa có thông báo nào');
});

it('loads the list again after a reconnect marks it stale', async () => {
  serve({ 'GET /api/v1/notifications': list(item('a')) });
  await mount();
  await act(async () => useNotificationStore.getState().markStale());
  await settle();
  expect(calls('GET', '/api/v1/notifications')).toBe(2);
});

it('has one search button, in the header', async () => {
  serve({ 'GET /api/v1/notifications': list() });
  window.history.replaceState(null, '', '/notifications');
  vi.stubGlobal('matchMedia', () => ({ matches: false, addEventListener: vi.fn(), removeEventListener: vi.fn() }));
  await act(async () => root.render(<I18nProvider><BrowserRouter><App /></BrowserRouter></I18nProvider>));
  await vi.waitFor(() => expect(host.querySelector('h1')?.textContent).toContain('Thông báo'));
  const search = Array.from(host.querySelectorAll('button')).filter((element) => element.textContent?.includes('Tìm kiếm'));
  expect(search).toHaveLength(1);
  expect(search[0].closest('.df-utilities')).not.toBeNull();
  window.history.replaceState(null, '', '/');
});
