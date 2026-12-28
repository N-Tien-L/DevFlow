import { useCallback, useEffect, useId, useRef, useState } from 'react';
import clsx from 'clsx';
import { fetchTaskGitActivity } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { ApiError } from '../../types/board';
import { isSafeGitHubUrl, type TaskGitActivityResponse } from '../../types/gitci';
import {
  AlertCircleIcon,
  ExternalLinkIcon,
  GitBranchIcon,
  GitCommitIcon,
  GitMergeIcon,
  GitPullRequestIcon,
  RefreshIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { CiFailureClustersPanel } from './CiFailureClustersPanel';
import { CI_STATUS_META, PR_STATUS_META } from './TaskGitBadges';
import { useStableT } from '../../utils/useStableT';

interface TaskGitActivitySectionProps {
  workspaceId: string;
  taskId: string;
  refreshVersion?: number;
  /** Reports whether the loaded activity holds a failed run, so other panels need not read it again. */
  onFailedCi?(state: FailedCiState): void;
}

/** `runKey` identifies the linked failed runs; null when there is none. */
export type FailedCiState =
  | { status: 'loading' }
  | { status: 'unavailable' }
  | { status: 'ready'; runKey: string | null };

function failedCiState(activity: TaskGitActivityResponse | null): FailedCiState {
  if (!activity) return { status: 'unavailable' };
  const failed = activity.ciRuns
    .filter((run) => run.status === 'FAILED')
    .map((run) => `${run.repositoryId ?? run.repositoryName}:${run.runId}:${run.runAttempt}`)
    .sort();
  return { status: 'ready', runKey: failed.length > 0 ? failed.join(',') : null };
}

/** Git & CI drill-down inside TaskDetailModal, scoped independently of the task draft. */
export function TaskGitActivitySection(props: TaskGitActivitySectionProps) {
  const { sessionGeneration, user } = useAuth();
  return <ScopedTaskGitActivity key={JSON.stringify([sessionGeneration, user?.id, props.workspaceId, props.taskId])} {...props} />;
}

function ScopedTaskGitActivity({
  workspaceId,
  taskId,
  refreshVersion = 0,
  onFailedCi,
}: TaskGitActivitySectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [activity, setActivity] = useState<TaskGitActivityResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [clusterRepositoryId, setClusterRepositoryId] = useState<string | null>(null);
  const clusterPanelId = useId();
  const sequenceRef = useRef(0);
  const controllerRef = useRef<AbortController | null>(null);

  const load = useCallback(async () => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const seq = ++sequenceRef.current;
    setLoading(true);
    setError(null);
    try {
      const data = await fetchTaskGitActivity(request, workspaceId, taskId, controller.signal);
      if (controller.signal.aborted || seq !== sequenceRef.current) return;
      setActivity(data);
      onFailedCi?.(failedCiState(data));
    } catch (reason) {
      if (
        controller.signal.aborted ||
        seq !== sequenceRef.current ||
        (reason instanceof DOMException && reason.name === 'AbortError') ||
        (reason instanceof Error && reason.name === 'AbortError')
      ) {
        return;
      }
      onFailedCi?.({ status: 'unavailable' });
      if (reason instanceof ApiError && reason.status === 429) {
        setError(t('taskGitActivity.gitCiActivityIsRate', { value: reason.problem?.retryAfterSeconds ?? 5 }));
      } else {
        setError(t('taskGitActivity.couldNotLoadGitCi'));
      }
    } finally {
      if (controllerRef.current === controller) controllerRef.current = null;
      if (!controller.signal.aborted && seq === sequenceRef.current) setLoading(false);
    }
  }, [onFailedCi, request, taskId, workspaceId, t]);

  useEffect(() => {
    void load();
    return () => {
      controllerRef.current?.abort();
      controllerRef.current = null;
    };
  }, [load, refreshVersion]);

  const hasData = Boolean(
    activity && (activity.totalCommits > 0 || activity.totalPullRequests > 0 || activity.totalCiRuns > 0),
  );
  const repositories = new Map<string, string>();
  for (const run of activity?.ciRuns ?? []) {
    if (run.repositoryId) repositories.set(run.repositoryId, run.repositoryName);
  }
  const clusterRepositoryName = clusterRepositoryId ? repositories.get(clusterRepositoryId) : undefined;

  return (
    <section
      className="space-y-3 min-w-0 border-t border-[var(--df-border)] pt-4"
      aria-label={t('taskGitActivity.gitAndCiActivity')}
      data-testid="task-git-activity-section"
    >
      <div className="flex items-center justify-between gap-2">
        <h3 className="inline-flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-[var(--df-ink-muted)]">
          <GitBranchIcon className="size-3.5 text-[var(--df-ink-muted)]" />
          <span>{t('taskGitActivity.gitCiActivity')}</span>
        </h3>
        <button
          type="button"
          disabled={loading}
          onClick={() => void load()}
          aria-label={t('taskGitActivity.reloadGitAndCiActivity')}
          className="inline-flex size-7 items-center justify-center rounded-lg text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface-subtle)] hover:text-[var(--df-brand)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--df-brand)] disabled:opacity-45"
        >
          <RefreshIcon className={clsx('size-3.5', loading && 'animate-spin motion-reduce:animate-none')} />
        </button>
      </div>

      {loading && !activity && (
        <div className="flex items-center gap-2 text-xs text-slate-500" role="status">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          <span>{t('taskGitActivity.loadingGitCiData')}</span>
        </div>
      )}

      {error && (
        <div className="rounded-xl border border-rose-200 bg-rose-50/90 p-2.5 text-xs text-rose-800" role="alert">
          <div className="flex items-start gap-2">
            <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
            <div className="min-w-0 flex-1">
              <p>{error}</p>
              <button
                type="button"
                onClick={() => void load()}
                className="mt-1.5 font-semibold text-rose-700 underline hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
              >
                {t('common.reload')}
              </button>
            </div>
          </div>
        </div>
      )}

      {!loading && !error && !hasData && (
        <p className="text-xs leading-5 text-slate-500">
          {t('taskGitActivity.noCommitsPullRequestsOr')}
        </p>
      )}

      {activity && hasData && (
        <div className="space-y-3.5 text-xs">
          {activity.ciRuns.length > 0 && (
            <div className="space-y-1.5">
              <p className="font-semibold text-slate-700">
                CI Pipelines ({activity.totalCiRuns})
              </p>
              <ul className="space-y-1.5">
                {activity.ciRuns.map((run) => {
                  const meta = CI_STATUS_META[run.status];
                  const safeUrl = isSafeGitHubUrl(run.url) ? run.url : null;
                  const content = (
                    <>
                      <span className={clsx('shrink-0 rounded px-1.5 py-0.5 text-[10px] font-bold ring-1 ring-inset', meta.className)}>
                        {t(meta.label)}
                      </span>
                      <span className="min-w-0 flex-1 truncate text-slate-700">
                        {t('taskGitActivity.runAttempt', { runId: run.runId, runAttempt: run.runAttempt })}{' '}<span className="font-mono-code text-slate-500">{run.commitSha.slice(0, 7)}</span>
                      </span>
                      {safeUrl && <ExternalLinkIcon className="size-3 shrink-0 text-slate-400" />}
                    </>
                  );
                  return (
                    <li key={`${run.repositoryId ?? run.repositoryName}:${run.runId}:${run.runAttempt}`}>
                      {safeUrl ? (
                        <a
                          href={safeUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="flex items-center gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80 transition hover:ring-indigo-300 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                        >
                          {content}
                        </a>
                      ) : (
                        <div className="flex items-center gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80">
                          {content}
                        </div>
                      )}
                    </li>
                  );
                })}
              </ul>
              {repositories.size > 0 && (
                <div className="space-y-2 pt-1">
                  <div role="group" aria-label={t('taskGitActivity.repositoryForCiFailureClusters')} className="flex flex-wrap items-center gap-1.5">
                    <span className="font-semibold text-slate-700">{t('taskGitActivity.viewCiFailureClusters')}</span>
                    {Array.from(repositories, ([id, name]) => (
                      <button
                        key={id}
                        type="button"
                        aria-expanded={clusterRepositoryId === id}
                        aria-controls={clusterRepositoryId === id ? clusterPanelId : undefined}
                        onClick={() => setClusterRepositoryId((current) => current === id ? null : id)}
                        className={clsx(
                          'min-h-9 max-w-full break-all rounded-lg border px-2.5 font-semibold text-indigo-700 focus-visible:outline-2 focus-visible:outline-indigo-600',
                          clusterRepositoryId === id ? 'border-indigo-300 bg-indigo-100' : 'border-slate-200 bg-white hover:border-indigo-300',
                        )}
                      >
                        {name}
                      </button>
                    ))}
                  </div>
                  {clusterRepositoryId && clusterRepositoryName && (
                    <CiFailureClustersPanel
                      key={clusterRepositoryId}
                      id={clusterPanelId}
                      workspaceId={workspaceId}
                      repositoryId={clusterRepositoryId}
                      repositoryName={clusterRepositoryName}
                      runs={activity.ciRuns}
                    />
                  )}
                </div>
              )}
            </div>
          )}

          {activity.pullRequests.length > 0 && (
            <div className="space-y-1.5">
              <p className="font-semibold text-slate-700">
                Pull Requests ({activity.totalPullRequests})
              </p>
              <ul className="space-y-1.5">
                {activity.pullRequests.map((pr) => {
                  const meta = PR_STATUS_META[pr.status];
                  const safeUrl = isSafeGitHubUrl(pr.url) ? pr.url : null;
                  const content = (
                    <>
                      {pr.status === 'MERGED'
                        ? <GitMergeIcon className="size-3.5 shrink-0 text-violet-600" />
                        : <GitPullRequestIcon className={clsx('size-3.5 shrink-0', pr.status === 'OPEN' ? 'text-emerald-600' : 'text-slate-500')} />}
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5">
                          <span className="font-mono-code font-bold text-slate-900">#{pr.prNumber}</span>
                          <span className={clsx('rounded px-1.5 py-0.5 text-[10px] font-semibold ring-1 ring-inset', meta.className)}>
                            {t(meta.label)}
                          </span>
                        </div>
                        <p className="mt-0.5 truncate text-slate-600" title={pr.title}>{pr.title}</p>
                      </div>
                      {safeUrl && <ExternalLinkIcon className="size-3 shrink-0 text-slate-400" />}
                    </>
                  );
                  return (
                    <li key={`${pr.repositoryName}#${pr.prNumber}`}>
                      {safeUrl ? (
                        <a
                          href={safeUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="flex items-start gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80 transition hover:ring-indigo-300 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                        >
                          {content}
                        </a>
                      ) : (
                        <div className="flex items-start gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80">
                          {content}
                        </div>
                      )}
                    </li>
                  );
                })}
              </ul>
            </div>
          )}

          {activity.commits.length > 0 && (
            <div className="space-y-1.5">
              <p className="font-semibold text-slate-700">
                Commits ({activity.totalCommits})
              </p>
              <ul className="space-y-1.5">
                {activity.commits.map((commit) => {
                  const safeUrl = isSafeGitHubUrl(commit.url) ? commit.url : null;
                  const content = (
                    <>
                      <GitCommitIcon className="mt-0.5 size-3.5 shrink-0 text-slate-400" />
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5">
                          <span className="font-mono-code font-semibold text-indigo-700">{commit.shortSha}</span>
                          <span className="truncate text-xs text-slate-600">{commit.repositoryName}</span>
                        </div>
                        <p className="mt-0.5 truncate text-slate-700" title={commit.messagePreview}>
                          {commit.messagePreview || t('taskGitActivity.linkedCommit')}
                        </p>
                      </div>
                      {safeUrl && <ExternalLinkIcon className="mt-0.5 size-3 shrink-0 text-slate-400" />}
                    </>
                  );
                  return (
                    <li key={`${commit.repositoryName}:${commit.sha}`}>
                      {safeUrl ? (
                        <a
                          href={safeUrl}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="flex items-start gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80 transition hover:ring-indigo-300 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                        >
                          {content}
                        </a>
                      ) : (
                        <div className="flex items-start gap-2 rounded-xl bg-white px-2.5 py-1.5 ring-1 ring-inset ring-slate-200/80">
                          {content}
                        </div>
                      )}
                    </li>
                  );
                })}
              </ul>
            </div>
          )}
        </div>
      )}
    </section>
  );
}
