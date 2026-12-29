import type { MouseEvent, PointerEvent } from 'react';
import clsx from 'clsx';
import {
  hasGitOrCiActivity,
  isSafeGitHubUrl,
  type CiStatus,
  type PullRequestStatus,
  type TaskGitSummary,
} from '../../types/gitci';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  CheckCircleIcon,
  GitCommitIcon,
  GitMergeIcon,
  GitPullRequestIcon,
  InfoIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import type { MessageKey } from '../../i18n/messages.vi';

export const PR_STATUS_META: Record<PullRequestStatus, { label: MessageKey; className: string }> = {
  OPEN: {
    label: 'taskGitBadges.open',
    className: 'text-emerald-700',
  },
  MERGED: {
    label: 'taskGitBadges.merged',
    className: 'text-violet-700',
  },
  CLOSED: {
    label: 'taskGitBadges.closed',
    className: 'text-slate-600',
  },
};

export const CI_STATUS_META: Record<
  CiStatus,
  { label: MessageKey; className: string; kind: 'danger' | 'success' | 'running' | 'warning' | 'neutral' }
> = {
  FAILED: {
    label: 'taskGitBadges.ciFailed',
    className: 'text-rose-700',
    kind: 'danger',
  },
  SUCCESS: {
    label: 'taskGitBadges.ciPassed',
    className: 'text-emerald-700',
    kind: 'success',
  },
  RUNNING: {
    label: 'taskGitBadges.ciRunning',
    className: 'text-sky-700',
    kind: 'running',
  },
  PENDING: {
    label: 'taskGitBadges.ciPending',
    className: 'text-sky-700',
    kind: 'running',
  },
  TIMED_OUT: {
    label: 'taskGitBadges.ciTimedOut',
    className: 'text-amber-800',
    kind: 'warning',
  },
  ACTION_REQUIRED: {
    label: 'taskGitBadges.ciNeedsAction',
    className: 'text-amber-800',
    kind: 'warning',
  },
  CANCELLED: {
    label: 'taskGitBadges.ciCancelled',
    className: 'text-slate-600',
    kind: 'neutral',
  },
  SKIPPED: {
    label: 'taskGitBadges.ciSkipped',
    className: 'text-slate-600',
    kind: 'neutral',
  },
  NEUTRAL: {
    label: 'taskGitBadges.ciOther',
    className: 'text-slate-600',
    kind: 'neutral',
  },
  STALE: {
    label: 'taskGitBadges.ciStale',
    className: 'text-slate-600',
    kind: 'neutral',
  },
  UNKNOWN: {
    label: 'taskGitBadges.ciOther',
    className: 'text-slate-600',
    kind: 'neutral',
  },
};

function stopInteraction(event: MouseEvent | PointerEvent) {
  event.stopPropagation();
}

function CiStatusIcon({ kind }: { kind: 'danger' | 'success' | 'running' | 'warning' | 'neutral' }) {
  if (kind === 'danger') return <AlertTriangleIcon className="size-3.5 shrink-0" />;
  if (kind === 'success') return <CheckCircleIcon className="size-3.5 shrink-0" />;
  if (kind === 'running') return <LoadingSpinner className="size-3.5 shrink-0" />;
  if (kind === 'warning') return <AlertCircleIcon className="size-3.5 shrink-0" />;
  return <InfoIcon className="size-3.5 shrink-0" />;
}

const BADGE_BASE =
  'relative inline-flex min-h-5 items-center gap-0.5 rounded text-xs font-semibold leading-4 after:absolute after:-inset-x-0.5 after:-inset-y-1 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500';

/** Compact, accessible Git commit, PR, and CI status badges rendered directly on TaskCard. */
export function TaskGitBadges({ summary }: { summary?: TaskGitSummary }) {
  const { t } = useI18n();
  if (!summary || !hasGitOrCiActivity(summary)) return null;

  const { commitCount, latestCommit, prCount, primaryPr, ci } = summary;
  const commitUrl = latestCommit && isSafeGitHubUrl(latestCommit.url) ? latestCommit.url : null;
  const prUrl = primaryPr && isSafeGitHubUrl(primaryPr.url) ? primaryPr.url : null;
  const ciUrl = ci && isSafeGitHubUrl(ci.url) ? ci.url : null;

  const commitTitle = latestCommit
    ? `${latestCommit.shortSha}: ${latestCommit.messagePreview || t('taskGitActivity.linkedCommit')} (${latestCommit.repositoryName})${commitCount > 1 ? t('taskGitBadges.commitsInTotal', { commitCount }) : ''}`
    : t('taskGitBadges.linkedCommits', { commitCount });

  const commitAria = latestCommit && commitUrl
    ? t('taskGitBadges.linkedCommitsOpenTheLatest', { commitCount, shortSha: latestCommit.shortSha })
    : t('taskGitBadges.linkedCommits', { commitCount });

  const prMeta = primaryPr ? PR_STATUS_META[primaryPr.status] : null;
  const prTitle = primaryPr && prMeta
    ? `PR #${primaryPr.prNumber} (${t(prMeta.label)}): ${primaryPr.title} (${primaryPr.repositoryName})${prCount > 1 ? t('taskGitBadges.prsInTotal', { prCount }) : ''}`
    : '';
  const prAria = primaryPr && prMeta
    ? `Pull Request #${primaryPr.prNumber} (${t(prMeta.label)})${prCount > 1 ? t('taskGitBadges.prsInTotal2', { prCount }) : ''}${prUrl ? t('taskGitBadges.opensOnGithubInA') : ''}`
    : '';

  const ciMeta = ci ? CI_STATUS_META[ci.status] : null;
  const ciBaseLabel = ci && ciMeta
    ? ci.status === 'FAILED' && ci.failedRunCount > 1
      ? `${t(ciMeta.label)} (${ci.failedRunCount})`
      : t(ciMeta.label)
    : '';
  const ciIsStale = Boolean(ci?.staleForLatestCommit);
  const ciLabel = ci && ciMeta
    ? ciIsStale && ci.status !== 'STALE'
      ? t('taskGitBadges.outdated', { ciBaseLabel })
      : ciBaseLabel
    : '';
  const ciBadgeClassName = ci && ciMeta
    ? ciIsStale
      ? 'border-b border-dashed border-slate-400 text-slate-600'
      : ciMeta.className
    : '';
  const ciTitle = ci && ciMeta
    ? t('taskGitBadges.runAttempt', { ciBaseLabel, runId: ci.runId, runAttempt: ci.runAttempt, value: ci.commitSha.slice(0, 7), repositoryName: ci.repositoryName, value2: ciIsStale ? t('taskGitBadges.resultOfAnEarlierCommit') : '' })
    : '';
  const ciAria = ci && ciMeta
    ? t('taskGitBadges.on', { ciLabel, repositoryName: ci.repositoryName, value: ciIsStale ? t('taskGitBadges.resultOfAnEarlierCommit2') : '', value2: ciUrl ? t('taskGitBadges.opensDetailsOnGithubActions') : '' })
    : '';

  return (
    <div
      className="flex flex-wrap items-center gap-x-2 gap-y-0.5"
      role="group"
      aria-label={t('taskGitBadges.gitAndCiInformation')}
      data-testid="task-git-badges"
    >
      {commitCount > 0 && (
        commitUrl ? (
          <a
            href={commitUrl}
            target="_blank"
            rel="noopener noreferrer"
            onClick={stopInteraction}
            onPointerDown={stopInteraction}
            title={commitTitle}
            aria-label={commitAria}
            className={clsx(BADGE_BASE, 'text-slate-600')}
          >
            <GitCommitIcon className="size-3.5 shrink-0" />
            <span className="tabular-nums">{commitCount}</span>
          </a>
        ) : (
          <span
            title={commitTitle}
            aria-label={commitAria}
            className={clsx(BADGE_BASE, 'text-slate-600')}
          >
            <GitCommitIcon className="size-3.5 shrink-0" />
            <span className="tabular-nums">{commitCount}</span>
          </span>
        )
      )}

      {prCount > 0 && primaryPr && prMeta && (
        prUrl ? (
          <a
            href={prUrl}
            target="_blank"
            rel="noopener noreferrer"
            onClick={stopInteraction}
            onPointerDown={stopInteraction}
            title={prTitle}
            aria-label={prAria}
            className={clsx(BADGE_BASE, prMeta.className)}
          >
            {primaryPr.status === 'MERGED'
              ? <GitMergeIcon className="size-3.5 shrink-0" />
              : <GitPullRequestIcon className="size-3.5 shrink-0" />}
            <span className="tabular-nums truncate">
              #{primaryPr.prNumber}
              {prCount > 1 ? ` +${prCount - 1}` : ''}
            </span>
          </a>
        ) : (
          <span
            title={prTitle}
            aria-label={prAria}
            className={clsx(BADGE_BASE, prMeta.className)}
          >
            {primaryPr.status === 'MERGED'
              ? <GitMergeIcon className="size-3.5 shrink-0" />
              : <GitPullRequestIcon className="size-3.5 shrink-0" />}
            <span className="tabular-nums truncate">
              #{primaryPr.prNumber}
              {prCount > 1 ? ` +${prCount - 1}` : ''}
            </span>
          </span>
        )
      )}

      {ci && ciMeta && (
        ciUrl ? (
          <a
            href={ciUrl}
            target="_blank"
            rel="noopener noreferrer"
            onClick={stopInteraction}
            onPointerDown={stopInteraction}
            title={ciTitle}
            aria-label={ciAria}
            data-ci-status={ci.status}
            data-ci-stale={ciIsStale ? 'true' : 'false'}
            className={clsx(BADGE_BASE, ciBadgeClassName)}
          >
            <CiStatusIcon kind={ciMeta.kind} />
            <span className="sr-only">{ciLabel}</span>
          </a>
        ) : (
          <span
            title={ciTitle}
            aria-label={ciAria}
            data-ci-status={ci.status}
            data-ci-stale={ciIsStale ? 'true' : 'false'}
            className={clsx(BADGE_BASE, ciBadgeClassName)}
          >
            <CiStatusIcon kind={ciMeta.kind} />
            <span className="sr-only">{ciLabel}</span>
          </span>
        )
      )}
    </div>
  );
}
