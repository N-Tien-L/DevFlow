import { useEffect, useMemo, useState } from 'react';
import { useAuth } from '../../auth/AuthProvider';
import { scopedGitHubCheckLink, type Availability, type LinkedPullRequest, type ReviewState, type TaskPullRequestDetails } from '../../api/taskPullRequestApi';
import { retryAfterSeconds } from '../../api/problemDetail';
import {
  getTaskPullRequestKey, invalidateTaskPullRequests, loadPullRequestDetails,
  loadPullRequestPage, nextPullRequestDetailsExpiry, useTaskPullRequestCache, visiblePullRequestDetails,
} from '../../stores/taskPullRequestCache';
import { ExternalLinkIcon, RefreshIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import { type Translate } from '../../utils/translate';

const reviewLabel: Record<ReviewState, string> = {
  APPROVED: 'Approved',
  CHANGES_REQUESTED: 'Changes requested',
  PENDING: 'Pending',
};

const actionStyle = 'inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-indigo-600 disabled:opacity-45';
const linkStyle = 'inline-flex items-center gap-1 font-semibold text-indigo-700 hover:underline focus-visible:outline-2 focus-visible:outline-indigo-600';

function errorText(error: unknown, t: Translate) {
  const seconds = retryAfterSeconds(error);
  return seconds ? t('taskPullRequest.theDataLoadingLimitHas', { seconds })
    : t('taskPullRequest.couldNotLoadPullRequest');
}

function providerMessage(availability: Availability, source: 'review' | 'checks', t: Translate) {
  if (availability === 'NOT_CONFIGURED') return t('taskPullRequest.theGithubAppIntegrationIs');
  return source === 'review' ? t('taskPullRequest.reviewsCannotBeLoadedFrom')
    : t('taskPullRequest.checkRunsForThePull');
}

function Loading() {
  const { t } = useI18n();
  return <p className="flex items-center gap-2 text-sm text-slate-600" role="status">
    <LoadingSpinner className="size-4 text-indigo-600" />{' '}{t('taskPullRequest.loadingGithubData')}
  </p>;
}

function CheckAndReviewResults({ details, pr, reviewsNeedRetry, checksNeedRetry }: {
  details: TaskPullRequestDetails;
  pr: LinkedPullRequest;
  reviewsNeedRetry?: boolean;
  checksNeedRetry?: boolean;
}) {
  const { t } = useI18n();
  return (
    <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]">
      <section aria-label={t('taskPullRequest.reviews')} className="min-w-0 space-y-2.5 rounded-xl border border-slate-200 p-4">
        <h3 className="font-semibold text-slate-900">{t('taskPullRequest.reviews')}</h3>
        {reviewsNeedRetry && details.reviewAvailability === 'AVAILABLE' && (
          <p className="text-sm text-slate-600">{t('taskPullRequest.couldNotRefreshReviewsShowing')}</p>
        )}
        {details.reviewAvailability !== 'AVAILABLE' ? (
          <p className="text-sm text-slate-600">{providerMessage(details.reviewAvailability, 'review', t)}</p>
        ) : details.reviewers.length === 0 ? (
          <p className="text-sm text-slate-600">{t('taskPullRequest.noReviewersOrReviewDecisions')}</p>
        ) : (
          <ul className="divide-y divide-slate-100">
            {details.reviewers.map((reviewer) => (
              <li key={reviewer.login} className="flex flex-wrap items-center justify-between gap-2 py-2 text-sm">
                <span className="break-all font-medium text-slate-800">{reviewer.login}</span>
                <span className="rounded-md bg-slate-100 px-2 py-1 text-xs font-semibold text-slate-700">
                  {reviewLabel[reviewer.state]}
                </span>
              </li>
            ))}
          </ul>
        )}
      </section>
      <section aria-label="CI checks" className="min-w-0 space-y-2.5 rounded-xl border border-slate-200 p-4">
        <h3 className="font-semibold text-slate-900">CI checks</h3>
        <p className="text-xs text-slate-500">{t('taskPullRequest.checkRunsOnTheHead')}{' '}{details.headSha && (
          <code className="font-medium text-slate-700">{details.headSha.slice(0, 12)}</code>
        )}{t('taskPullRequest.onlyBranchesInTheSame')}</p>
        {checksNeedRetry && details.checksAvailability === 'AVAILABLE' && (
          <p className="text-sm text-slate-600">{t('taskPullRequest.couldNotRefreshCheckRuns')}</p>
        )}
        {details.checksAvailability !== 'AVAILABLE' ? (
          <p className="text-sm text-slate-600">{providerMessage(details.checksAvailability, 'checks', t)}</p>
        ) : details.checks.length === 0 ? (
          <p className="text-sm text-slate-600">{t('taskPullRequest.noCheckRunsForThis')}</p>
        ) : (
          <ul className="divide-y divide-slate-100">
            {details.checks.map((check) => {
              const log = scopedGitHubCheckLink(check.logUrl, pr, check.id, 'job');
              const page = scopedGitHubCheckLink(check.checkUrl, pr, check.id, 'check');
              return (
                <li key={check.id} className="space-y-1.5 py-2.5 text-sm">
                  <p className="break-words font-medium text-slate-800">{check.name}</p>
                  <dl className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-slate-600">
                    <div><dt className="sr-only">{t('boardTaskPreview.status')}</dt><dd>{check.status}</dd></div>
                    {check.conclusion && <div><dt className="sr-only">{t('taskPullRequest.result')}</dt><dd>{check.conclusion}</dd></div>}
                    <div><dt className="sr-only">{t('taskPullRequest.duration')}</dt><dd>{check.durationMillis === null
                      ? t('taskPullRequest.unknownDuration')
                      : t('taskPullRequest.seconds', { value: (check.durationMillis / 1000).toLocaleString(t('board.numberLocale'), { maximumFractionDigits: 3 }) })}
                    </dd></div>
                  </dl>
                  {(log || page) && <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs">
                    {log && <a href={log} target="_blank" rel="noopener noreferrer" className={linkStyle}>
                      {t('taskPullRequest.jobLog')}{' '}<ExternalLinkIcon className="size-3" />
                    </a>}
                    {page && <a href={page} target="_blank" rel="noopener noreferrer" className={linkStyle}>
                      {t('taskPullRequest.checkPageOnGithub')}{' '}<ExternalLinkIcon className="size-3" />
                    </a>}
                  </div>}
                </li>
              );
            })}
          </ul>
        )}
      </section>
    </div>
  );
}

export function TaskPullRequestPanel({ workspaceId, taskId, boardId }: { workspaceId: string; taskId: string; boardId: string }) {
  const { t } = useI18n();
  const { request, user, sessionGeneration } = useAuth();
  const userId = user?.id;
  const key = useMemo(() => userId ? getTaskPullRequestKey(sessionGeneration, userId, workspaceId, taskId, boardId) : null,
    [sessionGeneration, userId, workspaceId, taskId, boardId]);
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState('');
  const savedPage = useTaskPullRequestCache((state) => key ? state.tasks.get(key.id)?.pages.get(page) : undefined);
  const revision = useTaskPullRequestCache((state) => key ? state.tasks.get(key.id)?.revision ?? 0 : 0);
  const accessError = useTaskPullRequestCache((state) => key ? state.tasks.get(key.id)?.accessError : undefined);
  const now = Date.now();
  const pageExpiresAt = savedPage?.expiresAt ?? 0;
  const freshPage = pageExpiresAt > now ? savedPage?.data : undefined;
  const list = freshPage?.pullRequests;
  const pr = list?.find(({ id }) => id === selected) ?? list?.[0];
  const prId = pr?.id;
  const detail = useTaskPullRequestCache((state) => key && prId ? state.tasks.get(key.id)?.details.get(prId) : undefined);
  const [, setExpiryTick] = useState(0);
  const nextExpiry = nextPullRequestDetailsExpiry(detail, now);

  useEffect(() => {
    if (nextExpiry === null) return;
    const timer = window.setTimeout(() => setExpiryTick((tick) => tick + 1), Math.max(0, nextExpiry - Date.now()));
    return () => window.clearTimeout(timer);
  }, [nextExpiry]);

  useEffect(() => {
    if (key) void loadPullRequestPage(key, page, request);
  }, [key, page, request, revision]);

  useEffect(() => {
    if (key && prId && pageExpiresAt > Date.now()) void loadPullRequestDetails(key, prId, request);
  }, [key, pageExpiresAt, prId, request, revision]);

  if (!key || accessError) {
    return <div className="space-y-2">
      <p role="alert" className="text-sm text-slate-600">{t('taskPullRequest.thePullRequestIsNo')}</p>
      {key && <button type="button" className={actionStyle}
        onClick={() => void loadPullRequestPage(key, page, request, true)}>{t('taskPullRequest.retryLoadingPullRequests')}</button>}
    </div>;
  }

  const details = visiblePullRequestDetails(detail, now);
  const providerRetry = detail?.data?.reviewsNeedRetry || detail?.data?.checksNeedRetry
    || details?.reviewAvailability === 'UNAVAILABLE' || details?.checksAvailability === 'UNAVAILABLE';
  return (
    <div className="mx-auto max-w-5xl space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        {list && list.length > 0 && (
          <label className="flex min-w-0 basis-full flex-col gap-1 text-sm font-semibold text-slate-700 sm:flex-1">
            {t('taskPullRequest.linkedPullRequests')}
            <select className="w-full max-w-xl truncate rounded-lg border border-slate-200 bg-white px-3 py-2 text-sm text-slate-800"
              value={prId} onChange={(event) => setSelected(event.currentTarget.value)}>
              {list.map((item) => <option key={item.id} value={item.id}>
                #{item.prNumber} · {item.repositoryName} · {item.title}
              </option>)}
            </select>
          </label>
        )}
        <button type="button" className={actionStyle} disabled={!!savedPage?.pending || !!detail?.pending}
          onClick={() => invalidateTaskPullRequests(workspaceId, taskId)}>
          <RefreshIcon className="size-3.5" />{' '}{t('taskPullRequest.reloadPullRequests')}
        </button>
      </div>
      {(!savedPage || savedPage.pending) && <Loading />}
      {savedPage?.data && !freshPage && (
        <p className="text-sm text-slate-600">{t('taskPullRequest.thePullRequestListHas')}</p>
      )}
      {savedPage?.error != null && <p role="alert" className="text-sm text-rose-700">{errorText(savedPage.error, t)}</p>}
      {list?.length === 0 && <p className="rounded-xl border border-slate-200 p-4 text-sm text-slate-600">
        {page === 0 ? t('taskPullRequest.noLinkedPullRequestsYet') : t('taskPullRequest.thereAreNoMorePull')}
      </p>}
      {(page > 0 || freshPage?.hasMore) && (
        <nav aria-label={t('board.pullRequestPages')} className="flex items-center gap-2 text-xs text-slate-600">
          <button type="button" className={actionStyle} disabled={page === 0}
            onClick={() => { setSelected(''); setPage(page - 1); }}>{t('audit.prev')}</button>
          <span>{t('board.page', { page: page + 1 })}</span>
          <button type="button" className={actionStyle} disabled={!freshPage?.hasMore}
            onClick={() => { setSelected(''); setPage(page + 1); }}>{t('board.nextPage')}</button>
        </nav>
      )}
      {pr && (
        <div className="space-y-3">
          <p className="text-sm font-semibold text-[var(--df-ink)] [overflow-wrap:anywhere] sm:hidden">{pr.title}</p>
          {(!detail || detail.pending) && <Loading />}
          {detail?.error != null && <p role="alert" className="text-sm text-rose-700">{errorText(detail.error, t)}</p>}
          {details && <CheckAndReviewResults details={details} pr={pr}
            reviewsNeedRetry={detail?.data?.reviewsNeedRetry} checksNeedRetry={detail?.data?.checksNeedRetry} />}
          {(detail?.error != null || providerRetry) && (
            <button type="button" className={actionStyle} disabled={!!detail?.pending}
              onClick={() => {
                if (pageExpiresAt <= Date.now()) void loadPullRequestPage(key, page, request);
                else void loadPullRequestDetails(key, pr.id, request, true);
              }}>{t('taskPullRequest.retryLoadingReviewsAndChecks')}</button>
          )}
        </div>
      )}
    </div>
  );
}
