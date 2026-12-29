import { useMemo } from 'react';
import clsx from 'clsx';
import { MAX_TASK_ASSIGNEES, normalizeAssigneeIds } from '../../board/boardValidation';
import type { WorkspaceMember } from '../../types/board';
import { XIcon } from '../common/Icons';
import { Avatar } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

export interface TaskAssigneeMultiPickerProps {
  id?: string;
  label?: string;
  selectedIds: readonly string[];
  members: readonly WorkspaceMember[];
  disabled?: boolean;
  onChange(nextIds: string[]): void;
}

export function TaskAssigneeMultiPicker({
  id = 'task-assignee-multi-picker',
  label: labelProp,
  selectedIds,
  members,
  disabled = false,
  onChange,
}: TaskAssigneeMultiPickerProps) {
  const { t } = useI18n();
  const label = labelProp ?? t('boardList.assignee');
  const normalizedSelected = useMemo(() => normalizeAssigneeIds(selectedIds), [selectedIds]);
  const selectedSet = useMemo(() => new Set(normalizedSelected), [normalizedSelected]);
  const membersById = useMemo(() => new Map(members.map((m) => [m.userId, m])), [members]);
  const atLimit = normalizedSelected.length >= MAX_TASK_ASSIGNEES;

  const toggleMember = (userId: string) => {
    if (disabled) return;
    if (selectedSet.has(userId)) {
      onChange(normalizedSelected.filter((candidate) => candidate !== userId));
      return;
    }
    if (normalizedSelected.length >= MAX_TASK_ASSIGNEES) {
      return;
    }
    onChange([...normalizedSelected, userId]);
  };

  const clearAll = () => {
    if (disabled || normalizedSelected.length === 0) return;
    onChange([]);
  };

  const unknownSelectedIds = normalizedSelected.filter((userId) => !membersById.has(userId));

  return (
    <div id={id} data-testid="task-assignee-multi-picker" className="space-y-2">
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-semibold text-slate-700">{label}</span>
        <div className="flex items-center gap-2">
          <span
            data-testid="assignee-count-indicator"
            className={clsx(
              'tabular-nums rounded-full px-2 py-0.5 text-[11px] font-bold',
              atLimit
                ? 'bg-amber-100 text-amber-800 ring-1 ring-inset ring-amber-300'
                : 'bg-slate-100 text-slate-600',
            )}
          >
            {normalizedSelected.length}/{MAX_TASK_ASSIGNEES}
          </span>
          {normalizedSelected.length > 0 && (
            <button
              type="button"
              disabled={disabled}
              onClick={clearAll}
              data-testid="assignee-clear-all"
              className="text-xs font-semibold text-slate-600 transition hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {t('taskAssigneeMulti.deselectAll')}
            </button>
          )}
        </div>
      </div>

      {normalizedSelected.length > 0 ? (
        <ul
          role="list"
          aria-label={t('taskAssigneeMulti.selectedAssignees')}
          className="flex flex-wrap gap-1.5"
        >
          {normalizedSelected.map((userId) => {
            const member = membersById.get(userId);
            const displayName = member?.fullName || t('boardList.member', { value: userId.slice(0, 8) });
            return (
              <li
                key={userId}
                className="inline-flex max-w-full items-center gap-1.5 rounded-full border border-indigo-200 bg-indigo-50/80 py-0.5 pl-1 pr-2 text-xs font-medium text-indigo-950"
              >
                <Avatar
                  seed={userId}
                  name={displayName}
                  avatarUrl={member?.avatarUrl}
                  size="xs"
                />
                <span className="max-w-36 truncate">{displayName}</span>
                <button
                  type="button"
                  disabled={disabled}
                  onClick={() => toggleMember(userId)}
                  aria-label={t('taskAssigneeMulti.remove', { displayName })}
                  className="grid size-4 shrink-0 place-items-center rounded-full text-indigo-600 transition hover:bg-indigo-200/70 hover:text-indigo-950 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
                >
                  <XIcon className="size-3" />
                </button>
              </li>
            );
          })}
        </ul>
      ) : (
        <p className="text-xs text-slate-500">{t('assignee.unassigned')}</p>
      )}

      <div
        role="group"
        aria-label={t('taskAssigneeMulti.select', { value: label.toLowerCase() })}
        className="max-h-40 space-y-1 overflow-y-auto rounded-xl border border-slate-200/90 bg-white p-1.5"
      >
        {unknownSelectedIds.map((userId) => (
          <label
            key={userId}
            className="flex cursor-pointer items-center gap-2 rounded-lg px-2 py-1.5 text-xs text-slate-800 hover:bg-slate-50"
          >
            <input
              type="checkbox"
              checked
              disabled={disabled}
              onChange={() => toggleMember(userId)}
              className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500"
            />
            <span className="truncate">{t('taskAssigneeMulti.memberCurrentlyAssigned', { value: userId.slice(0, 8) })}</span>
          </label>
        ))}

        {members.length === 0 && unknownSelectedIds.length === 0 && (
          <p className="px-2 py-1.5 text-xs text-slate-500">{t('taskAssigneeMulti.noMembersYet')}</p>
        )}

        {members.map((member) => {
          const checked = selectedSet.has(member.userId);
          const itemDisabled = disabled || (!checked && atLimit);
          const displayName = member.fullName || t('boardList.member', { value: member.userId.slice(0, 8) });
          return (
            <label
              key={member.userId}
              className={clsx(
                'flex items-center gap-2 rounded-lg px-2 py-1.5 text-xs transition',
                itemDisabled ? 'cursor-not-allowed opacity-55' : 'cursor-pointer hover:bg-slate-50',
                checked ? 'bg-indigo-50/50 font-semibold text-indigo-950' : 'text-slate-800',
              )}
            >
              <input
                type="checkbox"
                checked={checked}
                disabled={itemDisabled}
                onChange={() => toggleMember(member.userId)}
                className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500 disabled:cursor-not-allowed"
              />
              <Avatar
                seed={member.userId}
                name={displayName}
                avatarUrl={member.avatarUrl}
                size="xs"
              />
              <span className="truncate">{displayName}</span>
            </label>
          );
        })}
      </div>

      {atLimit && (
        <p className="text-[11px] font-medium text-amber-800" role="status">
          {t('taskAssigneeMulti.theMaximumOfAssigneesHas', { maxTaskAssignees: MAX_TASK_ASSIGNEES })}
        </p>
      )}
    </div>
  );
}
