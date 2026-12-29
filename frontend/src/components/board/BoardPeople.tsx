import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { WorkspaceMember } from '../../types/board';
import { Avatar } from '../common/UiPrimitives';

const SHOWN = 5;

/** The people with tasks on this board; a click shows only the tasks of one of them. Everybody is in the filters. */
export function BoardPeople({ userIds, activeUserIds, membersById, currentUserId, selected, onSelect }: {
  userIds: readonly string[];
  activeUserIds: readonly string[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  currentUserId?: string;
  selected: string;
  onSelect(userId: string): void;
}) {
  const { t } = useI18n();
  if (userIds.length === 0) return null;
  // Whoever is chosen stays visible, so that the filter can be taken back here.
  const shown = userIds.slice(0, SHOWN);
  if (userIds.includes(selected) && !shown.includes(selected)) shown[SHOWN - 1] = selected;

  return (
    <div role="group" aria-label={t('boardPeople.label')} className="flex items-center gap-2">
      {shown.map((id) => {
        const name = membersById.get(id)?.fullName;
        const label = id === currentUserId && name ? t('assignee.meSuffix', { name }) : name ?? t('boardList.member', { value: id.slice(0, 8) });
        const online = activeUserIds.includes(id);
        const text = online ? t('boardPeople.online', { name: label }) : label;
        return (
          <button
            key={id}
            type="button"
            title={text}
            aria-label={text}
            aria-pressed={selected === id}
            onClick={() => onSelect(selected === id ? '' : id)}
            className={clsx('relative rounded-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--df-brand)]', selected === id && 'ring-2 ring-[var(--df-brand)]')}
          >
            <Avatar seed={id} name={name ?? id} avatarUrl={membersById.get(id)?.avatarUrl} size="people" brand />
            {online && <span aria-hidden="true" className="absolute bottom-0 right-0 size-3 rounded-full border-2 border-[var(--df-canvas)] bg-emerald-600" />}
          </button>
        );
      })}
      {userIds.length > SHOWN && <span className="tabular-nums text-xs text-[var(--df-ink-muted)]">+{userIds.length - SHOWN}</span>}
    </div>
  );
}
