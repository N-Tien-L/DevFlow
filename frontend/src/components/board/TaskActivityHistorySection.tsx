import { useCallback, useEffect, useRef, useState } from 'react';
import { listTaskActivity } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import type { BoardActivityItem, WorkspaceMember } from '../../types/board';
import { describeActivityAction, formatAnalyticsError, resolveActivityActorName } from '../../utils/activityFormat';
import { formatRelativeTime } from '../../utils/formatRelativeTime';
import { GitBranchIcon, HistoryIcon, RefreshIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import { useStableT } from '../../utils/useStableT';
import { taskPanelClass, taskPanelHeadingClass } from './taskPanel';

interface TaskActivityHistorySectionProps {
  taskId: string;
  membersById: Map<string, WorkspaceMember>;
  /** Incremented when task version or comments change so the timeline stays fresh without resetting drafts. */
  refreshKey: string;
}

const PAGE_SIZE = 10;

export function TaskActivityHistorySection({
  taskId,
  membersById,
  refreshKey,
}: TaskActivityHistorySectionProps) {
  const t = useStableT();
  const { locale } = useI18n();
  const { request } = useAuth();
  const [items, setItems] = useState<BoardActivityItem[]>([]);
  const [page, setPage] = useState(0);
  const [totalElements, setTotalElements] = useState(0);
  const [totalPages, setTotalPages] = useState(0);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const controllerRef = useRef<AbortController | null>(null);

  const loadPage = useCallback(async (targetPage: number, append: boolean) => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    if (append) {
      setLoadingMore(true);
    } else {
      setLoading(true);
    }
    setError(null);
    try {
      const result = await listTaskActivity(request, taskId, targetPage, PAGE_SIZE, controller.signal);
      if (controller.signal.aborted) return;
      if (!Array.isArray(result?.items)) throw new Error(t('taskActivityHistory.couldNotLoadTheActivity'));
      setItems((current) => (append ? [...current, ...result.items] : result.items));
      setPage(result.page);
      setTotalElements(result.totalElements);
      setTotalPages(result.totalPages);
    } catch (reason) {
      if (controller.signal.aborted) return;
      setError(formatAnalyticsError(reason, t));
    } finally {
      if (!controller.signal.aborted) {
        setLoading(false);
        setLoadingMore(false);
      }
    }
  }, [request, taskId, t]);

  useEffect(() => {
    void loadPage(0, false);
    return () => {
      controllerRef.current?.abort();
    };
  }, [loadPage, refreshKey]);

  const hasMore = page + 1 < totalPages;

  return (
    <section
      data-testid="task-activity-history-section"
      aria-labelledby="task-activity-heading"
      className={taskPanelClass}
    >
      <div className="flex items-center justify-between gap-2">
        <div className="flex items-center gap-1.5">
          <HistoryIcon className="size-3.5 text-slate-600" />
          <h3 id="task-activity-heading" className={taskPanelHeadingClass}>
            {t('taskActivityHistory.activityHistory')}
          </h3>
          {totalElements > 0 && (
            <span className="tabular-nums rounded-full bg-slate-200/80 px-1.5 py-0.5 text-[10px] font-bold text-slate-700">
              {totalElements}
            </span>
          )}
        </div>
        <button
          type="button"
          onClick={() => void loadPage(0, false)}
          disabled={loading}
          aria-label={t('taskActivityHistory.refreshActivityHistory')}
          className="inline-flex size-7 items-center justify-center rounded-lg text-slate-500 transition hover:bg-slate-200/70 hover:text-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
        >
          <RefreshIcon className={loading ? 'size-3.5 animate-spin' : 'size-3.5'} />
        </button>
      </div>

      {loading && items.length === 0 && (
        <div className="mt-3 flex items-center gap-2 text-xs text-slate-500" role="status">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          <span>{t('taskActivityHistory.loadingHistory')}</span>
        </div>
      )}

      {error && (
        <p className="mt-2.5 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-700" role="alert">
          {error}
        </p>
      )}

      {!loading && !error && items.length === 0 && (
        <p className="mt-2.5 text-xs text-slate-500">{t('taskActivityHistory.thisTaskHasNoChange')}</p>
      )}

      {items.length > 0 && (
        <ol className="mt-3 space-y-2.5 border-l-2 border-slate-200 pl-3">
          {items.map((item) => {
            const actor = resolveActivityActorName(item, membersById, t);
            const exactTime = new Intl.DateTimeFormat(t('board.numberLocale'), {
              dateStyle: 'short',
              timeStyle: 'short',
            }).format(new Date(item.createdAt));
            return (
              <li key={item.id} className="relative text-xs leading-relaxed">
                <span
                  aria-hidden="true"
                  className={
                    actor.isGit
                      ? 'absolute -left-[17px] top-1.5 size-2 rounded-full bg-indigo-500 ring-2 ring-slate-50'
                      : 'absolute -left-[17px] top-1.5 size-2 rounded-full bg-slate-400 ring-2 ring-slate-50'
                  }
                />
                <div className="flex flex-wrap items-center gap-1 text-slate-800">
                  {actor.isGit && (
                    <span className="inline-flex items-center gap-1 rounded-md bg-indigo-50 px-1.5 py-0.5 text-[10px] font-bold text-indigo-700 ring-1 ring-inset ring-indigo-200">
                      <GitBranchIcon className="size-3" />
                      <span>{actor.label}</span>
                    </span>
                  )}
                  {!actor.isGit && (
                    <span className={actor.isDeleted ? 'font-medium italic text-slate-500' : 'font-semibold text-slate-900'}>
                      {actor.label}
                    </span>
                  )}
                  <span className="text-slate-600">{describeActivityAction(item, false, t)}</span>
                </div>
                <time
                  dateTime={item.createdAt}
                  title={exactTime}
                  className="mt-0.5 block text-[11px] tabular-nums text-[var(--df-ink-muted)]"
                >
                  {formatRelativeTime(item.createdAt, undefined, locale)} · {exactTime}
                </time>
              </li>
            );
          })}
        </ol>
      )}

      {hasMore && (
        <button
          type="button"
          onClick={() => void loadPage(page + 1, true)}
          disabled={loadingMore}
          className="mt-3 inline-flex min-h-8 w-full items-center justify-center gap-1.5 rounded-xl border border-slate-200 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
        >
          {loadingMore && <LoadingSpinner className="size-3 text-indigo-600" />}
          <span>{loadingMore ? t('boardColumn.loadingMore') : t('taskActivityHistory.showMoreHistory')}</span>
        </button>
      )}
    </section>
  );
}
