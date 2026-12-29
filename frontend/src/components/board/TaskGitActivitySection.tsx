import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import clsx from 'clsx';
import { fetchTaskGitActivity } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { ApiError } from '../../types/board';
import { isSafeGitHubUrl, type TaskGitActivityResponse } from '../../types/gitci';
import {
  AlertCircleIcon,
  ChevronDownIcon,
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
import { taskPanelClass, taskPanelHeadingClass } from './taskPanel';

/** The most commits that the server returns for one task. */
const MAX_COMMITS = 50;

interface TaskGitActivitySectionProps {
  workspaceId: string;
  taskId: string;
  refreshVersion?: number;
  /** Reports whether the loaded activity holds a failed run, so other panels need not read it again. */
  onFailedCi?(state: FailedCiState): void;
  /** Shows the failure groups without sending a run to them. */
  readOnly?: boolean;
}

/**
 * `runKey` identifies the linked failed runs; null when there is none. `failureId` is the first of them that the
 * server names a failure for.
 */
export type FailedCiState =
  | { status: 'loading' }
  | { status: 'unavailable' }
  | { status: 'ready'; runKey: string | null; failureId?: string | null };

function failedCiState(activity: TaskGitActivityResponse | null): FailedCiState {
  if (!activity) return { status: 'unavailable' };
  const failedRuns = activity.ciRuns.filter((run) => run.status === 'FAILED');
  const failed = failedRuns
    .map((run) => `${run.repositoryId ?? run.repositoryName}:${run.runId}:${run.runAttempt}`)
    .sort();
  return {
    status: 'ready',
    runKey: failed.length > 0 ? failed.join(',') : null,
    failureId: failedRuns.find((run) => run.failureId)?.failureId ?? null,
  };
}

/** A link to GitHub, or plain text when the address is missing or not one of GitHub. */
function GitHubLink({ url, label, className, children }: { url: string | null; label?: string; className?: string; children: ReactNode }) {
  if (!isSafeGitHubUrl(url)) return label ? null : <span className={className}>{children}</span>;
  return (
    <a href={url} target="_blank" rel="noopener noreferrer" aria-label={label}
      className={clsx('rounded-sm hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)]', className)}>
      {children}
    </a>
  );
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
  readOnly = false,
}: TaskGitActivitySectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [activity, setActivity] = useState<TaskGitActivityResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [clusterRepositoryId, setClusterRepositoryId] = useState<string | null>(null);
  const [commitsLimit, setCommitsLimit] = useState(20);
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
      const data = await fetchTaskGitActivity(request, workspaceId, taskId, controller.signal, commitsLimit);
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
  }, [commitsLimit, onFailedCi, request, taskId, workspaceId, t]);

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
  // A run names its repository and commit, not its pull request, so the runs stand under the pull requests of their repository.
  const repositoryNames = [...new Set([...(activity?.pullRequests ?? []), ...(activity?.ciRuns ?? [])].map((item) => item.repositoryName))];

  return (
    <section
      className={`space-y-3 ${taskPanelClass}`}
      aria-label={t('taskGitActivity.gitAndCiActivity')}
      data-testid="task-git-activity-section"
    >
      <div className="flex items-center justify-between gap-2">
        <h3 className={`inline-flex items-center gap-2 ${taskPanelHeadingClass}`}>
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
          {repositoryNames.map((name) => {
            const pullRequests = activity.pullRequests.filter((pr) => pr.repositoryName === name);
            const runs = activity.ciRuns.filter((run) => run.repositoryName === name);
            const repositoryId = runs.find((run) => run.repositoryId)?.repositoryId;
            return (
              <div key={name} className="space-y-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-canvas)] p-3">
                {pullRequests.length === 0 && <p className="break-all text-sm font-semibold">{name}</p>}
                {pullRequests.map((pr) => {
                  const meta = PR_STATUS_META[pr.status];
                  const Icon = pr.status === 'MERGED' ? GitMergeIcon : GitPullRequestIcon;
                  return (
                    <div key={pr.prNumber} className="space-y-1">
                      <p className="flex flex-wrap items-center gap-x-1.5 text-sm font-semibold">
                        <Icon className="size-3.5 shrink-0" />
                        <GitHubLink url={pr.url} className="min-w-0 break-all">{name}#{pr.prNumber}</GitHubLink>
                        <span className={clsx('ml-auto text-xs', meta.className)}>{t(meta.label)}</span>
                      </p>
                      <p className="break-words font-medium">{pr.title}</p>
                      <p className="break-all font-mono-code text-[11px] text-[var(--df-ink-secondary)]">{pr.sourceBranch}</p>
                    </div>
                  );
                })}
                {runs.length > 0 && (
                  <ul className={clsx('space-y-1', pullRequests.length > 0 && 'border-t border-[var(--df-border)] pt-2')}>
                    {runs.map((run) => {
                      const meta = CI_STATUS_META[run.status];
                      return (
                        <li key={`${run.runId}:${run.runAttempt}`} className="flex flex-wrap items-center justify-between gap-x-2">
                          <GitHubLink url={run.url} className="min-w-0 text-[var(--df-ink-secondary)]">
                            {t('taskGitActivity.runAttempt', { runId: run.runId, runAttempt: run.runAttempt })}{' '}
                            <span className="font-mono-code text-[11px]">{run.commitSha.slice(0, 7)}</span>
                          </GitHubLink>
                          <span className={clsx('font-medium', meta.className)}>{t(meta.label)}</span>
                        </li>
                      );
                    })}
                  </ul>
                )}
                {repositoryId && (
                  <button
                    type="button"
                    aria-expanded={clusterRepositoryId === repositoryId}
                    aria-controls={clusterRepositoryId === repositoryId ? clusterPanelId : undefined}
                    onClick={() => setClusterRepositoryId((current) => current === repositoryId ? null : repositoryId)}
                    className="inline-flex min-h-7 max-w-full items-center gap-1 break-all rounded-md px-2 text-left font-medium hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
                  >
                    {t('taskGitActivity.viewCiFailureClusters', { name })}
                    <ChevronDownIcon className={clsx('size-3 shrink-0 transition', clusterRepositoryId === repositoryId && 'rotate-180')} />
                  </button>
                )}
                {repositoryId && clusterRepositoryId === repositoryId && (
                  <CiFailureClustersPanel
                    key={repositoryId}
                    id={clusterPanelId}
                    workspaceId={workspaceId}
                    repositoryId={repositoryId}
                    repositoryName={name}
                    runs={readOnly ? [] : activity.ciRuns}
                  />
                )}
              </div>
            );
          })}

          {(activity.pullRequests.length < activity.totalPullRequests || activity.ciRuns.length < activity.totalCiRuns) && (
            <p className="text-[var(--df-ink-secondary)]">
              {t('taskGitActivity.latestOnly', {
                pullRequests: `${activity.pullRequests.length}/${activity.totalPullRequests}`, runs: `${activity.ciRuns.length}/${activity.totalCiRuns}`,
              })}
            </p>
          )}

          {activity.commits.length > 0 && (
            <div className="space-y-1.5 border-t border-[var(--df-border)] pt-3">
              <p className="flex items-center gap-1.5 text-[var(--df-ink-secondary)]">
                <GitCommitIcon className="size-3.5" />
                Commit ({activity.commits.length}/{activity.totalCommits})
              </p>
              <ul className="space-y-1.5">
                {activity.commits.map((commit) => (
                  <li key={`${commit.repositoryName}:${commit.sha}`} className="flex items-center gap-2 rounded-md border border-[var(--df-border)] px-2.5 py-1.5">
                    <p className="min-w-0 flex-1 break-words">
                      <span className="mr-1.5 font-mono-code text-[11px] text-[var(--df-brand)]">{commit.shortSha}</span>
                      {commit.messagePreview || t('taskGitActivity.linkedCommit')}
                      <span className="ml-1.5 text-[11px] text-[var(--df-ink-secondary)]">· {commit.repositoryName}</span>
                    </p>
                    {commit.url && (
                      <GitHubLink url={commit.url} label={t('taskGitActivity.openCommit', { sha: commit.shortSha })} className="shrink-0 text-[11px] text-[var(--df-brand)]">
                        {t('taskGitActivity.link')}
                      </GitHubLink>
                    )}
                  </li>
                ))}
              </ul>
              {activity.commits.length < activity.totalCommits && commitsLimit < MAX_COMMITS && (
                <button type="button" className="df-tool" disabled={loading} onClick={() => setCommitsLimit(MAX_COMMITS)}>
                  {t('taskGitActivity.moreCommits')}
                </button>
              )}
            </div>
          )}
        </div>
      )}
    </section>
  );
}
