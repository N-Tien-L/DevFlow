import React from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import type { NotificationResponse } from '../../types/notification';
import { formatRelativeTime } from '../../utils/formatRelativeTime';
import { DigestTaskList } from './DigestTaskList';
import { digestTasks, notificationText } from './notificationText';

interface NotificationItemProps {
  notification: NotificationResponse;
  onMarkRead: (id: string) => void;
  onSelect?: (notification: NotificationResponse) => void;
}

export function getNotificationIcon(type: string) {
  switch (type) {
    case 'ci.task_failed':
    case 'ci.failure_summarized':
      return {
        bg: 'bg-rose-100/90 text-rose-600 ring-rose-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M12 9v2m0 4h.01m-6.938 4h13.856c1.54 0 2.502-1.667 1.732-3L13.732 4c-.77-1.333-2.694-1.333-3.464 0L3.34 16c-.77 1.333.192 3 1.732 3z" />
          </svg>
        ),
      };
    case 'risk.deadline_flagged':
    case 'risk.deadline_digest':
      return {
        bg: 'bg-amber-100/90 text-amber-700 ring-amber-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M12 8v4l3 3m6-3a9 9 0 11-18 0 9 9 0 0118 0z" />
          </svg>
        ),
      };
    case 'task.created':
    case 'task.assigned':
    case 'TASK_ASSIGNED': // the split stack's name for a new assignment
      return {
        bg: 'bg-sky-100/90 text-sky-700 ring-sky-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M9 5H7a2 2 0 00-2 2v12a2 2 0 002 2h10a2 2 0 002-2V7a2 2 0 00-2-2h-2M9 5a2 2 0 002 2h2a2 2 0 002-2M9 5a2 2 0 012-2h2a2 2 0 012 2m-6 9l2 2 4-4" />
          </svg>
        ),
      };
    case 'task.status_changed':
      return {
        bg: 'bg-violet-100/90 text-violet-700 ring-violet-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M4 4v5h.582m15.356 2A8.001 8.001 0 004.582 9m0 0H9m11 11v-5h-.581m0 0a8.003 8.003 0 01-15.357-2m15.357 2H15" />
          </svg>
        ),
      };
    case 'task.comment_mentioned':
      return {
        bg: 'bg-indigo-100/90 text-indigo-700 ring-indigo-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M16 12a4 4 0 10-8 0 4 4 0 008 0zm0 0v1.5a2.5 2.5 0 005 0V12a9 9 0 10-9 9" />
          </svg>
        ),
      };
    case 'task.commented':
      return {
        bg: 'bg-teal-100/90 text-teal-700 ring-teal-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M8 10h8m-8 4h5m-9 5V5a2 2 0 012-2h8a2 2 0 012 2v14l-4-3H6a2 2 0 01-2-2z" />
          </svg>
        ),
      };
    case 'git.pr_opened':
    case 'git.pr_merged':
      return {
        bg: 'bg-emerald-100/90 text-emerald-700 ring-emerald-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M7 16V4m0 0a3 3 0 10-3 3 3 3 0 003-3zm10 8v-4m0 0a3 3 0 10-3-3 3 3 0 003 3zm0 0a5 5 0 01-5 5H7" />
          </svg>
        ),
      };
    default:
      return {
        bg: 'bg-slate-100 text-slate-600 ring-slate-200/80',
        icon: (
          <svg className="size-4" fill="none" viewBox="0 0 24 24" stroke="currentColor" strokeWidth={2} aria-hidden="true">
            <path strokeLinecap="round" strokeLinejoin="round" d="M15 17h5l-1.405-1.405A2.032 2.032 0 0118 14.158V11a6.002 6.002 0 00-4-5.659V5a2 2 0 10-4 0v.341C7.67 6.165 6 8.388 6 11v3.159c0 .538-.214 1.055-.595 1.436L4 17h5m6 0v1a3 3 0 11-6 0v-1m6 0H9" />
          </svg>
        ),
      };
  }
}

export function NotificationItem({
  notification,
  onMarkRead,
  onSelect,
}: NotificationItemProps) {
  const { locale, t } = useI18n();
  const { title, content } = notificationText(notification, t);
  const { bg, icon } = getNotificationIcon(notification.type);
  const relativeTime = formatRelativeTime(notification.createdAt, undefined, locale);

  const handleClick = () => {
    if (!notification.isRead) {
      onMarkRead(notification.id);
    }
    if (onSelect) {
      onSelect(notification);
    }
  };

  const handleKeyDown = (e: React.KeyboardEvent) => {
    if (e.key === 'Enter' || e.key === ' ') {
      e.preventDefault();
      handleClick();
    }
  };

  const row = (
    <div
      role="button"
      tabIndex={0}
      onClick={handleClick}
      onKeyDown={handleKeyDown}
      className={`relative flex shrink-0 cursor-pointer items-start gap-2.5 px-3 py-3 text-left transition focus-visible:-outline-offset-2 ${
        notification.isRead
          ? 'bg-[var(--df-surface)] text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]'
          : 'bg-[var(--df-tint)] text-[var(--df-ink)] hover:opacity-95'
      }`}
      aria-label={t(notification.isRead ? 'notification.item.read' : 'notification.item.unread', { title })}
    >
      <div className={`mt-0.5 grid size-8 shrink-0 place-items-center rounded-xl ring-1 ring-inset ${bg}`}>
        {icon}
      </div>

      <div className="min-w-0 flex-1">
        <div className="flex flex-wrap items-baseline justify-between gap-x-2">
          <p className="text-[13px] font-bold leading-5 text-[var(--df-ink)] [overflow-wrap:anywhere]">
            {title}
          </p>
          <span className="tabular-nums shrink-0 text-[11px] text-[var(--df-ink-muted)]">
            {relativeTime}
          </span>
        </div>
        <p className="mt-1 text-xs leading-5 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">
          {content}
        </p>
      </div>

      {!notification.isRead && (
        <span
          className="mt-2 size-1.5 shrink-0 rounded-full bg-[var(--df-brand)]"
          aria-hidden="true"
        />
      )}
    </div>
  );
  if (digestTasks(notification).length === 0) return row;
  // The tasks are buttons of their own, so they stand next to the row and not inside it.
  return (
    <div className="shrink-0">
      {row}
      <DigestTaskList
        notification={notification}
        className="bg-[var(--df-surface)] py-1 pr-2 pl-11"
        onOpen={(task) => {
          if (!notification.isRead) onMarkRead(notification.id);
          onSelect?.(task);
        }}
      />
    </div>
  );
}
