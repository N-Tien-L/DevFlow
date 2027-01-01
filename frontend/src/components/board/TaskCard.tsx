import { useRef, type ReactNode } from 'react';
import { useDraggable } from '@dnd-kit/react';
import clsx from 'clsx';
import type { BoardColumn, TaskIssueType, TaskListItem, TaskPriority, WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import {
  ArrowRightLeftIcon,
  BanIcon,
  BugIcon,
  CheckSquareIcon,
  GripVerticalIcon,
  PaperclipIcon,
  PrioritySignalIcon,
  StarIcon,
  WrenchIcon,
} from '../common/Icons';
import { ISSUE_TYPE_KEY, PRIORITY_KEY } from '../common/UiPrimitives';
import { resolveTaskAssigneeIds } from '../../board/boardValidation';
import { cardFeedback, cardSensors } from '../../board/cardSensors';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { TaskGitBadges } from './TaskGitBadges';
import { RiskLabelBadge } from '../risk/RiskLabelBadge';
import type { RiskLabel } from '../../types/risk';
import { useI18n } from '../../i18n/I18nProvider';

const SHOWN_LABELS = 1;
const ISSUE_TYPE_STYLE: Record<Exclude<TaskIssueType, 'TASK'>, { Icon: typeof BugIcon; className: string }> = {
  BUG: { Icon: BugIcon, className: 'text-rose-700' },
  FEATURE: { Icon: StarIcon, className: 'text-emerald-700' },
  CHORE: { Icon: WrenchIcon, className: 'text-sky-700' },
};
const PRIORITY_COLOR: Record<TaskPriority, string> = {
  LOW: 'text-slate-500', MEDIUM: 'text-sky-700', HIGH: 'text-amber-800', URGENT: 'text-rose-700',
};

export interface TaskCardProps {
  task: TaskListItem;
  column: BoardColumn;
  columns: BoardColumn[];
  member?: WorkspaceMember;
  membersById?: ReadonlyMap<string, WorkspaceMember>;
  currentUserId?: string;
  gitSummary?: TaskGitSummary;
  riskLabel?: RiskLabel;
  isAssignedToMe: boolean;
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
  riskLabel,
  isAssignedToMe,
  disabled,
  onMoveTask,
  onOpenTask,
}: TaskCardProps) {
  const { t } = useI18n();
  const titleRef = useRef<HTMLButtonElement>(null);
  const pressedOnCard = useRef(false);

  const { ref, handleRef, isDragging } = useDraggable({
    id: `task:${task.id}`,
    type: 'task',
    disabled,
    sensors: cardSensors,
    plugins: cardFeedback,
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
        onOpenTask(task.id, titleRef.current);
      }}
      className={clsx(
        'df-card relative grid min-w-0 cursor-grab select-none gap-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3 shadow-xs wrap-anywhere',
        isDragging && 'cursor-grabbing',
      )}
    >
      <div className="flex min-h-6 items-center gap-2 text-xs font-bold text-[var(--df-ink-muted)]">
        <span className="shrink-0">{task.taskKey}</span>
        <span className="flex min-w-0 items-center gap-1.5 empty:hidden">
          <CardIssueType issueType={task.issueType} />
          <CardPriority priority={task.priority} />
          <CardBlocked blocked={task.blocked} count={task.blockedByCount} />
          {task.storyPoints != null && (
            <span data-testid="task-story-points-badge" role="img" title={t('taskCard.storyPoints', { count: task.storyPoints })} aria-label={t('taskCard.storyPoints', { count: task.storyPoints })} className="tabular-nums shrink-0 text-[11px] font-semibold">
              {task.storyPoints} pts
            </span>
          )}
        </span>
        {task.labels?.length > 0 && (
          <ul className="ml-auto flex min-w-0 items-center gap-1" role="list" aria-label={t('boardTaskPreview.taskLabels')} title={task.labels.map((label) => label.name).join(', ')}>
            {task.labels.map((label, position) => (
              <li key={label.id} className={position < SHOWN_LABELS ? 'flex min-w-0 items-center gap-1 rounded bg-[var(--df-surface-subtle)] px-1.5 py-0.5' : 'sr-only'}>
                <span className="size-1.5 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                <span className="truncate">{label.name}</span>
              </li>
            ))}
            {task.labels.length > SHOWN_LABELS && (
              <li aria-hidden="true" className="tabular-nums shrink-0 rounded bg-[var(--df-surface-subtle)] px-1 py-0.5">+{task.labels.length - SHOWN_LABELS}</li>
            )}
          </ul>
        )}
        <button
          ref={handleRef}
          aria-describedby="board-drag-hint"
          aria-roledescription={t('boardPage.draggable')}
          type="button"
          disabled={disabled}
          className={clsx(
            'df-grip -m-1 grid size-6 shrink-0 cursor-grab touch-none place-items-center rounded focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-default',
            !task.labels?.length && 'ml-auto',
          )}
          aria-label={t('taskCard.dragToMove', { title: task.title })}
          title={disabled ? t('taskCard.clearFiltersAndLoadWhole') : t('taskCard.dragToMove2')}
        >
          <GripVerticalIcon className="size-4" />
        </button>
      </div>

      <h3 className="min-w-0 text-sm font-bold leading-5">
        <button
          ref={titleRef}
          type="button"
          onClick={(event) => { if (!event.defaultPrevented) onOpenTask(task.id, event.currentTarget); }}
          className="min-h-6 max-w-full cursor-pointer select-none rounded text-left wrap-anywhere focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-1"
          aria-label={t('taskCard.openDetailsOf', { taskKey: task.taskKey, title: task.title })}
        >
          {task.title}
        </button>
      </h3>

      {riskLabel && <RiskLabelBadge label={riskLabel} className="justify-self-start" />}

      <div className="flex items-center gap-1.5 text-xs text-[var(--df-ink-muted)]">
        <AssigneeAvatarStack
          assigneeIds={assigneeIds}
          membersById={membersById}
          fallbackMember={member}
          currentUserId={currentUserId}
          isAssignedToMe={isAssignedToMe}
          compact
          brand
        />
        <div className="flex min-w-0 flex-1 flex-wrap items-center gap-x-2 gap-y-0.5">
          <span
            data-testid="task-due"
            className={clsx('tabular-nums', overdue ? 'font-semibold text-[var(--destructive)]' : dueSoon && 'font-semibold text-[var(--warning)]')}
            title={dueDate
              ? `${overdue ? `${t('taskCard.pastDue')} · ` : ''}${t('taskCard.dueDate', { value: new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(dueDate) })}`
              : undefined}
          >
            {dueDate ? new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium' }).format(dueDate) : t('taskCard.noDueDate')}
            {overdue && <span className="sr-only"> · {t('taskCard.pastDue')}</span>}
          </span>
          {checklistTotal > 0 && (
            <span
              data-testid="task-checklist-badge"
              className={clsx('tabular-nums inline-flex items-center gap-0.5 font-semibold', checklistDone ? 'text-emerald-700' : 'text-slate-600')}
              role="img"
              aria-label={t('taskCard.checklistItemsDone', { checklistCompleted, checklistTotal })}
              title={t('taskCard.checklistItemsDone', { checklistCompleted, checklistTotal })}
            >
              <CheckSquareIcon className="size-3.5" />
              {checklistCompleted}/{checklistTotal}
            </span>
          )}
          {(task.attachmentCount ?? 0) > 0 && (
            <span
              data-testid="task-attachment-count"
              className="tabular-nums inline-flex items-center gap-0.5 font-semibold"
              role="img"
              title={t('taskCard.attachments', { attachmentCount: task.attachmentCount })}
              aria-label={t('taskCard.attachments', { attachmentCount: task.attachmentCount })}
            >
              <PaperclipIcon className="size-3.5" />
              {task.attachmentCount}
            </span>
          )}
          <TaskGitBadges summary={gitSummary} />
        </div>
        <label
          className={clsx(
            'relative grid size-8 shrink-0 place-items-center rounded-md border border-[var(--df-border)] text-[var(--df-ink)] focus-within:ring-2 focus-within:ring-indigo-500',
            canQuickMove ? 'hover:bg-[var(--df-surface-subtle)]' : 'opacity-40',
          )}
          title={t('taskCard.moveColumn')}
        >
          <ArrowRightLeftIcon className="size-3.5" />
          <select
            id={`move-task-${task.id}`}
            disabled={!canQuickMove}
            aria-label={t('taskCard.moveToAnotherColumn', { taskKey: task.taskKey })}
            className="absolute inset-0 size-full cursor-pointer opacity-0 disabled:cursor-default"
            value={column.id}
            onKeyDown={(event) => {
              // On a closed list these keys would choose, and so move the card, at the first press.
              if (!/^(Arrow(Up|Down|Left|Right)|Home|End|Page(Up|Down)|[\p{L}\p{N}])$/u.test(event.key) || event.ctrlKey || event.metaKey || event.altKey) return;
              event.preventDefault();
              try { event.currentTarget.showPicker(); } catch { /* Space and Enter still open the list. */ }
            }}
            onChange={(event) => { if (event.target.value !== column.id) onMoveTask(task.id, event.target.value); }}
          >
            <option value={column.id}>{column.name}</option>
            {movableTargets.map((item) => (
              <option key={item.id} value={item.id}>{item.name}</option>
            ))}
          </select>
        </label>
      </div>
    </article>
  );
}

/** One small icon in the first row, shown only when it says something; the words are in the tooltip and read out. */
function CardSignal({ testId, issueType, words, className, children }: {
  testId: string; issueType?: TaskIssueType; words: string; className: string; children: ReactNode;
}) {
  return (
    <span data-testid={testId} data-issue-type={issueType} title={words} className={clsx('shrink-0', className)}>
      {children}
      <span className="sr-only">{words}</span>
    </span>
  );
}

function CardIssueType({ issueType }: { issueType?: TaskIssueType }) {
  const { t } = useI18n();
  if (!issueType || issueType === 'TASK') return null;
  const { Icon, className } = ISSUE_TYPE_STYLE[issueType];
  return <CardSignal testId="task-issue-type-badge" issueType={issueType} words={t(ISSUE_TYPE_KEY[issueType])} className={className}><Icon className="size-3.5" /></CardSignal>;
}

function CardPriority({ priority }: { priority: TaskPriority }) {
  const { t } = useI18n();
  if (priority === 'MEDIUM') return null;
  return (
    <CardSignal testId="task-priority" words={t('taskCard.priority', { priority: t(PRIORITY_KEY[priority]) })} className={PRIORITY_COLOR[priority]}>
      <PrioritySignalIcon priority={priority} />
    </CardSignal>
  );
}

function CardBlocked({ blocked, count = 0 }: { blocked?: boolean; count?: number }) {
  const { t } = useI18n();
  if (!blocked && count <= 0) return null;
  return (
    <CardSignal testId="task-blocked-badge" words={t('ui.blockedBy', { count: Math.max(1, count) })} className="text-rose-700">
      <BanIcon className="size-3.5" />
    </CardSignal>
  );
}
