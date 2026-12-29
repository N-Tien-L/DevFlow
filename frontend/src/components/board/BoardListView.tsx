import { useEffect, useId, useMemo, useRef, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { resolveTaskAssigneeIds } from '../../board/boardValidation';
import type { BoardColumn, TaskIssueType, TaskListItem, TaskPriority, WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import {
  AlertTriangleIcon,
  BanIcon,
  CheckSquareIcon,
  ChevronDownIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  ChevronUpIcon,
  GitPullRequestIcon,
  KanbanIcon,
  RefreshIcon,
  SortIcon,
} from '../common/Icons';
import { ISSUE_TYPE_KEY, PRIORITY_KEY } from '../common/UiPrimitives';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { MAX_BULK_SELECTION } from './BulkActionToolbar';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/messages.vi';

export type BoardListSortColumn =
  | 'taskKey'
  | 'title'
  | 'column'
  | 'priority'
  | 'assignee'
  | 'dueDate'
  | 'issueType'
  | 'storyPoints'
  | 'labels';

export type SortDirection = 'asc' | 'desc';

export interface BoardListColumnGroup extends BoardColumn {
  visibleTasks: TaskListItem[];
}

interface BoardListViewProps {
  columns: readonly BoardListColumnGroup[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  gitSummariesByTaskId?: ReadonlyMap<string, TaskGitSummary>;
  currentUserId?: string;
  selectedTaskIds: ReadonlySet<string>;
  selectionEnabled: boolean;
  filtersActive: boolean;
  /** Changes with the filters, so that the table goes back to its first page. */
  filterKey?: string;
  now?: Date;
  /** The search field of the board, which stands in the head of the table. */
  search?: ReactNode;
  /** The actions for the selected tasks. */
  bulkActions?: ReactNode;
  onToggleTaskSelection: (taskId: string) => void;
  onToggleSelectAllVisible: (visibleTaskIds: string[]) => void;
  onClearSelection?: () => void;
  /** `taskOrder` holds the tasks of all pages in the order of the table. */
  onOpenTask: (taskId: string, trigger: HTMLElement | null, taskOrder: string[]) => void;
  /** Called with the current rows whenever sorting, filters or other people change them. */
  onOrderChange?: (taskOrder: string[]) => void;
  onClearFilters: () => void;
  onRetryColumn: (columnId: string) => void;
  onLoadMoreColumn: (columnId: string) => void;
}

// The first press on the header puts the urgent tasks on top.
const PRIORITY_RANK: Record<TaskPriority, number> = {
  URGENT: 0,
  HIGH: 1,
  MEDIUM: 2,
  LOW: 3,
};

const ISSUE_TYPE_RANK: Record<TaskIssueType, number> = {
  TASK: 0,
  FEATURE: 1,
  BUG: 2,
  CHORE: 3,
};

const COLUMNS = ['taskKey', 'title', 'column', 'priority', 'assignee', 'dueDate', 'issueType', 'storyPoints', 'labels'] as const;
const COLUMN_LABEL: Record<BoardListSortColumn, MessageKey> = {
  taskKey: 'boardList.key',
  title: 'boardList.headTask',
  column: 'boardList.headStatus',
  priority: 'boardList.priority',
  assignee: 'boardList.headAssignee',
  issueType: 'boardList.type',
  storyPoints: 'boardList.points',
  dueDate: 'boardList.due',
  labels: 'boardList.labels',
};
const FIXED_COLUMNS: readonly BoardListSortColumn[] = ['taskKey', 'title'];
const PAGE_SIZES = [5, 10, 20];
const SETTINGS_KEY = 'devflow.board-list';

/** The table is set up once per browser, not once per board. */
function readSettings(): { pageSize: number; hidden: BoardListSortColumn[] } {
  try {
    const saved = JSON.parse(window.localStorage.getItem(SETTINGS_KEY) ?? '{}') as { pageSize?: unknown; hidden?: unknown };
    return {
      pageSize: PAGE_SIZES.find((size) => size === saved.pageSize) ?? 5,
      hidden: Array.isArray(saved.hidden) ? COLUMNS.filter((column) => !FIXED_COLUMNS.includes(column) && (saved.hidden as unknown[]).includes(column)) : [],
    };
  } catch {
    return { pageSize: 5, hidden: [] };
  }
}

const CELL = 'h-11 border-b border-[var(--df-border)] bg-[var(--df-surface)] py-1.5 group-hover/row:bg-[var(--df-surface-subtle)] group-data-[selected]/row:bg-[var(--df-tint)]';
const PINNED = {
  select: 'sticky left-0 z-10 w-11 min-w-11 pl-3 pr-0',
  taskKey: 'sticky left-11 z-10 w-16 min-w-16 px-2',
  title: 'min-w-44 px-2 sm:min-w-56 sm:px-3',
} as const;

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

function isOverdue(task: TaskListItem, column: BoardColumn, nowMs: number): boolean {
  return task.dueDate !== null
    && column.statusCategory !== 'DONE'
    && Date.parse(task.dueDate) < nowMs;
}

export function BoardListView({
  columns,
  membersById,
  gitSummariesByTaskId,
  currentUserId,
  selectedTaskIds,
  selectionEnabled,
  filtersActive,
  filterKey,
  now,
  search,
  bulkActions,
  onToggleTaskSelection,
  onToggleSelectAllVisible,
  onClearSelection,
  onOpenTask,
  onOrderChange,
  onClearFilters,
  onRetryColumn,
  onLoadMoreColumn,
}: BoardListViewProps) {
  const { t } = useI18n();
  const locale = t('board.numberLocale');
  // Without a choice the tasks stand as on the board.
  const [sortBy, setSortBy] = useState<BoardListSortColumn | null>(null);
  const [sortDirection, setSortDirection] = useState<SortDirection>('asc');
  const [settings, setSettings] = useState(readSettings);
  const [wantedPage, setWantedPage] = useState(0);
  const [pagedFilterKey, setPagedFilterKey] = useState(filterKey);
  if (pagedFilterKey !== filterKey) {
    setPagedFilterKey(filterKey);
    setWantedPage(0);
  }
  const [fallbackNow] = useState(() => new Date());
  const selectAllRef = useRef<HTMLInputElement | null>(null);
  const pageSizeId = useId();
  const { pageSize, hidden } = settings;

  const changeSettings = (next: Partial<typeof settings>) => {
    const merged = { ...settings, ...next };
    setSettings(merged);
    try { window.localStorage.setItem(SETTINGS_KEY, JSON.stringify(merged)); } catch { /* The choice lasts until the page closes. */ }
  };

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
    if (!sortBy) return rows;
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
        case 'labels': {
          const ll = left.task.labels?.[0]?.name;
          const rl = right.task.labels?.[0]?.name;
          if (!ll && !rl) cmp = 0;
          else if (!ll) return 1; // No label always sorted last
          else if (!rl) return -1;
          else cmp = ll.localeCompare(rl, 'vi');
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

  useEffect(() => onOrderChange?.(sortedRows.map((row) => row.task.id)), [onOrderChange, sortedRows]);

  const pageCount = Math.max(1, Math.ceil(sortedRows.length / pageSize));
  const page = Math.min(wantedPage, pageCount - 1);
  const pageRows = sortedRows.slice(page * pageSize, (page + 1) * pageSize);
  const pageTaskIds = pageRows.map(({ task }) => task.id);
  const selectedOnPage = pageTaskIds.filter((id) => selectedTaskIds.has(id)).length;
  const allOnPageSelected = pageRows.length > 0 && selectedOnPage === pageRows.length;
  const someOnPageSelected = selectedOnPage > 0 && !allOnPageSelected;
  const total = columns.reduce((sum, column) => sum + Math.max(column.totalElements, column.tasks.length), 0);
  const shown = COLUMNS.filter((column) => !hidden.includes(column));
  const nowMs = (now ?? fallbackNow).getTime();
  const formatDate = (iso: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium' }).format(new Date(iso));

  useEffect(() => {
    if (selectAllRef.current) selectAllRef.current.indeterminate = someOnPageSelected;
  }, [someOnPageSelected]);

  const toggleSort = (column: BoardListSortColumn) => {
    setWantedPage(0);
    if (sortBy !== column) {
      setSortBy(column);
      setSortDirection('asc');
    } else if (sortDirection === 'asc') {
      setSortDirection('desc');
    } else {
      setSortBy(null);
      setSortDirection('asc');
    }
  };

  const cell = (name: BoardListSortColumn, { task, column, assigneeName }: FlattenedRow): ReactNode => {
    switch (name) {
      case 'taskKey':
        return <span className="font-mono-code whitespace-nowrap text-xs">{task.taskKey}</span>;
      case 'title': {
        const pullRequest = gitSummariesByTaskId?.get(task.id)?.primaryPr;
        const blocked = task.blocked || (task.blockedByCount ?? 0) > 0;
        const blockedText = t('ui.blockedBy', { count: Math.max(1, task.blockedByCount ?? 0) });
        return (
          <span className="flex flex-wrap items-center gap-x-2 gap-y-1">
            <button
              type="button"
              onClick={(event) => onOpenTask(task.id, event.currentTarget, sortedRows.map((row) => row.task.id))}
              className="rounded-sm text-left font-medium underline-offset-4 wrap-anywhere hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
            >
              {task.title}
            </button>
            {blocked && (
              <span data-testid="task-blocked-badge" title={blockedText} className="text-rose-700">
                <BanIcon className="size-3.5" /><span className="sr-only">{blockedText}</span>
              </span>
            )}
            {(task.checklistTotal ?? 0) > 0 && (
              <span title={t('boardList.checklist')} className="tabular-nums inline-flex items-center gap-1 text-[11px] text-[var(--df-ink-secondary)]">
                <CheckSquareIcon className="size-3" />{task.checklistCompleted ?? 0}/{task.checklistTotal}
              </span>
            )}
            {pullRequest && (
              <span title={`Pull request #${pullRequest.prNumber}`} className="tabular-nums inline-flex items-center gap-0.5 text-[11px] text-[var(--df-ink-secondary)]">
                <GitPullRequestIcon className="size-3" />#{pullRequest.prNumber}
              </span>
            )}
          </span>
        );
      }
      case 'column':
        return <span className="inline-block max-w-40 truncate align-middle rounded-md bg-[var(--df-surface-subtle)] px-2 py-1 text-xs font-medium" title={column.name}>{column.name}</span>;
      case 'priority':
        return (
          <span className="inline-flex items-center gap-1.5 whitespace-nowrap text-xs font-medium">
            <span aria-hidden="true" className={clsx('h-2.5 w-0.5 rounded-full',
              task.priority === 'URGENT' ? 'bg-rose-600' : task.priority === 'HIGH' ? 'bg-[var(--df-brand)]'
                : task.priority === 'MEDIUM' ? 'bg-amber-600' : 'bg-[var(--df-ink-muted)]')} />
            {t(PRIORITY_KEY[task.priority])}
          </span>
        );
      case 'assignee': {
        const ids = resolveTaskAssigneeIds(task);
        if (ids.length === 0) return <span className="text-xs text-[var(--df-ink-muted)]">{t('assignee.unassigned')}</span>;
        if (ids.length === 1) return <span className="block max-w-44 truncate text-xs" title={assigneeName}>{assigneeName}</span>;
        return <AssigneeAvatarStack assigneeIds={ids} membersById={membersById} currentUserId={currentUserId} compact />;
      }
      case 'dueDate':
        if (!task.dueDate || Number.isNaN(Date.parse(task.dueDate))) return <span className="whitespace-nowrap text-xs text-[var(--df-ink-muted)]">{t('taskCard.noDueDate')}</span>;
        return (
          <time dateTime={task.dueDate} className={clsx('whitespace-nowrap text-xs', isOverdue(task, column, nowMs) ? 'text-rose-700' : 'text-[var(--df-ink-secondary)]')}>
            {formatDate(task.dueDate)}
            {isOverdue(task, column, nowMs) && <span className="sr-only">{t('boardCalendar.overdue')}</span>}
          </time>
        );
      case 'issueType':
        return <span data-issue-type={task.issueType ?? 'TASK'} className="whitespace-nowrap text-xs">{t(ISSUE_TYPE_KEY[task.issueType ?? 'TASK'])}</span>;
      case 'storyPoints':
        return <span className="tabular-nums text-xs">{task.storyPoints ?? '—'}</span>;
      case 'labels':
        if (!task.labels?.length) return <span className="text-xs text-[var(--df-ink-muted)]">—</span>;
        return (
          <span className="flex gap-1.5" title={task.labels.map((label) => label.name).join(', ')}>
            {task.labels.slice(0, 2).map((label) => (
              <span key={label.id} className="font-mono-code inline-flex max-w-28 items-center gap-1 text-xs text-[var(--df-ink-secondary)]">
                <span className="size-1.5 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                <span className="truncate">{label.name}</span>
              </span>
            ))}
            {task.labels.length > 2 && <span className="tabular-nums text-xs text-[var(--df-ink-secondary)]">+{task.labels.length - 2}</span>}
          </span>
        );
    }
  };

  return (
    <section
      aria-label={t('boardList.taskTable')}
      data-testid="board-list-view"
      className="min-w-0 overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]"
    >
      <div className="space-y-2 border-b border-[var(--df-border)] p-3 sm:p-4">
        <div className="flex flex-wrap items-center gap-2">
          <div className="w-full sm:mr-auto sm:max-w-xs">{search}</div>
          {filtersActive && <button type="button" className={QUIET_BUTTON} onClick={onClearFilters}>{t('boardCalendar.clearFilters')}</button>}
          {selectedTaskIds.size > 0 && onClearSelection && (
            <button type="button" className={QUIET_BUTTON} onClick={onClearSelection}>{t('bulkActionToolbar.clearSelection')}</button>
          )}
          <ColumnMenu hidden={hidden} onChange={(next) => {
            if (sortBy && next.includes(sortBy)) setSortBy(null);
            changeSettings({ hidden: next });
          }} />
        </div>
        {bulkActions}
        {incompleteColumns.length > 0 && (
          <div
            role="status"
            data-testid="list-view-incomplete-banner"
            className="flex flex-wrap items-center justify-between gap-2.5 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-950"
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
                  className="df-tool"
                >
                  <RefreshIcon className="size-3" />
                  <span>{column.error ? t('boardList.retry', { name: column.name }) : t('boardList.loadMoreOf', { name: column.name })}</span>
                </button>
              ))}
            </div>
          </div>
        )}

        <p role="status" className="tabular-nums text-xs text-[var(--df-ink-secondary)]">
          {t('boardList.summary', { visible: sortedRows.length, total, onPage: selectedOnPage, selected: selectedTaskIds.size })}
        </p>
      </div>

      <p className="px-3 py-2 text-xs text-[var(--df-ink-secondary)] sm:hidden">{t('boardList.swipe')}</p>
      <div role="region" aria-label={t('boardList.scrollRegion')} tabIndex={0}
        className="devflow-scroll relative overflow-x-auto focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--df-brand)]">
        <table className="w-full border-separate border-spacing-0 text-left text-sm">
          <caption className="sr-only">{t('boardList.taskTable')}</caption>
          <thead>
            <tr>
              <th scope="col" className={clsx(HEAD, PINNED.select)}>
                <input
                  ref={selectAllRef}
                  type="checkbox"
                  checked={allOnPageSelected}
                  disabled={!selectionEnabled || pageRows.length === 0}
                  onChange={() => onToggleSelectAllVisible(pageTaskIds)}
                  aria-label={t('boardList.selectPage')}
                  data-testid="list-select-all"
                  className={CHECKBOX}
                />
              </th>
              {shown.map((column) => {
                const active = sortBy === column;
                const Icon = !active ? SortIcon : sortDirection === 'asc' ? ChevronUpIcon : ChevronDownIcon;
                return (
                  <th key={column} scope="col" aria-sort={active ? (sortDirection === 'asc' ? 'ascending' : 'descending') : undefined}
                    className={clsx(HEAD, column in PINNED ? PINNED[column as keyof typeof PINNED] : 'px-3')}>
                    <button type="button" onClick={() => toggleSort(column)} data-testid={`list-sort-${column}`}
                      className="inline-flex min-h-8 items-center gap-1 whitespace-nowrap rounded-sm font-medium hover:text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                      {t(COLUMN_LABEL[column])}
                      <Icon className={clsx('size-3.5', !active && 'opacity-60')} />
                    </button>
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {pageRows.length === 0 && (
              <tr>
                <td colSpan={shown.length + 1} data-testid="board-list-empty" className="h-24 px-3 text-sm text-[var(--df-ink-secondary)]">
                  {incompleteColumns.length > 0
                    ? t('boardList.noMatchingTasksInThe')
                    : filtersActive
                      ? t('boardList.noTasksMatchTheCurrent')
                      : t('boardList.thisBoardHasNoTasks')}
                </td>
              </tr>
            )}
            {pageRows.map((row) => {
              const { task } = row;
              const selected = selectedTaskIds.has(task.id);
              return (
                <tr key={task.id} data-testid={`board-list-row-${task.id}`} data-selected={selected ? '' : undefined} className="group/row">
                  <td className={clsx(CELL, PINNED.select)}>
                    <input
                      type="checkbox"
                      checked={selected}
                      disabled={!selectionEnabled || (!selected && selectedTaskIds.size >= MAX_BULK_SELECTION)}
                      onChange={() => onToggleTaskSelection(task.id)}
                      aria-label={t('boardList.selectTask', { taskKey: task.taskKey })}
                      data-testid={`list-select-${task.id}`}
                      className={CHECKBOX}
                    />
                  </td>
                  {shown.map((column) => (
                    <td key={column} className={clsx(CELL, column in PINNED ? PINNED[column as keyof typeof PINNED] : 'px-3')}>{cell(column, row)}</td>
                  ))}
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2 p-3 text-xs text-[var(--df-ink-secondary)] sm:px-4">
        <span className="flex items-center gap-2">
          <label htmlFor={pageSizeId}>{t('boardList.rowsPerPage')}</label>
          <select id={pageSizeId} data-testid="list-page-size" value={pageSize} className="df-field min-h-8 bg-[var(--df-surface)] text-[var(--df-ink)] pointer-coarse:min-h-11"
            onChange={(event) => { changeSettings({ pageSize: Number(event.target.value) }); setWantedPage(0); }}>
            {PAGE_SIZES.map((size) => <option key={size} value={size}>{size}</option>)}
          </select>
        </span>
        <nav aria-label={t('boardList.pagination')} className="flex items-center gap-2">
          <button type="button" className="df-tool" aria-label={t('boardList.previousPage')} disabled={page === 0} onClick={() => setWantedPage(page - 1)}>
            <ChevronLeftIcon className="size-4" />
          </button>
          <span aria-live="polite" className="tabular-nums">{t('boardList.pageOf', { page: page + 1, pages: pageCount })}</span>
          <button type="button" className="df-tool" aria-label={t('board.nextPage')} disabled={page + 1 >= pageCount} onClick={() => setWantedPage(page + 1)}>
            <ChevronRightIcon className="size-4" />
          </button>
        </nav>
      </div>
    </section>
  );
}

const HEAD = 'border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)] py-1 text-xs text-[var(--df-ink-secondary)]';
const CHECKBOX = 'block size-5 accent-[var(--df-brand)] disabled:opacity-40';
const QUIET_BUTTON = 'min-h-8 rounded-md px-2.5 text-[13px] font-medium hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11';

function ColumnMenu({ hidden, onChange }: { hidden: BoardListSortColumn[]; onChange(hidden: BoardListSortColumn[]): void }) {
  const { t } = useI18n();
  const [open, setOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();

  useEffect(() => {
    if (!open) return undefined;
    const close = (event: PointerEvent) => {
      if (event.target instanceof Node && !containerRef.current?.contains(event.target)) setOpen(false);
    };
    document.addEventListener('pointerdown', close);
    return () => document.removeEventListener('pointerdown', close);
  }, [open]);

  return (
    <div ref={containerRef} className="relative"
      onBlur={(event) => { if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) setOpen(false); }}
      onKeyDown={(event) => {
        if (!open || event.key !== 'Escape') return;
        event.preventDefault();
        event.stopPropagation();
        setOpen(false);
        triggerRef.current?.focus();
      }}>
      <button ref={triggerRef} type="button" data-testid="list-columns" className="df-tool" aria-expanded={open} aria-controls={panelId} onClick={() => setOpen((current) => !current)}>
        <KanbanIcon className="size-3.5" />
        {t('boardList.visibleColumns')}
      </button>
      {open && (
        <div id={panelId} role="group" aria-label={t('boardList.visibleColumns')}
          className="absolute right-0 z-30 mt-1 w-56 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-1 text-sm shadow-lg max-sm:left-0 max-sm:right-auto">
          {COLUMNS.filter((column) => !FIXED_COLUMNS.includes(column)).map((column) => (
            <label key={column} className="flex min-h-8 cursor-pointer items-center gap-2 rounded-md px-2 hover:bg-[var(--df-surface-subtle)] pointer-coarse:min-h-11">
              <input type="checkbox" checked={!hidden.includes(column)} className="size-4 accent-[var(--df-brand)]"
                onChange={(event) => onChange(event.target.checked ? hidden.filter((item) => item !== column) : [...hidden, column])} />
              {t(COLUMN_LABEL[column])}
            </label>
          ))}
          <button type="button" disabled={hidden.length === 0} onClick={() => onChange([])}
            className="mt-1 min-h-8 w-full rounded-b-md border-t border-[var(--df-border)] px-2 text-left hover:bg-[var(--df-surface-subtle)] disabled:opacity-50 pointer-coarse:min-h-11">
            {t('boardList.restoreColumns')}
          </button>
        </div>
      )}
    </div>
  );
}
