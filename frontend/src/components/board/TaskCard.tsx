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
  const titleRef = useRef<HTMLButtonElement>(null);
  const pressedOnCard = useRef(false);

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

  // A press that starts on the drag handle can end as a click on the card, so both ends must be the card itself.
  const isCardSurface = (target: EventTarget) =>
    target instanceof Element && !target.closest('button, a, select, label, input');

  return (
    <article
      id={`task-drop-${task.id}`}
      ref={ref}
      onPointerDown={(event) => { pressedOnCard.current = isCardSurface(event.target); }}
      onClick={(event) => {
        const pressed = pressedOnCard.current;
        pressedOnCard.current = false;
        if (!pressed || event.defaultPrevented || !isCardSurface(event.target)) return;
        if (window.getSelection()?.toString()) return;
        onOpenTask(task.id, titleRef.current);
      }}
      className={clsx(
        'relative min-w-0 cursor-pointer rounded-[10px] border bg-[var(--df-surface)] p-3 shadow-2xs transition-colors hover:border-[var(--df-brand)]',
        isDragging && 'opacity-35 shadow-lg',
        isDropTarget ? 'border-indigo-500 ring-2 ring-indigo-500/20' : 'border-[var(--df-border)]',
      )}
    >
      <div className="flex items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-1.5">
          <span className="font-mono-code text-[11px] font-bold text-[var(--df-ink-muted)]">
            {task.taskKey}
          </span>
          <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />
          <PriorityBadge priority={task.priority} />
        </div>
          <button
            ref={handleRef}
            type="button"
            disabled={disabled}
            className="-mr-1.5 -mt-1 grid size-8 shrink-0 cursor-grab touch-none place-items-center rounded-lg text-[var(--df-ink-muted)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-brand)] focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-default disabled:opacity-40"
            aria-label={t('taskCard.dragToMove', { title: task.title })}
            title={disabled ? t('taskCard.clearFiltersAndLoadWhole') : t('taskCard.dragToMove2')}
          >
            <GripVerticalIcon className="size-4" />
          </button>
      </div>

      <h3 className="mt-1 min-w-0 wrap-anywhere text-sm font-bold leading-5 text-[var(--df-ink)]">
        <button
          ref={titleRef}
          type="button"
          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
          className="w-full cursor-pointer rounded text-left focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-1"
          aria-label={t('taskCard.openDetailsOf', { taskKey: task.taskKey, title: task.title })}
        >
          {task.title}
        </button>
      </h3>

      <div className="mt-2 flex flex-wrap items-center gap-x-2 gap-y-1 empty:hidden">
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

      <TaskGitBadges summary={gitSummary} />

      <div className="mt-2.5 flex items-center justify-between gap-2">
        <div className="flex min-w-0 flex-wrap items-center gap-1.5">
        <AssigneeAvatarStack
          assigneeIds={assigneeIds}
          membersById={membersById}
          fallbackMember={member}
          currentUserId={currentUserId}
          isAssignedToMe={isAssignedToMe}
          compact
        />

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
        <button
          ref={moveButtonRef}
          type="button"
          disabled={!canQuickMove}
          aria-expanded={showMoveMenu}
          aria-controls={showMoveMenu ? `move-controls-${task.id}` : undefined}
          onMouseDown={(event) => { if (showMoveMenu) event.preventDefault(); }}
          onClick={() => showMoveMenu ? closeMoveMenu(true) : setShowMoveMenu(true)}
          className="grid size-8 shrink-0 place-items-center rounded-lg border border-[var(--df-border)] text-[var(--df-ink-secondary)] transition hover:border-[var(--df-brand)] hover:text-[var(--df-brand)] focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-40"
          aria-label={t('taskCard.moveToAnotherColumn', { taskKey: task.taskKey })}
          title={t('taskCard.moveColumn')}
        >
          <ArrowRightLeftIcon className="size-4" />
        </button>
      </div>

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
