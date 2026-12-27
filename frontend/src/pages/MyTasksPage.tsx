import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { listMyTasks, listWorkspaces } from '../api/boardApi';
import { ApiError, type MyTaskPageResponse, type MyTasksQuery, type TaskPriority, type WorkspaceSummary } from '../types/board';
import { retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import {
  AlertCircleIcon,
  ArrowRightIcon,
  CalendarIcon,
  RefreshIcon,
} from '../components/common/Icons';
import {
  EmptyStatePanel,
  LoadingSpinner,
  PRIORITY_LABEL,
  PriorityBadge,
  STATUS_CATEGORY_META,
  StatusCategoryBadge,
} from '../components/common/UiPrimitives';

const PAGE_SIZE = 20;
const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const STATUSES = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'] as const;
const SORTS = [
  { value: 'dueDate', label: 'Hạn hoàn thành' },
  { value: 'priority', label: 'Độ ưu tiên' },
  { value: 'status', label: 'Trạng thái' },
] as const;

interface Filters {
  workspaceId: string;
  priority: '' | TaskPriority;
  status: '' | (typeof STATUSES)[number];
  dueFrom: string;
  dueTo: string;
  sort: 'dueDate' | 'priority' | 'status';
  direction: 'asc' | 'desc';
}

const DEFAULT_FILTERS: Filters = {
  workspaceId: '',
  priority: '',
  status: '',
  dueFrom: '',
  dueTo: '',
  sort: 'dueDate',
  direction: 'asc',
};

function myTasksErrorMessage(reason: unknown): string {
  if (reason instanceof ApiError) {
    if (reason.status === 400) return 'Bộ lọc chưa hợp lệ. Kiểm tra lại khoảng ngày và lựa chọn sắp xếp.';
    if (reason.status === 401) return 'Phiên đăng nhập đã hết. Hãy đăng nhập lại.';
    if (reason.status === 404) return 'Workspace này không còn khả dụng hoặc bạn không còn quyền truy cập.';
    if (reason.status === 429) {
      const retry = retryAfterSeconds(reason);
      return retry ? `Bạn tải quá nhanh. Thử lại sau ${retry} giây.` : 'Bạn tải quá nhanh. Thử lại sau ít giây.';
    }
    if (reason.status === 503) return 'Công việc của bạn đang tạm thời chưa tải được. Thử lại sau ít giây.';
  }
  return 'Không tải được danh sách công việc. Kiểm tra kết nối và thử lại.';
}

function formatDueDate(value: string | null): string {
  if (!value) return 'Không có hạn';
  return new Date(value).toLocaleDateString('vi-VN');
}

export default function MyTasksPage() {
  const { request, user } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [filters, setFilters] = useState<Filters>(DEFAULT_FILTERS);
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<MyTaskPageResponse | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [retryToken, setRetryToken] = useState(0);
  const controllerRef = useRef<AbortController | null>(null);
  const generationRef = useRef(0);

  useEffect(() => {
    let active = true;
    void listWorkspaces(request).then((list) => {
      if (active) setWorkspaces(list);
    }).catch(() => {
      if (active) setWorkspaces([]);
    });
    return () => { active = false; };
  }, [request]);

  const query = useMemo<MyTasksQuery>(() => ({
    workspaceId: filters.workspaceId || undefined,
    priority: filters.priority || undefined,
    status: filters.status || undefined,
    dueFrom: filters.dueFrom || undefined,
    dueTo: filters.dueTo || undefined,
    // Due dates are shown in the browser's zone, so the filter has to use the same calendar days.
    timeZone: filters.dueFrom || filters.dueTo ? Intl.DateTimeFormat().resolvedOptions().timeZone : undefined,
    sort: filters.sort,
    direction: filters.direction,
    page,
    size: PAGE_SIZE,
  }), [filters, page]);

  useEffect(() => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    const generation = ++generationRef.current;
    setLoading(true);
    setError(null);
    void listMyTasks(request, query, controller.signal)
      .then((response) => {
        if (controller.signal.aborted || generation !== generationRef.current) return;
        setResult(response);
        setLoading(false);
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted || generation !== generationRef.current) return;
        setResult(null);
        setLoading(false);
        setError(myTasksErrorMessage(reason));
      });
    return () => controller.abort();
  }, [query, request, retryToken]);

  const updateFilter = useCallback(<K extends keyof Filters>(key: K, value: Filters[K]) => {
    setFilters((current) => ({ ...current, [key]: value }));
    setPage(0);
  }, []);

  const clearFilters = () => {
    setFilters(DEFAULT_FILTERS);
    setPage(0);
  };

  const hasFilters = Boolean(
    filters.workspaceId || filters.priority || filters.status || filters.dueFrom || filters.dueTo,
  );
  const totalPages = result?.totalPages ?? 0;
  const canGoBack = page > 0;
  const canGoForward = Boolean(result && page + 1 < totalPages);

  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl px-4 pb-8 text-slate-950 sm:px-6">
      <header className="mb-5 border-b border-slate-100 pt-5 pb-4">
        <h1 className="font-display text-2xl font-extrabold tracking-tight text-slate-950 sm:text-3xl">
          Công việc của tôi
        </h1>
      </header>

      <div className="min-w-0">
        <section className="mb-4 rounded-xl border border-slate-100 bg-white p-4" aria-label="Bộ lọc công việc">
          <div className="grid gap-x-4 gap-y-3 sm:grid-cols-2 xl:grid-cols-4">
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Workspace
              <select
                value={filters.workspaceId}
                onChange={(event) => updateFilter('workspaceId', event.target.value)}
                className="mt-1 min-h-10 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                <option value="">Tất cả workspace</option>
                {workspaces.map((workspace) => (
                  <option key={workspace.id} value={workspace.id}>{workspace.name}</option>
                ))}
              </select>
            </label>
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Độ ưu tiên
              <select
                value={filters.priority}
                onChange={(event) => updateFilter('priority', event.target.value as Filters['priority'])}
                className="mt-1 min-h-10 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                <option value="">Mọi ưu tiên</option>
                {PRIORITIES.map((priority) => (
                  <option key={priority} value={priority}>{PRIORITY_LABEL[priority]}</option>
                ))}
              </select>
            </label>
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Trạng thái
              <select
                value={filters.status}
                onChange={(event) => updateFilter('status', event.target.value as Filters['status'])}
                className="mt-1 min-h-10 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              >
                <option value="">Mọi trạng thái</option>
                {STATUSES.map((status) => (
                  <option key={status} value={status}>{STATUS_CATEGORY_META[status].label}</option>
                ))}
              </select>
            </label>
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Sắp xếp
              <span className="mt-1 flex gap-1.5">
                <select
                  value={filters.sort}
                  onChange={(event) => updateFilter('sort', event.target.value as Filters['sort'])}
                  className="min-h-10 min-w-0 flex-1 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                >
                  {SORTS.map((sort) => (
                    <option key={sort.value} value={sort.value}>{sort.label}</option>
                  ))}
                </select>
                <select
                  aria-label="Chiều sắp xếp"
                  value={filters.direction}
                  onChange={(event) => updateFilter('direction', event.target.value as Filters['direction'])}
                  className="min-h-10 w-24 rounded-lg border border-slate-100 bg-slate-50 px-2 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                >
                  <option value="asc">Tăng dần</option>
                  <option value="desc">Giảm dần</option>
                </select>
              </span>
            </label>
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Hạn từ ngày
              <input
                type="date"
                value={filters.dueFrom}
                onChange={(event) => updateFilter('dueFrom', event.target.value)}
                className="mt-1 min-h-10 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              />
            </label>
            <label className="block min-w-0 text-xs font-semibold text-slate-600">
              Hạn đến ngày
              <input
                type="date"
                value={filters.dueTo}
                onChange={(event) => updateFilter('dueTo', event.target.value)}
                className="mt-1 min-h-10 w-full min-w-0 rounded-lg border border-slate-100 bg-slate-50 px-2.5 text-sm font-medium text-slate-950 focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
              />
            </label>
          </div>
          {hasFilters && (
            <div className="mt-2 flex justify-end">
              <button
                type="button"
                onClick={clearFilters}
                className="min-h-8 rounded-lg px-2.5 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                Xóa bộ lọc
              </button>
            </div>
          )}
        </section>

        {error && (
          <div className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-4 py-3 text-sm text-rose-900 dark:text-rose-200" role="alert">
            <div className="flex min-w-0 items-center gap-2">
              <AlertCircleIcon className="size-4 shrink-0 text-rose-600 dark:text-rose-200" />
              <span>{error}</span>
            </div>
            <button
              type="button"
              onClick={() => setRetryToken((token) => token + 1)}
              className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-white px-3 py-1.5 text-xs font-semibold text-rose-700 dark:text-rose-200 ring-1 ring-inset ring-rose-200 transition hover:bg-rose-100/70 dark:hover:bg-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
            >
              <RefreshIcon className="size-3.5" />
              <span>Thử lại</span>
            </button>
          </div>
        )}

        {loading && !result && (
          <div className="grid place-items-center rounded-2xl border border-slate-200/80 bg-white/80 px-4 py-16" role="status">
            <span className="inline-flex items-center gap-2 text-sm font-medium text-slate-600">
              <LoadingSpinner className="size-4 text-indigo-600" />
              <span>Đang tải công việc của bạn…</span>
            </span>
          </div>
        )}

        {!loading && !error && result && result.items.length === 0 && (
          <EmptyStatePanel
            icon={<CalendarIcon className="size-6" />}
            eyebrow={hasFilters ? 'Không khớp bộ lọc' : 'Chưa có việc được giao'}
            title={hasFilters ? 'Không có công việc phù hợp' : 'Bạn chưa có công việc nào'}
            description={hasFilters
              ? 'Thử bỏ một vài bộ lọc hoặc chọn workspace khác.'
              : 'Các thẻ được giao cho bạn trên mọi bảng sẽ xuất hiện ở đây.'}
          />
        )}

        {result && result.items.length > 0 && (
          <section aria-label="Danh sách công việc được giao" aria-busy={loading}>
            <div className="mb-2 flex flex-wrap items-center justify-between gap-x-3 gap-y-1 px-1 text-xs text-slate-600">
              <span>{result.totalElements} công việc{user ? ` · ${user.fullName || user.email}` : ''}</span>
              <span>Trang {result.page + 1}/{Math.max(1, result.totalPages)}</span>
            </div>
            <ul className={clsx('divide-y divide-slate-100 rounded-xl border border-slate-100 bg-white', loading && 'opacity-60')}>
              {result.items.map((task) => (
                <li key={task.taskId} className="first:rounded-t-xl last:rounded-b-xl">
                  <Link
                    to={`/boards/${task.boardId}?task=${encodeURIComponent(task.taskId)}`}
                    className="group grid min-w-0 grid-cols-[auto_minmax(0,1fr)] items-center gap-x-3 gap-y-2 rounded-[inherit] px-3.5 py-3 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-inset sm:grid-cols-[auto_minmax(0,1fr)_auto]"
                  >
                    <span className="font-mono-code shrink-0 rounded bg-slate-100 px-1.5 py-0.5 text-[11px] font-semibold text-slate-600">
                      {task.taskKey}
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className="block truncate text-sm font-bold text-slate-950 group-hover:text-indigo-700">
                        {task.title}
                      </span>
                      <span className="mt-1 flex flex-wrap items-center gap-1.5 text-[11px] text-slate-500">
                        <span className="truncate">{task.boardName}</span>
                        <span aria-hidden="true">·</span>
                        <span className="truncate">{task.workspaceName ?? 'Workspace'}</span>
                        <span aria-hidden="true">·</span>
                        <span className="inline-flex items-center gap-1">
                          <CalendarIcon className="size-3" />
                          {formatDueDate(task.dueDate)}
                        </span>
                      </span>
                    </span>
                    <span className="col-start-2 flex flex-wrap items-center gap-1.5 sm:col-start-3 sm:justify-end">
                      <StatusCategoryBadge category={task.status} />
                      <PriorityBadge priority={task.priority} />
                      <ArrowRightIcon className="ml-1 hidden size-3.5 shrink-0 text-slate-500 group-hover:text-indigo-500 sm:block" />
                    </span>
                  </Link>
                </li>
              ))}
            </ul>
            {totalPages > 1 && (
              <div className="mt-3 flex items-center justify-center gap-2">
                <button
                  type="button"
                  onClick={() => setPage((value) => Math.max(0, value - 1))}
                  disabled={!canGoBack || loading}
                  className="min-h-9 rounded-xl border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                >
                  Trang trước
                </button>
                <span className="text-xs font-medium text-slate-600">{page + 1}/{totalPages}</span>
                <button
                  type="button"
                  onClick={() => setPage((value) => value + 1)}
                  disabled={!canGoForward || loading}
                  className="min-h-9 rounded-xl border border-slate-200 bg-white px-3 text-xs font-semibold text-slate-700 transition hover:bg-slate-100 disabled:cursor-not-allowed disabled:opacity-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                >
                  Trang sau
                </button>
              </div>
            )}
          </section>
        )}
      </div>
    </main>
  );
}
