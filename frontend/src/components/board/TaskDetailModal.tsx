import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import clsx from 'clsx';
import { createTaskComment, deleteTask, deleteTaskComment, editTaskComment, getTaskDetail, getTaskWatchers, listTaskComments, listWorkspaceMembers, patchTaskEstimation, setTaskArchived, subscribeTaskWatcher, unsubscribeTaskWatcher, updateTaskDetail } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { NotificationMuteMenu } from '../notification/NotificationMuteMenu';
import { MAX_COMMENT_MENTIONS, commentSegments, findMentionTrigger, insertMention, pruneDraftMentions, serializeMentions, type DraftMention } from '../../board/commentMentions';
import { boardCrudErrorMessage, validateScheduleRange } from '../../board/boardValidation';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError, FIBONACCI_STORY_POINTS, type CommentReactionSummary, type TaskComment, type TaskCommentPage, type TaskDetail, type TaskIssueType, type TaskListItem, type TaskPriority, type TaskWatchersResponse, type WorkspaceMember, type WorkspaceSummary } from '../../types/board';
import { removeTaskPullRequests, removeWorkspacePullRequests } from '../../stores/taskPullRequestCache';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  ArchiveIcon,
  CalendarIcon,
  CheckCircleIcon,
  EditPencilIcon,
  EyeIcon,
  LockIcon,
  MessageSquareIcon,
  RefreshIcon,
  SearchIcon,
  SendIcon,
  TrashIcon,
  XIcon,
} from '../common/Icons';
import {
  Avatar,
  Badge,
  BlockedBadge,
  ISSUE_TYPE_LABEL,
  IssueTypeBadge,
  LoadingSpinner,
  PRIORITY_LABEL,
  PriorityBadge,
  StatusCategoryBadge,
  StoryPointsBadge,
} from '../common/UiPrimitives';
import { CommentReactionsBar } from './CommentReactionsBar';
import { TaskActivityHistorySection } from './TaskActivityHistorySection';
import { TaskAttachmentsSection } from './TaskAttachmentsSection';
import { TaskChecklistSection } from './TaskChecklistSection';
import { TaskCustomFieldsSection } from './TaskCustomFieldsSection';
import { TaskDependenciesSection } from './TaskDependenciesSection';
import { TaskGitActivitySection, type FailedCiState } from './TaskGitActivitySection';
import { TaskAiFixSection } from './TaskAiFixSection';
import { TaskSummarySection } from './TaskSummarySection';
import { TaskLabelPicker } from './TaskLabelPicker';
import { TaskPullRequestPanel } from './TaskPullRequestPanel';
import { TaskAssigneeMultiPicker } from './TaskAssigneeMultiPicker';
import { AssigneeAvatarStack } from './AssigneeAvatarStack';
import { resolveTaskAssigneeIds, sameAssigneeIdList } from '../../board/boardValidation';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';
import { taskPanelClass, taskPanelHeadingClass } from './taskPanel';

type Draft = {
  title: string;
  description: string;
  priority: TaskPriority;
  assigneeIds: string[];
  startLocal: string;
  dueLocal: string;
};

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

function errorText(reason: unknown, t: Translate) {
  if (reason instanceof ApiError) {
    const code = problemCode(reason);
    if (code === 'INVALID_DATE_RANGE') return t('boardValidation.theStartDateMustBe');
    if (reason.status === 401) return t('taskDetail.yourSessionHasExpiredSign');
    if (reason.status === 403) return t('taskDetail.youDoNotHavePermission');
    if (reason.status === 404) return t('taskDetail.theTaskNoLongerExists');
    if (reason.status === 409) return t('taskDetail.theBoardIsBeingUpdated');
    if (reason.status === 412) return t('taskDetail.someoneElseUpdatedTheTask');
    if (reason.status === 413) return t('taskDetail.theContentIsLargerThan');
    if (reason.status === 428) return t('boardValidation.loadTheLatestVersionOf');
    if (reason.status === 429) return t('boardBulkErrors.youAreDoingThatToo', { value: reason.problem?.retryAfterSeconds ?? 5 });
    if (reason.status === 0 || reason.uncertain) return t('taskDetail.itIsUnknownWhetherThe');
    return boardCrudErrorMessage(reason, undefined, t);
  }
  if (reason instanceof Error && reason.message) return reason.message;
  return t('taskDetail.couldNotReachTheServer');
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

function commentTimestamp(comment: TaskComment) {
  // The server sorts by the full Instant, which can have more precision than Date.
  return comment.createdAt.replace(/(?:\.(\d+))?Z$/, (_suffix, fraction: string | undefined) =>
    `.${(fraction ?? '').padEnd(9, '0')}Z`);
}

function compareComments(left: TaskComment, right: TaskComment) {
  return commentTimestamp(left).localeCompare(commentTimestamp(right)) || left.id.localeCompare(right.id);
}

async function findOffPageComment(
  comment: TaskComment, firstPage: number, totalPages: number, readPage: (page: number) => Promise<TaskCommentPage>,
) {
  let low = firstPage;
  let high = totalPages - 1;
  while (low <= high) {
    const page = low + Math.floor((high - low) / 2);
    const { items } = await readPage(page);
    if (!items.length || compareComments(comment, items[0]) < 0) {
      high = page - 1;
    } else if (compareComments(comment, items[items.length - 1]) > 0) {
      low = page + 1;
    } else {
      return items.find((item) => item.id === comment.id);
    }
  }
}

async function readCommentWindow(
  pageCount: number,
  sent: Iterable<TaskComment>,
  fetchPage: (page: number) => Promise<TaskCommentPage>,
  isCurrent: () => boolean,
) {
  const reads = new Map<number, Promise<TaskCommentPage>>();
  const readPage = (page: number) => {
    const current = reads.get(page);
    if (current) return current;
    const next = fetchPage(page);
    reads.set(page, next);
    return next;
  };
  const pages = await Promise.all(Array.from({ length: pageCount }, (_, page) => readPage(page)));
  if (!isCurrent()) return null;
  const totalPages = pages[0]?.totalPages ?? 0;
  const latest = new Map(pages.flatMap((page) => page.items).map((comment) => [comment.id, comment]));
  const confirmed = new Map<string, TaskComment>();
  let missing = false;
  for (const comment of sent) {
    if (latest.has(comment.id)) continue;
    const current = await findOffPageComment(comment, pageCount, totalPages, readPage);
    if (!isCurrent()) return null;
    if (current) confirmed.set(current.id, current);
    else missing = true;
  }
  return { latest, confirmed, totalPages, missing };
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
  onSelectTask?(taskId: string): void;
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
  onSelectTask,
  onLinksChanged,
  onChecklistProgressChange,
  onClose,
  onSaved,
  onDeleted,
}: TaskDetailModalProps) {
  const t = useStableT();
  const { request, user, sessionGeneration } = useAuth();
  const tabsId = useId();
  const [detailTab, setDetailTab] = useState<'details' | 'pull-request'>('details');
  const dialogRef = useRef<HTMLDialogElement>(null);
  const closeButtonRef = useRef<HTMLButtonElement>(null);
  const returnFocusRef = useRef<HTMLElement | null>(null);
  const focusRestoredRef = useRef(false);
  const confirmCloseReturnFocusRef = useRef<HTMLElement | null>(null);
  const commentInputRef = useRef<HTMLTextAreaElement>(null);
  const commentsListRef = useRef<HTMLUListElement>(null);
  const discardCancelBtnRef = useRef<HTMLButtonElement>(null);
  const [task, setTask] = useState<TaskDetail | null>(null);
  const [failedCi, setFailedCi] = useState<{ taskId: string; state: FailedCiState } | null>(null);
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
  const [pendingSelectTaskId, setPendingSelectTaskId] = useState<string | null>(null);
  const [memberQuery, setMemberQuery] = useState('');
  const [members, setMembers] = useState<WorkspaceMember[]>([]);
  const [memberPage, setMemberPage] = useState(0);
  const [memberTotalPages, setMemberTotalPages] = useState(0);
  const [membersLoading, setMembersLoading] = useState(false);
  const [membersError, setMembersError] = useState<string | null>(null);
  const [comments, setComments] = useState<TaskComment[]>([]);
  const [commentPage, setCommentPage] = useState(0);
  const [commentTotalPages, setCommentTotalPages] = useState(0);
  const [commentsLoading, setCommentsLoading] = useState(false);
  const [commentsError, setCommentsError] = useState<string | null>(null);
  const [commentEdit, setCommentEdit] = useState<{ base: TaskComment; draft: string } | null>(null);
  const [commentToDelete, setCommentToDelete] = useState<TaskComment | null>(null);
  const [commentActionBusy, setCommentActionBusy] = useState(false);
  const [commentActionError, setCommentActionError] = useState<string | null>(null);
  const commentWait = useCountdown();
  const [archiving, setArchiving] = useState(false);
  const archiveWait = useCountdown();
  const actionControllerRef = useRef<AbortController | null>(null);
  const estimationControllerRef = useRef<AbortController | null>(null);
  const [commentDraft, setCommentDraft] = useState('');
  const [draftMentions, setDraftMentions] = useState<DraftMention[]>([]);
  const [mentionQuery, setMentionQuery] = useState<string | null>(null);
  const [mentionResults, setMentionResults] = useState<WorkspaceMember[]>([]);
  const [mentionIndex, setMentionIndex] = useState(0);
  const [mentionLoading, setMentionLoading] = useState(false);
  const [mentionError, setMentionError] = useState<string | null>(null);
  const [sendingComment, setSendingComment] = useState(false);
  const [commentNotice, setCommentNotice] = useState<string | null>(null);
  const [remoteUnavailable, setRemoteUnavailable] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const deleteWait = useCountdown();
  const deleteCancelBtnRef = useRef<HTMLButtonElement>(null);
  const [localDetailRefreshVersion, setLocalDetailRefreshVersion] = useState(0);
  const [localCommentsRefreshVersion, setLocalCommentsRefreshVersion] = useState(0);
  const [localLinksRefreshVersion, setLocalLinksRefreshVersion] = useState(0);
  const [localChecklistRefreshVersion, setLocalChecklistRefreshVersion] = useState(0);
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
  const commentPageRef = useRef(commentPage);
  // Successful sends can land beyond the oldest-first pages the viewer has opened.
  const confirmedSendsRef = useRef(new Map<string, TaskComment>());
  const savingRef = useRef(false);
  const sendingCommentRef = useRef(false);
  const pendingDetailRefreshRef = useRef(false);
  const pendingCommentsRefreshRef = useRef(false);
  const detailRequestSequenceRef = useRef(0);
  const commentsRequestSequenceRef = useRef(0);

  taskRef.current = task;
  draftRef.current = draft;
  commentPageRef.current = commentPage;
  activeTaskIdRef.current = taskId;

  const dirty = Boolean(task && draft && !sameDraft(draft, draftFrom(task)));
  const commentDirty = Boolean(commentDraft.trim());
  const hasUnsaved = dirty || commentDirty || customFieldsDirty || Boolean(commentEdit && commentEdit.draft !== commentEdit.base.content);
  const latestEditedComment = commentEdit && comments.find((comment) => comment.id === commentEdit.base.id);
  const commentVersionChanged = latestEditedComment?.version !== commentEdit?.base.version;
  // The save button sits below a scrolled task, so bring the answer to a failed save into view.
  const alertStripRef = useRef<HTMLDivElement>(null);
  const [failedSaves, setFailedSaves] = useState(0);
  useEffect(() => {
    if (failedSaves > 0) alertStripRef.current?.scrollIntoView?.({ block: 'nearest' });
  }, [failedSaves]);

  const isArchived = !canEdit || remoteDeleted || remoteUnavailable || Boolean(remoteTask?.archived ?? task?.archived);
  const moderator = workspaceRole === 'ADMIN' || workspaceRole === 'OWNER';
  const timezone = useMemo(() => Intl.DateTimeFormat().resolvedOptions().timeZone || 'UTC', []);
  const membersById = useMemo(() => new Map(members.map((member) => [member.userId, member])), [members]);
  const detailRefreshKey = detailRefreshVersion + localDetailRefreshVersion;
  const commentsRefreshKey = commentsRefreshVersion + localCommentsRefreshVersion;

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
    setPendingSelectTaskId(null);
    setPatchingEstimation(false);
    setEstimationError(null);
    setLocalLinksRefreshVersion(0);
    setCommentDraft('');
    setDraftMentions([]);
    setMentionQuery(null);
    setMentionResults([]);
    setMentionError(null);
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
    confirmedSendsRef.current.clear();
    setComments([]);
    setCommentPage(0);
    setCommentTotalPages(0);
    setCommentsError(null);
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
    if (mentionQuery === null || !task?.workspaceId) {
      setMentionLoading(false);
      setMentionResults([]);
      return undefined;
    }
    let active = true;
    setMentionLoading(true);
    setMentionError(null);
    const timer = window.setTimeout(() => {
      void listWorkspaceMembers(request, task.workspaceId, mentionQuery, 0).then((result) => {
        if (!active) return;
        setMentionResults(result.items.slice(0, 6));
        setMentionIndex(0);
      }).catch(() => {
        if (!active) return;
        setMentionResults([]);
        setMentionError(t('taskDetail.couldNotLoadTheMember2'));
      }).finally(() => {
        if (active) setMentionLoading(false);
      });
    }, 200);
    return () => {
      active = false;
      window.clearTimeout(timer);
    };
  }, [mentionQuery, request, task?.workspaceId, t]);

  useEffect(() => {
    let active = true;
    const controller = new AbortController();
    if (remoteDeleted || remoteUnavailable) {
      commentsRequestSequenceRef.current += 1;
      setCommentsLoading(false);
      return () => { active = false; controller.abort(); };
    }
    const sequence = ++commentsRequestSequenceRef.current;
    setCommentsLoading(true);
    setCommentsError(null);
    void listTaskComments(request, taskId, 0, controller.signal).then((result: TaskCommentPage) => {
      if (!active || sequence !== commentsRequestSequenceRef.current) return;
      if (!Array.isArray(result?.items)) throw new Error(t('taskDetail.couldNotLoadCommentsPlease'));
      setComments(result.items);
      setCommentPage(0);
      setCommentTotalPages(result.totalPages);
    }).catch((reason: unknown) => { if (active && sequence === commentsRequestSequenceRef.current) setCommentsError(errorText(reason, t)); })
      .finally(() => { if (active && sequence === commentsRequestSequenceRef.current) setCommentsLoading(false); });
    return () => { active = false; controller.abort(); };
  }, [remoteDeleted, remoteUnavailable, request, taskId, t]);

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
    setPendingSelectTaskId(null);
    requestAnimationFrame(() => {
      const dialog = dialogRef.current;
      if (!dialog?.open) return;
      if (target && dialog.contains(target)) {
        target.focus();
        if (document.activeElement === target) return;
      }
      closeButtonRef.current?.focus();
    });
  }, []);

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
      setPendingSelectTaskId(null);
      setConfirmClose(true);
      return;
    }
    dialogRef.current?.close?.();
    restoreOpenerFocus();
    onClose();
  }, [archiving, commentActionBusy, confirmClose, confirmDelete, dismissConfirmClose, hasUnsaved, onClose, patchingEstimation, restoreOpenerFocus, saving, sendingComment, deleting]);

  const requestSelectTask = useCallback((nextTaskId: string) => {
    if (!onSelectTask || nextTaskId === taskId) return;
    if (saving || patchingEstimation || sendingComment || deleting || archiving || commentActionBusy) return;
    if (hasUnsaved) {
      confirmCloseReturnFocusRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
      setPendingSelectTaskId(nextTaskId);
      setConfirmClose(true);
      return;
    }
    onSelectTask(nextTaskId);
  }, [archiving, commentActionBusy, deleting, hasUnsaved, onSelectTask, patchingEstimation, saving, sendingComment, taskId]);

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

  const loadMoreComments = async () => {
    if (commentsLoading || sendingCommentRef.current || remoteDeleted || remoteUnavailable
        || commentPage + 1 >= commentTotalPages) return;
    const sequence = ++commentsRequestSequenceRef.current;
    setCommentsLoading(true);
    try {
      const nextPage = commentPage + 1;
      const result = await listTaskComments(request, taskId, nextPage);
      if (sequence !== commentsRequestSequenceRef.current) return;
      for (const item of result.items) confirmedSendsRef.current.delete(item.id);
      setComments((current) => [...new Map([...current, ...result.items].map((item) => [item.id, item])).values()]
        .sort(compareComments));
      setCommentPage(nextPage);
      setCommentTotalPages(result.totalPages);
    } catch (reason) { if (sequence === commentsRequestSequenceRef.current) setCommentsError(errorText(reason, t)); }
    finally { if (sequence === commentsRequestSequenceRef.current) setCommentsLoading(false); }
  };

  const saveTask = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!task || !draft || !dirty || saving || savingRef.current || patchingEstimation || estimationControllerRef.current || deleting || isArchived || archiving) return;
    const refuse = (message: string) => {
      setError(message);
      setFailedSaves((count) => count + 1);
    };
    const title = draft.title.trim();
    if (!title || [...title].length > 255 || [...draft.description].length > 10_000) {
      refuse(t('taskDetail.theTitleMustBe1'));
      return;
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
    savingRef.current = true;
    setSaving(true); setError(null); setNotice(null); setRemoteTask(null);
    try {
      const result = await updateTaskDetail(request, task, {
        title, description: draft.description || null, priority: draft.priority,
        assigneeId: draft.assigneeIds[0] ?? null, assigneeIds: draft.assigneeIds, startDate, dueDate,
      });
      setTask(result); setDraft(draftFrom(result)); setNotice(t('taskDetail.changesSaved')); onSaved(result);
    } catch (reason) {
      const message = errorText(reason, t);
      setError(message);
      const uncertain = reason instanceof ApiError && reason.uncertain;
      if (reason instanceof ApiError && (reason.status === 412 || uncertain)) {
        try {
          const latest = await getTaskDetail(request, task.id);
          if (uncertain && sameSavedValues(latest, draft)) {
            setTask(latest); setDraft(draftFrom(latest)); setNotice(t('taskDetail.theChangeWasConfirmedAs')); onSaved(latest);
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
      dialogRef.current?.close?.();
      onDeleted?.(targetTaskId);
      onClose();
    } catch (reason) {
      setConfirmDelete(false);
      // The split stack's gateway answers 404 as well, but there the task still exists.
      if (reason instanceof ApiError && reason.status === 404 && problemCode(reason) !== 'ROUTE_CLOSED') {
        removeTaskPullRequests(task.workspaceId, targetTaskId);
        // Task already removed on the server: treat as successfully deleted.
        dialogRef.current?.close?.();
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

  const mergeRemote = () => {
    if (!task || !draft || !remoteTask) return;
    const oldBase = draftFrom(task);
    const nextBase = draftFrom(remoteTask);
    const merged: Draft = {
      title: draft.title !== oldBase.title ? draft.title : nextBase.title,
      description: draft.description !== oldBase.description ? draft.description : nextBase.description,
      priority: draft.priority !== oldBase.priority ? draft.priority : nextBase.priority,
      assigneeIds: !sameAssigneeIdList(draft.assigneeIds, oldBase.assigneeIds)
        ? draft.assigneeIds
        : nextBase.assigneeIds,
      startLocal: draft.startLocal !== oldBase.startLocal ? draft.startLocal : nextBase.startLocal,
      dueLocal: draft.dueLocal !== oldBase.dueLocal ? draft.dueLocal : nextBase.dueLocal,
    };
    setTask(remoteTask); setDraft(merged); setRemoteTask(null);
    setError(null);
    setNotice(t('taskDetail.loadedTheLatestVersionAnd'));
  };

  const mentionOptions = mentionResults.filter(
    (member) => !draftMentions.some((mention) => mention.userId === member.userId),
  );
  const activeMention = mentionOptions[Math.min(mentionIndex, Math.max(0, mentionOptions.length - 1))];

  const handleCommentChange = (event: React.ChangeEvent<HTMLTextAreaElement>) => {
    const next = event.target.value;
    setCommentDraft(next);
    setDraftMentions((current) => pruneDraftMentions(next, current));
    const caret = event.target.selectionStart ?? next.length;
    const trigger = findMentionTrigger(next, caret);
    setMentionQuery(trigger ? trigger.query : null);
  };

  const selectMention = (member: WorkspaceMember) => {
    if (draftMentions.some((mention) => mention.userId === member.userId)) {
      setMentionQuery(null);
      return;
    }
    if (draftMentions.length >= MAX_COMMENT_MENTIONS) {
      setCommentNotice(t('taskDetail.aCommentCanMentionAt', { maxCommentMentions: MAX_COMMENT_MENTIONS }));
      setMentionQuery(null);
      return;
    }
    const input = commentInputRef.current;
    const caret = input?.selectionStart ?? commentDraft.length;
    const inserted = insertMention(commentDraft, caret, { userId: member.userId, label: member.fullName });
    if (!inserted) return;
    setCommentDraft(inserted.text);
    setDraftMentions((current) => [...current, inserted.mention].sort((left, right) => left.start - right.start));
    setMentionQuery(null);
    setMentionError(null);
    requestAnimationFrame(() => {
      input?.focus();
      input?.setSelectionRange(inserted.caret, inserted.caret);
    });
  };

  const handleCommentKeyDown = (event: React.KeyboardEvent<HTMLTextAreaElement>) => {
    // These keys still belong to the input method, e.g. while a Vietnamese word is being typed.
    if (event.nativeEvent.isComposing) return;
    if (mentionQuery !== null) {
      if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
        event.preventDefault();
        if (mentionOptions.length > 0) {
          const step = event.key === 'ArrowDown' ? 1 : -1;
          setMentionIndex((current) => (current + step + mentionOptions.length) % mentionOptions.length);
        }
        return;
      }
      if (event.key === 'Enter' && !event.ctrlKey && !event.metaKey) {
        if (activeMention) {
          event.preventDefault();
          selectMention(activeMention);
          return;
        }
      }
      if (event.key === 'Escape') {
        event.preventDefault();
        setMentionQuery(null);
        return;
      }
    }
    if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
      event.preventDefault();
      void sendComment();
    }
  };

  const sendComment = async () => {
    const { content, mentions } = serializeMentions(commentDraft, draftMentions);
    if (!content || [...content].length > 5_000 || sendingCommentRef.current || !canEdit || isArchived || archiving
      || remoteDeleted || remoteUnavailable) return;
    commentsRequestSequenceRef.current += 1;
    setCommentsLoading(false);
    pendingCommentsRefreshRef.current = false;
    sendingCommentRef.current = true;
    setSendingComment(true); setCommentsError(null); setCommentNotice(null);
    try {
      const saved = await createTaskComment(request, taskId, content, mentions);
      if (!remoteDeleted && !remoteUnavailable) {
        confirmedSendsRef.current.set(saved.id, saved);
        setComments((current) => [...current.filter((comment) => comment.id !== saved.id), saved].sort(compareComments));
        pendingCommentsRefreshRef.current = true;
      }
      setCommentDraft(''); setDraftMentions([]); setMentionQuery(null); setCommentNotice(t('taskDetail.commentSent'));
    } catch (reason) {
      setCommentsError(errorText(reason, t));
      if (reason instanceof ApiError && reason.uncertain) setCommentNotice(t('taskDetail.itIsUnknownWhetherThe2'));
    } finally {
      sendingCommentRef.current = false;
      setSendingComment(false);
      if (pendingCommentsRefreshRef.current) {
        pendingCommentsRefreshRef.current = false;
        setLocalCommentsRefreshVersion((version) => version + 1);
      }
      if (pendingDetailRefreshRef.current) {
        pendingDetailRefreshRef.current = false;
        setLocalDetailRefreshVersion((version) => version + 1);
      }
    }
  };

  const refreshComments = useCallback(async (signal?: AbortSignal) => {
    if (remoteDeleted || remoteUnavailable) return;
    if (sendingCommentRef.current) {
      pendingCommentsRefreshRef.current = true;
      return;
    }
    const sequence = ++commentsRequestSequenceRef.current;
    const pageCount = Math.max(1, commentPageRef.current + 1);
    setCommentsLoading(true); setCommentsError(null);
    try {
      const readPage = (page: number) => listTaskComments(request, taskId, page, signal);
      const isCurrent = () => !signal?.aborted && sequence === commentsRequestSequenceRef.current;
      const sent = [...confirmedSendsRef.current.values()];
      let snapshot = await readCommentWindow(pageCount, sent, readPage, isCurrent);
      if (!snapshot || !isCurrent()) return;
      if (snapshot.missing) {
        // A deletion can shift a sent comment into pages read before the later lookup.
        // Retry the complete comment window once with uncached reads before dropping a missing ID.
        snapshot = await readCommentWindow(pageCount, sent, readPage, isCurrent);
        if (!snapshot || !isCurrent()) return;
      }
      const { latest, confirmed, totalPages } = snapshot;
      confirmedSendsRef.current = confirmed;
      const merged = [...latest.values(), ...confirmed.values()].sort(compareComments);
      const scrollTop = commentsListRef.current?.scrollTop ?? 0;
      setComments(merged);
      setCommentPage(Math.min(pageCount - 1, Math.max(0, totalPages - 1)));
      setCommentTotalPages(totalPages);
      requestAnimationFrame(() => { if (commentsListRef.current) commentsListRef.current.scrollTop = scrollTop; });
    } catch (reason) { if (!signal?.aborted && sequence === commentsRequestSequenceRef.current) setCommentsError(errorText(reason, t)); }
    finally { if (!signal?.aborted && sequence === commentsRequestSequenceRef.current) setCommentsLoading(false); }
  }, [remoteDeleted, remoteUnavailable, request, taskId, t]);

  useEffect(() => {
    if (commentsRefreshKey === 0 || remoteDeleted || remoteUnavailable) return;
    if (sendingCommentRef.current) {
      pendingCommentsRefreshRef.current = true;
      return undefined;
    }
    const controller = new AbortController();
    void refreshComments(controller.signal);
    return () => controller.abort();
  }, [commentsRefreshKey, refreshComments, remoteDeleted, remoteUnavailable]);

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

  const changeComment = async (comment: TaskComment, content?: string) => {
    if (isArchived || archiving || sendingComment || actionControllerRef.current || commentWait.active) return;
    const controller = new AbortController();
    actionControllerRef.current = controller;
    setCommentActionBusy(true);
    setCommentActionError(null);
    // Fence any earlier thread response before applying the mutation result.
    commentsRequestSequenceRef.current += 1;
    setCommentsLoading(false);
    sendingCommentRef.current = true;
    try {
      if (content === undefined) {
        await deleteTaskComment(request, comment, controller.signal);
        if (controller.signal.aborted) return;
        setCommentToDelete(null);
        confirmedSendsRef.current.delete(comment.id);
        setComments((items) => items.filter((item) => item.id !== comment.id));
      } else {
        const saved = await editTaskComment(request, comment, content, controller.signal);
        if (controller.signal.aborted) return;
        setCommentEdit(null);
        setComments((items) => items.map((item) => item.id === saved.id ? saved : item));
      }
    } catch (reason) {
      if (controller.signal.aborted) return;
      setCommentActionError(reason instanceof ApiError && reason.status === 412
        ? t('taskDetail.theCommentHasChangedView')
        : errorText(reason, t));
      if (reason instanceof ApiError && reason.status === 429) commentWait.start(retryAfterSeconds(reason) ?? 5);
      if (content === undefined) setCommentToDelete(null);
    } finally {
      if (!controller.signal.aborted) {
        sendingCommentRef.current = false;
        pendingCommentsRefreshRef.current = false;
        actionControllerRef.current = null;
        setCommentActionBusy(false);
        setLocalCommentsRefreshVersion((value) => value + 1);
      }
    }
  };

  const handleCancel = (event: React.SyntheticEvent<HTMLDialogElement>) => {
    event.preventDefault();
    requestClose();
  };

  const failedCiTaskId = task?.id;
  const reportFailedCi = useCallback((state: FailedCiState) => {
    if (!failedCiTaskId) return;
    // A failed reload keeps what an earlier load already established.
    setFailedCi((current) => state.status === 'unavailable' && current?.taskId === failedCiTaskId
      ? current
      : { taskId: failedCiTaskId, state });
  }, [failedCiTaskId]);

  const handleChecklistProgressChange = useCallback((completed: number, total: number) => {
    setTask((current) => current ? { ...current, checklistCompleted: completed, checklistTotal: total } : current);
    onChecklistProgressChange?.(taskId, completed, total);
  }, [onChecklistProgressChange, taskId]);

  const handleCommentReactionsUpdated = useCallback((commentId: string, nextReactions: CommentReactionSummary[]) => {
    setComments((current) => current.map((item) => (
      item.id === commentId ? { ...item, reactions: nextReactions } : item
    )));
  }, []);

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

  const selectedAssigneeIds = draft?.assigneeIds ?? [];

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="task-detail-title"
      onCancel={handleCancel}
      onClick={(event) => { if (event.target === event.currentTarget) requestClose(); }}
      className="devflow-dialog devflow-scroll m-auto max-h-[min(94dvh,900px)] w-[calc(100vw-16px)] max-w-none overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-0 text-[var(--df-ink)] shadow-xl sm:w-[min(960px,calc(100vw-32px))] [@media(max-height:560px)]:overflow-y-auto [@media(max-height:560px)]:scroll-pb-36 sm:[@media(max-height:560px)]:scroll-pb-24"
    >
      <div inert={confirmClose} className="flex max-h-[min(94dvh,900px)] flex-col [@media(max-height:560px)]:max-h-none">
        {/* Sticky Modal Header */}
        <header className="flex shrink-0 items-start justify-between gap-2 border-b border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-3 sm:gap-3 sm:px-6 sm:py-4">
          <div className="min-w-0 flex-1">
            <div className="flex flex-wrap items-center gap-1.5">
              {task?.taskKey && (
                <span className="font-mono-code text-xs font-bold text-[var(--df-brand)]">
                  {task.taskKey}
                </span>
              )}
              {task && <StatusCategoryBadge category={task.statusCategory} />}
              {draft && <PriorityBadge priority={draft.priority} />}
              {task && <IssueTypeBadge issueType={task.issueType ?? 'TASK'} />}
              {task && <StoryPointsBadge storyPoints={task.storyPoints} />}
              {task && (task.blocked || (task.blockedByCount ?? 0) > 0) && (
                <BlockedBadge blockedByCount={task.blockedByCount} />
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
            <h2 id="task-detail-title" className="mt-1.5 line-clamp-3 wrap-anywhere text-base font-bold leading-snug tracking-tight text-[var(--df-ink)] sm:text-xl">
              {task?.title ?? t('taskDetail.taskDetails')}
            </h2>
            {task?.labels && task.labels.length > 0 && (
              <div data-testid="task-detail-header-labels" className="mt-2 flex flex-wrap items-center gap-1.5">
                {task.labels.map((label) => (
                  <span
                    key={label.id}
                    className="inline-flex items-center gap-1.5 rounded-full border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-2 py-0.5 text-[11px] font-semibold text-[var(--df-ink-secondary)]"
                  >
                    <span
                      className="size-2 shrink-0 rounded-full"
                      style={{ backgroundColor: label.color }}
                      aria-hidden="true"
                    />
                    <span className="max-w-36 truncate">{label.name}</span>
                  </span>
                ))}
              </div>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {!loading && task && (
              <button
                type="button"
                data-testid="task-watcher-toggle"
                aria-pressed={watchersLoadFailed && watchers === null ? undefined : Boolean(watchers?.watching)}
                disabled={remoteDeleted || remoteUnavailable || (isArchived && !(watchersLoadFailed && watchers === null)) || watcherBusy || watcherWait.active || watchersLoading}
                onClick={() => void toggleWatch()}
                title={watchersLoadFailed && watchers === null
                  ? t('taskDetail.couldNotLoadTheWatch')
                  : undefined}
                className={clsx(
                  'inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-lg border px-2 py-1.5 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-55 sm:px-3',
                  watchers?.watching
                    ? 'border-indigo-200 bg-indigo-50 text-indigo-700 hover:bg-indigo-100/80'
                    : watchersLoadFailed && watchers === null
                      ? 'border-amber-200 bg-amber-50/70 text-amber-800 hover:bg-amber-100/70'
                      : 'border-slate-200 bg-white text-slate-700 hover:bg-slate-50',
                )}
              >
                {watcherBusy || watchersLoading
                  ? <LoadingSpinner className="size-3.5" />
                  : watchersLoadFailed && watchers === null
                    ? <RefreshIcon className="size-3.5" />
                    : <EyeIcon className="size-3.5" />}
                <span className="sr-only sm:not-sr-only">
                  {watcherWait.active
                    ? t('boardCalendar.waitS', { remaining: watcherWait.remaining })
                    : watchersLoadFailed && watchers === null
                      ? t('taskDetail.retryWatchStatus')
                      : watchers?.watching
                        ? t('taskDetail.watching')
                        : t('taskDetail.watch')}
                </span>
                <span
                  data-testid="task-watcher-count"
                  className={clsx(
                    'tabular-nums rounded-full px-1.5 py-0.5 text-[11px] font-bold',
                    watchers?.watching ? 'bg-indigo-100 text-indigo-800' : 'bg-slate-100 text-slate-600',
                  )}
                >
                  {watchers !== null ? watchers.watcherCount : watchersLoadFailed ? '–' : 0}
                </span>
              </button>
            )}
            <button
              ref={closeButtonRef}
              type="button"
              onClick={requestClose}
              className="grid size-10 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              aria-label={t('taskDetail.closeTaskDetails')}
            >
              <XIcon className="size-5" />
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

        {/* Task tabs */}
        {!loading && task?.id === taskId && draft && user && !remoteDeleted && !remoteUnavailable && (
          <div className="flex shrink-0 flex-wrap items-center justify-between gap-x-2 border-b border-slate-200 px-4 sm:px-6">
            <div role="tablist" aria-label={t('taskDetail.taskDetails')} className="flex gap-4">
              {(['details', 'pull-request'] as const).map((tab) => (
                <button key={tab} id={`${tabsId}-${tab}`} type="button" role="tab"
                  aria-selected={detailTab === tab} aria-controls={`${tabsId}-${tab}-panel`}
                  tabIndex={detailTab === tab ? 0 : -1}
                  className={clsx('border-b-2 px-1 py-2.5 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-indigo-600',
                    detailTab === tab ? 'border-indigo-600 text-indigo-700' : 'border-transparent text-slate-600')}
                  onClick={() => setDetailTab(tab)}
                  onKeyDown={(event) => {
                    if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
                    event.preventDefault();
                    const next = event.key === 'Home' ? 'details' : event.key === 'End' ? 'pull-request'
                      : tab === 'details' ? 'pull-request' : 'details';
                    setDetailTab(next);
                    document.getElementById(`${tabsId}-${next}`)?.focus();
                  }}>
                  {tab === 'details' ? t('taskDetail.details') : 'Pull Request'}
                </button>
              ))}
            </div>
            <div className="ml-auto py-1">
              <NotificationMuteMenu key={task.boardId} workspaceId={task.workspaceId} scope="TASK" targetId={taskId} align="end" />
            </div>
          </div>
        )}
        {!loading && task?.id === taskId && draft && user && !remoteDeleted && !remoteUnavailable && (
          <div role="tabpanel" id={`${tabsId}-pull-request-panel`} aria-labelledby={`${tabsId}-pull-request`}
            hidden={detailTab !== 'pull-request'} className="devflow-scroll min-h-[60dvh] flex-1 overflow-y-auto bg-[var(--df-canvas)] p-3 sm:p-5">
            {detailTab === 'pull-request' && <TaskPullRequestPanel
              key={JSON.stringify([sessionGeneration, user.id, task.workspaceId, taskId])}
              workspaceId={task.workspaceId} taskId={taskId} boardId={task.boardId} />}
          </div>
        )}
        {!loading && task && draft && (
          <div role="tabpanel" id={`${tabsId}-details-panel`} aria-labelledby={`${tabsId}-details`}
            hidden={detailTab === 'pull-request' && !!user && !remoteDeleted && !remoteUnavailable}
            className={clsx('min-h-0 flex-1 flex-col', detailTab === 'pull-request' && user && !remoteDeleted && !remoteUnavailable
              ? 'hidden' : 'flex')}>
          <form onSubmit={(event) => void saveTask(event)} className="flex min-h-0 flex-1 flex-col">
            <div className="devflow-scroll min-h-0 flex-1 overflow-y-auto bg-[var(--df-canvas)]">
              {/* Conflict / Error / Success Alert Strip at Top of Scroll Area */}
              {(error || watcherError || notice) && (
                <div ref={alertStripRef} className="space-y-2.5 px-3 pt-3 sm:px-5 sm:pt-5">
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
              )}

              <div className="grid grid-cols-1 gap-4 p-3 sm:p-5 lg:grid-cols-[minmax(0,1fr)_340px] lg:items-start">
                {/* Left Column: Title, Markdown Description, Comments */}
                <div className="min-w-0 space-y-4">
                  <div className={`space-y-4 ${taskPanelClass}`}>
                  <label className="block">
                    <span className="mb-1.5 block text-xs font-semibold text-[var(--df-ink-secondary)]">
                      {t('ai.boardDraft.taskTitlePlaceholder')}
                    </span>
                    <input
                      required
                      maxLength={255}
                      disabled={isArchived || saving}
                      value={draft.title}
                      onChange={(event) => setDraft({ ...draft, title: event.target.value })}
                      className="min-h-11 w-full rounded-xl border border-slate-300/90 bg-white px-3.5 py-2.5 text-base font-semibold text-slate-950 shadow-2xs outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-50 disabled:text-slate-600"
                    />
                  </label>

                  {/* Markdown description */}
                  <section className="min-w-0">
                    <div className="mb-2.5 flex flex-wrap items-center justify-between gap-2">
                      <label htmlFor="task-description" className="text-xs font-semibold text-[var(--df-ink-secondary)]">
                        {t('taskDetail.markdownDescription')}
                      </label>
                      <div className="inline-flex rounded-xl bg-slate-100 p-1" role="group" aria-label={t('taskDetail.descriptionViewMode')}>
                        <button
                          type="button"
                          onClick={() => setPreview(false)}
                          aria-pressed={!preview}
                          className={clsx(
                            'inline-flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                            !preview ? 'bg-white text-slate-900 shadow-xs' : 'text-slate-600 hover:text-slate-900',
                          )}
                        >
                          <EditPencilIcon className="size-3.5" />
                          <span>{t('taskDetail.write')}</span>
                        </button>
                        <button
                          type="button"
                          onClick={() => setPreview(true)}
                          aria-pressed={preview}
                          className={clsx(
                            'inline-flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
                            preview ? 'bg-white text-slate-900 shadow-xs' : 'text-slate-600 hover:text-slate-900',
                          )}
                        >
                          <EyeIcon className="size-3.5" />
                          <span>{t('taskDetail.preview')}</span>
                        </button>
                      </div>
                    </div>

                    {!preview ? (
                      <textarea
                        id="task-description"
                        rows={9}
                        maxLength={10_000}
                        disabled={isArchived || saving}
                        value={draft.description}
                        onChange={(event) => setDraft({ ...draft, description: event.target.value })}
                        placeholder={t('createTask.requirementsAcceptanceCriteriaOrTechnical')}
                        className="font-mono-code w-full resize-y rounded-xl border border-slate-200/90 bg-slate-50/60 p-3 text-sm leading-6 text-slate-900 outline-none transition placeholder:font-sans placeholder:text-slate-400 focus:border-indigo-500 focus:bg-white focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100/80 disabled:text-slate-600"
                      />
                    ) : (
                      <div
                        className="markdown-preview min-h-52 rounded-xl border border-slate-200/80 bg-slate-50/70 p-4"
                        aria-label={t('taskDetail.markdownDescriptionPreview')}
                      >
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

                    <div className="mt-1.5 flex items-center justify-between gap-2 text-[11px] text-slate-500">
                      <span>{t('taskDetail.listsTablesAndMarkdownCode')}</span>
                      <span className="tabular-nums">{[...draft.description].length.toLocaleString(t('board.numberLocale'))} / {(10000).toLocaleString(t('board.numberLocale'))}</span>
                    </div>
                  </section>
                  </div>

                  {/* Comments */}
                  <section className={taskPanelClass}>
                    <div className="flex items-center justify-between gap-2">
                      <div className="flex items-center gap-2">
                        <MessageSquareIcon className="size-4 text-indigo-600" />
                        <h3 className="text-sm font-bold text-slate-900">{t('taskDetail.comments')}</h3>
                        <span className="tabular-nums rounded-full bg-slate-100 px-2 py-0.5 text-[11px] font-semibold text-slate-600">
                          {comments.length}
                        </span>
                      </div>
                      <button
                        type="button"
                        onClick={() => void refreshComments()}
                        className="inline-flex min-h-8 items-center gap-1 rounded-lg px-2 py-1 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      >
                        <RefreshIcon className={clsx('size-3.5', commentsLoading && 'animate-spin motion-reduce:animate-none')} />
                        <span>{t('common.refresh')}</span>
                      </button>
                    </div>

                    {commentsLoading && comments.length === 0 && (
                      <div className="mt-3 flex items-center gap-2 text-xs text-slate-500" role="status">
                        <LoadingSpinner className="size-3.5 text-indigo-600" />
                        <span>{t('taskDetail.loadingComments')}</span>
                      </div>
                    )}
                    {commentsError && (
                      <p className="mt-3 flex items-center gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
                        <AlertCircleIcon className="size-3.5 shrink-0" />
                        <span>{commentsError}</span>
                      </p>
                    )}
                    {!commentsLoading && !commentsError && comments.length === 0 && (
                      <p className="mt-3 rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-3.5 py-4 text-center text-xs text-slate-500">
                        {t('taskDetail.noCommentsYetShareProgress')}
                      </p>
                    )}

                    {comments.length > 0 && (
                      <ul ref={commentsListRef} className="devflow-scroll mt-3 max-h-64 space-y-2.5 overflow-y-auto pr-0.5">
                        {comments.map((comment: TaskComment) => {
                          const author = membersById.get(comment.authorId);
                          const authorName = author?.fullName || t('boardList.member', { value: comment.authorId.slice(0, 8) });
                          return (
                            <li key={comment.id} className="flex items-start gap-2.5 rounded-xl border border-slate-100 bg-slate-50/80 p-3">
                              <Avatar seed={comment.authorId} name={authorName} avatarUrl={author?.avatarUrl} size="sm" className="mt-0.5" />
                              <div className="min-w-0 flex-1">
                                <div className="flex flex-wrap items-baseline justify-between gap-2 text-xs">
                                  <span className="font-semibold text-slate-900">{authorName}</span>
                                  <time dateTime={comment.createdAt} className="tabular-nums shrink-0 text-[11px] text-slate-500">
                                    {new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(comment.createdAt))}
                                  </time>
                                </div>
                                <p className="mt-1.5 whitespace-pre-wrap break-words text-sm leading-5 text-slate-700">
                                  {commentSegments(comment.content, comment.mentions).map((segment, index) => (
                                    segment.mention
                                      ? (
                                        <span
                                          key={index}
                                          data-mention="true"
                                          className="rounded bg-indigo-50 px-0.5 font-semibold text-indigo-700 ring-1 ring-inset ring-indigo-200/70"
                                        >
                                          {segment.text}
                                        </span>
                                      )
                                      : <span key={index}>{segment.text}</span>
                                  ))}
                                </p>
                                {comment.editedAt && (
                                  <time className="text-xs text-slate-500" dateTime={comment.editedAt}>{t('taskDetail.edited')}</time>
                                )}
                                <CommentReactionsBar
                                  key={`${taskId}:${comment.id}`}
                                  taskId={taskId}
                                  commentId={comment.id}
                                  reactions={comment.reactions ?? []}
                                  disabled={isArchived || remoteDeleted || remoteUnavailable}
                                  onUpdated={handleCommentReactionsUpdated}
                                />
                                {!isArchived && (
                                  <div className="mt-2 flex flex-wrap gap-3 text-xs font-semibold">
                                    {user?.id === comment.authorId && (
                                      <button type="button" className="text-indigo-700 hover:underline"
                                        disabled={commentActionBusy || commentEdit !== null}
                                        onClick={() => {
                                          setCommentActionError(null);
                                          setCommentEdit({ base: comment, draft: comment.content });
                                        }}>
                                        {t('taskDetail.editComment')}
                                      </button>
                                    )}
                                    {(moderator || user?.id === comment.authorId) && (
                                      <button type="button" className="text-rose-700 hover:underline"
                                        disabled={commentActionBusy || commentToDelete !== null || commentEdit !== null}
                                        onClick={() => {
                                          setCommentActionError(null);
                                          setCommentToDelete(comment);
                                        }}>
                                        {t('taskDetail.deleteComment')}
                                      </button>
                                    )}
                                  </div>
                                )}
                              </div>
                            </li>
                          );
                        })}
                      </ul>
                    )}

                    {commentActionError && <p className="mt-2 text-xs text-rose-700" role="alert">{commentActionError}</p>}
                    {commentEdit && (
                      <div className="mt-3 space-y-2 rounded-xl border border-slate-200 p-3">
                        {commentVersionChanged && (
                          <div role="status" className="text-sm text-slate-700">
                            {latestEditedComment ? (
                              <>
                                <p className="whitespace-pre-wrap break-words">{t('taskDetail.newVersion2', { content: latestEditedComment.content })}</p>
                                <button type="button" className="font-semibold text-indigo-700"
                                  onClick={() => setCommentEdit({ ...commentEdit, base: latestEditedComment })}>
                                  {t('taskDetail.useTheNewVersionTo')}
                                </button>
                              </>
                            ) : <p>{t('taskDetail.theCommentIsNoLonger')}</p>}
                          </div>
                        )}
                        <textarea aria-label={t('taskDetail.editedContent')} className="w-full rounded-lg border border-slate-300 p-2 text-sm"
                          value={commentEdit.draft} disabled={commentActionBusy}
                          onChange={(event) => setCommentEdit({ ...commentEdit, draft: event.target.value })} />
                        <div className="flex flex-wrap gap-3 text-sm font-semibold">
                          <button type="button" className="text-indigo-700 disabled:opacity-50"
                            disabled={isArchived || commentActionBusy || commentWait.active || commentVersionChanged
                              || !commentEdit.draft.trim() || [...commentEdit.draft.trim()].length > 5_000}
                            onClick={() => void changeComment(commentEdit.base, commentEdit.draft.trim())}>
                            {t('taskDetail.saveComment')}
                          </button>
                          <button type="button" disabled={commentActionBusy} onClick={() => { setCommentEdit(null); setCommentActionError(null); }}>{t('taskDetail.cancelEdit')}</button>
                        </div>
                      </div>
                    )}
                    {commentToDelete && !isArchived && (
                      <div className="mt-3 flex flex-wrap items-center gap-3 rounded-xl border border-rose-200 p-3 text-sm">
                        <span>{t('taskDetail.permanentlyDeleteThisComment')}</span>
                        <button type="button" className="font-semibold text-rose-700 disabled:opacity-50"
                          disabled={commentActionBusy || commentWait.active}
                          onClick={() => void changeComment(commentToDelete)}>{t('taskDetail.confirmCommentDeletion')}</button>
                        <button type="button" disabled={commentActionBusy} onClick={() => setCommentToDelete(null)}>{t('common.cancel')}</button>
                      </div>
                    )}

                    {commentPage + 1 < commentTotalPages && (
                      <button
                        type="button"
                        disabled={commentsLoading}
                        onClick={() => void loadMoreComments()}
                        className="mt-3 inline-flex min-h-8 items-center text-xs font-semibold text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      >
                        {t('taskDetail.loadOlderComments')}
                      </button>
                    )}

                    {commentNotice && (
                      <p className="mt-2.5 text-xs font-medium text-indigo-700" role="status">{commentNotice}</p>
                    )}

                    <div className="mt-4 border-t border-slate-100 pt-3.5">
                      <label className="block">
                        <span className="mb-1.5 block text-xs font-semibold text-slate-700">{t('taskDetail.writeAComment')}</span>
                        <textarea
                          ref={commentInputRef}
                          rows={3}
                          maxLength={5000}
                          disabled={isArchived || sendingComment}
                          value={commentDraft}
                          onChange={handleCommentChange}
                          onKeyDown={handleCommentKeyDown}
                          role="combobox"
                          aria-autocomplete="list"
                          aria-expanded={mentionQuery !== null}
                          aria-controls="comment-mention-listbox"
                          aria-activedescendant={mentionQuery !== null && activeMention
                            ? `comment-mention-option-${activeMention.userId}`
                            : undefined}
                          placeholder={isArchived ? t('taskDetail.youCannotCommentInView') : t('taskDetail.writeACommentTypeTo')}
                          className="w-full rounded-xl border border-slate-300/90 bg-white p-3 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                        />
                      </label>
                      {mentionQuery !== null && (
                        <ul
                          id="comment-mention-listbox"
                          role="listbox"
                          aria-label={t('taskDetail.memberMentionSuggestions')}
                          className="mt-1.5 max-h-48 overflow-y-auto rounded-xl border border-slate-200 bg-white p-1 shadow-lg shadow-slate-900/5"
                        >
                          {mentionLoading && (
                            <li className="flex items-center gap-2 px-2.5 py-2 text-xs text-slate-500" role="status">
                              <LoadingSpinner className="size-3.5 text-indigo-600" />
                              <span>{t('taskDetail.searchingMembers')}</span>
                            </li>
                          )}
                          {!mentionLoading && mentionError && (
                            <li id="comment-mention-error" role="alert" className="rounded-lg bg-rose-50 px-2.5 py-2 text-xs text-rose-700">
                              {mentionError}
                            </li>
                          )}
                          {!mentionLoading && !mentionError && mentionOptions.length === 0 && (
                            <li className="px-2.5 py-2 text-xs text-slate-500">{t('taskDetail.noMatchingMembers')}</li>
                          )}
                          {!mentionLoading && !mentionError && mentionOptions.map((member) => (
                            <li
                              key={member.userId}
                              id={`comment-mention-option-${member.userId}`}
                              role="option"
                              aria-selected={activeMention?.userId === member.userId}
                              onMouseDown={(event) => {
                                event.preventDefault();
                                selectMention(member);
                              }}
                              className={clsx(
                                'flex min-h-9 cursor-pointer items-center gap-2 rounded-lg px-2.5 py-1.5 text-xs',
                                activeMention?.userId === member.userId
                                  ? 'bg-indigo-50 font-semibold text-indigo-900'
                                  : 'text-slate-700 hover:bg-slate-50',
                              )}
                            >
                              <Avatar seed={member.userId} name={member.fullName} avatarUrl={member.avatarUrl} size="xs" />
                              <span className="truncate">{member.fullName || t('boardList.member', { value: member.userId.slice(0, 8) })}</span>
                            </li>
                          ))}
                        </ul>
                      )}
                      {draftMentions.length > 0 && (
                        <div className="mt-1.5 flex flex-wrap items-center gap-1.5" aria-label={t('taskDetail.peopleMentionedInTheComment')}>
                          {draftMentions.map((mention) => (
                            <span
                              key={mention.userId}
                              data-mention="true"
                              className="rounded-full bg-indigo-50 px-2 py-0.5 text-[11px] font-semibold text-indigo-700 ring-1 ring-inset ring-indigo-200/70"
                            >
                              {membersById.get(mention.userId)?.fullName ?? mention.text}
                            </span>
                          ))}
                        </div>
                      )}
                      <div className="mt-2 flex flex-wrap items-center justify-between gap-2">
                        <span className="tabular-nums text-[11px] text-slate-500">{[...commentDraft].length}/5.000</span>
                        <button
                          type="button"
                          onClick={() => void sendComment()}
                          disabled={isArchived || sendingComment || !commentDraft.trim() || [...commentDraft.trim()].length > 5000}
                          className="inline-flex min-h-9 items-center gap-1.5 rounded-xl bg-indigo-600 px-3.5 py-2 text-xs font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
                        >
                          {sendingComment ? <LoadingSpinner className="size-3.5 text-white" /> : <SendIcon className="size-3.5" />}
                          <span>{sendingComment ? t('ciFailureClusters.sending') : t('taskDetail.sendComment')}</span>
                        </button>
                      </div>
                    </div>
                  </section>

                  <TaskSummarySection
                    workspaceId={task.workspaceId}
                    taskId={task.id}
                  />

                  {/* Checklist Card (T-065) */}
                  <TaskChecklistSection
                    taskId={task.id}
                    canEdit={!isArchived && !saving}
                    refreshVersion={checklistRefreshVersion + localChecklistRefreshVersion}
                    onProgressChange={handleChecklistProgressChange}
                  />

                  {/* Dependencies Card (T-066) */}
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

                  {/* Attachments Card (T-067) */}
                  <TaskAttachmentsSection
                    taskId={task.id}
                    canEdit={!isArchived && !saving}
                    refreshVersion={attachmentsRefreshVersion}
                    onCountChanged={(attachmentCount) =>
                      setTask((current) => current ? { ...current, attachmentCount } : current)}
                  />

                </div>

                {/* Right Column: Structured Properties Panel */}
                <aside className="min-w-0 space-y-4">
                  <div className={`space-y-4 ${taskPanelClass}`}>
                    <h3 className={taskPanelHeadingClass}>
                      {t('taskDetail.properties')}
                    </h3>

                    <label className="block">
                      <span className="mb-1.5 flex items-center justify-between text-xs font-semibold text-slate-700">
                        <span>{t('createTask.priority')}</span>
                      </span>
                      <select
                        disabled={isArchived || saving}
                        value={draft.priority}
                        onChange={(event) => setDraft({ ...draft, priority: event.target.value as TaskPriority })}
                        className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                      >
                        {PRIORITIES.map((item) => (
                          <option key={item} value={item}>{PRIORITY_LABEL[item]}</option>
                        ))}
                      </select>
                    </label>

                    <div className="grid grid-cols-2 gap-2.5">
                      <label className="block">
                        <span className="mb-1.5 block text-xs font-semibold text-slate-700">
                          {t('createTask.issueType')}
                        </span>
                        <select
                          id="task-issue-type-select"
                          aria-label={t('createTask.issueType')}
                          disabled={isArchived || saving || patchingEstimation || archiving || deleting || estimationWait.active}
                          value={task.issueType ?? 'TASK'}
                          onChange={(event) => void handlePatchEstimation({ issueType: event.target.value as TaskIssueType })}
                          className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-2 text-xs font-semibold text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                        >
                          {ISSUE_TYPES.map((item) => (
                            <option key={item} value={item}>{ISSUE_TYPE_LABEL[item]}</option>
                          ))}
                        </select>
                      </label>

                      <label className="block">
                        <span className="mb-1.5 block text-xs font-semibold text-slate-700">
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
                          className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-2 text-xs font-semibold text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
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

                    <div className="space-y-2">
                      <div className="flex items-center justify-between gap-2">
                        <span className="text-xs font-semibold text-slate-700">{t('boardList.assignee')}</span>
                        <AssigneeAvatarStack
                          assigneeIds={selectedAssigneeIds}
                          membersById={membersById}
                          currentUserId={user?.id}
                        />
                      </div>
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

                    <div className="space-y-1.5">
                      <div className="flex items-center justify-between gap-2">
                        <label htmlFor="task-start-input" className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-700">
                          <CalendarIcon className="size-3.5 text-slate-500" />
                          <span>{t('boardTimeline.startDate')}</span>
                        </label>
                        {!isArchived && draft.startLocal && (
                          <button
                            type="button"
                            onClick={() => setDraft({ ...draft, startLocal: '' })}
                            className="text-[11px] font-semibold text-slate-500 hover:text-rose-600 focus:outline-none focus-visible:underline"
                          >
                            {t('boardTimeline.clearDate')}
                          </button>
                        )}
                      </div>
                      <input
                        id="task-start-input"
                        type="datetime-local"
                        disabled={isArchived || saving}
                        value={draft.startLocal}
                        onChange={(event) => setDraft({ ...draft, startLocal: event.target.value })}
                        className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                      />
                    </div>

                    <div className="space-y-1.5">
                      <div className="flex items-center justify-between gap-2">
                        <label htmlFor="task-due-input" className="inline-flex items-center gap-1.5 text-xs font-semibold text-slate-700">
                          <CalendarIcon className="size-3.5 text-slate-500" />
                          <span>{t('boardTaskPreview.dueDate')}</span>
                        </label>
                        {!isArchived && draft.dueLocal && (
                          <button
                            type="button"
                            onClick={() => setDraft({ ...draft, dueLocal: '' })}
                            className="text-[11px] font-semibold text-slate-500 hover:text-rose-600 focus:outline-none focus-visible:underline"
                          >
                            {t('boardTimeline.clearDueDate')}
                          </button>
                        )}
                      </div>
                      <input
                        id="task-due-input"
                        type="datetime-local"
                        disabled={isArchived || saving}
                        value={draft.dueLocal}
                        onChange={(event) => setDraft({ ...draft, dueLocal: event.target.value })}
                        className="min-h-10 w-full rounded-xl border border-slate-300/90 bg-white px-3 py-2 text-sm text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                      />
                      <span className="block text-[11px] text-slate-500">{t('taskDetail.timeZone', { timezone })}</span>
                    </div>

                    <TaskLabelPicker
                      boardId={task.boardId}
                      taskId={task.id}
                      labels={task.labels ?? []}
                      canEdit={!isArchived && !saving}
                      catalogRefreshVersion={labelCatalogRefreshVersion}
                      onChange={(labels) => setTask((current) => current ? { ...current, labels } : current)}
                    />

                    <TaskCustomFieldsSection
                      taskId={task.id}
                      canEdit={!isArchived && !saving}
                      refreshVersion={detailRefreshKey}
                      onDirtyChange={setCustomFieldsDirty}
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
                  </div>

                  <TaskGitActivitySection
                    workspaceId={task.workspaceId}
                    taskId={task.id}
                    refreshVersion={gitActivityRefreshVersion}
                    onFailedCi={reportFailedCi}
                  />

                  <TaskAiFixSection
                    workspaceId={task.workspaceId}
                    taskId={task.id}
                    canEdit={!isArchived && !saving}
                    failedCi={failedCi?.taskId === task.id ? failedCi.state : { status: 'loading' }}
                    onChecklistChanged={() => setLocalChecklistRefreshVersion((version) => version + 1)}
                  />

                  <TaskActivityHistorySection
                    taskId={task.id}
                    membersById={membersById}
                    refreshKey={`${task.version}:${comments.length}:${commentsRefreshKey}:${gitActivityRefreshVersion}:${linksRefreshVersion}:${localLinksRefreshVersion}`}
                  />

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
                </aside>
              </div>
            </div>

            {/* Sticky Modal Action Footer */}
            <footer className="flex shrink-0 flex-wrap items-center justify-between gap-2 border-t border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3 py-2 sm:px-6 sm:py-3 [@media(max-height:560px)]:sticky [@media(max-height:560px)]:bottom-0 [@media(max-height:560px)]:z-20 [@media(max-height:560px)]:bg-[var(--df-surface)]">
              <div className="flex items-center gap-2 text-xs font-medium" role="status">
                {saving ? (
                  <>
                    <LoadingSpinner className="size-3.5 text-indigo-600" />
                    <span className="text-indigo-700">{t('taskDetail.savingChanges')}</span>
                  </>
                ) : hasUnsaved ? (
                  <>
                    <span className="size-2 rounded-full bg-amber-500" aria-hidden="true" />
                    <span className="text-amber-800">{t('boardSettings.unsavedChanges')}</span>
                  </>
                ) : isArchived ? (
                  <>
                    <LockIcon className="size-3.5 text-slate-500" />
                    <span className="text-slate-600">{t('taskDetail.viewOnlyMode')}</span>
                  </>
                ) : (
                  // Nothing to act on, so phones keep the space for the task.
                  <span className="flex items-center gap-2 max-sm:sr-only">
                    <CheckCircleIcon className="size-3.5 text-emerald-600" />
                    <span className="text-slate-600">{t('taskDetail.synced')}</span>
                  </span>
                )}
              </div>

              <div className="grid w-full grid-cols-2 items-center gap-2 sm:flex sm:w-auto sm:flex-wrap">
                {!isArchived && onArchiveChanged && (
                  <button type="button" onClick={() => void archiveTask()}
                    disabled={hasUnsaved || !!remoteTask || saving || patchingEstimation || deleting || archiving || archiveWait.active}
                    className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-slate-300 px-2 text-sm font-semibold text-slate-700 disabled:opacity-50">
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
                    className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl border border-rose-200 bg-white px-3 py-2 text-sm font-semibold text-rose-700 shadow-xs transition hover:bg-rose-50 hover:text-rose-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:cursor-not-allowed disabled:opacity-50"
                  >
                    <TrashIcon className="size-4" />
                    <span>{deleteWait.active ? t('aiBoardDraft.tryAgainInSeconds', { remaining: deleteWait.remaining }) : t('boardLabels.delete')}</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={requestClose}
                  disabled={saving || patchingEstimation || deleting}
                  className="inline-flex min-h-10 items-center justify-center rounded-xl border border-slate-300 bg-white px-4 py-2 text-sm font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
                >
                  {t('common.close')}
                </button>
                <button
                  type="submit"
                  disabled={isArchived || !dirty || saving || patchingEstimation || deleting || archiving}
                  className="inline-flex min-h-10 items-center justify-center gap-2 rounded-xl bg-indigo-600 px-4 py-2 text-sm font-semibold text-white shadow-xs shadow-indigo-600/20 transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-4 focus-visible:ring-indigo-500/30 disabled:cursor-not-allowed disabled:opacity-50"
                >
                  {saving && <LoadingSpinner className="size-4 text-white" />}
                  <span>{saving ? t('workspaceSettings.saving') : t('workspaceSettings.save')}</span>
                </button>
              </div>
            </footer>
          </form>
          </div>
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
                onClick={() => {
                  const nextTaskId = pendingSelectTaskId;
                  confirmCloseReturnFocusRef.current = null;
                  setConfirmClose(false);
                  setPendingSelectTaskId(null);
                  setDraft(task ? draftFrom(task) : null);
                  setCommentDraft('');
                  setCommentEdit(null);
                  if (nextTaskId && onSelectTask) {
                    onSelectTask(nextTaskId);
                    return;
                  }
                  dialogRef.current?.close?.();
                  restoreOpenerFocus();
                  onClose();
                }}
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
