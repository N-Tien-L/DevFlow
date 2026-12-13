import { useEffect, useMemo, useRef, useState } from 'react';
import clsx from 'clsx';
import type { BoardColumn, TaskIssueType, TaskListItem, TaskPriority, WorkspaceMember } from '../../types/board';
import {
  AlertTriangleIcon,
  CalendarIcon,
  CheckSquareIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  RefreshIcon,
} from '../common/Icons';
import {
  BlockedBadge,
  IssueTypeBadge,
  PriorityBadge,
  STATUS_CATEGORY_META,
  StoryPointsBadge,
} from '../common/UiPrimitives';
import { MAX_BULK_SELECTION } from './BulkActionToolbar';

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
  currentUserId?: string;
  selectedTaskIds: ReadonlySet<string>;
  selectionEnabled: boolean;
  filtersActive: boolean;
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

interface FlattenedRow {
  task: TaskListItem;
  column: BoardColumn;
  assigneeName: string;
}

function parseTaskKeyOrder(taskKey: string): number | null {
  const match = /^T-(\d+)$/i.exec(taskKey.trim());
  if (!match) return null;
  const parsed = Number.parseInt(match[1], 10);
  return Number.isFinite(parsed) ? parsed : null;
}

function formatDueDate(iso: string | null): string {
  if (!iso) return '—';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return '—';
  return new Intl.DateTimeFormat('vi-VN', { day: '2-digit', month: '2-digit', year: 'numeric' }).format(parsed);
}

export function BoardListView({
  columns,
  membersById,
  currentUserId,
  selectedTaskIds,
  selectionEnabled,
  filtersActive,
  onToggleTaskSelection,
  onToggleSelectAllVisible,
  onOpenTask,
  onClearFilters,
  onRetryColumn,
  onLoadMoreColumn,
}: BoardListViewProps) {
  const [sortBy, setSortBy] = useState<BoardListSortColumn>('column');
  const [sortDirection, setSortDirection] = useState<SortDirection>('asc');
  const selectAllRef = useRef<HTMLInputElement | null>(null);

  const incompleteColumns = useMemo(
    () => columns.filter((column) => !column.complete || Boolean(column.error)),
    [columns],
  );

  const rows = useMemo<FlattenedRow[]>(() => {
    const list: FlattenedRow[] = [];
    for (const column of columns) {
      for (const task of column.visibleTasks) {
        const member = task.assigneeId ? membersById.get(task.assigneeId) : undefined;
        const assigneeName = !task.assigneeId
          ? ''
          : task.assigneeId === currentUserId
            ? (member?.fullName ? `${member.fullName} (Tôi)` : 'Tôi')
            : (member?.fullName ?? `Thành viên ${task.assigneeId.slice(0, 8)}`);
        list.push({ task, column, assigneeName });
      }
    }
    return list;
  }, [columns, currentUserId, membersById]);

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

  const visibleTaskIds = useMemo(() => sortedRows.map((row) => row.task.id), [sortedRows]);
  const selectableVisibleIds = useMemo(
    () => visibleTaskIds.slice(0, MAX_BULK_SELECTION),
    [visibleTaskIds],
  );
  const selectedVisibleCount = useMemo(
    () => selectableVisibleIds.filter((id) => selectedTaskIds.has(id)).length,
    [selectableVisibleIds, selectedTaskIds],
  );
  const allVisibleSelected = selectableVisibleIds.length > 0 && selectedVisibleCount === selectableVisibleIds.length;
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

  const renderSortButton = (column: BoardListSortColumn, label: string) => {
    const active = sortBy === column;
    return (
      <button
        type="button"
        onClick={() => toggleSort(column)}
        data-testid={`list-sort-${column}`}
        className="inline-flex items-center gap-1 font-semibold text-slate-600 transition hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
      >
        <span>{label}</span>
        {active ? (
          sortDirection === 'asc' ? (
            <ChevronUpIcon className="size-3.5 text-indigo-600" />
          ) : (
            <ChevronDownIcon className="size-3.5 text-indigo-600" />
          )
        ) : (
          <ChevronDownIcon className="size-3.5 opacity-30" />
        )}
      </button>
    );
  };

  const nowMs = Date.now();

  return (
    <section
      aria-label="Danh sách công việc dạng bảng"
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
              Một số cột chưa tải đầy đủ dữ liệu nên kết quả bảng có thể chưa trọn vẹn.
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
                <span>{column.error ? `Thử lại ${column.name}` : `Tải tiếp ${column.name}`}</span>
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
              ? 'Chưa tìm thấy công việc phù hợp trong phần dữ liệu đã tải.'
              : filtersActive
                ? 'Không có công việc nào khớp bộ lọc hiện tại.'
                : 'Bảng này chưa có công việc nào.'}
          </p>
          {filtersActive && (
            <button
              type="button"
              onClick={onClearFilters}
              className="mt-3 inline-flex min-h-9 items-center rounded-xl border border-indigo-200 bg-indigo-50 px-3.5 py-1.5 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-100"
            >
              Xóa bộ lọc
            </button>
          )}
        </div>
      ) : (
        <div className="overflow-x-auto rounded-2xl border border-slate-200/90 bg-white shadow-[0_1px_2px_rgba(15,23,42,0.04)]">
          <table className="min-w-full divide-y divide-slate-200 text-left text-xs">
            <thead className="bg-slate-50/90">
              <tr>
                <th scope="col" className="w-10 px-3 py-2.5">
                  <input
                    ref={selectAllRef}
                    type="checkbox"
                    checked={allVisibleSelected}
                    disabled={!selectionEnabled || selectableVisibleIds.length === 0}
                    onChange={() => onToggleSelectAllVisible(selectableVisibleIds)}
                    aria-label="Chọn tất cả công việc hiển thị"
                    data-testid="list-select-all"
                    className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500 disabled:opacity-40"
                  />
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'taskKey' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('taskKey', 'Mã')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'title' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="min-w-[240px] px-3 py-2.5"
                >
                  {renderSortButton('title', 'Tiêu đề')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'column' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('column', 'Cột')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'priority' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('priority', 'Ưu tiên')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'assignee' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('assignee', 'Người phụ trách')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'issueType' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('issueType', 'Loại')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'storyPoints' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('storyPoints', 'Điểm')}
                </th>
                <th
                  scope="col"
                  aria-sort={sortBy === 'dueDate' ? (sortDirection === 'asc' ? 'ascending' : 'descending') : 'none'}
                  className="whitespace-nowrap px-3 py-2.5"
                >
                  {renderSortButton('dueDate', 'Hạn')}
                </th>
              </tr>
            </thead>
            <tbody className="divide-y divide-slate-100">
              {sortedRows.map(({ task, column, assigneeName }) => {
                const selected = selectedTaskIds.has(task.id);
                const statusMeta = STATUS_CATEGORY_META[column.statusCategory] ?? STATUS_CATEGORY_META.TODO;
                const dueTimestamp = task.dueDate ? Date.parse(task.dueDate) : Number.NaN;
                const isOverdue = !Number.isNaN(dueTimestamp)
                  && column.statusCategory !== 'DONE'
                  && dueTimestamp < nowMs;
                const selectionCapReached = !selected && selectedTaskIds.size >= MAX_BULK_SELECTION;

                return (
                  <tr
                    key={task.id}
                    data-testid={`board-list-row-${task.id}`}
                    className={clsx(
                      'transition hover:bg-slate-50/90',
                      selected && 'bg-indigo-50/60 hover:bg-indigo-50/80',
                    )}
                  >
                    <td className="px-3 py-2.5">
                      <input
                        type="checkbox"
                        checked={selected}
                        disabled={!selectionEnabled || selectionCapReached}
                        onChange={() => onToggleTaskSelection(task.id)}
                        aria-label={`Chọn công việc ${task.taskKey}`}
                        data-testid={`list-select-${task.id}`}
                        className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500 disabled:opacity-40"
                      />
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5 font-mono text-[11px] font-semibold text-slate-500">
                      <button
                        type="button"
                        onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                        className="hover:text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      >
                        {task.taskKey}
                      </button>
                    </td>
                    <td className="px-3 py-2.5">
                      <div className="flex flex-wrap items-center gap-1.5">
                        <button
                          type="button"
                          onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                          className="text-left font-semibold text-slate-900 hover:text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                        >
                          {task.title}
                        </button>
                        {(task.blocked || (task.blockedByCount ?? 0) > 0) && (
                          <BlockedBadge blockedByCount={task.blockedByCount} />
                        )}
                        {(task.checklistTotal ?? 0) > 0 && (
                          <span className="tabular-nums inline-flex items-center gap-0.5 rounded bg-slate-100 px-1.5 py-0.5 text-[10px] font-semibold text-slate-600">
                            <CheckSquareIcon className="size-3 text-slate-400" />
                            <span>{task.checklistCompleted ?? 0}/{task.checklistTotal}</span>
                          </span>
                        )}
                      </div>
                      {task.labels && task.labels.length > 0 && (
                        <div className="mt-1 flex flex-wrap gap-1">
                          {task.labels.slice(0, 4).map((label) => (
                            <span
                              key={label.id}
                              className="inline-flex items-center gap-1 rounded-full border border-slate-200 bg-slate-50 px-2 py-0.25 text-[10px] font-medium text-slate-700"
                            >
                              <span className="size-1.5 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                              <span className="max-w-[110px] truncate">{label.name}</span>
                            </span>
                          ))}
                        </div>
                      )}
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <span className="inline-flex items-center gap-1.5 rounded-full bg-slate-100 px-2.5 py-0.5 text-[11px] font-semibold text-slate-700">
                        <span className={clsx('size-2 rounded-full', statusMeta.dot)} aria-hidden="true" />
                        <span>{column.name}</span>
                      </span>
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <PriorityBadge priority={task.priority} />
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5 text-slate-700">
                      {assigneeName || <span className="text-slate-400">Chưa giao</span>}
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      {task.storyPoints != null
                        ? <StoryPointsBadge storyPoints={task.storyPoints} />
                        : <span className="text-slate-400">—</span>}
                    </td>
                    <td className="whitespace-nowrap px-3 py-2.5">
                      {task.dueDate ? (
                        <span
                          className={clsx(
                            'tabular-nums inline-flex items-center gap-1 font-medium',
                            isOverdue ? 'text-rose-700' : 'text-slate-600',
                          )}
                        >
                          <CalendarIcon className="size-3" />
                          <span>{formatDueDate(task.dueDate)}</span>
                        </span>
                      ) : (
                        <span className="text-slate-400">—</span>
                      )}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
    </section>
  );
}
