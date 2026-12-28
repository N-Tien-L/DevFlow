import { type DragEvent, type FormEvent, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import clsx from 'clsx';
import {
  assignTasksToSprint,
  completeSprint,
  createSprint,
  getBoard,
  getBoardBacklog,
  listBoardSprints,
  listWorkspaceMembers,
  removeTasksFromSprint,
  reorderBacklogTask,
  startSprint,
  updateSprint,
} from '../api/boardApi';
import { problemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { resolveTaskAssigneeIds } from '../board/boardValidation';
import { AssigneeAvatarStack } from '../components/board/AssigneeAvatarStack';
import {
  AlertCircleIcon,
  ArchiveIcon,
  CalendarIcon,
  CheckCircleIcon,
  ChevronDownIcon,
  ChevronUpIcon,
  EditPencilIcon,
  GripVerticalIcon,
  PlusIcon,
  RefreshIcon,
  XIcon,
} from '../components/common/Icons';
import {
  Badge,
  BlockedBadge,
  EmptyStatePanel,
  IssueTypeBadge,
  LoadingSpinner,
  PriorityBadge,
  StatusCategoryBadge,
  StoryPointsBadge,
} from '../components/common/UiPrimitives';
import { useBoardSync } from '../hooks/useBoardSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import {
  ApiError,
  type BacklogResponse,
  type BacklogTaskItem,
  type BoardResponse,
  type SprintResponse,
  type SprintStatus,
  type SprintUnfinishedAction,
  type WorkspaceMember,
} from '../types/board';

function formatSprintError(reason: unknown): string {
  if (reason instanceof ApiError) {
    const code = problemCode(reason);
    if (code === 'ACTIVE_SPRINT_EXISTS') {
      return 'Bảng này đã có một sprint đang chạy. Hãy hoàn thành sprint hiện tại trước khi bắt đầu sprint mới.';
    }
    if (code === 'INVALID_SPRINT_STATE') {
      return 'Trạng thái sprint không cho phép thao tác này. Hãy tải lại dữ liệu.';
    }
    if (code === 'TARGET_SPRINT_REQUIRED') {
      return 'Vui lòng chọn sprint kế hoạch đích để chuyển các công việc chưa hoàn thành.';
    }
    if (code === 'INVALID_TARGET_SPRINT') {
      return 'Sprint đích không hợp lệ hoặc không ở trạng thái Kế hoạch.';
    }
    if (code === 'INVALID_DATE_RANGE') {
      return 'Ngày kết thúc phải sau hoặc trùng với ngày bắt đầu (tối đa 365 ngày).';
    }
    if (code === 'INVALID_ANCHOR') {
      return 'Vị trí sắp xếp không còn hợp lệ. Danh sách backlog sẽ được làm mới.';
    }
    if (code === 'TASK_NOT_IN_BACKLOG') {
      return 'Công việc này đang thuộc một sprint. Hãy đưa về backlog trước khi sắp xếp.';
    }
    if (code === 'TASK_ARCHIVED') {
      return 'Không thể thao tác với công việc đã lưu trữ.';
    }
    if (code === 'BOARD_ARCHIVED') {
      return 'Board đã lưu trữ nên không thể thay đổi backlog hoặc sprint.';
    }
    if (code === 'SPRINT_LIMIT_REACHED') {
      return 'Board đã đạt giới hạn tối đa số lượng sprint.';
    }
    if (code === 'FIELD_REQUIRED' || code === 'FIELD_TOO_LONG' || code === 'VALIDATION_FAILED') {
      return 'Thông tin nhập chưa hợp lệ (tên sprint tối đa 120 ký tự, mục tiêu tối đa 1.000 ký tự).';
    }
    if (code === 'RATE_LIMIT_EXCEEDED' || reason.status === 429) {
      const wait = retryAfterSeconds(reason);
      return wait ? `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${wait} giây.` : 'Bạn thao tác quá nhanh. Thử lại sau ít giây.';
    }
    if (reason.status === 401) return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại.';
    if (reason.status === 403) return 'Bạn không có quyền thực hiện thao tác này.';
    if (reason.status === 404) return 'Không tìm thấy board, sprint hoặc công việc yêu cầu.';
  }
  return 'Không thể hoàn tất thao tác lúc này. Vui lòng thử lại.';
}

function sprintStatusLabel(status: SprintStatus): { label: string; tone: 'success' | 'brand' | 'neutral' } {
  if (status === 'ACTIVE') return { label: 'Đang chạy', tone: 'success' };
  if (status === 'PLANNED') return { label: 'Kế hoạch', tone: 'brand' };
  return { label: 'Đã hoàn thành', tone: 'neutral' };
}

function formatDateRange(start: string | null, end: string | null): string {
  if (!start && !end) return 'Chưa đặt lịch';
  if (start && end) return `${start} -> ${end}`;
  return start ?? end ?? 'Chưa đặt lịch';
}

export default function BacklogSprintPage() {
  const { boardId } = useParams();

  if (!boardId) {
    return (
      <main className="mx-auto max-w-5xl px-4 py-10">
        <EmptyStatePanel
          icon={<AlertCircleIcon className="size-6" />}
          title="Chưa chọn board"
          description="Hãy mở một board trước khi quản lý Backlog và Sprint."
          actions={(
            <Link
              to="/boards"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
            >
              <span>Quay về danh sách Board</span>
            </Link>
          )}
        />
      </main>
    );
  }

  return <BacklogSprintPageContent key={boardId} boardId={boardId} />;
}

function BacklogSprintPageContent({ boardId }: { boardId: string }) {
  const navigate = useNavigate();
  const { user, ready: authReady, request, getValidAccessToken, sessionGeneration } = useAuth();

  const [board, setBoard] = useState<BoardResponse | null>(null);
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [backlog, setBacklog] = useState<BacklogResponse | null>(null);
  const [sprints, setSprints] = useState<SprintResponse[]>([]);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [actionNotice, setActionNotice] = useState<string | null>(null);
  const [modalError, setModalError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  // Drag-and-drop state for backlog
  const [dragTaskId, setDragTaskId] = useState<string | null>(null);
  const [dragOverTaskId, setDragOverTaskId] = useState<string | null>(null);

  // Create/Edit sprint form state
  const [sprintFormMode, setSprintFormMode] = useState<
    null | { kind: 'create' } | { kind: 'edit'; sprint: SprintResponse }
  >(null);
  const [formName, setFormName] = useState('');
  const [formGoal, setFormGoal] = useState('');
  const [formStartDate, setFormStartDate] = useState('');
  const [formEndDate, setFormEndDate] = useState('');

  // Complete sprint modal state
  const [completingSprint, setCompletingSprint] = useState<SprintResponse | null>(null);
  const [unfinishedAction, setUnfinishedAction] = useState<SprintUnfinishedAction>('MOVE_TO_BACKLOG');
  const [targetSprintId, setTargetSprintId] = useState('');

  // Show/hide completed sprints
  const [showCompleted, setShowCompleted] = useState(false);

  const loadControllerRef = useRef<AbortController | null>(null);
  const mutationControllerRef = useRef<AbortController | null>(null);
  const loadGenerationRef = useRef(0);
  const backlogRef = useRef<BacklogResponse | null>(null);
  const mountedRef = useRef(true);
  const activeBoardIdRef = useRef(boardId);
  const mutationInFlightRef = useRef(0);
  const lastLocalMutationAtRef = useRef(0);

  useEffect(() => {
    mountedRef.current = true;
    activeBoardIdRef.current = boardId;
    return () => {
      mountedRef.current = false;
      loadControllerRef.current?.abort();
      mutationControllerRef.current?.abort();
    };
  }, [boardId]);

  const membersById = useMemo(
    () => new Map(members.map((member) => [member.userId, member])),
    [members],
  );

  const loadData = useCallback(async (silent = false) => {
    loadControllerRef.current?.abort();
    const controller = new AbortController();
    loadControllerRef.current = controller;
    const generation = ++loadGenerationRef.current;

    if (!silent) {
      setLoading(true);
      setError(null);
    }

    try {
      const [boardRes, backlogRes, sprintsRes] = await Promise.all([
        getBoard(request, boardId, controller.signal),
        getBoardBacklog(request, boardId, controller.signal),
        listBoardSprints(request, boardId, controller.signal),
      ]);
      if (
        !mountedRef.current
        || activeBoardIdRef.current !== boardId
        || controller.signal.aborted
        || generation !== loadGenerationRef.current
      ) {
        return;
      }
      setError(null);
      setBoard(boardRes);
      backlogRef.current = backlogRes;
      setBacklog(backlogRes);
      setSprints(Array.isArray(sprintsRes) ? sprintsRes : []);
      setLoading(false);

      if (boardRes.workspaceId) {
        try {
          const memberPage = await listWorkspaceMembers(request, boardRes.workspaceId, '', 0, controller.signal);
          if (
            mountedRef.current
            && activeBoardIdRef.current === boardId
            && !controller.signal.aborted
            && generation === loadGenerationRef.current
          ) {
            setMembers(Array.isArray(memberPage?.items) ? memberPage.items : []);
          }
        } catch {
          // Member directory enrichment is optional; fallback labels remain clean.
        }
      }
    } catch (reason: unknown) {
      if (
        !mountedRef.current
        || activeBoardIdRef.current !== boardId
        || controller.signal.aborted
        || generation !== loadGenerationRef.current
      ) {
        return;
      }
      const message = formatSprintError(reason);
      if (silent && backlogRef.current !== null) {
        setActionError(message);
      } else {
        setError(message);
      }
      setLoading(false);
    }
  }, [boardId, request]);

  useEffect(() => {
    if (!authReady || !user) return undefined;
    void loadData(false);
    return () => {
      loadControllerRef.current?.abort();
    };
  }, [authReady, loadData, sessionGeneration, user]);

  const handleRealtimeMutation = useCallback((message: BoardMutationMessage) => {
    if (message.type === 'BOARD_DELETED') {
      navigate('/boards', { replace: true });
      return;
    }
    if (
      message.type === 'SPRINT_UPDATED'
      || message.type === 'BACKLOG_UPDATED'
      || message.type === 'BOARD_UPDATED'
      || message.type === 'BOARD_BULK_MUTATED'
      || message.type.startsWith('CARD_')
    ) {
      const isSelfEcho = Boolean(message.actorId && user?.id && message.actorId === user.id);
      if (
        isSelfEcho
        && (mutationInFlightRef.current > 0 || Date.now() - lastLocalMutationAtRef.current < 1500)
      ) {
        return;
      }
      void loadData(true);
    }
  }, [loadData, navigate, user?.id]);

  const noop = useCallback(() => undefined, []);

  useBoardSync({
    boardId,
    enabled: authReady && Boolean(user) && Boolean(boardId),
    sessionGeneration,
    getValidAccessToken,
    onMessage: handleRealtimeMutation,
    onMalformedMessage: noop,
    onConnected: noop,
    onStatus: noop,
  });

  const activeSprint = useMemo(() => sprints.find((s) => s.status === 'ACTIVE') ?? null, [sprints]);
  const plannedSprints = useMemo(() => sprints.filter((s) => s.status === 'PLANNED'), [sprints]);
  const completedSprints = useMemo(() => sprints.filter((s) => s.status === 'COMPLETED'), [sprints]);
  const assignableSprints = useMemo(
    () => sprints.filter((s) => s.status === 'ACTIVE' || s.status === 'PLANNED'),
    [sprints],
  );
  const readOnly = Boolean(board?.archived);

  const beginMutation = () => {
    mutationControllerRef.current?.abort();
    const controller = new AbortController();
    mutationControllerRef.current = controller;
    mutationInFlightRef.current += 1;
    return controller;
  };

  const isStaleMutation = (controller: AbortController) =>
    !mountedRef.current || activeBoardIdRef.current !== boardId || controller.signal.aborted;

  const endMutation = (controller: AbortController) => {
    mutationInFlightRef.current = Math.max(0, mutationInFlightRef.current - 1);
    if (mutationControllerRef.current === controller) {
      mutationControllerRef.current = null;
    }
    if (mountedRef.current && activeBoardIdRef.current === boardId) {
      setBusy(false);
    }
  };

  const closeSprintFormModal = () => {
    setSprintFormMode(null);
    setModalError(null);
  };

  const closeCompleteModal = () => {
    setCompletingSprint(null);
    setModalError(null);
  };

  const openCreateSprint = () => {
    setActionError(null);
    setModalError(null);
    setFormName(`Sprint ${sprints.length + 1}`);
    setFormGoal('');
    setFormStartDate('');
    setFormEndDate('');
    setSprintFormMode({ kind: 'create' });
  };

  const openEditSprint = (sprint: SprintResponse) => {
    setActionError(null);
    setModalError(null);
    setFormName(sprint.name);
    setFormGoal(sprint.goal ?? '');
    setFormStartDate(sprint.startDate ?? '');
    setFormEndDate(sprint.endDate ?? '');
    setSprintFormMode({ kind: 'edit', sprint });
  };

  const handleSprintFormSubmit = async (event: FormEvent) => {
    event.preventDefault();
    if (!sprintFormMode || readOnly || busy) return;
    if (!formName.trim()) {
      setModalError('Tên sprint không được để trống.');
      return;
    }
    if (sprintFormMode.kind === 'edit' && sprintFormMode.sprint.status === 'ACTIVE' && (!formStartDate || !formEndDate)) {
      setModalError('Sprint đang chạy phải giữ đầy đủ ngày bắt đầu và ngày kết thúc.');
      return;
    }
    if (formStartDate && formEndDate && formEndDate < formStartDate) {
      setModalError('Ngày kết thúc phải sau hoặc trùng với ngày bắt đầu.');
      return;
    }

    const controller = beginMutation();
    setBusy(true);
    setModalError(null);
    setActionError(null);
    setActionNotice(null);
    try {
      if (sprintFormMode.kind === 'create') {
        await createSprint(
          request,
          boardId,
          {
            name: formName.trim(),
            goal: formGoal.trim() || null,
            startDate: formStartDate || null,
            endDate: formEndDate || null,
          },
          controller.signal,
        );
        if (isStaleMutation(controller)) return;
        lastLocalMutationAtRef.current = Date.now();
        setActionNotice('Đã tạo sprint mới thành công.');
      } else {
        await updateSprint(
          request,
          sprintFormMode.sprint.id,
          {
            name: formName.trim(),
            goal: formGoal.trim() || null,
            startDate: formStartDate || null,
            endDate: formEndDate || null,
          },
          controller.signal,
        );
        if (isStaleMutation(controller)) return;
        lastLocalMutationAtRef.current = Date.now();
        setActionNotice('Đã cập nhật thông tin sprint.');
      }
      setSprintFormMode(null);
      setModalError(null);
      await loadData(true);
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      setModalError(formatSprintError(reason));
    } finally {
      endMutation(controller);
    }
  };

  const handleStartSprint = async (sprint: SprintResponse) => {
    if (readOnly || busy) return;
    const controller = beginMutation();
    setBusy(true);
    setActionError(null);
    setActionNotice(null);
    try {
      await startSprint(request, sprint.id, undefined, controller.signal);
      if (isStaleMutation(controller)) return;
      lastLocalMutationAtRef.current = Date.now();
      setActionNotice(`Đã bắt đầu "${sprint.name}".`);
      await loadData(true);
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      setActionError(formatSprintError(reason));
    } finally {
      endMutation(controller);
    }
  };

  const openCompleteModal = (sprint: SprintResponse) => {
    setActionError(null);
    setModalError(null);
    setCompletingSprint(sprint);
    const defaultNext = plannedSprints[0]?.id ?? '';
    setUnfinishedAction(defaultNext ? 'MOVE_TO_NEXT_SPRINT' : 'MOVE_TO_BACKLOG');
    setTargetSprintId(defaultNext);
  };

  const handleCompleteSprintSubmit = async (event: FormEvent) => {
    event.preventDefault();
    if (!completingSprint || readOnly || busy) return;
    if (unfinishedAction === 'MOVE_TO_NEXT_SPRINT' && !targetSprintId) {
      setModalError('Vui lòng chọn sprint kế hoạch đích.');
      return;
    }

    const controller = beginMutation();
    setBusy(true);
    setModalError(null);
    setActionError(null);
    setActionNotice(null);
    try {
      const result = await completeSprint(
        request,
        completingSprint.id,
        {
          unfinishedAction,
          targetSprintId: unfinishedAction === 'MOVE_TO_NEXT_SPRINT' ? targetSprintId : null,
        },
        controller.signal,
      );
      if (isStaleMutation(controller)) return;
      lastLocalMutationAtRef.current = Date.now();
      setCompletingSprint(null);
      setModalError(null);
      setActionNotice(
        `Đã hoàn thành "${result.sprint.name}" (${result.completedTaskCount} thẻ xong, ${result.movedTaskCount} thẻ chưa xong đã được chuyển).`,
      );
      await loadData(true);
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      setModalError(formatSprintError(reason));
    } finally {
      endMutation(controller);
    }
  };

  const handleAssignToSprint = async (taskId: string, sprintId: string) => {
    if (!sprintId || readOnly || busy) return;
    const controller = beginMutation();
    setBusy(true);
    setActionError(null);
    setActionNotice(null);
    try {
      await assignTasksToSprint(request, sprintId, [taskId], controller.signal);
      if (isStaleMutation(controller)) return;
      lastLocalMutationAtRef.current = Date.now();
      setActionNotice('Đã thêm công việc vào sprint.');
      await loadData(true);
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      setActionError(formatSprintError(reason));
    } finally {
      endMutation(controller);
    }
  };

  const handleRemoveFromSprint = async (sprintId: string, taskId: string) => {
    if (readOnly || busy) return;
    const controller = beginMutation();
    setBusy(true);
    setActionError(null);
    setActionNotice(null);
    try {
      await removeTasksFromSprint(request, sprintId, [taskId], controller.signal);
      if (isStaleMutation(controller)) return;
      lastLocalMutationAtRef.current = Date.now();
      setActionNotice('Đã đưa công việc trở lại Product Backlog.');
      await loadData(true);
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      setActionError(formatSprintError(reason));
    } finally {
      endMutation(controller);
    }
  };

  const reorderBacklogByIndex = async (fromIndex: number, toIndex: number) => {
    if (readOnly || busy || !backlog || fromIndex === toIndex) return;
    const currentItems = backlog.items;
    if (fromIndex < 0 || fromIndex >= currentItems.length || toIndex < 0 || toIndex >= currentItems.length) {
      return;
    }

    const moved = currentItems[fromIndex];
    const withoutMoved = currentItems.filter((_, idx) => idx !== fromIndex);
    const nextOrder = [...withoutMoved];
    nextOrder.splice(toIndex, 0, moved);

    const previousTaskId = toIndex > 0 ? nextOrder[toIndex - 1].id : null;
    const nextTaskId = toIndex < nextOrder.length - 1 ? nextOrder[toIndex + 1].id : null;

    const previousBacklog = backlog;
    const optimisticBacklog = { ...backlog, items: nextOrder };
    backlogRef.current = optimisticBacklog;
    setBacklog(optimisticBacklog);

    const controller = beginMutation();
    setBusy(true);
    setActionError(null);
    setActionNotice(null);

    try {
      const response = await reorderBacklogTask(
        request,
        boardId,
        {
          taskId: moved.id,
          previousTaskId,
          nextTaskId,
        },
        controller.signal,
      );
      if (isStaleMutation(controller)) return;
      lastLocalMutationAtRef.current = Date.now();
      setBacklog((current) => {
        if (!current) return current;
        const updated = {
          ...current,
          items: current.items.map((item) =>
            item.id === response.taskId ? { ...item, backlogRank: response.backlogRank } : item,
          ),
        };
        backlogRef.current = updated;
        return updated;
      });
      setActionNotice(`Đã cập nhật thứ tự ưu tiên cho "${moved.title}".`);
      if (response.rebalanced) {
        await loadData(true);
      }
    } catch (reason: unknown) {
      if (isStaleMutation(controller)) return;
      backlogRef.current = previousBacklog;
      setBacklog(previousBacklog);
      setActionError(formatSprintError(reason));
      const code = reason instanceof ApiError ? problemCode(reason) : undefined;
      if (
        code === 'INVALID_ANCHOR'
        || code === 'TASK_NOT_IN_BACKLOG'
        || code === 'TASK_ARCHIVED'
        || (reason instanceof ApiError && (reason.status === 404 || reason.status === 409))
      ) {
        await loadData(true);
      }
    } finally {
      endMutation(controller);
    }
  };

  const handleDragStart = (event: DragEvent<HTMLLIElement>, taskId: string) => {
    if (readOnly || busy) {
      event.preventDefault();
      return;
    }
    setDragTaskId(taskId);
    event.dataTransfer.effectAllowed = 'move';
    event.dataTransfer.setData('text/plain', taskId);
  };

  const handleDragOver = (event: DragEvent<HTMLLIElement>, overTaskId: string) => {
    if (readOnly || busy || !dragTaskId || dragTaskId === overTaskId) return;
    event.preventDefault();
    event.dataTransfer.dropEffect = 'move';
    setDragOverTaskId(overTaskId);
  };

  const handleDrop = (event: DragEvent<HTMLLIElement>, targetTaskId: string) => {
    event.preventDefault();
    const sourceId = dragTaskId || event.dataTransfer.getData('text/plain');
    setDragTaskId(null);
    setDragOverTaskId(null);
    if (readOnly || busy || !sourceId || !backlog || sourceId === targetTaskId) return;
    const fromIndex = backlog.items.findIndex((item) => item.id === sourceId);
    const toIndex = backlog.items.findIndex((item) => item.id === targetTaskId);
    if (fromIndex >= 0 && toIndex >= 0) {
      void reorderBacklogByIndex(fromIndex, toIndex);
    }
  };

  const handleDragEnd = () => {
    setDragTaskId(null);
    setDragOverTaskId(null);
  };

  const renderSprintCard = (sprint: SprintResponse) => {
    const statusMeta = sprintStatusLabel(sprint.status);
    const pct = sprint.totalTaskCount > 0
      ? Math.round((sprint.doneTaskCount / sprint.totalTaskCount) * 100)
      : 0;
    const unfinishedCount = sprint.totalTaskCount - sprint.doneTaskCount;

    return (
      <article
        key={sprint.id}
        data-testid={`sprint-card-${sprint.id}`}
        className={clsx(
          'rounded-xl border bg-white p-4',
          sprint.status === 'ACTIVE'
            ? 'border-indigo-300 border-l-4 border-l-indigo-500'
            : 'border-slate-200/90',
        )}
      >
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-2">
              <h3 className="text-sm font-extrabold break-words text-slate-950 sm:text-base">{sprint.name}</h3>
              <Badge tone={statusMeta.tone}>{statusMeta.label}</Badge>
              <span className="inline-flex items-center gap-1 text-xs text-slate-500">
                <CalendarIcon className="size-3.5" />
                <span>{formatDateRange(sprint.startDate, sprint.endDate)}</span>
              </span>
            </div>
            {sprint.goal && (
              <p className="mt-1 text-xs leading-5 text-slate-600">{sprint.goal}</p>
            )}
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <span className="tabular-nums rounded-lg bg-slate-100 px-2.5 py-1 text-xs font-semibold text-slate-700">
              {sprint.doneTaskCount}/{sprint.totalTaskCount} thẻ · {sprint.doneStoryPoints}/{sprint.totalStoryPoints} pts
            </span>
            {!readOnly && sprint.status !== 'COMPLETED' && (
              <button
                type="button"
                disabled={busy}
                onClick={() => openEditSprint(sprint)}
                aria-label={`Chỉnh sửa ${sprint.name}`}
                className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-semibold text-slate-700 transition hover:bg-slate-50 disabled:opacity-50"
              >
                <EditPencilIcon className="size-3.5" />
                <span>Sửa</span>
              </button>
            )}
            {!readOnly && sprint.status === 'PLANNED' && (
              <button
                type="button"
                disabled={busy}
                onClick={() => void handleStartSprint(sprint)}
                className="inline-flex min-h-8 items-center gap-1 rounded-lg bg-indigo-600 px-3 py-1 text-xs font-semibold text-white shadow-xs transition hover:bg-indigo-700 disabled:opacity-50"
              >
                <span>Bắt đầu sprint</span>
              </button>
            )}
            {!readOnly && sprint.status === 'ACTIVE' && (
              <button
                type="button"
                disabled={busy}
                onClick={() => openCompleteModal(sprint)}
                className="inline-flex min-h-8 items-center gap-1 rounded-lg bg-indigo-600 px-3 py-1 text-xs font-semibold text-white shadow-xs transition hover:bg-indigo-700 disabled:opacity-50"
              >
                <CheckCircleIcon className="size-3.5" />
                <span>Hoàn thành sprint</span>
              </button>
            )}
          </div>
        </div>

        {/* Sprint progress bar */}
        <div className="mt-3 flex items-center gap-3">
          <div className="h-1.5 flex-1 overflow-hidden rounded-full bg-slate-100">
            <div
              className="h-full rounded-full bg-indigo-500 motion-safe:transition-all"
              style={{ width: `${pct}%` }}
            />
          </div>
          <span className="tabular-nums text-[11px] font-bold text-slate-600">{pct}%</span>
        </div>

        {/* Sprint tasks */}
        {sprint.tasks.length === 0 ? (
          <div className="mt-3 rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-4 py-4 text-center text-xs text-slate-500">
            {sprint.status === 'COMPLETED'
              ? 'Không có công việc nào được hoàn thành trong sprint này.'
              : 'Chưa có công việc nào trong sprint này. Chọn công việc từ Backlog bên dưới để thêm vào sprint.'}
          </div>
        ) : (
          <ul className="mt-3 divide-y divide-slate-100 rounded-xl border border-slate-200/80 bg-slate-50/40">
            {sprint.tasks.map((task) => {
              const assigneeIds = resolveTaskAssigneeIds(task);
              return (
                <li
                  key={task.id}
                  className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-xs hover:bg-white/80"
                >
                  <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
                    {task.taskKey && (
                      <span className="font-mono-code text-[11px] font-bold text-slate-500">{task.taskKey}</span>
                    )}
                    <IssueTypeBadge issueType={task.issueType} />
                    <Link
                      to={`/boards/${boardId}?task=${task.id}`}
                      className="min-w-0 font-semibold break-words text-slate-950 hover:text-indigo-700 hover:underline"
                    >
                      {task.title}
                    </Link>
                    {task.blocked && <BlockedBadge blockedByCount={task.blockedByCount} />}
                  </div>

                  <div className="flex flex-wrap items-center gap-1.5">
                    <StatusCategoryBadge category={task.statusCategory} />
                    <PriorityBadge priority={task.priority} />
                    <StoryPointsBadge storyPoints={task.storyPoints} />
                    <AssigneeAvatarStack
                      assigneeIds={assigneeIds}
                      membersById={membersById}
                      compact
                      hideEmpty
                    />
                    {!readOnly && sprint.status !== 'COMPLETED' && (
                      <button
                        type="button"
                        disabled={busy}
                        onClick={() => void handleRemoveFromSprint(sprint.id, task.id)}
                        className="rounded-lg border border-slate-100 bg-white px-2 py-1 text-[11px] font-semibold text-slate-600 transition hover:border-rose-200 hover:bg-rose-50 dark:hover:bg-rose-950/50 hover:text-rose-700 dark:hover:text-rose-200 disabled:opacity-50"
                      >
                        Đưa về Backlog
                      </button>
                    )}
                  </div>
                </li>
              );
            })}
          </ul>
        )}

        {sprint.status === 'ACTIVE' && unfinishedCount > 0 && (
          <p className="mt-2 text-[11px] text-slate-500">
            Còn {unfinishedCount} công việc chưa hoàn thành trong sprint hiện tại.
          </p>
        )}
      </article>
    );
  };

  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl px-4 pb-8 text-slate-950 sm:px-6">
      <header className="mb-5 border-b border-slate-100 pt-5 pb-4">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div className="min-w-0">
            <div className="flex flex-wrap items-end gap-2">
              <h1 className="min-w-0 font-display text-2xl font-extrabold tracking-tight break-words text-slate-950 sm:text-3xl">
                {board && (
                  <>
                    <span className="mb-1 block text-sm font-semibold tracking-normal text-slate-600">{board.name}</span>
                    <span className="sr-only">{' · '}</span>
                  </>
                )}
                Backlog & Sprint
              </h1>
              {readOnly && (
                <Badge tone="warning">
                  <ArchiveIcon className="size-3" />
                  <span>Đã lưu trữ · Chỉ xem</span>
                </Badge>
              )}
            </div>
          </div>
          <button
            type="button"
            onClick={() => void loadData(false)}
            disabled={loading || busy}
            aria-label="Làm mới dữ liệu"
            className="inline-flex min-h-9 items-center gap-1.5 rounded-lg border border-slate-100 bg-white px-3 text-xs font-semibold text-slate-600 hover:bg-slate-50 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:opacity-50"
          >
            <RefreshIcon className="size-3.5" />
            <span>Làm mới</span>
          </button>
        </div>
      </header>

      <div className="min-w-0 space-y-5">
        {actionError && (
          <div
            role="alert"
            className="flex items-start justify-between gap-3 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-4 py-3 text-xs font-medium text-rose-800 dark:text-rose-200"
          >
            <div className="flex items-start gap-2">
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
              <span>{actionError}</span>
            </div>
            <button
              type="button"
              onClick={() => setActionError(null)}
              aria-label="Đóng thông báo lỗi"
              className="rounded-lg p-1 text-rose-600 dark:text-rose-200 hover:bg-rose-100 dark:hover:bg-rose-900"
            >
              <XIcon className="size-3.5" />
            </button>
          </div>
        )}

        {actionNotice && (
          <div
            role="status"
            className="flex items-center justify-between gap-3 rounded-xl border border-emerald-200 bg-emerald-50 dark:bg-emerald-950/50 px-4 py-2.5 text-xs font-medium text-emerald-800 dark:text-emerald-200"
          >
            <span>{actionNotice}</span>
            <button
              type="button"
              onClick={() => setActionNotice(null)}
              aria-label="Đóng thông báo"
              className="rounded-lg p-1 text-emerald-700 hover:bg-emerald-100"
            >
              <XIcon className="size-3.5" />
            </button>
          </div>
        )}

        {loading && !backlog ? (
          <div className="flex items-center justify-center gap-2 rounded-2xl border border-slate-200 bg-white py-16 text-sm text-slate-600" role="status">
            <LoadingSpinner className="size-4 text-indigo-600" />
            <span>Đang tải Backlog và Sprint…</span>
          </div>
        ) : error ? (
          <EmptyStatePanel
            icon={<AlertCircleIcon className="size-6" />}
            title="Không tải được Backlog & Sprint"
            description={error}
            actions={(
              <button
                type="button"
                onClick={() => void loadData(false)}
                className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white"
              >
                <RefreshIcon className="size-4" />
                <span>Thử lại</span>
              </button>
            )}
          />
        ) : (
          <>
            {/* Sprints Section */}
            <section className="space-y-3" aria-label="Danh sách Sprint">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h2 className="font-display text-lg font-extrabold tracking-tight text-slate-950">
                  Quản lý Sprint
                </h2>
                {!readOnly && (
                  <button
                    type="button"
                    disabled={busy}
                    onClick={openCreateSprint}
                    className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-xs transition hover:bg-indigo-700 disabled:opacity-50"
                  >
                    <PlusIcon className="size-3.5" />
                    <span>Tạo sprint mới</span>
                  </button>
                )}
              </div>

              {activeSprint && renderSprintCard(activeSprint)}
              {plannedSprints.map((sprint) => renderSprintCard(sprint))}

              {!activeSprint && plannedSprints.length === 0 && (
                <div className="rounded-2xl border border-dashed border-slate-300 bg-white/80 px-6 py-8 text-center">
                  <p className="text-sm font-semibold text-slate-700">Chưa có sprint nào đang chạy hoặc trong kế hoạch.</p>
                  <p className="mt-1 text-xs text-slate-500">
                    Tạo sprint mới để phân bổ công việc từ Product Backlog.
                  </p>
                </div>
              )}

              {completedSprints.length > 0 && (
                <div className="pt-1">
                  <button
                    type="button"
                    onClick={() => setShowCompleted((v) => !v)}
                    aria-expanded={showCompleted}
                    className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-600 hover:text-slate-900"
                  >
                    {showCompleted ? <ChevronUpIcon className="size-3.5" /> : <ChevronDownIcon className="size-3.5" />}
                    <span>Sprint đã hoàn thành ({completedSprints.length})</span>
                  </button>
                  {showCompleted && (
                    <div className="mt-2.5 space-y-3">
                      {completedSprints.map((sprint) => renderSprintCard(sprint))}
                    </div>
                  )}
                </div>
              )}
            </section>

            {/* Product Backlog Section */}
            <section
              className="rounded-xl border border-slate-100 bg-white p-4 sm:p-5"
              aria-label="Product Backlog"
            >
              <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
                <div>
                  <h2 className="font-display text-lg font-extrabold tracking-tight text-slate-950">
                    Product Backlog
                  </h2>
                  {!readOnly && (
                    <p className="text-xs text-slate-500">
                      Kéo thả hoặc dùng nút lên và xuống để sắp xếp thứ tự ưu tiên.
                    </p>
                  )}
                </div>
                <span className="tabular-nums rounded-xl bg-slate-100 px-3 py-1 text-xs font-bold text-slate-700">
                  {backlog?.totalCount ?? 0} công việc · {backlog?.totalStoryPoints ?? 0} story points
                </span>
              </div>

              {!backlog || backlog.items.length === 0 ? (
                <div className="rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-6 py-8 text-center text-xs text-slate-500">
                  Product Backlog đang trống. Mọi công việc đang mở đã được phân vào sprint hoặc bạn có thể tạo công việc mới từ Bảng Kanban.
                </div>
              ) : (
                <ul className="divide-y divide-slate-100 rounded-xl border border-slate-200/80" data-testid="backlog-list">
                  {backlog.items.map((task: BacklogTaskItem, index: number) => {
                    const assigneeIds = resolveTaskAssigneeIds(task);
                    const isOver = dragOverTaskId === task.id && dragTaskId !== task.id;
                    return (
                      <li
                        key={task.id}
                        data-testid={`backlog-item-${task.id}`}
                        draggable={!readOnly && !busy}
                        onDragStart={(e) => handleDragStart(e, task.id)}
                        onDragOver={(e) => handleDragOver(e, task.id)}
                        onDrop={(e) => handleDrop(e, task.id)}
                        onDragEnd={handleDragEnd}
                        className={clsx(
                          'flex flex-col gap-2.5 px-3 py-2.5 text-xs transition xl:flex-row xl:items-center xl:justify-between',
                          dragTaskId === task.id && 'opacity-50',
                          isOver ? 'border-t-2 border-t-indigo-500 bg-indigo-50/40' : 'hover:bg-slate-50/80',
                        )}
                      >
                        <div className="flex min-w-0 flex-1 flex-wrap items-center gap-2">
                          <span
                            className="cursor-grab text-slate-600 active:cursor-grabbing"
                            aria-hidden="true"
                            title="Kéo để sắp xếp lại"
                          >
                            <GripVerticalIcon className="size-4" />
                          </span>
                          <span className="tabular-nums w-6 text-center text-[11px] font-bold text-slate-600">
                            #{index + 1}
                          </span>
                          {task.taskKey && (
                            <span className="font-mono-code shrink-0 text-[11px] font-bold text-slate-500">
                              {task.taskKey}
                            </span>
                          )}
                          <IssueTypeBadge issueType={task.issueType} />
                          <Link
                            to={`/boards/${boardId}?task=${task.id}`}
                            className="min-w-0 font-semibold break-words text-slate-950 hover:text-indigo-700 hover:underline"
                          >
                            {task.title}
                          </Link>
                          {task.blocked && <BlockedBadge blockedByCount={task.blockedByCount} />}
                        </div>

                        <div className="flex flex-wrap items-center gap-1.5">
                          <StatusCategoryBadge category={task.statusCategory} />
                          <PriorityBadge priority={task.priority} />
                          <StoryPointsBadge storyPoints={task.storyPoints} />
                          <AssigneeAvatarStack
                            assigneeIds={assigneeIds}
                            membersById={membersById}
                            compact
                            hideEmpty
                          />

                          {!readOnly && (
                            <div className="inline-flex items-center gap-1">
                              <button
                                type="button"
                                disabled={busy || index === 0}
                                onClick={() => void reorderBacklogByIndex(index, index - 1)}
                                aria-label={`Di chuyển lên: ${task.title}`}
                                title="Di chuyển lên"
                                className="grid size-8 place-items-center rounded-lg border border-slate-100 bg-white text-slate-600 transition hover:bg-slate-50 disabled:opacity-40"
                              >
                                <ChevronUpIcon className="size-3.5" />
                              </button>
                              <button
                                type="button"
                                disabled={busy || index === backlog.items.length - 1}
                                onClick={() => void reorderBacklogByIndex(index, index + 1)}
                                aria-label={`Di chuyển xuống: ${task.title}`}
                                title="Di chuyển xuống"
                                className="grid size-8 place-items-center rounded-lg border border-slate-100 bg-white text-slate-600 transition hover:bg-slate-50 disabled:opacity-40"
                              >
                                <ChevronDownIcon className="size-3.5" />
                              </button>
                            </div>
                          )}

                          {!readOnly && assignableSprints.length > 0 && (
                            <select
                              aria-label={`Chuyển ${task.title} vào sprint`}
                              disabled={busy}
                              value=""
                              onChange={(event) => {
                                const selected = event.target.value;
                                if (selected) {
                                  void handleAssignToSprint(task.id, selected);
                                }
                              }}
                              className="max-w-full min-h-8 rounded-lg border border-slate-100 bg-white px-2 text-[11px] font-semibold text-slate-600 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                            >
                              <option value="">+ Đưa vào sprint…</option>
                              {assignableSprints.map((s) => (
                                <option key={s.id} value={s.id}>
                                  {s.name}{s.status === 'ACTIVE' ? ' (Đang chạy)' : ''}
                                </option>
                              ))}
                            </select>
                          )}
                        </div>
                      </li>
                    );
                  })}
                </ul>
              )}
            </section>
          </>
        )}
      </div>

      {/* Create / Edit Sprint Modal */}
      {sprintFormMode && (
        <div
          className="fixed inset-0 z-50 grid place-items-center bg-slate-900/45 p-4 backdrop-blur-xs"
          role="dialog"
          aria-modal="true"
          aria-labelledby="sprint-form-modal-title"
        >
          <form
            noValidate
            onSubmit={(e) => void handleSprintFormSubmit(e)}
            className="w-full max-w-md rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl"
          >
            <div className="flex items-center justify-between gap-2">
              <h2 id="sprint-form-modal-title" className="text-base font-extrabold text-slate-950">
                {sprintFormMode.kind === 'create' ? 'Tạo sprint mới' : 'Chỉnh sửa sprint'}
              </h2>
              <button
                type="button"
                onClick={closeSprintFormModal}
                aria-label="Đóng"
                className="rounded-lg p-1 text-slate-500 hover:bg-slate-100"
              >
                <XIcon className="size-4" />
              </button>
            </div>

            <div className="mt-4 space-y-3">
              <label className="block text-xs font-semibold text-slate-700">
                Tên sprint
                <input
                  type="text"
                  required
                  maxLength={120}
                  value={formName}
                  onChange={(e) => setFormName(e.target.value)}
                  placeholder="Ví dụ: Sprint 12 — Release"
                  className="mt-1 min-h-10 w-full rounded-xl border border-slate-200 px-3 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
              </label>

              <label className="block text-xs font-semibold text-slate-700">
                Mục tiêu sprint (tùy chọn)
                <textarea
                  rows={3}
                  maxLength={1000}
                  value={formGoal}
                  onChange={(e) => setFormGoal(e.target.value)}
                  placeholder="Mô tả mục tiêu cần bàn giao trong sprint…"
                  className="mt-1 w-full rounded-xl border border-slate-200 px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
              </label>

              <div className="grid grid-cols-2 gap-3">
                <label className="block text-xs font-semibold text-slate-700">
                  Ngày bắt đầu
                  <input
                    type="date"
                    value={formStartDate}
                    onChange={(e) => setFormStartDate(e.target.value)}
                    className="mt-1 min-h-10 w-full rounded-xl border border-slate-200 px-2.5 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                  />
                </label>
                <label className="block text-xs font-semibold text-slate-700">
                  Ngày kết thúc
                  <input
                    type="date"
                    value={formEndDate}
                    onChange={(e) => setFormEndDate(e.target.value)}
                    className="mt-1 min-h-10 w-full rounded-xl border border-slate-200 px-2.5 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                  />
                </label>
              </div>
            </div>

            {modalError && (
              <div
                role="alert"
                data-testid="modal-error"
                className="mt-4 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-3 py-2.5 text-xs font-medium text-rose-800 dark:text-rose-200"
              >
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
                <span>{modalError}</span>
              </div>
            )}

            <div className="mt-5 flex items-center justify-end gap-2">
              <button
                type="button"
                onClick={closeSprintFormModal}
                className="min-h-9 rounded-xl border border-slate-200 bg-white px-4 text-xs font-semibold text-slate-700 hover:bg-slate-50"
              >
                Hủy
              </button>
              <button
                type="submit"
                disabled={busy}
                className="min-h-9 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
              >
                {sprintFormMode.kind === 'create' ? 'Tạo sprint' : 'Lưu thay đổi'}
              </button>
            </div>
          </form>
        </div>
      )}

      {/* Complete Sprint Modal */}
      {completingSprint && (
        <div
          className="fixed inset-0 z-50 grid place-items-center bg-slate-900/45 p-4 backdrop-blur-xs"
          role="dialog"
          aria-modal="true"
          aria-labelledby="complete-sprint-modal-title"
        >
          <form
            onSubmit={(e) => void handleCompleteSprintSubmit(e)}
            className="w-full max-w-md rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl"
          >
            <div className="flex items-center justify-between gap-2">
              <h2 id="complete-sprint-modal-title" className="text-base font-extrabold text-slate-950">
                Hoàn thành {completingSprint.name}
              </h2>
              <button
                type="button"
                onClick={closeCompleteModal}
                aria-label="Đóng"
                className="rounded-lg p-1 text-slate-500 hover:bg-slate-100"
              >
                <XIcon className="size-4" />
              </button>
            </div>

            <div className="mt-3 rounded-xl border border-slate-200 bg-slate-50 p-3 text-xs text-slate-700">
              <p>
                <strong className="text-emerald-700">{completingSprint.doneTaskCount}</strong> công việc đã hoàn thành
                ({completingSprint.doneStoryPoints} pts) sẽ được giữ lại trong lịch sử sprint.
              </p>
              <p className="mt-1">
                <strong className="text-amber-700">
                  {completingSprint.totalTaskCount - completingSprint.doneTaskCount}
                </strong> công việc chưa hoàn thành ({completingSprint.totalStoryPoints - completingSprint.doneStoryPoints} pts) cần chọn nơi chuyển:
              </p>
            </div>

            <fieldset className="mt-4 space-y-2.5">
              <legend className="text-xs font-bold text-slate-800">
                Xử lý công việc chưa hoàn thành
              </legend>

              <label className="flex cursor-pointer items-start gap-2.5 rounded-xl border border-slate-200 p-3 text-xs hover:bg-slate-50">
                <input
                  type="radio"
                  name="unfinishedAction"
                  value="MOVE_TO_BACKLOG"
                  checked={unfinishedAction === 'MOVE_TO_BACKLOG'}
                  onChange={() => setUnfinishedAction('MOVE_TO_BACKLOG')}
                  className="mt-0.5"
                />
                <span>
                  <strong className="block text-slate-900">Chuyển về Product Backlog</strong>
                  <span className="text-slate-500">Đưa toàn bộ công việc chưa xong về cuối danh sách backlog.</span>
                </span>
              </label>

              <label
                className={clsx(
                  'flex items-start gap-2.5 rounded-xl border border-slate-200 p-3 text-xs',
                  plannedSprints.length === 0 ? 'cursor-not-allowed opacity-55' : 'cursor-pointer hover:bg-slate-50',
                )}
              >
                <input
                  type="radio"
                  name="unfinishedAction"
                  value="MOVE_TO_NEXT_SPRINT"
                  disabled={plannedSprints.length === 0}
                  checked={unfinishedAction === 'MOVE_TO_NEXT_SPRINT'}
                  onChange={() => {
                    setUnfinishedAction('MOVE_TO_NEXT_SPRINT');
                    if (!targetSprintId && plannedSprints[0]) {
                      setTargetSprintId(plannedSprints[0].id);
                    }
                  }}
                  className="mt-0.5"
                />
                <span className="flex-1">
                  <strong className="block text-slate-900">Chuyển sang Sprint kế tiếp</strong>
                  <span className="text-slate-500">
                    {plannedSprints.length === 0
                      ? 'Cần tạo ít nhất một sprint Kế hoạch trước khi dùng tùy chọn này.'
                      : 'Chuyển tự động sang một sprint Kế hoạch trên cùng board.'}
                  </span>
                </span>
              </label>

              {unfinishedAction === 'MOVE_TO_NEXT_SPRINT' && plannedSprints.length > 0 && (
                <label className="block text-xs font-semibold text-slate-700">
                  Chọn sprint kế hoạch đích
                  <select
                    aria-label="Chọn sprint kế hoạch đích"
                    value={targetSprintId}
                    onChange={(e) => setTargetSprintId(e.target.value)}
                    className="mt-1 min-h-10 w-full rounded-xl border border-slate-200 bg-white px-3 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                  >
                    {plannedSprints.map((s) => (
                      <option key={s.id} value={s.id}>
                        {s.name}
                      </option>
                    ))}
                  </select>
                </label>
              )}
            </fieldset>

            {modalError && (
              <div
                role="alert"
                data-testid="modal-error"
                className="mt-4 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 dark:bg-rose-950/50 px-3 py-2.5 text-xs font-medium text-rose-800 dark:text-rose-200"
              >
                <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600 dark:text-rose-200" />
                <span>{modalError}</span>
              </div>
            )}

            <div className="mt-5 flex items-center justify-end gap-2">
              <button
                type="button"
                onClick={closeCompleteModal}
                className="min-h-9 rounded-xl border border-slate-200 bg-white px-4 text-xs font-semibold text-slate-700 hover:bg-slate-50"
              >
                Hủy
              </button>
              <button
                type="submit"
                disabled={busy}
                className="min-h-9 rounded-xl bg-indigo-600 px-4 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-50"
              >
                Xác nhận hoàn thành
              </button>
            </div>
          </form>
        </div>
      )}
    </main>
  );
}
