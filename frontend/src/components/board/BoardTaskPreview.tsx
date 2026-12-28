import { useEffect, useState, type Ref } from 'react';
import clsx from 'clsx';
import { getTaskDetail, type ApiRequest } from '../../api/boardApi';
import type { BoardColumn, TaskListItem, WorkspaceMember } from '../../types/board';
import { hasGitOrCiActivity, type TaskGitSummary } from '../../types/gitci';
import { ArrowRightIcon, ChevronLeftIcon, ChevronRightIcon } from '../common/Icons';
import { Avatar, BlockedBadge, IssueTypeBadge, PriorityBadge, STATUS_CATEGORY_META, StoryPointsBadge } from '../common/UiPrimitives';
import { TaskGitBadges } from './TaskGitBadges';
import { useI18n } from '../../i18n/I18nProvider';

interface BoardTaskPreviewProps {
  id: string;
  titleRef: Ref<HTMLHeadingElement>;
  task: TaskListItem;
  column: BoardColumn;
  member?: WorkspaceMember;
  assigneeName: string;
  dueDate: string;
  overdue: boolean;
  gitSummary?: TaskGitSummary;
  request?: ApiRequest;
  previousTaskId?: string;
  nextTaskId?: string;
  onPreviewTask: (taskId: string) => void;
  onOpenTask: (taskId: string, trigger: HTMLElement) => void;
}

function TaskPreviewDescription({ request, taskId }: { request: ApiRequest; taskId: string }) {
  const { t } = useI18n();
  const [result, setResult] = useState<{ description: string | null } | { error: true }>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    void getTaskDetail(request, taskId, controller.signal).then(
      ({ description }) => {
        if (!controller.signal.aborted) setResult({ description });
      },
      () => {
        if (!controller.signal.aborted) setResult({ error: true });
      },
    );
    return () => controller.abort();
  }, [request, taskId, attempt]);

  if (!result) return <p role="status" className="text-sm text-slate-500">{t('boardTaskPreview.loadingDescription')}</p>;

  if ('error' in result) {
    return (
      <div className="flex flex-wrap items-baseline gap-2 text-sm">
        <p role="status" className="text-slate-600">{t('boardTaskPreview.couldNotLoadTheDescription')}</p>
        <button
          type="button"
          onClick={() => { setResult(undefined); setAttempt((current) => current + 1); }}
          className="rounded font-semibold text-indigo-700 underline-offset-2 hover:underline focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          {t('common.retry')}
        </button>
      </div>
    );
  }

  return result.description
    ? <p className="line-clamp-5 whitespace-pre-line wrap-anywhere text-sm leading-6 text-slate-700">{result.description}</p>
    : <p className="text-sm text-slate-500">{t('boardTaskPreview.noDescription')}</p>;
}

export function BoardTaskPreview({
  id, titleRef, task, column, member, assigneeName, dueDate, overdue, gitSummary, request,
  previousTaskId, nextTaskId, onPreviewTask, onOpenTask,
}: BoardTaskPreviewProps) {
  const { t } = useI18n();
  const statusMeta = STATUS_CATEGORY_META[column.statusCategory] ?? STATUS_CATEGORY_META.TODO;
  const checklistTotal = task.checklistTotal ?? 0;
  const checklistCompleted = Math.min(task.checklistCompleted ?? 0, checklistTotal);

  return (
    <aside id={id} aria-labelledby={`${id}-title`} className="devflow-scroll max-h-[max(420px,calc(100dvh-235px))] min-w-0 overflow-auto border-l border-slate-200 bg-white p-5">
      <div className="space-y-4">
        <div className="flex items-center gap-2">
          <span className="font-mono-code text-xs font-semibold text-indigo-700">{task.taskKey}</span>
          <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />
          <div className="ml-auto flex items-center gap-1">
            <button
              type="button"
              aria-label={t('boardTaskPreview.previousTask')}
              disabled={!previousTaskId}
              onClick={() => previousTaskId && onPreviewTask(previousTaskId)}
              className="grid size-8 place-items-center rounded-lg border border-slate-200 text-slate-600 hover:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-40"
            >
              <ChevronLeftIcon className="size-4" />
            </button>
            <button
              type="button"
              aria-label={t('boardTaskPreview.nextTask')}
              disabled={!nextTaskId}
              onClick={() => nextTaskId && onPreviewTask(nextTaskId)}
              className="grid size-8 place-items-center rounded-lg border border-slate-200 text-slate-600 hover:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-40"
            >
              <ChevronRightIcon className="size-4" />
            </button>
          </div>
        </div>
        <h2
          id={`${id}-title`}
          ref={titleRef}
          tabIndex={-1}
          className="rounded wrap-anywhere text-xl font-bold leading-tight tracking-tight text-slate-950 focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          {task.title}
        </h2>
        {request && <TaskPreviewDescription key={`${task.id}:${task.updatedAt}`} request={request} taskId={task.id} />}
        <dl className="grid grid-cols-[auto_minmax(0,1fr)] items-center gap-x-3 gap-y-3 border-y border-slate-200 py-4 text-sm">
          <dt className="text-slate-600">{t('boardTaskPreview.status')}</dt>
          <dd className="flex items-center gap-2 font-semibold text-slate-800">
            <span className={clsx('size-2 shrink-0 rounded-full', statusMeta.dot)} aria-hidden="true" />
            <span className="wrap-anywhere">{column.name}</span>
          </dd>
          <dt className="text-slate-600">{t('boardTaskPreview.assignees')}</dt>
          <dd className="flex min-w-0 items-center gap-2 text-slate-800">
            {task.assigneeId && <Avatar seed={task.assigneeId} name={assigneeName} avatarUrl={member?.avatarUrl} size="xs" />}
            <span className="wrap-anywhere">{assigneeName || t('assignee.unassigned')}</span>
          </dd>
          <dt className="text-slate-600">{t('boardList.priority')}</dt>
          <dd><PriorityBadge priority={task.priority} /></dd>
          <dt className="text-slate-600">{t('boardTaskPreview.dueDate')}</dt>
          <dd className={overdue ? 'font-semibold text-rose-700' : 'text-slate-800'}>
            {task.dueDate ? `${dueDate}${overdue ? t('boardCalendar.overdue') : ''}` : t('boardTaskPreview.noDueDate')}
          </dd>
          {task.storyPoints != null && (
            <>
              <dt className="text-slate-600">{t('boardList.points')}</dt>
              <dd><StoryPointsBadge storyPoints={task.storyPoints} /></dd>
            </>
          )}
        </dl>
        {task.labels?.length > 0 && (
          <ul aria-label={t('boardTaskPreview.taskLabels')} className="flex flex-wrap gap-1.5">
            {task.labels.map((label) => (
              <li key={label.id} className="inline-flex max-w-full items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-1 text-xs font-semibold text-slate-700">
                <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                <span className="wrap-anywhere">{label.name}</span>
              </li>
            ))}
          </ul>
        )}
        {(task.blocked || (task.blockedByCount ?? 0) > 0) && <BlockedBadge blockedByCount={task.blockedByCount} />}
        {gitSummary && hasGitOrCiActivity(gitSummary) && (
          <div className="rounded-lg border border-slate-200 bg-slate-50 p-3">
            <h3 className="text-sm font-bold text-slate-900">{t('boardTaskPreview.gitAndCi')}</h3>
            <TaskGitBadges summary={gitSummary} />
          </div>
        )}
        {checklistTotal > 0 && (
          <div>
            <h3 className="mb-1.5 text-sm font-semibold text-slate-800">{t('boardTaskPreview.checklist', { checklistCompleted, checklistTotal })}</h3>
            <progress
              aria-label={t('boardTaskPreview.checklistProgress')}
              className="block h-1.5 w-full overflow-hidden rounded-full bg-slate-100 accent-indigo-600 [&::-webkit-progress-bar]:bg-slate-100 [&::-webkit-progress-value]:bg-indigo-600"
              value={checklistCompleted}
              max={checklistTotal}
            />
          </div>
        )}
        <button
          type="button"
          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
          className="inline-flex min-h-9 items-center gap-2 rounded-lg bg-indigo-600 px-3 text-xs font-bold text-white hover:bg-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-2"
        >
          {t('boardTaskPreview.openTaskDetails')}
          <ArrowRightIcon className="size-4" />
        </button>
      </div>
    </aside>
  );
}
