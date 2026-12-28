import { useI18n } from '../../i18n/I18nProvider';
import { useEffect, useMemo, useRef, useState, type RefObject } from 'react';
import type { ApiRequest } from '../../api/boardApi';
import { useNotificationStore } from '../../stores/notificationStore';
import type { NotificationResponse } from '../../types/notification';
import { XIcon } from '../common/Icons';
import { NotificationItem } from './NotificationItem';

type InboxFilter = 'all' | 'unread' | 'mention' | 'ci';

function matchesFilter(notification: NotificationResponse, filter: InboxFilter): boolean {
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

interface NotificationDropdownProps {
  request: ApiRequest;
  triggerRef?: RefObject<HTMLElement | null>;
  onClose: () => void;
  onSelectNotification?: (notification: NotificationResponse) => Promise<void>;
}

export function NotificationDropdown({
  request,
  triggerRef,
  onClose,
  onSelectNotification,
}: NotificationDropdownProps) {
  const { t } = useI18n();
  const {
    notifications,
    unreadCount,
    hasLoaded,
    isLoading,
    isLoadingMore,
    hasMore,
    error,
    fetchNotifications,
    loadMore,
    markAsRead,
    markAllAsRead,
  } = useNotificationStore();

  const dropdownRef = useRef<HTMLDivElement>(null);
  const didAttemptFetchRef = useRef(false);
  const [failedAction, setFailedAction] = useState<'read' | 'open' | null>(null);
  const [filter, setFilter] = useState<InboxFilter>('all');
  const hasUnread = unreadCount > 0 || notifications.some((notification) => !notification.isRead);
  const visibleNotifications = useMemo(
    () => notifications.filter((item) => matchesFilter(item, filter)),
    [filter, notifications],
  );

  // Lazy load notifications once on open when not yet loaded (guards against infinite loop on empty/error)
  useEffect(() => {
    if (!didAttemptFetchRef.current && !hasLoaded && !isLoading && error === null) {
      didAttemptFetchRef.current = true;
      void fetchNotifications(request, 0);
    }
  }, [error, fetchNotifications, hasLoaded, isLoading, request]);

  // Click outside and Escape key listeners (with focus restoration on Escape)
  useEffect(() => {
    function handleKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        onClose();
        triggerRef?.current?.focus();
      }
    }

    function handlePointerDown(event: MouseEvent | TouchEvent) {
      const target = event.target as Node;
      if (triggerRef?.current && triggerRef.current.contains(target)) {
        return;
      }
      if (dropdownRef.current && !dropdownRef.current.contains(target)) {
        onClose();
      }
    }

    document.addEventListener('keydown', handleKeyDown);
    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('touchstart', handlePointerDown);

    return () => {
      document.removeEventListener('keydown', handleKeyDown);
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('touchstart', handlePointerDown);
    };
  }, [onClose, triggerRef]);

  const handleMarkAll = () => {
    setFailedAction(null);
    void markAllAsRead(request).catch(() => setFailedAction('read'));
  };

  const handleMarkItemRead = (id: string) => {
    setFailedAction(null);
    void markAsRead(request, id).catch(() => setFailedAction('read'));
  };

  const handleSelect = (notification: NotificationResponse) => {
    void onSelectNotification?.(notification).catch(() => setFailedAction('open'));
  };

  return (
    <div
      ref={dropdownRef}
      id="notification-dropdown"
      className="fixed inset-x-3 top-16 z-50 flex max-h-[calc(100dvh-5rem)] flex-col overflow-hidden rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-xl shadow-slate-900/12 sm:absolute sm:inset-x-auto sm:right-0 sm:top-full sm:mt-2 sm:w-96"
      role="region"
      aria-label={t('notification.list')}
    >
      {/* Header */}
      <div className="flex shrink-0 flex-wrap items-center justify-between gap-1 border-b border-[var(--df-border)] px-3 py-2">
        <div className="flex items-center gap-2">
          <h2 className="text-base font-bold text-[var(--df-ink)]">{t('notification.title')}</h2>
          {unreadCount > 0 && (
            <span className="tabular-nums text-xs font-semibold text-[var(--df-brand)]">
              {t('notification.new', { count: unreadCount > 99 ? '99+' : unreadCount })}
            </span>
          )}
        </div>
        <button
          type="button"
          aria-label={t('notification.close')}
          onClick={() => {
            onClose();
            triggerRef?.current?.focus();
          }}
          className="grid size-9 place-items-center sm:order-1 rounded-lg text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]"
        >
          <XIcon className="size-4" />
        </button>
        <button
          type="button"
          disabled={!hasUnread || isLoading}
          onClick={handleMarkAll}
          className="w-full rounded-lg py-2 text-left text-xs font-semibold text-[var(--df-brand)] sm:ml-auto sm:w-auto sm:px-1.5 transition hover:bg-[var(--df-tint)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] disabled:opacity-40 disabled:hover:bg-transparent"
        >
          {t('notification.markAll')}
        </button>
      </div>

      {/* Inbox Filter Tabs */}
      <div
        role="tablist"
        aria-label={t('notification.filter')}
        className="flex shrink-0 items-center gap-1 border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-2.5 py-1.5"
      >
        {([
          ['all', t('audit.sourceAll')],
          ['unread', t('notification.filterUnread')],
          ['mention', t('preferences.mention')],
          ['ci', 'CI / PR'],
        ] as const).map(([key, label]) => {
          const active = filter === key;
          return (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={active}
              data-testid={`inbox-filter-${key}`}
              onClick={() => setFilter(key)}
              className={`rounded-lg px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] ${
                active
                  ? 'bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xs ring-1 ring-inset ring-[var(--df-border)]'
                  : 'text-[var(--df-ink-secondary)] hover:text-[var(--df-ink)]'
              }`}
            >
              {label}
            </button>
          );
        })}
      </div>

      {failedAction && (
        <p className="shrink-0 bg-rose-50 px-3 py-2 text-xs text-rose-800 dark:bg-rose-950/60 dark:text-rose-200" role="alert">
          {t(failedAction === 'read' ? 'notification.readError' : 'notification.openError')}
        </p>
      )}

      {/* Content Area */}
      <div className="devflow-scroll flex max-h-[min(65dvh,400px)] min-h-0 flex-col overscroll-contain divide-y divide-[var(--df-border)] overflow-y-auto">
        {error !== null && (
          <div className="bg-rose-50/75 p-4 text-center text-xs text-rose-700 dark:bg-rose-950/50 dark:text-rose-200" role="alert">
            <p className="font-medium">{error || t('notification.loadError')}</p>
            <button
              type="button"
              onClick={() => void fetchNotifications(request, 0)}
              className="mt-2 inline-flex min-h-8 items-center rounded-lg bg-[var(--df-surface)] px-3 py-1 font-semibold text-[var(--destructive)] ring-1 ring-inset ring-[var(--df-border)] hover:bg-[var(--df-surface-subtle)]"
            >
              {t('common.reload')}
            </button>
          </div>
        )}

        {isLoading && notifications.length === 0 && (
          <div className="grid flex-1 place-items-center py-10 text-xs text-[var(--df-ink-muted)]" role="status">
            <div className="flex items-center gap-2">
              <svg className="size-4 animate-spin text-[var(--df-brand)] motion-reduce:animate-none" fill="none" viewBox="0 0 24 24" aria-hidden="true">
                <circle className="opacity-25" cx="12" cy="12" r="10" stroke="currentColor" strokeWidth="4" />
                <path className="opacity-75" fill="currentColor" d="M4 12a8 8 0 018-8V0C5.373 0 0 5.373 0 12h4zm2 5.291A7.962 7.962 0 014 12H0c0 3.042 1.135 5.824 3 7.938l3-2.647z" />
              </svg>
              <span>{t('notification.loading')}</span>
            </div>
          </div>
        )}

        {!isLoading && error === null && notifications.length === 0 && (
          <div className="grid flex-1 place-items-center px-4 py-10 text-center">
            <div className="mb-2.5 grid size-10 place-items-center rounded-xl bg-[var(--df-surface-subtle)] text-[var(--df-ink-muted)]">
              <svg className="size-5" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={1.6} aria-hidden="true">
                <path strokeLinecap="round" strokeLinejoin="round" d="M15 17h5l-1.405-1.405A2.032 2.032 0 0118 14.158V11a6.002 6.002 0 00-4-5.659V5a2 2 0 10-4 0v.341C7.67 6.165 6 8.388 6 11v3.159c0 .538-.214 1.055-.595 1.436L4 17h5m6 0v1a3 3 0 11-6 0v-1m6 0H9" />
              </svg>
            </div>
            <p className="text-xs font-semibold text-[var(--df-ink)]">{t('notification.empty')}</p>
            <p className="mt-1 text-[11px] leading-4 text-[var(--df-ink-muted)]">{t('notification.emptyHint')}</p>
          </div>
        )}

        {!isLoading && error === null && notifications.length > 0 && visibleNotifications.length === 0 && (
          <div className="grid flex-1 place-items-center px-4 py-8 text-center">
            <p className="text-xs font-semibold text-[var(--df-ink)]">{t('notification.emptyFilter')}</p>
            <button
              type="button"
              onClick={() => setFilter('all')}
              className="mt-2 inline-flex min-h-8 items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1 text-xs font-semibold text-[var(--df-brand)] hover:bg-[var(--df-surface-subtle)]"
            >
              {t('notification.showAll')}
            </button>
          </div>
        )}

        {visibleNotifications.map((item) => (
          <NotificationItem
            key={item.id}
            notification={item}
            onMarkRead={handleMarkItemRead}
            onSelect={handleSelect}
          />
        ))}

        {hasMore && (
          <div className="bg-[var(--df-surface-subtle)] p-2 text-center">
            <button
              type="button"
              disabled={isLoadingMore}
              onClick={() => void loadMore(request)}
              className="min-h-9 w-full rounded-xl py-1.5 text-xs font-semibold text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface)] hover:text-[var(--df-brand)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] disabled:opacity-50"
            >
              {isLoadingMore ? t('notification.loadingMore') : t('notification.loadMore')}
            </button>
          </div>
        )}
      </div>
    </div>
  );
}
