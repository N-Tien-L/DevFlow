import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import { translate } from '../../i18n/translate';
import { ApiError } from '../../types/board';
import type { Translate } from '../../utils/translate';

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

const REFUSED = new Set([
  'FILE_TOO_LARGE', 'WORKSPACE_STORAGE_QUOTA_EXCEEDED', 'TASK_ATTACHMENT_LIMIT_REACHED', 'EXECUTABLE_FILE_REJECTED', 'MIME_TYPE_MISMATCH',
  'UNSUPPORTED_FILE_TYPE', 'INVALID_CONTENT_TYPE', 'INVALID_FILENAME', 'EMPTY_FILE', 'INVALID_FILE_SIZE',
]);

/** Whether the same file would be refused again. After any other error it can be sent once more. */
export function isFileRefused(reason: unknown): boolean {
  return REFUSED.has(problemCode(reason) ?? '');
}

export function attachmentErrorMessage(reason: unknown, maxFileBytes?: number, t: Translate = translate): string {
  const code = problemCode(reason);
  if (code === 'FILE_TOO_LARGE') {
    return maxFileBytes
      ? t('taskAttachments.theFileIsOverThe', { value: formatBytes(maxFileBytes) })
      : t('taskAttachments.theFileIsLargerThan');
  }
  if (code === 'WORKSPACE_STORAGE_QUOTA_EXCEEDED') {
    return t('taskAttachments.theWorkspaceIsOutOf');
  }
  if (code === 'TASK_ATTACHMENT_LIMIT_REACHED') {
    return t('taskAttachments.theTaskHasReachedThe');
  }
  if (code === 'EXECUTABLE_FILE_REJECTED') {
    return t('taskAttachments.executableOrScriptFilesExe');
  }
  if (code === 'MIME_TYPE_MISMATCH') {
    return t('taskAttachments.theFileContentDoesNot');
  }
  if (code === 'UNSUPPORTED_FILE_TYPE' || code === 'INVALID_CONTENT_TYPE') {
    return t('taskAttachments.thisFileTypeIsNot');
  }
  if (code === 'INVALID_FILENAME') {
    return t('taskAttachments.theFileNameIsNot');
  }
  if (code === 'EMPTY_FILE' || code === 'INVALID_FILE_SIZE') {
    return t('taskAttachments.emptyFilesCannotBeUploaded');
  }
  if (code === 'FILE_SIZE_MISMATCH') {
    return t('taskAttachments.theUploadedFileSizeDoes');
  }
  if (code === 'UPLOAD_EXPIRED' || code === 'UPLOAD_NOT_FOUND') {
    return t('taskAttachments.theUploadSessionExpiredOr');
  }
  if (code === 'UPLOAD_CONFLICT') {
    return t('taskAttachments.theUploadedFileChangedDuring');
  }
  if (code === 'STORAGE_UNAVAILABLE') {
    return t('taskAttachments.fileStorageIsTemporarilyUnavailable');
  }
  if (code === 'BOARD_ARCHIVED' || code === 'TASK_ARCHIVED') {
    return t('taskAttachments.attachmentsCannotBeChangedWhile');
  }
  if (code === 'BOARD_BUSY') {
    return t('taskAttachments.theBoardIsBeingUpdated');
  }
  if (code === 'RATE_LIMIT_EXCEEDED' || (reason instanceof ApiError && reason.status === 429)) {
    const seconds = retryAfterSeconds(reason) ?? 5;
    return t('workspaceSettings.deleteErrorRateLimited', { seconds });
  }
  if (code === 'INVALID_UPLOAD_URL') {
    return t('taskAttachments.theUploadLinkIsNot');
  }
  if (code === 'STORAGE_UPLOAD_FAILED') {
    return t('taskAttachments.couldNotUploadTheFile');
  }
  if (reason instanceof ApiError) {
    if (reason.status === 404) return t('taskAttachments.fileNotFoundOrYou');
    return boardCrudErrorMessage(reason, t('taskAttachments.couldNotCompleteTheAttachment'), t);
  }
  if (reason instanceof Error && reason.message) return reason.message;
  return t('taskAttachments.couldNotCompleteTheAttachment');
}
