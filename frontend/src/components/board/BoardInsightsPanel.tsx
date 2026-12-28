import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { getBoardProgress, listBoardActivity } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import type {
  BoardActivityItem,
  BoardProgressDayPoint,
  BoardProgressResponse,
  TaskPriority,
  WorkspaceMember,
} from '../../types/board';
import { describeActivityAction, formatAnalyticsError, resolveActivityActorName } from '../../utils/activityFormat';
import { formatRelativeTime } from '../../utils/formatRelativeTime';
import {
  BarChartIcon,
  GitBranchIcon,
  HistoryIcon,
  RefreshIcon,
  XIcon,
} from '../common/Icons';
import { Avatar, LoadingSpinner } from '../common/UiPrimitives';
import { translate } from '../../i18n/translate';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';

interface BoardInsightsPanelProps {
  boardId: string;
  boardName: string;
  membersById: Map<string, WorkspaceMember>;
  /** Incremented on board sync mutations so open insights stay fresh automatically. */
  refreshVersion: number;
  onSelectTask(taskId: string): void;
  onClose(): void;
}

type InsightsTab = 'progress' | 'activity';
const WINDOW_OPTIONS = [7, 14, 30] as const;
const ACTIVITY_PAGE_SIZE = 20;

const PRIORITY_META: Record<TaskPriority, { labelKey: MessageKey; bar: string; badge: string }> = {
  URGENT: { labelKey: 'ui.priorityUrgent', bar: 'bg-rose-500', badge: 'bg-rose-50 text-rose-700 ring-rose-200' },
  HIGH: { labelKey: 'ui.priorityHigh', bar: 'bg-amber-500', badge: 'bg-amber-50 text-amber-800 ring-amber-200' },
  MEDIUM: { labelKey: 'ui.priorityMedium', bar: 'bg-indigo-500', badge: 'bg-indigo-50 text-indigo-700 ring-indigo-200' },
  LOW: { labelKey: 'ui.priorityLow', bar: 'bg-slate-400', badge: 'bg-slate-100 text-slate-700 ring-slate-200' },
};

function shortDayLabel(isoDate: string): string {
  const parts = isoDate.split('-');
  return parts.length === 3 ? `${parts[2]}/${parts[1]}` : isoDate;
}

function ProgressDailyChart({ series }: { series: BoardProgressDayPoint[] }) {
  const { t } = useI18n();
  const maxVal = Math.max(
    1,
    ...series.map((d) => Math.max(d.createdCount, d.completedCount)),
  );
  const barGroupWidth = 28;
  const chartWidth = Math.max(280, series.length * barGroupWidth + 24);
  const chartHeight = 148;
  const plotHeight = 104;
  const topPad = 14;
  const labelEvery = series.length > 16 ? 4 : series.length > 10 ? 2 : 1;

  return (
    <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
      <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-xs font-bold uppercase tracking-wide text-slate-700">
          {t('insights.dailyChart', { count: series.length })}
        </h3>
        <div className="flex flex-wrap items-center gap-3 text-[11px] font-medium text-slate-600">
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs bg-[var(--df-brand)]" aria-hidden="true" />
            <span>{t('insights.created')}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2.5 rounded-xs bg-emerald-500" aria-hidden="true" />
            <span>{t('charts.statusDone')}</span>
          </span>
          <span className="inline-flex items-center gap-1.5">
            <span className="size-2 rounded-full bg-violet-600" aria-hidden="true" />
            <span>{t('insights.gitMoves')}</span>
          </span>
        </div>
      </div>

      <div role="region" aria-label={t('insights.chart')} tabIndex={0} className="devflow-scroll overflow-x-auto">
        <svg
          role="img"
          aria-label={t('insights.chartLabel', { count: series.length })}
          viewBox={`0 0 ${chartWidth} ${chartHeight}`}
          className="h-40 w-full min-w-[320px]"
        >
          {/* Baseline & 50% gridline */}
          <line x1="12" y1={topPad} x2={chartWidth - 12} y2={topPad} stroke="var(--df-border)" strokeDasharray="3 3" />
          <line x1="12" y1={topPad + plotHeight / 2} x2={chartWidth - 12} y2={topPad + plotHeight / 2} stroke="var(--df-border)" strokeDasharray="3 3" />
          <line x1="12" y1={topPad + plotHeight} x2={chartWidth - 12} y2={topPad + plotHeight} stroke="var(--df-border)" />

          {series.map((point, index) => {
            const x = 16 + index * barGroupWidth;
            const createdH = point.createdCount > 0 ? Math.max(4, (point.createdCount / maxVal) * plotHeight) : 0;
            const completedH = point.completedCount > 0 ? Math.max(4, (point.completedCount / maxVal) * plotHeight) : 0;
            const showLabel = index % labelEvery === 0 || index === series.length - 1;
            const tooltip = t('insights.point', { date: point.date, createdCount: point.createdCount, completedCount: point.completedCount, gitAutoMovesCount: point.gitAutoMovesCount });

            return (
              <g key={point.date}>
                <title>{tooltip}</title>
                <rect
                  x={x}
                  y={topPad + plotHeight - createdH}
                  width="9"
                  height={createdH}
                  rx="2.5"
                  fill="var(--df-brand)"
                  opacity={point.createdCount > 0 ? 0.9 : 0}
                />
                <rect
                  x={x + 11}
                  y={topPad + plotHeight - completedH}
                  width="9"
                  height={completedH}
                  rx="2.5"
                  fill="var(--color-emerald-500)"
                  opacity={point.completedCount > 0 ? 0.95 : 0}
                />
                {point.gitAutoMovesCount > 0 && (
                  <circle
                    cx={x + 10}
                    cy={Math.max(6, topPad + plotHeight - Math.max(createdH, completedH) - 6)}
                    r="3.2"
                    fill="var(--color-violet-600)"
                  />
                )}
                {showLabel && (
                  <text
                    x={x + 10}
                    y={topPad + plotHeight + 16}
                    textAnchor="middle"
                    fontSize="9.5"
                    fill="var(--df-ink-muted)"
                  >
                    {shortDayLabel(point.date)}
                  </text>
                )}
              </g>
            );
          })}
        </svg>
      </div>
    </div>
  );
}

export function BoardInsightsPanel({
  boardId,
  boardName,
  membersById,
  refreshVersion,
  onSelectTask,
  onClose,
}: BoardInsightsPanelProps) {
  const { t, locale } = useI18n();
  const { request } = useAuth();
  const [tab, setTab] = useState<InsightsTab>('progress');
  const [windowDays, setWindowDays] = useState<(typeof WINDOW_OPTIONS)[number]>(14);

  const [progress, setProgress] = useState<BoardProgressResponse | null>(null);
  const [progressLoading, setProgressLoading] = useState(false);
  const [progressError, setProgressError] = useState<string | null>(null);
  const progressControllerRef = useRef<AbortController | null>(null);

  const [activityItems, setActivityItems] = useState<BoardActivityItem[]>([]);
  const [activityPage, setActivityPage] = useState(0);
  const [activityTotal, setActivityTotal] = useState(0);
  const [activityTotalPages, setActivityTotalPages] = useState(0);
  const [activityLoading, setActivityLoading] = useState(false);
  const [activityLoadingMore, setActivityLoadingMore] = useState(false);
  const [activityError, setActivityError] = useState<string | null>(null);
  const activityControllerRef = useRef<AbortController | null>(null);

  const loadProgress = useCallback(async (days: number) => {
    progressControllerRef.current?.abort();
    const controller = new AbortController();
    progressControllerRef.current = controller;
    setProgressLoading(true);
    setProgressError(null);
    try {
      const data = await getBoardProgress(request, boardId, days, controller.signal);
      if (!controller.signal.aborted) {
        if (!Array.isArray(data?.dailySeries) || !Array.isArray(data?.priorities)) {
          throw new Error(translate('insights.progressFailed'));
        }
        setProgress(data);
      }
    } catch (reason) {
      if (!controller.signal.aborted) {
        setProgressError(formatAnalyticsError(reason));
      }
    } finally {
      if (!controller.signal.aborted) {
        setProgressLoading(false);
      }
    }
  }, [boardId, request]);

  const loadActivity = useCallback(async (targetPage: number, append: boolean) => {
    activityControllerRef.current?.abort();
    const controller = new AbortController();
    activityControllerRef.current = controller;
    if (append) {
      setActivityLoadingMore(true);
    } else {
      setActivityLoading(true);
    }
    setActivityError(null);
    try {
      const data = await listBoardActivity(request, boardId, targetPage, ACTIVITY_PAGE_SIZE, controller.signal);
      if (controller.signal.aborted) return;
      if (!Array.isArray(data?.items)) throw new Error(translate('insights.activityFailed'));
      setActivityItems((current) => (append ? [...current, ...data.items] : data.items));
      setActivityPage(data.page);
      setActivityTotal(data.totalElements);
      setActivityTotalPages(data.totalPages);
    } catch (reason) {
      if (!controller.signal.aborted) {
        setActivityError(formatAnalyticsError(reason));
      }
    } finally {
      if (!controller.signal.aborted) {
        setActivityLoading(false);
        setActivityLoadingMore(false);
      }
    }
  }, [boardId, request]);

  useEffect(() => {
    if (tab === 'progress') {
      void loadProgress(windowDays);
    }
  }, [tab, windowDays, refreshVersion, loadProgress]);

  useEffect(() => {
    if (tab === 'activity') {
      void loadActivity(0, false);
    }
  }, [tab, refreshVersion, loadActivity]);

  useEffect(() => () => {
    progressControllerRef.current?.abort();
    activityControllerRef.current?.abort();
  }, []);

  const totalTasks = progress?.totalTasks ?? 0;
  const pct = (value: number) => (totalTasks > 0 ? Math.round((value * 100) / totalTasks) : 0);

  return (
    <section
      data-testid="board-insights-panel"
      aria-label={t('insights.dialogTitle', { boardName })}
      className="mb-4 rounded-2xl border border-slate-200/90 bg-white p-4 shadow-xs sm:p-5"
    >
      {/* Header & Tabs */}
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200/80 pb-3">
        <div className="flex flex-wrap items-center gap-2">
          <div role="tablist" aria-label={t('insights.viewMode')} className="inline-flex rounded-xl bg-slate-100 p-1">
            <button
              type="button"
              role="tab"
              aria-selected={tab === 'progress'}
              onClick={() => setTab('progress')}
              className={clsx(
                'inline-flex min-h-8 items-center gap-1.5 rounded-lg px-3 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                tab === 'progress'
                  ? 'bg-white text-indigo-700 shadow-2xs'
                  : 'text-slate-600 hover:text-slate-900',
              )}
            >
              <BarChartIcon className="size-3.5" />
              <span>{t('insights.progress')}</span>
            </button>
            <button
              type="button"
              role="tab"
              aria-selected={tab === 'activity'}
              onClick={() => setTab('activity')}
              className={clsx(
                'inline-flex min-h-8 items-center gap-1.5 rounded-lg px-3 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                tab === 'activity'
                  ? 'bg-white text-indigo-700 shadow-2xs'
                  : 'text-slate-600 hover:text-slate-900',
              )}
            >
              <HistoryIcon className="size-3.5" />
              <span>{t('insights.activity')}</span>
              {activityTotal > 0 && (
                <span className="tabular-nums rounded-full bg-indigo-50 px-1.5 py-0.5 text-[10px] font-bold text-indigo-700">
                  {activityTotal}
                </span>
              )}
            </button>
          </div>

          {tab === 'progress' && (
            <div className="inline-flex items-center gap-1 rounded-xl border border-slate-200/90 bg-slate-50/80 p-0.5">
              {WINDOW_OPTIONS.map((days) => (
                <button
                  key={days}
                  type="button"
                  onClick={() => setWindowDays(days)}
                  aria-pressed={windowDays === days}
                  className={clsx(
                    'min-h-7 rounded-lg px-2.5 text-[11px] font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                    windowDays === days
                      ? 'bg-indigo-600 text-white'
                      : 'text-slate-600 hover:bg-white hover:text-slate-900',
                  )}
                >
                  {t('insights.days', { days })}
                </button>
              ))}
            </div>
          )}
        </div>

        <div className="flex items-center gap-1.5">
          <button
            type="button"
            onClick={() => (tab === 'progress' ? void loadProgress(windowDays) : void loadActivity(0, false))}
            disabled={tab === 'progress' ? progressLoading : activityLoading}
            aria-label={t('insights.refresh')}
            className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-2.5 text-xs font-semibold text-slate-600 transition hover:bg-slate-50 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            <RefreshIcon className={(tab === 'progress' ? progressLoading : activityLoading) ? 'size-3.5 animate-spin' : 'size-3.5'} />
            <span className="hidden sm:inline">{t('automation.refresh')}</span>
          </button>
          <button
            type="button"
            onClick={onClose}
            aria-label={t('insights.close')}
            className="inline-flex size-8 items-center justify-center rounded-lg text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <XIcon className="size-4" />
          </button>
        </div>
      </div>

      {/* Tab 1: Progress Dashboard */}
      {tab === 'progress' && (
        <div role="tabpanel" className="mt-4 space-y-4">
          {progressLoading && !progress && (
            <div className="flex items-center gap-2 py-6 text-sm text-slate-500" role="status">
              <LoadingSpinner className="size-4 text-indigo-600" />
              <span>{t('insights.loading')}</span>
            </div>
          )}

          {progressError && (
            <div role="alert" className="rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-700">
              {progressError}
            </div>
          )}

          {progress && (
            <>
              {/* KPI Row */}
              <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
                <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">{t('charts.statusDone')}</div>
                  <div className="mt-1 flex items-baseline gap-2">
                    <span className="tabular-nums text-2xl font-extrabold text-emerald-700">
                      {progress.completionRatePercent}%
                    </span>
                    <span className="tabular-nums text-xs font-medium text-slate-600">
                      ({progress.doneTasks}/{progress.totalTasks})
                    </span>
                  </div>
                </div>

                <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">{t('insights.doing')}</div>
                  <div className="mt-1 flex items-baseline gap-2">
                    <span className="tabular-nums text-2xl font-extrabold text-indigo-700">
                      {progress.inProgressTasks + progress.inReviewTasks}
                    </span>
                    <span className="tabular-nums text-xs text-slate-500">
                      {t('insights.doingSplit', { inProgressTasks: progress.inProgressTasks, inReviewTasks: progress.inReviewTasks })}
                    </span>
                  </div>
                </div>

                <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">{t('insights.pending')}</div>
                  <div className="mt-1 flex items-baseline gap-2">
                    <span className="tabular-nums text-2xl font-extrabold text-slate-900">
                      {progress.pendingTasks}
                    </span>
                    <span className="tabular-nums text-xs text-slate-500">
                      {progress.todoTasks} To Do
                    </span>
                  </div>
                </div>

                <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                  <div className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">{t('insights.attention')}</div>
                  <div className="mt-1 flex items-baseline gap-2">
                    <span className={clsx(
                      'tabular-nums text-2xl font-extrabold',
                      progress.overdueTasks > 0 ? 'text-rose-600' : 'text-slate-900',
                    )}>
                      {progress.overdueTasks}
                    </span>
                    <span className="tabular-nums text-xs text-slate-500">
                      {t('insights.overdueSplit', { unassignedTasks: progress.unassignedTasks })}
                    </span>
                  </div>
                </div>
              </div>

              {/* Stacked Status Distribution Bar */}
              <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
                  <span className="font-bold uppercase tracking-wide text-slate-700">{t('insights.byStatus')}</span>
                  <div className="flex flex-wrap items-center gap-3 text-[11px] text-slate-600">
                    <span>To Do: <strong className="tabular-nums text-slate-900">{progress.todoTasks}</strong></span>
                    <span>In Progress: <strong className="tabular-nums text-indigo-700">{progress.inProgressTasks}</strong></span>
                    <span>In Review: <strong className="tabular-nums text-amber-700">{progress.inReviewTasks}</strong></span>
                    <span>Done: <strong className="tabular-nums text-emerald-700">{progress.doneTasks}</strong></span>
                  </div>
                </div>
                <div className="mt-2.5 flex h-2.5 w-full overflow-hidden rounded-full bg-slate-200/80" aria-hidden="true">
                  {progress.doneTasks > 0 && <span className="bg-emerald-500 transition-all" style={{ width: `${pct(progress.doneTasks)}%` }} />}
                  {progress.inReviewTasks > 0 && <span className="bg-amber-400 transition-all" style={{ width: `${pct(progress.inReviewTasks)}%` }} />}
                  {progress.inProgressTasks > 0 && <span className="bg-indigo-500 transition-all" style={{ width: `${pct(progress.inProgressTasks)}%` }} />}
                  {progress.todoTasks > 0 && <span className="bg-slate-400 transition-all" style={{ width: `${pct(progress.todoTasks)}%` }} />}
                </div>
              </div>

              {/* Daily Chart + Priority Breakdown */}
              <div className="grid grid-cols-1 gap-4 lg:grid-cols-3">
                <div className="lg:col-span-2">
                  <ProgressDailyChart series={progress.dailySeries} />
                </div>

                <div className="rounded-2xl border border-slate-200/90 bg-slate-50/70 p-3.5">
                  <h3 className="text-xs font-bold uppercase tracking-wide text-slate-700">{t('insights.byPriority')}</h3>
                  <ul className="mt-3 space-y-2.5">
                    {progress.priorities.map((entry) => {
                      const meta = PRIORITY_META[entry.priority];
                      const donePct = entry.totalCount > 0 ? Math.round((entry.doneCount * 100) / entry.totalCount) : 0;
                      return (
                        <li key={entry.priority} className="space-y-1">
                          <div className="flex items-center justify-between text-xs">
                            <span className={clsx('inline-flex rounded-md px-1.5 py-0.5 text-[11px] font-semibold ring-1 ring-inset', meta.badge)}>
                              {t(meta.labelKey)}
                            </span>
                            <span className="tabular-nums text-slate-600">
                              <strong className="text-slate-900">{entry.doneCount}</strong>/{entry.totalCount}{' '}{t('insights.doneOfTotal')}
                            </span>
                          </div>
                          <div className="h-1.5 w-full overflow-hidden rounded-full bg-slate-200/80">
                            <div className={clsx('h-full rounded-full transition-all', meta.bar)} style={{ width: `${donePct}%` }} />
                          </div>
                        </li>
                      );
                    })}
                  </ul>
                </div>
              </div>
            </>
          )}
        </div>
      )}

      {/* Tab 2: Board Activity Feed */}
      {tab === 'activity' && (
        <div role="tabpanel" className="mt-4">
          {activityLoading && activityItems.length === 0 && (
            <div className="flex items-center gap-2 py-6 text-sm text-slate-500" role="status">
              <LoadingSpinner className="size-4 text-indigo-600" />
              <span>{t('insights.loadingActivity')}</span>
            </div>
          )}

          {activityError && (
            <div role="alert" className="rounded-xl border border-rose-200 bg-rose-50 px-3.5 py-2.5 text-xs font-medium text-rose-700">
              {activityError}
            </div>
          )}

          {!activityLoading && !activityError && activityItems.length === 0 && (
            <p className="py-4 text-center text-xs text-slate-500">{t('insights.noActivity')}</p>
          )}

          {activityItems.length > 0 && (
            <ol className="max-h-96 divide-y divide-slate-100 overflow-y-auto pr-1">
              {activityItems.map((item) => {
                const actor = resolveActivityActorName(item, membersById);
                const isClickableTask = item.resourceType === 'TASK' && item.action !== 'DELETE' && Boolean(item.resourceLabel);
                const exactTime = new Intl.DateTimeFormat(locale, {
                  dateStyle: 'short',
                  timeStyle: 'short',
                }).format(new Date(item.createdAt));

                return (
                  <li key={item.id} className="flex items-start gap-3 py-2.5">
                    {actor.isGit ? (
                      <span className="mt-0.5 grid size-7 shrink-0 place-items-center rounded-full bg-indigo-100 text-indigo-700">
                        <GitBranchIcon className="size-3.5" />
                      </span>
                    ) : (
                      <Avatar
                        seed={item.actorId ?? 'deleted'}
                        name={actor.label}
                        avatarUrl={actor.avatarUrl}
                        size="sm"
                      />
                    )}
                    <div className="min-w-0 flex-1 text-xs leading-5">
                      <div className="flex flex-wrap items-center gap-1.5 text-slate-700">
                        <span className={actor.isGit ? 'font-bold text-indigo-700' : actor.isDeleted ? 'italic text-slate-500' : 'font-semibold text-slate-900'}>
                          {actor.label}
                        </span>
                        <span>{describeActivityAction(item, !isClickableTask, t)}</span>
                        {isClickableTask && (
                          <button
                            type="button"
                            onClick={() => onSelectTask(item.resourceId)}
                            className="inline-flex max-w-xs truncate rounded-md bg-slate-100 px-1.5 py-0.5 font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                          >
                            {item.resourceLabel}
                          </button>
                        )}
                      </div>
                      <time dateTime={item.createdAt} title={exactTime} className="block text-xs tabular-nums text-slate-600">
                        {formatRelativeTime(item.createdAt, undefined, locale)} · {exactTime}
                      </time>
                    </div>
                  </li>
                );
              })}
            </ol>
          )}

          {activityPage + 1 < activityTotalPages && (
            <button
              type="button"
              onClick={() => void loadActivity(activityPage + 1, true)}
              disabled={activityLoadingMore}
              className="mt-3 inline-flex min-h-9 w-full items-center justify-center gap-1.5 rounded-xl border border-slate-200 bg-slate-50 px-3 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
            >
              {activityLoadingMore && <LoadingSpinner className="size-3.5 text-indigo-600" />}
              <span>{activityLoadingMore ? t('insights.loadingMore') : t('insights.loadMore')}</span>
            </button>
          )}
        </div>
      )}
    </section>
  );
}
