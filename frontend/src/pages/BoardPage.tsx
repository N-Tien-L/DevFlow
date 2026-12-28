import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { DragDropProvider } from '@dnd-kit/react';
import type { DragDropManager, DragEndEvent, DragOverEvent, DragStartEvent } from '@dnd-kit/react';
import { isSortable } from '@dnd-kit/react/sortable';
import clsx from 'clsx';
import { deletedBoardFor, forgetDeletedBoard, isBoardUnavailableFor, rememberDeletedBoard, rememberUnavailableBoard, showDeletedBoardOn } from '../board/deletedBoardNotice';
import { dropTargetAt, isOverBoard } from '../board/dropPoint';
import { applyColumnOrder, cloneColumns, locateTask, moveTaskBefore, reorderColumnById } from '../board/mutations';
import {
  createBoardFilterPreset,
  createColumn,
  deleteBoardFilterPreset,
  executeBoardBulkAction,
  getBoard,
  getTaskDetail,
  listBoardFilterPresets,
  listBoardLabels,
  listBoards,
  listWorkspaceMembers,
  listWorkspaces,
  moveTask,
  reorderColumn,
  setTaskArchived,
} from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { writeWorkspacePreference } from '../board/workspacePreference';
import { pickEntryBoard } from '../board/workspaceDefaultBoard';
import { useBoardGitSummaries } from '../hooks/useBoardGitSummaries';
import { useBoardShortcuts } from '../hooks/useBoardShortcuts';
import { useBoardSync, type BoardConnectionStatus } from '../hooks/useBoardSync';
import { useStableT } from '../utils/useStableT';
import { ArchivedCardsDrawer } from '../components/board/ArchivedCardsDrawer';
import { BoardCalendarView } from '../components/board/BoardCalendarView';
import { BoardColumnView } from '../components/board/BoardColumnView';
import { BoardCustomFieldsModal } from '../components/board/BoardCustomFieldsModal';
import { BoardExportMenu } from '../components/board/BoardExportMenu';
import { BoardInsightsPanel } from '../components/board/BoardInsightsPanel';
import { BoardPresenceBar } from '../components/board/BoardPresenceBar';
import { BoardProgress } from '../components/layout/BoardProgress';
import { NotificationMuteMenu } from '../components/notification/NotificationMuteMenu';
import { BoardLabelsModal } from '../components/board/BoardLabelsModal';
import { BoardListView } from '../components/board/BoardListView';
import { BoardSettingsModal } from '../components/board/BoardSettingsModal';
import { BoardTimelineView } from '../components/board/BoardTimelineView';
import { BoardViewSwitcher } from '../components/board/BoardViewSwitcher';
import { BulkActionToolbar, MAX_BULK_SELECTION, type BulkActionSubmission } from '../components/board/BulkActionToolbar';
import { ColumnModal } from '../components/board/ColumnModal';
import { AiBoardDraftModal } from '../components/board/AiBoardDraftModal';
import { CreateBoardModal } from '../components/board/CreateBoardModal';
import { CreateTaskModal } from '../components/board/CreateTaskModal';
import { FilterPresetsBar } from '../components/board/FilterPresetsBar';
import { KeyboardShortcutsHelpModal } from '../components/board/KeyboardShortcutsHelpModal';
import { UndoToast, type UndoToastItem } from '../components/board/UndoToast';
import { BoardTopBar } from '../components/layout/BoardTopBar';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  ArchiveIcon,
  BarChartIcon,
  FilterIcon,
  GitBranchIcon,
  TagIcon,
  InfoIcon,
  KanbanIcon,
  LayoutGridIcon,
  ListIcon,
  PlusIcon,
  RefreshIcon,
  SearchIcon,
  SettingsIcon,
  SparklesIcon,
  UserIcon,
  XIcon,
} from '../components/common/Icons';
import {
  Badge,
  EmptyStatePanel,
  LoadingSpinner,
  PRIORITY_LABEL,
  RoleBadge,
} from '../components/common/UiPrimitives';
import {
  emptyBoardSyncScopes,
  fetchBoardSnapshot,
  fetchEveryTaskPage,
  hasBoardSyncWork,
  mapWithConcurrency,
  MAX_PAGES_PER_COLUMN,
  mergeBoardSyncScopes,
  scopesFromBoardMutation,
  type BoardSyncScopes,
} from '../board/boardSyncCoordinator';
import { bulkActionErrorMessage, bulkItemFailureLabel, undoErrorMessage } from '../board/boardBulkErrors';
import { DEFAULT_KANBAN_COLUMNS, boardCrudErrorMessage } from '../board/boardValidation';
import {
  activeFilterCount as countActiveFilters,
  criteriaToFilterState,
  filterBoardTasks,
  type DueFilter,
} from '../board/boardFilters';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import { retryAfterSeconds } from '../api/problemDetail';
import { retryDelayMs } from '../api/retryDelay';
import { invalidateTaskPullRequests, removeBoardPullRequests, removePullRequestsForBoardAccessLoss, removeTaskPullRequests, retainWorkspacePullRequests } from '../stores/taskPullRequestCache';
const TaskDetailModal = lazy(() => import('../components/board/TaskDetailModal').then((module) => ({ default: module.TaskDetailModal })));
import {
  ApiError,
  type BoardColumn,
  type BoardFilterCriteria,
  type BoardFilterPreset,
  type BoardLabel,
  type BoardPageResponse,
  type BoardPresenceResponse,
  type BoardResponse,
  type BoardState,
  type BoardSummary,
  type BoardViewMode,
  type ColumnResponse,
  type FilterPresetScope,
  type TaskDetail,
  type TaskIssueType,
  type TaskListItem,
  type TaskPriority,
  type WorkspaceMember,
  type WorkspaceSummary,
} from '../types/board';
import { type Translate } from '../utils/translate';

const boardToolClass = 'inline-flex min-h-10 items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-semibold text-slate-700 hover:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50';
const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];
const ISSUE_TYPE_FILTER_LABEL: Record<TaskIssueType, string> = {
  TASK: 'Task',
  BUG: 'Bug',
  FEATURE: 'Feature',
  CHORE: 'Chore',
};

type UndoEntry = UndoToastItem & (
  | {
    kind: 'SINGLE_MOVE';
    boardId: string;
    taskId: string;
    fromColumnId: string;
    fromPosition: number;
    toColumnId: string;
  }
  | {
    kind: 'SINGLE_ARCHIVE';
    boardId: string;
    taskId: string;
    columnId: string;
    version: number;
  }
  | {
    kind: 'BULK_MOVE';
    boardId: string;
    destinationColumnId: string;
    entries: Array<{ taskId: string; fromColumnId: string; fromPosition: number }>;
  }
  | {
    kind: 'BULK_ARCHIVE';
    boardId: string;
    taskIds: string[];
    affectedColumnIds: string[];
  }
);

function sortFilterPresets(presets: readonly BoardFilterPreset[]): BoardFilterPreset[] {
  return [...presets].sort((left, right) => {
    if (left.scope !== right.scope) return left.scope === 'BOARD' ? -1 : 1;
    const byName = left.name.localeCompare(right.name, 'vi', { sensitivity: 'base' });
    return byName !== 0 ? byName : left.id.localeCompare(right.id);
  });
}

interface DragData extends Record<string, unknown> {
  kind: 'task' | 'column';
  taskId?: string;
  columnId: string;
}

function toBoardState(board: BoardResponse): BoardState {
  const columns: BoardColumn[] = [...board.columns]
    .sort((left, right) => left.position - right.position)
    .map((column) => ({ ...column, tasks: [], totalElements: 0, totalPages: 1, loadedPages: 0, complete: false, loading: true, error: null }));
  return { ...board, columns };
}

function errorMessage(reason: unknown, t: Translate) {
  if (reason instanceof ApiError) {
    const code = reason.problem?.code;
    if (code === 'BOARD_ARCHIVED') return t('boardPage.theBoardIsArchivedSo');
    if (code === 'INVALID_POSITION') return t('boardPage.theNewPositionIsNo');
    if (code === 'TASK_LIMIT_REACHED') return t('boardPage.theColumnHasReachedIts');
    if (code === 'BOT_CHALLENGE_REQUIRED' || code === 'BOT_CHALLENGE_REJECTED') return t('boardPage.couldNotVerifyTheAction');
    if (code === 'BOT_PROTECTION_UNAVAILABLE') return t('boardPage.theProtectionServiceIsTemporarily');
    if (code === 'RATE_LIMIT_EXCEEDED') return t('boardBulkErrors.youAreDoingThatToo', { value: reason.problem?.retryAfterSeconds ?? 5 });
    if (reason.status === 401) return t('boardPage.yourSessionHasExpiredSign');
    if (reason.status === 403) return t('boardPage.youDoNotHavePermission');
    if (reason.status === 404) return t('boardPage.theBoardOrTaskNo');
    return boardCrudErrorMessage(reason, t('boardPage.somethingWentWrongPleaseTry'), t);
  }
  return t('boardPage.somethingWentWrongPleaseTry');
}

export default function BoardPage({ initialView = 'kanban' }: { initialView?: BoardViewMode }) {
  const { boardId } = useParams();
  const navigate = useNavigate();
  // Chosen on /workspaces; ignored unless it is one of the caller's workspaces.
  const [searchParams, setSearchParams] = useSearchParams();
  const requestedWorkspaceId = searchParams.get('workspace');
  const taskParam = searchParams.get('task');
  const { user, ready: authReady, request, signOut, getValidAccessToken, sessionGeneration } = useAuth();
  const userId = user?.id;
  const t = useStableT();

  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [loadingWorkspaces, setLoadingWorkspaces] = useState(true);
  const [workspaceId, setWorkspaceId] = useState('');
  const [workspaceMembers, setWorkspaceMembers] = useState<WorkspaceMember[]>([]);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [boardPages, setBoardPages] = useState(1);
  const boardsRef = useRef(boards);
  const [board, setBoard] = useState<BoardState | null>(null);
  const boardRef = useRef<BoardState | null>(null);
  const [previewColumns, setPreviewColumns] = useState<BoardColumn[] | null>(null);
  const kanbanRef = useRef<HTMLDivElement>(null);
  const releaseWatchRef = useRef<AbortController | null>(null);
  useEffect(() => () => releaseWatchRef.current?.abort(), []);
  const previewRef = useRef<BoardColumn[] | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [filterText, setFilterText] = useState('');
  const [assigneeFilter, setAssigneeFilter] = useState('');
  const [priorityFilter, setPriorityFilter] = useState('');
  const [labelFilterIds, setLabelFilterIds] = useState<string[]>([]);
  const [dueFilter, setDueFilter] = useState<DueFilter>('');
  const [issueTypeFilter, setIssueTypeFilter] = useState<'' | TaskIssueType>('');
  const [blockedOnlyFilter, setBlockedOnlyFilter] = useState(false);
  const [viewMode, setViewMode] = useState<BoardViewMode>(initialView);
  const [filterPresets, setFilterPresets] = useState<BoardFilterPreset[]>([]);
  const [loadingPresets, setLoadingPresets] = useState(false);
  const [presetsError, setPresetsError] = useState<string | null>(null);
  const [presetsRefreshVersion, setPresetsRefreshVersion] = useState(0);
  const [selectedTaskIds, setSelectedTaskIds] = useState<Set<string>>(() => new Set());
  const [bulkBusy, setBulkBusy] = useState(false);
  const [bulkFeedback, setBulkFeedback] = useState<{ tone: 'success' | 'warning' | 'error'; message: string } | null>(null);
  const [undoEntry, setUndoEntry] = useState<UndoEntry | null>(null);
  const [undoing, setUndoing] = useState(false);
  const [boardLabels, setBoardLabels] = useState<BoardLabel[]>([]);
  const [labelsLoadedBoardId, setLabelsLoadedBoardId] = useState<string | null>(null);
  const [labelsRefreshVersion, setLabelsRefreshVersion] = useState(0);
  const [labelsError, setLabelsError] = useState<string | null>(null);
  const [labelsOpen, setLabelsOpen] = useState(false);
  const [customFieldsOpen, setCustomFieldsOpen] = useState(false);
  const [shortcutsHelpOpen, setShortcutsHelpOpen] = useState(false);
  const [presenceSnapshot, setPresenceSnapshot] = useState<BoardPresenceResponse | null>(null);
  const [presenceReconnectVersion, setPresenceReconnectVersion] = useState(0);
  const boardToolsButtonRef = useRef<HTMLButtonElement>(null);
  const boardSearchInputRef = useRef<HTMLInputElement>(null);
  const [filterNow, setFilterNow] = useState(() => new Date());
  const [toolsOpen, setToolsOpen] = useState(false);
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [pending, setPending] = useState(false);
  const [syncBlocked, setSyncBlocked] = useState(false);
  const [notice, setNotice] = useState<string | null>(null);
  // Deep-link rejections are user-initiated and must survive background sync, which owns `notice`.
  const [linkWarning, setLinkWarning] = useState<{ boardId: string; message: string } | null>(null);
  // The app mounts a new page for each address, so the name is kept with the session across the redirects.
  // Empty when it is not known.
  const [deletedBoardName, setDeletedBoardName] = useState(() => deletedBoardFor(userId, boardId));
  const [boardUnavailable, setBoardUnavailable] = useState(() => isBoardUnavailableFor(userId, boardId));
  useEffect(() => {
    // Opening any other board ends the notice, so going back does not bring it up again.
    if (deletedBoardFor(userId, boardId) === null && !isBoardUnavailableFor(userId, boardId)) forgetDeletedBoard();
  }, [boardId, userId]);
  // The board this page has shown. A wrong link never sets it; a known deletion clears it.
  const openedBoardIdRef = useRef<string | null>(null);
  useEffect(() => {
    if (board) openedBoardIdRef.current = board.id;
  }, [board]);
  const deletePendingRef = useRef(false);
  const dismissBoardNotice = () => {
    setDeletedBoardName(null);
    setBoardUnavailable(false);
    forgetDeletedBoard();
  };
  const [activeDragName, setActiveDragName] = useState('');
  const [loadingBoards, setLoadingBoards] = useState(false);
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null);
  const [connectionStatus, setConnectionStatus] = useState<BoardConnectionStatus>('idle');
  const [taskDetailRefreshVersion, setTaskDetailRefreshVersion] = useState(0);
  const [archiveDrawerBoardId, setArchiveDrawerBoardId] = useState<string | null>(null);
  const [archiveRefreshVersion, setArchiveRefreshVersion] = useState(0);
  const [commentsRefreshVersion, setCommentsRefreshVersion] = useState(0);
  const [checklistRefreshVersion, setChecklistRefreshVersion] = useState(0);
  const [attachmentsRefreshVersion, setAttachmentsRefreshVersion] = useState(0);
  const [gitActivityRefreshVersion, setGitActivityRefreshVersion] = useState(0);
  const [linksRefreshVersion, setLinksRefreshVersion] = useState(0);
  const [gitFullRefreshVersion, setGitFullRefreshVersion] = useState(0);
  const [insightsOpen, setInsightsOpen] = useState(false);
  const [insightsRefreshVersion, setInsightsRefreshVersion] = useState(0);
  const [scheduleRefreshVersion, setScheduleRefreshVersion] = useState(0);
  const [selectedTaskDeleted, setSelectedTaskDeleted] = useState(false);
  const [createBoardOpen, setCreateBoardOpen] = useState(false);
  const [aiBoardDraftOpen, setAiBoardDraftOpen] = useState(false);
  const [boardSettingsOpen, setBoardSettingsOpen] = useState(false);
  const [columnModal, setColumnModal] = useState<{ mode: 'create' } | { mode: 'edit'; columnId: string } | null>(null);
  const [createTaskColumnId, setCreateTaskColumnId] = useState<string | null>(null);
  const [seedingDefaultColumns, setSeedingDefaultColumns] = useState(false);
  // Dismissible warning for partial/failed user mutations (isolated from realtime sync `notice`).
  const [actionWarning, setActionWarning] = useState<{ boardId: string | null; message: string } | null>(null);

  const gitSummaries = useBoardGitSummaries({
    request,
    workspaceId,
    boardId,
    sessionGeneration,
    enabled: authReady && Boolean(user),
  });
  const refreshAllGitSummaries = gitSummaries.refreshAll;
  const refreshSubsetGitSummaries = gitSummaries.refreshSubset;
  const refreshSubsetGitSummariesRef = useRef(refreshSubsetGitSummaries);
  refreshSubsetGitSummariesRef.current = refreshSubsetGitSummaries;

  const modalReturnFocusRef = useRef<HTMLElement | null>(null);
  const generationRef = useRef(0);
  const connectionStatusRef = useRef<BoardConnectionStatus>('idle');
  const syncBlockedRef = useRef(syncBlocked);
  const activeDragRef = useRef(false);
  const dragInvalidatedRef = useRef(false);
  const connectionResyncTimerRef = useRef<number | undefined>(undefined);
  const malformedResyncTimerRef = useRef<number | undefined>(undefined);
  const periodicSyncTimerRef = useRef<number | undefined>(undefined);
  const syncRetryTimerRef = useRef<number | undefined>(undefined);
  const syncDebounceTimerRef = useRef<number | undefined>(undefined);
  const retryAttemptRef = useRef(0);
  const lastSyncBatchStartedAtRef = useRef(0);
  const reconciliationRunningRef = useRef(false);
  const reconciliationWorkerTokenRef = useRef(0);
  const eventRevisionRef = useRef(0);
  const seenEventIdsRef = useRef(new Map<string, number>());
  const queuedSyncRef = useRef<BoardSyncScopes>(emptyBoardSyncScopes());
  const debounceStartedAtRef = useRef(0);
  const reconciliationControllerRef = useRef<AbortController | null>(null);
  const initialLoadControllerRef = useRef<AbortController | null>(null);
  const bulkControllerRef = useRef<AbortController | null>(null);
  const undoControllerRef = useRef<AbortController | null>(null);
  const selectedTaskIdRef = useRef(selectedTaskId);
  const lastLinksStompRef = useRef<{ at: number; columns: Set<string> } | null>(null);
  const columnLoadSequenceRef = useRef(new Map<string, number>());
  const workspaceIdRef = useRef(workspaceId);
  const boardIdRef = useRef(boardId);

  const displayColumns = useMemo(() => previewColumns ?? board?.columns ?? [], [board?.columns, previewColumns]);
  const filterState = useMemo(() => ({
    text: filterText,
    assigneeId: assigneeFilter,
    priority: priorityFilter as TaskPriority | '',
    labelIds: labelFilterIds,
    due: dueFilter,
    issueType: issueTypeFilter,
    blockedOnly: blockedOnlyFilter,
  }), [assigneeFilter, blockedOnlyFilter, dueFilter, filterText, issueTypeFilter, labelFilterIds, priorityFilter]);
  const activeFilterCount = countActiveFilters(filterState);
  const filtersActive = activeFilterCount > 0;
  const allTasksComplete = Boolean(board?.columns.every((column) => column.complete));
  const activeWorkspace = useMemo(
    () => workspaces.find((ws) => ws.id === workspaceId) ?? null,
    [workspaceId, workspaces],
  );
  const canManageBoardPresets = activeWorkspace?.role === 'ADMIN' || activeWorkspace?.role === 'OWNER';
  const labelsLoaded = Boolean(boardId && labelsLoadedBoardId === boardId);
  const validLabelIdSet = useMemo(() => new Set(boardLabels.map((label) => label.id)), [boardLabels]);
  const membersById = useMemo(
    () => new Map(workspaceMembers.map((member) => [member.userId, member])),
    [workspaceMembers],
  );
  const allAssignees = useMemo(
    () => [...new Set((board?.columns ?? []).flatMap((column) => column.tasks.map((task) => task.assigneeId).filter((id): id is string => Boolean(id))))].sort(),
    [board],
  );
  const assigneeFilterOptions = useMemo(() => {
    if (assigneeFilter && assigneeFilter !== 'unassigned' && !allAssignees.includes(assigneeFilter)) {
      return [assigneeFilter, ...allAssignees];
    }
    return allAssignees;
  }, [allAssignees, assigneeFilter]);
  boardRef.current = board;
  boardsRef.current = boards;
  syncBlockedRef.current = syncBlocked;
  selectedTaskIdRef.current = selectedTaskId;
  workspaceIdRef.current = workspaceId;
  boardIdRef.current = boardId;

  const clearTaskParam = useCallback(() => {
    setSearchParams((current) => {
      if (!current.has('task')) return current;
      const next = new URLSearchParams(current);
      next.delete('task');
      return next;
    }, { replace: true });
  }, [setSearchParams]);

  const updateColumn = useCallback((columnId: string, update: (column: BoardColumn) => BoardColumn, generation = generationRef.current) => {
    if (generation !== generationRef.current) return;
    setBoard((current) => current ? { ...current, columns: current.columns.map((column) => column.id === columnId ? update(column) : column) } : current);
  }, []);

  const loadColumn = useCallback(async (columnId: string, generation: number, replace = true, signal?: AbortSignal): Promise<boolean> => {
    if (!replace && syncBlockedRef.current) return false;
    const sequence = (columnLoadSequenceRef.current.get(columnId) ?? 0) + 1;
    columnLoadSequenceRef.current.set(columnId, sequence);
    updateColumn(columnId, (column) => ({ ...column, loading: true, error: null }), generation);
    try {
      const pageStart = replace ? 0 : (boardRef.current?.columns.find((column) => column.id === columnId)?.loadedPages ?? 0);
      const result = await fetchEveryTaskPage(request, columnId, pageStart, signal);
      if (signal?.aborted || generation !== generationRef.current || columnLoadSequenceRef.current.get(columnId) !== sequence) return false;
      const existingIds = !replace
        ? new Set((boardRef.current?.columns.find((column) => column.id === columnId)?.tasks ?? []).map((task) => task.id))
        : null;
      updateColumn(columnId, (column) => ({
        ...column,
        tasks: replace ? result.tasks : [...new Map([...column.tasks, ...result.tasks].map((task) => [task.id, task])).values()].sort((left, right) => left.position - right.position),
        totalElements: result.page.totalElements,
        totalPages: result.page.totalPages,
        loadedPages: result.nextPage,
        complete: result.complete,
        loading: false,
        error: null,
      }), generation);
      if (!replace && existingIds) {
        const newlyPagedIds = result.tasks.map((task) => task.id).filter((id) => !existingIds.has(id));
        if (newlyPagedIds.length > 0) refreshSubsetGitSummariesRef.current(newlyPagedIds, { debounced: false });
      }
      if (!result.complete) setNotice(t('boardPage.columnLoadingStoppedAtThe', { maxPagesPerColumn: MAX_PAGES_PER_COLUMN }));
      else if (connectionStatusRef.current === 'connected' && boardRef.current?.columns.every((column) => column.id === columnId || column.complete)) setNotice(null);
      return result.complete;
    } catch (reason) {
      if (signal?.aborted || generation !== generationRef.current || columnLoadSequenceRef.current.get(columnId) !== sequence) return false;
      updateColumn(columnId, (column) => ({ ...column, loading: false, error: errorMessage(reason, t) }), generation);
      return false;
    }
  }, [request, updateColumn, t]);

  const loadBoard = useCallback(async (id: string) => {
    const knownWorkspaceId = boardRef.current?.id === id ? boardRef.current.workspaceId
      : boardsRef.current.find((item) => item.id === id)?.workspaceId;
    initialLoadControllerRef.current?.abort();
    reconciliationControllerRef.current?.abort();
    columnLoadSequenceRef.current.clear();
    const controller = new AbortController();
    initialLoadControllerRef.current = controller;
    const generation = ++generationRef.current;
    setLoading(true);
    setError(null);
    setNotice(null);
    // A mutation started on the previous board only clears pending for its own generation.
    setPending(false);
    setSyncBlocked(true);
    syncBlockedRef.current = true;
    setBoard(null);
    try {
      const response = await getBoard(request, id, controller.signal);
      if (controller.signal.aborted || generation !== generationRef.current) return;
      const initial = toBoardState(response);
      setBoard(initial);
      setWorkspaceId(response.workspaceId);
      const columnIds = initial.columns.map((column) => column.id);
      await mapWithConcurrency(columnIds, 4, async (columnId) => {
        await loadColumn(columnId, generation, true, controller.signal);
      });
    } catch (reason) {
      if (controller.signal.aborted || generation !== generationRef.current || id !== boardIdRef.current) return;
      if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
        removePullRequestsForBoardAccessLoss(id, knownWorkspaceId);
      }
      setError(errorMessage(reason, t));
    } finally {
      if (!controller.signal.aborted && generation === generationRef.current) setLoading(false);
      if (initialLoadControllerRef.current === controller) initialLoadControllerRef.current = null;
    }
  }, [loadColumn, request, t]);

  useEffect(() => {
    let active = true;
    setLoadingWorkspaces(true);
    void listWorkspaces(request).then((result) => {
      if (!active) return;
      retainWorkspacePullRequests(new Set(result.map((workspace) => workspace.id)));
      setWorkspaces(result);
      const preferred = result.find((workspace) => workspace.id === requestedWorkspaceId) ?? result[0];
      if (!boardId && preferred) setWorkspaceId(preferred.id);
    }).catch((reason: unknown) => {
      if (active) setError(errorMessage(reason, t));
    }).finally(() => {
      if (active) setLoadingWorkspaces(false);
    });
    return () => { active = false; };
  }, [boardId, request, requestedWorkspaceId, sessionGeneration, t]);

  useEffect(() => {
    if (!workspaceId) {
      setWorkspaceMembers([]);
      return;
    }
    let active = true;
    // Best-effort member lookup to render readable names & avatars on cards and filters.
    void listWorkspaceMembers(request, workspaceId, '', 0).then((result) => {
      if (active) setWorkspaceMembers(result.items);
    }).catch(() => {
      if (active) setWorkspaceMembers([]);
    });
    return () => { active = false; };
  }, [request, workspaceId]);

  useEffect(() => {
    if (workspaceId) writeWorkspacePreference(workspaceId);
  }, [workspaceId]);

  const deepLinkBoardReady = board?.id === boardId;
  const deepLinkBoardArchived = board?.archived ?? false;

  useEffect(() => {
    if (!boardId || !deepLinkBoardReady || !taskParam) return undefined;
    let active = true;
    const controller = new AbortController();
    setSelectedTaskDeleted(false);
    setLinkWarning(null);
    const warn = (message: string) => {
      if (!active) return;
      setLinkWarning({ boardId, message });
      clearTaskParam();
    };
    void getTaskDetail(request, taskParam, controller.signal).then((detail) => {
      if (!active) return;
      if (detail.boardId !== boardId) {
        warn(t('boardPage.theTaskIsNotOn'));
        return;
      }
      if (detail.archived) {
        warn(t('boardPage.theTaskIsArchivedSo'));
        return;
      }
      if (deepLinkBoardArchived) {
        warn(t('boardPage.theBoardIsArchivedSo2'));
        return;
      }
      setSelectedTaskId(detail.id);
    }).catch((reason: unknown) => {
      if (!active) return;
      warn(reason instanceof ApiError && (reason.status === 400 || reason.status === 404)
        ? t('boardPage.theTaskNoLongerExists')
        : errorMessage(reason, t));
    });
    return () => { active = false; controller.abort(); };
  }, [boardId, clearTaskParam, deepLinkBoardArchived, deepLinkBoardReady, request, taskParam, t]);

  useEffect(() => {
    if (boardId) {
      setSelectedTaskId(null);
      setSelectedTaskDeleted(false);
      setBoardSettingsOpen(false);
      setCustomFieldsOpen(false);
      setColumnModal(null);
      setCreateTaskColumnId(null);
      setActionWarning((current) => (current && current.boardId === boardId ? current : null));
      void loadBoard(boardId);
      return () => {
        reconciliationWorkerTokenRef.current += 1;
        reconciliationRunningRef.current = false;
        queuedSyncRef.current = emptyBoardSyncScopes();
        generationRef.current += 1;
        initialLoadControllerRef.current?.abort();
        reconciliationControllerRef.current?.abort();
      };
    }
    setBoard(null);
    setLoading(false);
    return undefined;
  }, [boardId, loadBoard, sessionGeneration]);

  useEffect(() => {
    if (!workspaceId) return;
    let active = true;
    setLoadingBoards(true);
    void listBoards(request, workspaceId).then((response: BoardPageResponse) => {
      if (!active) return;
      setBoards(response.items);
      setBoardPages(response.totalPages);
      if (!boardId) {
        const entry = pickEntryBoard(response.items, activeWorkspace);
        if (entry) {
          showDeletedBoardOn(entry.id);
          navigate(`/boards/${entry.id}`, { replace: true });
        }
      }
    }).catch((reason: unknown) => {
      if (active) setError(errorMessage(reason, t));
    }).finally(() => { if (active) setLoadingBoards(false); });
    return () => { active = false; };
  }, [activeWorkspace, boardId, navigate, request, workspaceId, t]);

  const reconcileBoardSnapshot = useCallback(async (scopes: BoardSyncScopes): Promise<'current' | 'partial' | 'superseded'> => {
    const id = boardId;
    const generation = generationRef.current;
    const eventRevision = eventRevisionRef.current;
    if (!id) return 'partial';

    initialLoadControllerRef.current?.abort();
    const controller = new AbortController();
    reconciliationControllerRef.current = controller;
    try {
      const loadedPagesByColumn = new Map<string, number>();
      if (boardRef.current?.id === id) {
        // Complete columns must stay complete as they grow, and columns whose initial load this
        // reconciliation just aborted (loadedPages 0) need the full limit too. Only columns the user
        // deliberately paged keep their loaded page count.
        for (const column of boardRef.current.columns) {
          const fullLoad = column.complete || column.loadedPages === 0;
          loadedPagesByColumn.set(column.id, fullLoad ? MAX_PAGES_PER_COLUMN : column.loadedPages);
        }
      }
      const snapshotResult = await fetchBoardSnapshot(request, id, scopes, controller.signal, loadedPagesByColumn);
      const response = snapshotResult.board;
      if (controller.signal.aborted || generation !== generationRef.current || id !== boardIdRef.current) return 'superseded';

      const columns = [...response.columns].sort((left, right) => left.position - right.position);
      const current = boardRef.current;
      for (const columnId of snapshotResult.requestedColumnIds) {
        columnLoadSequenceRef.current.set(columnId, (columnLoadSequenceRef.current.get(columnId) ?? 0) + 1);
      }

      if (controller.signal.aborted || generation !== generationRef.current || id !== boardIdRef.current) return 'superseded';
      if (eventRevisionRef.current !== eventRevision) return 'superseded';

      const nextColumns: BoardColumn[] = columns.map((column) => {
        const snapshot = snapshotResult.snapshots.get(column.id);
        const previous = current?.columns.find((item) => item.id === column.id);
        if (snapshot) {
          return {
            ...column,
            tasks: snapshot.tasks,
            totalElements: snapshot.page.totalElements,
            totalPages: snapshot.page.totalPages,
            loadedPages: snapshot.nextPage,
            complete: snapshot.complete,
            loading: false,
            error: null,
          };
        }
        if (previous) return { ...previous, ...column };
        return { ...column, tasks: [], totalElements: 0, totalPages: 1, loadedPages: 0, complete: false, loading: false, error: null };
      });
      const previousTaskIdKey = [...new Set((current?.columns ?? []).flatMap((column) => column.tasks.map((task) => task.id)))].sort().join(',');
      const nextTaskIdKey = [...new Set(nextColumns.flatMap((column) => column.tasks.map((task) => task.id)))].sort().join(',');
      setBoard({ ...response, columns: nextColumns });
      setLoading(false);
      setWorkspaceId(response.workspaceId);
      setBoards((items) => items.map((item) => item.id === response.id ? { ...item, name: response.name, description: response.description, archived: response.archived, updatedAt: response.updatedAt } : item));
      setSelectedTaskDeleted(false);
      // Only trigger a full board GitCI summary reload when the set of loaded task IDs actually changes,
      // preventing routine moves/edits from burning every viewer's GitCI rate-limit budget.
      if (previousTaskIdKey !== nextTaskIdKey) {
        setGitFullRefreshVersion((version) => version + 1);
      }
      return nextColumns.every((column) => column.complete) ? 'current' : 'partial';
    } finally {
      if (reconciliationControllerRef.current === controller) reconciliationControllerRef.current = null;
    }
  }, [boardId, request]);

  const scheduleBoardSync = useCallback((incoming: BoardSyncScopes) => {
    // A completion captured on another board (e.g. a late move response) must not sync this route.
    if (!boardId || boardId !== boardIdRef.current) return;
    mergeBoardSyncScopes(queuedSyncRef.current, incoming);
    eventRevisionRef.current += 1;

    const structural = incoming.full || incoming.refreshColumns.size > 0;
    if (structural && activeDragRef.current) {
      dragInvalidatedRef.current = true;
      previewRef.current = null;
      setPreviewColumns(null);
    }
    setSyncBlocked(true);
    syncBlockedRef.current = true;
    if (connectionStatusRef.current !== 'connected') return;
    setNotice(t('boardPage.syncingNewData'));
    if (syncRetryTimerRef.current !== undefined) {
      setNotice(t('boardPage.waitingForTheNextSync'));
      return;
    }

    const now = Date.now();
    if (debounceStartedAtRef.current === 0) debounceStartedAtRef.current = now;
    if (syncDebounceTimerRef.current !== undefined) window.clearTimeout(syncDebounceTimerRef.current);
    const debounceWait = Math.min(75, Math.max(0, 250 - (now - debounceStartedAtRef.current)));
    const throttleWait = Math.max(0, 250 - (now - lastSyncBatchStartedAtRef.current));
    const wait = Math.max(debounceWait, throttleWait);
    syncDebounceTimerRef.current = window.setTimeout(() => {
      syncDebounceTimerRef.current = undefined;
      debounceStartedAtRef.current = 0;
      if (reconciliationRunningRef.current) return;
      const workerToken = ++reconciliationWorkerTokenRef.current;
      const workerGeneration = generationRef.current;
      const knownWorkspaceId = boardRef.current?.id === boardId ? boardRef.current.workspaceId : undefined;
      reconciliationRunningRef.current = true;

      void (async () => {
        let iterations = 0;
        let failure: unknown;
        let terminal = false;
        // What this sync saw of the columns. boardRef only follows on the next render, so it cannot answer that here.
        let snapshotComplete: boolean | undefined;
        while (iterations < 8) {
          const scopes = queuedSyncRef.current;
          if (!hasBoardSyncWork(scopes)) break;
          queuedSyncRef.current = emptyBoardSyncScopes();
          iterations += 1;
          lastSyncBatchStartedAtRef.current = Date.now();
          try {
            if (scopes.full || scopes.refreshArchive) setArchiveRefreshVersion((version) => version + 1);
            if (scopes.refreshTaskDetail && selectedTaskIdRef.current) {
              setTaskDetailRefreshVersion((version) => version + 1);
            }
            if (scopes.refreshComments && selectedTaskIdRef.current) setCommentsRefreshVersion((version) => version + 1);
            if (scopes.refreshChecklist && selectedTaskIdRef.current) setChecklistRefreshVersion((version) => version + 1);
            if (scopes.refreshAttachments && selectedTaskIdRef.current) {
              setAttachmentsRefreshVersion((version) => version + 1);
            }
            const result = scopes.full || scopes.refreshColumns.size > 0
              ? await reconcileBoardSnapshot(scopes)
              : 'current';
            if (workerToken !== reconciliationWorkerTokenRef.current || workerGeneration !== generationRef.current) break;
            if (result === 'superseded') mergeBoardSyncScopes(queuedSyncRef.current, scopes);
            else if (result === 'partial') {
              snapshotComplete = false;
              if (scopes.full || scopes.refreshColumns.size > 0) {
                setScheduleRefreshVersion((version) => version + 1);
              }
            } else if (scopes.full || scopes.refreshColumns.size > 0) {
              snapshotComplete = true;
              setInsightsRefreshVersion((version) => version + 1);
              setScheduleRefreshVersion((version) => version + 1);
            }
            failure = undefined;
            break;
          } catch (reason) {
            if (workerToken !== reconciliationWorkerTokenRef.current || workerGeneration !== generationRef.current) break;
            failure = reason;
            setLoading(false);
            if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
              if (boardId !== boardIdRef.current) break;
              removePullRequestsForBoardAccessLoss(boardId, knownWorkspaceId);
              setBoard(null);
              setSelectedTaskId(null);
              if (openedBoardIdRef.current === boardId) {
                openedBoardIdRef.current = null;
                if (userId && !deletePendingRef.current) {
                  setDeletedBoardName(null);
                  setBoardUnavailable(true);
                  rememberUnavailableBoard(userId);
                }
              }
              setSyncBlocked(true);
              syncBlockedRef.current = true;
              if (workspaceIdRef.current) void listBoards(request, workspaceIdRef.current).then((result) => { setBoards(result.items); setBoardPages(result.totalPages); }).catch(() => undefined);
              terminal = true;
              failure = undefined;
              navigate(workspaceIdRef.current ? `/boards?workspace=${encodeURIComponent(workspaceIdRef.current)}` : '/boards', { replace: true });
              break;
            }
            mergeBoardSyncScopes(queuedSyncRef.current, scopes);
            break;
          }
        }
        if (workerToken !== reconciliationWorkerTokenRef.current || workerGeneration !== generationRef.current) return;
        reconciliationRunningRef.current = false;
        if (terminal) return;
        if (failure !== undefined) {
          const attempt = retryAttemptRef.current++;
          // Retry-After is a floor: exponential back-off with jitter still applies, so open tabs do not retry in lockstep.
          const delay = retryDelayMs(attempt, retryAfterSeconds(failure));
          setSyncBlocked(true);
          syncBlockedRef.current = true;
          setNotice(t('boardPage.retryingTheSync', { value: errorMessage(failure, t) }));
          if (syncRetryTimerRef.current !== undefined) window.clearTimeout(syncRetryTimerRef.current);
          syncRetryTimerRef.current = window.setTimeout(() => {
            syncRetryTimerRef.current = undefined;
            scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
          }, delay);
          return;
        }
        const remaining = queuedSyncRef.current;
        if (hasBoardSyncWork(remaining)) {
          scheduleBoardSync(emptyBoardSyncScopes());
          return;
        }
        retryAttemptRef.current = 0;
        if (connectionStatusRef.current === 'connected') {
          setSyncBlocked(false);
          syncBlockedRef.current = false;
          // A column without a loaded page is still loading or shows its own error; it has not stopped at the page limit.
          const boardIncomplete = snapshotComplete === undefined
            ? Boolean(boardRef.current?.columns.some((column) => !column.complete && column.loadedPages > 0))
            : !snapshotComplete;
          setNotice(boardIncomplete ? t('boardPage.theBoardHasNotLoaded', { maxPagesPerColumn: MAX_PAGES_PER_COLUMN }) : null);
        }
      })();
    }, wait);
  }, [boardId, navigate, reconcileBoardSnapshot, request, t, userId]);

  const handleBoardMutation = useCallback((message: BoardMutationMessage) => {
    if (message.type === 'BOARD_DELETED') removeBoardPullRequests(message.boardId);
    if (message.boardId !== boardIdRef.current) return;
    const eventWorkspaceId = boardRef.current?.id === message.boardId ? boardRef.current.workspaceId : undefined;
    const now = Date.now();
    const seen = seenEventIdsRef.current;
    if (seen.has(message.eventId)) return;
    seen.set(message.eventId, now);
    for (const [eventId, timestamp] of seen) {
      if (now - timestamp > 300_000) seen.delete(eventId);
    }
    while (seen.size > 1_000) {
      const oldest = seen.keys().next().value as string | undefined;
      if (oldest === undefined) break;
      seen.delete(oldest);
    }

    const refresh = new Set(message.data.refresh);
    if (message.type === 'BOARD_DELETED') {
      eventRevisionRef.current += 1;
      queuedSyncRef.current = emptyBoardSyncScopes();
      const deletedName = boardRef.current?.id === message.boardId ? boardRef.current.name : '';
      setBoard(null);
      setSelectedTaskId(null);
      setSelectedTaskDeleted(false);
      setSyncBlocked(true);
      syncBlockedRef.current = true;
      openedBoardIdRef.current = null;
      setBoardUnavailable(false);
      setDeletedBoardName(deletedName);
      if (userId) rememberDeletedBoard(userId, deletedName);
      if (workspaceIdRef.current) void listBoards(request, workspaceIdRef.current).then((result) => { setBoards(result.items); setBoardPages(result.totalPages); }).catch(() => undefined);
      navigate(workspaceIdRef.current ? `/boards?workspace=${encodeURIComponent(workspaceIdRef.current)}` : '/boards', { replace: true });
      return;
    }

    if (message.type === 'LABEL_CATALOG_CHANGED' || refresh.has('LABEL_CATALOG')) {
      setLabelsRefreshVersion((version) => version + 1);
    }

    if (message.type === 'CARD_DELETED' && message.data.taskId) {
      const deletedTaskId = message.data.taskId;
      if (eventWorkspaceId) removeTaskPullRequests(eventWorkspaceId, deletedTaskId);
      if (deletedTaskId === selectedTaskId) setSelectedTaskDeleted(true);
      setBoard((current) => current ? {
        ...current,
        columns: current.columns.map((column) => ({
          ...column,
          tasks: column.tasks.filter((task) => task.id !== deletedTaskId),
          totalElements: column.tasks.some((task) => task.id === deletedTaskId) ? Math.max(0, column.totalElements - 1) : column.totalElements,
        })),
      } : current);
    }

    const gitActivity = message.type === 'CARD_UPDATED' && message.data.changedFields.includes('gitActivity');
    const gitActivityOnly = gitActivity &&
      message.data.changedFields.every((field) => field === 'gitActivity');
    if (gitActivity) {
      const affectedTaskIds = message.data.taskId
        ? [message.data.taskId]
        : (boardRef.current?.columns ?? [])
            .filter((column) =>
              message.data.affectedColumnIds.length === 0 ||
              message.data.affectedColumnIds.includes(column.id),
            )
            .flatMap((column) => column.tasks.map((task) => task.id));
      if (affectedTaskIds.length > 0) refreshSubsetGitSummaries(affectedTaskIds, { debounced: true });
      if (eventWorkspaceId) {
        for (const affectedTaskId of affectedTaskIds) invalidateTaskPullRequests(eventWorkspaceId, affectedTaskId);
      }
      if (selectedTaskId && (!message.data.taskId || message.data.taskId === selectedTaskId)) {
        setGitActivityRefreshVersion((version) => version + 1);
      }
      if (gitActivityOnly) return;
    }

    if (message.type === 'CARD_MOVED' && message.data.taskId) {
      // Refresh Git summaries only for the moved task (e.g. Git auto-transition moves) rather than the whole board.
      refreshSubsetGitSummaries([message.data.taskId], { debounced: true });
      if (eventWorkspaceId && message.actorId === null) {
        invalidateTaskPullRequests(eventWorkspaceId, message.data.taskId);
      }
      if (message.actorId === null && selectedTaskId && message.data.taskId === selectedTaskId) {
        setGitActivityRefreshVersion((version) => version + 1);
      }
    }

    if (message.type === 'CARD_LINKS_CHANGED') {
      lastLinksStompRef.current = {
        at: now,
        columns: new Set(message.data.affectedColumnIds),
      };
    }

    const selectedTaskColumnId = selectedTaskId
      ? locateTask(boardRef.current?.columns ?? [], selectedTaskId)?.columnId ?? null
      : null;
    const selectedTaskColumnAffected = Boolean(
      selectedTaskColumnId && message.data.affectedColumnIds.includes(selectedTaskColumnId),
    );
    const isCrossColumnMove = message.type === 'CARD_MOVED'
      && Boolean(message.data.sourceColumnId)
      && Boolean(message.data.destinationColumnId)
      && message.data.sourceColumnId !== message.data.destinationColumnId;
    const currentColumns = boardRef.current?.columns ?? [];
    const sourceCategory = isCrossColumnMove
      ? currentColumns.find((column) => column.id === message.data.sourceColumnId)?.statusCategory
      : undefined;
    const destinationCategory = isCrossColumnMove
      ? currentColumns.find((column) => column.id === message.data.destinationColumnId)?.statusCategory
      : undefined;
    const crossedDoneBoundary = isCrossColumnMove && (
      !sourceCategory
      || !destinationCategory
      || (sourceCategory === 'DONE') !== (destinationCategory === 'DONE')
    );
    const selectedTaskDependencyAffected = Boolean(
      selectedTaskId && (
        (message.type === 'CARD_LINKS_CHANGED' && (
          !selectedTaskColumnId
          || message.data.affectedColumnIds.length === 0
          || selectedTaskColumnAffected
        ))
        || (selectedTaskColumnAffected && (
          crossedDoneBoundary
          || message.type === 'CARD_ARCHIVED'
          || message.type === 'CARD_RESTORED'
          || message.type === 'CARD_DELETED'
          || message.type === 'BOARD_BULK_MUTATED'
        ))
      ),
    );
    if (selectedTaskDependencyAffected) {
      setLinksRefreshVersion((version) => version + 1);
    }
    const scopes = scopesFromBoardMutation(
      message,
      selectedTaskId,
      selectedTaskColumnId,
      selectedTaskDependencyAffected,
    );
    scheduleBoardSync(scopes);
  }, [navigate, refreshSubsetGitSummaries, request, scheduleBoardSync, selectedTaskId, userId]);

  const handleConnectionStatus = useCallback((status: BoardConnectionStatus) => {
    connectionStatusRef.current = status;
    setConnectionStatus(status);
    if (status !== 'connected') {
      if (status === 'reconnecting' || status === 'offline') queuedSyncRef.current.full = true;
      setSyncBlocked(true);
      syncBlockedRef.current = true;
      setNotice(status === 'offline' ? t('boardPage.networkConnectionLostShowingThe')
        : status === 'error' ? t('boardPage.couldNotConnectToRealtime')
          : t('boardPage.connectingBoardSync'));
    }
  }, [t]);

  const handleConnected = useCallback(() => {
    setPresenceReconnectVersion((version) => version + 1);
    // Events missed while disconnected may include the open task's detail, comments, links, or Git activity.
    const modalOpen = Boolean(selectedTaskIdRef.current);
    if (modalOpen) {
      setGitActivityRefreshVersion((version) => version + 1);
      setLinksRefreshVersion((version) => version + 1);
    }
    scheduleBoardSync({
      ...emptyBoardSyncScopes(),
      full: true,
      refreshTaskDetail: modalOpen,
      refreshComments: modalOpen,
      refreshChecklist: modalOpen,
      refreshAttachments: modalOpen,
    });
    if (connectionResyncTimerRef.current !== undefined) window.clearTimeout(connectionResyncTimerRef.current);
    connectionResyncTimerRef.current = window.setTimeout(() => {
      connectionResyncTimerRef.current = undefined;
      scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    }, 500);
  }, [scheduleBoardSync]);

  const handleMalformedBoardMessage = useCallback(() => {
    if (malformedResyncTimerRef.current !== undefined) return;
    scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    malformedResyncTimerRef.current = window.setTimeout(() => {
      malformedResyncTimerRef.current = undefined;
    }, 2_000);
  }, [scheduleBoardSync]);

  const handlePresenceMessage = useCallback((snapshot: BoardPresenceResponse) => {
    setPresenceSnapshot(snapshot);
  }, []);

  const realtime = useBoardSync({
    boardId,
    enabled: authReady && Boolean(user),
    sessionGeneration,
    getValidAccessToken,
    onMessage: handleBoardMutation,
    onPresenceMessage: handlePresenceMessage,
    onMalformedMessage: handleMalformedBoardMessage,
    onConnected: handleConnected,
    onStatus: handleConnectionStatus,
  });

  useEffect(() => {
    if (!boardId) return undefined;
    const seenEventIds = seenEventIdsRef.current;
    const reconcileWhenVisible = () => {
      if (document.visibilityState === 'visible') scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    };
    const scheduleNextPeriodic = () => {
      periodicSyncTimerRef.current = window.setTimeout(() => {
        periodicSyncTimerRef.current = undefined;
        reconcileWhenVisible();
        scheduleNextPeriodic();
      }, 30_000 + Math.random() * 5_000);
    };
    document.addEventListener('visibilitychange', reconcileWhenVisible);
    window.addEventListener('focus', reconcileWhenVisible);
    window.addEventListener('pageshow', reconcileWhenVisible);
    scheduleNextPeriodic();
    return () => {
      document.removeEventListener('visibilitychange', reconcileWhenVisible);
      window.removeEventListener('focus', reconcileWhenVisible);
      window.removeEventListener('pageshow', reconcileWhenVisible);
      if (periodicSyncTimerRef.current !== undefined) window.clearTimeout(periodicSyncTimerRef.current);
      if (connectionResyncTimerRef.current !== undefined) window.clearTimeout(connectionResyncTimerRef.current);
      if (malformedResyncTimerRef.current !== undefined) window.clearTimeout(malformedResyncTimerRef.current);
      if (syncRetryTimerRef.current !== undefined) window.clearTimeout(syncRetryTimerRef.current);
      if (syncDebounceTimerRef.current !== undefined) window.clearTimeout(syncDebounceTimerRef.current);
      reconciliationControllerRef.current?.abort();
      periodicSyncTimerRef.current = undefined;
      connectionResyncTimerRef.current = undefined;
      malformedResyncTimerRef.current = undefined;
      syncRetryTimerRef.current = undefined;
      syncDebounceTimerRef.current = undefined;
      debounceStartedAtRef.current = 0;
      retryAttemptRef.current = 0;
      lastSyncBatchStartedAtRef.current = 0;
      queuedSyncRef.current = emptyBoardSyncScopes();
      lastLinksStompRef.current = null;
      seenEventIds.clear();
    };
  }, [boardId, scheduleBoardSync]);

  useEffect(() => {
    setLabelFilterIds([]);
    setSelectedTaskIds(new Set());
    setBulkBusy(false);
    setBulkFeedback(null);
    setUndoEntry(null);
    setUndoing(false);
    setPresenceSnapshot(null);
    setShortcutsHelpOpen(false);
    bulkControllerRef.current?.abort();
    bulkControllerRef.current = null;
    undoControllerRef.current?.abort();
    undoControllerRef.current = null;
    return () => {
      bulkControllerRef.current?.abort();
      bulkControllerRef.current = null;
      undoControllerRef.current?.abort();
      undoControllerRef.current = null;
    };
  }, [boardId]);

  useEffect(() => {
    if (!authReady || !user || !boardId) {
      setFilterPresets([]);
      setPresetsError(null);
      setLoadingPresets(false);
      return undefined;
    }
    const controller = new AbortController();
    setLoadingPresets(true);
    setPresetsError(null);
    listBoardFilterPresets(request, boardId, controller.signal)
      .then((response) => {
        if (controller.signal.aborted) return;
        const loaded = Array.isArray(response?.presets) ? response.presets : [];
        setFilterPresets(sortFilterPresets(loaded));
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted) return;
        if (reason instanceof ApiError && reason.status === 404) {
          setFilterPresets([]);
          return;
        }
        setPresetsError(t('boardPage.couldNotLoadTheSaved'));
      })
      .finally(() => {
        if (!controller.signal.aborted) setLoadingPresets(false);
      });
    return () => controller.abort();
  }, [authReady, boardId, presetsRefreshVersion, request, sessionGeneration, user, t]);

  useEffect(() => {
    if (!authReady || !user || !boardId) return undefined;
    const controller = new AbortController();
    setLabelsError(null);
    listBoardLabels(request, boardId, controller.signal)
      .then((response) => {
        if (controller.signal.aborted) return;
        const labels = Array.isArray(response) ? response : [];
        setBoardLabels(labels);
        setLabelsLoadedBoardId(boardId);
        // A catalog deletion must not leave a dangling selection behind.
        setLabelFilterIds((current) => current.filter((id) => labels.some((label) => label.id === id)));
      })
      .catch((reason: unknown) => {
        if (controller.signal.aborted) return;
        if (reason instanceof ApiError && reason.status === 404) {
          setBoardLabels([]);
          setLabelsLoadedBoardId(boardId);
          return;
        }
        setLabelsError(t('taskLabel.couldNotLoadTheBoard'));
      });
    return () => controller.abort();
  }, [authReady, boardId, labelsRefreshVersion, request, sessionGeneration, user, t]);

  useEffect(() => {
    const tick = () => setFilterNow(new Date());
    const timer = window.setInterval(tick, 60_000);
    window.addEventListener('focus', tick);
    return () => {
      window.clearInterval(timer);
      window.removeEventListener('focus', tick);
    };
  }, []);

  const announce = (message: string) => setNotice(message);

  const onDragOver = (event: DragOverEvent) => {
    const source = event.operation.source?.data as DragData | undefined;
    const target = event.operation.target?.data as DragData | undefined;
    if (source?.kind !== 'task' || !source.taskId) return;
    // Task previews are rendered from React state. Letting OptimisticSortingPlugin also move the
    // card's DOM node across columns makes React remove a node it no longer owns (removeChild crash).
    event.preventDefault();
    if (pending || syncBlocked || !target) return;
    const base = previewRef.current ?? cloneColumns(board?.columns ?? []);
    let beforeTaskId = target.kind === 'task' ? target.taskId : undefined;
    if (target.kind === 'task' && target.taskId) {
      const targetElement = document.getElementById(`task-drop-${target.taskId}`);
      const destinationTasks = base.find((column) => column.id === target.columnId)?.tasks.filter((task) => task.id !== source.taskId) ?? [];
      const targetIndex = destinationTasks.findIndex((task) => task.id === target.taskId);
      const targetRect = targetElement?.getBoundingClientRect();
      if (targetRect && event.operation.position.current.y > targetRect.top + targetRect.height / 2) {
        beforeTaskId = destinationTasks[targetIndex + 1]?.id;
      }
    }
    const moved = moveTaskBefore(base, source.taskId, target.columnId, beforeTaskId);
    if (moved !== base) {
      previewRef.current = moved;
      setPreviewColumns(moved);
    }
  };

  const finishTaskMove = async (taskId: string, original: BoardColumn[], draft: BoardColumn[]) => {
    if (dragInvalidatedRef.current || syncBlockedRef.current || connectionStatusRef.current !== 'connected') {
      previewRef.current = null;
      setPreviewColumns(null);
      setActiveDragName('');
      activeDragRef.current = false;
      dragInvalidatedRef.current = false;
      announce(t('boardPage.theBoardJustChangedOr'));
      return;
    }
    const position = locateTask(draft, taskId);
    const previous = locateTask(original, taskId);
    if (!position || !previous || (position.columnId === previous.columnId && position.index === previous.index)) {
      previewRef.current = null;
      setPreviewColumns(null);
      activeDragRef.current = false;
      return;
    }
    const fromColumn = original.find((column) => column.id === previous.columnId);
    const toColumn = draft.find((column) => column.id === position.columnId);
    if (!fromColumn?.complete || !toColumn?.complete) {
      previewRef.current = null;
      setPreviewColumns(null);
      activeDragRef.current = false;
      announce(t('boardPage.loadAllTasksInBoth'));
      return;
    }

    const generation = generationRef.current;
    const startingEventRevision = eventRevisionRef.current;
    const optimistic = draft.map((column) => ({ ...column, loading: false }));
    previewRef.current = null;
    setPreviewColumns(null);
    setBoard((current) => current ? { ...current, columns: optimistic } : current);
    setPending(true);
    setNotice(t('boardPage.savingPosition'));
    let committed = false;
    try {
      await moveTask(request, taskId, position.columnId, position.index);
      committed = true;
      if (generation === generationRef.current) {
        scheduleBoardSync({ full: false, refreshColumns: new Set([previous.columnId, position.columnId]), refreshTaskDetail: false, refreshComments: false });
        setNotice(t('boardPage.positionSavedSyncingTheBoard'));
        const movedTask = fromColumn.tasks.find((item) => item.id === taskId);
        const currentBoardId = boardIdRef.current;
        if (currentBoardId) {
          const taskLabel = movedTask?.taskKey ?? t('boardPage.task');
          const moveSummary = previous.columnId === position.columnId
            ? t('boardPage.movedWithinColumn', { taskLabel, name: toColumn.name })
            : t('boardPage.movedTo', { taskLabel, name: toColumn.name });
          setUndoEntry({
            id: `undo-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
            label: moveSummary,
            kind: 'SINGLE_MOVE',
            boardId: currentBoardId,
            taskId,
            fromColumnId: previous.columnId,
            fromPosition: previous.index,
            toColumnId: position.columnId,
          });
        }
      }
    } catch (reason) {
      const uncertain = committed || (reason instanceof ApiError && reason.uncertain);
      const concurrentRemoteChange = eventRevisionRef.current !== startingEventRevision;
      if (generation === generationRef.current && !uncertain && !concurrentRemoteChange) {
        setBoard((current) => current ? { ...current, columns: original } : current);
        setNotice(errorMessage(reason, t));
      } else if (generation === generationRef.current) {
        setSyncBlocked(true);
        syncBlockedRef.current = true;
        setNotice(committed ? t('boardPage.savedButTheNewData') : t('boardPage.theSaveCouldNotBe'));
      }
      if (generation === generationRef.current) scheduleBoardSync({ full: false, refreshColumns: new Set([previous.columnId, position.columnId]), refreshTaskDetail: false, refreshComments: false });
    } finally {
      if (generation === generationRef.current) setPending(false);
    }
  };

  const onDragEnd = (event: DragEndEvent) => {
    releaseWatchRef.current?.abort();
    activeDragRef.current = false;
    if (dragInvalidatedRef.current) {
      dragInvalidatedRef.current = false;
      previewRef.current = null;
      setPreviewColumns(null);
      setActiveDragName('');
      return;
    }
    const source = event.operation.source;
    const target = event.operation.target;
    if (!source || event.canceled) {
      previewRef.current = null;
      setPreviewColumns(null);
      setActiveDragName('');
      return;
    }
    const sourceData = source.data as DragData;
    let targetData = target?.data as DragData | undefined;
    if (sourceData.kind === 'task' && sourceData.taskId) {
      const original = board?.columns ?? [];
      let draft = previewRef.current ?? cloneColumns(original);
      const released = event.nativeEvent instanceof MouseEvent ? event.nativeEvent : null;
      const under = released && kanbanRef.current ? dropTargetAt(kanbanRef.current, released.clientX, released.clientY) : null;
      // After a quick release the library still has the column that the pointer was over before.
      if (under && under.columnId !== (targetData?.columnId ?? locateTask(draft, sourceData.taskId)?.columnId)) {
        targetData = under;
        draft = cloneColumns(original);
      }
      if (targetData) {
        let beforeTaskId = targetData.kind === 'task' ? targetData.taskId : undefined;
        if (targetData.kind === 'task' && targetData.taskId) {
          const targetElement = document.getElementById(`task-drop-${targetData.taskId}`);
          const destinationTasks = draft.find((column) => column.id === targetData.columnId)?.tasks.filter((task) => task.id !== sourceData.taskId) ?? [];
          const targetIndex = destinationTasks.findIndex((task) => task.id === targetData.taskId);
          const targetRect = targetElement?.getBoundingClientRect();
          if (targetRect && (released?.clientY ?? event.operation.position.current.y) > targetRect.top + targetRect.height / 2) {
            beforeTaskId = destinationTasks[targetIndex + 1]?.id;
          }
        }
        draft = moveTaskBefore(draft, sourceData.taskId, targetData.columnId, beforeTaskId);
      }
      setActiveDragName('');
      void finishTaskMove(sourceData.taskId, original, draft);
      return;
    }
    if (sourceData.kind === 'column' && board && isSortable(source)) {
      const original = board.columns;
      // OptimisticSortingPlugin reorders the DOM while dragging, so on drop the target is usually the
      // source column itself. The sortable indexes carry the real start and drop positions.
      const targetColumnId = original[source.index]?.id;
      setActiveDragName('');
      if (source.initialIndex === source.index || !targetColumnId) return;
      const draft = reorderColumnById(original, sourceData.columnId, targetColumnId);
      if (draft === original) return;
      const toPosition = draft.findIndex((column) => column.id === sourceData.columnId);
      const generation = generationRef.current;
      setBoard((current) => current ? { ...current, columns: draft } : current);
      setPending(true);
      const startingEventRevision = eventRevisionRef.current;
      setNotice(t('boardPage.savingColumnOrder'));
      void reorderColumn(request, sourceData.columnId, toPosition).then((response: ColumnResponse[]) => {
        if (generation !== generationRef.current) return;
        if (eventRevisionRef.current === startingEventRevision) {
          setBoard((current) => current ? { ...current, columns: applyColumnOrder(current.columns, response) } : current);
        }
        scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
        setNotice(t('boardPage.columnOrderSavedSyncingThe'));
      }).catch(async (reason: unknown) => {
        if (generation !== generationRef.current) return;
        if (reason instanceof ApiError && !reason.uncertain && eventRevisionRef.current === startingEventRevision) setBoard((current) => current ? { ...current, columns: original } : current);
        setNotice(errorMessage(reason, t));
        scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
      }).finally(() => { if (generation === generationRef.current) setPending(false); });
    }
  };

  const handleDragStart = (event: DragStartEvent, manager: DragDropManager) => {
    // Decided at the release itself: the library handles moves once per frame and keeps its last target.
    // It listens on the document, so this runs first, and a canceled drag puts cards and columns back.
    releaseWatchRef.current?.abort();
    const watch = new AbortController();
    releaseWatchRef.current = watch;
    const byKeyboard = event.operation.activatorEvent instanceof KeyboardEvent;
    window.addEventListener('pointerup', (release) => {
      if (!byKeyboard && kanbanRef.current && !isOverBoard(kanbanRef.current, release.clientX, release.clientY)) {
        manager.actions.stop({ event: release, canceled: true });
      }
    }, { capture: true, signal: watch.signal });
    if (syncBlockedRef.current || connectionStatusRef.current !== 'connected') return;
    const source = event.operation.source?.data as DragData | undefined;
    activeDragRef.current = true;
    dragInvalidatedRef.current = false;
    if (source?.kind === 'task' && source.taskId) {
      const task = board?.columns.flatMap((column) => column.tasks).find((item) => item.id === source.taskId);
      setActiveDragName(task?.title ?? t('subnav.kanban'));
      previewRef.current = cloneColumns(board?.columns ?? []);
      setPreviewColumns(previewRef.current);
    } else if (source?.kind === 'column') {
      setActiveDragName(board?.columns.find((column) => column.id === source.columnId)?.name ?? t('boardList.column'));
    }
  };

  const handleWorkspaceChange = (nextWorkspaceId: string) => {
    dismissBoardNotice();
    setWorkspaceId(nextWorkspaceId);
    setBoards([]);
    setBoardPages(1);
    setBoard(null);
    setBoardSettingsOpen(false);
    setAiBoardDraftOpen(false);
    setColumnModal(null);
    setCreateTaskColumnId(null);
    setActionWarning(null);
    navigate(`/boards?workspace=${encodeURIComponent(nextWorkspaceId)}`, { replace: true });
  };

  const moveTaskFromMenu = (taskId: string, destinationColumnId: string) => {
    const original = board?.columns;
    if (!original) return;
    const draft = moveTaskBefore(original, taskId, destinationColumnId);
    void finishTaskMove(taskId, original, draft);
  };

  const rememberModalTrigger = useCallback((trigger?: HTMLElement | null) => {
    modalReturnFocusRef.current = trigger ?? (document.activeElement instanceof HTMLElement ? document.activeElement : null);
  }, []);

  const restoreModalReturnFocus = useCallback(() => {
    const trigger = modalReturnFocusRef.current;
    modalReturnFocusRef.current = null;
    requestAnimationFrame(() => {
      // A remote deletion or a filter change can remove the opener before this frame.
      for (const target of [trigger, boardToolsButtonRef.current, boardSearchInputRef.current]) {
        if (!target?.isConnected || target === document.body ||
            target.closest('[hidden], [inert], [aria-hidden="true"], [aria-disabled="true"]')) continue;
        target.focus();
        if (document.activeElement === target) break;
      }
    });
  }, []);

  const openTaskModal = useCallback((taskId: string, trigger?: HTMLElement | null) => {
    rememberModalTrigger(trigger);
    setSelectedTaskDeleted(false);
    setSelectedTaskId(taskId);
  }, [rememberModalTrigger]);

  const closeTaskModal = useCallback(() => {
    setSelectedTaskId(null);
    clearTaskParam();
    restoreModalReturnFocus();
  }, [clearTaskParam, restoreModalReturnFocus]);

  const openCreateBoardModal = useCallback(() => {
    rememberModalTrigger();
    setCreateBoardOpen(true);
  }, [rememberModalTrigger]);

  const closeCreateBoardModal = useCallback(() => {
    setCreateBoardOpen(false);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const openAiBoardDraftModal = useCallback(() => {
    rememberModalTrigger();
    setAiBoardDraftOpen(true);
  }, [rememberModalTrigger]);

  const closeAiBoardDraftModal = useCallback(() => {
    setAiBoardDraftOpen(false);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const openBoardSettingsModal = useCallback(() => {
    rememberModalTrigger();
    setBoardSettingsOpen(true);
  }, [rememberModalTrigger]);

  const closeBoardSettingsModal = useCallback(() => {
    setBoardSettingsOpen(false);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const openCreateColumnModal = useCallback(() => {
    rememberModalTrigger();
    setColumnModal({ mode: 'create' });
  }, [rememberModalTrigger]);

  const openEditColumnModal = useCallback((columnId: string) => {
    rememberModalTrigger();
    setColumnModal({ mode: 'edit', columnId });
  }, [rememberModalTrigger]);

  const closeColumnModal = useCallback(() => {
    setColumnModal(null);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const openCreateTaskModal = useCallback((columnId: string) => {
    rememberModalTrigger();
    setCreateTaskColumnId(columnId);
  }, [rememberModalTrigger]);

  const closeCreateTaskModal = useCallback(() => {
    setCreateTaskColumnId(null);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const closeShortcutsHelpModal = useCallback(() => {
    setShortcutsHelpOpen(false);
    restoreModalReturnFocus();
  }, [restoreModalReturnFocus]);

  const toggleShortcutsHelpModal = useCallback(() => {
    if (shortcutsHelpOpen) {
      setShortcutsHelpOpen(false);
      restoreModalReturnFocus();
      return;
    }
    rememberModalTrigger();
    setShortcutsHelpOpen(true);
  }, [rememberModalTrigger, restoreModalReturnFocus, shortcutsHelpOpen]);

  const upsertBoardSummary = useCallback((summary: BoardSummary) => {
    setBoards((items) => {
      const existing = items.some((item) => item.id === summary.id);
      const next = existing
        ? items.map((item) => (item.id === summary.id ? { ...item, ...summary } : item))
        : [summary, ...items];
      return next.sort((left, right) => left.createdAt.localeCompare(right.createdAt) || left.id.localeCompare(right.id));
    });
  }, []);

  const handleBoardCreated = useCallback((created: BoardResponse, partialWarning?: string) => {
    setCreateBoardOpen(false);
    setAiBoardDraftOpen(false);
    restoreModalReturnFocus();
    upsertBoardSummary({
      id: created.id,
      workspaceId: created.workspaceId,
      name: created.name,
      description: created.description,
      archived: created.archived,
      createdAt: created.createdAt,
      updatedAt: created.updatedAt,
    });
    setActionWarning(partialWarning ? { boardId: created.id, message: partialWarning } : null);
    navigate(`/boards/${created.id}`);
  }, [navigate, restoreModalReturnFocus, upsertBoardSummary]);

  const handleBoardUpdated = useCallback((updated: BoardResponse) => {
    setBoard((current) => current && current.id === updated.id
      ? {
        ...current,
        name: updated.name,
        description: updated.description,
        archived: updated.archived,
        updatedAt: updated.updatedAt,
      }
      : current);
    setBoards((items) => items.map((item) => item.id === updated.id
      ? { ...item, name: updated.name, description: updated.description, archived: updated.archived, updatedAt: updated.updatedAt }
      : item));
    setInsightsRefreshVersion((version) => version + 1);
    if (boardIdRef.current === updated.id) {
      scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    }
  }, [scheduleBoardSync]);

  const handleBoardDeleted = useCallback((deletedId: string) => {
    removeBoardPullRequests(deletedId);
    if (deletedId !== boardIdRef.current) return;
    openedBoardIdRef.current = null;
    setBoardSettingsOpen(false);
    restoreModalReturnFocus();
    const remaining = boards.filter((item) => item.id !== deletedId);
    const currentWorkspaceId = workspaceIdRef.current || workspaceId;
    setBoards(remaining);
    setBoard(null);
    setSelectedTaskId(null);
    setColumnModal(null);
    setCreateTaskColumnId(null);
    const destination = remaining[0]
      ? `/boards/${remaining[0].id}`
      : currentWorkspaceId
        ? `/boards?workspace=${encodeURIComponent(currentWorkspaceId)}`
        : '/boards';
    navigate(destination, { replace: true });
  }, [boards, navigate, restoreModalReturnFocus, workspaceId]);

  const handleColumnSaved = useCallback((saved: ColumnResponse) => {
    setBoard((current) => {
      if (!current || current.id !== saved.boardId) return current;
      const existing = current.columns.find((column) => column.id === saved.id);
      const nextColumns: BoardColumn[] = existing
        ? current.columns.map((column) => column.id === saved.id
          ? {
            ...column,
            name: saved.name,
            statusCategory: saved.statusCategory,
            position: saved.position,
            wipLimit: saved.wipLimit ?? null,
            updatedAt: saved.updatedAt,
          }
          : column)
        : [
          ...current.columns,
          {
            ...saved,
            tasks: [],
            totalElements: 0,
            totalPages: 1,
            loadedPages: 1,
            complete: true,
            loading: false,
            error: null,
          },
        ];
      nextColumns.sort((left, right) => left.position - right.position || left.id.localeCompare(right.id));
      return { ...current, columns: nextColumns };
    });
    scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    setInsightsRefreshVersion((version) => version + 1);
    setScheduleRefreshVersion((version) => version + 1);
  }, [scheduleBoardSync]);

  const handleColumnDeleted = useCallback((deletedColumnId: string) => {
    setBoard((current) => current
      ? { ...current, columns: current.columns.filter((column) => column.id !== deletedColumnId) }
      : current);
    scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    setInsightsRefreshVersion((version) => version + 1);
    setScheduleRefreshVersion((version) => version + 1);
  }, [scheduleBoardSync]);

  const handleTaskCreated = useCallback((created: TaskListItem) => {
    setCreateTaskColumnId(null);
    restoreModalReturnFocus();
    setBoard((current) => {
      if (!current) return current;
      return {
        ...current,
        columns: current.columns.map((column) => {
          if (column.id !== created.columnId || !column.complete) return column;
          if (column.tasks.some((task) => task.id === created.id)) return column;
          return {
            ...column,
            tasks: [...column.tasks, created].sort((left, right) => left.position - right.position || left.id.localeCompare(right.id)),
            totalElements: column.totalElements + 1,
          };
        }),
      };
    });
    scheduleBoardSync({ full: false, refreshColumns: new Set([created.columnId]), refreshTaskDetail: false, refreshComments: false });
    setInsightsRefreshVersion((version) => version + 1);
    setScheduleRefreshVersion((version) => version + 1);
  }, [restoreModalReturnFocus, scheduleBoardSync]);

  const handleTaskDeleted = useCallback((deletedTaskId: string) => {
    setBoard((current) => current
      ? {
        ...current,
        columns: current.columns.map((column) => {
          if (!column.tasks.some((task) => task.id === deletedTaskId)) return column;
          return {
            ...column,
            tasks: column.tasks.filter((task) => task.id !== deletedTaskId),
            totalElements: Math.max(0, column.totalElements - 1),
          };
        }),
      }
      : current);
    setInsightsRefreshVersion((version) => version + 1);
    setScheduleRefreshVersion((version) => version + 1);
  }, []);

  const seedDefaultColumns = useCallback(async () => {
    const currentBoard = boardRef.current;
    if (!currentBoard || seedingDefaultColumns) return;
    const targetBoardId = currentBoard.id;
    const generation = generationRef.current;
    setSeedingDefaultColumns(true);
    setActionWarning(null);
    const createdColumns: ColumnResponse[] = [];
    let failure: unknown;
    for (const column of DEFAULT_KANBAN_COLUMNS) {
      if (generation !== generationRef.current || boardIdRef.current !== targetBoardId) break;
      try {
        createdColumns.push(await createColumn(request, targetBoardId, { name: t(column.nameKey), statusCategory: column.statusCategory }));
      } catch (reason) {
        // Keep whatever was created already so a partial preset is still usable.
        failure = reason;
        break;
      }
    }
    if (generation !== generationRef.current || boardIdRef.current !== targetBoardId) {
      setSeedingDefaultColumns(false);
      return;
    }
    if (createdColumns.length > 0) {
      setBoard((current) => {
        if (!current || current.id !== targetBoardId) return current;
        const existingIds = new Set(current.columns.map((column) => column.id));
        const additions: BoardColumn[] = createdColumns
          .filter((column) => !existingIds.has(column.id))
          .map((column) => ({
            ...column,
            tasks: [],
            totalElements: 0,
            totalPages: 1,
            loadedPages: 1,
            complete: true,
            loading: false,
            error: null,
          }));
        const columns = [...current.columns, ...additions]
          .sort((left, right) => left.position - right.position || left.id.localeCompare(right.id));
        return { ...current, columns };
      });
      scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
    }
    if (failure !== undefined) {
      setActionWarning({
        boardId: targetBoardId,
        message: boardCrudErrorMessage(failure, t('boardPage.couldNotCreateAll4'), t),
      });
    }
    setSeedingDefaultColumns(false);
  }, [request, scheduleBoardSync, seedingDefaultColumns, t]);

  const loadedBoardTaskIds = useMemo(
    () => [...new Set((board?.columns ?? []).flatMap((column) => column.tasks.map((task) => task.id)))].sort(),
    [board],
  );
  const boardTasksForLinks = useMemo(
    () => (board?.columns ?? []).flatMap((column) =>
      column.tasks.map((task) => ({
        id: task.id,
        taskKey: task.taskKey,
        title: task.title,
        statusCategory: task.statusCategory,
      })),
    ),
    [board],
  );
  const loadedBoardTaskIdsRef = useRef<string[]>([]);
  loadedBoardTaskIdsRef.current = loadedBoardTaskIds;
  const loadedBoardId = board?.id ?? '';
  const initialColumnsStillLoading = Boolean(board?.columns.some((column) => column.loading && column.tasks.length === 0));
  const lastGitFullFetchKeyRef = useRef('');

  useEffect(() => {
    if (!authReady || !user || !workspaceId || !boardId || loadedBoardId !== boardId) return;
    if (initialColumnsStillLoading) return;
    const fetchKey = `${workspaceId}:${boardId}:${sessionGeneration}:${gitFullRefreshVersion}`;
    if (lastGitFullFetchKeyRef.current === fetchKey) return;
    lastGitFullFetchKeyRef.current = fetchKey;
    refreshAllGitSummaries(loadedBoardTaskIdsRef.current);
  }, [authReady, boardId, gitFullRefreshVersion, initialColumnsStillLoading, loadedBoardId, refreshAllGitSummaries, sessionGeneration, user, workspaceId]);

  const activeColumns = useMemo(
    () => displayColumns.map((column) => ({
      ...column,
      visibleTasks: filterBoardTasks(column.tasks, filterState, filterNow),
    })),
    [displayColumns, filterNow, filterState],
  );

  const boardMetrics = useMemo(() => {
    if (!board) return null;
    let totalLoaded = 0;
    let totalReported = 0;
    let doneCount = 0;
    let overdueCount = 0;
    let visibleCount = 0;
    const now = Date.now();
    for (const col of activeColumns) {
      totalLoaded += col.tasks.length;
      totalReported += Math.max(col.tasks.length, col.totalElements);
      visibleCount += col.visibleTasks.length;
      const isDoneCol = col.statusCategory === 'DONE';
      for (const task of col.tasks) {
        if (isDoneCol || task.statusCategory === 'DONE') {
          doneCount += 1;
        } else if (task.dueDate && new Date(task.dueDate).getTime() < now) {
          overdueCount += 1;
        }
      }
    }
    const percent = totalLoaded > 0 ? Math.round((doneCount / totalLoaded) * 100) : 0;
    return { totalLoaded, totalReported, doneCount, overdueCount, visibleCount, percent };
  }, [activeColumns, board]);

  const clearFilters = () => {
    setFilterText('');
    setAssigneeFilter('');
    setPriorityFilter('');
    setLabelFilterIds([]);
    setDueFilter('');
    setIssueTypeFilter('');
    setBlockedOnlyFilter(false);
  };

  const visibleBoardTaskIds = useMemo(
    () => activeColumns.flatMap((column) => column.visibleTasks.map((task) => task.id)),
    [activeColumns],
  );

  useEffect(() => {
    const validIds = new Set(visibleBoardTaskIds);
    setSelectedTaskIds((current) => {
      if (current.size === 0) return current;
      let changed = false;
      const next = new Set<string>();
      for (const id of current) {
        if (validIds.has(id)) next.add(id);
        else changed = true;
      }
      return changed ? next : current;
    });
  }, [visibleBoardTaskIds]);

  const handleViewModeChange = useCallback((nextView: BoardViewMode) => {
    setViewMode(nextView);
    if (nextView !== 'list') {
      setSelectedTaskIds(new Set());
      setBulkFeedback(null);
    }
  }, []);

  const handleApplyFilterPreset = useCallback((preset: BoardFilterPreset) => {
    const next = criteriaToFilterState(preset.criteria, labelsLoaded ? validLabelIdSet : undefined);
    setFilterText(next.text);
    setAssigneeFilter(next.assigneeId);
    setPriorityFilter(next.priority);
    setLabelFilterIds([...next.labelIds]);
    setDueFilter(next.due);
    setIssueTypeFilter(next.issueType ?? '');
    setBlockedOnlyFilter(Boolean(next.blockedOnly));
  }, [labelsLoaded, validLabelIdSet]);

  const handleSaveFilterPreset = useCallback(async (
    input: { name: string; scope: FilterPresetScope; criteria: BoardFilterCriteria },
    signal: AbortSignal,
  ) => {
    const activeBoardId = boardIdRef.current;
    if (!activeBoardId) return;
    const created = await createBoardFilterPreset(request, activeBoardId, input, signal);
    if (signal.aborted || boardIdRef.current !== activeBoardId) return;
    setFilterPresets((current) => sortFilterPresets([
      ...current.filter((item) => item.id !== created.id),
      created,
    ]));
  }, [request]);

  const handleDeleteFilterPreset = useCallback(async (presetId: string, signal: AbortSignal) => {
    const activeBoardId = boardIdRef.current;
    if (!activeBoardId) return;
    await deleteBoardFilterPreset(request, activeBoardId, presetId, signal);
    if (signal.aborted || boardIdRef.current !== activeBoardId) return;
    setFilterPresets((current) => current.filter((item) => item.id !== presetId));
  }, [request]);

  const handleToggleTaskSelection = useCallback((taskId: string) => {
    setSelectedTaskIds((current) => {
      const next = new Set(current);
      if (next.has(taskId)) {
        next.delete(taskId);
      } else if (next.size < MAX_BULK_SELECTION) {
        next.add(taskId);
      }
      return next;
    });
  }, []);

  const handleToggleSelectAllVisible = useCallback((visibleIds: string[]) => {
    setSelectedTaskIds((current) => {
      if (visibleIds.length === 0) return current;
      const allSelected = visibleIds.every((id) => current.has(id));
      const atCapWithSelection = current.size >= MAX_BULK_SELECTION && visibleIds.some((id) => current.has(id));
      const next = new Set(current);
      if (allSelected || atCapWithSelection) {
        for (const id of visibleIds) next.delete(id);
      } else {
        for (const id of visibleIds) {
          if (next.size >= MAX_BULK_SELECTION) break;
          next.add(id);
        }
      }
      return next;
    });
  }, []);

  const handleExecuteBulkAction = useCallback(async (submission: BulkActionSubmission) => {
    const currentBoard = boardRef.current;
    if (!currentBoard || bulkControllerRef.current) return;
    const targetBoardId = currentBoard.id;
    const taskIds = [...selectedTaskIds].slice(0, MAX_BULK_SELECTION);
    if (taskIds.length === 0) return;

    const snapshotsByTaskId = new Map<string, { taskId: string; columnId: string; position: number }>();
    for (const column of currentBoard.columns) {
      column.tasks.forEach((task, index) => {
        if (selectedTaskIds.has(task.id)) {
          snapshotsByTaskId.set(task.id, { taskId: task.id, columnId: column.id, position: index });
        }
      });
    }

    const controller = new AbortController();
    bulkControllerRef.current = controller;
    setBulkBusy(true);
    setBulkFeedback(null);
    setActionWarning(null);
    try {
      const response = await executeBoardBulkAction(
        request,
        targetBoardId,
        {
          action: submission.action,
          taskIds,
          ...(submission.destinationColumnId !== undefined ? { destinationColumnId: submission.destinationColumnId } : {}),
          ...(submission.assigneeId !== undefined ? { assigneeId: submission.assigneeId } : {}),
          ...(submission.assigneeIds !== undefined ? { assigneeIds: submission.assigneeIds } : {}),
          ...(submission.priority !== undefined ? { priority: submission.priority } : {}),
          ...(submission.archived !== undefined ? { archived: submission.archived } : {}),
        },
        controller.signal,
      );
      if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;

      const succeededIds = new Set(
        response.results.filter((item) => item.status === 'SUCCEEDED').map((item) => item.taskId),
      );
      const failedItems = response.results.filter((item) => item.status === 'FAILED');

      setSelectedTaskIds((current) => {
        const next = new Set(current);
        for (const id of succeededIds) next.delete(id);
        return next;
      });

      const affectedColumns = new Set<string>();
      for (const id of succeededIds) {
        const snap = snapshotsByTaskId.get(id);
        if (snap) affectedColumns.add(snap.columnId);
      }
      if (submission.destinationColumnId) affectedColumns.add(submission.destinationColumnId);

      scheduleBoardSync({
        ...emptyBoardSyncScopes(),
        full: affectedColumns.size === 0,
        refreshColumns: affectedColumns,
        refreshArchive: submission.action === 'ARCHIVE',
        refreshTaskDetail: Boolean(selectedTaskIdRef.current && succeededIds.has(selectedTaskIdRef.current)),
      });

      if (failedItems.length === 0) {
        setBulkFeedback({
          tone: 'success',
          message: t('boardPage.updatedTasks', { succeededCount: response.succeededCount, totalCount: response.totalCount }),
        });
      } else {
        const reasons = [...new Set(failedItems.map((item) => bulkItemFailureLabel(item, t)))].join(', ');
        setBulkFeedback({
          tone: response.succeededCount > 0 ? 'warning' : 'error',
          message: t('boardPage.tasksSucceededTasksFailed', { succeededCount: response.succeededCount, totalCount: response.totalCount, failedCount: response.failedCount, reasons }),
        });
      }

      if (submission.action === 'MOVE' && submission.destinationColumnId && succeededIds.size > 0) {
        const movedEntries = [...succeededIds]
          .map((id) => snapshotsByTaskId.get(id))
          .filter((entry): entry is { taskId: string; columnId: string; position: number } =>
            Boolean(entry && entry.columnId !== submission.destinationColumnId),
          )
          .map((entry) => ({
            taskId: entry.taskId,
            fromColumnId: entry.columnId,
            fromPosition: entry.position,
          }));
        if (movedEntries.length > 0) {
          const destName = currentBoard.columns.find((col) => col.id === submission.destinationColumnId)?.name ?? t('boardPage.newColumn');
          setUndoEntry({
            id: `undo-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
            label: t('boardPage.movedTasksTo', { count: movedEntries.length, destName }),
            kind: 'BULK_MOVE',
            boardId: targetBoardId,
            destinationColumnId: submission.destinationColumnId,
            entries: movedEntries,
          });
        }
      } else if (submission.action === 'ARCHIVE' && submission.archived !== false && succeededIds.size > 0) {
        setUndoEntry({
          id: `undo-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
          label: t('boardPage.archivedTasks', { size: succeededIds.size }),
          kind: 'BULK_ARCHIVE',
          boardId: targetBoardId,
          taskIds: [...succeededIds],
          affectedColumnIds: [...affectedColumns],
        });
      }
    } catch (reason) {
      if (!controller.signal.aborted && boardIdRef.current === targetBoardId) {
        setBulkFeedback({
          tone: 'error',
          message: bulkActionErrorMessage(reason, undefined, t),
        });
      }
    } finally {
      if (!controller.signal.aborted && boardIdRef.current === targetBoardId) {
        setBulkBusy(false);
      }
      if (bulkControllerRef.current === controller) {
        bulkControllerRef.current = null;
      }
    }
  }, [request, scheduleBoardSync, selectedTaskIds, t]);

  const handleDismissUndo = useCallback((entryId: string) => {
    setUndoEntry((current) => (current?.id === entryId ? null : current));
  }, []);

  const handleUndoAction = useCallback(async (toastItem: UndoToastItem) => {
    const entry = undoEntry;
    if (!entry || entry.id !== toastItem.id || undoControllerRef.current) return;
    const targetBoardId = entry.boardId;

    const controller = new AbortController();
    undoControllerRef.current = controller;
    setUndoing(true);
    setActionWarning(null);
    try {
      if (entry.kind === 'SINGLE_MOVE') {
        await moveTask(request, entry.taskId, entry.fromColumnId, entry.fromPosition, controller.signal);
        if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;
        scheduleBoardSync({
          ...emptyBoardSyncScopes(),
          refreshColumns: new Set([entry.fromColumnId, entry.toColumnId]),
        });
        setNotice(t('boardPage.taskMoveUndone'));
      } else if (entry.kind === 'SINGLE_ARCHIVE') {
        await setTaskArchived(request, { id: entry.taskId, version: entry.version }, false, controller.signal);
        if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;
        scheduleBoardSync({
          ...emptyBoardSyncScopes(),
          refreshColumns: new Set([entry.columnId]),
          refreshArchive: true,
          refreshTaskDetail: selectedTaskIdRef.current === entry.taskId,
        });
        setNotice(t('boardPage.taskRestoredFromTheArchive'));
      } else if (entry.kind === 'BULK_MOVE') {
        const ordered = [...entry.entries].sort((left, right) => left.fromPosition - right.fromPosition);
        const affected = new Set<string>([entry.destinationColumnId]);
        if (ordered.length <= 5) {
          for (const item of ordered) {
            if (controller.signal.aborted) return;
            affected.add(item.fromColumnId);
            await moveTask(request, item.taskId, item.fromColumnId, item.fromPosition, controller.signal);
          }
          if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;
          scheduleBoardSync({
            ...emptyBoardSyncScopes(),
            refreshColumns: affected,
          });
          setNotice(t('boardPage.bulkMoveUndone'));
        } else {
          const groupedByColumn = new Map<string, string[]>();
          for (const item of ordered) {
            affected.add(item.fromColumnId);
            const list = groupedByColumn.get(item.fromColumnId);
            if (list) list.push(item.taskId);
            else groupedByColumn.set(item.fromColumnId, [item.taskId]);
          }
          let totalCount = 0;
          let succeededCount = 0;
          let failedCount = 0;
          for (const [sourceColumnId, groupTaskIds] of groupedByColumn) {
            if (controller.signal.aborted) return;
            const res = await executeBoardBulkAction(
              request,
              targetBoardId,
              { action: 'MOVE', taskIds: groupTaskIds, destinationColumnId: sourceColumnId },
              controller.signal,
            );
            totalCount += res.totalCount;
            succeededCount += res.succeededCount;
            failedCount += res.failedCount;
          }
          if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;
          scheduleBoardSync({
            ...emptyBoardSyncScopes(),
            refreshColumns: affected,
          });
          if (failedCount > 0) {
            setActionWarning({
              boardId: targetBoardId,
              message: t('boardPage.onlyTasksCouldBeUndone', { succeededCount, totalCount }),
            });
          } else {
            setNotice(t('boardPage.bulkMoveUndone'));
          }
        }
      } else if (entry.kind === 'BULK_ARCHIVE') {
        const result = await executeBoardBulkAction(
          request,
          targetBoardId,
          { action: 'ARCHIVE', taskIds: entry.taskIds, archived: false },
          controller.signal,
        );
        if (controller.signal.aborted || boardIdRef.current !== targetBoardId) return;
        scheduleBoardSync({
          ...emptyBoardSyncScopes(),
          full: entry.affectedColumnIds.length === 0,
          refreshColumns: new Set(entry.affectedColumnIds),
          refreshArchive: true,
        });
        if (result.failedCount > 0) {
          setActionWarning({
            boardId: targetBoardId,
            message: t('boardPage.onlyTasksCouldBeRestored', { succeededCount: result.succeededCount, totalCount: result.totalCount }),
          });
        } else {
          setNotice(t('boardPage.bulkArchiveUndone'));
        }
      }
      setUndoEntry(null);
    } catch (reason) {
      if (!controller.signal.aborted && boardIdRef.current === targetBoardId) {
        setUndoEntry(null);
        setActionWarning({
          boardId: targetBoardId,
          message: undoErrorMessage(reason, t),
        });
        scheduleBoardSync({
          ...emptyBoardSyncScopes(),
          full: true,
          refreshArchive: entry.kind === 'SINGLE_ARCHIVE' || entry.kind === 'BULK_ARCHIVE',
        });
      }
    } finally {
      if (!controller.signal.aborted) {
        setUndoing(false);
      }
      if (undoControllerRef.current === controller) {
        undoControllerRef.current = null;
      }
    }
  }, [request, scheduleBoardSync, undoEntry, t]);

  const handleArchiveChanged = (task: TaskDetail) => {
    const closingModal = task.archived && selectedTaskIdRef.current === task.id;
    setScheduleRefreshVersion((version) => version + 1);
    scheduleBoardSync({
      ...emptyBoardSyncScopes(),
      refreshColumns: new Set([task.columnId]),
      refreshArchive: true,
      refreshTaskDetail: !closingModal && selectedTaskId === task.id,
    });
    if (task.archived && boardIdRef.current === task.boardId) {
      setUndoEntry({
        id: `undo-${Date.now()}-${Math.random().toString(36).slice(2, 8)}`,
        label: t('boardPage.archived', { value: task.taskKey || task.title }),
        kind: 'SINGLE_ARCHIVE',
        boardId: task.boardId,
        taskId: task.id,
        columnId: task.columnId,
        version: task.version,
      });
      if (closingModal) {
        closeTaskModal();
      }
    }
  };

  const handleLinksChanged = useCallback((affectedColumnIds: string[]) => {
    const columns = affectedColumnIds.filter(Boolean);
    if (columns.length === 0) return;
    const recentStomp = lastLinksStompRef.current;
    if (
      recentStomp
      && Date.now() - recentStomp.at < 1_000
      && columns.every((id) => recentStomp.columns.has(id))
    ) {
      return;
    }
    scheduleBoardSync({
      ...emptyBoardSyncScopes(),
      refreshColumns: new Set(columns),
    });
  }, [scheduleBoardSync]);

  const handleTaskSaved = (updated: TaskDetail) => {
    const current = boardRef.current;
    if (!current) return;
    const location = locateTask(current.columns, updated.id);
    if (!location || location.columnId !== updated.columnId) {
      const affected = new Set([location?.columnId, updated.columnId].filter((id): id is string => Boolean(id)));
      scheduleBoardSync({
        full: false,
        refreshColumns: affected,
        refreshTaskDetail: false,
        refreshComments: false,
      });
      return;
    }
    setBoard((value) => value ? {
      ...value,
      columns: value.columns.map((column) => ({
        ...column,
        tasks: column.tasks.map((task) => task.id === updated.id ? {
          ...task,
          title: updated.title,
          priority: updated.priority,
          assigneeId: updated.assigneeId,
          startDate: updated.startDate !== undefined ? updated.startDate : task.startDate,
          dueDate: updated.dueDate,
          statusCategory: updated.statusCategory,
          updatedAt: updated.updatedAt,
          labels: updated.labels ?? task.labels,
          issueType: updated.issueType ?? task.issueType,
          storyPoints: updated.storyPoints !== undefined ? updated.storyPoints : task.storyPoints,
          blockedByCount: updated.blockedByCount ?? task.blockedByCount,
          blocked: updated.blocked ?? task.blocked,
          checklistCompleted: updated.checklistCompleted ?? task.checklistCompleted,
          checklistTotal: updated.checklistTotal ?? task.checklistTotal,
        } : task),
      })),
    } : value);
    setScheduleRefreshVersion((version) => version + 1);
  };

  const handleChecklistProgressChange = useCallback((taskId: string, completed: number, total: number) => {
    setBoard((value) => value ? {
      ...value,
      columns: value.columns.map((column) => ({
        ...column,
        tasks: column.tasks.map((task) => task.id === taskId ? {
          ...task,
          checklistCompleted: completed,
          checklistTotal: total,
        } : task),
      })),
    } : value);
  }, []);

  const isAssignedToMeActive = Boolean(user?.id && assigneeFilter === user.id);

  // A background sync or a short reconnect must not lock the open task: disabling a focused input drops
  // what the user is typing. Task saves carry If-Match, so a stale save is rejected instead of overwriting.
  const taskDetailEditable = Boolean(board && !board.archived)
    && (connectionStatus === 'connected' || connectionStatus === 'reconnecting');

  // Unified contextual sync bar — only displayed when action or attention is needed
  const showUnifiedStatusBar = Boolean(
    board && (
      notice ||
      syncBlocked ||
      connectionStatus === 'offline' ||
      connectionStatus === 'error' ||
      connectionStatus === 'reconnecting'
    ),
  );

  const unifiedStatusTone =
    connectionStatus === 'error'
      ? 'border-rose-200/90 bg-rose-50/90 text-rose-900'
      : syncBlocked || connectionStatus === 'offline' || connectionStatus === 'reconnecting'
        ? 'border-amber-200/90 bg-amber-50/95 text-amber-950'
        : 'border-indigo-200/90 bg-indigo-50/90 text-indigo-950';

  const unifiedStatusMessage =
    notice ??
    (connectionStatus === 'offline'
      ? t('boardPage.networkConnectionLostShowingThe')
      : connectionStatus === 'error'
        ? t('boardPage.couldNotConnectToRealtime')
        : connectionStatus === 'reconnecting'
          ? t('boardPage.reconnectingRealtimeDataIsWaiting')
          : t('boardPage.syncingBoardData'));

  const editingColumn = columnModal && columnModal.mode === 'edit'
    ? board?.columns.find((column) => column.id === columnModal.columnId) ?? null
    : null;
  const canManageBoard = Boolean(board && !board.archived && !pending && connectionStatus !== 'offline');
  const firstColumnId = board?.columns[0]?.id ?? null;
  const isOtherModalOpen = Boolean(
    selectedTaskId
    || createTaskColumnId
    || createBoardOpen
    || aiBoardDraftOpen
    || boardSettingsOpen
    || columnModal
    || labelsOpen
    || customFieldsOpen
    || archiveDrawerBoardId,
  );

  useBoardShortcuts({
    enabled: Boolean(board),
    canCreateTask: Boolean(board && !board.archived && firstColumnId && connectionStatus !== 'offline'),
    helpOpen: shortcutsHelpOpen,
    isOtherModalOpen,
    onNewTask: () => {
      if (firstColumnId) {
        openCreateTaskModal(firstColumnId);
      }
    },
    onFocusSearch: () => {
      const input = boardSearchInputRef.current;
      if (input) {
        input.focus();
        input.select?.();
      }
    },
    onSwitchView: handleViewModeChange,
    onToggleHelp: toggleShortcutsHelpModal,
    onCloseHelp: closeShortcutsHelpModal,
  });

  return (
    <main className="min-h-screen overflow-x-clip bg-[var(--df-canvas)] text-[var(--df-ink)]">
      <BoardTopBar
        user={user}
        workspaces={workspaces}
        workspaceId={workspaceId}
        boards={boards}
        boardPages={boardPages}
        currentBoard={board ?? undefined}
        boardId={boardId}
        currentBoardArchived={board?.archived}
        connectionStatus={connectionStatus}
        syncBlocked={syncBlocked}
        onWorkspaceChange={handleWorkspaceChange}
        onBoardChange={(nextBoardId) => navigate(`/boards/${nextBoardId}`)}
        onRetrySync={() => scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true })}
        onRetryConnection={realtime.retry}
        onSignOut={signOut}
        onCreateBoard={workspaceId ? openCreateBoardModal : undefined}
        onCreateBoardWithAi={workspaceId ? openAiBoardDraftModal : undefined}
      />

      <div className="mx-auto max-w-[1600px] px-3 pb-24 pt-4 sm:px-6 sm:pt-5 lg:px-8">
        {error && (
          <div className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-rose-200 bg-rose-50 px-4 py-3 text-sm text-rose-900" role="alert">
            <div className="flex min-w-0 items-center gap-2.5">
              <AlertCircleIcon className="size-4 shrink-0 text-rose-600" />
              <span className="min-w-0">{error}</span>
            </div>
            <button
              type="button"
              className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-xl bg-white px-3 py-1.5 text-xs font-semibold text-rose-700 ring-1 ring-inset ring-rose-200 transition hover:bg-rose-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
              onClick={() => boardId ? void loadBoard(boardId) : window.location.reload()}
            >
              <RefreshIcon className="size-3.5" />
              <span>{t('common.reload')}</span>
            </button>
          </div>
        )}

        {actionWarning && (!actionWarning.boardId || actionWarning.boardId === boardId) && (
          <div
            className="mb-4 flex items-start justify-between gap-3 rounded-2xl border border-amber-200/90 bg-amber-50/95 px-4 py-3 text-sm text-amber-950"
            role="alert"
            data-testid="board-action-warning"
          >
            <div className="flex min-w-0 items-start gap-2.5">
              <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
              <span className="min-w-0 leading-5">{actionWarning.message}</span>
            </div>
            <button
              type="button"
              onClick={() => setActionWarning(null)}
              aria-label={t('board.dismissWarning')}
              className="grid size-8 shrink-0 place-items-center rounded-lg text-amber-800 transition hover:bg-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        )}

        {(deletedBoardName !== null || boardUnavailable) && (
          <div
            className="mb-4 flex items-start justify-between gap-3 rounded-2xl border border-amber-200/90 bg-amber-50/95 px-4 py-3 text-sm text-amber-950"
            role="status"
            data-testid={deletedBoardName !== null ? 'board-deleted-notice' : 'board-unavailable-notice'}
          >
            <div className="flex min-w-0 items-start gap-2.5">
              <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
              <span className="min-w-0 leading-5 [overflow-wrap:anywhere]">{deletedBoardName === null ? t('boardPage.theBoardNoLongerExists')
                : deletedBoardName ? t('boardPage.namedBoardWasDeleted', { name: deletedBoardName }) : t('boardPage.theBoardWasDeleted')}</span>
            </div>
            <button
              type="button"
              onClick={dismissBoardNotice}
              aria-label={t('board.dismissWarning')}
              className="grid size-8 shrink-0 place-items-center rounded-lg text-amber-800 transition hover:bg-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        )}

        {linkWarning && linkWarning.boardId === boardId && (
          <div
            className="mb-4 flex items-start justify-between gap-3 rounded-2xl border border-amber-200/90 bg-amber-50/95 px-4 py-3 text-sm text-amber-950"
            role="alert"
            data-testid="board-link-warning"
          >
            <div className="flex min-w-0 items-start gap-2.5">
              <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
              <span className="min-w-0 leading-5">{linkWarning.message}</span>
            </div>
            <button
              type="button"
              onClick={() => setLinkWarning(null)}
              aria-label={t('board.dismissWarning')}
              className="grid size-8 shrink-0 place-items-center rounded-lg text-amber-800 transition hover:bg-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
            >
              <XIcon className="size-4" />
            </button>
          </div>
        )}

        {/* Empty Workspace / Empty Board States with clear next steps */}
        {!boardId && !error && (
          loadingWorkspaces || loadingBoards ? (
            <div className="grid min-h-72 place-items-center rounded-2xl border border-slate-200/80 bg-white/80 p-8" role="status">
              <div className="flex items-center gap-2.5 text-sm font-medium text-slate-600">
                <LoadingSpinner className="size-5 text-indigo-600" />
                <span>{loadingWorkspaces ? t('boardPage.loadingWorkspaces') : t('boardPage.loadingBoards')}</span>
              </div>
            </div>
          ) : workspaces.length === 0 ? (
            <EmptyStatePanel
              icon={<LayoutGridIcon className="size-6" />}
              eyebrow="Workspace"
              title={t('boardPage.youAreNotInAny')}
              description={t('boardPage.createYourTeamSFirst')}
              actions={(
                <>
                  <Link
                    to="/workspaces/new"
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30"
                  >
                    <PlusIcon className="size-4" />
                    <span>{t('topbar.createWorkspaceMenu')}</span>
                  </Link>
                  <Link
                    to="/workspaces"
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/20"
                  >
                    <span>{t('boardPage.openWorkspaceManagement')}</span>
                  </Link>
                </>
              )}
            />
          ) : (
            <EmptyStatePanel
              icon={<KanbanIcon className="size-6" />}
              eyebrow={activeWorkspace ? `Workspace · ${activeWorkspace.name}` : 'Workspace'}
              title={t('boardPage.thisWorkspaceHasNoBoards')}
              description={(
                <>
                  {activeWorkspace && (
                    <span className="mb-2 inline-flex items-center gap-1.5">
                      <span>{t('boardPage.yourRole')}</span>
                      <RoleBadge role={activeWorkspace.role} />
                    </span>
                  )}
                  <span className="block">
                    {t('boardPage.createTheFirstBoardIn')}
                  </span>
                </>
              )}
              actions={(
                <>
                  <button
                    type="button"
                    onClick={() => openCreateBoardModal()}
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30"
                  >
                    <PlusIcon className="size-4" />
                    <span>{t('topbar.createBoardMenu')}</span>
                  </button>
                  <button
                    type="button"
                    onClick={() => openAiBoardDraftModal()}
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl border border-indigo-200 bg-indigo-50 px-4 py-2.5 text-sm font-semibold text-indigo-800 transition hover:border-indigo-300 hover:bg-indigo-100 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/20"
                  >
                    <SparklesIcon className="size-4" />
                    <span>{t('topbar.createBoardWithAiMenu')}</span>
                  </button>
                  <Link
                    to="/workspaces"
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/20"
                  >
                    <LayoutGridIcon className="size-4" />
                    <span>{t('boardPage.chooseAnotherWorkspace')}</span>
                  </Link>
                  <Link
                    to="/workspaces/new"
                    className="inline-flex min-h-11 items-center gap-2 rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/20"
                  >
                    <PlusIcon className="size-4" />
                    <span>{t('topbar.createWorkspaceMenu')}</span>
                  </Link>
                </>
              )}
            />
          )
        )}

        {/* Board Loading Skeleton */}
        {boardId && loading && !board && (
          <div className="space-y-4" role="status" aria-label={t('board.loadingBoard')}>
            <div className="h-16 animate-pulse rounded-2xl border border-slate-200/80 bg-white/80 motion-reduce:animate-none" />
            <div className="flex gap-4 overflow-hidden">
              {[0, 1, 2, 3].map((col) => (
                <div key={col} className="h-96 w-[316px] shrink-0 animate-pulse rounded-2xl border border-slate-200/80 bg-white/70 motion-reduce:animate-none" />
              ))}
            </div>
          </div>
        )}

        {board && (
          <>
            {boardMetrics && (
              <BoardProgress metrics={boardMetrics} expanded={insightsOpen} onToggle={() => setInsightsOpen((open) => !open)} />
            )}
            {/* Keep tools on their own row so long board names and the search field never collapse. */}
            <section className="mb-4 flex flex-col gap-3">
              <div className="flex min-w-0 flex-wrap items-center gap-1 sm:gap-3">
                <div className="min-w-0 basis-full sm:flex-1 sm:basis-52">
                  <h1 className="text-xl font-extrabold leading-tight tracking-tight sm:text-3xl">
                    {board.name}
                  </h1>
                  {board.description && <p className="mt-1 line-clamp-2 text-sm text-[var(--df-ink-muted)]">{board.description}</p>}
                </div>
                {board.archived && <Badge tone="warning"><ArchiveIcon className="size-3" />{t('common.archivedReadOnly')}</Badge>}
                {boardMetrics && boardMetrics.overdueCount > 0 && <Badge tone="danger">{t('board.overdueCount', { count: boardMetrics.overdueCount })}</Badge>}
                <BoardPresenceBar
                  key={`presence:${board.id}`}
                  boardId={board.id}
                  currentUserId={user?.id}
                  membersById={membersById}
                  connectionStatus={connectionStatus}
                  liveSnapshot={presenceSnapshot}
                  reconnectVersion={presenceReconnectVersion}
                />
                <button
                  type="button"
                  onClick={toggleShortcutsHelpModal}
                  title={t('board.shortcutsTitle')}
                  aria-label={t('board.shortcutsTitle')}
                  data-testid="board-shortcuts-trigger"
                  className="inline-flex min-h-10 items-center gap-1.5 rounded-lg px-2.5 text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                >
                  <kbd className="font-mono-code rounded border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-1.5 py-0.5 text-[11px] font-bold text-[var(--df-ink)]">?</kbd>
                  <span className="hidden xl:inline">{t('board.shortcuts')}</span>
                </button>
                <button ref={boardToolsButtonRef} type="button" aria-label={t('board.tools')} aria-expanded={toolsOpen} aria-controls="board-tools"
                  onClick={() => setToolsOpen((open) => !open)}
                  className="inline-flex min-h-10 items-center gap-2 rounded-lg px-3 text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] aria-expanded:bg-[var(--df-tint)] aria-expanded:text-[var(--df-brand)]">
                  <SettingsIcon className="size-4" /> <span className="hidden sm:inline">{t('board.tools')}</span>
                </button>
                {!board.archived && board.columns.length > 0 && (
                  <button type="button" aria-label={t('board.addTask')} disabled={!canManageBoard} onClick={() => openCreateTaskModal(board.columns[0].id)}
                    className="inline-flex min-h-10 items-center gap-2 rounded-lg bg-indigo-600 px-3 sm:px-4 text-sm font-bold text-white hover:bg-indigo-700 disabled:opacity-50">
                    <PlusIcon className="size-4" /> <span className="hidden sm:inline">{t('board.addTask')}</span>
                  </button>
                )}
              </div>
              {boardMetrics && (
                <div id="board-tools" hidden={!toolsOpen} className="rounded-xl border border-slate-200 bg-white text-xs">
                  <div className="flex flex-wrap items-center gap-x-3 gap-y-2 border-b border-slate-200 px-3 py-2">
                    <div className="mr-auto flex flex-wrap items-center gap-x-2 gap-y-1 text-slate-600"
                      title={t('board.completedTitle', { done: boardMetrics.doneCount, total: boardMetrics.totalLoaded })}>
                      <span className="h-1.5 w-16 overflow-hidden rounded-full bg-slate-100" aria-hidden="true">
                        <span className="block h-full rounded-full bg-emerald-500 transition-all"
                          style={{ width: `${boardMetrics.percent}%` }} />
                      </span>
                      <span><strong className="tabular-nums text-slate-900">{boardMetrics.doneCount}/{boardMetrics.totalLoaded}</strong> {t('board.completedSuffix')}</span>
                      <span className="hidden sm:inline">· {t('board.columnsAndTasks', { columns: board.columns.length, tasks: boardMetrics.totalLoaded })}</span>
                    </div>
                    {activeWorkspace && <RoleBadge role={activeWorkspace.role} className="xl:hidden" />}
                    <NotificationMuteMenu workspaceId={board.workspaceId} scope="BOARD" targetId={board.id} />
                  </div>
                  <div className="grid grid-cols-2 gap-1 p-1.5 sm:flex sm:flex-wrap sm:items-center">
                    <button
                      type="button"
                      onClick={() => setInsightsOpen((open) => !open)}
                      aria-expanded={insightsOpen}
                      aria-controls="board-insights-panel-region"
                      className={clsx(boardToolClass, insightsOpen && 'bg-indigo-50 text-indigo-700')}
                    >
                      <BarChartIcon className="size-4 shrink-0" />
                      <span>{t('board.insights')}</span>
                    </button>
                    <button type="button"
                      onClick={(event) => {
                        rememberModalTrigger(event.currentTarget);
                        setArchiveDrawerBoardId(board.id);
                      }}
                      className={boardToolClass}
                    >
                      <ArchiveIcon className="size-4 shrink-0" />
                      <span>{t('board.archivedCards')}</span>
                    </button>
                    <button
                      type="button"
                      onClick={() => setLabelsOpen(true)}
                      disabled={connectionStatus === 'offline'}
                      className={boardToolClass}
                      title={t('board.labelsTitle')}
                    >
                      <TagIcon className="size-4 shrink-0" />
                      <span>{t('board.labels')}</span>
                      {boardLabels.length > 0 && (
                        <span className="tabular-nums rounded-full bg-slate-100 px-1.5 text-[10px] font-bold text-slate-600">
                          {boardLabels.length}
                        </span>
                      )}
                    </button>
                    <button
                      type="button"
                      onClick={() => setCustomFieldsOpen(true)}
                      disabled={connectionStatus === 'offline'}
                      className={boardToolClass}
                      title={t('board.customFieldsTitle')}
                    >
                      <ListIcon className="size-4 shrink-0" />
                      <span>{t('board.customFields')}</span>
                    </button>
                    <BoardExportMenu
                      key={`export:${board.id}`}
                      boardId={board.id}
                      disabled={connectionStatus === 'offline'}
                    />
                    <button
                      type="button"
                      onClick={() => openBoardSettingsModal()}
                      disabled={connectionStatus === 'offline'}
                      className={boardToolClass}
                    >
                      <SettingsIcon className="size-4 shrink-0" />
                      <span>{t('board.settings')}</span>
                    </button>
                  </div>
                </div>
              )}
            </section>

            {insightsOpen && (
              <div id="board-insights-panel-region">
                <BoardInsightsPanel
                  boardId={board.id}
                  boardName={board.name}
                  membersById={membersById}
                  refreshVersion={insightsRefreshVersion}
                  onSelectTask={(taskId) => openTaskModal(taskId)}
                  onClose={() => setInsightsOpen(false)}
                />
              </div>
            )}

            {/* Compact Responsive Filter Toolbar */}
            <section
              className="mb-3 border-b border-[var(--df-border)] pb-2"
              aria-label={t('board.filters.ariaLabel')}
            >
              {/* Wrap on a narrow desktop row instead of squeezing: the filter cluster is wider than the row at
                  1024–1440, which collapsed the search box to 0px (same failure as the title header above). */}
              <div className="flex flex-col gap-2 lg:flex-row lg:flex-wrap lg:items-center">
                <BoardViewSwitcher value={viewMode} onChange={handleViewModeChange} />
                {/* Search and filters */}
                <div className="flex min-w-0 flex-1 items-center gap-2 lg:ml-auto lg:max-w-md lg:basis-[280px]">
                  <div className="relative min-w-0 flex-1">
                    <label className="sr-only" htmlFor="board-task-search">{t('board.filters.searchLabel')}</label>
                    <SearchIcon className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-slate-400" />
                    <input
                      ref={boardSearchInputRef}
                      id="board-task-search"
                      type="search"
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 py-2 pl-9 pr-8 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:bg-white focus:ring-4 focus:ring-indigo-500/15"
                      placeholder={t('board.filters.searchPlaceholder')}
                      value={filterText}
                      onChange={(event) => setFilterText(event.target.value)}
                    />
                    {filterText && (
                      <button
                        type="button"
                        onClick={() => setFilterText('')}
                        aria-label={t('board.filters.clearSearch')}
                        className="absolute right-1.5 top-1/2 grid size-7 -translate-y-1/2 place-items-center rounded-lg text-slate-400 hover:bg-slate-200/70 hover:text-slate-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      >
                        <XIcon className="size-3.5" />
                      </button>
                    )}
                  </div>

                  {/* Mobile collapsible filters button */}
                  <button
                    type="button"
                    onClick={() => setFiltersOpen((open) => !open)}
                    aria-expanded={filtersOpen}
                    aria-controls="board-secondary-filters"
                    className={clsx(
                      'inline-flex min-h-10 shrink-0 items-center gap-1.5 rounded-xl border px-3 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                      filtersOpen || assigneeFilter || priorityFilter || dueFilter || issueTypeFilter || blockedOnlyFilter || labelFilterIds.length > 0
                        ? 'border-indigo-300 bg-indigo-50 text-indigo-700'
                        : 'border-slate-200 bg-slate-50 text-slate-700 hover:bg-slate-100',
                    )}
                  >
                    <FilterIcon className="size-3.5" />
                    <span>{t('board.filters.mobileToggle')}</span>
                    {(assigneeFilter || priorityFilter || dueFilter || issueTypeFilter || blockedOnlyFilter || labelFilterIds.length > 0) && (
                      <span className="tabular-nums grid size-4 place-items-center rounded-full bg-indigo-600 text-[10px] font-bold text-white">
                        {[assigneeFilter, priorityFilter, dueFilter, issueTypeFilter, blockedOnlyFilter ? 'blocked' : '', labelFilterIds.length > 0 ? 'labels' : ''].filter(Boolean).length}
                      </span>
                    )}
                  </button>
                </div>

                {/* Extra filters expand on demand at every width */}
                <div
                  id="board-secondary-filters"
                  className={clsx(
                    'min-w-0 basis-full flex-wrap items-center gap-2 border-t border-slate-200',
                    filtersOpen ? 'grid grid-cols-1 pt-3 sm:grid-cols-2 md:flex' : 'hidden',
                  )}
                >
                  {user && (
                    <button
                      type="button"
                      aria-pressed={isAssignedToMeActive}
                      onClick={() => setAssigneeFilter(isAssignedToMeActive ? '' : user.id)}
                      className={clsx(
                        'inline-flex min-h-10 items-center justify-center gap-1.5 rounded-xl border px-3 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                        isAssignedToMeActive
                          ? 'border-indigo-300 bg-indigo-50 text-indigo-700'
                          : 'border-slate-200/90 bg-slate-50/80 text-slate-700 hover:border-slate-300 hover:bg-white',
                      )}
                    >
                      <UserIcon className="size-3.5" />
                      <span>{t('board.filters.assignedToMe')}</span>
                    </button>
                  )}

                  <label className="min-w-0">
                    <span className="sr-only">{t('board.filters.assigneeLabel')}</span>
                    <select
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15 md:w-48"
                      value={assigneeFilter}
                      onChange={(event) => setAssigneeFilter(event.target.value)}
                    >
                      <option value="">{t('board.filters.allAssignees')}</option>
                      <option value="unassigned">{t('board.filters.unassigned')}</option>
                      {assigneeFilterOptions.map((id) => {
                        const m = membersById.get(id);
                        const label = id === user?.id
                          ? `${m?.fullName ? t('boardList.me', { fullName: m.fullName }) : t('boardPage.assignedToMe')}`
                          : m?.fullName || t('boardList.member', { value: id.slice(0, 8) });
                        return <option key={id} value={id}>{label}</option>;
                      })}
                    </select>
                  </label>

                  <label className="min-w-0">
                    <span className="sr-only">{t('board.filters.priorityLabel')}</span>
                    <select
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15 md:w-40"
                      value={priorityFilter}
                      onChange={(event) => setPriorityFilter(event.target.value)}
                    >
                      <option value="">{t('board.filters.allPriorities')}</option>
                      {PRIORITIES.map((priority) => (
                        <option key={priority} value={priority}>{PRIORITY_LABEL[priority]}</option>
                      ))}
                    </select>
                  </label>

                  <label className="min-w-0">
                    <span className="sr-only">{t('board.filters.dueLabel')}</span>
                    <select
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15 md:w-44"
                      value={dueFilter}
                      onChange={(event) => setDueFilter(event.target.value as DueFilter)}
                    >
                      <option value="">{t('board.filters.allDue')}</option>
                      <option value="OVERDUE">{t('board.filters.dueOverdue')}</option>
                      <option value="TODAY">{t('board.filters.dueToday')}</option>
                      <option value="THIS_WEEK">{t('board.filters.dueThisWeek')}</option>
                    </select>
                  </label>

                  <label className="min-w-0">
                    <span className="sr-only">{t('board.filters.issueTypeLabel')}</span>
                    <select
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15 md:w-36"
                      value={issueTypeFilter}
                      onChange={(event) => setIssueTypeFilter(event.target.value as '' | TaskIssueType)}
                    >
                      <option value="">{t('board.filters.allIssueTypes')}</option>
                      {ISSUE_TYPES.map((type) => (
                        <option key={type} value={type}>{ISSUE_TYPE_FILTER_LABEL[type]}</option>
                      ))}
                    </select>
                  </label>

                  <button
                    type="button"
                    aria-pressed={blockedOnlyFilter}
                    onClick={() => setBlockedOnlyFilter((current) => !current)}
                    className={clsx(
                      'inline-flex min-h-10 items-center justify-center rounded-xl border px-3 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                      blockedOnlyFilter
                        ? 'border-rose-300 bg-rose-50 text-rose-700'
                        : 'border-slate-200/90 bg-slate-50/80 text-slate-700 hover:border-slate-300 hover:bg-white',
                    )}
                  >
                    {t('board.filters.blockedOnly')}
                  </button>

                  {boardLabels.length > 0 && (
                    <div className="flex min-w-0 flex-wrap items-center gap-1.5 md:basis-full" role="group" aria-label={t('board.filters.labelsGroup')}>
                      {boardLabels.map((label) => {
                        const selected = labelFilterIds.includes(label.id);
                        return (
                          <button
                            key={label.id}
                            type="button"
                            aria-pressed={selected}
                            onClick={() => setLabelFilterIds((current) => selected
                              ? current.filter((id) => id !== label.id)
                              : [...current, label.id])}
                            className={clsx(
                              'inline-flex min-h-8 max-w-[180px] items-center gap-1.5 rounded-full border px-2.5 text-[11px] font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                              selected
                                ? 'border-indigo-300 bg-indigo-50 text-indigo-800'
                                : 'border-slate-200/90 bg-slate-50/80 text-slate-700 hover:border-slate-300 hover:bg-white',
                            )}
                            title={label.name}
                          >
                            <span className="size-2 shrink-0 rounded-full" style={{ backgroundColor: label.color }} aria-hidden="true" />
                            <span className="truncate">{label.name}</span>
                          </button>
                        );
                      })}
                    </div>
                  )}
                  {labelsError && (
                    <span className="text-[11px] font-medium text-rose-700" role="alert">{labelsError}</span>
                  )}

                  {filtersActive && (
                    <button
                      type="button"
                      onClick={clearFilters}
                      className="inline-flex min-h-10 items-center justify-center gap-1 rounded-xl px-3 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                    >
                      <XIcon className="size-3.5" />
                      <span>{t('board.filters.clearAll', { count: activeFilterCount })}</span>
                    </button>
                  )}
                </div>
              </div>

              <div hidden={!filtersOpen}>
                <FilterPresetsBar
                  key={board.id}
                  presets={filterPresets}
                  loading={loadingPresets}
                  loadError={presetsError}
                  currentFilters={filterState}
                  currentUserId={user?.id}
                  canManageBoardPresets={canManageBoardPresets}
                  disabled={board.archived || connectionStatus === 'offline'}
                  validLabelIds={labelsLoaded ? validLabelIdSet : undefined}
                  onApplyPreset={handleApplyFilterPreset}
                  onSavePreset={handleSaveFilterPreset}
                  onDeletePreset={handleDeleteFilterPreset}
                  onRetryLoad={() => setPresetsRefreshVersion((version) => version + 1)}
                />

              </div>
              {(filtersActive || (viewMode === 'kanban' && !allTasksComplete)) && (
                <div className="mt-2 flex flex-wrap items-center gap-x-4 gap-y-1 border-t border-slate-100 px-1 pt-2 text-[11px] font-medium">
                  {filtersActive && boardMetrics && (
                    <span className="text-indigo-700">
                      {t('boardPage.showing')}{' '}<strong className="tabular-nums">{boardMetrics.visibleCount}/{boardMetrics.totalLoaded}</strong>{' '}{t('boardPage.tasksMatchingTheFilters')}
                      {viewMode === 'kanban' ? t('boardPage.dragAndDropIsPaused') : '.'}
                    </span>
                  )}
                  {viewMode === 'kanban' && !allTasksComplete && (
                    <span className="text-amber-800">
                      {t('boardPage.someColumnsHaveNotLoaded')}
                    </span>
                  )}
                </div>
              )}
            </section>

            {/* Unified Contextual Sync / Offline / Retry Bar (zero duplicate banners) */}
            {showUnifiedStatusBar && (
              <div
                className={clsx(
                  'mb-3.5 flex flex-wrap items-center justify-between gap-2.5 rounded-xl border px-3.5 py-2.5 text-xs font-medium sm:mb-4 sm:text-sm',
                  unifiedStatusTone,
                )}
                role="status"
                aria-live="polite"
              >
                <div className="flex min-w-0 items-center gap-2">
                  {connectionStatus === 'error' ? (
                    <AlertCircleIcon className="size-4 shrink-0 text-rose-600" />
                  ) : syncBlocked || connectionStatus === 'offline' || connectionStatus === 'reconnecting' ? (
                    <AlertTriangleIcon className="size-4 shrink-0 text-amber-600" />
                  ) : (
                    <InfoIcon className="size-4 shrink-0 text-indigo-600" />
                  )}
                  <span className="min-w-0 leading-5">{unifiedStatusMessage}</span>
                </div>
                <div className="flex shrink-0 items-center gap-2">
                  {syncBlocked && connectionStatus === 'connected' && (
                    <button
                      type="button"
                      onClick={() => scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true })}
                      className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-white px-3 py-1 text-xs font-semibold text-amber-900 ring-1 ring-inset ring-amber-300/90 transition hover:bg-amber-100/70 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
                    >
                      <RefreshIcon className="size-3.5" />
                      <span>{t('board.retrySync')}</span>
                    </button>
                  )}
                  {(connectionStatus === 'error' || connectionStatus === 'offline') && (
                    <button
                      type="button"
                      onClick={realtime.retry}
                      className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-white px-3 py-1 text-xs font-semibold text-slate-900 ring-1 ring-inset ring-slate-300 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                    >
                      <RefreshIcon className="size-3.5" />
                      <span>{t('board.reconnect')}</span>
                    </button>
                  )}
                </div>
              </div>
            )}

            {/* Non-blocking Git/CI degraded-mode banner (never locks Kanban DnD or editing) */}
            {gitSummaries.error && (
              <div
                className="mb-3.5 flex flex-wrap items-center justify-between gap-2.5 rounded-xl border border-slate-200/90 bg-white px-3.5 py-2 text-xs text-slate-700 shadow-2xs sm:mb-4"
                role="status"
                aria-live="polite"
                data-testid="gitci-degraded-banner"
              >
                <div className="flex min-w-0 items-center gap-2">
                  <GitBranchIcon className="size-3.5 shrink-0 text-amber-600" />
                  <span className="min-w-0 leading-5">
                    {gitSummaries.error}
                    {gitSummaries.stale ? t('boardPage.keepingTheLatestGitCi') : ''}
                  </span>
                </div>
                <button
                  type="button"
                  disabled={gitSummaries.loading}
                  onClick={() => refreshAllGitSummaries(loadedBoardTaskIds)}
                  className="inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-lg bg-slate-50 px-2.5 py-1 text-xs font-semibold text-slate-700 ring-1 ring-inset ring-slate-200 transition hover:bg-indigo-50 hover:text-indigo-700 hover:ring-indigo-200 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
                >
                  <RefreshIcon className="size-3.5" />
                  <span>{t('boardPage.retryLoadingGitCi')}</span>
                </button>
              </div>
            )}

            {/* Screen-reader live region for healthy connection state & drag announcements */}
            <p className="sr-only" role="status" aria-live="polite">
              {connectionStatus === 'connected' && !syncBlocked ? t('boardPage.realtimeSyncIsActiveData') : ''}
            </p>

            {viewMode === 'list' && board.columns.length > 0 && (
              <BulkActionToolbar
                selectedCount={selectedTaskIds.size}
                columns={board.columns}
                members={workspaceMembers}
                busy={bulkBusy}
                disabled={board.archived || pending || syncBlocked || connectionStatus !== 'connected'}
                feedback={bulkFeedback}
                onExecute={(submission) => void handleExecuteBulkAction(submission)}
                onClearSelection={() => setSelectedTaskIds(new Set())}
                onDismissFeedback={() => setBulkFeedback(null)}
              />
            )}

            {board.columns.length === 0 ? (
              board.archived ? (
                <EmptyStatePanel
                  icon={<KanbanIcon className="size-6" />}
                  title={t('board.emptyNoColumnsTitle')}
                  description={t('board.emptyNoColumnsArchivedDesc')}
                />
              ) : (
                <EmptyStatePanel
                  icon={<KanbanIcon className="size-6" />}
                  title={t('board.emptyNoColumnsTitle')}
                  description={t('board.emptyNoColumnsDesc')}
                  actions={(
                    <>
                      <button
                        type="button"
                        onClick={() => openCreateColumnModal()}
                        disabled={seedingDefaultColumns || connectionStatus === 'offline'}
                        className="inline-flex min-h-11 items-center gap-2 rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white shadow-sm shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-60"
                      >
                        <PlusIcon className="size-4" />
                        <span>{t('board.createFirstColumn')}</span>
                      </button>
                      <button
                        type="button"
                        onClick={() => void seedDefaultColumns()}
                        disabled={seedingDefaultColumns || connectionStatus === 'offline'}
                        aria-busy={seedingDefaultColumns || undefined}
                        className="inline-flex min-h-11 items-center gap-2 rounded-xl border border-slate-300 bg-white px-4 py-2.5 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/20 disabled:cursor-not-allowed disabled:opacity-60"
                      >
                        {seedingDefaultColumns
                          ? <LoadingSpinner className="size-4 text-indigo-600" />
                          : <KanbanIcon className="size-4" />}
                        <span>{t('board.seedDefaultColumns')}</span>
                      </button>
                    </>
                  )}
                />
              )
            ) : viewMode === 'list' ? (
              <BoardListView
                request={request}
                gitSummariesByTaskId={gitSummaries.summariesByTaskId}
                columns={activeColumns}
                membersById={membersById}
                currentUserId={user?.id}
                selectedTaskIds={selectedTaskIds}
                selectionEnabled={!board.archived && !bulkBusy && connectionStatus !== 'offline'}
                filtersActive={filtersActive}
                now={filterNow}
                onToggleTaskSelection={handleToggleTaskSelection}
                onToggleSelectAllVisible={handleToggleSelectAllVisible}
                onOpenTask={openTaskModal}
                onClearFilters={clearFilters}
                onRetryColumn={(columnId) => void loadColumn(columnId, generationRef.current)}
                onLoadMoreColumn={(columnId) => void loadColumn(columnId, generationRef.current, false)}
              />
            ) : viewMode === 'timeline' ? (
              <BoardTimelineView
                key={board.id}
                boardId={board.id}
                boardArchived={board.archived}
                canEdit={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected'}
                filters={filterState}
                membersById={membersById}
                refreshVersion={scheduleRefreshVersion}
                now={filterNow}
                onOpenTask={openTaskModal}
                onScheduleUpdated={handleTaskSaved}
                onClearFilters={clearFilters}
              />
            ) : viewMode === 'calendar' ? (
              <BoardCalendarView
                key={board.id}
                boardId={board.id}
                filters={filterState}
                membersById={membersById}
                refreshVersion={scheduleRefreshVersion}
                now={filterNow}
                onOpenTask={openTaskModal}
                onClearFilters={clearFilters}
              />
            ) : (
              /* Only the Kanban lane track scrolls horizontally when needed */
              <DragDropProvider<DragData> onDragStart={handleDragStart} onDragOver={onDragOver} onDragEnd={onDragEnd}>
                <div
                  className="@container/kanban devflow-scroll -mx-3 flex min-h-[60vh] snap-x snap-proximity items-stretch gap-3.5 overflow-x-auto px-3 pb-6 sm:mx-0 sm:gap-4 sm:px-0"
                  ref={kanbanRef}
                  aria-label="Kanban board"
                >
                  {activeColumns.map(({ visibleTasks, ...column }, columnIndex) => (
                    <BoardColumnView
                      key={column.id}
                      column={column}
                      visibleTasks={visibleTasks}
                      availableColumns={board.columns}
                      membersById={membersById}
                      gitSummariesByTaskId={gitSummaries.summariesByTaskId}
                      currentUserId={user?.id}
                      index={columnIndex}
                      activeFilters={filtersActive}
                      canReorder={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected'}
                      canMoveCards={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected' && !filtersActive && column.complete}
                      canManage={canManageBoard}
                      onAddTask={(columnId) => openCreateTaskModal(columnId)}
                      onEditColumn={(targetColumn) => openEditColumnModal(targetColumn.id)}
                      onMoveTask={moveTaskFromMenu}
                      onOpenTask={openTaskModal}
                      onClearFilters={clearFilters}
                      onRetry={() => void loadColumn(column.id, generationRef.current)}
                      onLoadMore={() => void loadColumn(column.id, generationRef.current, false)}
                    />
                  ))}
                  {!board.archived && (
                    <button
                      type="button"
                      onClick={() => openCreateColumnModal()}
                      disabled={pending || connectionStatus === 'offline'}
                      className="flex min-h-14 w-[min(86vw,300px)] shrink-0 snap-start items-center justify-center gap-2 rounded-2xl border-2 border-dashed border-slate-300/90 bg-white/60 px-4 py-3 text-sm font-semibold text-slate-600 transition hover:border-indigo-400 hover:bg-white hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50 sm:w-[280px]"
                    >
                      <PlusIcon className="size-4" />
                      <span>{t('board.addColumn')}</span>
                    </button>
                  )}
                </div>
              </DragDropProvider>
            )}

            {undoEntry && undoEntry.boardId === board.id && (
              <UndoToast
                key={undoEntry.id}
                item={undoEntry}
                undoing={undoing}
                onUndo={(toastItem) => void handleUndoAction(toastItem)}
                onDismiss={handleDismissUndo}
              />
            )}

            <p className="sr-only" aria-live="assertive">
              {activeDragName ? t('boardPage.moving', { activeDragName }) : notice ?? ''}
            </p>

            {archiveDrawerBoardId === board.id && (
              <ArchivedCardsDrawer
                key={board.id}
                boardId={board.id}
                request={request}
                refreshVersion={archiveRefreshVersion}
                canRestore={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected'}
                onChanged={handleArchiveChanged}
                onClose={() => {
                  setArchiveDrawerBoardId(null);
                  restoreModalReturnFocus();
                }}
                onOpenCard={(taskId) => {
                  setArchiveDrawerBoardId(null);
                  setSelectedTaskDeleted(false);
                  setSelectedTaskId(taskId);
                }}
              />
            )}

            {selectedTaskId && (
              <Suspense
                fallback={(
                  <div className="fixed inset-0 z-50 grid place-items-center bg-slate-950/45 p-4 backdrop-blur-xs" role="status">
                    <div className="inline-flex items-center gap-2.5 rounded-2xl bg-white px-5 py-3.5 text-sm font-medium text-slate-700 shadow-xl">
                      <LoadingSpinner className="size-4 text-indigo-600" />
                      <span>{t('board.loadingTaskDetail')}</span>
                    </div>
                  </div>
                )}
              >
                <TaskDetailModal
                  key={`${board.id}:${selectedTaskId}`}
                  taskId={selectedTaskId}
                  workspaceId={board.workspaceId}
                  canEdit={taskDetailEditable}
                  boardTasks={boardTasksForLinks}
                  detailRefreshVersion={taskDetailRefreshVersion}
                  commentsRefreshVersion={commentsRefreshVersion}
                  checklistRefreshVersion={checklistRefreshVersion}
                  attachmentsRefreshVersion={attachmentsRefreshVersion}
                  gitActivityRefreshVersion={gitActivityRefreshVersion}
                  labelCatalogRefreshVersion={labelsRefreshVersion}
                  linksRefreshVersion={linksRefreshVersion}
                  remoteDeleted={selectedTaskDeleted}
                  workspaceRole={activeWorkspace?.role}
                  onArchiveChanged={handleArchiveChanged}
                  onSelectTask={(nextTaskId) => {
                    setSelectedTaskDeleted(false);
                    setSelectedTaskId(nextTaskId);
                  }}
                  onLinksChanged={handleLinksChanged}
                  onChecklistProgressChange={handleChecklistProgressChange}
                  onClose={closeTaskModal}
                  onSaved={handleTaskSaved}
                  onDeleted={handleTaskDeleted}
                />
              </Suspense>
            )}

            {boardSettingsOpen && (
              <BoardSettingsModal
                key={board.id}
                board={board}
                onClose={closeBoardSettingsModal}
                onUpdated={handleBoardUpdated}
                onDeleted={handleBoardDeleted}
                onDeletePending={(pending) => { deletePendingRef.current = pending; }}
              />
            )}

            {labelsOpen && (
              <BoardLabelsModal
                key={`labels:${board.id}`}
                boardId={board.id}
                canEdit={!board.archived && connectionStatus !== 'offline'}
                onClose={() => setLabelsOpen(false)}
                onChanged={() => {
                  setLabelsRefreshVersion((version) => version + 1);
                  scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
                }}
              />
            )}

            {customFieldsOpen && (
              <BoardCustomFieldsModal
                key={`custom-fields:${board.id}`}
                boardId={board.id}
                isAdminOrOwner={canManageBoardPresets}
                canManage={canManageBoardPresets && !board.archived && connectionStatus !== 'offline'}
                onClose={() => setCustomFieldsOpen(false)}
                onChanged={() => {
                  setTaskDetailRefreshVersion((version) => version + 1);
                }}
              />
            )}

            {columnModal?.mode === 'create' && (
              <ColumnModal
                mode="create"
                boardId={board.id}
                onClose={closeColumnModal}
                onSaved={handleColumnSaved}
              />
            )}

            {columnModal?.mode === 'edit' && editingColumn && (
              <ColumnModal
                key={editingColumn.id}
                mode="edit"
                column={editingColumn}
                onClose={closeColumnModal}
                onSaved={handleColumnSaved}
                onDeleted={handleColumnDeleted}
              />
            )}

            {createTaskColumnId && board.columns.length > 0 && (
              <CreateTaskModal
                key={`${board.id}:${createTaskColumnId}`}
                columns={board.columns}
                initialColumnId={createTaskColumnId}
                workspaceMembers={workspaceMembers}
                onClose={closeCreateTaskModal}
                onCreated={handleTaskCreated}
              />
            )}

            {shortcutsHelpOpen && (
              <KeyboardShortcutsHelpModal onClose={closeShortcutsHelpModal} />
            )}
          </>
        )}

        {createBoardOpen && workspaceId && (
          <CreateBoardModal
            workspaceId={workspaceId}
            workspaceName={activeWorkspace?.name ?? 'Workspace'}
            onClose={closeCreateBoardModal}
            onCreated={handleBoardCreated}
          />
        )}

        {aiBoardDraftOpen && workspaceId && (
          <AiBoardDraftModal
            workspaceId={workspaceId}
            workspaceName={activeWorkspace?.name ?? 'Workspace'}
            onClose={closeAiBoardDraftModal}
            onCreated={(created) => handleBoardCreated(created)}
          />
        )}
      </div>
    </main>
  );
}
