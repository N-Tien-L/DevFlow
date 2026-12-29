import clsx from 'clsx';
import type { ReactNode } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import type { TaskCustomFieldEntry, TaskDetail, TaskPriority, WorkspaceMember } from '../../types/board';
import { EditPencilIcon } from '../common/Icons';
import { ISSUE_TYPE_KEY, PRIORITY_KEY } from '../common/UiPrimitives';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';

const pill = 'inline-flex max-w-full items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium leading-4';

const PRIORITY_TONE: Record<TaskPriority, string> = {
  LOW: 'border-[var(--df-border)] text-[var(--df-ink)]',
  MEDIUM: 'border-[var(--df-border)] text-[var(--df-ink)]',
  HIGH: 'border-amber-300 bg-amber-50 text-amber-800',
  URGENT: 'border-rose-300 bg-rose-50 text-rose-700',
};

function Property({ name, children }: { name: string; children: ReactNode }) {
  return (
    <div className="flex min-w-0 max-w-full items-center gap-1.5">
      <dt className="shrink-0">{name}:</dt>
      <dd className="inline-flex min-w-0 items-center gap-1.5 font-medium text-[var(--df-ink)]"><span className="min-w-0 wrap-anywhere">{children}</span></dd>
    </div>
  );
}

function EditButton({ name, onClick }: { name: string; onClick(): void }) {
  return (
    <button type="button" aria-label={name} title={name} onClick={onClick}
      className="grid size-6 place-items-center rounded-md text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:size-11">
      <EditPencilIcon className="size-3" />
    </button>
  );
}

/** The properties of a task as text. They are edited in the configuration panel. */
export function TaskMetaSummary({ task, priority, assigneeIds, startDate, dueDate, customFields, membersById, currentUserId, onEditLabels, onEditProperties }: {
  task: TaskDetail;
  priority: TaskPriority;
  assigneeIds: string[];
  startDate: string | null;
  dueDate: string | null;
  customFields: TaskCustomFieldEntry[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  currentUserId?: string;
  onEditLabels?(): void;
  onEditProperties?(): void;
}) {
  const { t } = useI18n();
  const locale = t('board.numberLocale');
  const date = (value: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(new Date(value));
  const withTime = (value: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value));
  const overdue = Boolean(dueDate) && task.statusCategory !== 'DONE' && !task.archived && new Date(dueDate).getTime() < Date.now();
  const type = task.issueType ?? 'TASK';
  const blockedBy = task.blockedByCount ?? 0;
  const names = assigneeIds.map((id) => membersById.get(id)?.fullName || t('boardList.member', { value: id.slice(0, 8) }));
  const filled = customFields.filter((field) => field.value !== null && String(field.value).trim() !== '');

  return (
    <div className="space-y-2" data-testid="task-meta-summary">
      <div className="flex flex-wrap items-center gap-1.5">
        <span className={clsx(pill, PRIORITY_TONE[priority])}>
          <span className="sr-only">{t('createTask.priority')}: </span>{t(PRIORITY_KEY[priority])}
        </span>
        <span data-testid="task-issue-type-badge" data-issue-type={type} className={clsx(pill, 'border-[var(--df-border)] text-[var(--df-ink)]')}>
          <span className="sr-only">{t('createTask.issueType')}: </span>{t(ISSUE_TYPE_KEY[type])}
        </span>
        {task.storyPoints != null && (
          <span data-testid="task-story-points-badge" role="img" title={t('taskCard.storyPoints', { count: task.storyPoints })} aria-label={t('taskCard.storyPoints', { count: task.storyPoints })}
            className={clsx(pill, 'tabular-nums border-transparent bg-[var(--df-surface-subtle)] text-[var(--df-ink)]')}>
            {task.storyPoints} pts
          </span>
        )}
        {(task.blocked || blockedBy > 0) && (
          <span data-testid="task-blocked-badge" title={t('ui.blockedBy', { count: Math.max(1, blockedBy) })}
            className={clsx(pill, 'border-transparent bg-rose-100 text-rose-700')}>
            {t('taskDetail.blockedCount', { count: Math.max(1, blockedBy) })}
          </span>
        )}
        {(task.labels?.length ?? 0) > 0 && (
          <span data-testid="task-detail-header-labels" className="contents">
            {task.labels!.map((label) => (
              <span key={label.id} className={clsx(pill, 'text-[var(--df-ink)]')}
                style={{ borderColor: label.color, backgroundColor: `${label.color}18` }}>
                <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                <span className="max-w-36 truncate">{label.name}</span>
              </span>
            ))}
          </span>
        )}
        {onEditLabels && <EditButton name={t('taskDetail.editLabels')} onClick={onEditLabels} />}
      </div>
      <dl className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-[var(--df-ink-secondary)]">
        <Property name={t('taskDetail.assignees')}>
          {assigneeIds.length === 0 ? t('assignee.unassigned') : (
            <span className="flex min-w-0 items-center gap-1.5">
              <span aria-hidden="true"><AssigneeAvatarStack assigneeIds={assigneeIds} membersById={membersById} currentUserId={currentUserId} compact /></span>
              <span className="min-w-0 wrap-anywhere">{names.join(', ')}</span>
            </span>
          )}
        </Property>
        <Property name={t('taskDetail.schedule')}>
          {!startDate && !dueDate ? t('taskCard.noDueDate') : (
            <>
              <span title={startDate ? withTime(startDate) : undefined}>{startDate ? date(startDate) : t('taskDetail.noStartDate')}</span>
              {' → '}
              <span title={dueDate ? withTime(dueDate) : undefined}>{dueDate ? date(dueDate) : t('taskDetail.noDueDate')}</span>
              {overdue && <strong data-testid="task-overdue" className="font-semibold text-[var(--destructive)]"> · {t('taskCard.pastDue')}</strong>}
            </>
          )}
        </Property>
        {filled.map((field) => (
          <Property key={field.fieldId} name={field.name}>{String(field.value)}</Property>
        ))}
        {onEditProperties && <div><dt className="sr-only">{t('taskDetail.editProperties')}</dt><dd><EditButton name={t('taskDetail.editProperties')} onClick={onEditProperties} /></dd></div>}
      </dl>
    </div>
  );
}
