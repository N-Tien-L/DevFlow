import clsx from 'clsx';
import { useId, useState, type ReactNode } from 'react';
import { Link } from 'react-router-dom';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { ApiError, type BacklogTaskItem, type BoardActivityItem, type ColumnStatusCategory, type SprintResponse, type WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import { describeActivityAction, resolveActivityActorName } from '../../utils/activityFormat';
import { formatRelativeTime } from '../../utils/formatRelativeTime';
import { AlertCircleIcon, CalendarIcon, RefreshIcon, SparklesIcon, UsersIcon } from '../common/Icons';
import { Avatar, LoadingSpinner, STATUS_CATEGORY_META } from '../common/UiPrimitives';
import {
  assigneesOf, assignments, byDueDate, dueState, failedCi, formatActivityTime, formatSprintDates, isDueByToday, isOpen,
  matchesFilter, STATUSES, UNASSIGNED, type OverviewFilter,
} from './overviewData';
import { ActivityIcon, ArrowUpRightIcon, ChecklistIcon, CircleXIcon } from './OverviewIcons';

const VISIBLE_ROWS = 6;
const LABEL = 'text-xs font-medium text-[var(--df-ink-muted)]';
const FOCUS = 'focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]';
const HOVER = `min-w-0 rounded-lg transition-colors hover:bg-[var(--df-surface-subtle)] ${FOCUS}`;
const ITEM = `${HOVER} text-left`;
export const OUTLINE_BUTTON = `inline-flex min-h-9 items-center gap-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-sm font-medium text-[var(--df-ink)] shadow-xs transition-colors hover:bg-[var(--df-surface-subtle)] ${FOCUS}`;

/** The colours of the statuses on this page, the same ones as in the approved design. */
const TONE: Record<ColumnStatusCategory, string> = {
  TODO: 'bg-[var(--df-ink-muted)]',
  IN_PROGRESS: 'bg-[var(--df-brand)]',
  IN_REVIEW: 'bg-[var(--warning)]',
  DONE: 'bg-[var(--success)]',
};

export const taskHref = (boardId: string, taskId: string) => `/boards/${boardId}?task=${encodeURIComponent(taskId)}`;

interface CardProps {
  title: string;
  icon: ReactNode;
  /** Small text behind the title, such as a count and what it covers. */
  note?: ReactNode;
  action?: ReactNode;
  children: ReactNode;
}

function Card({ title, icon, note, action, children }: CardProps) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="@container/panel min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-[var(--df-ink)] shadow-xs">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <div className="flex min-w-0 items-center gap-2 [&>svg]:size-4 [&>svg]:shrink-0 [&>svg]:text-[var(--df-ink-muted)]">
          {icon}
          <h2 id={id} className="min-w-0 text-base font-bold tracking-tight wrap-anywhere">{title}</h2>
          {note !== undefined && <span className={LABEL}>{note}</span>}
        </div>
        {action}
      </div>
      {children}
    </section>
  );
}

/** Why a part of the page did not load, with a button that loads only this part again. */
export function LoadError({ card, message, error, stale, onRetry }: {
  card: string; message: string; error: unknown; stale?: boolean; onRetry(): void;
}) {
  const { t } = useI18n();
  let reason = '';
  if (error instanceof ApiError && error.status === 429) {
    const wait = retryAfterSeconds(error);
    reason = wait ? t('overview.rateWait', { wait }) : t('overview.rate');
  } else if (error instanceof ApiError && error.status === 0) reason = t('overview.offlineCard');
  return (
    <div role="alert" className="mb-2 flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[color-mix(in_srgb,var(--destructive)_30%,transparent)] px-3 py-2 text-sm">
      <span className="flex min-w-0 items-center gap-2">
        <AlertCircleIcon className="size-4 shrink-0 text-[var(--destructive)]" />
        <span>{[message, reason, stale ? t('overview.staleData') : ''].filter(Boolean).join(' ')}</span>
      </span>
      <button type="button" className={OUTLINE_BUTTON} aria-label={t('overview.retryCard', { card })} onClick={onRetry}>
        <RefreshIcon className="size-3.5" />{t('common.retry')}
      </button>
    </div>
  );
}

/** What a card shows instead of its content. */
export interface CardState {
  loading: boolean;
  error: unknown;
  errorText: MessageKey;
  onRetry(): void;
}

function CardBody({ title, ready, state, children }: { title: string; ready: boolean; state: CardState; children: ReactNode }) {
  const { t } = useI18n();
  return (
    <>
      {Boolean(state.error) && !state.loading && (
        <LoadError card={title} message={t(state.errorText)} error={state.error} stale={ready} onRetry={state.onRetry} />
      )}
      {!ready && state.loading && (
        <p role="status" className="flex items-center gap-2 py-5 text-sm text-[var(--df-ink-muted)]">
          <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('overview.loadingCard', { card: title })}
        </p>
      )}
      {ready && children}
    </>
  );
}

const Empty = ({ children }: { children: ReactNode }) => <p role="status" className="py-5 text-sm text-[var(--df-ink-muted)]">{children}</p>;

/** The name of a person, or a neutral word when the member list does not hold them. */
function usePersonName(members: Map<string, WorkspaceMember> | null) {
  const { t } = useI18n();
  return (person: string) => (person === UNASSIGNED
    ? t('overview.unassigned')
    : resolveActivityActorName({ actorId: person, cause: 'MANUAL' }, members ?? new Map(), t).label);
}

function TaskRow({ boardId, task, owner }: { boardId: string; task: BacklogTaskItem; owner?: string }) {
  const { t, locale } = useI18n();
  const due = dueState(task.dueDate, new Date());
  const urgent = isOpen(task) && (due === 'overdue' || due === 'today');
  return (
    <li className="border-b border-[var(--df-border)] last:border-0">
      <Link to={taskHref(boardId, task.id)} className={clsx(ITEM, 'flex items-start gap-2 px-1 py-3')}>
        <span aria-hidden="true" className={clsx('mt-1.5 size-2 shrink-0 rounded-full', TONE[task.statusCategory])} />
        <span className="min-w-0 flex-1">
          <span className="block text-sm font-semibold wrap-anywhere">{task.title}</span>
          <span className={clsx(LABEL, 'mt-1 flex flex-wrap items-center gap-x-2 gap-y-1')}>
            {task.taskKey && <span className="font-mono">{task.taskKey}</span>}
            {owner && <span>{owner}</span>}
            <span>{t(STATUS_CATEGORY_META[task.statusCategory].key)}</span>
            <span className={urgent ? 'font-bold text-[var(--destructive)]' : undefined}>
              {due === 'none' ? t('overview.noDue') : due === 'today' ? t('overview.today')
                : new Date(task.dueDate!).toLocaleDateString(locale, { day: 'numeric', month: 'short', year: 'numeric' })}
              {urgent && due === 'overdue' && <span className="sr-only"> ({t('overview.overdue')})</span>}
            </span>
          </span>
        </span>
      </Link>
    </li>
  );
}

function TaskRows({ boardId, tasks, ownerOf, empty }: {
  boardId: string; tasks: BacklogTaskItem[]; ownerOf?(task: BacklogTaskItem): string; empty: string;
}) {
  const { t } = useI18n();
  const [showAll, setShowAll] = useState(false);
  if (tasks.length === 0) return <Empty>{empty}</Empty>;
  return (
    <>
      <ul>
        {(showAll ? tasks : tasks.slice(0, VISIBLE_ROWS)).map((task) => (
          <TaskRow key={task.id} boardId={boardId} task={task} owner={ownerOf?.(task)} />
        ))}
      </ul>
      {tasks.length > VISIBLE_ROWS && (
        <button type="button" aria-expanded={showAll} onClick={() => setShowAll(!showAll)} className={clsx(HOVER, 'mt-2 min-h-9 w-full text-center text-sm font-medium')}>
          {showAll ? t('overview.showLess') : t('overview.showMore', { count: tasks.length - VISIBLE_ROWS })}
        </button>
      )}
    </>
  );
}

/** Open tasks of the signed-in person on this board, whatever sprint they are in. */
export function MyWorkCard({ boardId, tasks, userId, state }: {
  boardId: string; tasks: BacklogTaskItem[] | null; userId: string; state: CardState;
}) {
  const { t } = useI18n();
  const [scope, setScope] = useState<'open' | 'due'>('open');
  const now = new Date();
  const mine = (tasks ?? []).filter((task) => isOpen(task) && assigneesOf(task).includes(userId));
  const rows = mine.filter((task) => scope === 'open' || isDueByToday(task, now)).sort(byDueDate);
  return (
    <Card
      title={t('overview.myWork')}
      icon={<ChecklistIcon />}
      note={tasks ? `${rows.length} · ${t('overview.myWorkScope')}` : undefined}
      action={(
        <select
          aria-label={t('overview.filterMyWork')}
          value={scope}
          onChange={(event) => setScope(event.target.value as 'open' | 'due')}
          className={`h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-canvas)] px-2 text-sm ${FOCUS}`}
        >
          <option value="open">{t('overview.filterOpen')}</option>
          <option value="due">{t('overview.filterDue')}</option>
        </select>
      )}
    >
      <CardBody title={t('overview.myWork')} ready={tasks !== null} state={state}>
        <TaskRows key={scope} boardId={boardId} tasks={rows} empty={mine.length === 0 ? t('overview.noMyWork') : t('overview.noMatch')} />
      </CardBody>
    </Card>
  );
}

/** The tasks of the sprint, or of the board without one, narrowed to the status or person that was chosen. */
export function TeamWorkCard({ boardId, tasks, sprint, members, filter, onClear, state }: {
  boardId: string; tasks: BacklogTaskItem[] | null; sprint: boolean; members: Map<string, WorkspaceMember> | null;
  filter: OverviewFilter; onClear(): void; state: CardState;
}) {
  const { t } = useI18n();
  const personName = usePersonName(members);
  const scope = t(sprint ? 'overview.sprintTasks' : 'overview.boardTasks');
  const title = !filter ? scope : 'status' in filter ? t(STATUS_CATEGORY_META[filter.status].key) : personName(filter.person);
  const rows = (tasks ?? []).filter((task) => matchesFilter(task, filter)).sort(byDueDate);
  return (
    <Card
      title={title}
      icon={<ChecklistIcon />}
      note={tasks ? (filter ? `${rows.length} · ${scope}` : rows.length) : undefined}
      action={filter && <button type="button" className={OUTLINE_BUTTON} onClick={onClear}>{t('overview.clearFilter')}</button>}
    >
      <CardBody title={title} ready={tasks !== null} state={state}>
        <TaskRows
          key={JSON.stringify(filter)}
          boardId={boardId}
          tasks={rows}
          ownerOf={(task) => (assigneesOf(task).length > 0 ? assigneesOf(task) : [UNASSIGNED]).map(personName).join(', ')}
          empty={filter ? t('overview.noMatch') : t('overview.noTasks')}
        />
      </CardBody>
    </Card>
  );
}

interface FilterProps {
  filter: OverviewFilter;
  onChoose(filter: NonNullable<OverviewFilter>): void;
}

/** Progress of the running sprint, or of the whole board when no sprint runs. */
export function ProgressCard({ boardId, sprint, tasks, filter, onChoose, state }: FilterProps & {
  boardId: string; sprint: SprintResponse | null; tasks: BacklogTaskItem[] | null; state: CardState;
}) {
  const { t, locale } = useI18n();
  const all = tasks ?? [];
  const groups = STATUSES.map((status) => ({ status, count: all.filter((task) => task.statusCategory === status).length }));
  const done = all.filter((task) => !isOpen(task)).length;
  const dates = sprint && formatSprintDates(sprint.startDate, sprint.endDate, locale);
  const title = sprint?.name ?? t(tasks ? 'overview.boardProgress' : 'overview.sprintCard');
  return (
    <Card
      title={title}
      icon={<CalendarIcon />}
      action={(
        <Link to={`/boards/${boardId}?view=calendar`} className={`flex min-h-6 items-center gap-1 rounded-sm text-xs font-bold text-[var(--df-brand)] hover:underline ${FOCUS}`}>
          {t('overview.openPlan')}<ArrowUpRightIcon />
        </Link>
      )}
    >
      <CardBody title={title} ready={tasks !== null} state={state}>
        {!sprint && <p className={clsx(LABEL, 'mb-2')}>{t('overview.noActiveSprint')}</p>}
        <div className="mb-3 flex flex-wrap items-baseline gap-2">
          <strong className="text-3xl font-bold tracking-tight tabular-nums">{Math.round((done / Math.max(1, all.length)) * 100)}%</strong>
          <span className={LABEL}>{done}/{all.length} {t('overview.done')}{dates ? ` · ${dates}` : ''}</span>
        </div>
        <div aria-hidden="true" className={clsx('flex h-3 gap-1 overflow-hidden rounded-full', all.length === 0 && 'bg-[var(--df-surface-subtle)]')}>
          {groups.filter(({ count }) => count > 0).map(({ status, count }) => (
            <span key={status} className={TONE[status]} style={{ flex: count }} />
          ))}
        </div>
        <div className="mt-3 grid grid-cols-2 gap-1 @min-[30rem]/panel:grid-cols-4">
          {groups.map(({ status, count }) => {
            const chosen = filter !== null && 'status' in filter && filter.status === status;
            return (
              <button
                key={status}
                type="button"
                aria-pressed={chosen}
                onClick={() => onChoose({ status })}
                className={clsx(ITEM, 'flex min-h-11 items-center gap-1.5 p-2 text-xs font-medium', chosen && 'bg-[var(--df-tint)]')}
              >
                <span aria-hidden="true" className={clsx('size-2 shrink-0 rounded-full', TONE[status])} />
                {t(STATUS_CATEGORY_META[status].key)}<strong className="ml-auto text-base tabular-nums">{count}</strong>
              </button>
            );
          })}
        </div>
      </CardBody>
    </Card>
  );
}

/** Who has how many tasks of the same tasks that the progress card counts. */
export function AssignmentsCard({ tasks, sprint, members, membersError, onRetryMembers, filter, onChoose, state }: FilterProps & {
  tasks: BacklogTaskItem[] | null; sprint: boolean; members: Map<string, WorkspaceMember> | null;
  membersError: unknown; onRetryMembers(): void; state: CardState;
}) {
  const { t } = useI18n();
  const personName = usePersonName(members);
  const title = t(sprint || !tasks ? 'overview.assignmentsSprint' : 'overview.assignmentsBoard');
  const rows = assignments(tasks ?? []);
  return (
    <Card title={title} icon={<UsersIcon />}>
      <CardBody title={title} ready={tasks !== null} state={state}>
        {Boolean(membersError) && <LoadError card={title} message={t('overview.errMembers')} error={membersError} onRetry={onRetryMembers} />}
        {rows.length === 0 && <Empty>{t('overview.noTasks')}</Empty>}
        {rows.map(({ person, open, all }) => {
          const chosen = filter !== null && 'person' in filter && filter.person === person;
          const name = personName(person);
          return (
            <button
              key={person}
              type="button"
              aria-pressed={chosen}
              onClick={() => onChoose({ person })}
              className={clsx(ITEM, 'flex min-h-14 w-full items-center gap-3 px-2', chosen && 'bg-[var(--df-tint)]')}
            >
              {person === UNASSIGNED
                ? <span aria-hidden="true" className="size-8 shrink-0 rounded-full border border-dashed border-[var(--df-input)]" />
                : <Avatar seed={person} name={name} avatarUrl={members?.get(person)?.avatarUrl} size="md" />}
              <span className="min-w-0 flex-1 truncate text-sm font-semibold">{name}</span>
              <span className={clsx(LABEL, 'shrink-0')}>{t('overview.openOfAll', { open, all })}</span>
            </button>
          );
        })}
      </CardBody>
    </Card>
  );
}

/** The latest entries of the board's history, in its own words. */
export function ActivityCard({ boardId, items, members, state }: {
  boardId: string; items: BoardActivityItem[] | null; members: Map<string, WorkspaceMember> | null; state: CardState;
}) {
  const { t, locale } = useI18n();
  const now = new Date();
  return (
    <Card title={t('overview.activity')} icon={<ActivityIcon />}>
      <CardBody title={t('overview.activity')} ready={items !== null} state={state}>
        {items?.length === 0 && <Empty>{t('overview.noActivity')}</Empty>}
        <ol>
          {items?.map((item) => {
            const content = (
              <>
                <time
                  dateTime={item.createdAt}
                  title={new Date(item.createdAt).toLocaleString(locale, { dateStyle: 'short', timeStyle: 'short' })}
                  className="shrink-0 font-mono text-xs text-[var(--df-ink-muted)]"
                >
                  {formatActivityTime(item.createdAt, now)}
                </time>
                <span className="min-w-0 wrap-anywhere">
                  {resolveActivityActorName(item, members ?? new Map(), t).label} {describeActivityAction(item, true, t)}
                </span>
              </>
            );
            const row = 'flex w-full items-baseline gap-3 p-2 text-sm';
            return (
              <li key={item.id}>
                {item.resourceType === 'TASK' && item.action !== 'DELETE'
                  ? <Link to={taskHref(boardId, item.resourceId)} className={clsx(ITEM, row)}>{content}</Link>
                  : <div className={row}>{content}</div>}
              </li>
            );
          })}
        </ol>
      </CardBody>
    </Card>
  );
}

/** Shown only while a task of the board has failed CI. */
export function CiFailureBar({ boardId, tasks, summaries }: {
  boardId: string; tasks: BacklogTaskItem[]; summaries: ReadonlyMap<string, TaskGitSummary>;
}) {
  const { t, locale } = useI18n();
  const id = useId();
  const { failed, superseded } = failedCi(tasks, summaries);
  if (failed.length === 0) return null;
  const [{ task, ci, pr }] = failed;
  const details = [
    t('overview.ciRun', { run: ci.runId }), ci.repositoryName, ci.commitSha.slice(0, 7), formatRelativeTime(ci.finishedAt, undefined, locale),
  ].filter(Boolean);
  return (
    <section
      aria-labelledby={id}
      className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[color-mix(in_srgb,var(--destructive)_30%,transparent)] bg-[color-mix(in_srgb,var(--destructive)_5%,transparent)] p-4 text-[var(--df-ink)]"
    >
      <div className="min-w-0">
        <h2 id={id} className="flex items-center gap-2 text-sm font-bold text-[var(--destructive)]">
          <CircleXIcon className="size-4 shrink-0" />
          {failed.length === 1 ? t('overview.ciOne') : t('overview.ciMany', { count: failed.length })}
        </h2>
        <p className="mt-1 text-sm font-semibold wrap-anywhere">
          {failed.length === 1 ? task.title : t('overview.ciLatest', { title: task.title })}
        </p>
        <p className={clsx(LABEL, 'mt-1 wrap-anywhere')}>{details.join(' · ')}</p>
        {pr && <p className={clsx(LABEL, 'mt-1 wrap-anywhere')}>{t('overview.ciTaskPr', { pr: `${pr.repositoryName}#${pr.prNumber}` })}</p>}
        {superseded > 0 && <p className={clsx(LABEL, 'mt-1')}>{t('overview.ciSuperseded', { count: superseded })}</p>}
      </div>
      <div className="flex flex-wrap gap-2">
        <Link to={taskHref(boardId, task.id)} aria-label={t('overview.openTask', { key: task.taskKey ?? '', title: task.title })} className={OUTLINE_BUTTON}>
          {task.taskKey}<ArrowUpRightIcon />
        </Link>
        <Link
          to={`/boards/${boardId}/ci-analysis?${failed.length === 1 ? `task=${encodeURIComponent(task.id)}` : 'tab=failed'}`}
          className={`inline-flex min-h-9 items-center gap-2 rounded-lg bg-[var(--df-brand)] px-2.5 text-sm font-medium text-[var(--df-on-brand)] transition-colors hover:bg-[var(--df-brand-hover)] focus-visible:outline-offset-2 ${FOCUS}`}
        >
          <SparklesIcon className="size-4" />{t('overview.ciAnalyse')}
        </Link>
      </div>
    </section>
  );
}
