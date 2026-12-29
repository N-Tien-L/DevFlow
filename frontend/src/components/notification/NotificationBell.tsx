import { useEffect, useRef } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import { useAuth } from '../../auth/AuthProvider';
import { useNotificationStore } from '../../stores/notificationStore';
import { NotificationDropdown } from './NotificationDropdown';
import { useOpenNotification } from './useOpenNotification';

export function NotificationBell() {
  const { t } = useI18n();
  const { request } = useAuth();
  const buttonRef = useRef<HTMLButtonElement>(null);
  const {
    unreadCount,
    isDropdownOpen,
    toggleDropdown,
    closeDropdown,
  } = useNotificationStore();

  const { open, cancel } = useOpenNotification(closeDropdown);

  // Closing the list, choosing another item or leaving the app cancels a task that is still being looked up.
  useEffect(() => cancel, [isDropdownOpen, cancel]);

  const badgeText = unreadCount > 99 ? '99+' : String(unreadCount);

  return (
    <div className="df-bell relative inline-block text-left">
      <button
        ref={buttonRef}
        type="button"
        id="notification-bell-button"
        onClick={toggleDropdown}
        aria-expanded={isDropdownOpen}
        aria-controls={isDropdownOpen ? "notification-dropdown" : undefined}
        aria-label={
          unreadCount > 0
            ? t('notification.bellUnread', { count: unreadCount })
            : t('notification.title')
        }
        className="df-icon-button relative"
      >
        <svg
          className="size-5"
          fill="none"
          viewBox="0 0 24 24"
          stroke="currentColor"
          strokeWidth={1.85}
          aria-hidden="true"
        >
          <path
            strokeLinecap="round"
            strokeLinejoin="round"
            d="M14.857 17.082a23.848 23.848 0 005.454-1.31A8.967 8.967 0 0118 9.75v-.7V9A6 6 0 006 9v.75a8.967 8.967 0 01-2.312 6.022c1.733.64 3.56 1.085 5.455 1.31m5.714 0a24.255 24.255 0 01-5.714 0m5.714 0a3 3 0 11-5.714 0"
          />
        </svg>

        {unreadCount > 0 && (
          <span
            className="tabular-nums absolute right-0.5 top-0.5 flex h-4 min-w-4 items-center justify-center rounded-full bg-[var(--df-brand)] px-1 text-[10px] font-bold text-[var(--df-on-brand)] ring-2 ring-[var(--df-surface)]"
            aria-hidden="true"
          >
            {badgeText}
          </span>
        )}
      </button>

      {/* Screen reader live notification announcement */}
      <span className="sr-only" role="status" aria-live="polite">
        {unreadCount > 0 ? t('notification.live', { count: unreadCount }) : ''}
      </span>

      {isDropdownOpen && (
        <NotificationDropdown
          request={request}
          triggerRef={buttonRef}
          onClose={closeDropdown}
          onSelectNotification={open}
        />
      )}
    </div>
  );
}
