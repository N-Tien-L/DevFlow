import { useCallback, useEffect, useRef, useState, type MutableRefObject } from 'react';
import { createTaskComment, deleteTaskComment, editTaskComment, listTaskComments, listWorkspaceMembers } from '../../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../../api/problemDetail';
import { useAuth } from '../../../auth/AuthProvider';
import { MAX_COMMENT_MENTIONS, findMentionTrigger, insertMention, pruneDraftMentions, serializeMentions, type DraftMention } from '../../../board/commentMentions';
import { useCountdown } from '../../../hooks/useCountdown';
import { ApiError, type CommentReactionSummary, type TaskComment, type TaskCommentPage, type WorkspaceMember } from '../../../types/board';
import { useStableT } from '../../../utils/useStableT';
import { errorText } from './errorText';
import { useCommentFiles } from './useTaskFiles';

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

interface TaskCommentsOptions {
  taskId: string;
  workspaceId: string | undefined;
  canEdit: boolean;
  isArchived: boolean;
  archiving: boolean;
  remoteDeleted: boolean;
  remoteUnavailable: boolean;
  refreshKey: number;
  filesRefreshVersion: number;
  /** One write at a time, shared with the other actions of the dialog. */
  actionControllerRef: MutableRefObject<AbortController | null>;
  /** A comment was sent or changed: what waited for it can be read again. */
  onSent(): void;
  onReloadComments(): void;
}

/** The thread of a task, its composer and its files. */
export function useTaskComments({ taskId, workspaceId, canEdit, isArchived, archiving, remoteDeleted, remoteUnavailable,
  refreshKey, filesRefreshVersion, actionControllerRef, onSent, onReloadComments }: TaskCommentsOptions) {
  const t = useStableT();
  const { request } = useAuth();
  const files = useCommentFiles(taskId, filesRefreshVersion, !remoteDeleted && !remoteUnavailable);
  const commentInputRef = useRef<HTMLTextAreaElement>(null);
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
  const [commentDraft, setCommentDraft] = useState('');
  const [draftMentions, setDraftMentions] = useState<DraftMention[]>([]);
  const [mentionQuery, setMentionQuery] = useState<string | null>(null);
  const [mentionResults, setMentionResults] = useState<WorkspaceMember[]>([]);
  const [mentionIndex, setMentionIndex] = useState(0);
  const [mentionLoading, setMentionLoading] = useState(false);
  const [mentionError, setMentionError] = useState<string | null>(null);
  const [sendingComment, setSendingComment] = useState(false);
  const [commentNotice, setCommentNotice] = useState<string | null>(null);
  const commentPageRef = useRef(commentPage);
  // Successful sends can land beyond the oldest-first pages the viewer has opened.
  const confirmedSendsRef = useRef(new Map<string, TaskComment>());
  const sendingCommentRef = useRef(false);
  const pendingCommentsRefreshRef = useRef(false);
  const commentsRequestSequenceRef = useRef(0);
  commentPageRef.current = commentPage;
  const commentsRefreshKey = refreshKey;

  useEffect(() => {
    confirmedSendsRef.current.clear();
    setComments([]);
    setCommentPage(0);
    setCommentTotalPages(0);
    setCommentsError(null);
    setCommentDraft('');
    setDraftMentions([]);
    setMentionQuery(null);
    setMentionResults([]);
    setMentionError(null);
  }, [taskId]);

  useEffect(() => {
    if (mentionQuery === null || !workspaceId) {
      setMentionLoading(false);
      setMentionResults([]);
      return undefined;
    }
    let active = true;
    setMentionLoading(true);
    setMentionError(null);
    const timer = window.setTimeout(() => {
      void listWorkspaceMembers(request, workspaceId, mentionQuery, 0).then((result) => {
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
  }, [mentionQuery, request, workspaceId, t]);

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
    if ((!content && files.pending.length === 0) || [...content].length > 5_000 || sendingCommentRef.current || !canEdit || isArchived || archiving
      || remoteDeleted || remoteUnavailable) return;
    commentsRequestSequenceRef.current += 1;
    setCommentsLoading(false);
    pendingCommentsRefreshRef.current = false;
    sendingCommentRef.current = true;
    setSendingComment(true); setCommentsError(null); setCommentNotice(null);
    try {
      const attachmentIds = await files.upload();
      // The reason is shown by the composer; the text and the other files stay.
      if (!attachmentIds) return;
      const saved = await createTaskComment(request, taskId, content, mentions, ...(attachmentIds.length ? [attachmentIds] as const : []));
      if (!remoteDeleted && !remoteUnavailable) {
        confirmedSendsRef.current.set(saved.id, saved);
        setComments((current) => [...current.filter((comment) => comment.id !== saved.id), saved].sort(compareComments));
        pendingCommentsRefreshRef.current = true;
      }
      setCommentDraft(''); setDraftMentions([]); setMentionQuery(null); setCommentNotice(t('taskDetail.commentSent'));
      files.sent();
    } catch (reason) {
      if (problemCode(reason) === 'COMMENT_ATTACHMENT_INVALID') files.uploadAgain();
      setCommentsError(problemCode(reason) === 'COMMENT_ATTACHMENT_INVALID' ? t('taskComments.filesRefused') : errorText(reason, t));
      if (reason instanceof ApiError && reason.uncertain) {
        files.unsure();
        setCommentNotice(t('taskDetail.itIsUnknownWhetherThe2'));
      }
    } finally {
      sendingCommentRef.current = false;
      setSendingComment(false);
      if (pendingCommentsRefreshRef.current) {
        pendingCommentsRefreshRef.current = false;
        onReloadComments();
      }
      onSent();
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
      setComments(merged);
      setCommentPage(Math.min(pageCount - 1, Math.max(0, totalPages - 1)));
      setCommentTotalPages(totalPages);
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
        // Its files are deleted with it.
        files.reload();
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
        onReloadComments();
      }
    }
  };

  const handleCommentReactionsUpdated = useCallback((commentId: string, nextReactions: CommentReactionSummary[]) => {
    setComments((current) => current.map((item) => (
      item.id === commentId ? { ...item, reactions: nextReactions } : item
    )));
  }, []);

  const discard = () => {
    setCommentDraft('');
    setCommentEdit(null);
    files.discard();
  };

  return {
    files, comments, commentPage, commentTotalPages, commentsLoading, commentsError, commentEdit, setCommentEdit,
    commentToDelete, setCommentToDelete, commentActionBusy, commentActionError, setCommentActionError, commentWait,
    commentDraft, draftMentions, mentionQuery, mentionOptions, activeMention, mentionLoading, mentionError, sendingComment,
    commentNotice, commentInputRef,
    dirty: Boolean(commentDraft.trim()) || files.pending.length > 0 || Boolean(commentEdit && commentEdit.draft !== commentEdit.base.content),
    loadMoreComments, refreshComments, handleCommentChange, handleCommentKeyDown, selectMention, sendComment, changeComment,
    handleCommentReactionsUpdated, discard,
  };
}

export type TaskCommentsModel = ReturnType<typeof useTaskComments>;
