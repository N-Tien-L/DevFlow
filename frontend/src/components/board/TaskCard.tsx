import { useRef, useState } from 'react';
import { useSortable } from '@dnd-kit/react/sortable';
import clsx from 'clsx';
import type { BoardColumn, TaskListItem, WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import {
  ArrowRightLeftIcon,
  CalendarIcon,
  CheckSquareIcon,
  GripVerticalIcon,
  PaperclipIcon,
  XIcon,
} from '../common/Icons';
import { BlockedBadge, IssueTypeBadge, PriorityBadge, StoryPointsBadge } from '../common/UiPrimitives';
import { resolveTaskAssigneeIds } from '../../board/boardValidation';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { TaskGitBadges } from './TaskGitBadges';
import { useI18n } from '../../i18n/I18nProvider';

export interface TaskCardProps {
  task: TaskListItem;
  column: BoardColumn;
  columns: BoardColumn[];
  member?: WorkspaceMember;
  membersById?: ReadonlyMap<string, WorkspaceMember>;
  currentUserId?: string;
  gitSummary?: TaskGitSummary;
  isAssignedToMe: boolean;
  index: number;
  disabled: boolean;
  onMoveTask(taskId: string, destinationColumnId: string): void;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
}

export function TaskCard({
  task,
  column,
  columns,
  member,
  membersById,
  currentUserId,
  gitSummary,
  isAssignedToMe,
  index,
  disabled,
  onMoveTask,
  onOpenTask,
}: TaskCardProps) {
  const { t } = useI18n();
  const [showMoveMenu, setShowMoveMenu] = useState(false);
  const moveButtonRef = useRef<HTMLButtonElement>(null);

  const { ref, handleRef, isDragging, isDropTarget } = useSortable({
    id: `task:${task.id}`,
    index,
    type: 'task',
    accept: 'task',
    group: 'board-tasks',
    disabled,
    data: { kind: 'task', taskId: task.id, columnId: column.id },
  });

  const dueDate = task.dueDate ? new Date(task.dueDate) : null;
  const isDone = task.statusCategory === 'DONE' || column.statusCategory === 'DONE';
  const now = Date.now();
  const overdue = Boolean(dueDate && !isDone && dueDate.getTime() < now);
  const dueSoon = Boolean(dueDate && !isDone && !overdue && dueDate.getTime() - now <= 48 * 3600_000);
  const checklistTotal = task.checklistTotal ?? 0;
  const checklistCompleted = Math.min(task.checklistCompleted ?? 0, checklistTotal);
  const checklistDone = checklistTotal > 0 && checklistCompleted === checklistTotal;

  const movableTargets = columns.filter((item) => item.id !== column.id && item.complete);
  const canQuickMove = !disabled && movableTargets.length > 0;
  const assigneeIds = resolveTaskAssigneeIds(task);

  const closeMoveMenu = (restoreFocus = false) => {
    setShowMoveMenu(false);
    if (restoreFocus) {
      requestAnimationFrame(() => moveButtonRef.current?.focus());
    }
  };

  return (
    <article
      id={`task-drop-${task.id}`}
      ref={ref}
      className={clsx(
        'min-w-0 rounded-xl border bg-white p-3 shadow-2xs transition hover:border-indigo-300',
        isDragging ? 'opacity-35 shadow-lg' : '',
        isDropTarget ? 'border-indigo-500 ring-2 ring-indigo-500/20' : 'border-slate-200/90',
      )}
    >
      <div className="flex items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-1.5">
          <span className="font-mono-code text-[11px] font-bold text-slate-600">
            {task.taskKey}
          </span>
          <PriorityBadge priority={task.priority} />
        </div>
        <div className="flex shrink-0 items-center gap-0.5">
          <button
            ref={moveButtonRef}
            type="button"
            disabled={!canQuickMove}
            aria-expanded={showMoveMenu}
            aria-controls={showMoveMenu ? `move-controls-${task.id}` : undefined}
            onMouseDown={(event) => { if (showMoveMenu) event.preventDefault(); }}
            onClick={() => showMoveMenu ? closeMoveMenu(true) : setShowMoveMenu(true)}
            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-40"
            aria-label={t('taskCard.moveToAnotherColumn', { taskKey: task.taskKey })}
            title={t('taskCard.moveColumn')}
          >
            <ArrowRightLeftIcon className="size-4" />
          </button>
          <button
            ref={handleRef}
            type="button"
            disabled={disabled}
            className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-40"
            aria-label={t('taskCard.dragToMove', { title: task.title })}
            title={disabled ? t('taskCard.clearFiltersAndLoadWhole') : t('taskCard.dragToMove2')}
          >
            <GripVerticalIcon className="size-4" />
          </button>
        </div>
      </div>

      <h3 className="mt-0.5 min-w-0 wrap-anywhere text-sm font-bold leading-5 text-slate-950">
        <button
          type="button"
          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
          className="w-full rounded text-left transition hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-1"
          aria-label={t('taskCard.openDetailsOf', { taskKey: task.taskKey, title: task.title })}
        >
          {task.title}
        </button>
      </h3>

      <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1">
        <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />
        <StoryPointsBadge storyPoints={task.storyPoints} />
        {(task.blocked || (task.blockedByCount ?? 0) > 0) && (
          <BlockedBadge blockedByCount={task.blockedByCount} />
        )}
        {task.labels && task.labels.length > 0 && (
          <ul className="contents" role="list" aria-label={t('boardTaskPreview.taskLabels')}>
            {task.labels.map((label) => (
              <li
                key={label.id}
                className="inline-flex max-w-[150px] items-center gap-1 rounded-full border border-slate-200/90 bg-white px-1.5 py-0.5 text-[10px] font-semibold text-slate-700"
                title={label.name}
              >
                <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                <span className="truncate">{label.name}</span>
              </li>
            ))}
          </ul>
        )}
      </div>

      <div className="mt-2 flex flex-wrap items-center justify-between gap-1.5">
        <AssigneeAvatarStack
          assigneeIds={assigneeIds}
          membersById={membersById}
          fallbackMember={member}
          currentUserId={currentUserId}
          isAssignedToMe={isAssignedToMe}
        />

        <div className="flex flex-wrap items-center gap-1.5">
          {checklistTotal > 0 && (
            <span
              data-testid="task-checklist-badge"
              className={clsx(
                'tabular-nums inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-semibold',
                checklistDone
                  ? 'bg-emerald-50 text-emerald-700 ring-1 ring-inset ring-emerald-200/90'
                  : 'bg-slate-50 text-slate-600 ring-1 ring-inset ring-slate-200/70',
              )}
              aria-label={t('taskCard.checklistItemsDone', { checklistCompleted, checklistTotal })}
              title={t('taskCard.checklistItemsDone', { checklistCompleted, checklistTotal })}
            >
              <CheckSquareIcon className="size-3" />
              <span>{checklistCompleted}/{checklistTotal}</span>
            </span>
          )}

          {(task.attachmentCount ?? 0) > 0 && (
            <span
              data-testid="task-attachment-count"
              className="tabular-nums inline-flex items-center gap-1 rounded-md bg-slate-50 px-1.5 py-0.5 text-[11px] font-semibold text-slate-600 ring-1 ring-inset ring-slate-200/70"
              title={t('taskCard.attachments', { attachmentCount: task.attachmentCount })}
              aria-label={t('taskCard.attachments', { attachmentCount: task.attachmentCount })}
            >
              <PaperclipIcon className="size-3 text-slate-500" />
              <span>{task.attachmentCount}</span>
            </span>
          )}
          {dueDate && (
            <span
              className={clsx(
                'tabular-nums inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-semibold',
                overdue
                  ? 'bg-rose-50 text-rose-700 ring-1 ring-inset ring-rose-200/90'
                  : dueSoon
                    ? 'bg-amber-50 text-amber-800 ring-1 ring-inset ring-amber-200/90'
                    : isDone
                      ? 'bg-emerald-50/70 text-emerald-700'
                      : 'bg-slate-50 text-slate-600 ring-1 ring-inset ring-slate-200/70',
              )}
              title={overdue ? t('taskCard.pastDue') : t('taskCard.dueDate', { value: new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(dueDate) })}
            >
              <CalendarIcon className="size-3" />
              <span>
                {new Intl.DateTimeFormat(t('board.numberLocale'), { day: '2-digit', month: 'short' }).format(dueDate)}
              </span>
              {overdue && <span className="font-bold">{t('taskCard.late')}</span>}
            </span>
          )}
        </div>
      </div>

      <TaskGitBadges summary={gitSummary} />

      {showMoveMenu && (
        <div
          id={`move-controls-${task.id}`}
          className="mt-2 flex items-center gap-1.5 border-t border-slate-200 pt-2"
          onBlur={(event) => {
            if (!event.currentTarget.contains(event.relatedTarget)) closeMoveMenu();
          }}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              closeMoveMenu(true);
            }
          }}
        >
          <label className="sr-only" htmlFor={`move-task-${task.id}`}>
            {t('taskCard.moveToColumn', { taskKey: task.taskKey })}
          </label>
          <select
            id={`move-task-${task.id}`}
            autoFocus
            className="min-h-9 min-w-0 flex-1 rounded-lg border border-indigo-300 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
            value=""
            onChange={(event) => {
              if (event.target.value) onMoveTask(task.id, event.target.value);
              closeMoveMenu(true);
            }}
          >
            <option value="" disabled>{t('taskCard.selectDestinationColumn')}</option>
            {movableTargets.map((item) => (
              <option key={item.id} value={item.id}>
                {item.name}
              </option>
            ))}
          </select>
          <button
            type="button"
            onClick={() => closeMoveMenu(true)}
            aria-label={t('taskCard.cancelMoving')}
            className="grid size-9 shrink-0 place-items-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-800 focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <XIcon className="size-3.5" />
          </button>
        </div>
      )}
    </article>
  );
}
