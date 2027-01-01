import { lazy, Suspense, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { createPortal, flushSync } from 'react-dom';
import { DragDropProvider } from '@dnd-kit/react';
import type { DragDropManager, DragEndEvent, DragOverEvent, DragStartEvent } from '@dnd-kit/react';
import { isSortable } from '@dnd-kit/react/sortable';
import clsx from 'clsx';
import { deletedBoardFor, forgetDeletedBoard, isBoardUnavailableFor, rememberDeletedBoard, rememberUnavailableBoard, showDeletedBoardOn } from '../board/deletedBoardNotice';
import { isOverBoard } from '../board/dropPoint';
import { dragPlugins } from '../board/cardSensors';
import { onlyFinger } from '../board/oneFinger';
import { ownSlot, spokenPlace, useCardDrag, type CardSlot } from '../board/useCardDrag';
import { applyColumnOrder, locateTask, moveTaskBefore, reorderColumnById } from '../board/mutations';
import {
  createBoardFilterPreset,
  createColumn,
  deleteBoardFilterPreset,
  executeBoardBulkAction,
  getBoard,
  getTaskDetail,
  listArchivedCards,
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
import { restoreMovedTasks } from '../board/restoreMovedTasks';
import { orderAround } from '../board/taskOrder';
import { readWorkspacePreference, writeWorkspacePreference } from '../board/workspacePreference';
import { pickEntryBoard } from '../board/workspaceDefaultBoard';
import { useBoardGitSummaries } from '../hooks/useBoardGitSummaries';
import { useBoardRiskLabels } from '../hooks/useBoardRiskLabels';
import { useBoardShortcuts } from '../hooks/useBoardShortcuts';
import { useBoardSync, type BoardConnectionStatus } from '../hooks/useBoardSync';
import { useStableT } from '../utils/useStableT';
import { ArchivedCardsDrawer } from '../components/board/ArchivedCardsDrawer';
import { BoardCalendarView } from '../components/board/BoardCalendarView';
import { BoardColumnView } from '../components/board/BoardColumnView';
import { BoardCustomFieldsModal } from '../components/board/BoardCustomFieldsModal';
import { BoardExportMenu } from '../components/board/BoardExportMenu';
import { BoardInsightsPanel } from '../components/board/BoardInsightsPanel';
import { BoardPeople } from '../components/board/BoardPeople';
import { BoardPresenceBar } from '../components/board/BoardPresenceBar';
import { NotificationMuteMenu } from '../components/notification/NotificationMuteMenu';
import { BoardLabelsModal } from '../components/board/BoardLabelsModal';
import { BoardListView } from '../components/board/BoardListView';
import { BoardSettingsModal } from '../components/board/BoardSettingsModal';
import { BoardTimelineView } from '../components/board/BoardTimelineView';
import { BoardViewSwitcher } from '../components/board/BoardViewSwitcher';
import { BulkActionToolbar, MAX_BULK_SELECTION, type BulkActionSubmission } from '../components/board/BulkActionToolbar';
import { ColumnModal } from '../components/board/ColumnModal';
import { useAssistantStore } from '../stores/assistantStore';
import { AiBoardDraftModal } from '../components/board/AiBoardDraftModal';
import { CreateBoardModal } from '../components/board/CreateBoardModal';
import { CreateTaskModal } from '../components/board/CreateTaskModal';
import { FilterPresetsBar } from '../components/board/FilterPresetsBar';
import { ToolDialog } from '../components/board/ToolDialog';
import { KeyboardShortcutsHelpModal } from '../components/board/KeyboardShortcutsHelpModal';
import { UndoToast, type UndoToastItem } from '../components/board/UndoToast';
import { PageActionsContext } from '../components/layout/shellSlots';
import { BoardTopBar } from '../components/layout/BoardTopBar';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  ArchiveIcon,
  CalendarIcon,
  GanttChartIcon,
  GitBranchIcon,
  InfoIcon,
  KanbanIcon,
  KeyboardIcon,
  LayoutGridIcon,
  PlusIcon,
  RefreshIcon,
  SearchIcon,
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
  ISSUE_TYPE_KEY,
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
import { DEFAULT_KANBAN_COLUMNS, boardCrudErrorMessage, resolveTaskAssigneeIds } from '../board/boardValidation';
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
import { useAskStore } from '../stores/askStore';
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

const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const VIEW_TITLE = { list: 'boardViews.list', timeline: 'boardViews.timeline', calendar: 'boardViews.calendar' } as const;
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];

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

function boardViewFromParam(value: string | null): BoardViewMode | null {
  return value === 'kanban' || value === 'list' || value === 'timeline' || value === 'calendar' ? value : null;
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
  const pageActions = useContext(PageActionsContext);
  const { planning, openPlanner } = useAssistantStore();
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
  const kanbanRef = useRef<HTMLDivElement>(null);
  const releaseWatchRef = useRef<AbortController | null>(null);
  useEffect(() => () => releaseWatchRef.current?.abort(), []);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [filterText, setFilterText] = useState('');
  const [assigneeFilter, setAssigneeFilter] = useState('');
  const [priorityFilter, setPriorityFilter] = useState('');
  const [labelFilterIds, setLabelFilterIds] = useState<string[]>([]);
  const [dueFilter, setDueFilter] = useState<DueFilter>('');
  const [issueTypeFilter, setIssueTypeFilter] = useState<'' | TaskIssueType>('');
  const [blockedOnlyFilter, setBlockedOnlyFilter] = useState(false);
  // The address names the view, so the sidebar, a shared link and Back all lead to it.
  const viewMode = boardViewFromParam(searchParams.get('view')) ?? initialView;
  // Going on to another board stays in the view that is open.
  const viewQueryRef = useRef('');
  viewQueryRef.current = viewMode === initialView ? '' : `?view=${viewMode}`;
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
  const [activeUserIds, setActiveUserIds] = useState<readonly string[]>([]);
  const [archivedCount, setArchivedCount] = useState<number | null>(null);
  const [presenceReconnectVersion, setPresenceReconnectVersion] = useState(0);
  const boardToolsButtonRef = useRef<HTMLButtonElement>(null);
  const boardSearchInputRef = useRef<HTMLInputElement>(null);
  const [filterNow, setFilterNow] = useState(() => new Date());
  const [filtersOpen, setFiltersOpen] = useState(false);
  const [pending, setPending] = useState(false);
  const [syncBlocked, setSyncBlocked] = useState(false);
  const [syncNotice, setNotice] = useState<string | null>(null);
  /** The notice of a save or sync that goes well. It is read out, but opens no bar that would push the board down. */
  const [progressNotice, setProgressNotice] = useState<string | null>(null);
  const reportProgress = useCallback((message: string) => {
    setNotice(message);
    setProgressNotice(message);
  }, []);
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
  /** What a screen reader says about a drag. The count makes a repeated text a new one, so that it is read again. */
  const [dragSpeech, setDragSpeech] = useState({ text: '', count: 0 });
  const say = (text: string) => setDragSpeech((last) => ({ text, count: last.count + 1 }));
  /** Why the last move of a card or a column was refused. It stays until the next move. */
  const [moveRefusal, setMoveRefusal] = useState<{ boardId: string; message: string } | null>(null);
  const [loadingBoards, setLoadingBoards] = useState(false);
  const [selectedTaskId, setSelectedTaskId] = useState<string | null>(null);
  const [taskOrder, setTaskOrder] = useState<string[]>([]);
  const listOrderRef = useRef<string[]>([]);
  /** The task that the address named and that is open because of it. */
  const linkedTaskRef = useRef<string | null>(null);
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
  const insightsButtonRef = useRef<HTMLButtonElement>(null);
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

  const displayColumns = useMemo(() => board?.columns ?? [], [board?.columns]);
  const cardDrag = useCardDrag(
    kanbanRef,
    displayColumns,
    () => activeDragRef.current && !dragInvalidatedRef.current && !syncBlockedRef.current && connectionStatusRef.current === 'connected',
    (taskId, slot) => say(cardPlace(taskId, slot)),
  );
  const returnDraggedCard = cardDrag.release;
  const askFilter = useAskStore((state) => state.filter);
  const askResult = askFilter && askFilter.boardId === boardId ? askFilter : null;
  // Leaving the board drops the filter of a question.
  useEffect(() => () => useAskStore.getState().clearFilter(), [boardId]);
  const filterState = useMemo(() => ({
    onlyTaskIds: askResult?.taskIds ?? null,
    text: filterText,
    assigneeId: assigneeFilter,
    priority: priorityFilter as TaskPriority | '',
    labelIds: labelFilterIds,
    due: dueFilter,
    issueType: issueTypeFilter,
    blockedOnly: blockedOnlyFilter,
  }), [askResult, assigneeFilter, blockedOnlyFilter, dueFilter, filterText, issueTypeFilter, labelFilterIds, priorityFilter]);
  const activeFilterCount = countActiveFilters(filterState);
  const filtersActive = activeFilterCount > 0;
  const allTasksComplete = Boolean(board?.columns.every((column) => column.complete));
  // A sync ends before React has applied its columns, or while others still load, so it can see too few tasks.
  // The note about missing tasks therefore depends on what the board holds now.
  const missingTasksNotice = t('boardPage.theBoardHasNotLoaded', { maxPagesPerColumn: MAX_PAGES_PER_COLUMN });
  const notice = syncNotice === missingTasksNotice && (allTasksComplete || board?.columns.some((column) => column.loading)) ? null : syncNotice;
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
    () => [...new Set((board?.columns ?? []).flatMap((column) => column.tasks.flatMap(resolveTaskAssigneeIds)))].sort(),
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
      next.delete('tab');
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
      // Links without a workspace, such as those of the sidebar on the notifications page, lead back to the last one.
      const lastWorkspaceId = readWorkspacePreference(user?.id);
      const preferred = result.find((workspace) => workspace.id === requestedWorkspaceId)
        ?? result.find((workspace) => workspace.id === lastWorkspaceId) ?? result[0];
      if (!boardId && preferred) setWorkspaceId(preferred.id);
    }).catch((reason: unknown) => {
      if (active) setError(errorMessage(reason, t));
    }).finally(() => {
      if (active) setLoadingWorkspaces(false);
    });
    return () => { active = false; };
  }, [boardId, request, requestedWorkspaceId, sessionGeneration, t, user?.id]);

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
    writeWorkspacePreference(user?.id, workspaceId);
  }, [user?.id, workspaceId]);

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
      linkedTaskRef.current = null;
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
      linkedTaskRef.current = detail.id;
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
          navigate(`/boards/${entry.id}${viewQueryRef.current}`, { replace: true });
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
      returnDraggedCard();
    }
    setSyncBlocked(true);
    syncBlockedRef.current = true;
    if (connectionStatusRef.current !== 'connected') return;
    reportProgress(t('boardPage.syncingNewData'));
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
        let incompleteSnapshot = false;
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
              incompleteSnapshot = true;
              if (scopes.full || scopes.refreshColumns.size > 0) {
                setScheduleRefreshVersion((version) => version + 1);
              }
            } else if (scopes.full || scopes.refreshColumns.size > 0) {
              incompleteSnapshot = false;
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
          const boardIncomplete = incompleteSnapshot || Boolean(boardRef.current?.columns.some((column) => !column.complete));
          setNotice(boardIncomplete ? missingTasksNotice : null);
        }
      })();
    }, wait);
  }, [boardId, missingTasksNotice, navigate, reconcileBoardSnapshot, reportProgress, request, returnDraggedCard, t, userId]);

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
    setActiveUserIds([]);
    setArchivedCount(null);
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

  useEffect(() => {
    if (!authReady || !user || !boardId) return undefined;
    const controller = new AbortController();
    // Only the number on the button; the drawer reads and explains its own errors.
    listArchivedCards(request, boardId, 0, controller.signal)
      .then((page) => { if (!controller.signal.aborted) setArchivedCount(page?.totalElements ?? null); })
      .catch(() => { if (!controller.signal.aborted) setArchivedCount(null); });
    return () => controller.abort();
  }, [archiveRefreshVersion, authReady, boardId, request, sessionGeneration, user]);

  const refuseMove = (message: string) => { if (boardIdRef.current) setMoveRefusal({ boardId: boardIdRef.current, message }); };

  /** "Doing, position 2 of 4" */
  function cardPlace(taskId: string, slot: CardSlot | null): string {
    const place = slot && spokenPlace(displayColumns, taskId, slot);
    return place ? t('boardPage.dragPlace', place) : '';
  }
  const cardLabel = (taskId: string) => displayColumns.flatMap((column) => column.tasks).find((task) => task.id === taskId)?.taskKey ?? t('boardPage.task');
  const columnPlace = (index: number) => t('boardPage.dragColumnPlace', { position: index + 1, total: displayColumns.length });

  const finishTaskMove = async (taskId: string, original: BoardColumn[], draft: BoardColumn[]) => {
    setMoveRefusal(null);
    if (dragInvalidatedRef.current || syncBlockedRef.current || connectionStatusRef.current !== 'connected') {
      activeDragRef.current = false;
      dragInvalidatedRef.current = false;
      refuseMove(t('boardPage.theBoardJustChangedOr'));
      return;
    }
    const position = locateTask(draft, taskId);
    const previous = locateTask(original, taskId);
    if (!position || !previous || (position.columnId === previous.columnId && position.index === previous.index)) {
      activeDragRef.current = false;
      return;
    }
    const fromColumn = original.find((column) => column.id === previous.columnId);
    const toColumn = draft.find((column) => column.id === position.columnId);
    if (!fromColumn?.complete || !toColumn?.complete) {
      activeDragRef.current = false;
      refuseMove(t('boardPage.loadAllTasksInBoth'));
      return;
    }

    const generation = generationRef.current;
    const startingEventRevision = eventRevisionRef.current;
    const optimistic = draft.map((column) => ({ ...column, loading: false }));
    setBoard((current) => current ? { ...current, columns: optimistic } : current);
    setPending(true);
    reportProgress(t('boardPage.savingPosition'));
    let committed = false;
    try {
      await moveTask(request, taskId, position.columnId, position.index);
      committed = true;
      if (generation === generationRef.current) {
        scheduleBoardSync({ full: false, refreshColumns: new Set([previous.columnId, position.columnId]), refreshTaskDetail: false, refreshComments: false });
        reportProgress(t('boardPage.positionSavedSyncingTheBoard'));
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
        refuseMove(errorMessage(reason, t));
      } else if (generation === generationRef.current) {
        // Refused for certain, but the board changed meanwhile: the sync puts the card where it belongs.
        if (!uncertain) refuseMove(errorMessage(reason, t));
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
    const slot = cardDrag.finish();
    const source = event.operation.source;
    const sourceData = source?.data as DragData | undefined;
    const heldTaskId = sourceData?.kind === 'task' ? sourceData.taskId : undefined;
    const heldColumn = sourceData?.kind === 'column' ? displayColumns.findIndex((column) => column.id === sourceData.columnId) : -1;
    const back = () => {
      if (heldTaskId) say(t('boardPage.dragReturned', { name: cardLabel(heldTaskId), place: cardPlace(heldTaskId, ownSlot(displayColumns, heldTaskId)) }));
      else if (heldColumn >= 0) say(t('boardPage.dragReturned', { name: displayColumns[heldColumn].name, place: columnPlace(heldColumn) }));
    };
    if (dragInvalidatedRef.current) {
      dragInvalidatedRef.current = false;
      back();
      if (!event.canceled) refuseMove(t('boardPage.theBoardJustChangedOr'));
      return;
    }
    if (!source || !sourceData || event.canceled) {
      back();
      return;
    }
    if (sourceData.kind === 'task' && sourceData.taskId) {
      const original = board?.columns ?? [];
      const draft = slot ? moveTaskBefore(original, sourceData.taskId, slot.columnId, slot.beforeTaskId) : original;
      const { taskId } = sourceData;
      if (slot) say(t('boardPage.dragDropped', { name: cardLabel(taskId), place: cardPlace(taskId, slot) }));
      else back();
      void finishTaskMove(taskId, original, draft);
      return;
    }
    if (sourceData.kind === 'column' && board && isSortable(source)) {
      const original = board.columns;
      // OptimisticSortingPlugin reorders the DOM while dragging, so on drop the target is usually the
      // source column itself. The sortable indexes carry the real start and drop positions.
      const targetColumnId = original[source.index]?.id;
      if (source.initialIndex === source.index || !targetColumnId) return back();
      const draft = reorderColumnById(original, sourceData.columnId, targetColumnId);
      if (draft === original) return back();
      say(t('boardPage.dragDropped', { name: original[heldColumn]?.name ?? t('boardList.column'), place: columnPlace(source.index) }));
      const toPosition = draft.findIndex((column) => column.id === sourceData.columnId);
      const generation = generationRef.current;
      setBoard((current) => current ? { ...current, columns: draft } : current);
      setPending(true);
      const startingEventRevision = eventRevisionRef.current;
      reportProgress(t('boardPage.savingColumnOrder'));
      void reorderColumn(request, sourceData.columnId, toPosition).then((response: ColumnResponse[]) => {
        if (generation !== generationRef.current) return;
        if (eventRevisionRef.current === startingEventRevision) {
          setBoard((current) => current ? { ...current, columns: applyColumnOrder(current.columns, response) } : current);
        }
        scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
        reportProgress(t('boardPage.columnOrderSavedSyncingThe'));
      }).catch(async (reason: unknown) => {
        if (generation !== generationRef.current) return;
        if (reason instanceof ApiError && !reason.uncertain && eventRevisionRef.current === startingEventRevision) setBoard((current) => current ? { ...current, columns: original } : current);
        if (reason instanceof ApiError && !reason.uncertain) refuseMove(errorMessage(reason, t));
        else setNotice(errorMessage(reason, t));
        scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
      }).finally(() => { if (generation === generationRef.current) setPending(false); });
    }
  };

  // At once, so the block is gone and the card stands in its place in the frame in which the library lets go of the card.
  const endDrag = (event: DragEndEvent) => flushSync(() => onDragEnd(event));

  const handleDragStart = (event: DragStartEvent, manager: DragDropManager) => {
    // Decided at the release itself: the library handles moves once per frame and keeps its last target.
    // It listens on the document, so this runs first, and a canceled drag puts cards and columns back.
    releaseWatchRef.current?.abort();
    const watch = new AbortController();
    releaseWatchRef.current = watch;
    setMoveRefusal(null);
    onlyFinger(event.operation.activatorEvent, watch.signal);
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
      say(t('boardPage.dragLifted', { name: cardLabel(source.taskId), place: cardPlace(source.taskId, ownSlot(displayColumns, source.taskId)) }));
      cardDrag.start(source.taskId, manager, event.operation.activatorEvent);
    } else if (source?.kind === 'column') {
      const index = displayColumns.findIndex((column) => column.id === source.columnId);
      if (index >= 0) say(t('boardPage.dragLifted', { name: displayColumns[index].name, place: columnPlace(index) }));
    }
  };

  // Cards tell their steps themselves. Columns are moved by the library, which reports the column that was passed.
  const handleDragOver = (event: DragOverEvent) => {
    const { source, target } = event.operation;
    if (!activeDragRef.current || !isSortable(source) || !isSortable(target) || source.id === target.id) return;
    say(columnPlace(target.index));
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

  // Only a task that the board has loaded can be moved from its detail.
  const detailColumns = selectedTaskId && board && locateTask(board.columns, selectedTaskId) ? board.columns : [];
  const moveTaskFromDetail = async (taskId: string, destinationColumnId: string) => {
    if (!board) return;
    await finishTaskMove(taskId, board.columns, moveTaskBefore(board.columns, taskId, destinationColumnId));
    setTaskDetailRefreshVersion((version) => version + 1);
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

  const openTaskModal = useCallback((taskId: string, trigger?: HTMLElement | null, order: string[] = []) => {
    rememberModalTrigger(trigger);
    setTaskOrder(order);
    setSelectedTaskDeleted(false);
    setSelectedTaskId(taskId);
  }, [rememberModalTrigger]);

  const closeTaskModal = useCallback(() => {
    setSelectedTaskId(null);
    clearTaskParam();
    restoreModalReturnFocus();
  }, [clearTaskParam, restoreModalReturnFocus]);

  // The Back button takes the task out of the address, so the task that came from there closes.
  useEffect(() => {
    const linked = linkedTaskRef.current;
    if (taskParam || !linked) return;
    linkedTaskRef.current = null;
    if (selectedTaskIdRef.current === linked) closeTaskModal();
  }, [closeTaskModal, taskParam]);

  const followListOrder = useCallback((order: string[]) => {
    listOrderRef.current = order;
    // An empty order means that the task was not opened from the list, so there is nothing to step through.
    setTaskOrder((current) => current.length === 0 ? current : orderAround(current, order, selectedTaskIdRef.current));
  }, []);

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

  const riskRevision = useMemo(() => {
    const tasks = (board?.columns ?? []).flatMap((column) => column.tasks.map((task) =>
      `${task.id}:${task.statusCategory}:${task.priority}:${task.dueDate ?? ''}:${task.storyPoints ?? ''}:${task.blocked ? 1 : 0}:${task.blockedByCount ?? 0}:${task.updatedAt}`));
    const git = [...gitSummaries.summariesByTaskId.values()].map((summary) =>
      `${summary.taskId}:${summary.ci?.status ?? ''}:${summary.ci?.staleForLatestCommit ? 1 : 0}`);
    return `${tasks.join('|')}#${git.join('|')}`;
  }, [board?.columns, gitSummaries.summariesByTaskId]);
  const riskLabelsByTaskId = useBoardRiskLabels({
    request,
    workspaceId,
    boardId,
    sessionGeneration,
    enabled: authReady && Boolean(user) && loadedBoardId === boardId && !initialColumnsStillLoading,
    revision: riskRevision,
  });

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

  const undatedTasks = useMemo(
    () => activeColumns.flatMap((column) => column.visibleTasks.filter((task) => !task.dueDate)),
    [activeColumns],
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
    useAskStore.getState().clearFilter();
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
    setSearchParams((current) => {
      const next = new URLSearchParams(current);
      if (nextView === initialView) next.delete('view');
      else next.set('view', nextView);
      return next;
    });
  }, [initialView, setSearchParams]);

  useEffect(() => {
    if (viewMode === 'list') return;
    setSelectedTaskIds(new Set());
    setBulkFeedback(null);
  }, [viewMode]);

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
          for (const item of ordered) affected.add(item.fromColumnId);
          const { totalCount, succeededCount, failedCount, ordered: inOrder } =
            await restoreMovedTasks(request, targetBoardId, ordered, controller.signal);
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
          } else if (!inOrder) {
            setActionWarning({ boardId: targetBoardId, message: t('boardPage.moveUndoneOutOfOrder') });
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
      ((notice || syncBlocked) && (notice === null || notice !== progressNotice)) ||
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
  const boardWritable = Boolean(board && !board.archived && connectionStatus !== 'offline');
  const canManageBoard = boardWritable && !pending;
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

  const searchField = (
    <div className={clsx('flex min-w-0 items-center gap-2', viewMode === 'timeline' || viewMode === 'calendar' ? 'flex-1 sm:flex-none' : 'w-full', viewMode === 'kanban' && 'sm:w-auto')}>
      {viewMode !== 'list' && <SearchIcon className={clsx('size-4 shrink-0', viewMode !== 'kanban' && 'max-sm:hidden')} />}
      <div className={clsx('relative min-w-0 flex-1', viewMode !== 'list' && 'sm:w-49')}>
        {viewMode === 'list' && <SearchIcon className="pointer-events-none absolute left-2.5 top-1/2 size-4 -translate-y-1/2 text-[var(--df-ink-muted)]" />}
        <label className="sr-only" htmlFor="board-task-search">{t('board.filters.searchLabel')}</label>
        <input
          ref={boardSearchInputRef}
          id="board-task-search"
          type="search"
          className={clsx('df-field w-full sm:min-h-8', viewMode === 'kanban' ? 'min-h-10' : 'min-h-8', filterText && 'pr-8', viewMode === 'list' && 'pl-8!')}
          placeholder={t(viewMode === 'list' ? 'boardList.filter' : 'board.filters.searchPlaceholder')}
          value={filterText}
          onChange={(event) => setFilterText(event.target.value)}
        />
        {filterText && (
          <button
            type="button"
            onClick={() => setFilterText('')}
            aria-label={t('board.filters.clearSearch')}
            className="absolute right-1 top-1/2 grid size-7 -translate-y-1/2 place-items-center rounded-lg text-slate-500 hover:bg-slate-200/70 hover:text-slate-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            <XIcon className="size-3.5" />
          </button>
        )}
      </div>
    </div>
  );
  const panelFilterCount = [assigneeFilter, priorityFilter, dueFilter, issueTypeFilter, blockedOnlyFilter, labelFilterIds.length > 0].filter(Boolean).length;
  const filterButton = (
    <button
      type="button"
      onClick={() => setFiltersOpen(true)}
      aria-haspopup="dialog"
      className="df-tool"
    >
      {t('board.filters.mobileToggle')}
      {panelFilterCount > 0 && <span className="tabular-nums grid size-4 place-items-center rounded-full bg-indigo-600 text-[10px] font-bold text-white">{panelFilterCount}</span>}
    </button>
  );
  const createTaskButton = board && !board.archived && firstColumnId && (
    <button type="button" disabled={!canManageBoard} onClick={() => openCreateTaskModal(firstColumnId)}
      className="df-tool df-tool-primary text-sm!">
      <PlusIcon className={clsx('size-4', viewMode === 'list' && 'max-sm:hidden')} /> {t('board.addTask')}
    </button>
  );
  const toolRow = board && (
    <div className="flex flex-wrap items-center gap-2" role="group" aria-label={t('board.tools')}>
      <button ref={boardToolsButtonRef} type="button" onClick={() => openBoardSettingsModal()} disabled={connectionStatus === 'offline'} className="df-tool">
        {t('board.settings')}
      </button>
      {filterButton}
      <button ref={insightsButtonRef} type="button" onClick={() => setInsightsOpen(true)} aria-haspopup="dialog" className="df-tool">
        {t('board.insights')}
      </button>
      <button type="button" onClick={() => setCustomFieldsOpen(true)} disabled={connectionStatus === 'offline'} title={t('board.customFieldsTitle')} className="df-tool">
        {t('board.customFields')}
      </button>
      <BoardExportMenu key={`export:${board.id}`} boardId={board.id} disabled={connectionStatus === 'offline'} />
      <button type="button" onClick={() => setLabelsOpen(true)} disabled={connectionStatus === 'offline'} title={t('board.labelsTitle')} className="df-tool">
        {t('board.labels')}
      </button>
      <button type="button" className="df-tool"
        onClick={(event) => {
          rememberModalTrigger(event.currentTarget);
          setArchiveDrawerBoardId(board.id);
        }}>
        {archivedCount === null ? t('board.archivedCards') : t('board.archivedCardsCount', { count: archivedCount })}
      </button>
      <NotificationMuteMenu workspaceId={board.workspaceId} scope="BOARD" targetId={board.id} tool />
      {viewMode === 'kanban' && !board.archived && board.columns.length > 0 && (
        <button type="button" onClick={() => openCreateColumnModal()} disabled={pending || connectionStatus === 'offline'} className="df-tool">
          <PlusIcon className="size-4" /> {t('board.addColumn')}
        </button>
      )}
      {viewMode === 'list' && createTaskButton}
    </div>
  );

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
        onBoardChange={(nextBoardId) => navigate(`/boards/${nextBoardId}${viewQueryRef.current}`)}
        onRetrySync={() => scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true })}
        onRetryConnection={realtime.retry}
        onSignOut={signOut}
        onCreateBoard={workspaceId ? openCreateBoardModal : undefined}
        onCreateBoardWithAi={workspaceId ? openAiBoardDraftModal : undefined}
      />

      {workspaceId && pageActions && createPortal(
        <>
          {planning && boardId && (
            <button type="button" onClick={() => openPlanner({ workspaceId, boardId })} className="df-draft-trigger df-tool shadow-md">
              {t('planning.open')}
            </button>
          )}
          <button type="button" onClick={openAiBoardDraftModal} title={t('topbar.createBoardWithAiAria')}
            className="df-draft-trigger df-tool shadow-md">
            {t('shell.aiBoardDraft')}
          </button>
        </>,
        pageActions,
      )}

      <div className="mx-auto max-w-[1600px] px-3 pb-6 pt-4 sm:px-6 lg:pb-24 lg:pt-6">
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
            {viewMode === 'kanban' && (
              <BoardPresenceBar
                key={`presence:${board.id}`}
                boardId={board.id}
                currentUserId={user?.id}
                membersById={membersById}
                connectionStatus={connectionStatus}
                liveSnapshot={presenceSnapshot}
                reconnectVersion={presenceReconnectVersion}
                onActiveUsersChange={setActiveUserIds}
                onReload={() => {
                  if (connectionStatus !== 'connected') realtime.retry();
                  scheduleBoardSync({ ...emptyBoardSyncScopes(), full: true });
                }}
              />
            )}
            {viewMode !== 'kanban' && (
              <header className="space-y-4">
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <div className="flex flex-wrap items-center gap-2">
                    <h1 className="text-2xl font-bold">{t(VIEW_TITLE[viewMode])}</h1>
                    {board.archived && <Badge tone="warning"><ArchiveIcon className="size-3" />{t('common.archivedReadOnly')}</Badge>}
                  </div>
                  {viewMode === 'timeline' && <div className="flex min-w-0 items-center gap-2 max-sm:flex-1">{searchField}{filterButton}</div>}
                  {viewMode === 'calendar' && (
                    <nav aria-label={t('boardViews.calendar')} className="flex gap-1 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-1 text-sm font-medium">
                      <span aria-current="page" className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5">
                        <CalendarIcon className="size-4" />{t('boardViews.month')}
                      </span>
                      <Link to={`/boards/${board.id}/sprint`} className="inline-flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 hover:bg-[var(--df-surface)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                        <GanttChartIcon className="size-4" />{t('boardViews.sprint')}
                      </Link>
                    </nav>
                  )}
                </div>
              </header>
            )}
            {viewMode === 'kanban' && <section className="mt-4 flex flex-wrap items-center justify-between gap-3">
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <h1 className="text-2xl font-bold wrap-anywhere">{board.name}</h1>
                  {board.archived && <Badge tone="warning"><ArchiveIcon className="size-3" />{t('common.archivedReadOnly')}</Badge>}
                </div>
                <p className="line-clamp-2 text-sm text-[var(--df-ink-muted)]">
                  {board.description && <>{board.description} · </>}
                  <span className="tabular-nums">{t('board.taskCount', { count: board.columns.reduce((sum, column) => sum + column.totalElements, 0) })}</span>
                  {boardMetrics && boardMetrics.overdueCount > 0 && (
                    <span className="tabular-nums font-semibold text-[var(--destructive)]"> · {t('board.overdueCount', { count: boardMetrics.overdueCount })}</span>
                  )}
                </p>
              </div>
              <div className="flex flex-wrap items-center gap-2">
                <BoardPeople
                  userIds={allAssignees}
                  activeUserIds={activeUserIds}
                  membersById={membersById}
                  currentUserId={user?.id}
                  selected={assigneeFilter}
                  onSelect={setAssigneeFilter}
                />
                <button
                  type="button"
                  onClick={toggleShortcutsHelpModal}
                  title={t('board.shortcutsTitle')}
                  aria-label={t('board.shortcutsTitle')}
                  data-testid="board-shortcuts-trigger"
                  className="df-tool size-10 justify-center p-0! sm:size-8"
                >
                  <KeyboardIcon className="size-4" />
                </button>
                {createTaskButton}
              </div>
            </section>}

            <section className="mb-2 mt-4 space-y-4" aria-label={t('board.filters.ariaLabel')}>
              {viewMode === 'kanban' && (
                <div className="flex flex-wrap items-center justify-between gap-3">
                  <BoardViewSwitcher value={viewMode} onChange={handleViewModeChange} />
                  {searchField}
                </div>
              )}
              {(viewMode === 'kanban' || viewMode === 'list') && toolRow}
              <ToolDialog open={filtersOpen} title={t('board.filters.mobileToggle')} onClose={() => setFiltersOpen(false)}>
                <div id="board-secondary-filters" className="grid min-w-0 grid-cols-1 items-center gap-2 sm:grid-cols-2">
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
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15"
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
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15"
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
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15"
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
                      className="min-h-10 w-full rounded-xl border border-slate-200/90 bg-slate-50/80 px-3 py-2 text-xs font-medium text-slate-800 transition hover:border-slate-300 hover:bg-white focus:border-indigo-500 focus:bg-white focus:outline-none focus:ring-4 focus:ring-indigo-500/15"
                      value={issueTypeFilter}
                      onChange={(event) => setIssueTypeFilter(event.target.value as '' | TaskIssueType)}
                    >
                      <option value="">{t('board.filters.allIssueTypes')}</option>
                      {ISSUE_TYPES.map((type) => (
                        <option key={type} value={type}>{t(ISSUE_TYPE_KEY[type])}</option>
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
                    <div className="flex min-w-0 flex-wrap items-center gap-1.5 sm:col-span-2" role="group" aria-label={t('board.filters.labelsGroup')}>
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
              </ToolDialog>
              {askResult && (
                <div className="mt-2 flex flex-wrap items-center gap-2.5 px-1 text-sm text-[var(--df-ink-muted)]">
                  <span className="min-w-0 [overflow-wrap:anywhere]">{t('ask.board.filtering', { label: askResult.label })}</span>
                  <button
                    type="button"
                    onClick={() => useAskStore.getState().clearFilter()}
                    className="min-h-9 max-[700px]:min-h-11 rounded-[9px] border border-[var(--df-border)] bg-[var(--df-surface)] px-[13px] text-[13px] font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)]"
                  >
                    {t('ask.board.clear')}
                  </button>
                </div>
              )}
              {((filtersActive && viewMode !== 'list') || (viewMode === 'kanban' && !allTasksComplete)) && (
                <div className="mt-2 flex flex-wrap items-center gap-x-4 gap-y-1 px-1 text-xs font-medium">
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

            {/* Mounted only while open, because it reads the progress and the history of the board. */}
            <ToolDialog open={insightsOpen} title={t('board.insights')} className="max-w-3xl" onClose={() => setInsightsOpen(false)}>
              {insightsOpen && (
                <BoardInsightsPanel
                  boardId={board.id}
                  boardName={board.name}
                  membersById={membersById}
                  refreshVersion={insightsRefreshVersion}
                  onSelectTask={(taskId) => {
                    setInsightsOpen(false);
                    openTaskModal(taskId, insightsButtonRef.current);
                  }}
                />
              )}
            </ToolDialog>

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
                key={board.id}
                search={searchField}
                filterKey={JSON.stringify(filterState)}
                bulkActions={(
                  <BulkActionToolbar
                    selectedCount={selectedTaskIds.size}
                    selectedKeys={activeColumns.flatMap((column) => column.visibleTasks).filter((task) => selectedTaskIds.has(task.id)).map((task) => task.taskKey)}
                    columns={board.columns}
                    members={workspaceMembers}
                    busy={bulkBusy}
                    disabled={board.archived || pending || syncBlocked || connectionStatus !== 'connected'}
                    feedback={bulkFeedback}
                    onExecute={(submission) => void handleExecuteBulkAction(submission)}
                    onDismissFeedback={() => setBulkFeedback(null)}
                  />
                )}
                onClearSelection={() => setSelectedTaskIds(new Set())}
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
                onOrderChange={followListOrder}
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
                undatedTasks={undatedTasks}
                tasksIncomplete={!allTasksComplete}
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
                canEdit={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected'}
                undatedTasks={undatedTasks}
                tasksIncomplete={!allTasksComplete}
                tools={<>{searchField}{filterButton}</>}
                onScheduleUpdated={handleTaskSaved}
                refreshVersion={scheduleRefreshVersion}
                now={filterNow}
                onOpenTask={openTaskModal}
                onClearFilters={clearFilters}
              />
            ) : (
              /* Only the Kanban lane track scrolls horizontally when needed */
              <>
              <p className="text-xs text-[var(--df-ink-muted)] max-sm:hidden" id="board-drag-hint">{t('board.dragHint')}</p>
              <p className="text-xs text-[var(--df-ink-muted)] sm:hidden">{t('board.dragHintTouch')}</p>
              <DragDropProvider<DragData> plugins={dragPlugins} onDragStart={handleDragStart} onDragOver={handleDragOver} onDragEnd={endDrag}>
                <div
                  className="df-lanes devflow-scroll grid min-h-[60vh] auto-cols-[minmax(min(264px,95%),1fr)] grid-flow-col snap-x snap-proximity gap-3 overflow-x-auto p-1 pb-4"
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
                      riskLabelsByTaskId={riskLabelsByTaskId}
                      currentUserId={user?.id}
                      index={columnIndex}
                      landing={cardDrag.drag && cardDrag.slot?.columnId === column.id
                        ? { height: cardDrag.drag.height, beforeTaskId: cardDrag.slot.beforeTaskId }
                        : undefined}
                      activeFilters={filtersActive}
                      canReorder={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected'}
                      canMoveCards={!board.archived && !pending && !syncBlocked && connectionStatus === 'connected' && !filtersActive && column.complete}
                      canManage={boardWritable}
                      saving={pending}
                      onAddTask={(columnId) => openCreateTaskModal(columnId)}
                      onEditColumn={(targetColumn) => openEditColumnModal(targetColumn.id)}
                      onMoveTask={moveTaskFromMenu}
                      onOpenTask={openTaskModal}
                      onClearFilters={clearFilters}
                      onRetry={() => void loadColumn(column.id, generationRef.current)}
                      onLoadMore={() => void loadColumn(column.id, generationRef.current, false)}
                    />
                  ))}
                </div>
              </DragDropProvider>
              </>
            )}
            {/* Below 1024 px the sidebar is closed. The other views stand after the content, so that it starts as high as in the prototype. */}
            {viewMode !== 'kanban' && (
              <div className="mt-4 lg:hidden"><BoardViewSwitcher value={viewMode} onChange={handleViewModeChange} /></div>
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
              {notice ?? ''}
            </p>
            <p className="sr-only" aria-live="assertive" data-testid="board-drag-speech">
              {dragSpeech.text && dragSpeech.text + (dragSpeech.count % 2 ? '' : '\u00a0')}
            </p>

            {moveRefusal && moveRefusal.boardId === board.id && (
              <div
                className={clsx(
                  'fixed left-1/2 z-50 flex w-[min(92vw,460px)] -translate-x-1/2 items-start justify-between gap-3 rounded-2xl border border-amber-200/90 bg-amber-50 px-4 py-3 text-sm text-amber-950 shadow-xl',
                  undoEntry?.boardId === board.id ? 'bottom-24' : 'bottom-5',
                )}
                role="alert"
                data-testid="board-move-refusal"
              >
                <div className="flex min-w-0 items-start gap-2.5">
                  <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
                  <span className="min-w-0 leading-5">{t('boardPage.moveRefused', { reason: moveRefusal.message })}</span>
                </div>
                <button
                  type="button"
                  onClick={() => setMoveRefusal(null)}
                  aria-label={t('board.dismissWarning')}
                  className="grid size-8 shrink-0 place-items-center rounded-lg text-amber-800 transition hover:bg-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500 pointer-coarse:size-11"
                >
                  <XIcon className="size-4" />
                </button>
              </div>
            )}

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
                  taskOrder={taskOrder}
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
                  columns={detailColumns}
                  onMoveTask={detailColumns.length > 0 ? moveTaskFromDetail : undefined}
                  onSelectTask={(nextTaskId) => {
                    setSelectedTaskDeleted(false);
                    setSelectedTaskId(nextTaskId);
                    setTaskOrder((current) => current.length === 0 ? current : orderAround(current, listOrderRef.current, nextTaskId));
                    clearTaskParam();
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
            planning={planning}
            onClose={closeAiBoardDraftModal}
            onCreated={(created) => handleBoardCreated(created)}
          />
        )}
      </div>
    </main>
  );
}
