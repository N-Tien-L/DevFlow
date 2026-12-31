import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import clsx from 'clsx';
import { deleteTask, getTaskDetail, getTaskWatchers, listWorkspaceMembers, patchTaskEstimation, setTaskArchived, subscribeTaskWatcher, unsubscribeTaskWatcher, updateTaskDetail } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { NotificationMuteMenu } from '../notification/NotificationMuteMenu';
import { boardCrudErrorMessage, validateScheduleRange } from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError, FIBONACCI_STORY_POINTS, type TaskCustomFieldEntry, type TaskDetail, type TaskIssueType, type TaskListItem, type TaskPriority, type TaskWatchersResponse, type WorkspaceMember, type WorkspaceSummary } from '../../types/board';
import { removeTaskPullRequests, removeWorkspacePullRequests } from '../../stores/taskPullRequestCache';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  ArchiveIcon,
  BellIcon,
  CheckCircleIcon,
  ChevronDownIcon,
  ChevronLeftIcon,
  ChevronRightIcon,
  LockIcon,
  RefreshIcon,
  SearchIcon,
  TrashIcon,
  XIcon,
} from '../common/Icons';
import {
  Badge,
  ISSUE_TYPE_KEY,
  LoadingSpinner,
  PRIORITY_KEY,
  StatusCategoryBadge,
  STATUS_CATEGORY_META,
} from '../common/UiPrimitives';
import { TaskActivityHistorySection } from './TaskActivityHistorySection';
import { TaskChecklistSection } from './TaskChecklistSection';
import { TaskCustomFieldsSection } from './TaskCustomFieldsSection';
import { TaskDependenciesSection } from './TaskDependenciesSection';
import { TaskConfigPanel } from './TaskConfigPanel';
import { useAssistantStore } from '../../stores/assistantStore';
import { LeaveGuard } from './LeaveGuard';
import { TaskMetaSummary } from './TaskMetaSummary';
import { TaskGitActivitySection } from './TaskGitActivitySection';
import { TaskLabelPicker } from './TaskLabelPicker';
import { TaskPullRequestPanel } from './TaskPullRequestPanel';
import { TaskAssigneeMultiPicker } from './TaskAssigneeMultiPicker';
import { resolveTaskAssigneeIds, sameAssigneeIdList } from '../../board/boardValidation';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import { taskPanelClass } from './taskPanel';
import { errorText } from './taskDialog/errorText';
import { iconButtonClass, menuItemClass, MoreMenu } from './taskDialog/MoreMenu';
import { TaskAiTab } from './taskDialog/TaskAiTab';
import { TaskCommentsTab } from './taskDialog/TaskCommentsTab';
import { isTaskTab, panelId, tabId, TaskTabs, type TaskTab } from './taskDialog/TaskTabs';
import { useTaskCiStatus } from './taskDialog/useTaskCiStatus';
import { useTaskComments } from './taskDialog/useTaskComments';

type LeaveBlocker = Parameters<Parameters<typeof LeaveGuard>[0]['onBlocked']>[0];
/** What the person was about to do when unsaved changes made the dialog ask: open a task, step, or leave the address. */
type PendingLeave = { taskId: string } | { step: 'previous' | 'next' } | { blocker: LeaveBlocker };

type Draft = {
  title: string;
  description: string;
  priority: TaskPriority;
  assigneeIds: string[];
  startLocal: string;
  dueLocal: string;
};

/** The parts of a task that have their own save button. */
type SaveScope = 'title' | 'description' | 'properties';
const SCOPE_FIELDS: Record<SaveScope, Array<keyof Draft>> = {
  title: ['title'],
  description: ['description'],
  properties: ['priority', 'assigneeIds', 'startLocal', 'dueLocal'],
};

/** A section that brings its own card, shown inside another one. */
const FLAT_SECTION = '[&>section]:rounded-none [&>section]:border-0 [&>section]:bg-transparent [&>section]:p-0 [&>section]:shadow-none';
const CONFIG_HEADING = 'text-xs font-semibold uppercase tracking-wide text-[var(--df-ink-secondary)]';
const PRIORITIES: TaskPriority[] = ['LOW', 'MEDIUM', 'HIGH', 'URGENT'];
const ISSUE_TYPES: TaskIssueType[] = ['TASK', 'BUG', 'FEATURE', 'CHORE'];

function toLocalInput(value: string | null) {
  if (!value) return '';
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return '';
  const local = new Date(date.getTime() - date.getTimezoneOffset() * 60_000);
  return local.toISOString().slice(0, 16);
}

function draftFrom(task: TaskDetail): Draft {
  return {
    title: task.title,
    description: task.description ?? '',
    priority: task.priority,
    assigneeIds: resolveTaskAssigneeIds(task),
    startLocal: toLocalInput(task.startDate ?? null),
    dueLocal: toLocalInput(task.dueDate),
  };
}

function sameDraft(left: Draft, right: Draft) {
  return left.title === right.title
    && left.description === right.description
    && left.priority === right.priority
    && sameAssigneeIdList(left.assigneeIds, right.assigneeIds)
    && left.startLocal === right.startLocal
    && left.dueLocal === right.dueLocal;
}

function sameField(left: Draft, right: Draft, field: keyof Draft) {
  return field === 'assigneeIds' ? sameAssigneeIdList(left.assigneeIds, right.assigneeIds) : left[field] === right[field];
}

/** Takes these fields of the draft and leaves the others as they are on the server. */
function takeFields(base: Draft, draft: Draft, fields: Array<keyof Draft>): Draft {
  return { ...base, ...Object.fromEntries(fields.map((field) => [field, draft[field]])) };
}

/** Moves a draft to a newer version of the task: what was edited stays, the rest is as saved. */
function rebaseDraft(draft: Draft, oldBase: Draft, nextBase: Draft): Draft {
  return takeFields(nextBase, draft, (Object.keys(draft) as Array<keyof Draft>).filter((field) => !sameField(draft, oldBase, field)));
}


function estimationErrorText(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'INVALID_STORY_POINTS') {
    return t('boardValidation.storyPointsMustBe1');
  }
  if (code === 'ISSUE_TYPE_REQUIRED') {
    return t('boardValidation.theIssueTypeIsRequired');
  }
  if (code === 'INVALID_IF_MATCH') {
    return t('boardValidation.theTaskVersionEtagIs');
  }
  if (code === 'PRECONDITION_REQUIRED') {
    return t('boardValidation.loadTheLatestVersionOf');
  }
  if (code === 'TASK_CHANGED') {
    return t('boardValidation.someoneElseUpdatedTheTask');
  }
  if (code === 'TASK_ARCHIVED') {
    return t('taskDetail.theTaskIsArchivedSo');
  }
  if (code === 'BOARD_ARCHIVED') {
    return t('taskDetail.theBoardIsArchivedSo');
  }
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  return boardCrudErrorMessage(reason, t('taskDetail.couldNotUpdateTheTask'), t);
}

function sameSavedValues(task: TaskDetail, draft: Draft) {
  const startDate = draft.startLocal === toLocalInput(task.startDate ?? null)
    ? (task.startDate ?? null)
    : draft.startLocal ? new Date(draft.startLocal).toISOString() : null;
  const dueDate = draft.dueLocal === toLocalInput(task.dueDate) ? task.dueDate : draft.dueLocal ? new Date(draft.dueLocal).toISOString() : null;
  return task.title === draft.title.trim()
    && task.description === (draft.description || null)
    && task.priority === draft.priority
    && sameAssigneeIdList(resolveTaskAssigneeIds(task), draft.assigneeIds)
    && (task.startDate ?? null) === startDate
    && task.dueDate === dueDate;
}

interface TaskDetailModalProps {
  taskId: string;
  workspaceId?: string;
  canEdit: boolean;
  boardTasks?: Array<Pick<TaskListItem, 'id' | 'taskKey' | 'title' | 'statusCategory'>>;
  detailRefreshVersion?: number;
  commentsRefreshVersion?: number;
  checklistRefreshVersion?: number;
  attachmentsRefreshVersion?: number;
  gitActivityRefreshVersion?: number;
  labelCatalogRefreshVersion?: number;
  linksRefreshVersion?: number;
  remoteDeleted?: boolean;
  workspaceRole?: WorkspaceSummary['role'];
  onArchiveChanged?(task: TaskDetail): void;
  columns?: Array<{ id: string; name: string }>;
  onMoveTask?(taskId: string, columnId: string): Promise<void>;
  onSelectTask?(taskId: string): void;
  /** The tasks of the list the detail was opened from, for stepping through them. */
  taskOrder?: string[];
  onLinksChanged?(affectedColumnIds: string[]): void;
  onChecklistProgressChange?(taskId: string, completed: number, total: number): void;
  onClose(): void;
  onSaved(task: TaskDetail): void;
  onDeleted?(taskId: string): void;
}

export function TaskDetailModal({
  taskId,
  workspaceId,
  canEdit,
  boardTasks = [],
  detailRefreshVersion = 0,
  commentsRefreshVersion = 0,
  checklistRefreshVersion = 0,
  attachmentsRefreshVersion = 0,
  gitActivityRefreshVersion = 0,
  labelCatalogRefreshVersion = 0,
  linksRefreshVersion = 0,
  remoteDeleted = false,
  workspaceRole,
  onArchiveChanged,
  columns = [],
  onMoveTask,
  onSelectTask,
  taskOrder,
  onLinksChanged,
  onChecklistProgressChange,
  onClose,
  onSaved,
  onDeleted,
}: TaskDetailModalProps) {
  const t = useStableT();
  const { request, user, sessionGeneration } = useAuth();
  const tabsId = useId();
  /** The tab that was chosen, by the member or by the first answer about CI. */
  const [chosenTab, setChosenTab] = useState<{ taskId: string; tab: TaskTab } | null>(null);
  const [checklistOpen, setChecklistOpen] = useState(false);
  const [descriptionExpanded, setDescriptionExpanded] = useState(false);
  const [pullRequestOpen, setPullRequestOpen] = useState(false);
  const [configOpen, setConfigOpen] = useState(false);
  const [editingTitle, setEditingTitle] = useState(false);
  const [editingDescription, setEditingDescription] = useState(false);
  const [customFields, setCustomFields] = useState<TaskCustomFieldEntry[]>([]);
  const [moving, setMoving] = useState(false);
  const closingRef = useRef(false);
  const dialogRef = useRef<HTMLDialogElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const focusRestoredRef = useRef(false);
  const confirmCloseReturnFocusRef = useRef<HTMLElement | null>(null);
  const discardCancelBtnRef = useRef<HTMLButtonElement>(null);
  const [task, setTask] = useState<TaskDetail | null>(null);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [remoteTask, setRemoteTask] = useState<TaskDetail | null>(null);
  const [loading, setLoading] = useState(true);
  const [loadingError, setLoadingError] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [patchingEstimation, setPatchingEstimation] = useState(false);
  const [estimationError, setEstimationError] = useState<string | null>(null);
  const estimationWait = useCountdown();
  const [preview, setPreview] = useState(false);
  const [confirmClose, setConfirmClose] = useState(false);
  const [pendingLeave, setPendingLeave] = useState<PendingLeave | null>(null);
  const [checklistDirty, setChecklistDirty] = useState(false);
  const [memberQuery, setMemberQuery] = useState('');
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [memberPage, setMemberPage] = useState(0);
  const [memberTotalPages, setMemberTotalPages] = useState(0);
  const [membersLoading, setMembersLoading] = useState(false);
  const [membersError, setMembersError] = useState<string | null>(null);
  const [archiving, setArchiving] = useState(false);
  const archiveWait = useCountdown();
  const actionControllerRef = useRef<AbortController | null>(null);
  const estimationControllerRef = useRef<AbortController | null>(null);
  const [remoteUnavailable, setRemoteUnavailable] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const deleteWait = useCountdown();
  const deleteCancelBtnRef = useRef<HTMLButtonElement>(null);
  const [localDetailRefreshVersion, setLocalDetailRefreshVersion] = useState(0);
  const [localCommentsRefreshVersion, setLocalCommentsRefreshVersion] = useState(0);
  const [localLinksRefreshVersion, setLocalLinksRefreshVersion] = useState(0);
  const [watchers, setWatchers] = useState<TaskWatchersResponse | null>(null);
  const [watchersLoading, setWatchersLoading] = useState(false);
  const [watchersLoadFailed, setWatchersLoadFailed] = useState(false);
  const [watchersReloadKey, setWatchersReloadKey] = useState(0);
  const [watcherBusy, setWatcherBusy] = useState(false);
  const [customFieldsDirty, setCustomFieldsDirty] = useState(false);
  const [watcherError, setWatcherError] = useState<string | null>(null);
  const watcherWait = useCountdown();
  const watcherControllerRef = useRef<AbortController | null>(null);
  const activeTaskIdRef = useRef(taskId);
  const taskRef = useRef(task);
  const draftRef = useRef(draft);
  const savingRef = useRef(false);
  const pendingDetailRefreshRef = useRef(false);
  const detailRequestSequenceRef = useRef(0);

  taskRef.current = task;
  draftRef.current = draft;
  activeTaskIdRef.current = taskId;

  const dirty = Boolean(task && draft && !sameDraft(draft, draftFrom(task)));
  // The save button sits below a scrolled task, so bring the answer to a failed save into view.
  const alertStripRef = useRef<HTMLDivElement>(null);
  const [failedSaves, setFailedSaves] = useState(0);
  useEffect(() => {
    if (failedSaves > 0) alertStripRef.current?.scrollIntoView?.({ block: 'nearest' });
  }, [failedSaves]);

  const isArchived = !canEdit || remoteDeleted || remoteUnavailable || Boolean(remoteTask?.archived ?? task?.archived);
  const scopeDirty = (scope: SaveScope) => Boolean(task && draft && SCOPE_FIELDS[scope].some((field) => !sameField(draft, draftFrom(task), field)));
  const saveBlocked = isArchived || !dirty || saving || patchingEstimation || deleting || archiving || moving;
  const moderator = workspaceRole === 'ADMIN' || workspaceRole === 'OWNER';
  const timezone = useMemo(() => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC', []);
  const membersById = useMemo(() => new Map(members.map((member) => [member.userId, member])), [members]);
  const detailRefreshKey = detailRefreshVersion + localDetailRefreshVersion;
  const commentsRefreshKey = commentsRefreshVersion + localCommentsRefreshVersion;

  const thread = useTaskComments({
    taskId, workspaceId: task?.workspaceId, canEdit, isArchived, archiving, remoteDeleted, remoteUnavailable,
    refreshKey: commentsRefreshKey, filesRefreshVersion: attachmentsRefreshVersion, actionControllerRef,
    onSent: () => {
      if (pendingDetailRefreshRef.current) {
        pendingDetailRefreshRef.current = false;
        setLocalDetailRefreshVersion((version) => version + 1);
      }
    },
    onReloadComments: () => setLocalCommentsRefreshVersion((version) => version + 1),
  });
  const { sendingComment, commentActionBusy } = thread;
  const hasUnsaved = dirty || thread.dirty || customFieldsDirty || checklistDirty;

  const fileCount = thread.files.items?.length;
  useEffect(() => {
    if (fileCount !== undefined) setTask((current) => current && current.attachmentCount !== fileCount ? { ...current, attachmentCount: fileCount } : current);
  }, [fileCount]);

  const ci = useTaskCiStatus(task?.workspaceId, task?.id === taskId ? task.id : undefined, gitActivityRefreshVersion);
  // A link that names a tab wins over the choice by CI state.
  const linkedTab = useMemo(() => {
    const query = new URLSearchParams(window.location.search);
    const tab = query.get('tab');
    const linked = query.get('task');
    return isTaskTab(tab) && (!linked || linked === taskId) ? tab : null;
  }, [taskId]);
  const chosen = chosenTab?.taskId === taskId ? chosenTab.tab : null;
  const activeTab: TaskTab = chosen ?? linkedTab ?? (ci.data?.state === 'FAILING' ? 'ai' : 'comments');
  const ciAnswered = Boolean(ci.data) || ci.failed;
  // Only the first answer chooses: a later change of CI does not move the member.
  useEffect(() => {
    if (ciAnswered && !chosen) setChosenTab({ taskId, tab: activeTab });
  }, [activeTab, chosen, ciAnswered, taskId]);
  const keepTab = () => { if (!chosen) setChosenTab({ taskId, tab: activeTab }); };

  useEffect(() => () => {
    actionControllerRef.current?.abort();
    if (estimationControllerRef.current) {
      estimationControllerRef.current.abort();
      estimationControllerRef.current = null;
      savingRef.current = false;
    }
    watcherControllerRef.current?.abort();
    watcherControllerRef.current = null;
  }, [taskId]);

  const closeDialog = () => {
    closingRef.current = true;
    dialogRef.current?.close?.();
  };

  const loadTask = useCallback(async (signal?: AbortSignal) => {
    const sequence = ++detailRequestSequenceRef.current;
    setLoading(true);
    setLoadingError(null);
    try {
      const result = await getTaskDetail(request, taskId, signal);
      if (signal?.aborted || sequence !== detailRequestSequenceRef.current) return;
      setTask(result);
      setDraft(draftFrom(result));
      setRemoteTask(null);
      setRemoteUnavailable(false);
    } catch (reason) {
      if (!signal?.aborted && sequence === detailRequestSequenceRef.current) {
        setLoadingError(errorText(reason, t));
        if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
          if (workspaceId) removeWorkspacePullRequests(workspaceId);
          setRemoteUnavailable(true);
        }
      }
    } finally {
      if (!signal?.aborted && sequence === detailRequestSequenceRef.current) setLoading(false);
    }
  }, [request, taskId, workspaceId, t]);


  useEffect(() => {
    if (!remoteDeleted) return;
    setRemoteUnavailable(true);
    setError(t('taskDetail.theTaskWasDeletedOr'));
  }, [remoteDeleted, t]);

  useEffect(() => {
    setConfirmDelete(false);
    setDeleting(false);
    setConfirmClose(false);
    confirmCloseReturnFocusRef.current = null;
    setPendingLeave(null);
    setEditingTitle(false);
    setEditingDescription(false);
    setConfigOpen(false);
    setPullRequestOpen(false);
    setCustomFields([]);
    setPatchingEstimation(false);
    setEstimationError(null);
    setLocalLinksRefreshVersion(0);
    setChecklistOpen(false);
    setDescriptionExpanded(false);
    setWatchers(null);
    setWatchersLoadFailed(false);
    setWatcherError(null);
    setWatcherBusy(false);
  }, [taskId]);

  const restoreOpenerFocus = useCallback(() => {
    if (focusRestoredRef.current) return;
    const opener = returnFocusRef.current;
    focusRestoredRef.current = true;
    returnFocusRef.current = null;
    if (opener?.isConnected) {
      opener.focus();
    }
  }, []);

  useEffect(() => {
    const active = document.activeElement;
    if (active instanceof HTMLElement && active !== document.body) {
      returnFocusRef.current = active;
    }
    const dialog = dialogRef.current;
    if (dialog && !dialog.open && typeof dialog.showModal === 'function') {
      dialog.showModal();
    }
    return () => {
      restoreOpenerFocus();
    };
  }, [restoreOpenerFocus]);

  useEffect(() => {
    if (confirmClose) {
      requestAnimationFrame(() => discardCancelBtnRef.current?.focus());
    }
  }, [confirmClose]);

  useEffect(() => {
    if (confirmDelete) {
      requestAnimationFrame(() => deleteCancelBtnRef.current?.focus());
    }
  }, [confirmDelete]);

  useEffect(() => {
    const controller = new AbortController();
    void loadTask(controller.signal);
    return () => controller.abort();
  }, [loadTask]);

  useEffect(() => {
    if (!task?.workspaceId) return;
    let active = true;
    const timer = window.setTimeout(() => {
      setMembersLoading(true);
      setMembersError(null);
      void listWorkspaceMembers(request, task.workspaceId, memberQuery.trim(), 0).then((result) => {
        if (!active) return;
        if (!Array.isArray(result?.items)) throw new Error(t('taskDetail.couldNotLoadTheMember'));
        setMembers(result.items);
        setMemberPage(0);
        setMemberTotalPages(result.totalPages);
      }).catch((reason: unknown) => {
        if (active) setMembersError(errorText(reason, t));
      }).finally(() => { if (active) setMembersLoading(false); });
    }, memberQuery ? 250 : 0);
    return () => { active = false; window.clearTimeout(timer); };
  }, [memberQuery, request, task?.workspaceId, t]);

  useEffect(() => {
    if (remoteDeleted || remoteUnavailable) {
      setWatchersLoading(false);
      return undefined;
    }
    let active = true;
    const controller = new AbortController();
    setWatchersLoading(true);
    setWatchersLoadFailed(false);
    setWatcherError(null);
    void getTaskWatchers(request, taskId, controller.signal)
      .then((result) => {
        if (!active) return;
        if (result && typeof result.watcherCount === 'number') {
          setWatchers(result);
          setWatchersLoadFailed(false);
        }
      })
      .catch(() => {
        if (active && !controller.signal.aborted) {
          setWatchersLoadFailed(true);
        }
      })
      .finally(() => {
        if (active) setWatchersLoading(false);
      });
    return () => {
      active = false;
      controller.abort();
    };
  }, [remoteDeleted, remoteUnavailable, request, taskId, watchersReloadKey]);

  useEffect(() => {
    if (detailRefreshKey === 0 || remoteDeleted || remoteUnavailable) return;
    const controller = new AbortController();
    const base = taskRef.current;
    if (!base || base.id !== taskId) return undefined;
    const sequence = ++detailRequestSequenceRef.current;
    void getTaskDetail(request, taskId, controller.signal).then((latest) => {
      if (controller.signal.aborted || sequence !== detailRequestSequenceRef.current || latest.id !== taskId) return;
      const currentTask = taskRef.current;
      const currentDraft = draftRef.current;
      if (!currentTask || currentTask.id !== latest.id || !currentDraft) return;
      if (savingRef.current) {
        pendingDetailRefreshRef.current = true;
        return;
      }
      if (latest.version < currentTask.version) return;
      if (!sameDraft(currentDraft, draftFrom(currentTask))) {
        if (latest.version !== currentTask.version) {
          setRemoteTask(latest);
          setError(t('taskDetail.theTaskWasUpdatedElsewhere'));
        } else if (
          JSON.stringify(currentTask.labels) !== JSON.stringify(latest.labels)
          || currentTask.blockedByCount !== latest.blockedByCount
          || currentTask.blocked !== latest.blocked
          || currentTask.checklistCompleted !== latest.checklistCompleted
          || currentTask.checklistTotal !== latest.checklistTotal
          || currentTask.attachmentCount !== latest.attachmentCount
        ) {
          // Label, dependency, checklist, and attachment updates do not bump the task version, so keep the dirty draft
          // while merging authoritative metadata into the open detail.
          setTask((current) => current ? {
            ...current,
            labels: latest.labels,
            blockedByCount: latest.blockedByCount,
            blocked: latest.blocked,
            checklistCompleted: latest.checklistCompleted,
            checklistTotal: latest.checklistTotal,
            attachmentCount: latest.attachmentCount,
          } : current);
        }
        return;
      }
      setTask(latest);
      setDraft(draftFrom(latest));
      setRemoteTask(null);
      setRemoteUnavailable(false);
    }).catch((reason: unknown) => {
      if (controller.signal.aborted || sequence !== detailRequestSequenceRef.current) return;
      if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
        const currentTask = taskRef.current;
        if (currentTask?.id === taskId) removeWorkspacePullRequests(currentTask.workspaceId);
        setRemoteUnavailable(true);
        setError(t('taskDetail.theTaskNoLongerExists2'));
      } else {
        setNotice(t('taskDetail.couldNotLoadTheNew'));
      }
    });
    return () => controller.abort();
  }, [detailRefreshKey, remoteDeleted, remoteUnavailable, request, task?.id, taskId, t]);

  useEffect(() => {
    if (!hasUnsaved) return;
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ''; };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [hasUnsaved]);

  const dismissConfirmClose = useCallback(() => {
    const target = confirmCloseReturnFocusRef.current;
    confirmCloseReturnFocusRef.current = null;
    setConfirmClose(false);
    if (pendingLeave && 'blocker' in pendingLeave) pendingLeave.blocker.reset();
    setPendingLeave(null);
    requestAnimationFrame(() => {
      const dialog = dialogRef.current;
      if (!dialog?.open) return;
      if (target && dialog.contains(target)) {
        target.focus();
        if (document.activeElement === target) return;
      }
      closeButtonRef.current?.focus();
    });
  }, [pendingLeave]);


  const requestClose = useCallback(() => {
    if (saving || patchingEstimation || sendingComment || deleting || archiving || commentActionBusy) return;
    if (confirmDelete) {
      setConfirmDelete(false);
      return;
    }
    if (confirmClose) {
      dismissConfirmClose();
      return;
    }
    if (hasUnsaved) {
      confirmCloseReturnFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      setPendingLeave(null);
      setConfirmClose(true);
      return;
    }
    closeDialog();
    restoreOpenerFocus();
    onClose();
  }, [archiving, commentActionBusy, confirmClose, confirmDelete, dismissConfirmClose, hasUnsaved, onClose, patchingEstimation, restoreOpenerFocus, saving, sendingComment, deleting]);

  const orderIndex = onSelectTask && taskOrder ? taskOrder.indexOf(taskId) : -1;
  const previousTaskId = orderIndex > 0 ? taskOrder![orderIndex - 1] : undefined;
  const nextTaskId = orderIndex >= 0 ? taskOrder![orderIndex + 1] : undefined;

  /** A neighbour is looked up again when the person has decided, because the list can change in the meantime. */
  const requestSelectTask = useCallback((target: string, step?: 'previous' | 'next') => {
    if (!onSelectTask || target === taskId) return;
    if (saving || patchingEstimation || sendingComment || deleting || archiving || commentActionBusy) return;
    if (hasUnsaved) {
      confirmCloseReturnFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      setPendingLeave(step ? { step } : { taskId: target });
      setConfirmClose(true);
      return;
    }
    onSelectTask(target);
  }, [archiving, commentActionBusy, deleting, hasUnsaved, onSelectTask, patchingEstimation, saving, sendingComment, taskId]);

  const busy = saving || patchingEstimation || sendingComment || deleting || archiving || commentActionBusy;
  const holdNavigation = useCallback((blocker: LeaveBlocker) => {
    // The answer of the server is on its way, and it decides whether anything is left to lose.
    if (busy) { blocker.reset(); return; }
    confirmCloseReturnFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    setPendingLeave({ blocker });
    setConfirmClose(true);
  }, [busy]);

  const discardAndLeave = () => {
    const leave = pendingLeave;
    setConfirmClose(false);
    setPendingLeave(null);
    setDraft(task ? draftFrom(task) : null);
    thread.discard();
    const target = !leave ? undefined
      : 'taskId' in leave ? leave.taskId
        : 'step' in leave ? (leave.step === 'next' ? nextTaskId : previousTaskId) : undefined;
    if (target && onSelectTask) {
      confirmCloseReturnFocusRef.current = null;
      onSelectTask(target);
      return;
    }
    if (leave && 'step' in leave) {
      // The list became shorter while the question was open.
      dismissConfirmClose();
      setNotice(t('taskDetail.noFurtherTask'));
      return;
    }
    if (leave && 'blocker' in leave) {
      confirmCloseReturnFocusRef.current = null;
      leave.blocker.proceed();
      return;
    }
    closeDialog();
    restoreOpenerFocus();
    onClose();
  };

  const handlePatchEstimation = async (patch: { issueType?: TaskIssueType; storyPoints?: number | null }) => {
    if (
      !task
      || isArchived
      || saving
      || savingRef.current
      || patchingEstimation
      || archiving
      || deleting
      || estimationWait.active
      || actionControllerRef.current
      || estimationControllerRef.current
    ) {
      return;
    }
    const controller = new AbortController();
    estimationControllerRef.current = controller;
    savingRef.current = true;
    setPatchingEstimation(true);
    setEstimationError(null);
    setNotice(null);
    try {
      const updated = await patchTaskEstimation(request, task, patch, controller.signal);
      if (controller.signal.aborted) return;
      taskRef.current = updated;
      setTask(updated);
      setRemoteTask((current) => (current?.version === updated.version ? null : current));
      setNotice(t('taskDetail.taskEstimateUpdated'));
      onSaved(updated);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
        estimationWait.start(retryAfterSeconds(reason) ?? 5);
      }
      if (reason instanceof ApiError && reason.status === 412) {
        try {
          const latest = await getTaskDetail(request, task.id, controller.signal);
          if (controller.signal.aborted) return;
          const currentTask = taskRef.current;
          const currentDraft = draftRef.current;
          const isCurrentlyDirty = Boolean(
            currentTask && currentDraft && !sameDraft(currentDraft, draftFrom(currentTask)),
          );
          if (isCurrentlyDirty) {
            setRemoteTask(latest);
            setError(t('taskDetail.theTaskWasUpdatedElsewhere'));
          } else {
            taskRef.current = latest;
            setTask(latest);
            setDraft(draftFrom(latest));
            setRemoteTask(null);
            onSaved(latest);
            setEstimationError(t('taskDetail.theTaskJustChangedAnd'));
          }
        } catch {
          if (!controller.signal.aborted) {
            setEstimationError(estimationErrorText(reason, t));
          }
        }
      } else {
        setEstimationError(estimationErrorText(reason, t));
      }
    } finally {
      if (estimationControllerRef.current === controller) {
        estimationControllerRef.current = null;
        savingRef.current = false;
      }
      if (!controller.signal.aborted) {
        setPatchingEstimation(false);
        if (pendingDetailRefreshRef.current) {
          pendingDetailRefreshRef.current = false;
          setLocalDetailRefreshVersion((version) => version + 1);
        }
      }
    }
  };

  const loadMoreMembers = async () => {
    if (!task || membersLoading || memberPage + 1 >= memberTotalPages) return;
    setMembersLoading(true);
    try {
      const nextPage = memberPage + 1;
      const result = await listWorkspaceMembers(request, task.workspaceId, memberQuery.trim(), nextPage);
      setMembers((current) => [...current, ...result.items.filter((item) => !current.some((entry) => entry.userId === item.userId))]);
      setMemberPage(nextPage);
      setMemberTotalPages(result.totalPages);
    } catch (reason) { setMembersError(errorText(reason, t)); }
    finally { setMembersLoading(false); }
  };

  /** Saves one part of the task. What is unfinished in the other parts stays in the editor and is not sent. */
  const saveTask = async (scope?: SaveScope) => {
    if (!task || !draft || !dirty || (scope && !scopeDirty(scope)) || saving || savingRef.current || patchingEstimation || estimationControllerRef.current || deleting || isArchived || archiving) return;
    const refuse = (message: string) => {
      setError(message);
      setFailedSaves((count) => count + 1);
    };
    const sent = scope ? takeFields(draftFrom(task), draft, SCOPE_FIELDS[scope]) : draft;
    const title = sent.title.trim();
    if (!title || [...title].length > 255 || [...sent.description].length > 10_000) {
      refuse(t('taskDetail.theTitleMustBe1'));
      return;
    }
    // A half-typed date reads as empty, and saving that would clear the date.
    const halfTyped = (id: string) => (document.getElementById(id) as HTMLInputElement | null)?.validity.badInput;
    if (scope !== 'title' && scope !== 'description') {
      if (halfTyped('task-start-input')) { refuse(t('boardTimeline.theStartDateIsNot')); return; }
      if (halfTyped('task-due-input')) { refuse(t('boardTimeline.theDueDateIsNot')); return; }
    }
    const originalStart = toLocalInput(task.startDate ?? null);
    let startDate: string | null;
    if (draft.startLocal === originalStart) startDate = task.startDate ?? null;
    else if (!draft.startLocal) startDate = null;
    else {
      const parsed = new Date(draft.startLocal);
      if (Number.isNaN(parsed.getTime())) { refuse(t('boardTimeline.theStartDateIsNot')); return; }
      const roundTrip = toLocalInput(parsed.toISOString());
      if (roundTrip !== draft.startLocal) { refuse(t('boardTimeline.theStartTimeDoesNot')); return; }
      startDate = parsed.toISOString();
    }
    const originalDue = toLocalInput(task.dueDate);
    let dueDate: string | null;
    if (draft.dueLocal === originalDue) dueDate = task.dueDate;
    else if (!draft.dueLocal) dueDate = null;
    else {
      const parsed = new Date(draft.dueLocal);
      if (Number.isNaN(parsed.getTime())) { refuse(t('boardTimeline.theDueDateIsNot')); return; }
      const roundTrip = toLocalInput(parsed.toISOString());
      if (roundTrip !== draft.dueLocal) { refuse(t('taskDetail.thisTimeDoesNotExist')); return; }
      dueDate = parsed.toISOString();
    }
    const rangeProblem = validateScheduleRange(startDate, dueDate, t);
    if (rangeProblem) {
      refuse(rangeProblem);
      return;
    }
    const adoptSaved = (saved: TaskDetail) => {
      const next = draftFrom(saved);
      setTask(saved);
      setDraft((current) => scope && current
        ? takeFields(rebaseDraft(current, draftFrom(task), next), next, SCOPE_FIELDS[scope]) : next);
      closeEditors(scope);
      onSaved(saved);
    };
    savingRef.current = true;
    setSaving(true); setError(null); setNotice(null); setRemoteTask(null);
    try {
      const result = await updateTaskDetail(request, task, {
        title, description: sent.description || null, priority: sent.priority,
        assigneeId: sent.assigneeIds[0] ?? null, assigneeIds: sent.assigneeIds, startDate, dueDate,
      });
      adoptSaved(result); setNotice(t('taskDetail.changesSaved'));
    } catch (reason) {
      const message = errorText(reason, t);
      setError(message);
      const uncertain = reason instanceof ApiError && reason.uncertain;
      if (reason instanceof ApiError && (reason.status === 412 || uncertain)) {
        try {
          const latest = await getTaskDetail(request, task.id);
          if (uncertain && sameSavedValues(latest, sent)) {
            adoptSaved(latest); setNotice(t('taskDetail.theChangeWasConfirmedAs'));
          } else {
            setRemoteTask(latest);
            if (uncertain) setError(t('taskDetail.theServerHasAResponse'));
          }
        } catch { setError(t('taskDetail.theSaveCouldNotBe')); }
      }
      setFailedSaves((count) => count + 1);
    } finally {
      savingRef.current = false;
      setSaving(false);
      if (pendingDetailRefreshRef.current) {
        pendingDetailRefreshRef.current = false;
        setLocalDetailRefreshVersion((version) => version + 1);
      }
    }
  };

  const handleDeleteConfirm = async () => {
    if (!task || isArchived || saving || savingRef.current || patchingEstimation || estimationControllerRef.current || archiving || deleting || deleteWait.active) return;
    const targetTaskId = task.id;
    setDeleting(true);
    setError(null);
    try {
      await deleteTask(request, targetTaskId);
      removeTaskPullRequests(task.workspaceId, targetTaskId);
      closeDialog();
      onDeleted?.(targetTaskId);
      onClose();
    } catch (reason) {
      setConfirmDelete(false);
      // The split stack's gateway answers 404 as well, but there the task still exists.
      if (reason instanceof ApiError && reason.status === 404 && problemCode(reason) !== 'ROUTE_CLOSED') {
        removeTaskPullRequests(task.workspaceId, targetTaskId);
        // Task already removed on the server: treat as successfully deleted.
        closeDialog();
        onDeleted?.(targetTaskId);
        onClose();
        return;
      }
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
        deleteWait.start(retryAfterSeconds(reason) ?? 5);
      }
      setError(boardCrudErrorMessage(reason, t('taskDetail.couldNotDeleteTheTask'), t));
    } finally {
      setDeleting(false);
    }
  };

  const openConfig = (field?: string) => {
    setNotice(null);
    setConfigOpen(true);
    if (field) requestAnimationFrame(() => document.getElementById(field)?.focus());
  };

  const cancelTitle = () => {
    setDraft((current) => current && task ? { ...current, title: task.title } : current);
    setEditingTitle(false);
    requestAnimationFrame(() => menuButtonRef.current?.focus());
  };

  const cancelDescription = () => {
    setDraft((current) => current && task ? { ...current, description: task.description ?? '' } : current);
    setEditingDescription(false);
    requestAnimationFrame(() => menuButtonRef.current?.focus());
  };

  /** What was typed is on the server, so this part goes back to reading. */
  const closeEditors = (scope?: SaveScope) => {
    if (!scope || scope === 'title') setEditingTitle(false);
    if (!scope || scope === 'description') setEditingDescription(false);
    if ((!scope || scope === 'properties') && !customFieldsDirty) setConfigOpen(false);
    if (scope === 'title' || scope === 'description') requestAnimationFrame(() => menuButtonRef.current?.focus());
  };

  const moveToColumn = async (columnId: string) => {
    if (!task || !onMoveTask || columnId === task.columnId || isArchived || dirty || moving) return;
    setMoving(true);
    try { await onMoveTask(task.id, columnId); } finally { setMoving(false); }
  };

  const mergeRemote = () => {
    if (!task || !draft || !remoteTask) return;
    const merged = rebaseDraft(draft, draftFrom(task), draftFrom(remoteTask));
    setTask(remoteTask); setDraft(merged); setRemoteTask(null);
    setError(null);
    setNotice(t('taskDetail.loadedTheLatestVersionAnd'));
  };


  const archiveTask = async () => {
    if (!task || isArchived || hasUnsaved || remoteTask || saving || savingRef.current || patchingEstimation || estimationControllerRef.current || deleting || actionControllerRef.current || archiveWait.active) return;
    const controller = new AbortController();
    actionControllerRef.current = controller;
    setArchiving(true);
    setError(null);
    try {
      const archivedTask = await setTaskArchived(request, task, true, controller.signal);
      if (!controller.signal.aborted) {
        setTask(archivedTask);
        setDraft(draftFrom(archivedTask));
        onArchiveChanged?.(archivedTask);
      }
    } catch (reason) {
      if (controller.signal.aborted) return;
      setError(errorText(reason, t));
      if (reason instanceof ApiError) {
        if (reason.status === 429) archiveWait.start(retryAfterSeconds(reason) ?? 5);
        if ([404, 409, 412].includes(reason.status) || reason.uncertain) {
          setLocalDetailRefreshVersion((value) => value + 1);
        }
      }
    } finally {
      if (!controller.signal.aborted) {
        actionControllerRef.current = null;
        setArchiving(false);
      }
    }
  };

  const dismissTopLayer = () => {
    if (configOpen && !confirmDelete && !confirmClose) {
      if (!saving) setConfigOpen(false);
      return;
    }
    requestClose();
  };

  const handleCancel = (event: React.SyntheticEvent<HTMLDialogElement>) => {
    event.preventDefault();
    dismissTopLayer();
  };

  // Browsers let a repeated Escape close a dialog without a cancelable event, which would skip the unsaved-changes guard.
  const handleEscape = (event: React.KeyboardEvent<HTMLDialogElement>) => {
    if (event.key !== 'Escape' || event.defaultPrevented || event.nativeEvent.isComposing) return;
    event.preventDefault();
    dismissTopLayer();
  };

  // The back gesture of a phone can do the same. The dialog comes back, and the guard asks.
  const handleNativeClose = () => {
    if (closingRef.current || dialogRef.current?.open) return;
    dialogRef.current?.showModal?.();
    dismissTopLayer();
  };


  const handleChecklistProgressChange = useCallback((completed: number, total: number) => {
    setTask((current) => current ? { ...current, checklistCompleted: completed, checklistTotal: total } : current);
    onChecklistProgressChange?.(taskId, completed, total);
  }, [onChecklistProgressChange, taskId]);


  const toggleWatch = async () => {
    if (!task || remoteDeleted || remoteUnavailable || watcherBusy || watcherWait.active || watchersLoading) return;
    if (watchersLoadFailed && watchers === null) {
      setWatchersReloadKey((value) => value + 1);
      return;
    }
    if (isArchived) return;
    const requestTaskId = task.id;
    watcherControllerRef.current?.abort();
    const controller = new AbortController();
    watcherControllerRef.current = controller;
    const currentlyWatching = Boolean(watchers?.watching);
    setWatcherBusy(true);
    setWatcherError(null);
    try {
      if (currentlyWatching) {
        await unsubscribeTaskWatcher(request, requestTaskId, controller.signal);
        if (controller.signal.aborted || activeTaskIdRef.current !== requestTaskId) return;
        setWatchers((current) => {
          const remainingIds = (current?.watcherIds ?? []).filter((id) => id !== user?.id);
          return {
            taskId: requestTaskId,
            watching: false,
            watcherCount: Math.max(0, (current?.watcherCount ?? 1) - 1),
            watcherIds: remainingIds,
          };
        });
      } else {
        const updated = await subscribeTaskWatcher(request, requestTaskId, controller.signal);
        if (controller.signal.aborted || activeTaskIdRef.current !== requestTaskId) return;
        setWatchers(updated);
      }
    } catch (reason) {
      if (controller.signal.aborted || activeTaskIdRef.current !== requestTaskId) return;
      const code = problemCode(reason);
      if (code === 'WATCHER_LIMIT_REACHED') {
        setWatcherError(t('taskDetail.theTaskHasReachedThe'));
      } else if (code === 'TASK_ARCHIVED' || code === 'BOARD_ARCHIVED') {
        setWatcherError(t('taskDetail.theTaskOrBoardIs'));
      } else if (code === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
        const waitSeconds = retryAfterSeconds(reason) ?? 5;
        watcherWait.start(waitSeconds);
        setWatcherError(t('taskDetail.youAreDoingThatToo', { waitSeconds }));
      } else {
        setWatcherError(errorText(reason, t));
      }
    } finally {
      if (watcherControllerRef.current === controller) {
        watcherControllerRef.current = null;
      }
      if (!controller.signal.aborted && activeTaskIdRef.current === requestTaskId) {
        setWatcherBusy(false);
      }
    }
  };

  const alerts = (error || watcherError || notice) && (
    <div ref={alertStripRef} className="space-y-2.5">
                  {watcherError && (
                    <div className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-3 text-xs font-medium text-rose-900" role="alert">
                      <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                      <span>{watcherError}</span>
                    </div>
                  )}
                  {error && (
                    <div
                      className={clsx(
                        'rounded-xl border p-3.5 text-sm',
                        remoteTask
                          ? 'border-amber-300 bg-amber-50/95 text-amber-950'
                          : 'border-rose-200 bg-rose-50 text-rose-900',
                      )}
                      role="alert"
                    >
                      <div className="flex items-start gap-2.5">
                        {remoteTask ? (
                          <AlertTriangleIcon className="mt-0.5 size-4 shrink-0 text-amber-600" />
                        ) : (
                          <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
                        )}
                        <div className="min-w-0 flex-1">
                          <p className="font-medium leading-5">{error}</p>
                          {remoteTask && (
                            <div className="mt-2.5 flex flex-wrap items-center gap-2.5">
                              <span className="text-xs text-amber-800">
                                {t('taskDetail.newVersion')}{' '}<strong className="font-mono-code">v{remoteTask.version}</strong>{' '}{t('taskDetail.isAvailableOnTheServer')}
                              </span>
                              <button
                                type="button"
                                onClick={mergeRemote}
                                className="inline-flex min-h-9 items-center gap-1.5 rounded-lg bg-amber-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-amber-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
                              >
                                <RefreshIcon className="size-3.5" />
                                <span>{t('taskDetail.loadTheNewVersionAnd')}</span>
                              </button>
                            </div>
                          )}
                        </div>
                      </div>
                    </div>
                  )}

                  {notice && (
                    <div className="flex items-center gap-2 rounded-xl border border-emerald-200 bg-emerald-50/90 px-3.5 py-2.5 text-sm font-medium text-emerald-900" role="status">
                      <CheckCircleIcon className="size-4 shrink-0 text-emerald-600" />
                      <span>{notice}</span>
                    </div>
                  )}
    </div>
  );
  const usable = task?.id === taskId && !!user && !remoteDeleted && !remoteUnavailable;
  const columnName = columns.find((column) => column.id === task?.columnId)?.name;
  const propertiesDirty = scopeDirty('properties');

  const assistantOpen = useAssistantStore((state) => state.open);
  const menuButtonRef = useRef<HTMLButtonElement>(null);
  const descriptionLong = [...(draft?.description ?? '')].length > 140 || (draft?.description ?? '').trim().includes('\n');
  const checklistTotal = task?.checklistTotal ?? 0;
  const checklistDone = task?.checklistCompleted ?? 0;
  const watchRetry = watchersLoadFailed && watchers === null;
  const watchLabel = watcherWait.active
    ? t('boardCalendar.waitS', { remaining: watcherWait.remaining })
    : watchRetry ? t('taskDetail.retryWatchStatus') : watchers?.watching ? t('taskDetail.watching') : t('taskDetail.watch');
  const badge = (tone: string, text: string) => <span className={clsx('rounded-full px-2 py-0.5 text-[11px] font-semibold leading-4', tone)}>{text}</span>;

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="task-detail-title"
      onCancel={handleCancel}
      onKeyDown={handleEscape}
      onClose={handleNativeClose}
      onClick={(event) => { if (event.target === event.currentTarget) requestClose(); }}
      className={clsx(
        'devflow-dialog m-auto max-h-[94dvh] w-[calc(100vw-16px)] max-w-none overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-canvas)] p-0 text-[var(--df-ink)] shadow-xl sm:w-[min(840px,calc(100vw-32px))]',
        // The assistant stands beside the task where there is room for both.
        assistantOpen && 'lg:!mr-[calc(440px+2rem)] lg:!w-[min(840px,calc(100vw-440px-3rem))]',
      )}
    >
      <LeaveGuard onBlocked={holdNavigation} blocks={({ currentLocation, nextLocation, historyAction }) => {
        // The page itself replaces the address when a link is used up or the session ends.
        if (!hasUnsaved || historyAction === 'REPLACE') return false;
        if (currentLocation.pathname !== nextLocation.pathname) return true;
        const linked = new URLSearchParams(nextLocation.search).get('task');
        return linked ? linked !== taskId : new URLSearchParams(currentLocation.search).get('task') === taskId;
      }} />
      <div inert={confirmClose} className="flex max-h-[94dvh] flex-col">
        <header inert={configOpen} className="flex shrink-0 items-center justify-between gap-2 px-4 pb-2 pt-3 sm:px-7 sm:pt-5">
          <div className="flex min-w-0 flex-wrap items-center gap-2 text-sm text-[var(--df-ink-secondary)]">
            <span className="sr-only">{t('taskDetail.taskDetails')}</span>
            {task && (
              <>
                <span className="font-mono-code text-xs text-[var(--df-ink-muted)]">{task.taskKey}</span>
                <span data-testid="task-detail-status" className="rounded-md bg-[var(--df-tint)] px-2 py-0.5 text-xs font-semibold text-[var(--df-on-tint)]">
                  {columnName ?? t((STATUS_CATEGORY_META[task.statusCategory] ?? STATUS_CATEGORY_META.TODO).key)}
                </span>
              </>
            )}
            {(task?.archived || remoteTask?.archived) && <Badge tone="warning">{t('common.archived')}</Badge>}
            {isArchived && (
              <Badge tone="warning">
                <LockIcon className="size-3" />
                <span>{t('taskDetail.viewOnly')}</span>
              </Badge>
            )}
            {hasUnsaved && !saving && (
              <Badge tone="warning">
                <span className="size-1.5 rounded-full bg-amber-500" aria-hidden="true" />
                <span>{t('taskDetail.unsaved')}</span>
              </Badge>
            )}
          </div>
          <div className="flex shrink-0 items-center gap-1.5">
            {([['taskDetail.previousTask', previousTaskId, ChevronLeftIcon], ['taskDetail.nextTask', nextTaskId, ChevronRightIcon]] as const).map(([label, id, Icon]) => (
              (previousTaskId || nextTaskId) && (
                <button key={label} type="button" disabled={!id} onClick={() => id && requestSelectTask(id, id === nextTaskId ? 'next' : 'previous')} aria-label={t(label)} title={t(label)}
                  className="grid size-9 place-items-center rounded-lg text-[var(--df-ink)] transition hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-40 pointer-coarse:size-11">
                  <Icon className="size-4" />
                </button>
              )
            ))}
            {!loading && task && (
              <button
                type="button"
                data-testid="task-watcher-toggle"
                aria-pressed={watchRetry ? undefined : Boolean(watchers?.watching)}
                disabled={remoteDeleted || remoteUnavailable || (isArchived && !watchRetry) || watcherBusy || watcherWait.active || watchersLoading}
                onClick={() => void toggleWatch()}
                title={watchRetry ? t('taskDetail.couldNotLoadTheWatch') : watchLabel}
                className={iconButtonClass}
              >
                {watcherBusy || watchersLoading
                  ? <LoadingSpinner className="size-4" />
                  : watchRetry ? <RefreshIcon className="size-4" /> : <BellIcon className="size-4" />}
                <span className="sr-only">
                  {watchLabel} (<span data-testid="task-watcher-count">{watchers !== null ? watchers.watcherCount : watchersLoadFailed ? '–' : 0}</span>)
                </span>
              </button>
            )}
            {!loading && task && (
              <MoreMenu label={t('taskDetail.moreActions')} testId="task-menu" buttonRef={menuButtonRef}>
                {(close) => (
                  <>
                    <button type="button" data-testid="task-configure" className={menuItemClass} aria-haspopup="dialog" onClick={() => { close(); openConfig(); }}>
                      {t('taskDetail.configure')}
                    </button>
                    {!isArchived && !editingTitle && (
                      <button type="button" data-testid="task-edit-title" className={menuItemClass} disabled={saving} onClick={() => { close(); setEditingTitle(true); }}>
                        {t('taskDetail.editTitle')}
                      </button>
                    )}
                    {!isArchived && !editingDescription && (
                      <button type="button" data-testid="task-edit-description" className={menuItemClass} disabled={saving}
                        onClick={() => { close(); setPreview(false); setEditingDescription(true); }}>
                        {t('taskDetail.editDescription')}
                      </button>
                    )}
                    {usable && <NotificationMuteMenu key={task.boardId} workspaceId={task.workspaceId} scope="TASK" targetId={taskId} align="end" tool />}
                  </>
                )}
              </MoreMenu>
            )}
            <button
              ref={closeButtonRef}
              type="button"
              onClick={requestClose}
              className={iconButtonClass}
              aria-label={t('taskDetail.closeTaskDetails')}
            >
              <XIcon className="size-4" />
            </button>
          </div>
        </header>

        {/* Loading State */}
        {loading && (
          <div className="grid min-h-72 place-items-center p-6" role="status">
            <div className="flex items-center gap-2.5 text-sm font-medium text-slate-600">
              <LoadingSpinner className="size-5 text-indigo-600" />
              <span>{t('taskDetail.loadingTaskDetails')}</span>
            </div>
          </div>
        )}

        {/* Load Error State */}
        {!loading && loadingError && (
          <div className="space-y-4 p-6">
            <div className="flex items-start gap-2.5 rounded-xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-900" role="alert">
              <AlertCircleIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
              <span>{loadingError}</span>
            </div>
            <button
              type="button"
              className="inline-flex min-h-10 items-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30"
              onClick={() => void loadTask()}
            >
              <RefreshIcon className="size-4" />
              <span>{t('common.reload')}</span>
            </button>
          </div>
        )}

        {!loading && task && draft && (
          // The browser cannot point at a field in a closed part of the form, so saveTask checks every value itself.
          <form noValidate
            onSubmit={(event) => {
              event.preventDefault();
              const submitter = (event.nativeEvent as SubmitEvent).submitter;
              void saveTask(submitter instanceof HTMLButtonElement && submitter.value ? submitter.value as SaveScope : undefined);
            }}
            onKeyDown={(event) => {
              // Enter would press the first save button of the form, whichever field the person is in.
              if (event.key !== 'Enter' || event.defaultPrevented || event.nativeEvent.isComposing || !(event.target instanceof HTMLInputElement)) return;
              event.preventDefault();
              const scope = event.target.closest<HTMLElement>('[data-save-scope]')?.dataset.saveScope;
              if (scope) void saveTask(scope as SaveScope);
            }}
            className="flex min-h-0 flex-1 flex-col">
            <div inert={configOpen} className="devflow-scroll min-h-0 flex-1 space-y-5 overflow-y-auto overflow-x-hidden px-4 pb-4 sm:px-7 sm:pb-7">
              {!configOpen && alerts}

              <div className="min-w-0 space-y-3.5">
                <h2 id="task-detail-title" className="min-w-0 wrap-anywhere text-xl font-bold leading-snug tracking-tight sm:text-2xl">
                  {task.title}
                </h2>
                {editingTitle && (
                  <div className="grid gap-2" data-save-scope="title">
                    <label className="grid gap-1 text-sm font-semibold">
                      {t('ai.boardDraft.taskTitlePlaceholder')}
                      <input
                        id="task-title-input"
                        autoFocus
                        required
                        maxLength={255}
                        disabled={isArchived || saving}
                        value={draft.title}
                        onFocus={(event) => event.target.select()}
                        onChange={(event) => setDraft({ ...draft, title: event.target.value })}
                        className="df-field min-h-10 w-full min-w-0 font-normal pointer-coarse:min-h-11"
                      />
                    </label>
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="tabular-nums text-xs text-[var(--df-ink-secondary)]">{[...draft.title.trim()].length}/255</span>
                      <button type="submit" value="title" className="df-tool df-tool-primary" disabled={saveBlocked || !scopeDirty('title')}>
                        {saving && <LoadingSpinner className="size-3.5" />}
                        {t(saving ? 'workspaceSettings.saving' : 'taskDetail.saveTitle')}
                      </button>
                      <button type="button" className="df-tool" disabled={saving} onClick={cancelTitle}>{t('common.cancel')}</button>
                    </div>
                  </div>
                )}

                <TaskMetaSummary
                  task={task}
                  priority={task.priority}
                  assigneeIds={resolveTaskAssigneeIds(task)}
                  startDate={task.startDate ?? null}
                  dueDate={task.dueDate}
                  customFields={customFields}
                  membersById={membersById}
                  currentUserId={user?.id}
                />

                <section className="min-w-0 space-y-1.5" aria-label={t('taskDetail.markdownDescription')}>
                  {editingDescription && (
                    <div className="flex min-h-7 flex-wrap items-center justify-between gap-2">
                      <label htmlFor="task-description" className="text-xs font-medium text-[var(--df-ink-secondary)]">
                        {t('taskDetail.description')}
                      </label>
                      <div className="inline-flex gap-1" role="group" aria-label={t('taskDetail.descriptionViewMode')}>
                        {([false, true] as const).map((mode) => (
                          <button key={String(mode)} type="button" onClick={() => setPreview(mode)} aria-pressed={preview === mode}
                            className="min-h-7 rounded-md px-2 text-xs font-medium aria-pressed:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                            {t(mode ? 'taskDetail.preview' : 'taskDetail.write')}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}
                  {editingDescription && !preview ? (
                    <textarea
                      id="task-description"
                      rows={6}
                      autoFocus
                      maxLength={10_000}
                      disabled={isArchived || saving}
                      value={draft.description}
                      onChange={(event) => setDraft({ ...draft, description: event.target.value })}
                      placeholder={t('createTask.requirementsAcceptanceCriteriaOrTechnical')}
                      className="df-field w-full resize-y bg-[var(--df-surface)] !py-2 text-sm leading-6"
                    />
                  ) : (
                    <div className={clsx('markdown-preview text-sm [&_p]:text-[var(--df-ink-secondary)]', !editingDescription && descriptionLong && !descriptionExpanded && 'line-clamp-2')}
                      data-testid="task-description-text" aria-label={editingDescription ? t('taskDetail.markdownDescriptionPreview') : undefined}>
                        <ReactMarkdown
                          remarkPlugins={[remarkGfm]}
                          components={{
                            img: ({ alt }) => (
                              <span className="rounded bg-amber-50 px-1.5 py-0.5 text-xs font-medium text-amber-800">
                                {t('taskDetail.externalImageNotLoaded')}{' '}{alt || t('taskDetail.noDescription')}]
                              </span>
                            ),
                            a: ({ href, children, ...props }) => (
                              <a {...props} href={href} target="_blank" rel="noopener noreferrer">{children}</a>
                            ),
                          }}
                        >
                          {draft.description || t('taskDetail.thisTaskHasNoDescription')}
                        </ReactMarkdown>
                    </div>
                  )}
                  {!editingDescription && descriptionLong && (
                    <button type="button" aria-expanded={descriptionExpanded} onClick={() => setDescriptionExpanded((value) => !value)}
                      className="min-h-7 text-sm font-semibold text-[var(--df-brand)] hover:underline pointer-coarse:min-h-11">
                      {t(descriptionExpanded ? 'taskDetail.showLess' : 'taskDetail.showMore')}
                    </button>
                  )}
                  {editingDescription && (
                    <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--df-ink-secondary)]">
                      <span>
                        <span className="tabular-nums">{[...draft.description].length.toLocaleString(t('board.numberLocale'))}/{(10_000).toLocaleString(t('board.numberLocale'))}</span>
                        {' · '}{t('taskDetail.listsTablesAndMarkdownCode')}
                      </span>
                      <span className="flex gap-1.5">
                        <button type="button" className="df-tool" disabled={saving} onClick={cancelDescription}>{t('common.cancel')}</button>
                        <button type="submit" value="description" className="df-tool df-tool-primary" disabled={saveBlocked || !scopeDirty('description')}>
                          {saving && <LoadingSpinner className="size-3.5" />}
                          {t(saving ? 'workspaceSettings.saving' : 'taskDetail.saveDescription')}
                        </button>
                      </span>
                    </div>
                  )}
                </section>

                <div className="space-y-2">
                  <div className="flex min-w-0 items-center gap-3 text-sm">
                    <span className="font-semibold">Checklist</span>
                    {checklistTotal > 0 && (
                      <>
                        <span className="h-1.5 min-w-0 flex-1 overflow-hidden rounded-full bg-[var(--df-surface-subtle)] sm:max-w-44" aria-hidden="true">
                          <span className="block h-full rounded-full bg-[var(--success)]" style={{ width: `${Math.round((checklistDone / checklistTotal) * 100)}%` }} />
                        </span>
                        <span className="tabular-nums text-[var(--df-ink-muted)]">{t('taskDetail.checklistDone', { done: checklistDone, total: checklistTotal })}</span>
                      </>
                    )}
                    <button type="button" data-testid="task-checklist-toggle" aria-expanded={checklistOpen} aria-controls={`${tabsId}-checklist`}
                      onClick={() => setChecklistOpen((open) => !open)}
                      className="min-h-7 font-semibold text-[var(--df-brand)] hover:underline pointer-coarse:min-h-11">
                      {t(checklistOpen ? 'taskDetail.collapse' : 'taskDetail.open')}
                    </button>
                  </div>
                  <div id={`${tabsId}-checklist`} hidden={!checklistOpen} className={FLAT_SECTION}>
                    <TaskChecklistSection
                      taskId={task.id}
                      canEdit={!isArchived && !saving}
                      refreshVersion={checklistRefreshVersion}
                      onProgressChange={handleChecklistProgressChange}
                      onDirtyChange={setChecklistDirty}
                    />
                  </div>
                </div>
              </div>

              {isArchived && (
                    <div className="flex items-start gap-2.5 rounded-2xl border border-amber-200/90 bg-amber-50/90 p-3.5 text-xs leading-5 text-amber-950">
                      <LockIcon className="mt-0.5 size-4 shrink-0 text-amber-700" />
                      <p>
                        {remoteDeleted || remoteUnavailable
                          ? t('taskDetail.theTaskIsNoLonger')
                          : t('taskDetail.theBoardIsArchivedOr')}
                      </p>
                    </div>
                  )}

              <div className="min-w-0 space-y-4">
                <TaskTabs prefix={tabsId} label={t('taskDetail.taskDetails')} selected={activeTab}
                  onSelect={(tab) => setChosenTab({ taskId, tab })}
                  items={[
                    { tab: 'ai', label: 'AI', badge: ci.data?.state === 'FAILING' ? badge('bg-rose-50 text-rose-700', t('taskDetail.badgeFailing'))
                      : ci.data?.state === 'FIXED' ? badge('bg-emerald-50 text-emerald-700', t('taskDetail.badgeFixed')) : null },
                    { tab: 'comments', label: t('taskComments.tab'), badge: thread.comments.length > 0
                      ? badge('bg-[var(--df-surface-subtle)] tabular-nums text-[var(--df-ink-secondary)]', `${thread.comments.length}${thread.commentPage + 1 < thread.commentTotalPages ? '+' : ''}`) : null },
                    { tab: 'git', label: t('taskDetail.tabGit') },
                    { tab: 'activity', label: t('taskDetail.tabActivity') },
                  ]} />
                {/* Every tab stays mounted, so an upload or a half-typed text survives a change of tab. */}
                <div onPointerDownCapture={keepTab} onFocusCapture={keepTab}>
                  <div role="tabpanel" id={panelId(tabsId, 'ai')} aria-labelledby={tabId(tabsId, 'ai')} hidden={activeTab !== 'ai'}>
                    <TaskAiTab key={task.id} task={task} ci={ci} canEdit={!isArchived} refreshVersion={gitActivityRefreshVersion}
                      membersById={membersById} boardTasks={boardTasks} onSelectTask={onSelectTask ? requestSelectTask : undefined} />
                  </div>
                  <div role="tabpanel" id={panelId(tabsId, 'comments')} aria-labelledby={tabId(tabsId, 'comments')} hidden={activeTab !== 'comments'}>
                    <TaskCommentsTab model={thread} taskId={taskId} membersById={membersById} canEdit={canEdit && !saving} isArchived={isArchived}
                      moderator={moderator} remoteDeleted={remoteDeleted} remoteUnavailable={remoteUnavailable} />
                  </div>
                  <div role="tabpanel" id={panelId(tabsId, 'git')} aria-labelledby={tabId(tabsId, 'git')} hidden={activeTab !== 'git'} className="space-y-3">
                    <div className={FLAT_SECTION}>
                      <TaskGitActivitySection workspaceId={task.workspaceId} taskId={task.id} refreshVersion={gitActivityRefreshVersion} />
                    </div>
                    {usable && (
                      <div className="border-t border-[var(--df-border)] pt-3">
                        {/* GitHub answers this one, so it is asked only when somebody opens it. */}
                        <button type="button" data-testid="task-pull-request-toggle" className="df-tool" aria-expanded={pullRequestOpen}
                          aria-controls={`${tabsId}-pull-request-panel`} onClick={() => setPullRequestOpen((open) => !open)}>
                          {t('taskDetail.reviewsAndChecks')}
                          <ChevronDownIcon className={clsx('size-3 transition', pullRequestOpen && 'rotate-180')} />
                        </button>
                        <div id={`${tabsId}-pull-request-panel`} hidden={!pullRequestOpen} className="pt-3">
                          {pullRequestOpen && <TaskPullRequestPanel
                            key={JSON.stringify([sessionGeneration, user.id, task.workspaceId, taskId])}
                            workspaceId={task.workspaceId} taskId={taskId} boardId={task.boardId} />}
                        </div>
                      </div>
                    )}
                  </div>
                  <div role="tabpanel" id={panelId(tabsId, 'activity')} aria-labelledby={tabId(tabsId, 'activity')} hidden={activeTab !== 'activity'} className={FLAT_SECTION}>
                    <TaskActivityHistorySection
                      taskId={task.id}
                      membersById={membersById}
                      refreshKey={`${task.version}:${thread.comments.length}:${commentsRefreshKey}:${gitActivityRefreshVersion}:${linksRefreshVersion}:${localLinksRefreshVersion}`}
                    />
                  </div>
                </div>
              </div>
            </div>

            {!configOpen && (propertiesDirty || customFieldsDirty) && (
              <footer className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-t border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 sm:px-5">
                <span className="flex items-center gap-2 text-xs font-medium text-amber-800" role="status">
                  <span className="size-2 rounded-full bg-amber-500" aria-hidden="true" />
                  {t('taskDetail.unsavedConfiguration')}
                </span>
                <span className="flex gap-2">
                  <button type="button" className="df-tool" onClick={() => setConfigOpen(true)}>{t('taskDetail.openConfiguration')}</button>
                  {propertiesDirty && (
                    <button type="submit" value="properties" className="df-tool df-tool-primary" disabled={saveBlocked}>
                      {t(saving ? 'workspaceSettings.saving' : 'taskDetail.saveProperties')}
                    </button>
                  )}
                </span>
              </footer>
            )}

            <TaskConfigPanel open={configOpen} taskKey={task.taskKey} onClose={() => { if (!saving) setConfigOpen(false); }}>
              {configOpen && alerts}
              <section data-save-scope="properties" className={`space-y-3 ${taskPanelClass}`}>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className={CONFIG_HEADING}>{t('taskDetail.properties')}</h3>
                  <div className="flex flex-wrap gap-1.5">
                {!isArchived && onArchiveChanged && (
                  <button type="button" onClick={() => void archiveTask()}
                    disabled={hasUnsaved || !!remoteTask || saving || patchingEstimation || deleting || archiving || archiveWait.active}
                    className="df-tool">
                    <ArchiveIcon className="size-4" />
                    {archiveWait.active ? t('aiBoardDraft.tryAgainInSeconds', { remaining: archiveWait.remaining }) : t('taskDetail.archiveCard')}
                  </button>
                )}
                {!isArchived && (
                  <button
                    type="button"
                    onClick={() => setConfirmDelete(true)}
                    disabled={saving || patchingEstimation || deleting || archiving || commentActionBusy || deleteWait.active}
                    aria-label={t('ai.boardDraft.removeTask')}
                    className="df-tool !text-rose-700"
                  >
                    <TrashIcon className="size-4" />
                    <span>{deleteWait.active ? t('aiBoardDraft.tryAgainInSeconds', { remaining: deleteWait.remaining }) : t('boardLabels.delete')}</span>
                  </button>
                )}
                  </div>
                </div>
                {columns.length > 0 && onMoveTask && (
                  <label className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                    <span>{t('taskDetail.column')}</span>
                    <select id="task-column-select" value={task.columnId} disabled={isArchived || dirty || saving || patchingEstimation || archiving || deleting || moving}
                      title={dirty ? t('taskDetail.saveBeforeMoving') : undefined}
                      onChange={(event) => void moveToColumn(event.target.value)}
                      className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60">
                      {columns.map((column) => <option key={column.id} value={column.id}>{column.name}</option>)}
                    </select>
                  </label>
                )}
                    <label className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                      <span>{t('createTask.priority')}</span>
                      <select
                        id="task-priority-select"
                        disabled={isArchived || saving}
                        value={draft.priority}
                        onChange={(event) => setDraft({ ...draft, priority: event.target.value as TaskPriority })}
                        className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60"
                      >
                        {PRIORITIES.map((item) => (
                          <option key={item} value={item}>{t(PRIORITY_KEY[item])}</option>
                        ))}
                      </select>
                    </label>

                    <div className="space-y-3">
                      <label className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                        <span>
                          {t('createTask.issueType')}
                        </span>
                        <select
                          id="task-issue-type-select"
                          aria-label={t('createTask.issueType')}
                          disabled={isArchived || saving || patchingEstimation || archiving || deleting || estimationWait.active}
                          value={task.issueType ?? 'TASK'}
                          onChange={(event) => void handlePatchEstimation({ issueType: event.target.value as TaskIssueType })}
                          className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60"
                        >
                          {ISSUE_TYPES.map((item) => (
                            <option key={item} value={item}>{t(ISSUE_TYPE_KEY[item])}</option>
                          ))}
                        </select>
                      </label>

                      <label className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                        <span>
                          Story Points
                        </span>
                        <select
                          id="task-story-points-select"
                          aria-label="Story Points"
                          disabled={isArchived || saving || patchingEstimation || archiving || deleting || estimationWait.active}
                          value={task.storyPoints != null ? String(task.storyPoints) : ''}
                          onChange={(event) => {
                            const raw = event.target.value;
                            void handlePatchEstimation({ storyPoints: raw ? Number(raw) : null });
                          }}
                          className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60"
                        >
                          <option value="">{t('taskDetail.notSet')}</option>
                          {FIBONACCI_STORY_POINTS.map((points) => (
                            <option key={points} value={String(points)}>{points}</option>
                          ))}
                        </select>
                      </label>
                    </div>
                    {estimationError && (
                      <p className="flex items-start gap-1.5 text-[11px] font-medium text-rose-700" role="alert">
                        <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0" />
                        <span>{estimationError}</span>
                      </p>
                    )}

                    <div className="grid items-start gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                      <span className="sm:pt-1">{t('boardList.assignee')}</span>
                      <div className="min-w-0 space-y-2">
                      <div className="relative">
                        <SearchIcon className="pointer-events-none absolute left-3 top-1/2 size-3.5 -translate-y-1/2 text-slate-400" />
                        <input
                          type="search"
                          aria-label={t('taskDetail.searchAssignees')}
                          disabled={isArchived || saving}
                          value={memberQuery}
                          onChange={(event) => setMemberQuery(event.target.value)}
                          placeholder={t('taskDetail.searchMembers')}
                          className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white py-2 pl-8 pr-3 text-xs text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                        />
                      </div>
                      <TaskAssigneeMultiPicker
                        id="task-assignee-select"
                        label={t('bulkActionToolbar.selectAssignee')}
                        selectedIds={draft.assigneeIds}
                        members={members}
                        disabled={isArchived || saving || (membersLoading && members.length === 0)}
                        onChange={(nextIds) => setDraft({ ...draft, assigneeIds: nextIds })}
                      />
                      {membersLoading && <span className="block text-xs text-slate-500" role="status">{t('taskDetail.loadingMembers')}</span>}
                      {membersError && <span className="block text-xs text-rose-700" role="alert">{membersError}</span>}
                      {memberPage + 1 < memberTotalPages && (
                        <button
                          type="button"
                          disabled={membersLoading}
                          onClick={() => void loadMoreMembers()}
                          className="text-xs font-semibold text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                        >
                          {t('taskDetail.loadMoreMembers')}
                        </button>
                      )}
                      </div>
                    </div>

                    <div className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                      <label htmlFor="task-start-input">{t('boardTimeline.startDate')}</label>
                      <div className="min-w-0 space-y-1">
                        <div className="flex items-center gap-2">
                      <input
                        id="task-start-input"
                        type="datetime-local"
                        disabled={isArchived || saving}
                        value={draft.startLocal}
                        onChange={(event) => setDraft({ ...draft, startLocal: event.target.value })}
                        className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60"
                      />
                        {!isArchived && draft.startLocal && (
                          <button
                            type="button"
                            onClick={() => setDraft({ ...draft, startLocal: '' })}
                            className="shrink-0 rounded-md px-1.5 text-[11px] underline underline-offset-2 hover:text-rose-700 focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
                          >
                            {t('boardTimeline.clearDate')}
                          </button>
                        )}
                        </div>
                      </div>
                    </div>

                    <div className="grid items-center gap-1.5 text-xs text-[var(--df-ink-secondary)] sm:grid-cols-[5.5rem_minmax(0,1fr)]">
                      <label htmlFor="task-due-input">{t('boardTaskPreview.dueDate')}</label>
                      <div className="min-w-0 space-y-1">
                        <div className="flex items-center gap-2">
                      <input
                        id="task-due-input"
                        type="datetime-local"
                        disabled={isArchived || saving}
                        value={draft.dueLocal}
                        onChange={(event) => setDraft({ ...draft, dueLocal: event.target.value })}
                        className="df-field min-h-9 w-full bg-[var(--df-surface)] text-sm pointer-coarse:min-h-11 disabled:cursor-not-allowed disabled:opacity-60"
                      />
                        {!isArchived && draft.dueLocal && (
                          <button
                            type="button"
                            onClick={() => setDraft({ ...draft, dueLocal: '' })}
                            className="shrink-0 rounded-md px-1.5 text-[11px] underline underline-offset-2 hover:text-rose-700 focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11"
                          >
                            {t('boardTimeline.clearDueDate')}
                          </button>
                        )}
                        </div>
                      <span className="block text-[11px] text-slate-500">{t('taskDetail.timeZone', { timezone })}</span>
                      </div>
                    </div>

                {!isArchived && (
                  <button type="submit" className="df-tool df-tool-primary w-full justify-center" value="properties" disabled={saveBlocked || !propertiesDirty}>
                    {saving && <LoadingSpinner className="size-3.5" />}
                    {t(saving ? 'workspaceSettings.saving' : 'taskDetail.saveProperties')}
                  </button>
                )}
                <div className="border-t border-[var(--df-border)] pt-3">
                    <TaskLabelPicker
                      boardId={task.boardId}
                      taskId={task.id}
                      labels={task.labels ?? []}
                      canEdit={!isArchived && !saving}
                      catalogRefreshVersion={labelCatalogRefreshVersion}
                      onChange={(labels) => setTask((current) => current ? { ...current, labels } : current)}
                    />
                </div>
              </section>
              <TaskDependenciesSection
                    taskId={task.id}
                    canEdit={!isArchived && !saving}
                    boardTasks={boardTasks}
                    refreshVersion={linksRefreshVersion}
                    onSelectTask={onSelectTask ? requestSelectTask : undefined}
                    onBlockedStateChange={(blockedByCount, blocked) => {
                      const current = taskRef.current;
                      if (!current || (current.blockedByCount === blockedByCount && current.blocked === blocked)) {
                        return;
                      }
                      const updated = { ...current, blockedByCount, blocked };
                      setTask(updated);
                      onSaved(updated);
                    }}
                    onLinksChanged={(relatedColumnId) => {
                      setLocalLinksRefreshVersion((version) => version + 1);
                      if (!onLinksChanged) return;
                      const columns = new Set<string>();
                      if (taskRef.current?.columnId) columns.add(taskRef.current.columnId);
                      if (relatedColumnId) columns.add(relatedColumnId);
                      onLinksChanged([...columns]);
                    }}
                  />
                    <TaskCustomFieldsSection
                      taskId={task.id}
                      canEdit={!isArchived && !saving}
                      refreshVersion={detailRefreshKey}
                      onDirtyChange={setCustomFieldsDirty}
                      onFieldsChange={setCustomFields}
                    />
              <dl className="space-y-2.5 border-t border-slate-200/80 pt-3.5 text-xs">
                      <div className="flex items-center justify-between gap-2">
                        <dt className="text-slate-500">{t('boardTaskPreview.status')}</dt>
                        <dd><StatusCategoryBadge category={task.statusCategory} /></dd>
                      </div>
                      <div className="flex items-center justify-between gap-2">
                        <dt className="text-slate-500">{t('taskDetail.version')}</dt>
                        <dd className="font-mono-code font-semibold text-slate-700">v{task.version}</dd>
                      </div>
                      <div className="flex items-center justify-between gap-2">
                        <dt className="text-slate-500">{t('taskDetail.created')}</dt>
                        <dd className="tabular-nums font-medium text-slate-700">
                          {new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium' }).format(new Date(task.createdAt))}
                        </dd>
                      </div>
                      <div className="flex items-center justify-between gap-2">
                        <dt className="text-slate-500">{t('taskDetail.updated')}</dt>
                        <dd className="tabular-nums font-medium text-slate-700">
                          {new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(task.updatedAt))}
                        </dd>
                      </div>
                    </dl>
            </TaskConfigPanel>
          </form>
        )}
      </div>

      {/* Unsaved Changes Confirmation Dialog */}
      {confirmClose && (
        <div
          className="fixed inset-0 z-[1001] grid place-items-center bg-slate-950/50 p-4 backdrop-blur-xs"
          role="presentation"
          onKeyDown={(event) => {
            if (event.key === 'Tab') {
              const buttons = event.currentTarget.querySelectorAll('button');
              const first = buttons[0];
              const last = buttons[buttons.length - 1];
              if (event.target === (event.shiftKey ? first : last)) {
                event.preventDefault();
                (event.shiftKey ? last : first).focus();
              }
            }
            if (event.key === 'Escape') {
              event.preventDefault();
              event.stopPropagation();
              dismissConfirmClose();
            }
          }}
        >
          <section
            role="alertdialog"
            aria-modal="true"
            aria-labelledby="discard-title"
            className="w-full max-w-sm rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl"
          >
            <div className="flex items-start gap-3">
              <div className="grid size-10 shrink-0 place-items-center rounded-xl bg-amber-50 text-amber-600 ring-1 ring-inset ring-amber-200">
                <AlertTriangleIcon className="size-5" />
              </div>
              <div>
                <h3 id="discard-title" className="text-base font-bold text-slate-950">{t('taskDetail.discardUnsavedChanges')}</h3>
                <p className="mt-1.5 text-sm leading-5 text-slate-600">
                  {t('taskDetail.yourChangesToTheTask')}
                </p>
              </div>
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                ref={discardCancelBtnRef}
                type="button"
                onClick={dismissConfirmClose}
                className="inline-flex min-h-10 items-center rounded-xl border border-slate-300 bg-white px-3.5 py-2 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                {t('taskDetail.keepEditing')}
              </button>
              <button
                type="button"
                onClick={discardAndLeave}
                className="inline-flex min-h-10 items-center rounded-xl bg-rose-600 px-3.5 py-2 text-sm font-semibold text-white transition hover:bg-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
              >
                {t('taskDetail.discardChanges')}
              </button>
            </div>
          </section>
        </div>
      )}

      {/* Delete Task Confirmation Dialog */}
      {confirmDelete && (
        <div
          className="fixed inset-0 z-[1001] grid place-items-center bg-slate-950/50 p-4 backdrop-blur-xs"
          role="presentation"
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              event.stopPropagation();
              if (!deleting) setConfirmDelete(false);
            }
          }}
        >
          <section
            role="alertdialog"
            aria-modal="true"
            aria-labelledby="delete-task-title"
            className="w-full max-w-sm rounded-2xl border border-slate-200 bg-white p-5 shadow-2xl"
          >
            <div className="flex items-start gap-3">
              <div className="grid size-10 shrink-0 place-items-center rounded-xl bg-rose-50 text-rose-600 ring-1 ring-inset ring-rose-200">
                <TrashIcon className="size-5" />
              </div>
              <div>
                <h3 id="delete-task-title" className="text-base font-bold text-slate-950">
                  {t('taskDetail.deleteThisTask')}
                </h3>
                <p className="mt-1.5 text-sm leading-5 text-slate-600">
                  {task ? `${task.taskKey} — ${task.title}` : ''}
                </p>
              </div>
            </div>
            <div className="mt-5 flex justify-end gap-2">
              <button
                ref={deleteCancelBtnRef}
                type="button"
                disabled={deleting}
                onClick={() => setConfirmDelete(false)}
                className="inline-flex min-h-10 items-center rounded-xl border border-slate-300 bg-white px-3.5 py-2 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {t('common.cancel')}
              </button>
              <button
                type="button"
                onClick={handleDeleteConfirm}
                disabled={deleting}
                className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-rose-600 px-3.5 py-2 text-sm font-semibold text-white shadow-xs shadow-rose-600/20 transition hover:bg-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
              >
                {deleting ? <LoadingSpinner className="size-4 text-white" /> : <TrashIcon className="size-4" />}
                <span>{deleting ? t('boardCustomFields.deleting') : t('ai.boardDraft.removeTask')}</span>
              </button>
            </div>
          </section>
        </div>
      )}
    </dialog>
  );
}
