import { useEffect, useId, useRef, useState } from 'react';
import clsx from 'clsx';
import type { BoardBulkActionType, ColumnResponse, TaskPriority, WorkspaceMember } from '../../types/board';
import { XIcon } from '../common/Icons';
import { LoadingSpinner, PRIORITY_KEY } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

const ACTIONS: readonly BoardBulkActionType[] = ['ARCHIVE', 'MOVE', 'ASSIGN', 'PRIORITY'];
const ACTION_LABEL = {
  ARCHIVE: 'bulkActionToolbar.archive',
  MOVE: 'bulkActionToolbar.move',
  ASSIGN: 'board.assign',
  PRIORITY: 'bulkActionToolbar.setPriority',
} as const satisfies Record<BoardBulkActionType, string>;
const PRIORITIES: readonly TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
export const MAX_BULK_SELECTION = 50;

const fieldClass = 'df-field min-h-9 bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:opacity-50';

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
  /** What the preview lists. */
  selectedKeys?: readonly string[];
  columns: readonly ColumnResponse[];
  members: readonly WorkspaceMember[];
  busy: boolean;
  disabled: boolean;
  feedback: { tone: 'success' | 'warning' | 'error'; message: string } | null;
  onExecute: (submission: BulkActionSubmission) => void;
  onDismissFeedback?: () => void;
}

export function BulkActionToolbar({
  selectedCount,
  selectedKeys = [],
  columns,
  members,
  busy,
  disabled,
  feedback,
  onExecute,
  onDismissFeedback,
}: BulkActionToolbarProps) {
  const { t } = useI18n();
  const [action, setAction] = useState<BoardBulkActionType>('ARCHIVE');
  const [targetColumnId, setTargetColumnId] = useState('');
  const [targetAssignee, setTargetAssignee] = useState('');
  const [targetPriority, setTargetPriority] = useState<'' | TaskPriority>('');
  const [previewing, setPreviewing] = useState(false);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const cancelRef = useRef<HTMLButtonElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const titleId = useId();
  const open = previewing && selectedCount > 0;

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!open || !dialog) return undefined;
    if (!dialog.open) dialog.showModal?.();
    cancelRef.current?.focus();
    const trigger = triggerRef.current;
    return () => { if (trigger?.isConnected) trigger.focus(); };
  }, [open]);

  // A preview belongs to the tasks and the target that it was opened for.
  useEffect(() => {
    if (selectedCount === 0) setPreviewing(false);
  }, [selectedCount]);

  if (selectedCount === 0 && !feedback) {
    return null;
  }

  const column = columns.find((item) => item.id === targetColumnId);
  const member = members.find((item) => item.userId === targetAssignee);
  const unassign = targetAssignee === 'unassigned';
  const controlsDisabled = busy || disabled || selectedCount === 0 || selectedCount > MAX_BULK_SELECTION;

  // The target can disappear while the preview is open, because somebody else removed it.
  const submission: BulkActionSubmission | null = action === 'ARCHIVE' ? { action, archived: true }
    : action === 'MOVE' ? (column ? { action, destinationColumnId: column.id } : null)
      : action === 'ASSIGN' ? (unassign ? { action, assigneeId: null, assigneeIds: [] }
        : member ? { action, assigneeId: member.userId, assigneeIds: [member.userId] } : null)
        : targetPriority ? { action, priority: targetPriority } : null;
  const target = action === 'MOVE' ? column?.name
    : action === 'ASSIGN' ? (unassign ? t('bulkActionToolbar.unassign') : member?.fullName)
      : action === 'PRIORITY' && targetPriority ? t(PRIORITY_KEY[targetPriority]) : undefined;

  return (
    <section aria-label={t('bulkActionToolbar.bulkActions')} data-testid="bulk-action-toolbar" className="space-y-2">
      {selectedCount > 0 && (
        <div className="flex flex-wrap items-end gap-2 text-sm">
          <label className="grid gap-1">
            {t('bulkActionToolbar.bulkActions')}
            <select id="bulk-action" value={action} disabled={busy || disabled} className={fieldClass}
              onChange={(event) => setAction(event.target.value as BoardBulkActionType)}>
              {ACTIONS.map((item) => <option key={item} value={item}>{t(ACTION_LABEL[item])}</option>)}
            </select>
          </label>
          {action === 'MOVE' && (
            <label className="grid min-w-0 gap-1">
              {t('bulkActionToolbar.selectDestinationColumn')}
              <select id="bulk-move-column" value={column?.id ?? ''} disabled={controlsDisabled || columns.length === 0}
                className={clsx(fieldClass, 'max-w-64')} onChange={(event) => setTargetColumnId(event.target.value)}>
                <option value="">{t('bulkActionToolbar.moveToColumn')}</option>
                {columns.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
              </select>
            </label>
          )}
          {action === 'ASSIGN' && (
            <label className="grid min-w-0 gap-1">
              {t('bulkActionToolbar.selectAssignee')}
              <select id="bulk-assign-member" value={unassign ? 'unassigned' : member?.userId ?? ''} disabled={controlsDisabled}
                className={clsx(fieldClass, 'max-w-64')} onChange={(event) => setTargetAssignee(event.target.value)}>
                <option value="">{t('board.assignTo')}</option>
                <option value="unassigned">{t('bulkActionToolbar.unassign')}</option>
                {members.map((item) => <option key={item.userId} value={item.userId}>{item.fullName}</option>)}
              </select>
            </label>
          )}
          {action === 'PRIORITY' && (
            <label className="grid gap-1">
              {t('bulkActionToolbar.selectPriority')}
              <select id="bulk-priority-select" value={targetPriority} disabled={controlsDisabled}
                className={fieldClass} onChange={(event) => setTargetPriority(event.target.value as '' | TaskPriority)}>
                <option value="">{t('bulkActionToolbar.priority')}</option>
                {PRIORITIES.map((priority) => <option key={priority} value={priority}>{t(PRIORITY_KEY[priority])}</option>)}
              </select>
            </label>
          )}
          <button ref={triggerRef} type="button" data-testid="bulk-preview" className="df-tool df-tool-primary"
            disabled={controlsDisabled || !submission} onClick={() => setPreviewing(true)}>
            {busy && <LoadingSpinner className="size-3.5" />}
            {t('bulkActionToolbar.preview')}
          </button>
          <span className="tabular-nums text-xs">
            <span className="sr-only">{t('bulkActionToolbar.tasksSelected', { selectedCount })}</span>
            <span aria-hidden="true">{selectedCount}/{MAX_BULK_SELECTION}</span>
          </span>
        </div>
      )}

      {feedback && (
        <div
          role={feedback.tone === 'error' ? 'alert' : 'status'}
          data-testid="bulk-action-feedback"
          className={clsx(
            'flex items-center justify-between gap-2 rounded-lg px-3 py-1.5 text-xs font-medium',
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
              className="grid size-6 shrink-0 place-items-center rounded-md hover:bg-black/5 pointer-coarse:size-11"
            >
              <XIcon className="size-3.5" />
            </button>
          )}
        </div>
      )}

      {open && (
        <dialog
          ref={dialogRef}
          aria-labelledby={titleId}
          onCancel={(event) => { event.preventDefault(); setPreviewing(false); }}
          onClose={() => setPreviewing(false)}
          onClick={(event) => { if (event.target === event.currentTarget) setPreviewing(false); }}
          className="devflow-dialog m-auto w-[calc(100vw-16px)] max-w-md rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-0 text-[var(--df-ink)] shadow-xl"
        >
          <div className="space-y-4 p-4 sm:p-6">
            <div className="space-y-1">
              <h2 id={titleId} className="text-lg font-semibold">{t('bulkActionToolbar.previewTitle')}</h2>
              <p className="text-sm text-[var(--df-ink-secondary)]">
                {t('boardList.tasks', { count: selectedCount })} · {t(ACTION_LABEL[action])}{target && `: ${target}`}
              </p>
            </div>
            <ul aria-label={t('bulkActionToolbar.affectedTasks')}
              className="devflow-scroll flex max-h-36 flex-wrap gap-1.5 overflow-y-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-canvas)] p-3">
              {selectedKeys.map((key) => (
                <li key={key} className="tabular-nums rounded-md border border-[var(--df-border)] bg-[var(--df-surface)] px-2 py-1 text-xs font-medium">{key}</li>
              ))}
            </ul>
            <div className="flex flex-wrap justify-end gap-2">
              <button ref={cancelRef} type="button" className="df-tool" onClick={() => setPreviewing(false)}>{t('common.cancel')}</button>
              <button type="button" data-testid={`bulk-${action.toLowerCase()}-apply`} className="df-tool df-tool-primary"
                disabled={controlsDisabled || !submission}
                onClick={() => {
                  if (!submission) return;
                  setPreviewing(false);
                  onExecute(submission);
                }}>
                {t('bulkActionToolbar.apply')}
              </button>
            </div>
          </div>
        </dialog>
      )}
    </section>
  );
}
