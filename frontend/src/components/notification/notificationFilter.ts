import type { MessageKey } from '../../i18n/I18nProvider';
import type { NotificationResponse } from '../../types/notification';

export type InboxFilter = 'all' | 'unread' | 'mention' | 'ci';

/** `text` is a product term that is the same in every language. */
export const INBOX_FILTERS: readonly ({ key: InboxFilter; label: MessageKey } | { key: InboxFilter; text: string })[] = [
  { key: 'all', label: 'audit.sourceAll' },
  { key: 'unread', label: 'notification.filterUnread' },
  { key: 'mention', label: 'preferences.mention' },
  { key: 'ci', text: 'CI / PR' },
];

export function matchesFilter(notification: NotificationResponse, filter: InboxFilter): boolean {
  if (filter === 'all') return true;
  if (filter === 'unread') return !notification.isRead;
  if (filter === 'mention') return notification.type === 'task.comment_mentioned';
  return (
    notification.type === 'ci.task_failed'
    || notification.type === 'ci.failure_summarized'
    || notification.type === 'git.pr_opened'
    || notification.type === 'git.pr_merged'
  );
}
