import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { WorkspaceMember } from '../../types/board';
import { UserIcon } from '../common/Icons';
import { Avatar } from '../common/UiPrimitives';

const MAX_VISIBLE_AVATARS = 3;

export interface AssigneeAvatarStackProps {
  assigneeIds: readonly string[];
  membersById?: ReadonlyMap<string, WorkspaceMember>;
  fallbackMember?: WorkspaceMember;
  currentUserId?: string;
  isAssignedToMe?: boolean;
  compact?: boolean;
  /** The larger, quiet avatars of the board card. */
  brand?: boolean;
  hideEmpty?: boolean;
  className?: string;
}

export function AssigneeAvatarStack({
  assigneeIds,
  membersById,
  fallbackMember,
  currentUserId,
  isAssignedToMe,
  compact = false,
  brand = false,
  hideEmpty = false,
  className,
}: AssigneeAvatarStackProps) {
  const { t } = useI18n();

  if (assigneeIds.length === 0) {
    if (hideEmpty) return null;
    const unassignedLabel = t('assignee.unassigned');
    return (
      <span
        data-testid="assignee-empty"
        className={clsx('inline-flex items-center gap-1 text-[11px] font-medium text-[var(--df-ink-muted)]', className)}
        title={unassignedLabel}
      >
        <UserIcon className="size-3.5 shrink-0 text-[var(--df-ink-muted)]" />
        <span className={compact ? 'sr-only' : undefined}>{unassignedLabel}</span>
      </span>
    );
  }

  const resolveMember = (userId: string): WorkspaceMember | undefined => {
    const fromMap = membersById?.get(userId);
    if (fromMap) return fromMap;
    if (fallbackMember && fallbackMember.userId === userId) return fallbackMember;
    return undefined;
  };

  const resolveName = (userId: string): string => {
    const member = resolveMember(userId);
    const isMe = Boolean(
      (currentUserId && currentUserId === userId)
      || (assigneeIds.length === 1 && isAssignedToMe),
    );
    if (member?.fullName) {
      return isMe ? t('assignee.meSuffix', { name: member.fullName }) : member.fullName;
    }
    return isMe ? t('assignee.me') : `#${userId.slice(0, 8)}`;
  };

  if (assigneeIds.length === 1) {
    const userId = assigneeIds[0];
    const member = resolveMember(userId);
    const display = resolveName(userId);
    return (
      <span
        data-testid="assignee-avatar-stack"
        className={clsx(
          'inline-flex items-center gap-1.5 text-[11px] font-semibold text-[var(--df-ink-secondary)]',
          !compact && 'max-w-36',
          className,
        )}
        title={member?.fullName || display}
        aria-label={compact ? t('assignee.ariaLabel', { names: display }) : undefined}
      >
        <Avatar
          seed={userId}
          name={member?.fullName || userId}
          avatarUrl={member?.avatarUrl}
          size={brand ? 'card' : 'xs'}
          brand={brand}
        />
        <span className={compact ? 'sr-only' : 'truncate'}>{display}</span>
      </span>
    );
  }

  const visibleIds = assigneeIds.slice(0, MAX_VISIBLE_AVATARS);
  const overflowCount = Math.max(0, assigneeIds.length - MAX_VISIBLE_AVATARS);
  const allNames = assigneeIds.map((userId) => resolveName(userId)).join(', ');

  return (
    <span
      data-testid="assignee-avatar-stack"
      className={clsx('inline-flex items-center gap-1.5 text-[11px] font-semibold text-[var(--df-ink-secondary)]', className)}
      title={allNames}
      aria-label={t('assignee.ariaLabel', { names: allNames })}
    >
      <span className="inline-flex items-center -space-x-1.5">
        {visibleIds.map((userId) => {
          const member = resolveMember(userId);
          return (
            <span key={userId} className="inline-flex rounded-full ring-2 ring-[var(--df-surface)]">
              <Avatar
                seed={userId}
                name={member?.fullName || userId}
                avatarUrl={member?.avatarUrl}
                size={brand ? 'card' : 'xs'}
                brand={brand}
              />
            </span>
          );
        })}
        {overflowCount > 0 && (
          <span
            data-testid="assignee-avatar-overflow"
            className="inline-flex size-5 items-center justify-center rounded-full bg-[var(--df-surface-subtle)] text-[10px] font-bold text-[var(--df-ink-secondary)] ring-2 ring-[var(--df-surface)]"
          >
            +{overflowCount}
          </span>
        )}
      </span>
    </span>
  );
}
