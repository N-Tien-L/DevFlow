import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { fetchTaskGitActivity } from '../api/gitciApi';
import {
  cancelDraftPrPreview,
  confirmDraftPrPreview,
  createDraftPrPreview,
  fetchDraftPrPublishStatus,
  fetchLatestDraftPr,
  resumeDraftPrPublish,
} from '../api/draftPrApi';
import {
  beginDraftPrAuthorization,
  redirectToGitHubAppUrl,
  type GitHubAppNavigate,
} from '../api/githubAppApi';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { ApiError } from '../types/board';
import {
  isDraftPrPreviewExpired,
  type DraftPrPreview,
  type DraftPrPublishView,
} from '../types/draftPr';
import type { TaskGitActivityResponse } from '../types/gitci';
import { isGitHubAppUuid } from '../types/githubApp';

const STATUS_POLL_INTERVAL_MS = 2_000;
const MAX_STATUS_POLLS = 8;

export interface DraftPrFeedback {
  tone: 'info' | 'success' | 'warning' | 'error';
  message: string;
}

export interface UseDraftPrOptions {
  navigate?: GitHubAppNavigate;
}

interface DraftAttemptContext {
  pipelineId: string;
  repositoryName: string;
}

interface SubmittedPreview {
  previewId: string;
  digest: string | null;
  expiresAt: string;
  reason: 'confirmed' | 'confirm-uncertain' | 'cancel-unknown';
}

interface DraftErrorInfo {
  tone: DraftPrFeedback['tone'];
  message: string;
  grantRequired?: boolean;
  stale?: boolean;
  conflict?: boolean;
  clearPreview?: boolean;
  retrySeconds?: number;
}

function isAbort(reason: unknown): boolean {
  return (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError');
}

function getBoardIdFromLocation(taskId: string): string | null {
  if (typeof window === 'undefined') return null;
  try {
    const match = /^\/boards\/([^/]+)\/?$/.exec(window.location.pathname);
    if (!match) return null;
    const taskParams = new URLSearchParams(window.location.search).getAll('task');
    if (taskParams.length > 0 && (taskParams.length !== 1 || taskParams[0] !== taskId)) return null;
    const boardId = decodeURIComponent(match[1]);
    return isGitHubAppUuid(boardId) ? boardId : null;
  } catch {
    return null;
  }
}

// Keep aligned with DraftPrRecoveryService.safeRestart. The server still verifies
// authorization, GitHub state and the operation lease on each resume.
function isSafeRestart(view: DraftPrPublishView | null): boolean {
  return view?.pullRequestNumber === null &&
    (view.stage === 'CLAIMED' || view.stage === 'TREE_READY' ||
      view.stage === 'COMMIT_READY' || view.stage === 'REF_READY');
}

function isUncertainMutation(reason: unknown): boolean {
  return !(reason instanceof ApiError) || reason.uncertain || reason.status === 0 || reason.status >= 500;
}

function findDraftAttempt(
  activity: TaskGitActivityResponse | null,
): DraftAttemptContext | null {
  if (!activity) return null;
  for (const run of activity.ciRuns) {
    if (run.pipelineId) {
      return {
        pipelineId: run.pipelineId,
        repositoryName: run.repositoryName,
      };
    }
  }
  return null;
}

function describeDraftError(reason: unknown, fallback: string): DraftErrorInfo {
  const code = problemCode(reason);
  const status = reason instanceof ApiError ? reason.status : undefined;
  const wait = retryAfterSeconds(reason);

  if (status === 401) {
    return {
      tone: 'error',
      message: 'Phiên đăng nhập đã hết hoặc đã thay đổi. Vui lòng đăng nhập lại.',
    };
  }

  switch (code) {
    case 'DRAFT_PR_GRANT_REQUIRED':
      return {
        tone: 'warning',
        message: 'Bạn cần cấp quyền GitHub cho kho lưu trữ này trước khi tạo bản xem trước Draft PR.',
        grantRequired: true,
        clearPreview: true,
      };
    case 'DRAFT_PR_DISABLED':
    case 'GITHUB_APP_DISABLED':
      return {
        tone: 'warning',
        message: 'Draft PR đang tắt cho kho lưu trữ này. Chủ sở hữu hoặc quản trị viên workspace cần bật tính năng trong cài đặt kho lưu trữ trước.',
        clearPreview: true,
      };
    case 'DRAFT_PR_ACCESS_DENIED':
    case 'WORKSPACE_ACCESS_DENIED':
      return {
        tone: 'error',
        message: 'Bạn không có quyền ghi vào kho lưu trữ GitHub này hoặc quyền truy cập đã bị thu hồi.',
        clearPreview: true,
      };
    case 'DRAFT_PATCH_UNUSABLE':
      return {
        tone: 'warning',
        message: 'AI không tạo được bản vá dùng được cho Draft PR (không có bản vá, vượt giới hạn hoặc không áp dụng được). Bạn vẫn có thể dùng gợi ý sửa lỗi hiện có.',
        clearPreview: true,
      };
    case 'DRAFT_PREVIEW_STALE':
      return {
        tone: 'warning',
        message: 'Bản xem trước đã cũ hoặc hết hạn. Hãy tạo bản xem trước mới trước khi xác nhận.',
        stale: true,
        clearPreview: true,
      };
    case 'DRAFT_PR_CONFLICT':
      return {
        tone: 'warning',
        message: 'Thao tác xuất bản đã được tiếp nhận hoặc xung đột với trạng thái hiện tại.',
        conflict: true,
      };
    case 'DRAFT_PR_PROVIDER_REJECTED':
      return {
        tone: 'warning',
        message: 'GitHub từ chối yêu cầu xuất bản sau khi thao tác đã được tiếp nhận. Không tự động thử lại; hãy kiểm tra trạng thái thao tác để đối chiếu các thay đổi có thể đã được tạo.',
        conflict: true,
      };
    case 'DRAFT_PR_INELIGIBLE':
      return {
        tone: 'warning',
        message: 'Công việc hoặc lần chạy CI này không còn đủ điều kiện để tạo Draft PR.',
        clearPreview: true,
      };
    case 'DRAFT_PR_RATE_LIMITED':
    case 'DRAFT_PR_AI_RATE_LIMITED':
    case 'GITHUB_APP_RATE_LIMITED':
    case 'RATE_LIMIT_EXCEEDED':
    case 'AI_RATE_LIMITED': {
      const seconds = wait ?? 10;
      return {
        tone: 'warning',
        message: `Thao tác Draft PR đang bị giới hạn. Thử lại sau ${seconds} giây.`,
        retrySeconds: seconds,
      };
    }
    case 'DRAFT_PR_PREVIEW_UNAVAILABLE':
    case 'DRAFT_PR_PUBLISH_UNAVAILABLE':
    case 'DRAFT_PR_AI_UNAVAILABLE':
    case 'GITHUB_APP_UNAVAILABLE':
    case 'AI_PROVIDER_UNAVAILABLE':
    case 'CI_DATA_UNAVAILABLE':
    case 'MEMBERSHIP_CHECK_UNAVAILABLE':
      return {
        tone: 'warning',
        message: 'Dịch vụ AI hoặc GitHub tạm thời không khả dụng. Vui lòng thử lại sau ít phút.',
      };
    case 'TASK_ARCHIVED':
      return {
        tone: 'warning',
        message: 'Công việc đã lưu trữ nên không thể tạo Draft PR.',
        clearPreview: true,
      };
    case 'TASK_NOT_FOUND':
      return {
        tone: 'error',
        message: 'Không tìm thấy công việc này hoặc bạn không còn quyền truy cập.',
        clearPreview: true,
      };
    default:
      break;
  }

  if (status === 403) {
    return {
      tone: 'error',
      message: 'Bạn không có quyền ghi vào kho lưu trữ GitHub này hoặc quyền truy cập đã bị thu hồi.',
      clearPreview: true,
    };
  }
  if (status === 422) {
    return {
      tone: 'warning',
      message: 'AI không tạo được bản vá dùng được cho Draft PR. Bạn vẫn có thể dùng gợi ý sửa lỗi hiện có.',
      clearPreview: true,
    };
  }
  if (status === 429) {
    const seconds = wait ?? 10;
    return {
      tone: 'warning',
      message: `Thao tác Draft PR đang bị giới hạn. Thử lại sau ${seconds} giây.`,
      retrySeconds: seconds,
    };
  }
  if (status === 409) {
    return {
      tone: 'warning',
      message: 'Thao tác xuất bản đã được tiếp nhận hoặc xung đột với trạng thái hiện tại.',
      conflict: true,
    };
  }
  if (status === 503 || (status !== undefined && status >= 500)) {
    return {
      tone: 'warning',
      message: 'Dịch vụ AI hoặc GitHub tạm thời không khả dụng. Vui lòng thử lại sau ít phút.',
    };
  }
  if (status === 0) {
    return {
      tone: 'warning',
      message: 'Không kết nối được máy chủ. Hãy thử lại khi mạng ổn định.',
    };
  }
  return { tone: 'error', message: fallback };
}

export function useDraftPr(
  workspaceId: string,
  taskId: string,
  options: UseDraftPrOptions = {},
) {
  const { request, user, sessionGeneration } = useAuth();
  const navigate = options.navigate ?? redirectToGitHubAppUrl;
  const actorId = user?.id ?? null;
  const scope = useMemo(() => ({ actorId, sessionGeneration, taskId, workspaceId }),
    [actorId, sessionGeneration, taskId, workspaceId]);

  const [stateScope, setStateScope] = useState<typeof scope | null>(null);
  const [latestChecked, setLatestCheckedState] = useState(false);
  const latestCheckedRef = useRef(false);
  const setLatestChecked = useCallback((checked: boolean) => {
    latestCheckedRef.current = checked;
    setLatestCheckedState(checked);
  }, []);
  const [preview, setPreviewState] = useState<DraftPrPreview | null>(null);
  const activePreviewRef = useRef<DraftPrPreview | null>(null);
  const setPreview = useCallback((value: DraftPrPreview | null) => {
    activePreviewRef.current = value;
    setPreviewState(value);
  }, []);
  const [repositoryName, setRepositoryName] = useState<string | null>(null);
  const [context, setContext] = useState<DraftAttemptContext | null>(null);
  const [operation, setOperation] = useState<DraftPrPublishView | null>(null);
  const [priorOperation, setPriorOperation] = useState<DraftPrPublishView | null>(null);
  const [checkedStatus, setCheckedStatusState] = useState<DraftPrPublishView | null>(null);
  const checkedStatusRef = useRef<DraftPrPublishView | null>(null);
  const setCheckedStatus = useCallback((value: DraftPrPublishView | null) => {
    checkedStatusRef.current = value;
    setCheckedStatusState(value);
  }, []);
  const [submitted, setSubmittedState] = useState<SubmittedPreview | null>(null);
  const trackedPreviewRef = useRef<SubmittedPreview | 'succeeded' | null>(null);
  const setSubmitted = useCallback((value: typeof trackedPreviewRef.current) => {
    trackedPreviewRef.current = value;
    setSubmittedState(value === 'succeeded' ? null : value);
  }, []);
  const [feedback, setFeedback] = useState<DraftPrFeedback | null>(null);
  const [grantRequired, setGrantRequired] = useState(false);
  const [busy, setBusy] = useState(false);
  const [polling, setPolling] = useState(false);
  const [pollTick, setPollTick] = useState(0);
  const [previewExpired, setPreviewExpired] = useState(false);
  const [retryAt, setRetryAt] = useState<number | null>(null);

  const busyRef = useRef(false);
  const actionRef = useRef<AbortController | null>(null);
  const pollRef = useRef<AbortController | null>(null);
  const pollCountRef = useRef(0);
  const activeScopeRef = useRef<typeof scope | null>(null);

  useLayoutEffect(() => {
    activeScopeRef.current = scope;
    setStateScope(scope);
    setLatestChecked(false);
    pollCountRef.current = 0;
    setPreview(null);
    setRepositoryName(null);
    setContext(null);
    setOperation(null);
    setPriorOperation(null);
    setCheckedStatus(null);
    setSubmitted(null);
    setFeedback(null);
    setGrantRequired(false);
    setBusy(false);
    setPolling(false);
    setPollTick(0);
    setPreviewExpired(false);
    setRetryAt(null);

    return () => {
      activeScopeRef.current = null;
      actionRef.current?.abort();
      pollRef.current?.abort();
      actionRef.current = null;
      pollRef.current = null;
      busyRef.current = false;
    };
  }, [scope, setCheckedStatus, setLatestChecked, setPreview, setSubmitted]);

  const beginAction = useCallback((): AbortController | null => {
    if (!scope.actorId || scope !== activeScopeRef.current || busyRef.current) return null;
    busyRef.current = true;
    setBusy(true);
    setFeedback(null);
    actionRef.current?.abort();
    const controller = new AbortController();
    actionRef.current = controller;
    return controller;
  }, [scope]);

  const endAction = useCallback((controller: AbortController) => {
    if (actionRef.current !== controller) return;
    actionRef.current = null;
    busyRef.current = false;
    setBusy(false);
  }, []);

  const handleOperationResult = useCallback(
    (view: DraftPrPublishView, mode: 'auto' | 'manual' | 'poll' | 'lookup') => {
      setOperation(view);
      const safeRestart = isSafeRestart(view);
      setCheckedStatus((mode === 'manual' || mode === 'poll') && safeRestart ? view : null);
      if (view.succeeded) {
        setSubmitted('succeeded');
        setPolling(false);
        setFeedback(view.baseDrift
          ? {
              tone: 'warning',
              message: 'Đã tạo pull request nháp nhưng nhánh cơ sở trên GitHub đã thay đổi. Hãy kiểm tra liên kết trước khi tiếp tục.',
            }
          : { tone: 'success', message: 'Đã tạo pull request nháp trên GitHub.' });
        return;
      }
      if (view.canStartNewPreview === true) {
        setSubmitted(null);
        setPolling(false);
      }
      if (view.stage === 'RECONCILIATION_REQUIRED') {
        setPolling(false);
        setFeedback({
          tone: 'warning',
          message: 'Kết quả xuất bản chưa chắc chắn. Kiểm tra trạng thái để xác minh kết quả trên GitHub.',
        });
        return;
      }
      if (mode === 'auto') {
        pollCountRef.current = 0;
        setPolling(true);
        setFeedback({ tone: 'info', message: 'Đã tiếp nhận yêu cầu xuất bản. Đang theo dõi trạng thái thao tác…' });
      } else if (mode === 'manual') {
        setPolling(false);
        const tracked = trackedPreviewRef.current;
        const message = safeRestart && tracked && tracked !== 'succeeded' && tracked.digest &&
          Date.parse(tracked.expiresAt) > Date.now()
          ? 'Đã đọc trạng thái mới nhất. Bạn có thể chọn tiếp tục xuất bản. GitHub và DevFlow sẽ kiểm tra lại quyền và trạng thái thao tác.'
          : 'Chưa có kết quả cuối. Bạn có thể kiểm tra lại trạng thái sau.';
        setFeedback({ tone: 'info', message });
      }
    },
    [setCheckedStatus, setSubmitted],
  );

  const checkLatest = useCallback(async () => {
    if (activePreviewRef.current || trackedPreviewRef.current || !isGitHubAppUuid(taskId)) return;
    const controller = beginAction();
    if (!controller) return;
    setLatestChecked(false);
    try {
      const latest = await fetchLatestDraftPr(request, taskId, controller.signal);
      if (controller.signal.aborted) return;
      setLatestChecked(true);
      if (!latest) return;
      if (latest.priorOperation !== undefined) {
        setPriorOperation(latest.priorOperation);
      }
      if (!latest.operation) {
        setOperation(null);
        if (latest.canStartNewPreview === true) setSubmitted(null);
        return;
      }
      if (!latest.operation.succeeded) {
        const expired = Date.parse(latest.expiresAt) <= Date.now();
        setPreviewExpired(expired);
        if (latest.canStartNewPreview === true) {
          setSubmitted(null);
        } else {
          setSubmitted({
            previewId: latest.previewId,
            digest: expired ? null : latest.digest,
            expiresAt: latest.expiresAt,
            reason: 'confirmed',
          });
        }
      }
      handleOperationResult(latest.operation, 'lookup');
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const info = describeDraftError(reason, 'Không kiểm tra được thao tác Draft PR gần nhất.');
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, endAction, handleOperationResult, request, setLatestChecked, setSubmitted, taskId]);

  useEffect(() => { void checkLatest(); }, [checkLatest]);

  const expirePreview = useCallback(() => {
    setPreview(null);
    setGrantRequired(false);
    setPreviewExpired(true);
    setFeedback({
      tone: 'warning',
      message: 'Bản xem trước đã hết hạn và nội dung diff đã được xóa khỏi màn hình. Hãy tạo bản xem trước mới nếu cần.',
    });
  }, [setPreview]);

  const activeExpiresAt = preview?.expiresAt ?? submitted?.expiresAt ?? null;

  useEffect(() => {
    if (!activeExpiresAt || previewExpired) return undefined;
    const expiresMs = Date.parse(activeExpiresAt);
    if (!Number.isFinite(expiresMs)) return undefined;
    const delay = Math.max(0, expiresMs - Date.now());
    const timer = window.setTimeout(() => {
      if (preview && activePreviewRef.current === preview) {
        expirePreview();
      } else if (submitted && trackedPreviewRef.current === submitted) {
        if (submitted.digest !== null) setSubmitted({ ...submitted, digest: null });
        setCheckedStatus(null);
        setPreviewExpired(true);
        setFeedback({
          tone: 'warning',
          message: 'Bản xem trước đã hết hạn. Không thể tiếp tục xuất bản; bạn vẫn có thể kiểm tra trạng thái thao tác.',
        });
      }
    }, delay);
    return () => window.clearTimeout(timer);
  }, [activeExpiresAt, expirePreview, preview, previewExpired, setCheckedStatus, setSubmitted, submitted]);

  useEffect(() => {
    if (retryAt === null) return undefined;
    const delay = Math.max(0, retryAt - Date.now());
    const timer = window.setTimeout(() => setRetryAt(null), delay);
    return () => window.clearTimeout(timer);
  }, [retryAt]);

  const pollingPreviewId = submitted?.previewId ?? null;

  useEffect(() => {
    if (!polling || !pollingPreviewId) return undefined;
    const controller = new AbortController();
    pollRef.current = controller;
    const timer = window.setTimeout(async () => {
      pollCountRef.current += 1;
      try {
        const view = await fetchDraftPrPublishStatus(request, taskId, pollingPreviewId, controller.signal);
        if (controller.signal.aborted) return;
        handleOperationResult(view, 'poll');
        if (view.succeeded || view.stage === 'RECONCILIATION_REQUIRED') return;
        if (pollCountRef.current < MAX_STATUS_POLLS) {
          setPollTick((value) => value + 1);
          return;
        }
        setPolling(false);
        setFeedback({
          tone: 'warning',
          message: isSafeRestart(view)
            ? 'Chưa có kết quả cuối. Bạn có thể kiểm tra lại hoặc chọn tiếp tục xuất bản.'
            : 'Chưa có kết quả cuối sau thời gian theo dõi. Bạn có thể kiểm tra lại trạng thái thủ công.',
        });
      } catch (reason) {
        if (controller.signal.aborted || isAbort(reason)) return;
        setPolling(false);
        setCheckedStatus(null);
        const tracked = trackedPreviewRef.current;
        if (reason instanceof ApiError && reason.status === 404 &&
            tracked && tracked !== 'succeeded' && tracked.reason !== 'confirmed') {
          setSubmitted(null);
          setLatestChecked(false);
          setFeedback({
            tone: 'warning',
            message: tracked.reason === 'cancel-unknown'
              ? 'Không tìm thấy thao tác xuất bản. Chưa xác nhận được việc hủy bản xem trước.'
              : 'Không tìm thấy thao tác xuất bản đã gửi. Chưa có thay đổi nào được xác nhận.',
          });
          return;
        }
        const info = describeDraftError(reason, 'Không kiểm tra được trạng thái xuất bản. Hãy thử lại thủ công.');
        if (info.stale) setPreviewExpired(true);
        if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
        setFeedback({ tone: 'warning', message: info.message });
      } finally {
        if (pollRef.current === controller) pollRef.current = null;
      }
    }, STATUS_POLL_INTERVAL_MS);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
      if (pollRef.current === controller) pollRef.current = null;
    };
  }, [handleOperationResult, pollTick, polling, pollingPreviewId, request, setCheckedStatus, setLatestChecked, setSubmitted, taskId]);

  const startPreview = useCallback(async () => {
    const tracked = trackedPreviewRef.current;
    if (!latestCheckedRef.current || activePreviewRef.current || (tracked && tracked !== 'succeeded') ||
        (retryAt !== null && Date.now() < retryAt)) return;
    const controller = beginAction();
    if (!controller) return;
    setGrantRequired(false);
    try {
      const activity = await fetchTaskGitActivity(request, workspaceId, taskId, controller.signal);
      if (controller.signal.aborted) return;
      const attempt = findDraftAttempt(activity);
      if (!attempt) {
        setFeedback({
          tone: 'warning',
          message: 'Chưa có lần chạy CI thất bại nào được liên kết với công việc này để tạo Draft PR.',
        });
        return;
      }
      setContext(attempt);
      setRepositoryName(attempt.repositoryName);

      const next = await createDraftPrPreview(request, taskId, attempt.pipelineId, controller.signal);
      if (controller.signal.aborted) return;
      if (isDraftPrPreviewExpired(next)) {
        setPreview(null);
        setPreviewExpired(true);
        setPolling(false);
        setGrantRequired(false);
        setFeedback({
          tone: 'warning',
          message: 'Bản xem trước đã hết hạn trước khi hiển thị nên nội dung diff không được đưa vào màn hình. Hãy tạo bản xem trước mới nếu cần.',
        });
        return;
      }
      if (operation) setPriorOperation(operation);
      setPreview(next);
      setPreviewExpired(false);
      setOperation(null);
      setSubmitted(null);
      setPolling(false);
      setGrantRequired(false);
      setFeedback({
        tone: 'info',
        message: 'Bản xem trước đã sẵn sàng. Hãy kiểm tra kỹ diff, mục tiêu và thời hạn trước khi xác nhận.',
      });
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      if (reason instanceof ApiError && reason.uncertain) {
        setPreview(null);
        setPolling(false);
        setGrantRequired(false);
        setFeedback({
          tone: 'warning',
          message: 'Chưa xác nhận được phản hồi tạo bản xem trước. Không có thay đổi nào được ghi lên GitHub; bạn có thể thử lại.',
        });
        return;
      }
      const info = describeDraftError(reason, 'Không tạo được bản xem trước Draft PR.');
      if (info.grantRequired) setGrantRequired(true);
      if (info.clearPreview) setPreview(null);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, endAction, operation, request, retryAt, setPreview, setSubmitted, taskId, workspaceId]);

  const boardId = getBoardIdFromLocation(taskId);
  const retryPending = retryAt !== null && Date.now() < retryAt;
  const canAuthorize = Boolean(
    grantRequired &&
    context &&
    boardId &&
    isGitHubAppUuid(actorId) &&
    isGitHubAppUuid(taskId) &&
    !busy &&
    !retryPending,
  );

  const authorizeGitHub = useCallback(async () => {
    if (retryAt !== null && Date.now() < retryAt) return;
    if (!grantRequired || !context || activeScopeRef.current !== scope) return;
    if (!boardId || boardId !== getBoardIdFromLocation(taskId) ||
        !isGitHubAppUuid(actorId) || !isGitHubAppUuid(taskId)) {
      setFeedback({
        tone: 'error',
        message: 'Không xác định được bảng hoặc phiên hiện tại để cấp quyền GitHub. Hãy mở lại công việc từ bảng.',
      });
      return;
    }
    const controller = beginAction();
    if (!controller) return;
    try {
      await beginDraftPrAuthorization(
        request,
        {
          actorId,
          boardId,
          taskId,
          pipelineId: context.pipelineId,
        },
        controller.signal,
        (url) => {
          if (boardId !== getBoardIdFromLocation(taskId)) {
            throw new Error('The task board changed during GitHub authorization.');
          }
          navigate(url);
        },
      );
      if (controller.signal.aborted) return;
      setFeedback({
        tone: 'info',
        message: 'Đang chuyển đến GitHub để cấp quyền. Khi quay lại, hãy chủ động tạo bản xem trước Draft PR.',
      });
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const info = describeDraftError(reason, 'Không bắt đầu được quy trình cấp quyền GitHub.');
      if (info.grantRequired) setGrantRequired(true);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [actorId, beginAction, boardId, context, endAction, grantRequired, navigate, request, retryAt, scope, taskId]);

  const confirmPreview = useCallback(async () => {
    if (!preview || preview !== activePreviewRef.current || activeScopeRef.current !== scope ||
        (retryAt !== null && Date.now() < retryAt)) return;
    if (isDraftPrPreviewExpired(preview)) {
      expirePreview();
      return;
    }
    const snapshot = preview;
    const controller = beginAction();
    if (!controller) return;
    try {
      const view = await confirmDraftPrPreview(
        request,
        taskId,
        snapshot.id,
        snapshot.digest,
        controller.signal,
      );
      if (controller.signal.aborted) return;
      const submittedInfo: SubmittedPreview = {
        previewId: snapshot.id,
        digest: snapshot.digest,
        expiresAt: snapshot.expiresAt,
        reason: 'confirmed',
      };
      setPreview(null);
      setGrantRequired(false);
      setSubmitted(submittedInfo);
      handleOperationResult(view, 'auto');
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const info = describeDraftError(reason, 'Không xác nhận được bản xem trước Draft PR.');
      if (isUncertainMutation(reason)) {
        setPreview(null);
        setSubmitted({
          previewId: snapshot.id,
          digest: snapshot.digest,
          expiresAt: snapshot.expiresAt,
          reason: 'confirm-uncertain',
        });
        setOperation(null);
        setPolling(true);
        setFeedback({
          tone: 'warning',
          message: 'Chưa xác nhận được phản hồi xuất bản. Không tự động gửi lại; đang kiểm tra trạng thái thao tác.',
        });
        return;
      }
      if (info.conflict || problemCode(reason) === 'GITHUB_APP_RATE_LIMITED') {
        setPreview(null);
        setSubmitted({
          previewId: snapshot.id,
          digest: snapshot.digest,
          expiresAt: snapshot.expiresAt,
          reason: 'confirm-uncertain',
        });
        setPolling(false);
        if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
        setFeedback({
          tone: 'warning',
          message: info.retrySeconds
            ? `${info.message} Sau đó, hãy kiểm tra trạng thái xuất bản.`
            : 'Thao tác xuất bản có thể đã được tiếp nhận. Hãy kiểm tra trạng thái thao tác.',
        });
        return;
      }
      if (info.grantRequired) setGrantRequired(true);
      if (info.clearPreview) setPreview(null);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, endAction, expirePreview, handleOperationResult, preview, request, retryAt, scope,
    setPreview, setSubmitted, taskId]);

  const cancelPreview = useCallback(async () => {
    if (!preview || preview !== activePreviewRef.current || activeScopeRef.current !== scope ||
        (retryAt !== null && Date.now() < retryAt)) return;
    if (isDraftPrPreviewExpired(preview)) {
      expirePreview();
      return;
    }
    const snapshot = preview;
    const controller = beginAction();
    if (!controller) return;
    try {
      await cancelDraftPrPreview(request, taskId, snapshot.id, controller.signal);
      if (controller.signal.aborted) return;
      setPreview(null);
      setSubmitted(null);
      setOperation(null);
      setPolling(false);
      setGrantRequired(false);
      setFeedback({
        tone: 'info',
        message: 'Đã hủy bản xem trước. Không có thay đổi nào được ghi lên GitHub.',
      });
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const info = describeDraftError(reason, 'Không hủy được bản xem trước.');
      if (info.conflict) {
        setPreview(null);
        setSubmitted({
          previewId: snapshot.id,
          digest: snapshot.digest,
          expiresAt: snapshot.expiresAt,
          reason: 'confirmed',
        });
        setPolling(false);
        setFeedback({
          tone: 'warning',
          message: 'Không thể hủy vì thao tác xuất bản đã được tiếp nhận. Đang kiểm tra trạng thái thao tác.',
        });
        try {
          const view = await fetchDraftPrPublishStatus(request, taskId, snapshot.id, controller.signal);
          if (!controller.signal.aborted) handleOperationResult(view, 'auto');
        } catch (statusReason) {
          if (controller.signal.aborted || isAbort(statusReason)) return;
          setFeedback({
            tone: 'warning',
            message: 'Thao tác xuất bản đã được tiếp nhận nhưng chưa đọc được trạng thái. Hãy kiểm tra trạng thái thủ công.',
          });
        }
        return;
      }
      if (isUncertainMutation(reason)) {
        setPreview(null);
        setSubmitted({
          previewId: snapshot.id,
          digest: snapshot.digest,
          expiresAt: snapshot.expiresAt,
          reason: 'cancel-unknown',
        });
        setOperation(null);
        setPolling(false);
        setFeedback({
          tone: 'warning',
          message: 'Chưa xác nhận được việc hủy. Không tự động gửi lại; hãy kiểm tra trạng thái thao tác.',
        });
        return;
      }
      if (info.clearPreview) setPreview(null);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, endAction, expirePreview, handleOperationResult, preview, request, retryAt, scope,
    setPreview, setSubmitted, taskId]);

  const checkStatus = useCallback(async () => {
    const snapshot = submitted;
    const inspection = operation && !operation.succeeded
      ? operation
      : priorOperation && !priorOperation.succeeded
        ? priorOperation
        : null;
    const previewId = snapshot?.previewId ?? inspection?.previewId ?? null;
    if (!previewId || (snapshot && trackedPreviewRef.current !== snapshot) ||
        (retryAt !== null && Date.now() < retryAt)) return;
    const controller = beginAction();
    if (!controller) return;
    pollRef.current?.abort();
    setPolling(false);
    setCheckedStatus(null);
    try {
      const view = await fetchDraftPrPublishStatus(request, taskId, previewId, controller.signal);
      if (controller.signal.aborted) return;
      handleOperationResult(view, 'manual');
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      if (reason instanceof ApiError && reason.status === 404) {
        if (snapshot) {
          if (snapshot.reason !== 'confirmed') {
            setSubmitted(null);
            setLatestChecked(false);
            setOperation(null);
            setFeedback({
              tone: 'warning',
              message: snapshot.reason === 'cancel-unknown'
                ? 'Không tìm thấy thao tác xuất bản. Chưa xác nhận được việc hủy bản xem trước.'
                : 'Không tìm thấy thao tác xuất bản đã gửi. Chưa có thay đổi nào được xác nhận.',
            });
            return;
          }
          setFeedback({
            tone: 'warning',
            message: 'Không tìm thấy trạng thái thao tác đã tiếp nhận. Hãy thử kiểm tra lại.',
          });
          return;
        }
        if (inspection === priorOperation) setPriorOperation(null);
        else setOperation(null);
        setFeedback({
          tone: 'warning',
          message: 'Không tìm thấy trạng thái thao tác trước. Hãy kiểm tra lại Draft PR gần nhất.',
        });
        return;
      }
      const info = describeDraftError(reason, 'Không kiểm tra được trạng thái xuất bản. Hãy thử lại thủ công.');
      if (info.stale) setPreviewExpired(true);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      setFeedback({ tone: 'warning', message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, endAction, handleOperationResult, operation, priorOperation, request, retryAt,
    setCheckedStatus, setLatestChecked, setSubmitted, submitted, taskId]);

  const resumePublish = useCallback(async () => {
    if (!submitted?.digest || trackedPreviewRef.current !== submitted ||
        !checkedStatus || checkedStatus !== checkedStatusRef.current ||
        checkedStatus.previewId !== submitted.previewId || polling || previewExpired ||
        (retryAt !== null && Date.now() < retryAt)) {
      return;
    }
    if (Date.parse(submitted.expiresAt) <= Date.now()) {
      setPreviewExpired(true);
      setFeedback({
        tone: 'warning',
        message: 'Bản xem trước đã hết hạn nên không thể tiếp tục xuất bản. Bạn vẫn có thể kiểm tra trạng thái thao tác.',
      });
      return;
    }
    const { previewId, digest } = submitted;
    const controller = beginAction();
    if (!controller) return;
    setCheckedStatus(null);
    try {
      const view = await resumeDraftPrPublish(
        request,
        taskId,
        previewId,
        digest,
        controller.signal,
      );
      if (controller.signal.aborted) return;
      handleOperationResult(view, 'auto');
    } catch (reason) {
      if (controller.signal.aborted || isAbort(reason)) return;
      const info = describeDraftError(reason, 'Không tiếp tục được yêu cầu xuất bản.');
      if (isUncertainMutation(reason)) {
        setFeedback({
          tone: 'warning',
          message: 'Không xác nhận được yêu cầu tiếp tục xuất bản. Không tự động gửi lại; hãy kiểm tra trạng thái thao tác.',
        });
        return;
      }
      if (info.stale) setPreviewExpired(true);
      if (info.retrySeconds) setRetryAt(Date.now() + info.retrySeconds * 1000);
      if (info.conflict) {
        setFeedback({
          tone: 'warning',
          message: 'Chưa thể tiếp tục xuất bản. Hãy kiểm tra lại trạng thái trước khi thử tiếp.',
        });
        return;
      }
      setFeedback({ tone: info.tone, message: info.message });
    } finally {
      endAction(controller);
    }
  }, [beginAction, checkedStatus, endAction, handleOperationResult, polling, previewExpired, request,
    retryAt, setCheckedStatus, submitted, taskId]);

  const visible = stateScope === scope;
  const visiblePreview = visible && preview && !isDraftPrPreviewExpired(preview) ? preview : null;
  const inspectableOperation = operation
    ? (!operation.succeeded ? operation : null)
    : priorOperation && !priorOperation.succeeded
      ? priorOperation
      : null;
  const canCheckStatus = Boolean(
    visible && !busy && !retryPending && (submitted || inspectableOperation),
  );
  const showResume = Boolean(visible && submitted && isSafeRestart(operation));
  const canResume = Boolean(
    visible && submitted?.digest && checkedStatus && checkedStatus === operation && !polling && !previewExpired &&
    Date.parse(submitted.expiresAt) > Date.now() && !busy && !retryPending,
  );

  return {
    preview: visible ? visiblePreview : null,
    repositoryName: visible ? repositoryName : null,
    operation: visible ? operation : null,
    priorOperation: visible ? priorOperation : null,
    resolutionRequired: visible && Boolean((operation ?? priorOperation)?.resolutionRequired),
    feedback: visible ? feedback : null,
    grantRequired: visible && grantRequired,
    busy: visible && busy,
    polling: visible && polling,
    previewExpired: visible && previewExpired,
    retryAt: visible ? retryAt : null,
    hasSubmitted: Boolean(visible && submitted),
    canAuthorize: visible && canAuthorize,
    canStartPreview: visible && latestChecked && !preview && !submitted && !busy && !retryPending,
    canCheckLatest: Boolean(visible && actorId && isGitHubAppUuid(taskId) && !busy && !retryPending),
    canCheckStatus,
    canResume,
    showResume,
    checkLatest,
    startPreview,
    authorizeGitHub,
    confirmPreview,
    cancelPreview,
    checkStatus,
    resumePublish,
  };
}
