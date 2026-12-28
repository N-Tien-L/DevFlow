import { useState } from 'react';
import clsx from 'clsx';
import type { BoardBulkActionType, ColumnResponse, TaskPriority, WorkspaceMember } from '../../types/board';
import { ArchiveIcon, CheckSquareIcon, XIcon } from '../common/Icons';
import { LoadingSpinner, PRIORITY_LABEL } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

const PRIORITIES: readonly TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
export const MAX_BULK_SELECTION = 50;

export interface BulkActionSubmission {
  action: BoardBulkActionType;
  destinationColumnId?: string;
  assigneeId?: string | null;
  assigneeIds?: string[];
  priority?: TaskPriority;
  archived?: boolean;
}

interface BulkActionToolbarProps {
  selectedCount: number;
  columns: readonly ColumnResponse[];
  members: readonly WorkspaceMember[];
  busy: boolean;
  disabled: boolean;
  feedback: { tone: 'success' | 'warning' | 'error'; message: string } | null;
  onExecute: (submission: BulkActionSubmission) => void;
  onClearSelection: () => void;
  onDismissFeedback?: () => void;
}

export function BulkActionToolbar({
  selectedCount,
  columns,
  members,
  busy,
  disabled,
  feedback,
  onExecute,
  onClearSelection,
  onDismissFeedback,
}: BulkActionToolbarProps) {
  const { t } = useI18n();
  const [targetColumnId, setTargetColumnId] = useState('');
  const [targetAssignee, setTargetAssignee] = useState('');
  const [targetPriority, setTargetPriority] = useState<'' | TaskPriority>('');

  if (selectedCount === 0 && !feedback) {
    return null;
  }

  const effectiveColumnId = columns.some((column) => column.id === targetColumnId) ? targetColumnId : '';
  const effectiveAssignee = targetAssignee === 'unassigned'
    || members.some((member) => member.userId === targetAssignee)
    ? targetAssignee
    : '';
  const controlsDisabled = busy || disabled || selectedCount === 0 || selectedCount > MAX_BULK_SELECTION;

  return (
    <section
      aria-label={t('bulkActionToolbar.bulkActions')}
      data-testid="bulk-action-toolbar"
      className="mb-3.5 rounded-xl border border-[var(--df-border)] bg-[var(--df-tint)] px-3.5 py-2.5"
    >
      {selectedCount > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <div className="inline-flex items-center gap-1.5 pr-1 text-xs font-bold text-[var(--df-on-tint)]">
            <CheckSquareIcon className="size-4 text-indigo-600" />
            <span className="tabular-nums">{t('bulkActionToolbar.tasksSelected', { selectedCount })}</span>
            {selectedCount > MAX_BULK_SELECTION && (
              <span className="rounded-md bg-rose-100 px-1.5 py-0.5 text-[11px] font-semibold text-rose-700">
                {t('bulkActionToolbar.upTo', { maxBulkSelection: MAX_BULK_SELECTION })}
              </span>
            )}
          </div>

          {/* Bulk MOVE */}
          <div className="inline-flex items-center gap-1">
            <label className="sr-only" htmlFor="bulk-move-column">{t('bulkActionToolbar.selectDestinationColumn')}</label>
            <select
              id="bulk-move-column"
              value={effectiveColumnId}
              onChange={(event) => setTargetColumnId(event.target.value)}
              disabled={controlsDisabled || columns.length === 0}
              className="min-h-8 rounded-lg border border-indigo-200 bg-white px-2 py-1 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:opacity-50"
            >
              <option value="">{t('bulkActionToolbar.moveToColumn')}</option>
              {columns.map((column) => (
                <option key={column.id} value={column.id}>{column.name}</option>
              ))}
            </select>
            <button
              type="button"
              disabled={controlsDisabled || !effectiveColumnId}
              data-testid="bulk-move-apply"
              onClick={() => {
                if (!effectiveColumnId) return;
                onExecute({ action: 'MOVE', destinationColumnId: effectiveColumnId });
              }}
              className="inline-flex min-h-8 items-center rounded-lg bg-indigo-600 px-2.5 py-1 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
            >
              {t('bulkActionToolbar.move')}
            </button>
          </div>

          {/* Bulk ASSIGN */}
          <div className="inline-flex items-center gap-1">
            <label className="sr-only" htmlFor="bulk-assign-member">{t('bulkActionToolbar.selectAssignee')}</label>
            <select
              id="bulk-assign-member"
              value={effectiveAssignee}
              onChange={(event) => setTargetAssignee(event.target.value)}
              disabled={controlsDisabled}
              className="min-h-8 rounded-lg border border-indigo-200 bg-white px-2 py-1 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:opacity-50"
            >
              <option value="">{t('board.assignTo')}</option>
              <option value="unassigned">{t('bulkActionToolbar.unassign')}</option>
              {members.map((member) => (
                <option key={member.userId} value={member.userId}>{member.fullName}</option>
              ))}
            </select>
            <button
              type="button"
              disabled={controlsDisabled || !effectiveAssignee}
              data-testid="bulk-assign-apply"
              onClick={() => {
                if (!effectiveAssignee) return;
                onExecute({
                  action: 'ASSIGN',
                  assigneeId: effectiveAssignee === 'unassigned' ? null : effectiveAssignee,
                  assigneeIds: effectiveAssignee === 'unassigned' ? [] : [effectiveAssignee],
                });
              }}
              className="inline-flex min-h-8 items-center rounded-lg bg-white px-2.5 py-1 text-xs font-semibold text-indigo-700 ring-1 ring-inset ring-indigo-200 transition hover:bg-indigo-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
            >
              {t('board.assign')}
            </button>
          </div>

          {/* Bulk PRIORITY */}
          <div className="inline-flex items-center gap-1">
            <label className="sr-only" htmlFor="bulk-priority-select">{t('bulkActionToolbar.selectPriority')}</label>
            <select
              id="bulk-priority-select"
              value={targetPriority}
              onChange={(event) => setTargetPriority(event.target.value as '' | TaskPriority)}
              disabled={controlsDisabled}
              className="min-h-8 rounded-lg border border-indigo-200 bg-white px-2 py-1 text-xs font-medium text-slate-800 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20 disabled:opacity-50"
            >
              <option value="">{t('bulkActionToolbar.priority')}</option>
              {PRIORITIES.map((priority) => (
                <option key={priority} value={priority}>{PRIORITY_LABEL[priority]}</option>
              ))}
            </select>
            <button
              type="button"
              disabled={controlsDisabled || !targetPriority}
              data-testid="bulk-priority-apply"
              onClick={() => {
                if (!targetPriority) return;
                onExecute({ action: 'PRIORITY', priority: targetPriority });
              }}
              className="inline-flex min-h-8 items-center rounded-lg bg-white px-2.5 py-1 text-xs font-semibold text-indigo-700 ring-1 ring-inset ring-indigo-200 transition hover:bg-indigo-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
            >
              {t('bulkActionToolbar.setPriority')}
            </button>
          </div>

          {/* Bulk ARCHIVE */}
          <button
            type="button"
            disabled={controlsDisabled}
            data-testid="bulk-archive-apply"
            onClick={() => onExecute({ action: 'ARCHIVE', archived: true })}
            className="inline-flex min-h-8 items-center gap-1 rounded-lg bg-[var(--df-surface)] px-2.5 py-1 text-xs font-semibold text-amber-800 ring-1 ring-inset ring-amber-300 transition hover:bg-amber-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500 disabled:opacity-45"
          >
            {busy ? <LoadingSpinner className="size-3.5" /> : <ArchiveIcon className="size-3.5" />}
            <span>{t('common.archivedShort')}</span>
          </button>

          <button
            type="button"
            disabled={busy}
            onClick={onClearSelection}
            className="ml-auto inline-flex min-h-8 items-center gap-1 rounded-lg px-2 py-1 text-xs font-semibold text-indigo-800 transition hover:bg-indigo-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            <XIcon className="size-3.5" />
            <span>{t('bulkActionToolbar.clearSelection')}</span>
          </button>
        </div>
      )}

      {feedback && (
        <div
          role={feedback.tone === 'error' ? 'alert' : 'status'}
          data-testid="bulk-action-feedback"
          className={clsx(
            'flex items-center justify-between gap-2 rounded-xl px-3 py-1.5 text-xs font-medium',
            selectedCount > 0 ? 'mt-2' : '',
            feedback.tone === 'error'
              ? 'bg-rose-100/90 text-rose-900'
              : feedback.tone === 'warning'
                ? 'bg-amber-100/90 text-amber-950'
                : 'bg-emerald-100/90 text-emerald-900',
          )}
        >
          <span>{feedback.message}</span>
          {onDismissFeedback && (
            <button
              type="button"
              onClick={onDismissFeedback}
              aria-label={t('bulkActionToolbar.dismissBulkActionNotice')}
              className="grid size-6 shrink-0 place-items-center rounded-md hover:bg-black/5"
            >
              <XIcon className="size-3.5" />
            </button>
          )}
        </div>
      )}
    </section>
  );
}
