import { useSortable } from '@dnd-kit/react/sortable';
import clsx from 'clsx';
import { Fragment } from 'react';
import type { BoardColumn, ColumnStatusCategory, TaskListItem, WorkspaceMember } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import type { RiskLabel } from '../../types/risk';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  EditPencilIcon,
  GripVerticalIcon,
  PlusIcon,
  RefreshIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { resolveTaskAssigneeIds } from '../../board/boardValidation';
import { TaskCard } from './TaskCard';
import { useI18n } from '../../i18n/I18nProvider';

const COLUMN_DOT: Record<ColumnStatusCategory, string> = {
  TODO: 'var(--chart-1)', IN_PROGRESS: 'var(--chart-2)', IN_REVIEW: 'var(--chart-3)', DONE: 'var(--chart-4)',
};

export interface BoardColumnViewProps {
  column: BoardColumn;
  visibleTasks: TaskListItem[];
  availableColumns: BoardColumn[];
  membersById: ReadonlyMap<string, WorkspaceMember>;
  gitSummariesByTaskId?: ReadonlyMap<string, TaskGitSummary>;
  riskLabelsByTaskId?: ReadonlyMap<string, RiskLabel>;
  currentUserId?: string;
  index: number;
  /** Set while a dragged card would land in this column: before the named card, or at the end. */
  landing?: { height: number; beforeTaskId?: string };
  activeFilters: boolean;
  canReorder: boolean;
  canMoveCards: boolean;
  onMoveTask(taskId: string, destinationColumnId: string): void;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
  onClearFilters(): void;
  onRetry(): void;
  onLoadMore(): void;
  /** Active-board members can edit/delete the column and add tasks from the lane footer. */
  canManage?: boolean;
  /** A move is being saved: the column keeps its buttons, but they wait. */
  saving?: boolean;
  onAddTask?(columnId: string): void;
  onEditColumn?(column: BoardColumn): void;
}

export function BoardColumnView({
  column,
  visibleTasks,
  availableColumns,
  membersById,
  gitSummariesByTaskId,
  riskLabelsByTaskId,
  currentUserId,
  index,
  landing,
  activeFilters,
  canReorder,
  canMoveCards,
  onMoveTask,
  onOpenTask,
  onClearFilters,
  onRetry,
  onLoadMore,
  canManage = false,
  saving = false,
  onAddTask,
  onEditColumn,
}: BoardColumnViewProps) {
  const { t } = useI18n();
  const { ref, handleRef, isDragging, isDropTarget } = useSortable({
    id: `column:${column.id}`,
    index,
    type: 'column',
    accept: 'column',
    group: 'board-columns',
    disabled: !canReorder,
    data: { kind: 'column', columnId: column.id },
  });

  const remaining = Math.max(0, column.totalElements - column.tasks.length);
  const activeCount = column.complete ? column.tasks.length : column.totalElements;
  const wipLimit = column.wipLimit ?? null;
  const wipExceeded = wipLimit !== null && activeCount > wipLimit;
  const countLabel = activeFilters
    ? `${visibleTasks.length}/${column.tasks.length}`
    : column.complete
      ? String(column.totalElements)
      : `${column.tasks.length}/${column.totalElements}`;

  const dropSlot = landing && (
    <div data-drop-slot aria-hidden="true" className="shrink-0 rounded-lg bg-neutral-500/20 dark:bg-neutral-400/25" style={{ height: landing.height }} />
  );

  return (
    <section
      ref={ref}
      data-column-id={column.id}
      data-wip-exceeded={wipExceeded ? 'true' : undefined}
      className={clsx(
        'group/column relative flex min-h-44 min-w-0 snap-start flex-col rounded-xl border bg-[var(--df-surface-subtle)]/60 p-2.5',
        isDragging && 'opacity-50',
        landing
          ? 'border-transparent ring-2 ring-[var(--df-brand)]'
          : isDropTarget
            ? 'border-indigo-400 ring-2 ring-indigo-500/20'
            : wipExceeded
              ? 'border-amber-300/95 ring-1 ring-amber-300/50'
              : 'border-[var(--df-border)]',
      )}
      aria-label={t('boardColumn.column', { name: column.name })}
    >
      <header className="relative flex items-center gap-2 px-1.5 pb-3 pt-0.5">
        <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: COLUMN_DOT[column.statusCategory] ?? COLUMN_DOT.TODO }} aria-hidden="true" />
        <div className="min-w-0 flex-1">
          <h2 className="truncate text-sm font-bold" title={column.name}>
            {column.name}
          </h2>
          {!column.complete && !column.loading && !column.error && (
            <p className="mt-0.5 text-[11px] font-medium text-amber-800">
              {t('boardColumn.loadedDragAndDropPaused', { count: column.tasks.length, totalElements: column.totalElements })}
            </p>
          )}
        </div>

        {(wipLimit === null || activeFilters) && (
          <span
            className="tabular-nums shrink-0 text-xs font-semibold text-[var(--df-ink-muted)]"
            title={activeFilters ? t('boardColumn.ofLoadedTasksMatchThe', { count: visibleTasks.length, count2: column.tasks.length }) : t('boardColumn.tasks', { totalElements: column.totalElements })}
          >
            {countLabel}
          </span>
        )}

        {wipLimit !== null && (
          wipExceeded ? (
            <span
              role="status"
              data-testid="column-wip-warning"
              aria-label={t('boardColumn.columnIsOverItsWip', { name: column.name, activeCount, wipLimit })}
              title={t('boardColumn.overTheWipLimitA', { activeCount, wipLimit })}
              className="tabular-nums inline-flex shrink-0 items-center gap-1 rounded-full bg-rose-100 px-2 py-0.5 text-[11px] font-bold text-rose-800 ring-1 ring-inset ring-rose-300/90"
            >
              <AlertTriangleIcon className="size-3 shrink-0 text-rose-600" />
              <span>{activeCount}/{wipLimit}</span>
            </span>
          ) : (
            <span
              data-testid="column-wip-badge"
              aria-label={t('boardColumn.wipLimitForColumnTasks', { name: column.name, activeCount, wipLimit })}
              title={t('boardColumn.wipLimitTasks', { activeCount, wipLimit })}
              className="tabular-nums shrink-0 text-xs font-semibold text-[var(--df-ink-muted)]"
            >
              {activeCount}/{wipLimit}
            </span>
          )
        )}

        <div className="absolute -top-1 right-6 flex rounded-lg bg-[var(--df-surface-subtle)] opacity-0 transition-opacity focus-within:opacity-100 group-hover/column:opacity-100 [@media(hover:none)]:static [@media(hover:none)]:-my-1 [@media(hover:none)]:opacity-100">
          {canManage && onEditColumn && (
            <button
              type="button"
              disabled={saving}
              onClick={() => onEditColumn(column)}
              className="grid min-h-8 min-w-8 shrink-0 place-items-center rounded-lg text-[var(--df-ink-muted)] hover:bg-[var(--df-surface)] hover:text-[var(--df-brand)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              aria-label={t('boardColumn.editColumn', { name: column.name })}
              title={t('boardColumn.editOrDeleteColumn')}
            >
              <EditPencilIcon className="size-4" />
            </button>
          )}
          <button
            ref={handleRef}
            aria-describedby="board-drag-hint"
            aria-roledescription={t('boardPage.draggable')}
            type="button"
            disabled={!canReorder}
            className="grid size-8 shrink-0 df-grip cursor-grab touch-none place-items-center rounded-lg text-[var(--df-ink-muted)] hover:bg-[var(--df-surface)] hover:text-[var(--df-brand)] focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-default"
            aria-label={t('boardColumn.reorderColumn', { name: column.name })}
            title={canReorder ? t('boardColumn.dragToReorderTheColumn') : t('boardColumn.theColumnCannotBeReordered')}
          >
            <GripVerticalIcon className="size-4" />
          </button>
        </div>
      </header>

      <div
        className="flex flex-1 flex-col gap-2"
        aria-label={t('boardColumn.tasksIn', { name: column.name })}
      >
        {column.loading && column.tasks.length === 0 && (
          <div className="space-y-2.5" aria-label={t('boardColumn.loadingTasks')} role="status">
            {[0, 1].map((skeleton) => (
              <div
                key={skeleton}
                className="rounded-xl border border-slate-200/80 bg-white p-3.5 shadow-2xs"
                aria-hidden="true"
              >
                <div className="flex items-center gap-2">
                  <div className="h-4 w-12 animate-pulse rounded bg-slate-200/80 motion-reduce:animate-none" />
                  <div className="h-4 w-16 animate-pulse rounded bg-slate-100 motion-reduce:animate-none" />
                </div>
                <div className="mt-3 h-4 w-5/6 animate-pulse rounded bg-slate-200/75 motion-reduce:animate-none" />
                <div className="mt-1.5 h-4 w-2/3 animate-pulse rounded bg-slate-100 motion-reduce:animate-none" />
                <div className="mt-4 flex items-center justify-between">
                  <div className="h-5 w-24 animate-pulse rounded-full bg-slate-100 motion-reduce:animate-none" />
                  <div className="h-4 w-14 animate-pulse rounded bg-slate-100 motion-reduce:animate-none" />
                </div>
              </div>
            ))}
          </div>
        )}

        {column.error && (
          <div className="rounded-xl border border-rose-200 bg-rose-50/95 p-3.5 text-xs text-rose-800" role="alert">
            <div className="flex items-start gap-2">
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
              <div className="min-w-0 flex-1">
                <p className="font-medium leading-5">{column.error}</p>
                <button
                  type="button"
                  className="mt-2 inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-white px-2.5 py-1 text-xs font-semibold text-rose-700 ring-1 ring-inset ring-rose-200 transition hover:bg-rose-100/60 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
                  onClick={onRetry}
                >
                  <RefreshIcon className="size-3.5" />
                  <span>{t('common.reload')}</span>
                </button>
              </div>
            </div>
          </div>
        )}

        {!column.loading && !column.error && visibleTasks.length === 0 && !landing && (
          <EmptyTaskTarget
            column={column}
            canMoveCards={canMoveCards}
            activeFilters={activeFilters}
            onClearFilters={onClearFilters}
          />
        )}

        {visibleTasks.map((task) => {
          const taskAssigneeIds = resolveTaskAssigneeIds(task);
          const primaryId = taskAssigneeIds[0];
          return (
            <Fragment key={task.id}>
              {landing?.beforeTaskId === task.id && dropSlot}
              <TaskCard
                task={task}
                column={column}
                columns={availableColumns}
                member={primaryId ? membersById.get(primaryId) : undefined}
                membersById={membersById}
                currentUserId={currentUserId}
                gitSummary={gitSummariesByTaskId?.get(task.id)}
                riskLabel={riskLabelsByTaskId?.get(task.id)}
                isAssignedToMe={Boolean(currentUserId && taskAssigneeIds.includes(currentUserId))}
                disabled={!canMoveCards}
                onMoveTask={onMoveTask}
                onOpenTask={onOpenTask}
              />
            </Fragment>
          );
        })}
        {landing && !visibleTasks.some((task) => task.id === landing.beforeTaskId) && dropSlot}

        {!column.error && !column.complete && remaining > 0 && (
          <button
            type="button"
            disabled={column.loading}
            onClick={onLoadMore}
            className="inline-flex min-h-10 w-full items-center justify-center gap-2 rounded-lg border border-dashed border-amber-300 bg-amber-50/90 px-3 py-2 text-xs font-semibold text-amber-900 hover:bg-amber-100/80 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-60"
          >
            {column.loading ? (
              <>
                <LoadingSpinner className="size-3.5" />
                <span>{t('boardColumn.loadingMore')}</span>
              </>
            ) : (
              <span>{t('boardColumn.loadMoreTasks', { remaining })}</span>
            )}
          </button>
        )}
      </div>

      {canManage && onAddTask && (
        <footer className="pt-2 opacity-0 transition-opacity focus-within:opacity-100 group-hover/column:opacity-100 [@media(hover:none)]:opacity-100">
          <button
            type="button"
            disabled={saving}
            onClick={() => onAddTask(column.id)}
            aria-label={t('boardColumn.addATaskToColumn', { name: column.name })}
            title={t('boardColumn.addATaskToColumn', { name: column.name })}
            className="inline-flex min-h-10 w-full items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface)] hover:text-[var(--df-brand)] focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <PlusIcon className="size-4" />
            <span>{t('ai.boardDraft.addTask')}</span>
          </button>
        </footer>
      )}
    </section>
  );
}

function EmptyTaskTarget({
  column,
  canMoveCards,
  activeFilters,
  onClearFilters,
}: {
  column: BoardColumn;
  canMoveCards: boolean;
  activeFilters: boolean;
  onClearFilters(): void;
}) {
  const { t } = useI18n();

  const filteredOutExisting = activeFilters && column.tasks.length > 0;
  const incompleteWithFilters = activeFilters && !column.complete;

  return (
    <div
      className="flex min-h-28 flex-1 flex-col items-center justify-center rounded-lg border border-dashed border-[var(--df-border)] bg-[var(--df-canvas)]/40 px-3 py-6 text-center text-[var(--df-ink-muted)]"
    >
      {incompleteWithFilters ? (
        <>
          <p className="text-xs font-semibold text-slate-800">{t('boardColumn.thisColumnIsNotFully')}</p>
          <p className="mt-0.5 text-[11px] text-slate-500">
            {t('boardColumn.thereMayStillBeMatching')}
          </p>
        </>
      ) : filteredOutExisting ? (
        <>
          <p className="text-xs font-semibold text-slate-800">{t('boardColumn.noMatchForTheCurrent')}</p>
          <p className="mt-0.5 text-[11px] text-slate-500">
            {t('boardColumn.tasksInThisColumnAre', { count: column.tasks.length })}
          </p>
          <button
            type="button"
            onClick={onClearFilters}
            className="mt-2.5 inline-flex min-h-8 items-center rounded-lg bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {t('boardCalendar.clearFilters')}
          </button>
        </>
      ) : activeFilters ? (
        <>
          <p className="text-xs font-semibold text-slate-700">{t('boardColumn.thisColumnHasNoTasks')}</p>
          <p className="mt-0.5 text-[11px] text-slate-500">{t('boardColumn.noCardsIn', { name: column.name })}</p>
        </>
      ) : (
        <>
          <p className="text-xs font-semibold text-slate-700">{t('boardColumn.noTasksYet')}</p>
          <p className="mt-0.5 text-[11px] text-slate-500">
            {canMoveCards ? t('boardColumn.dropCardsIntoColumn', { name: column.name }) : t('boardColumn.newTasksWillAppearHere')}
          </p>
        </>
      )}
    </div>
  );
}
