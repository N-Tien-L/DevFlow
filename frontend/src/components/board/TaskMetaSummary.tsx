import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { TaskCustomFieldEntry, TaskDetail, TaskPriority, WorkspaceMember } from '../../types/board';
import { ISSUE_TYPE_KEY, PRIORITY_KEY } from '../common/UiPrimitives';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';

const pill = 'inline-flex max-w-full items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium leading-4';

const PRIORITY_TONE: Record<TaskPriority, string> = {
  LOW: '',
  MEDIUM: '',
  HIGH: 'font-semibold text-amber-800',
  URGENT: 'font-semibold text-rose-700',
};

/**
 * The properties of a task as text: assignee, due date and priority in one line, and below it only what was set
 * beyond the defaults. They are edited in the configuration panel.
 */
export function TaskMetaSummary({ task, priority, assigneeIds, startDate, dueDate, customFields, membersById, currentUserId }: {
  task: TaskDetail;
  priority: TaskPriority;
  assigneeIds: string[];
  startDate: string | null;
  dueDate: string | null;
  customFields: TaskCustomFieldEntry[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  currentUserId?: string;
}) {
  const { t } = useI18n();
  const locale = t('board.numberLocale');
  const date = (value: string) => new Intl.DateTimeFormat(locale, { day: '2-digit', month: '2-digit', year: 'numeric' }).format(new Date(value));
  const withTime = (value: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value));
  const overdue = Boolean(dueDate) && task.statusCategory !== 'DONE' && !task.archived && new Date(dueDate!).getTime() < Date.now();
  const type = task.issueType ?? 'TASK';
  const blockedBy = task.blockedByCount ?? 0;
  const names = assigneeIds.map((id) => membersById.get(id)?.fullName || t('boardList.member', { value: id.slice(0, 8) }));
  const filled = customFields.filter((field) => field.value !== null && String(field.value).trim() !== '');
  const labels = task.labels ?? [];
  const extras = type !== 'TASK' || task.storyPoints != null || task.blocked || blockedBy > 0 || labels.length > 0 || filled.length > 0;

  return (
    <div className="space-y-2" data-testid="task-meta-summary">
      <dl className="flex flex-wrap items-center gap-x-5 gap-y-1 text-sm text-[var(--df-ink-secondary)]">
        <div className="min-w-0 max-w-full">
          <dt className="sr-only">{t('taskDetail.assignees')}</dt>
          <dd>
            {assigneeIds.length === 0 ? t('assignee.unassigned') : (
              <span className="flex min-w-0 items-center gap-2">
                <span aria-hidden="true"><AssigneeAvatarStack assigneeIds={assigneeIds} membersById={membersById} currentUserId={currentUserId} compact /></span>
                <span className="min-w-0 wrap-anywhere">{names.join(', ')}</span>
              </span>
            )}
          </dd>
        </div>
        <div>
          <dt className="sr-only">{t('taskDetail.schedule')}</dt>
          <dd>
            {startDate && <span title={withTime(startDate)}>{date(startDate)} → </span>}
            {dueDate ? <span title={withTime(dueDate)}>{t('taskDetail.due', { date: date(dueDate) })}</span> : t('taskCard.noDueDate')}
            {overdue && <strong data-testid="task-overdue" className="font-semibold text-[var(--destructive)]"> · {t('taskCard.pastDue')}</strong>}
          </dd>
        </div>
        <div>
          <dt className="sr-only">{t('createTask.priority')}</dt>
          <dd className={PRIORITY_TONE[priority]}>{t('taskDetail.priorityOf', { priority: t(PRIORITY_KEY[priority]).toLocaleLowerCase(locale) })}</dd>
        </div>
      </dl>
      {extras && (
        <div className="flex flex-wrap items-center gap-1.5 text-[var(--df-ink)]">
          {type !== 'TASK' && (
            <span data-testid="task-issue-type-badge" data-issue-type={type} className={clsx(pill, 'border-[var(--df-border)]')}>
              <span className="sr-only">{t('createTask.issueType')}: </span>{t(ISSUE_TYPE_KEY[type])}
            </span>
          )}
          {task.storyPoints != null && (
            <span data-testid="task-story-points-badge" role="img" title={t('taskCard.storyPoints', { count: task.storyPoints })} aria-label={t('taskCard.storyPoints', { count: task.storyPoints })}
              className={clsx(pill, 'tabular-nums border-transparent bg-[var(--df-surface-subtle)]')}>
              {task.storyPoints} pts
            </span>
          )}
          {(task.blocked || blockedBy > 0) && (
            <span data-testid="task-blocked-badge" title={t('ui.blockedBy', { count: Math.max(1, blockedBy) })}
              className={clsx(pill, 'border-transparent bg-rose-100 text-rose-700')}>
              {t('taskDetail.blockedCount', { count: Math.max(1, blockedBy) })}
            </span>
          )}
          {labels.length > 0 && (
            <span data-testid="task-detail-header-labels" className="contents">
              {labels.map((label) => (
                <span key={label.id} className={pill} style={{ borderColor: label.color, backgroundColor: `${label.color}18` }}>
                  <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                  <span className="max-w-36 truncate">{label.name}</span>
                </span>
              ))}
            </span>
          )}
          {filled.map((field) => (
            <span key={field.fieldId} className={clsx(pill, 'border-[var(--df-border)]')}>
              <span className="min-w-0 wrap-anywhere">{field.name}: {String(field.value)}</span>
            </span>
          ))}
        </div>
      )}
    </div>
  );
}
