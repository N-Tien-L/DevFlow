import { useCallback, useEffect, useRef, useState } from 'react';
import {
  CI_FAILURE_CLUSTER_MAX_PAGE,
  fetchCiFailureClusters,
  submitCiFailureCluster,
} from '../../api/gitciApi';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import type {
  CiFailureClusterPage,
  CiFailureClusterSubmission,
  CiFailureMatchMethod,
  TaskGitCiRunItem,
} from '../../types/gitci';

const dateFormat = new Intl.DateTimeFormat('vi-VN', { dateStyle: 'medium', timeStyle: 'short' });
const similarityFormat = new Intl.NumberFormat('vi-VN', { style: 'percent', maximumFractionDigits: 1 });
const actionStyle = 'min-h-9 rounded-lg border border-slate-200 bg-white px-2.5 font-semibold text-indigo-700 hover:border-indigo-300 focus-visible:outline-2 focus-visible:outline-indigo-600 disabled:opacity-45';

interface CiFailureClustersPanelProps {
  id: string;
  workspaceId: string;
  repositoryId: string;
  repositoryName: string;
  runs: TaskGitCiRunItem[];
}

type ClusterList =
  | { page: number; state: 'loading' }
  | { page: number; state: 'ready'; data: CiFailureClusterPage }
  | { page: number; state: 'error'; message: string; throttled: boolean };

interface SubmissionState {
  result?: CiFailureClusterSubmission;
  error?: { message: string; throttled: boolean };
}

function matchLabel({ method, similarity }: { method: CiFailureMatchMethod; similarity: number | null }) {
  if (similarity !== null) return 'Độ tương đồng ' + similarityFormat.format(similarity);
  return method === 'STACK_HASH' ? 'Khớp mã băm' : 'Lần lỗi đầu tiên';
}

function FailureTime({ value }: { value: string }) {
  return <time dateTime={value}>{dateFormat.format(new Date(value))}</time>;
}

function errorMessage(reason: unknown, submission = false): string {
  if (reason instanceof ApiError) {
    switch (reason.status) {
      case 401: return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
      case 404: return submission ? 'Không tìm thấy lỗi CI trong kho mã này.' : 'Kho mã này không còn khả dụng.';
      case 409:
        if (submission) return 'Lỗi CI này không đủ điều kiện phân nhóm.';
        break;
      case 503:
        if (submission) return 'Dịch vụ phân nhóm đang bận. Vui lòng thử lại sau.';
        break;
    }
  }
  return submission ? 'Không gửi được yêu cầu phân nhóm.' : 'Không tải được nhóm lỗi CI.';
}

function retryMessage(message: string, remaining: number): string {
  return message + (remaining > 0 ? ' Thử lại sau ' + remaining + ' giây.' : ' Bạn có thể thử lại.');
}

export function CiFailureClustersPanel({ id, workspaceId, repositoryId, repositoryName, runs }: CiFailureClustersPanelProps) {
  const { request } = useAuth();
  const [list, setList] = useState<ClusterList>({ page: 0, state: 'loading' });
  const [hasPages, setHasPages] = useState(false);
  const [submissions, setSubmissions] = useState<Record<string, SubmissionState>>({});
  const [sendingFailureId, setSendingFailureId] = useState<string | null>(null);
  const readController = useRef<AbortController | null>(null);
  const writeController = useRef<AbortController | null>(null);
  const listWait = useCountdown();
  const submitWait = useCountdown();
  const startListWait = listWait.start;

  const load = useCallback(async (page: number) => {
    readController.current?.abort();
    const controller = new AbortController();
    readController.current = controller;
    setList({ page, state: 'loading' });
    try {
      const data = await fetchCiFailureClusters(request, { workspaceId, repositoryId }, page, controller.signal);
      if (!controller.signal.aborted) {
        setList({ page, state: 'ready', data });
        if (data.hasNext || page > 0) setHasPages(true);
      }
    } catch (reason) {
      if (controller.signal.aborted) return;
      const throttled = reason instanceof ApiError && reason.status === 429;
      if (throttled) startListWait(retryAfterSeconds(reason) ?? 5);
      const message = throttled ? 'Đã đạt giới hạn tải nhóm lỗi.' : errorMessage(reason);
      setList({ page, state: 'error', message, throttled });
    }
  }, [request, workspaceId, repositoryId, startListWait]);

  useEffect(() => {
    void load(0);
    return () => readController.current?.abort();
  }, [load]);

  useEffect(() => () => writeController.current?.abort(), []);

  async function submit(failureId: string) {
    if (writeController.current || submitWait.active) return;
    const controller = new AbortController();
    writeController.current = controller;
    setSendingFailureId(failureId);
    try {
      const result = await submitCiFailureCluster(request, { workspaceId, repositoryId, failureId }, controller.signal);
      if (!controller.signal.aborted) setSubmissions((current) => ({ ...current, [failureId]: { result } }));
    } catch (reason) {
      if (controller.signal.aborted) return;
      const throttled = reason instanceof ApiError && reason.status === 429;
      if (throttled) submitWait.start(retryAfterSeconds(reason) ?? 5);
      const ineligible = reason instanceof ApiError && reason.status === 409;
      const message = throttled ? 'Đã đạt giới hạn gửi yêu cầu.' : errorMessage(reason, true);
      setSubmissions((current) => ({
        ...current,
        [failureId]: {
          result: ineligible ? undefined : current[failureId]?.result,
          error: { message, throttled },
        },
      }));
    } finally {
      writeController.current = null;
      if (!controller.signal.aborted) setSendingFailureId(null);
    }
  }

  const eligible = new Map<string, TaskGitCiRunItem>();
  for (const run of runs) {
    if (run.repositoryId === repositoryId && run.failureId && run.status === 'FAILED') eligible.set(run.failureId, run);
  }
  const { page } = list;
  const loading = list.state === 'loading';
  const hasNext = list.state === 'ready' && list.data.hasNext && page < CI_FAILURE_CLUSTER_MAX_PAGE;

  return (
    <section id={id} aria-label={'Nhóm lỗi CI của ' + repositoryName} className="min-w-0 space-y-3 rounded-xl border border-indigo-100 bg-indigo-50/40 p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="min-w-0 break-all font-semibold text-slate-900">Nhóm lỗi CI · {repositoryName}</h4>
        <button type="button" className={actionStyle} onClick={() => void load(page)} disabled={loading || listWait.active}>
          Tải lại nhóm lỗi
        </button>
      </div>

      {eligible.size > 0 && (
        <div className="space-y-1.5 border-b border-indigo-100 pb-2">
          <h5 className="font-semibold text-slate-700">Lỗi CI liên kết với công việc</h5>
          <ul className="space-y-1.5">
            {Array.from(eligible, ([failureId, run]) => {
              const { result, error } = submissions[failureId] ?? {};
              const runLabel = 'Run #' + run.runId + ' (lần ' + run.runAttempt + ')';
              const action = result?.status === 'PENDING' ? 'Kiểm tra trạng thái' : 'Gửi phân nhóm';
              return (
                <li key={failureId} className="space-y-1 rounded-lg bg-white px-2.5 py-1.5">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="break-all font-medium text-slate-700">{runLabel}</span>
                    {result?.status !== 'ASSIGNED' && (
                      <button
                        type="button"
                        className={actionStyle}
                        disabled={sendingFailureId !== null || submitWait.active}
                        aria-label={action + ' · ' + runLabel}
                        onClick={() => void submit(failureId)}
                      >
                        {sendingFailureId === failureId ? 'Đang gửi…' : action}
                      </button>
                    )}
                  </div>
                  {result && <p role="status" className="text-indigo-700">
                    {result.status === 'PENDING' ? 'Đang chờ phân nhóm' : 'Đã phân nhóm · ' + matchLabel(result)}
                  </p>}
                  {error && <p role="alert" className="text-rose-700">
                    {error.throttled ? retryMessage(error.message, submitWait.remaining) : error.message}
                  </p>}
                </li>
              );
            })}
          </ul>
        </div>
      )}

      {loading && <p role="status" className="text-slate-600">Đang tải nhóm lỗi CI…</p>}
      {list.state === 'error' && (
        <p role="alert" className="text-rose-700">
          {list.throttled ? retryMessage(list.message, listWait.remaining) : list.message}
        </p>
      )}
      {list.state === 'ready' && (list.data.items.length === 0
        ? <p className="text-slate-600">{page === 0 ? 'Chưa có nhóm lỗi CI trong kho mã này.' : 'Trang này không còn nhóm lỗi CI.'}</p>
        : <ul className="space-y-2">
            {list.data.items.map((item) => (
              <li key={item.clusterId} className="space-y-1.5 rounded-lg border border-slate-200 bg-white p-2.5">
                <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
                  <h5 className="min-w-0 break-all font-semibold text-slate-900">{item.label}</h5>
                  <span className="font-semibold text-indigo-700">{item.count.toLocaleString('vi-VN')} lần lỗi</span>
                </div>
                <p className="text-slate-600">Gần nhất <FailureTime value={item.latestAt} /> · {matchLabel(item)}</p>
                {item.attempts.length > 0 && (
                  <div className="border-t border-slate-100 pt-1.5">
                    <p className="font-medium text-slate-700">Các lần chạy liên quan</p>
                    <ul className="mt-1 space-y-1">
                      {item.attempts.map((attempt) => (
                        <li key={attempt.failureId} className="flex flex-wrap gap-x-2 text-slate-600">
                          <span className="break-all font-medium text-slate-700">Run #{attempt.runId} (lần {attempt.runAttempt})</span>
                          <span><FailureTime value={attempt.occurredAt} /> · {matchLabel(attempt)}</span>
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
              </li>
            ))}
          </ul>
      )}

      {hasPages && (
        <nav aria-label="Phân trang nhóm lỗi CI" className="flex flex-wrap items-center justify-between gap-2">
          <button type="button" className={actionStyle} disabled={page === 0 || loading || listWait.active} onClick={() => void load(page - 1)}>
            Trang trước
          </button>
          <span className="text-slate-600" role="status">Trang {page + 1}</span>
          <button type="button" className={actionStyle} disabled={!hasNext || listWait.active} onClick={() => void load(page + 1)}>
            Trang sau
          </button>
        </nav>
      )}

    </section>
  );
}
