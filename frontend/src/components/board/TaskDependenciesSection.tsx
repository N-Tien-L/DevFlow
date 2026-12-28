import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { createTaskLink, deleteTaskLink, listTaskLinks } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError, type TaskLinkDirection, type TaskLinkItem, type TaskLinksResponse, type TaskListItem } from '../../types/board';
import { AlertCircleIcon, LinkIcon, PlusIcon, XIcon } from '../common/Icons';
import {
  Badge,
  BlockedBadge,
  IssueTypeBadge,
  LoadingSpinner,
  StatusCategoryBadge,
  StoryPointsBadge,
} from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import { taskPanelClass } from './taskPanel';

export interface TaskDependenciesSectionProps {
  taskId: string;
  canEdit: boolean;
  /** Candidate active tasks on the same board for the target picker. */
  boardTasks?: Array<Pick<TaskListItem, 'id' | 'taskKey' | 'title' | 'statusCategory'>>;
  /** Bumped when STOMP delivers CARD_LINKS_CHANGED or a blocker status transition. */
  refreshVersion?: number;
  onSelectTask?(taskId: string): void;
  onBlockedStateChange?(blockedByCount: number, blocked: boolean): void;
  onLinksChanged?(relatedColumnId?: string | null): void;
}

function linkErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'TASK_DEPENDENCY_CYCLE') {
    return t('taskDependencies.theLinkCannotBeAdded');
  }
  if (code === 'TASK_SELF_LINK') {
    return t('taskDependencies.aTaskCannotDependOn');
  }
  if (code === 'TASK_LINK_ALREADY_EXISTS') {
    return t('taskDependencies.thisDependencyLinkAlreadyExists');
  }
  if (code === 'TASK_LINK_LIMIT_REACHED') {
    return t('taskDependencies.theTaskHasReachedThe');
  }
  if (code === 'TASK_ARCHIVED') {
    return t('taskDependencies.linksCannotBeChangedWhile');
  }
  if (code === 'BOARD_ARCHIVED') {
    return t('taskDependencies.theBoardIsArchivedSo');
  }
  if (code === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (code === 'RESOURCE_NOT_FOUND') {
    return t('taskDependencies.theTargetTaskWasNot');
  }
  return t('taskDependencies.couldNotUpdateTheDependency');
}

export function TaskDependenciesSection({
  taskId,
  canEdit,
  boardTasks = [],
  refreshVersion = 0,
  onSelectTask,
  onBlockedStateChange,
  onLinksChanged,
}: TaskDependenciesSectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [links, setLinks] = useState<TaskLinksResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [direction, setDirection] = useState<TaskLinkDirection>('BLOCKED_BY');
  const [targetTaskId, setTargetTaskId] = useState('');
  const [adding, setAdding] = useState(false);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const wait = useCountdown();
  const mutationControllerRef = useRef<AbortController | null>(null);
  const onBlockedStateChangeRef = useRef(onBlockedStateChange);
  onBlockedStateChangeRef.current = onBlockedStateChange;

  useEffect(() => {
    setActionError(null);
    setTargetTaskId('');
    setAdding(false);
    setDeletingId(null);
    return () => {
      mutationControllerRef.current?.abort();
      mutationControllerRef.current = null;
    };
  }, [taskId]);

  const loadLinks = useCallback(async (signal?: AbortSignal) => {
    setLoading(true);
    setLoadError(null);
    try {
      const response = await listTaskLinks(request, taskId, signal);
      if (signal?.aborted) return;
      if (response && Array.isArray(response.blocks) && Array.isArray(response.blockedBy)) {
        setLinks(response);
        onBlockedStateChangeRef.current?.(response.blockedByCount, response.blocked);
      } else {
        setLinks({ taskId, blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] });
      }
    } catch {
      if (!signal?.aborted) {
        setLoadError(t('taskDependencies.couldNotLoadTheDependency'));
      }
    } finally {
      if (!signal?.aborted) {
        setLoading(false);
      }
    }
  }, [request, taskId, t]);

  useEffect(() => {
    const controller = new AbortController();
    void loadLinks(controller.signal);
    return () => controller.abort();
  }, [loadLinks, refreshVersion]);

  const linkedIdsForDirection = useMemo(() => {
    const list = direction === 'BLOCKS' ? (links?.blocks ?? []) : (links?.blockedBy ?? []);
    return new Set(list.map((item) => item.taskId));
  }, [direction, links]);

  const candidateTasks = useMemo(
    () => boardTasks.filter((candidate) => candidate.id !== taskId && !linkedIdsForDirection.has(candidate.id)),
    [boardTasks, linkedIdsForDirection, taskId],
  );

  const effectiveTargetId = candidateTasks.some((item) => item.id === targetTaskId) ? targetTaskId : '';

  const handleAddLink = async () => {
    if (!canEdit || !effectiveTargetId || adding || deletingId !== null || wait.active || mutationControllerRef.current) {
      return;
    }
    const controller = new AbortController();
    mutationControllerRef.current = controller;
    setAdding(true);
    setActionError(null);
    try {
      const created = await createTaskLink(
        request,
        taskId,
        { direction, targetTaskId: effectiveTargetId },
        controller.signal,
      );
      if (controller.signal.aborted) return;
      setTargetTaskId('');
      await loadLinks(controller.signal);
      if (controller.signal.aborted) return;
      onLinksChanged?.(created?.target?.columnId);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (problemCode(reason) === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
        wait.start(retryAfterSeconds(reason) ?? 5);
      }
      setActionError(linkErrorMessage(reason, t));
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      if (!controller.signal.aborted) {
        setAdding(false);
      }
    }
  };

  const handleDeleteLink = async (item: TaskLinkItem) => {
    if (!canEdit || item.archived || adding || deletingId !== null || wait.active || mutationControllerRef.current) {
      return;
    }
    const controller = new AbortController();
    mutationControllerRef.current = controller;
    setDeletingId(item.linkId);
    setActionError(null);
    try {
      await deleteTaskLink(request, taskId, item.linkId, controller.signal);
      if (controller.signal.aborted) return;
      await loadLinks(controller.signal);
      if (controller.signal.aborted) return;
      onLinksChanged?.(item.columnId);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (problemCode(reason) === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
        wait.start(retryAfterSeconds(reason) ?? 5);
      }
      setActionError(linkErrorMessage(reason, t));
    } finally {
      if (mutationControllerRef.current === controller) {
        mutationControllerRef.current = null;
      }
      if (!controller.signal.aborted) {
        setDeletingId(null);
      }
    }
  };

  const renderLinkGroup = (label: string, items: TaskLinkItem[], emptyText: string, testId: string) => (
    <div className="space-y-1.5" data-testid={testId}>
      <h4 className="text-xs font-semibold text-[var(--df-ink-secondary)]">
        {label} ({items.length})
      </h4>
      {items.length === 0 ? (
        <p className="rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-3 py-2 text-xs text-slate-500">
          {emptyText}
        </p>
      ) : (
        <ul className="space-y-1.5">
          {items.map((item) => (
            <li
              key={item.linkId}
              className="flex items-center justify-between gap-2 rounded-xl border border-slate-200/80 bg-slate-50/70 px-2.5 py-2 text-xs"
            >
              <div className="flex min-w-0 flex-1 flex-wrap items-center gap-1.5">
                {item.taskKey && (
                  <span className="font-mono-code shrink-0 rounded bg-white px-1.5 py-0.5 text-[11px] font-semibold text-slate-700 ring-1 ring-inset ring-slate-200">
                    {item.taskKey}
                  </span>
                )}
                {onSelectTask ? (
                  <button
                    type="button"
                    onClick={() => onSelectTask(item.taskId)}
                    className="min-w-0 truncate font-semibold text-slate-900 transition hover:text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                  >
                    {item.title}
                  </button>
                ) : (
                  <span className="min-w-0 truncate font-semibold text-slate-900">{item.title}</span>
                )}
                <StatusCategoryBadge category={item.statusCategory} />
                <IssueTypeBadge issueType={item.issueType} />
                <StoryPointsBadge storyPoints={item.storyPoints} />
                {item.archived && <Badge tone="warning">{t('common.archived')}</Badge>}
              </div>
              {canEdit && (
                <button
                  type="button"
                  disabled={item.archived || adding || deletingId !== null || wait.active}
                  title={item.archived ? t('taskDependencies.restoreTheArchivedTaskBefore') : t('taskDependencies.removeLink')}
                  onClick={() => void handleDeleteLink(item)}
                  aria-label={t('taskDependencies.removeLinkTo', { value: item.taskKey ?? item.title })}
                  className="grid size-7 shrink-0 place-items-center rounded-lg text-slate-400 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
                >
                  {deletingId === item.linkId ? <LoadingSpinner className="size-3.5" /> : <XIcon className="size-3.5" />}
                </button>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );

  const blocks = links?.blocks ?? [];
  const blockedBy = links?.blockedBy ?? [];

  return (
    <section
      className={taskPanelClass}
      data-testid="task-dependencies-section"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <LinkIcon className="size-4 text-indigo-600" />
          <h3 className="text-sm font-bold text-slate-900">{t('taskDependencies.dependencies')}</h3>
          {links?.blocked && <BlockedBadge blockedByCount={links.blockedByCount} />}
        </div>
        {loading && (
          <span className="inline-flex items-center gap-1.5 text-[11px] text-slate-500" role="status">
            <LoadingSpinner className="size-3 text-indigo-600" />
            <span>{t('common.loading')}</span>
          </span>
        )}
      </div>

      {loadError && (
        <p className="mt-2.5 flex items-center gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
          <AlertCircleIcon className="size-3.5 shrink-0" />
          <span>{loadError}</span>
        </p>
      )}

      {actionError && (
        <p
          data-testid="task-link-error"
          className="mt-2.5 flex items-center gap-1.5 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800"
          role="alert"
        >
          <AlertCircleIcon className="size-3.5 shrink-0 text-rose-600" />
          <span>{actionError}</span>
        </p>
      )}

      <div className="mt-3 space-y-3">
        {renderLinkGroup(
          t('taskDependencies.blockedBy'),
          blockedBy,
          t('taskDependencies.notBlockedByAnyTask'),
          'task-links-blocked-by',
        )}
        {renderLinkGroup(
          t('taskDependencies.blocks'),
          blocks,
          t('taskDependencies.doesNotBlockAnyTask'),
          'task-links-blocks',
        )}
      </div>

      {canEdit && (
        <div className="mt-3.5 border-t border-slate-100 pt-3">
          <div className="flex flex-col gap-2 sm:flex-row sm:items-center">
            <select
              aria-label={t('taskDependencies.dependencyDirection')}
              value={direction}
              disabled={adding || deletingId !== null}
              onChange={(event) => {
                setDirection(event.target.value as TaskLinkDirection);
                setActionError(null);
              }}
              className="min-h-9 rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-semibold text-slate-800 outline-none transition focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20 disabled:opacity-50"
            >
              <option value="BLOCKED_BY">{t('taskDependencies.blockedBy2')}</option>
              <option value="BLOCKS">{t('taskDependencies.blocks2')}</option>
            </select>

            <select
              aria-label={t('taskDependencies.selectATaskToLink')}
              value={effectiveTargetId}
              disabled={adding || deletingId !== null || candidateTasks.length === 0}
              onChange={(event) => {
                setTargetTaskId(event.target.value);
                setActionError(null);
              }}
              className="min-h-9 min-w-0 flex-1 rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-2 focus:ring-indigo-500/20 disabled:bg-slate-50 disabled:text-slate-500"
            >
              <option value="">
                {candidateTasks.length === 0 ? t('taskDependencies.noTasksAvailable') : t('taskDependencies.selectATaskOnThe')}
              </option>
              {candidateTasks.map((candidate) => (
                <option key={candidate.id} value={candidate.id}>
                  {candidate.taskKey ? `${candidate.taskKey} · ${candidate.title}` : candidate.title}
                </option>
              ))}
            </select>

            <button
              type="button"
              onClick={() => void handleAddLink()}
              disabled={!effectiveTargetId || adding || deletingId !== null || wait.active}
              className="inline-flex min-h-9 shrink-0 items-center justify-center gap-1.5 rounded-xl bg-indigo-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
            >
              {adding ? <LoadingSpinner className="size-3.5 text-white" /> : <PlusIcon className="size-3.5" />}
              <span>{wait.active ? t('boardTimeline.retryInS', { remaining: wait.remaining }) : t('taskDependencies.addLink')}</span>
            </button>
          </div>
        </div>
      )}
    </section>
  );
}
