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

const reviewLabel: Record<ReviewState, string> = {
  APPROVED: 'Approved',
  CHANGES_REQUESTED: 'Changes requested',
  PENDING: 'Pending',
};

const actionStyle = 'inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-indigo-600 disabled:opacity-45';
const linkStyle = 'inline-flex items-center gap-1 font-semibold text-indigo-700 hover:underline focus-visible:outline-2 focus-visible:outline-indigo-600';

function errorText(error: unknown) {
  const seconds = retryAfterSeconds(error);
  return seconds ? `Đã đạt giới hạn tải dữ liệu. Hãy thử lại sau ${seconds} giây.`
    : 'Không tải được dữ liệu Pull Request.';
}

function providerMessage(availability: Availability, source: 'review' | 'checks') {
  if (availability === 'NOT_CONFIGURED') return 'Repository chưa bật tích hợp GitHub App cho dữ liệu này.';
  return source === 'review' ? 'Hiện không thể tải đánh giá từ GitHub.'
    : 'Hiện không thể tải check runs từ GitHub cho commit đầu nhánh của Pull Request.';
}

function Loading() {
  return <p className="flex items-center gap-2 text-sm text-slate-600" role="status">
    <LoadingSpinner className="size-4 text-indigo-600" /> Đang tải dữ liệu GitHub…
  </p>;
}

function CheckAndReviewResults({ details, pr, reviewsNeedRetry, checksNeedRetry }: {
  details: TaskPullRequestDetails;
  pr: LinkedPullRequest;
  reviewsNeedRetry?: boolean;
  checksNeedRetry?: boolean;
}) {
  return (
    <div className="grid gap-4 lg:grid-cols-[minmax(0,1fr)_minmax(0,2fr)]">
      <section aria-label="Đánh giá" className="min-w-0 space-y-2.5 rounded-xl border border-slate-200 p-4">
        <h3 className="font-semibold text-slate-900">Đánh giá</h3>
        {reviewsNeedRetry && details.reviewAvailability === 'AVAILABLE' && (
          <p className="text-sm text-slate-600">Chưa làm mới được đánh giá. Đang hiển thị kết quả đã tải.</p>
        )}
        {details.reviewAvailability !== 'AVAILABLE' ? (
          <p className="text-sm text-slate-600">{providerMessage(details.reviewAvailability, 'review')}</p>
        ) : details.reviewers.length === 0 ? (
          <p className="text-sm text-slate-600">Chưa có người đánh giá hoặc quyết định đánh giá.</p>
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
        <p className="text-xs text-slate-500">Check runs trên commit đầu nhánh {details.headSha && (
          <code className="font-medium text-slate-700">{details.headSha.slice(0, 12)}</code>
        )}. Phạm vi hỗ trợ là nhánh cùng repository.</p>
        {checksNeedRetry && details.checksAvailability === 'AVAILABLE' && (
          <p className="text-sm text-slate-600">Chưa làm mới được check runs. Đang hiển thị kết quả đã tải.</p>
        )}
        {details.checksAvailability !== 'AVAILABLE' ? (
          <p className="text-sm text-slate-600">{providerMessage(details.checksAvailability, 'checks')}</p>
        ) : details.checks.length === 0 ? (
          <p className="text-sm text-slate-600">Chưa có check run cho commit này.</p>
        ) : (
          <ul className="divide-y divide-slate-100">
            {details.checks.map((check) => {
              const log = scopedGitHubCheckLink(check.logUrl, pr, check.id, 'job');
              const page = scopedGitHubCheckLink(check.checkUrl, pr, check.id, 'check');
              return (
                <li key={check.id} className="space-y-1.5 py-2.5 text-sm">
                  <p className="break-words font-medium text-slate-800">{check.name}</p>
                  <dl className="flex flex-wrap gap-x-4 gap-y-1 text-xs text-slate-600">
                    <div><dt className="sr-only">Trạng thái</dt><dd>{check.status}</dd></div>
                    {check.conclusion && <div><dt className="sr-only">Kết quả</dt><dd>{check.conclusion}</dd></div>}
                    <div><dt className="sr-only">Thời lượng</dt><dd>{check.durationMillis === null
                      ? 'Chưa rõ thời lượng'
                      : `${(check.durationMillis / 1000).toLocaleString('vi-VN', { maximumFractionDigits: 3 })} giây`}
                    </dd></div>
                  </dl>
                  {(log || page) && <div className="flex flex-wrap gap-x-4 gap-y-1 text-xs">
                    {log && <a href={log} target="_blank" rel="noopener noreferrer" className={linkStyle}>
                      Nhật ký job <ExternalLinkIcon className="size-3" />
                    </a>}
                    {page && <a href={page} target="_blank" rel="noopener noreferrer" className={linkStyle}>
                      Trang check trên GitHub <ExternalLinkIcon className="size-3" />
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
      <p role="alert" className="text-sm text-slate-600">Pull Request không còn khả dụng.</p>
      {key && <button type="button" className={actionStyle}
        onClick={() => void loadPullRequestPage(key, page, request, true)}>Thử tải lại Pull Request</button>}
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
            Pull Request liên kết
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
          <RefreshIcon className="size-3.5" /> Tải lại Pull Request
        </button>
      </div>
      {(!savedPage || savedPage.pending) && <Loading />}
      {savedPage?.data && !freshPage && (
        <p className="text-sm text-slate-600">Danh sách Pull Request đã hết hạn. Hãy tải lại để tiếp tục.</p>
      )}
      {savedPage?.error != null && <p role="alert" className="text-sm text-rose-700">{errorText(savedPage.error)}</p>}
      {list?.length === 0 && <p className="rounded-xl border border-slate-200 p-4 text-sm text-slate-600">
        {page === 0 ? 'Chưa có Pull Request liên kết.' : 'Trang này không còn Pull Request.'}
      </p>}
      {(page > 0 || freshPage?.hasMore) && (
        <nav aria-label="Trang Pull Request" className="flex items-center gap-2 text-xs text-slate-600">
          <button type="button" className={actionStyle} disabled={page === 0}
            onClick={() => { setSelected(''); setPage(page - 1); }}>Trang trước</button>
          <span>Trang {page + 1}</span>
          <button type="button" className={actionStyle} disabled={!freshPage?.hasMore}
            onClick={() => { setSelected(''); setPage(page + 1); }}>Trang sau</button>
        </nav>
      )}
      {pr && (
        <div className="space-y-3">
          <p className="text-sm font-semibold text-[var(--df-ink)] [overflow-wrap:anywhere] sm:hidden">{pr.title}</p>
          {(!detail || detail.pending) && <Loading />}
          {detail?.error != null && <p role="alert" className="text-sm text-rose-700">{errorText(detail.error)}</p>}
          {details && <CheckAndReviewResults details={details} pr={pr}
            reviewsNeedRetry={detail?.data?.reviewsNeedRetry} checksNeedRetry={detail?.data?.checksNeedRetry} />}
          {(detail?.error != null || providerRetry) && (
            <button type="button" className={actionStyle} disabled={!!detail?.pending}
              onClick={() => {
                if (pageExpiresAt <= Date.now()) void loadPullRequestPage(key, page, request);
                else void loadPullRequestDetails(key, pr.id, request, true);
              }}>Thử tải lại đánh giá và checks</button>
          )}
        </div>
      )}
    </div>
  );
}
