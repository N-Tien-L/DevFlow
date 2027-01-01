// @vitest-environment jsdom
import { act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, expect, it, vi } from 'vitest';
import { I18nProvider } from '../../i18n/I18nProvider';
import type { NotificationResponse } from '../../types/notification';
import { NotificationItem } from './NotificationItem';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

afterEach(() => { document.body.innerHTML = ''; });

const digest: NotificationResponse = {
  id: 'n', eventId: 'e', workspaceId: 'w', type: 'risk.deadline_digest', title: 'Deadlines at risk', content: 'server text',
  referenceId: null, isRead: false, createdAt: new Date().toISOString(), readAt: null,
  details: { total: 1, tasks: [{ id: 'task-1', workspaceId: 'w', key: 'T-012', title: 'Ship it', reasons: [{ code: 'URGENT', hours: 3 }] }] },
};

it('opens a task of a collected alert from a button beside the row', async () => {
  const host = document.body.appendChild(document.createElement('div'));
  const root = createRoot(host);
  const onMarkRead = vi.fn();
  const onSelect = vi.fn();
  await act(async () => root.render(
    <I18nProvider><NotificationItem notification={digest} onMarkRead={onMarkRead} onSelect={onSelect} /></I18nProvider>,
  ));

  const task = host.querySelector('li button')!;
  expect(task.textContent).toBe('T-012 Ship itưu tiên khẩn cấp');
  expect(task.closest('[role="button"]')).toBeNull();
  await act(async () => (task as HTMLButtonElement).click());

  expect(onMarkRead).toHaveBeenCalledExactlyOnceWith('n');
  expect(onSelect).toHaveBeenCalledExactlyOnceWith({ ...digest, referenceId: 'task-1' });
  await act(async () => root.unmount());
});
