import clsx from 'clsx';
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
  className?: string;
}

export function AssigneeAvatarStack({
  assigneeIds,
  membersById,
  fallbackMember,
  currentUserId,
  isAssignedToMe,
  className,
}: AssigneeAvatarStackProps) {
  if (assigneeIds.length === 0) {
    return (
      <span
        data-testid="assignee-empty"
        className={clsx('inline-flex items-center gap-1 text-[11px] font-medium text-slate-500', className)}
      >
        <UserIcon className="size-3 text-slate-400" />
        <span>Chưa giao</span>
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
      return isMe ? `${member.fullName} (Tôi)` : member.fullName;
    }
    return isMe ? 'Tôi' : `#${userId.slice(0, 8)}`;
  };

  if (assigneeIds.length === 1) {
    const userId = assigneeIds[0];
    const member = resolveMember(userId);
    const display = resolveName(userId);
    return (
      <span
        data-testid="assignee-avatar-stack"
        className={clsx('inline-flex max-w-36 items-center gap-1.5 text-[11px] font-semibold text-slate-700', className)}
        title={member?.fullName || userId}
      >
        <Avatar
          seed={userId}
          name={member?.fullName || userId}
          avatarUrl={member?.avatarUrl}
          size="xs"
        />
        <span className="truncate">{display}</span>
      </span>
    );
  }

  const visibleIds = assigneeIds.slice(0, MAX_VISIBLE_AVATARS);
  const overflowCount = Math.max(0, assigneeIds.length - MAX_VISIBLE_AVATARS);
  const allNames = assigneeIds.map((userId) => resolveName(userId)).join(', ');

  return (
    <span
      data-testid="assignee-avatar-stack"
      className={clsx('inline-flex items-center gap-1.5 text-[11px] font-semibold text-slate-700', className)}
      title={allNames}
      aria-label={`Người phụ trách: ${allNames}`}
    >
      <span className="inline-flex items-center -space-x-1.5">
        {visibleIds.map((userId) => {
          const member = resolveMember(userId);
          return (
            <span key={userId} className="inline-flex rounded-full ring-2 ring-white">
              <Avatar
                seed={userId}
                name={member?.fullName || userId}
                avatarUrl={member?.avatarUrl}
                size="xs"
              />
            </span>
          );
        })}
        {overflowCount > 0 && (
          <span
            data-testid="assignee-avatar-overflow"
            className="inline-flex size-5 items-center justify-center rounded-full bg-slate-200 text-[10px] font-bold text-slate-700 ring-2 ring-white"
          >
            +{overflowCount}
          </span>
        )}
      </span>
    </span>
  );
}
