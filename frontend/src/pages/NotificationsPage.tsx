import { useEffect, useMemo, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton, primaryButtonClass } from '../components/auth/FormControls';
import { BellIcon } from '../components/common/Icons';
import { Badge, EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import { DigestTaskList } from '../components/notification/DigestTaskList';
import { INBOX_FILTERS, matchesFilter, type InboxFilter } from '../components/notification/notificationFilter';
import { getNotificationIcon } from '../components/notification/NotificationItem';
import { NotificationMuteMenu } from '../components/notification/NotificationMuteMenu';
import { digestTasks, notificationText } from '../components/notification/notificationText';
import { notificationTaskId, useOpenNotification } from '../components/notification/useOpenNotification';
import { useMediaQuery } from '../hooks/useMediaQuery';
import { useI18n } from '../i18n/I18nProvider';
import { useNotificationStore } from '../stores/notificationStore';
import type { NotificationResponse } from '../types/notification';

/** The inbox: a list with the selected item beside it, or below its row on a narrow screen. */
export default function NotificationsPage() {
  const { t, locale } = useI18n();
  const { request } = useAuth();
  const {
    notifications, unreadCount, hasLoaded, isLoading, isLoadingMore, hasMore, error,
    fetchNotifications, loadMore, markAsRead, markAllAsRead,
  } = useNotificationStore();
  const { open, cancel } = useOpenNotification();
  const wide = useMediaQuery('(min-width: 1024px)');
  const [filter, setFilter] = useState<InboxFilter>('all');
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [failedAction, setFailedAction] = useState<'read' | 'open' | null>(null);

  // Also runs when a reconnect marks the list stale. After an error it waits for the user to retry.
  useEffect(() => {
    if (!hasLoaded && !isLoading && error === null) void fetchNotifications(request, 0);
  }, [error, fetchNotifications, hasLoaded, isLoading, request]);

  // The selected item stays in the list after it no longer matches, e.g. once it is read.
  const visible = useMemo(
    () => notifications.filter((item) => item.id === selectedId || matchesFilter(item, filter)),
    [filter, notifications, selectedId],
  );
  const selected = visible.find((item) => item.id === selectedId) ?? (wide ? visible[0] : undefined);
  const days = useMemo(() => {
    const groups: { label: string; items: NotificationResponse[] }[] = [];
    for (const item of visible) {
      const label = dayLabel(item.createdAt, locale);
      const last = groups.at(-1);
      if (last?.label === label) last.items.push(item);
      else groups.push({ label, items: [item] });
    }
    return groups;
  }, [locale, visible]);
  const hasUnread = unreadCount > 0 || notifications.some((item) => !item.isRead);

  const markRead = (id: string) => markAsRead(request, id).catch(() => setFailedAction('read'));

  const detail = (item: NotificationResponse) => (
    <NotificationDetail
      key={item.id}
      notification={item}
      wide={wide}
      onMarkRead={() => { setFailedAction(null); void markRead(item.id); }}
      onOpen={(target) => {
        setFailedAction(null);
        if (!item.isRead) void markRead(item.id);
        void open(target).catch(() => setFailedAction('open'));
      }}
    />
  );

  return (
    <SettingsPage
      section="notifications"
      title={t('notification.title')}
      description={t('notification.pageHint')}
      badge={unreadCount > 0 && <Badge tone="brand">{t('notification.new', { count: unreadCount > 99 ? '99+' : unreadCount })}</Badge>}
      action={(
        <SecondaryButton
          disabled={!hasUnread || isLoading}
          onClick={() => {
            setFailedAction(null);
            void markAllAsRead(request).catch(() => setFailedAction('read'));
          }}
        >
          {t('notification.markAll')}
        </SecondaryButton>
      )}
    >
      <div role="group" aria-label={t('notification.filter')} className="mb-4 flex flex-wrap gap-1">
        {INBOX_FILTERS.map((item) => (
          <button
            key={item.key}
            type="button"
            aria-pressed={filter === item.key}
            onClick={() => { cancel(); setFilter(item.key); setSelectedId(null); }}
            className={clsx(
              'min-h-10 rounded-lg px-3.5 text-sm font-semibold',
              filter === item.key
                ? 'bg-[var(--df-tint)] text-[var(--df-on-tint)]'
                : 'text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]',
            )}
          >
            {'label' in item ? t(item.label) : item.text}
          </button>
        ))}
      </div>

      {failedAction && (
        <FormAlert tone="error" className="mb-4">{t(failedAction === 'read' ? 'notification.readError' : 'notification.openError')}</FormAlert>
      )}
      {error !== null && (
        <FormAlert tone="error" className="mb-4">
          <p>{error || t('notification.loadError')}</p>
          <button type="button" className="mt-1 font-semibold underline underline-offset-2" onClick={() => void fetchNotifications(request, 0)}>
            {t('common.reload')}
          </button>
        </FormAlert>
      )}

      {notifications.length === 0 ? (
        error === null && (hasLoaded
          ? <EmptyStatePanel icon={<BellIcon className="size-6" />} title={t('notification.empty')} description={t('notification.emptyHint')} />
          : (
            <p role="status" className="flex items-center gap-2 text-sm text-[var(--df-ink-muted)]">
              <LoadingSpinner className="size-4" />
              {t('notification.loading')}
            </p>
          ))
      ) : (
        <div className="grid min-w-0 gap-4 lg:grid-cols-[minmax(0,3fr)_minmax(0,2fr)] lg:items-start">
          <section aria-label={t('notification.list')} aria-busy={isLoading || undefined} className="min-w-0 overflow-hidden rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-xs">
            {visible.length === 0 && <p className="p-5 text-sm text-[var(--df-ink-muted)]">{t('notification.emptyFilter')}</p>}
            {days.map((day) => (
              <div key={`${day.label}:${day.items[0].id}`}>
                <h2 className="border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-4 py-2 text-xs font-semibold text-[var(--df-ink-secondary)]">{day.label}</h2>
                <ul className="divide-y divide-[var(--df-border)] border-b border-[var(--df-border)]">
                  {day.items.map((item) => (
                    <NotificationRow
                      key={item.id}
                      notification={item}
                      selected={item.id === selected?.id}
                      onSelect={() => {
                        // A task still being looked up belongs to the item the user just left.
                        cancel();
                        setSelectedId(!wide && item.id === selected?.id ? null : item.id);
                      }}
                    >
                      {!wide && item.id === selected?.id && detail(item)}
                    </NotificationRow>
                  ))}
                </ul>
              </div>
            ))}
            {hasMore && (
              <div className="p-3 text-center">
                <SecondaryButton disabled={isLoadingMore} onClick={() => void loadMore(request)}>
                  {isLoadingMore ? t('notification.loadingMore') : t('notification.loadMore')}
                </SecondaryButton>
              </div>
            )}
          </section>
          {wide && selected && (
            <section aria-label={t('notification.detail')} className="min-w-0 rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-xs lg:sticky lg:top-20">
              {detail(selected)}
            </section>
          )}
        </div>
      )}
    </SettingsPage>
  );
}

function NotificationRow({ notification, selected, onSelect, children }: {
  notification: NotificationResponse;
  selected: boolean;
  onSelect(): void;
  children: ReactNode;
}) {
  const { t, locale } = useI18n();
  const { title, content } = notificationText(notification, t);
  const { bg, icon } = getNotificationIcon(notification.type);
  return (
    <li>
      <button
        type="button"
        aria-pressed={selected}
        onClick={onSelect}
        className={clsx(
          'flex w-full items-start gap-3 border-l-2 px-3.5 py-3.5 text-left focus-visible:-outline-offset-2',
          selected ? 'border-[var(--df-brand)] bg-[var(--df-surface-subtle)]' : 'border-transparent hover:bg-[var(--df-surface-subtle)]',
        )}
      >
        <span aria-hidden="true" className={clsx('grid size-8 shrink-0 place-items-center rounded-full ring-1 ring-inset', bg)}>{icon}</span>
        <span className="min-w-0 flex-1">
          <span className={clsx('block text-sm leading-5 [overflow-wrap:anywhere]', notification.isRead ? 'font-medium' : 'font-bold')}>
            {!notification.isRead && <span className="sr-only">{t('notification.filterUnread')}: </span>}
            {title}
          </span>
          <span className="mt-0.5 line-clamp-1 text-xs leading-5 text-[var(--df-ink-muted)]">{content}</span>
        </span>
        <span className="flex shrink-0 flex-col items-end gap-1.5 text-xs text-[var(--df-ink-muted)] tabular-nums">
          <time dateTime={notification.createdAt}>
            {new Date(notification.createdAt).toLocaleTimeString(locale, { hour: '2-digit', minute: '2-digit' })}
          </time>
          {!notification.isRead && <span aria-hidden="true" className="size-1.5 rounded-full bg-[var(--df-brand)]" />}
        </span>
      </button>
      {children}
    </li>
  );
}

function NotificationDetail({ notification, wide, onMarkRead, onOpen }: {
  notification: NotificationResponse;
  wide: boolean;
  onMarkRead(): void;
  onOpen(notification: NotificationResponse): void;
}) {
  const { t, locale } = useI18n();
  const { title, content } = notificationText(notification, t);
  const taskId = notificationTaskId(notification);
  const tasks = digestTasks(notification);
  const moreTasks = (notification.details?.total ?? 0) - tasks.length;
  return (
    <div className="space-y-4 p-4 sm:p-5">
      <div>
        <p className="text-xs text-[var(--df-ink-muted)]">
          <time dateTime={notification.createdAt}>{new Date(notification.createdAt).toLocaleString(locale)}</time>
        </p>
        <h3 className="mt-1.5 text-base font-bold [overflow-wrap:anywhere]">{title}</h3>
        {tasks.length === 0 && <p className="mt-2 text-sm leading-6 whitespace-pre-line text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">{content}</p>}
      </div>
      <DigestTaskList notification={notification} onOpen={onOpen} className="-mx-2" />
      {moreTasks > 0 && <p className="text-xs text-[var(--df-ink-muted)]">{content}</p>}
      <div className="flex flex-wrap items-center gap-2">
        {taskId && <button type="button" onClick={() => onOpen(notification)} className={primaryButtonClass}>{t('notification.openTask')}</button>}
        {!notification.isRead && <SecondaryButton onClick={onMarkRead}>{t('notification.markRead')}</SecondaryButton>}
        {taskId && notification.workspaceId && <NotificationMuteMenu workspaceId={notification.workspaceId} scope="TASK" targetId={taskId} inFlow={!wide} />}
      </div>
    </div>
  );
}

function dayLabel(value: string, locale: string): string {
  const date = new Date(value);
  const midnight = (day: Date) => new Date(day.getFullYear(), day.getMonth(), day.getDate()).getTime();
  const days = Math.round((midnight(date) - midnight(new Date())) / 86_400_000);
  if (days === 0 || days === -1) {
    const label = new Intl.RelativeTimeFormat(locale, { numeric: 'auto' }).format(days, 'day');
    return label.charAt(0).toLocaleUpperCase(locale) + label.slice(1);
  }
  return date.toLocaleDateString(locale, { weekday: 'long', day: 'numeric', month: 'long' });
}
