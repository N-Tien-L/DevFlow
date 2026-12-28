import { Fragment, useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import type { ApiRequest } from '../../api/boardApi';
import { resolveTaskAssigneeIds } from '../../board/boardValidation';
import type { BoardColumn, TaskIssueType, TaskListItem, TaskPriority, WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import {
  AlertTriangleIcon,
  CalendarIcon,
  CheckSquareIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  GitPullRequestIcon,
  PrioritySignalIcon,
  RefreshIcon,
  UserIcon,
} from '../common/Icons';
import {
  BlockedBadge,
  IssueTypeBadge,
  PriorityBadge,
  STATUS_CATEGORY_META,
  StoryPointsBadge,
} from '../common/UiPrimitives';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { MAX_BULK_SELECTION } from './BulkActionToolbar';
import { BoardTaskPreview } from './BoardTaskPreview';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/messages.vi';

export type BoardListSortColumn =
  | 'taskKey'
  | 'title'
  | 'column'
  | 'priority'
  | 'assignee'
  | 'issueType'
  | 'storyPoints'
  | 'dueDate';

export type SortDirection = 'asc' | 'desc';

export interface BoardListColumnGroup extends BoardColumn {
  visibleTasks: TaskListItem[];
}

interface BoardListViewProps {
  columns: readonly BoardListColumnGroup[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  gitSummariesByTaskId?: ReadonlyMap<string, TaskGitSummary>;
  request?: ApiRequest;
  currentUserId?: string;
  selectedTaskIds: ReadonlySet<string>;
  selectionEnabled: boolean;
  filtersActive: boolean;
  now?: Date;
  onToggleTaskSelection: (taskId: string) => void;
  onToggleSelectAllVisible: (visibleTaskIds: string[]) => void;
  onOpenTask: (taskId: string, trigger?: HTMLElement | null) => void;
  onClearFilters: () => void;
  onRetryColumn: (columnId: string) => void;
  onLoadMoreColumn: (columnId: string) => void;
}

const PRIORITY_RANK: Record<TaskPriority, number> = {
  LOW: 0,
  MEDIUM: 1,
  HIGH: 2,
  URGENT: 3,
};

const ISSUE_TYPE_RANK: Record<TaskIssueType, number> = {
  TASK: 0,
  FEATURE: 1,
  BUG: 2,
  CHORE: 3,
};

const SORT_LABELS: Record<BoardListSortColumn, MessageKey> = {
  taskKey: 'boardList.key',
  title: 'boardList.title',
  column: 'boardList.column',
  priority: 'boardList.priority',
  assignee: 'boardList.assignee',
  issueType: 'boardList.type',
  storyPoints: 'boardList.points',
  dueDate: 'boardList.due',
};

const PREVIEW_MEDIA = '(min-width: 1280px)';
const STATUS_COLUMN = 'hidden @[34rem]/list:table-cell';
const ASSIGNEE_COLUMN = 'hidden @[20rem]/list:table-cell';
const METADATA_COLUMN = 'hidden @[54rem]/list:table-cell';
const COMPACT_METADATA = 'inline-flex min-w-0 flex-wrap items-center gap-x-3 gap-y-1 @[54rem]/list:hidden';

interface FlattenedRow {
  task: TaskListItem;
  column: BoardListColumnGroup;
  assigneeName: string;
}

function parseTaskKeyOrder(taskKey: string): number | null {
  const match = /^T-(\d+)$/i.exec(taskKey.trim());
  if (!match) return null;
  const parsed = Number.parseInt(match[1], 10);
  return Number.isFinite(parsed) ? parsed : null;
}

function formatDueDate(iso: string | null, locale: string): string {
  if (!iso) return '—';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return '—';
  return new Intl.DateTimeFormat(locale, { day: '2-digit', month: '2-digit', year: 'numeric' }).format(parsed);
}

function isOverdue(task: TaskListItem, column: BoardColumn, nowMs: number): boolean {
  return task.dueDate !== null
    && column.statusCategory !== 'DONE'
    && Date.parse(task.dueDate) < nowMs;
}

export function BoardListView({
  columns,
  membersById,
  gitSummariesByTaskId,
  request,
  currentUserId,
  selectedTaskIds,
  selectionEnabled,
  filtersActive,
  now,
  onToggleTaskSelection,
  onToggleSelectAllVisible,
  onOpenTask,
  onClearFilters,
  onRetryColumn,
  onLoadMoreColumn,
}: BoardListViewProps) {
  const { t } = useI18n();
  const [sortBy, setSortBy] = useState<BoardListSortColumn>('column');
  const [sortDirection, setSortDirection] = useState<SortDirection>('asc');
  const [fallbackNow] = useState(() => new Date());
  const [previewedTaskId, setPreviewedTaskId] = useState<string>();
  const [wideScreen, setWideScreen] = useState(() => window.matchMedia?.(PREVIEW_MEDIA).matches ?? false);
  // Without the preview every column of the table fits.
  const [previewOn, setPreviewOn] = useState(true);
  const desktopPreview = wideScreen && previewOn;
  const selectAllRef = useRef<HTMLInputElement | null>(null);
  const previewTitleRef = useRef<HTMLHeadingElement | null>(null);
  const focusPreviewTitle = useRef(false);
  const previewId = useId();

  useEffect(() => {
    const media = window.matchMedia?.(PREVIEW_MEDIA);
    if (!media) return;
    const updatePreview = () => setWideScreen(media.matches);
    media.addEventListener('change', updatePreview);
    updatePreview();
    return () => media.removeEventListener('change', updatePreview);
  }, []);

  const incompleteColumns = useMemo(
    () => columns.filter((column) => !column.complete || Boolean(column.error)),
    [columns],
  );

  const rows = useMemo<FlattenedRow[]>(() => {
    const list: FlattenedRow[] = [];
    for (const column of columns) {
      for (const task of column.visibleTasks) {
        const assigneeIds = resolveTaskAssigneeIds(task);
        const assigneeName = assigneeIds
          .map((id) => {
            const member = membersById.get(id);
            if (id === currentUserId) {
              return member?.fullName ? t('boardList.me', { fullName: member.fullName }) : t('assignee.me');
            }
            return member?.fullName ?? t('boardList.member', { value: id.slice(0, 8) });
          })
          .join(', ');
        list.push({ task, column, assigneeName });
      }
    }
    return list;
  }, [columns, currentUserId, membersById, t]);

  const sortedRows = useMemo(() => {
    const direction = sortDirection === 'asc' ? 1 : -1;
    const copy = [...rows];
    copy.sort((left, right) => {
      let cmp = 0;
      switch (sortBy) {
        case 'taskKey': {
          const leftNum = parseTaskKeyOrder(left.task.taskKey);
          const rightNum = parseTaskKeyOrder(right.task.taskKey);
          if (leftNum !== null && rightNum !== null) cmp = leftNum - rightNum;
          else cmp = left.task.taskKey.localeCompare(right.task.taskKey, 'vi');
          break;
        }
        case 'title':
          cmp = left.task.title.localeCompare(right.task.title, 'vi');
          break;
        case 'column':
          cmp = left.column.position - right.column.position || left.task.position - right.task.position;
          break;
        case 'priority':
          cmp = PRIORITY_RANK[left.task.priority] - PRIORITY_RANK[right.task.priority];
          break;
        case 'assignee': {
          if (!left.assigneeName && !right.assigneeName) cmp = 0;
          else if (!left.assigneeName) return 1; // Unassigned always sorted last
          else if (!right.assigneeName) return -1;
          else cmp = left.assigneeName.localeCompare(right.assigneeName, 'vi');
          break;
        }
        case 'issueType': {
          const lt = left.task.issueType ?? 'TASK';
          const rt = right.task.issueType ?? 'TASK';
          cmp = ISSUE_TYPE_RANK[lt] - ISSUE_TYPE_RANK[rt];
          break;
        }
        case 'storyPoints': {
          const lp = left.task.storyPoints;
          const rp = right.task.storyPoints;
          if (lp == null && rp == null) cmp = 0;
          else if (lp == null) return 1; // Nulls always sorted last
          else if (rp == null) return -1;
          else cmp = lp - rp;
          break;
        }
        case 'dueDate': {
          const ld = left.task.dueDate ? Date.parse(left.task.dueDate) : Number.NaN;
          const rd = right.task.dueDate ? Date.parse(right.task.dueDate) : Number.NaN;
          const leftEmpty = Number.isNaN(ld);
          const rightEmpty = Number.isNaN(rd);
          if (leftEmpty && rightEmpty) cmp = 0;
          else if (leftEmpty) return 1; // No due date always sorted last
          else if (rightEmpty) return -1;
          else cmp = ld - rd;
          break;
        }
      }
      if (cmp !== 0) return cmp * direction;
      return left.column.position - right.column.position
        || left.task.position - right.task.position
        || left.task.id.localeCompare(right.task.id);
    });
    return copy;
  }, [rows, sortBy, sortDirection]);

  const previewIndex = Math.max(0, sortedRows.findIndex(({ task }) => task.id === previewedTaskId));
  const previewRow = desktopPreview ? sortedRows[previewIndex] : undefined;
  const groupByColumn = desktopPreview && sortBy === 'column';

  useEffect(() => {
    if (focusPreviewTitle.current && previewRow) {
      focusPreviewTitle.current = false;
      previewTitleRef.current?.focus();
    }
  }, [previewRow]);

  const previewTask = (taskId: string) => {
    setPreviewedTaskId(taskId);
    if (previewRow?.task.id === taskId) {
      previewTitleRef.current?.focus();
      return;
    }
    focusPreviewTitle.current = true;
  };

  const visibleTaskIds = useMemo(() => sortedRows.map((row) => row.task.id), [sortedRows]);
  const selectedVisibleCount = useMemo(
    () => visibleTaskIds.filter((id) => selectedTaskIds.has(id)).length,
    [selectedTaskIds, visibleTaskIds],
  );
  const selectableCap = Math.min(visibleTaskIds.length, MAX_BULK_SELECTION);
  const allVisibleSelected = selectableCap > 0 && selectedVisibleCount >= selectableCap;
  const someVisibleSelected = selectedVisibleCount > 0 && !allVisibleSelected;

  useEffect(() => {
    if (selectAllRef.current) {
      selectAllRef.current.indeterminate = someVisibleSelected;
    }
  }, [someVisibleSelected]);

  const toggleSort = (column: BoardListSortColumn) => {
    if (sortBy === column) {
      setSortDirection((current) => (current === 'asc' ? 'desc' : 'asc'));
    } else {
      setSortBy(column);
      setSortDirection('asc');
    }
  };

  const renderSortHeader = (column: BoardListSortColumn, className: string, icon?: ReactNode) => {
    const active = sortBy === column;
    return (
      <th
        scope="col"
        aria-sort={active ? (sortDirection === 'asc' ? 'ascending' : 'descending') : undefined}
        className={clsx('whitespace-nowrap px-2 py-2.5', className)}
      >
        <button
          type="button"
          onClick={() => toggleSort(column)}
          data-testid={`list-sort-${column}`}
          className="inline-flex max-w-full items-center gap-0.5 rounded font-semibold text-slate-600 transition hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          {icon}
          <span className={icon ? 'sr-only' : 'truncate'}>{t(SORT_LABELS[column])}</span>
          {active && (sortDirection === 'asc'
            ? <ChevronUpIcon className="size-3 shrink-0 text-indigo-700" />
            : <ChevronDownIcon className="size-3 shrink-0 text-indigo-700" />)}
        </button>
      </th>
    );
  };

  const nowMs = (now ?? fallbackNow).getTime();

  return (
    <section
      aria-label={t('boardList.taskTable')}
      data-testid="board-list-view"
      className="space-y-3"
    >
      {incompleteColumns.length > 0 && (
        <div
          role="status"
          data-testid="list-view-incomplete-banner"
          className="flex flex-wrap items-center justify-between gap-2.5 rounded-2xl border border-amber-200/90 bg-amber-50/95 px-4 py-3 text-xs text-amber-950"
        >
          <div className="flex min-w-0 items-center gap-2">
            <AlertTriangleIcon className="size-4 shrink-0 text-amber-600" />
            <span className="min-w-0 font-medium">
              {t('boardList.someColumnsAreNotFully')}
            </span>
          </div>
          <div className="flex flex-wrap items-center gap-1.5">
            {incompleteColumns.map((column) => (
              <button
                key={column.id}
                type="button"
                disabled={column.loading}
                onClick={() => (column.error ? onRetryColumn(column.id) : onLoadMoreColumn(column.id))}
                className="inline-flex min-h-7 items-center gap-1 rounded-lg bg-white px-2.5 py-1 text-[11px] font-semibold text-amber-900 ring-1 ring-inset ring-amber-300 transition hover:bg-amber-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500 disabled:opacity-50"
              >
                <RefreshIcon className="size-3" />
                <span>{column.error ? t('boardList.retry', { name: column.name }) : t('boardList.loadMoreOf', { name: column.name })}</span>
              </button>
            ))}
          </div>
        </div>
      )}

      {sortedRows.length === 0 ? (
        <div
          className="rounded-2xl border border-slate-200/90 bg-white px-6 py-12 text-center shadow-2xs"
          data-testid="board-list-empty"
        >
          <p className="text-sm font-semibold text-slate-800">
            {incompleteColumns.length > 0
              ? t('boardList.noMatchingTasksInThe')
              : filtersActive
                ? t('boardList.noTasksMatchTheCurrent')
                : t('boardList.thisBoardHasNoTasks')}
          </p>
          {filtersActive && (
            <button
              type="button"
              onClick={onClearFilters}
              className="mt-3 inline-flex min-h-9 items-center rounded-xl border border-indigo-200 bg-indigo-50 px-3.5 py-1.5 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-100"
            >
              {t('boardCalendar.clearFilters')}
            </button>
          )}
        </div>
      ) : (
        <div className="overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
          <div className="flex flex-wrap items-center justify-between gap-2 border-b border-slate-200 px-3 py-2">
            <p className="text-xs font-semibold text-slate-600">{t('boardList.tasks', { count: sortedRows.length })}</p>
            <div className="flex items-center gap-1.5">
              <label htmlFor={`${previewId}-sort`} className="text-xs font-semibold text-slate-600">{t('boardList.sort')}</label>
              <select
                id={`${previewId}-sort`}
                value={sortBy}
                onChange={(event) => { setSortBy(event.target.value as BoardListSortColumn); setSortDirection('asc'); }}
                className="min-h-8 max-w-36 rounded-lg border border-slate-200 bg-white px-2 text-xs font-semibold text-slate-800 focus-visible:outline-2 focus-visible:outline-indigo-500"
              >
                {Object.entries(SORT_LABELS).map(([column, label]) => <option value={column} key={column}>{t(label)}</option>)}
              </select>
              {wideScreen && (
                <button
                  type="button"
                  aria-pressed={previewOn}
                  data-testid="list-preview-toggle"
                  onClick={() => setPreviewOn((on) => !on)}
                  className="min-h-8 rounded-lg border border-[var(--df-border)] px-2.5 text-xs font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] aria-pressed:bg-[var(--df-tint)] aria-pressed:text-[var(--df-on-tint)]"
                >
                  {t('boardList.preview')}
                </button>
              )}
              <button
                type="button"
                onClick={() => toggleSort(sortBy)}
                aria-label={sortDirection === 'asc' ? t('boardList.switchToDescendingOrder') : t('boardList.switchToAscendingOrder')}
                title={sortDirection === 'asc' ? t('boardList.sortedAscending') : t('boardList.sortedDescending')}
                className="grid size-8 place-items-center rounded-lg border border-slate-200 text-slate-700 hover:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                {sortDirection === 'asc' ? <ChevronUpIcon className="size-4" /> : <ChevronDownIcon className="size-4" />}
              </button>
            </div>
          </div>
          <div className={clsx(previewRow && 'grid grid-cols-[minmax(0,1.6fr)_minmax(320px,1fr)]')}>
            <div className={clsx('@container/list min-w-0', previewRow && 'devflow-scroll max-h-[max(420px,calc(100dvh-235px))] overflow-auto')}>
              <table className="w-full table-fixed text-left text-xs">
                <thead className="sticky top-0 z-10 border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)]">
                  <tr>
                    <th scope="col" className="w-9 px-2.5 py-2.5">
                      <input
                        ref={selectAllRef}
                        type="checkbox"
                        checked={allVisibleSelected}
                        disabled={!selectionEnabled || visibleTaskIds.length === 0}
                        onChange={() => onToggleSelectAllVisible(visibleTaskIds)}
                        aria-label={t('boardList.selectAllVisibleTasks')}
                        data-testid="list-select-all"
                        className="size-4 rounded border-slate-300 accent-indigo-600 disabled:opacity-40"
                      />
                    </th>
                    {renderSortHeader('taskKey', 'w-[4.75rem]')}
                    {renderSortHeader('title', '')}
                    {renderSortHeader('column', groupByColumn ? 'hidden' : clsx(STATUS_COLUMN, 'w-24'))}
                    {renderSortHeader('priority', 'w-10', <PrioritySignalIcon priority="HIGH" />)}
                    {renderSortHeader('assignee', clsx(ASSIGNEE_COLUMN, 'w-10'), <UserIcon className="size-3.5" />)}
                    {renderSortHeader('issueType', clsx(METADATA_COLUMN, 'w-20'))}
                    {renderSortHeader('storyPoints', clsx(METADATA_COLUMN, 'w-16'))}
                    {renderSortHeader('dueDate', clsx(METADATA_COLUMN, 'w-28'))}
                  </tr>
                </thead>
                <tbody className="divide-y divide-slate-200">
                  {sortedRows.map(({ task, column }, index) => {
                    const selected = selectedTaskIds.has(task.id);
                    const previewed = previewRow?.task.id === task.id;
                    const statusMeta = STATUS_CATEGORY_META[column.statusCategory] ?? STATUS_CATEGORY_META.TODO;
                    const overdue = isOverdue(task, column, nowMs);
                    const selectionCapReached = !selected && selectedTaskIds.size >= MAX_BULK_SELECTION;
                    const assigneeIds = resolveTaskAssigneeIds(task);
                    const gitSummary = gitSummariesByTaskId?.get(task.id);
                    const issueType = <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />;
                    const storyPoints = task.storyPoints == null ? null : <StoryPointsBadge storyPoints={task.storyPoints} />;
                    const dueDate = task.dueDate ? (
                      <time
                        dateTime={task.dueDate}
                        className={clsx('tabular-nums inline-flex items-center gap-1 font-semibold', overdue ? 'text-rose-700' : 'text-slate-600')}
                      >
                        <span className="sr-only">{t('boardList.due')}{' '}</span>
                        <CalendarIcon className="size-3 shrink-0" aria-hidden="true" />
                        {formatDueDate(task.dueDate, t('board.numberLocale'))}
                      </time>
                    ) : null;

                    return (
                      <Fragment key={task.id}>
                        {groupByColumn && sortedRows[index - 1]?.column.id !== column.id && (
                          <tr className="bg-slate-50">
                            <th scope="row" colSpan={3} className="px-3 py-2.5">
                              <span className="flex items-center gap-2 font-bold text-slate-800">
                                <span className={clsx('size-2 rounded-full', statusMeta.dot)} aria-hidden="true" />
                                <span className="wrap-anywhere">{column.name}</span>
                                <span className="rounded-full bg-slate-200 px-2 py-0.5 text-[11px] font-semibold tabular-nums text-slate-700">
                                  {column.visibleTasks.length}
                                </span>
                              </span>
                            </th>
                            <td />
                            <td className={ASSIGNEE_COLUMN} />
                            <td colSpan={3} className={METADATA_COLUMN} />
                          </tr>
                        )}
                        <tr
                          data-testid={`board-list-row-${task.id}`}
                          className={clsx(
                            'transition hover:bg-slate-50',
                            selected && 'bg-indigo-50/60',
                            previewed && 'bg-indigo-50 shadow-[inset_3px_0_var(--color-indigo-600)] hover:bg-indigo-50',
                          )}
                        >
                          <td className="px-2.5 py-2">
                            <input
                              type="checkbox"
                              checked={selected}
                              disabled={!selectionEnabled || selectionCapReached}
                              onChange={() => onToggleTaskSelection(task.id)}
                              aria-label={t('boardList.selectTask', { taskKey: task.taskKey })}
                              data-testid={`list-select-${task.id}`}
                              className="size-4 rounded border-slate-300 accent-indigo-600 disabled:opacity-40"
                            />
                          </td>
                          <td className="px-2 py-2 font-mono-code text-[11px] font-semibold text-slate-600">
                            <button
                              type="button"
                              onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                              aria-label={t('boardList.openDetailsOf', { taskKey: task.taskKey })}
                              className="max-w-full truncate rounded align-middle hover:text-indigo-700 hover:underline focus-visible:ring-2 focus-visible:ring-indigo-500"
                            >
                              {task.taskKey}
                            </button>
                          </td>
                          <td className="px-2 py-2">
                            <button
                              type="button"
                              aria-controls={desktopPreview ? previewId : undefined}
                              aria-pressed={desktopPreview ? previewed : undefined}
                              onClick={(event) => desktopPreview ? previewTask(task.id) : onOpenTask(task.id, event.currentTarget)}
                              className="min-h-8 w-full rounded text-left text-sm font-bold leading-snug wrap-anywhere text-slate-950 hover:text-indigo-700 focus-visible:ring-2 focus-visible:ring-indigo-500"
                            >
                              {task.title}
                            </button>
                            <div className="flex flex-wrap items-center gap-1.5 empty:hidden">
                              {!groupByColumn && (
                                <span className="inline-flex max-w-full items-center gap-1.5 font-semibold text-slate-600 @[34rem]/list:hidden">
                                  <span className={clsx('size-1.5 shrink-0 rounded-full', statusMeta.dot)} aria-hidden="true" />
                                  <span className="truncate">{column.name}</span>
                                </span>
                              )}
                              <span className={COMPACT_METADATA}>
                                {issueType}
                                {storyPoints}
                                {dueDate}
                              </span>
                              {(task.blocked || (task.blockedByCount ?? 0) > 0) && <BlockedBadge blockedByCount={task.blockedByCount} />}
                              {(task.checklistTotal ?? 0) > 0 && (
                                <span className="tabular-nums inline-flex items-center gap-1 text-[11px] font-semibold text-slate-600">
                                  <CheckSquareIcon className="size-3" />
                                  {task.checklistCompleted ?? 0}/{task.checklistTotal}
                                </span>
                              )}
                              {gitSummary?.primaryPr && (
                                <span
                                  className="inline-flex items-center gap-0.5 text-[11px] font-semibold text-slate-600"
                                  title={`Pull request #${gitSummary.primaryPr.prNumber}`}
                                >
                                  <GitPullRequestIcon className="size-3" />
                                  <span>#{gitSummary.primaryPr.prNumber}</span>
                                </span>
                              )}
                              {task.labels?.slice(0, 4).map((label) => (
                                <span
                                  key={label.id}
                                  className="inline-flex max-w-full items-center gap-1 rounded-full border border-slate-200 bg-slate-50 px-1.5 py-0.5 text-[10px] font-medium text-slate-700"
                                >
                                  <span className="size-1.5 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                                  <span className="truncate">{label.name}</span>
                                </span>
                              ))}
                            </div>
                          </td>
                          <td className={clsx('px-2 py-2', groupByColumn ? 'hidden' : STATUS_COLUMN)}>
                            <span title={column.name} className="flex items-center gap-1.5 font-semibold text-slate-700">
                              <span className={clsx('size-2 shrink-0 rounded-full', statusMeta.dot)} aria-hidden="true" />
                              <span className="truncate">{column.name}</span>
                            </span>
                          </td>
                          <td className="px-2 py-2">
                            <PriorityBadge priority={task.priority} className="px-1 [&>span]:sr-only" />
                          </td>
                          <td className={clsx(ASSIGNEE_COLUMN, 'px-2 py-2')}>
                            <AssigneeAvatarStack
                              assigneeIds={assigneeIds}
                              membersById={membersById}
                              currentUserId={currentUserId}
                              compact
                            />
                          </td>
                          <td className={clsx('px-2 py-2', METADATA_COLUMN)}>
                            {issueType}
                          </td>
                          <td className={clsx('px-2 py-2', METADATA_COLUMN)}>
                            {storyPoints ?? <span className="text-slate-500">—</span>}
                          </td>
                          <td className={clsx('px-2 py-2', METADATA_COLUMN)}>
                            {dueDate ?? <span className="text-slate-500">—</span>}
                          </td>
                        </tr>
                      </Fragment>
                    );
                  })}
                </tbody>
              </table>
            </div>
            {previewRow && (
              <BoardTaskPreview
                id={previewId}
                titleRef={previewTitleRef}
                task={previewRow.task}
                column={previewRow.column}
                member={(() => {
                  const firstAssigneeId = resolveTaskAssigneeIds(previewRow.task)[0];
                  return firstAssigneeId ? membersById.get(firstAssigneeId) : undefined;
                })()}
                assigneeName={previewRow.assigneeName}
                dueDate={formatDueDate(previewRow.task.dueDate, t('board.numberLocale'))}
                overdue={isOverdue(previewRow.task, previewRow.column, nowMs)}
                gitSummary={gitSummariesByTaskId?.get(previewRow.task.id)}
                request={request}
                previousTaskId={sortedRows[previewIndex - 1]?.task.id}
                nextTaskId={sortedRows[previewIndex + 1]?.task.id}
                onPreviewTask={previewTask}
                onOpenTask={onOpenTask}
              />
            )}
          </div>
        </div>
      )}
    </section>
  );
}
