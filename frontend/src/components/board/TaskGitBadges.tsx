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
    className: 'bg-emerald-50 text-emerald-700 ring-emerald-200/90 hover:bg-emerald-100/80',
  },
  MERGED: {
    label: 'taskGitBadges.merged',
    className: 'bg-violet-50 text-violet-700 ring-violet-200/90 hover:bg-violet-100/80',
  },
  CLOSED: {
    label: 'taskGitBadges.closed',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
  },
};

export const CI_STATUS_META: Record<
  CiStatus,
  { label: MessageKey; className: string; kind: 'danger' | 'success' | 'running' | 'warning' | 'neutral' }
> = {
  FAILED: {
    label: 'taskGitBadges.ciFailed',
    className: 'bg-rose-50 text-rose-700 ring-rose-300/90 font-bold hover:bg-rose-100/85',
    kind: 'danger',
  },
  SUCCESS: {
    label: 'taskGitBadges.ciPassed',
    className: 'bg-emerald-50 text-emerald-700 ring-emerald-200/80 hover:bg-emerald-100/75',
    kind: 'success',
  },
  RUNNING: {
    label: 'taskGitBadges.ciRunning',
    className: 'bg-sky-50 text-sky-700 ring-sky-200/90 hover:bg-sky-100/75',
    kind: 'running',
  },
  PENDING: {
    label: 'taskGitBadges.ciPending',
    className: 'bg-sky-50 text-sky-700 ring-sky-200/90 hover:bg-sky-100/75',
    kind: 'running',
  },
  TIMED_OUT: {
    label: 'taskGitBadges.ciTimedOut',
    className: 'bg-amber-50 text-amber-800 ring-amber-200/90 hover:bg-amber-100/75',
    kind: 'warning',
  },
  ACTION_REQUIRED: {
    label: 'taskGitBadges.ciNeedsAction',
    className: 'bg-amber-50 text-amber-800 ring-amber-200/90 hover:bg-amber-100/75',
    kind: 'warning',
  },
  CANCELLED: {
    label: 'taskGitBadges.ciCancelled',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
    kind: 'neutral',
  },
  SKIPPED: {
    label: 'taskGitBadges.ciSkipped',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
    kind: 'neutral',
  },
  NEUTRAL: {
    label: 'taskGitBadges.ciOther',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
    kind: 'neutral',
  },
  STALE: {
    label: 'taskGitBadges.ciStale',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
    kind: 'neutral',
  },
  UNKNOWN: {
    label: 'taskGitBadges.ciOther',
    className: 'bg-slate-100 text-slate-600 ring-slate-200/90 hover:bg-slate-200/75',
    kind: 'neutral',
  },
};

function stopInteraction(event: MouseEvent | PointerEvent) {
  event.stopPropagation();
}

function CiStatusIcon({ kind }: { kind: 'danger' | 'success' | 'running' | 'warning' | 'neutral' }) {
  if (kind === 'danger') return <AlertTriangleIcon className="size-3 shrink-0" />;
  if (kind === 'success') return <CheckCircleIcon className="size-3 shrink-0" />;
  if (kind === 'running') return <LoadingSpinner className="size-3 shrink-0" />;
  if (kind === 'warning') return <AlertCircleIcon className="size-3 shrink-0" />;
  return <InfoIcon className="size-3 shrink-0" />;
}

const BADGE_BASE =
  'inline-flex min-h-6 max-w-full items-center gap-1 rounded-md px-1.5 py-0.5 text-[11px] font-semibold leading-4 ring-1 ring-inset transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500';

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
      ? 'bg-slate-100/90 text-slate-600 ring-slate-300/90 border border-dashed border-slate-300 opacity-85 hover:bg-slate-200/80'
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
      className="mt-2.5 flex flex-wrap items-center gap-1.5"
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
            className={clsx(
              BADGE_BASE,
              'bg-slate-100 text-slate-700 ring-slate-200/90 hover:bg-indigo-50 hover:text-indigo-700 hover:ring-indigo-200',
            )}
          >
            <GitCommitIcon className="size-3 shrink-0" />
            <span className="tabular-nums">{commitCount}</span>
          </a>
        ) : (
          <span
            title={commitTitle}
            aria-label={commitAria}
            className={clsx(BADGE_BASE, 'bg-slate-100 text-slate-700 ring-slate-200/90')}
          >
            <GitCommitIcon className="size-3 shrink-0" />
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
              ? <GitMergeIcon className="size-3 shrink-0" />
              : <GitPullRequestIcon className="size-3 shrink-0" />}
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
              ? <GitMergeIcon className="size-3 shrink-0" />
              : <GitPullRequestIcon className="size-3 shrink-0" />}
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
            <span className="truncate">{ciLabel}</span>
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
            <span className="truncate">{ciLabel}</span>
          </span>
        )
      )}
    </div>
  );
}
