import { useState } from 'react';
import clsx from 'clsx';
import { useAuth } from '../../../auth/AuthProvider';
import { commentSegments } from '../../../board/commentMentions';
import { useI18n } from '../../../i18n/I18nProvider';
import type { TaskAttachment, TaskComment, WorkspaceMember } from '../../../types/board';
import { AlertCircleIcon, PaperclipIcon, RefreshIcon, XIcon } from '../../common/Icons';
import { Avatar, LoadingSpinner } from '../../common/UiPrimitives';
import { CommentReactionsBar } from '../CommentReactionsBar';
import { CommentFile } from './CommentFile';
import type { TaskCommentsModel } from './useTaskComments';

interface Props {
  model: TaskCommentsModel;
  taskId: string;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  canEdit: boolean;
  isArchived: boolean;
  moderator: boolean;
  remoteDeleted: boolean;
  remoteUnavailable: boolean;
}

type Entry = { comment: TaskComment } | { file: TaskAttachment };

export function TaskCommentsTab({ model, taskId, membersById, canEdit, isArchived, moderator, remoteDeleted, remoteUnavailable }: Props) {
  const { t } = useI18n();
  const { user } = useAuth();
  const [fileToDelete, setFileToDelete] = useState<string | null>(null);
  const {
    files, comments, commentPage, commentTotalPages, commentsLoading, commentsError, commentEdit, setCommentEdit,
    commentToDelete, setCommentToDelete, commentActionBusy, commentActionError, setCommentActionError, commentWait,
    commentDraft, draftMentions, mentionQuery, mentionOptions, activeMention, mentionLoading, mentionError, sendingComment,
    commentNotice, commentInputRef, loadMoreComments, refreshComments, handleCommentChange, handleCommentKeyDown,
    selectMention, sendComment, changeComment, handleCommentReactionsUpdated,
  } = model;
  const latestEditedComment = commentEdit && comments.find((comment) => comment.id === commentEdit.base.id);
  const commentVersionChanged = latestEditedComment?.version !== commentEdit?.base.version;
  const nameOf = (id: string) => membersById.get(id)?.fullName || t('boardList.member', { value: id.slice(0, 8) });
  const when = (value: string) => new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value));

  // A file that is newer than the loaded comments waits for its page.
  const lastLoaded = commentPage + 1 < commentTotalPages ? comments[comments.length - 1]?.createdAt : undefined;
  const entries: Entry[] = comments.map((comment) => ({ comment }));
  for (const file of files.loose) {
    const time = Date.parse(file.createdAt);
    if (lastLoaded && time > Date.parse(lastLoaded)) continue;
    const at = entries.findIndex((entry) => Date.parse('comment' in entry ? entry.comment.createdAt : entry.file.createdAt) > time);
    entries.splice(at < 0 ? entries.length : at, 0, { file });
  }
  const writable = canEdit && !isArchived;
  const length = [...commentDraft].length;
  const nothingToSend = !commentDraft.trim() && files.pending.length === 0;

  return (
    <section aria-label={t('taskComments.tab')} className="relative space-y-4">
      <div className="absolute right-0 top-0">
        <button type="button" onClick={() => { void refreshComments(); files.reload(); }} aria-label={t('taskDetail.reloadComments')} title={t('taskDetail.reloadComments')}
          className="grid size-7 place-items-center rounded-md text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:size-11">
          <RefreshIcon className={clsx('size-3.5', commentsLoading && 'animate-spin motion-reduce:animate-none')} />
        </button>
      </div>
      {commentsLoading && comments.length === 0 && (
        <div className="flex items-center gap-2 text-xs text-[var(--df-ink-muted)]" role="status">
          <LoadingSpinner className="size-3.5" />
          <span>{t('taskDetail.loadingComments')}</span>
        </div>
      )}
      {commentsError && (
        <p className="flex items-center gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
          <AlertCircleIcon className="size-3.5 shrink-0" />
          <span>{commentsError}</span>
        </p>
      )}
      {files.listFailed && (
        <p className="flex flex-wrap items-center gap-2 text-xs font-medium text-rose-700" role="alert">
          <span>{t('taskComments.filesUnavailable')}</span>
          <button type="button" className="df-tool" onClick={files.reload}>{t('common.reload')}</button>
        </p>
      )}
      {!commentsLoading && !commentsError && entries.length === 0 && (
        <p className="text-sm text-[var(--df-ink-muted)]">{t('taskDetail.noCommentsYetShareProgress')}</p>
      )}

      {entries.length > 0 && (
        <ul className="space-y-4">
          {entries.map((entry) => {
            if ('file' in entry) {
              const file = entry.file;
              const name = nameOf(file.uploaderId);
              return (
                <li key={file.id} className="flex gap-3">
                  <Avatar seed={file.uploaderId} name={name} avatarUrl={membersById.get(file.uploaderId)?.avatarUrl} size="sm" />
                  <div className="min-w-0 flex-1 space-y-1.5">
                    <p className="text-sm">
                      <strong>{name}</strong>{' '}
                      <span className="text-[var(--df-ink-muted)]">{t('taskComments.attachedFile')}, <time dateTime={file.createdAt}>{when(file.createdAt)}</time></span>
                    </p>
                    <CommentFile file={file} />
                    {writable && (fileToDelete === file.id ? (
                      <span className="flex flex-wrap gap-3 text-xs">
                        <button type="button" className="font-semibold text-rose-700" onClick={() => { setFileToDelete(null); void files.deleteListed(file); }}>
                          {t('taskComments.confirmFileDeletion')}
                        </button>
                        <button type="button" onClick={() => setFileToDelete(null)}>{t('common.cancel')}</button>
                      </span>
                    ) : (
                      <button type="button" className="text-xs text-[var(--df-ink-muted)] hover:text-rose-700" aria-label={t('taskComments.deleteFile', { filename: file.filename })}
                        onClick={() => setFileToDelete(file.id)}>
                        {t('boardLabels.delete')}
                      </button>
                    ))}
                  </div>
                </li>
              );
            }
            const { comment } = entry;
            const authorName = nameOf(comment.authorId);
            return (
              <li key={comment.id} className="flex gap-3">
                <Avatar seed={comment.authorId} name={authorName} avatarUrl={membersById.get(comment.authorId)?.avatarUrl} size="sm" />
                <div className="min-w-0 flex-1">
                  <div className="flex flex-wrap items-center gap-x-1.5 text-sm">
                    <span className="font-semibold text-[var(--df-ink)]">{authorName}</span>
                    <time dateTime={comment.createdAt} className="tabular-nums text-xs text-[var(--df-ink-muted)]">{when(comment.createdAt)}</time>
                    {comment.editedAt && (
                      <time className="text-xs text-[var(--df-ink-muted)]" dateTime={comment.editedAt}>({t('taskDetail.edited')})</time>
                    )}
                    {!isArchived && (
                      <div className="ml-auto flex flex-wrap gap-1 text-xs [&>button]:min-h-7 [&>button]:rounded-md [&>button]:px-2 pointer-coarse:[&>button]:min-h-11">
                        {user?.id === comment.authorId && (
                          <button type="button" className="text-[var(--df-ink-muted)] hover:bg-[var(--df-surface-subtle)]"
                            disabled={commentActionBusy || commentEdit !== null}
                            onClick={() => { setCommentActionError(null); setCommentEdit({ base: comment, draft: comment.content }); }}
                            aria-label={t('taskDetail.editComment')}>
                            {t('taskDetail.edit')}
                          </button>
                        )}
                        {(moderator || user?.id === comment.authorId) && (
                          <button type="button" className="text-rose-700 hover:bg-rose-50"
                            disabled={commentActionBusy || commentToDelete !== null || commentEdit !== null}
                            onClick={() => { setCommentActionError(null); setCommentToDelete(comment); }}
                            aria-label={t('taskDetail.deleteComment')}>
                            {t('boardLabels.delete')}
                          </button>
                        )}
                      </div>
                    )}
                  </div>
                  {comment.content && (
                    <p className="mt-1 whitespace-pre-wrap break-words text-sm leading-6 text-[var(--df-ink)]">
                      {commentSegments(comment.content, comment.mentions).map((segment, index) => (
                        segment.mention
                          ? <span key={index} data-mention="true" className="rounded bg-indigo-50 px-0.5 font-semibold text-indigo-700 ring-1 ring-inset ring-indigo-200/70">{segment.text}</span>
                          : <span key={index}>{segment.text}</span>
                      ))}
                    </p>
                  )}
                  {(comment.attachments?.length ?? 0) > 0 && (
                    <div className="mt-2 flex flex-wrap items-start gap-2">
                      {comment.attachments!.map((file) => <CommentFile key={file.id} file={file} />)}
                    </div>
                  )}
                  <CommentReactionsBar
                    key={`${taskId}:${comment.id}`}
                    taskId={taskId}
                    commentId={comment.id}
                    reactions={comment.reactions ?? []}
                    disabled={isArchived || remoteDeleted || remoteUnavailable}
                    onUpdated={handleCommentReactionsUpdated}
                  />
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
        <button type="button" disabled={commentsLoading} onClick={() => void loadMoreComments()}
          className="inline-flex min-h-8 items-center text-xs font-semibold text-indigo-700 hover:underline focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500">
          {t('taskDetail.loadOlderComments')}
        </button>
      )}

      {commentNotice && <p className="text-xs font-medium text-indigo-700" role="status">{commentNotice}</p>}

      <div>
        <div
          data-testid="task-comment-composer"
          className="rounded-lg border border-[var(--df-input)] bg-[var(--df-surface)] p-3 focus-within:border-[var(--df-brand)]"
          onDragOver={(event) => { if (writable && event.dataTransfer.types.includes('Files')) event.preventDefault(); }}
          onDrop={(event) => {
            if (!writable || !event.dataTransfer.files.length) return;
            event.preventDefault();
            files.add(Array.from(event.dataTransfer.files));
          }}
        >
          <label className="block">
            <span className="sr-only">{t('taskDetail.writeAComment')}</span>
            <textarea
              ref={commentInputRef}
              rows={3}
              maxLength={5000}
              disabled={isArchived || sendingComment}
              value={commentDraft}
              onChange={handleCommentChange}
              onKeyDown={handleCommentKeyDown}
              onPaste={(event) => {
                if (!writable || !event.clipboardData.files.length) return;
                event.preventDefault();
                files.add(Array.from(event.clipboardData.files));
              }}
              role="combobox"
              aria-autocomplete="list"
              aria-expanded={mentionQuery !== null}
              aria-controls="comment-mention-listbox"
              aria-activedescendant={mentionQuery !== null && activeMention
                ? `comment-mention-option-${activeMention.userId}`
                : undefined}
              placeholder={isArchived ? t('taskDetail.youCannotCommentInView') : t('taskDetail.writeACommentTypeTo')}
              className="block w-full resize-y border-0 bg-transparent p-0 text-sm outline-none"
            />
          </label>
          {files.pending.length > 0 && (
            <ul className="mt-2 flex flex-wrap gap-2" aria-label={t('taskComments.filesToSend')}>
              {files.pending.map((item) => (
                <li key={item.key} className="inline-flex max-w-full items-center gap-1.5 rounded-lg border border-[var(--df-border)] px-2 py-1 text-xs">
                  <PaperclipIcon className="size-3.5 shrink-0" />
                  <span className="min-w-0 truncate">{item.file.name}</span>
                  <button type="button" disabled={sendingComment} onClick={() => files.remove(item.key)}
                    aria-label={t('taskComments.removeFile', { filename: item.file.name })} className="grid size-6 place-items-center rounded-md hover:bg-[var(--df-surface-subtle)]">
                    <XIcon className="size-3" />
                  </button>
                </li>
              ))}
            </ul>
          )}
          <div className="mt-2 flex items-center justify-between gap-2">
            <label className={clsx('grid size-9 place-items-center rounded-lg border border-[var(--df-border)] text-[var(--df-ink-secondary)] pointer-coarse:size-11',
              writable && !sendingComment ? 'cursor-pointer hover:bg-[var(--df-surface-subtle)]' : 'opacity-50')} title={t('taskComments.attach')}>
              <PaperclipIcon className="size-4" />
              <span className="sr-only">{t('taskComments.attach')}</span>
              <input type="file" multiple data-testid="task-comment-file" className="sr-only" disabled={!writable || sendingComment}
                onChange={(event) => { files.add(Array.from(event.target.files ?? [])); event.target.value = ''; }} />
            </label>
            {length > 4_500 && <span className="tabular-nums text-xs text-[var(--df-ink-muted)]">{length}/5.000</span>}
            <button type="button" onClick={() => void sendComment()}
              disabled={isArchived || sendingComment || nothingToSend || [...commentDraft.trim()].length > 5000}
              className="df-tool df-tool-primary ml-auto !min-h-9 !px-3.5 font-semibold">
              {sendingComment && <LoadingSpinner className="size-3.5" />}
              <span>{sendingComment ? t('ciFailureClusters.sending') : t('taskDetail.sendComment')}</span>
            </button>
          </div>
        </div>
        {files.error && <p className="mt-2 text-xs text-rose-700" role="alert">{files.error}</p>}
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
      </div>
    </section>
  );
}
