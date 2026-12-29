import clsx from 'clsx';
import { Link } from 'react-router-dom';
import { retryAfterSeconds } from '../../api/problemDetail';
import type { CiTask, useBoardCiTasks } from '../../hooks/useBoardCiTasks';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { AlertCircleIcon, AlertTriangleIcon, CheckCircleIcon, ChevronRightIcon, ClockIcon, InfoIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { CI_STATUS_META } from '../board/TaskGitBadges';

export type CiFilter = 'failed' | 'passed' | 'all';

const FILTERS: { key: CiFilter; label: MessageKey; empty: MessageKey; matches(row: CiTask): boolean }[] = [
  { key: 'failed', label: 'ciAnalysis.failed', empty: 'ciAnalysis.emptyFailed', matches: ({ ci }) => ci.status === 'FAILED' },
  { key: 'passed', label: 'ciAnalysis.passed', empty: 'ciAnalysis.emptyPassed', matches: ({ ci }) => ci.status === 'SUCCESS' },
  { key: 'all', label: 'ciAnalysis.all', empty: 'ciAnalysis.emptyAll', matches: () => true },
];

/** The tab that an address names; anything else opens the failed runs. */
export function ciFilterOf(value: string | null): CiFilter {
  return FILTERS.find(({ key }) => key === value)?.key ?? 'failed';
}

const KIND_ICON = {
  danger: AlertTriangleIcon, success: CheckCircleIcon, running: ClockIcon, warning: AlertCircleIcon, neutral: InfoIcon,
} as const;

function RunResult({ ci }: Pick<CiTask, 'ci'>) {
  const { t } = useI18n();
  const meta = CI_STATUS_META[ci.status];
  const Icon = KIND_ICON[meta.kind];
  const label = ci.status === 'FAILED' ? t('ciAnalysis.runFailed', { run: ci.runId })
    : ci.status === 'SUCCESS' ? t('ciAnalysis.runPassed', { run: ci.runId })
      : t('ciAnalysis.runOther', { run: ci.runId, status: t(meta.label) });
  // The run has its own repository and commit; the pull request of the task may be another one.
  const notes = [
    ...(ci.runAttempt > 1 ? [t('ciAnalysis.attempt', { attempt: ci.runAttempt })] : []),
    ...(ci.finishedAt ? [new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'short', timeStyle: 'short' }).format(new Date(ci.finishedAt))] : []),
    ...(ci.staleForLatestCommit ? [t('ciAnalysis.staleRun')] : []),
  ];
  return (
    <div data-part="run" className="min-w-0 space-y-0.5 sm:text-right">
      <p className={clsx('flex items-center gap-2 text-sm font-semibold sm:justify-end', meta.className)}>
        <Icon className="size-[17px] shrink-0" /><span className="min-w-0 break-words">{label}</span>
      </p>
      <p className="text-xs text-[var(--df-ink-muted)] [overflow-wrap:anywhere]">{ci.repositoryName} · <code className="font-mono-code">{ci.commitSha.slice(0, 7)}</code></p>
      {notes.length > 0 && <p className="text-xs text-[var(--df-ink-muted)]">{notes.join(' · ')}</p>}
    </div>
  );
}

function CiTaskRow({ row, to }: { row: CiTask; to: string }) {
  const { t } = useI18n();
  const { task, summary, ci } = row;
  const pr = summary.primaryPr;
  return (
    <Link to={to} data-task={task.id} className="flex items-center gap-3 p-4 hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:-outline-offset-[3px] focus-visible:outline-[var(--df-brand)] sm:p-5">
      <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-3">
        <div data-part="task" className="min-w-0 space-y-1.5 [overflow-wrap:anywhere]">
          <h2 className="font-semibold">
            <span className="mr-2 text-[var(--df-brand)]">{pr ? `PR #${pr.prNumber}` : task.taskKey}</span>{task.title}
          </h2>
          <p className="text-sm text-[var(--df-ink-muted)]">
            {pr
              ? `${task.taskKey} · ${t('ciAnalysis.taskPullRequest', { repository: pr.repositoryName, branch: pr.sourceBranch })}`
              : t('ciAnalysis.noPullRequest')}
          </p>
        </div>
        <RunResult ci={ci} />
      </div>
      <ChevronRightIcon className="size-[17px] shrink-0 text-[var(--df-ink-muted)]" />
    </Link>
  );
}

/** The tabs of the prototype with the tasks of the board that have a CI run. */
export function CiTaskList({ list, filter, onFilter, hrefOf }: {
  list: ReturnType<typeof useBoardCiTasks>;
  filter: CiFilter;
  onFilter(filter: CiFilter): void;
  hrefOf(taskId: string): string;
}) {
  const { t } = useI18n();
  const { rows, loading, settled, read, total, hasMore, drifted, failedColumns } = list;
  const active = FILTERS.find(({ key }) => key === filter) ?? FILTERS[0];
  const visible = rows.filter(active.matches);
  const wait = retryAfterSeconds(list.error);
  const partial = failedColumns.length > 0;
  const incomplete = hasMore || drifted || partial;

  return (
    <div className="space-y-5">
      <div role="group" aria-label={t('ciAnalysis.tabs')} className="flex flex-wrap gap-1 border-b border-[var(--df-border)]">
        {FILTERS.map(({ key, label, matches }) => (
          <button key={key} type="button" aria-pressed={filter === key} onClick={() => onFilter(key)}
            className="flex items-center gap-2 border-b-2 border-transparent px-2 py-3 text-sm font-medium text-[var(--df-ink-muted)] hover:text-[var(--df-ink)] focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-[var(--df-brand)] aria-pressed:border-[var(--df-brand)] aria-pressed:text-[var(--df-ink)] sm:px-4">
            {t(label)}
            {settled && <span className="rounded-md bg-[var(--df-surface-subtle)] px-1.5 text-xs">{rows.filter(matches).length}</span>}
          </button>
        ))}
      </div>

      {failedColumns.length > 0 && (
        <div role="alert" className="flex flex-wrap items-center gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--destructive)]">
          <AlertCircleIcon className="size-4 shrink-0" />
          <p className="min-w-0 flex-1 break-words">
            {t('ciAnalysis.columnsFailed', { columns: failedColumns.join(', ') })}
            {wait !== undefined && ` ${t('ciAnalysis.rateLimited', { seconds: wait })}`}
          </p>
          <button type="button" className="df-tool" disabled={loading} onClick={list.reload}>{t('common.retry')}</button>
        </div>
      )}

      {(visible.length > 0 || !settled || failedColumns.length === 0) && (
        <div className="divide-y divide-[var(--df-border)] overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]" aria-busy={loading}>
          {visible.map((row) => <CiTaskRow key={row.task.id} row={row} to={hrefOf(row.task.id)} />)}
          {!settled && (
            <p role="status" className="flex items-center justify-center gap-2 p-8 text-sm text-[var(--df-ink-muted)]">
              <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('ciAnalysis.loading')}
            </p>
          )}
          {settled && visible.length === 0 && (
            <div className="space-y-3 p-8 text-center text-sm">
              <p role="status">{incomplete ? t('ciAnalysis.emptyPart', { read, total }) : t(active.empty)}</p>
              {filter !== 'all' && rows.length > 0 && (
                <button type="button" className="df-tool" onClick={() => onFilter('all')}>{t('ciAnalysis.viewAll')}</button>
              )}
            </div>
          )}
        </div>
      )}

      {settled && total > 0 && (
        <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-[var(--df-ink-muted)]">
          <p role={drifted ? 'status' : undefined} className="min-w-0">
            {t(partial ? 'ciAnalysis.coverageFailed' : hasMore || drifted ? 'ciAnalysis.coveragePart' : 'ciAnalysis.coverageAll', { read, total })}
            {drifted && ` ${t('ciAnalysis.drifted')}`}
          </p>
          {drifted && <button type="button" className="df-tool" disabled={loading} onClick={list.reload}>{t('ciAnalysis.readAgain')}</button>}
          {hasMore && (
            <button type="button" className="df-tool" disabled={loading} onClick={list.loadMore}>
              {loading && <LoadingSpinner className="size-3.5" />}{t('ciAnalysis.loadMore')}
            </button>
          )}
        </div>
      )}
    </div>
  );
}
