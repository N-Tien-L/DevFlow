import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import {
  deleteTaskAttachment,
  getTaskAttachmentDownloadUrl,
  listTaskAttachments,
  uploadTaskAttachment,
} from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import { ApiError, type TaskAttachment } from '../../types/board';
import {
  AlertCircleIcon,
  DownloadIcon,
  FileTextIcon,
  ImageIcon,
  PaperclipIcon,
  RefreshIcon,
  TrashIcon,
  UploadCloudIcon,
  XIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { translate } from '../../i18n/translate';
import type { Translate } from '../../utils/translate';
import type { MessageKey } from '../../i18n/messages.vi';
import { taskPanelClass } from './taskPanel';

interface TaskAttachmentsSectionProps {
  taskId: string;
  canEdit: boolean;
  refreshVersion?: number;
  onCountChanged?(count: number): void;
}

type UploadStage = 'presigning' | 'uploading' | 'confirming' | null;

const STAGE_LABEL: Record<Exclude<UploadStage, null>, MessageKey> = {
  presigning: 'taskAttachments.preparingTheUploadLink',
  uploading: 'taskAttachments.uploadingTheFileToStorage',
  confirming: 'taskAttachments.verifyingTheFileFormat',
};

const ALLOWED_INPUT_ACCEPT = [
  'image/png',
  'image/jpeg',
  'image/gif',
  'image/webp',
  'application/pdf',
  'application/zip',
  'application/vnd.openxmlformats-officedocument.wordprocessingml.document',
  'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet',
  'text/plain',
  'text/csv',
  'text/markdown',
  'application/json',
  '.png',
  '.jpg',
  '.jpeg',
  '.gif',
  '.webp',
  '.pdf',
  '.zip',
  '.docx',
  '.xlsx',
  '.txt',
  '.log',
  '.csv',
  '.md',
  '.json',
].join(',');

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(2)} GB`;
}

function isSafeHttpUrl(url: string): boolean {
  try {
    const parsed = new URL(url);
    return parsed.protocol === 'https:' || parsed.protocol === 'http:';
  } catch {
    return false;
  }
}

function isAbortError(reason: unknown): boolean {
  return (
    (reason instanceof DOMException && reason.name === 'AbortError') ||
    (reason instanceof Error && reason.name === 'AbortError')
  );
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

export function TaskAttachmentsSection({
  taskId,
  canEdit,
  refreshVersion = 0,
  onCountChanged,
}: TaskAttachmentsSectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const fileInputRef = useRef<HTMLInputElement>(null);
  const activeTaskIdRef = useRef(taskId);
  activeTaskIdRef.current = taskId;
  const itemsTaskIdRef = useRef(taskId);
  const loadSeqRef = useRef(0);
  const loadControllerRef = useRef<AbortController | null>(null);
  const uploadControllerRef = useRef<AbortController | null>(null);
  const downloadControllerRef = useRef<AbortController | null>(null);
  const previewControllerRef = useRef<AbortController | null>(null);
  const previewRequestedIdsRef = useRef<Set<string>>(new Set());
  const onCountChangedRef = useRef(onCountChanged);
  onCountChangedRef.current = onCountChanged;

  const [items, setItems] = useState<TaskAttachment[]>([]);
  const [workspaceUsedBytes, setWorkspaceUsedBytes] = useState(0);
  const [workspaceQuotaBytes, setWorkspaceQuotaBytes] = useState(0);
  const [maxFileBytes, setMaxFileBytes] = useState(10_485_760);
  const [maxAttachmentsPerTask, setMaxAttachmentsPerTask] = useState(20);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);
  const [uploadStage, setUploadStage] = useState<UploadStage>(null);
  const [uploadingFilename, setUploadingFilename] = useState<string | null>(null);
  const [dragActive, setDragActive] = useState(false);
  const [downloadingId, setDownloadingId] = useState<string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [deletingId, setDeletingId] = useState<string | null>(null);
  const [previewUrls, setPreviewUrls] = useState<Record<string, string>>({});
  const [expandedImage, setExpandedImage] = useState<{ id: string; filename: string; url: string } | null>(null);

  const loadAttachments = useCallback(async (options?: { resetPreviews?: boolean }) => {
    loadControllerRef.current?.abort();
    const controller = new AbortController();
    loadControllerRef.current = controller;
    const seq = ++loadSeqRef.current;
    const targetTaskId = taskId;
    if (options?.resetPreviews) {
      previewControllerRef.current?.abort();
      previewControllerRef.current = null;
      previewRequestedIdsRef.current.clear();
      setPreviewUrls({});
      setExpandedImage(null);
    }
    setLoading(true);
    setLoadError(null);
    try {
      const response = await listTaskAttachments(request, targetTaskId, controller.signal);
      if (controller.signal.aborted || seq !== loadSeqRef.current || activeTaskIdRef.current !== targetTaskId) return;
      const list = Array.isArray(response?.items) ? response.items : [];
      itemsTaskIdRef.current = targetTaskId;
      setItems(list);
      setExpandedImage((current) => (current && list.some((item) => item.id === current.id) ? current : null));
      setWorkspaceUsedBytes(response?.workspaceUsedBytes ?? 0);
      setWorkspaceQuotaBytes(response?.workspaceQuotaBytes ?? 0);
      if (response?.maxFileBytes) setMaxFileBytes(response.maxFileBytes);
      if (response?.maxAttachmentsPerTask) setMaxAttachmentsPerTask(response.maxAttachmentsPerTask);
      onCountChangedRef.current?.(list.length);
    } catch (reason) {
      if (controller.signal.aborted || seq !== loadSeqRef.current || isAbortError(reason)) {
        return;
      }
      setLoadError(t('taskAttachments.couldNotLoadTheAttachments'));
    } finally {
      if (loadControllerRef.current === controller) {
        loadControllerRef.current = null;
      }
      if (!controller.signal.aborted && seq === loadSeqRef.current) {
        setLoading(false);
      }
    }
  }, [request, taskId, t]);

  useEffect(() => {
    previewRequestedIdsRef.current.clear();
    itemsTaskIdRef.current = taskId;
    setItems([]);
    setPreviewUrls({});
    setExpandedImage(null);
    setActionError(null);
    setUploadStage(null);
    setUploadingFilename(null);
    setConfirmDeleteId(null);
    setDownloadingId(null);
    setDeletingId(null);
    return () => {
      loadControllerRef.current?.abort();
      loadControllerRef.current = null;
      uploadControllerRef.current?.abort();
      uploadControllerRef.current = null;
      downloadControllerRef.current?.abort();
      downloadControllerRef.current = null;
      previewControllerRef.current?.abort();
      previewControllerRef.current = null;
    };
  }, [taskId]);

  useEffect(() => {
    void loadAttachments();
    return () => {
      loadControllerRef.current?.abort();
    };
  }, [loadAttachments, refreshVersion]);

  // Fetch short-lived inline preview URLs ONLY for verified safe raster images,
  // tracking requested IDs in a ref so resolving one preview never aborts sibling fetches.
  useEffect(() => {
    if (itemsTaskIdRef.current !== taskId) return;
    const imageItems = items.filter(
      (item) => item.image && item.taskId === taskId && !previewRequestedIdsRef.current.has(item.id),
    );
    if (imageItems.length === 0) return;
    if (!previewControllerRef.current || previewControllerRef.current.signal.aborted) {
      previewControllerRef.current = new AbortController();
    }
    const controller = previewControllerRef.current;
    const targetTaskId = taskId;
    for (const item of imageItems) {
      previewRequestedIdsRef.current.add(item.id);
    }
    void Promise.all(
      imageItems.map(async (item) => {
        try {
          const response = await getTaskAttachmentDownloadUrl(request, item.id, 'inline', controller.signal);
          if (controller.signal.aborted || activeTaskIdRef.current !== targetTaskId) return;
          if (response?.downloadUrl && isSafeHttpUrl(response.downloadUrl)) {
            setPreviewUrls((current) => ({ ...current, [item.id]: response.downloadUrl }));
          } else {
            previewRequestedIdsRef.current.delete(item.id);
          }
        } catch {
          if (!controller.signal.aborted && activeTaskIdRef.current === targetTaskId) {
            previewRequestedIdsRef.current.delete(item.id);
          }
          // Thumbnail preview is best-effort; download button remains available.
        }
      }),
    );
  }, [items, request, taskId]);

  const handleFiles = async (fileList: FileList | File[]) => {
    const files = Array.from(fileList);
    if (files.length === 0 || !canEdit || uploadStage !== null) return;
    const file = files[0];
    setActionError(null);

    if (file.size <= 0) {
      setActionError(t('taskAttachments.emptyFilesCannotBeUploaded'));
      return;
    }
    if (maxFileBytes > 0 && file.size > maxFileBytes) {
      setActionError(t('taskAttachments.theFileIsOverThe', { value: formatBytes(maxFileBytes) }));
      return;
    }

    const targetTaskId = taskId;
    const controller = new AbortController();
    uploadControllerRef.current = controller;
    setUploadingFilename(file.name);
    setUploadStage('presigning');
    try {
      const created = await uploadTaskAttachment(request, targetTaskId, file, {
        signal: controller.signal,
        onStageChange: (stage) => {
          if (!controller.signal.aborted && activeTaskIdRef.current === targetTaskId) {
            setUploadStage(stage);
          }
        },
      });
      if (controller.signal.aborted || activeTaskIdRef.current !== targetTaskId) return;
      setItems((current) => {
        const next = [...current.filter((item) => item.id !== created.id), created];
        onCountChangedRef.current?.(next.length);
        return next;
      });
      setWorkspaceUsedBytes((current) => current + created.byteSize);
    } catch (reason) {
      if (controller.signal.aborted || activeTaskIdRef.current !== targetTaskId || isAbortError(reason)) {
        return;
      }
      setActionError(attachmentErrorMessage(reason, maxFileBytes, t));
    } finally {
      if (uploadControllerRef.current === controller) {
        uploadControllerRef.current = null;
        setUploadStage(null);
        setUploadingFilename(null);
      }
      if (fileInputRef.current) {
        fileInputRef.current.value = '';
      }
    }
  };

  const handleDownload = async (attachment: TaskAttachment) => {
    if (downloadingId === attachment.id) return;
    downloadControllerRef.current?.abort();
    const controller = new AbortController();
    downloadControllerRef.current = controller;
    setDownloadingId(attachment.id);
    setActionError(null);
    try {
      const response = await getTaskAttachmentDownloadUrl(
        request,
        attachment.id,
        'attachment',
        controller.signal,
      );
      if (controller.signal.aborted) return;
      if (!response?.downloadUrl || !isSafeHttpUrl(response.downloadUrl)) {
        setActionError(t('taskAttachments.theDownloadLinkIsNot'));
        return;
      }
      const link = document.createElement('a');
      link.href = response.downloadUrl;
      link.target = '_blank';
      link.rel = 'noopener noreferrer';
      link.download = attachment.filename;
      document.body.appendChild(link);
      link.click();
      link.remove();
    } catch (reason) {
      if (controller.signal.aborted || isAbortError(reason)) return;
      setActionError(attachmentErrorMessage(reason, maxFileBytes, t));
    } finally {
      if (downloadControllerRef.current === controller) {
        downloadControllerRef.current = null;
      }
      if (!controller.signal.aborted) {
        setDownloadingId(null);
      }
    }
  };

  const handleDelete = async (attachment: TaskAttachment) => {
    if (!canEdit || deletingId !== null) return;
    const targetTaskId = taskId;
    setDeletingId(attachment.id);
    setActionError(null);
    try {
      await deleteTaskAttachment(request, attachment.id);
      if (activeTaskIdRef.current !== targetTaskId) return;
      setConfirmDeleteId(null);
      previewRequestedIdsRef.current.delete(attachment.id);
      setItems((current) => {
        const next = current.filter((item) => item.id !== attachment.id);
        onCountChangedRef.current?.(next.length);
        return next;
      });
      setWorkspaceUsedBytes((current) => Math.max(0, current - attachment.byteSize));
      setPreviewUrls((current) => {
        const next = { ...current };
        delete next[attachment.id];
        return next;
      });
      setExpandedImage((current) => (current?.id === attachment.id ? null : current));
    } catch (reason) {
      if (activeTaskIdRef.current !== targetTaskId) return;
      setConfirmDeleteId(null);
      setActionError(attachmentErrorMessage(reason, maxFileBytes, t));
    } finally {
      if (activeTaskIdRef.current === targetTaskId) {
        setDeletingId((current) => (current === attachment.id ? null : current));
      }
    }
  };

  const quotaPercent = workspaceQuotaBytes > 0
    ? Math.min(100, Math.round((workspaceUsedBytes / workspaceQuotaBytes) * 100))
    : 0;

  return (
    <section
      className={taskPanelClass}
      aria-label={t('taskAttachments.attachments')}
      data-testid="task-attachments-section"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <PaperclipIcon className="size-4 text-indigo-600" />
          <h3 className="text-sm font-bold text-slate-900">{t('taskAttachments.attachments')}</h3>
          <span className="tabular-nums rounded-full bg-slate-100 px-2 py-0.5 text-[11px] font-semibold text-slate-600">
            {items.length}/{maxAttachmentsPerTask}
          </span>
        </div>

        <div className="flex items-center gap-2">
          {workspaceQuotaBytes > 0 && (
            <span
              className={clsx(
                'tabular-nums rounded-md px-2 py-0.5 text-[11px] font-medium',
                quotaPercent >= 90 ? 'bg-rose-50 text-rose-700' : 'bg-slate-100 text-slate-600',
              )}
              title={t('taskAttachments.attachmentStorageUsedAcrossThe')}
              data-testid="workspace-quota-usage"
            >
              {formatBytes(workspaceUsedBytes)} / {formatBytes(workspaceQuotaBytes)}
            </span>
          )}
          <button
            type="button"
            onClick={() => void loadAttachments({ resetPreviews: true })}
            disabled={loading}
            className="inline-flex min-h-8 items-center gap-1 rounded-lg px-2 py-1 text-xs font-semibold text-indigo-700 transition hover:bg-indigo-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            <RefreshIcon className={clsx('size-3.5', loading && 'animate-spin motion-reduce:animate-none')} />
            <span>{t('common.refresh')}</span>
          </button>
        </div>
      </div>

      {canEdit && (
        <div
          onDragOver={(event) => {
            event.preventDefault();
            if (uploadStage === null) setDragActive(true);
          }}
          onDragLeave={() => setDragActive(false)}
          onDrop={(event) => {
            event.preventDefault();
            setDragActive(false);
            if (event.dataTransfer?.files?.length) {
              void handleFiles(event.dataTransfer.files);
            }
          }}
          className={clsx(
            'mt-3 flex flex-col items-center justify-between gap-2 rounded-xl border border-dashed px-3.5 py-3 text-xs transition sm:flex-row',
            dragActive
              ? 'border-indigo-500 bg-indigo-50/70 text-indigo-900'
              : 'border-slate-300 bg-slate-50/70 text-slate-600',
          )}
        >
          <div className="flex items-center gap-2.5">
            <UploadCloudIcon className="size-4 shrink-0 text-indigo-600" />
            <div>
              <p className="font-semibold text-slate-800">
                {t('taskAttachments.dragFilesHereOrChoose')}
              </p>
              <p className="text-[11px] text-slate-500">
                {t('taskAttachments.imagesPngJpgGifWebp', { value: formatBytes(maxFileBytes) })}
              </p>
            </div>
          </div>

          <input
            ref={fileInputRef}
            type="file"
            tabIndex={-1}
            accept={ALLOWED_INPUT_ACCEPT}
            aria-label={t('taskAttachments.chooseAttachments')}
            disabled={uploadStage !== null}
            onChange={(event) => {
              if (event.target.files?.length) {
                void handleFiles(event.target.files);
              }
            }}
            className="sr-only"
          />
          <button
            type="button"
            disabled={uploadStage !== null}
            onClick={() => fileInputRef.current?.click()}
            className="inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-xl bg-indigo-600 px-3 py-1.5 text-xs font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
          >
            {uploadStage !== null ? (
              <LoadingSpinner className="size-3.5 text-white" />
            ) : (
              <UploadCloudIcon className="size-3.5" />
            )}
            <span>{t('taskAttachments.uploadFiles')}</span>
          </button>
        </div>
      )}

      {uploadStage !== null && (
        <div
          className="mt-2.5 flex items-center gap-2 rounded-xl border border-indigo-200 bg-indigo-50/70 px-3 py-2 text-xs font-medium text-indigo-900"
          role="status"
          data-testid="attachment-upload-progress"
        >
          <LoadingSpinner className="size-3.5 shrink-0 text-indigo-600" />
          <span className="truncate">
            {uploadingFilename ? `${uploadingFilename}: ` : ''}
            {t(STAGE_LABEL[uploadStage])}
          </span>
        </div>
      )}

      {actionError && (
        <div
          className="mt-2.5 flex items-start gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs font-medium text-rose-800"
          role="alert"
          data-testid="attachment-error"
        >
          <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
          <span>{actionError}</span>
        </div>
      )}

      {loading && items.length === 0 && (
        <div className="mt-3 flex items-center gap-2 text-xs text-slate-500" role="status">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          <span>{t('taskAttachments.loadingAttachments')}</span>
        </div>
      )}

      {loadError && (
        <p className="mt-3 flex items-center gap-1.5 rounded-lg bg-rose-50 px-3 py-2 text-xs font-medium text-rose-700" role="alert">
          <AlertCircleIcon className="size-3.5 shrink-0" />
          <span>{loadError}</span>
        </p>
      )}

      {!loading && !loadError && items.length === 0 && (
        <p className="mt-3 rounded-xl border border-dashed border-slate-200 bg-slate-50/70 px-3.5 py-3 text-center text-xs text-slate-500">
          {t('taskAttachments.thisTaskHasNoAttachments')}
        </p>
      )}

      {items.length > 0 && (
        <ul className="mt-3 space-y-2" aria-label={t('taskAttachments.attachmentList')}>
          {items.map((attachment) => {
            const previewUrl = attachment.image ? previewUrls[attachment.id] : undefined;
            const isConfirmingDelete = confirmDeleteId === attachment.id;
            const isDeleting = deletingId === attachment.id;
            return (
              <li
                key={attachment.id}
                className="flex flex-wrap items-center justify-between gap-2.5 rounded-xl border border-slate-200/80 bg-slate-50/75 p-2.5"
                data-testid={`attachment-item-${attachment.id}`}
              >
                <div className="flex min-w-0 flex-1 items-center gap-2.5">
                  {previewUrl ? (
                    <button
                      type="button"
                      onClick={() =>
                        setExpandedImage({ id: attachment.id, filename: attachment.filename, url: previewUrl })
                      }
                      className="size-11 shrink-0 overflow-hidden rounded-lg border border-slate-200 bg-white focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                      aria-label={t('taskAttachments.previewImage', { filename: attachment.filename })}
                    >
                      <img
                        src={previewUrl}
                        alt={attachment.filename}
                        className="size-full object-cover"
                        loading="lazy"
                      />
                    </button>
                  ) : (
                    <span className="grid size-11 shrink-0 place-items-center rounded-lg border border-slate-200 bg-white text-slate-500">
                      {attachment.image ? (
                        <ImageIcon className="size-4 text-indigo-500" />
                      ) : (
                        <FileTextIcon className="size-4 text-slate-500" />
                      )}
                    </span>
                  )}
                  <div className="min-w-0 flex-1">
                    <p className="truncate text-xs font-semibold text-slate-900" title={attachment.filename}>
                      {attachment.filename}
                    </p>
                    <p className="tabular-nums mt-0.5 text-[11px] text-slate-500">
                      {formatBytes(attachment.byteSize)} · {attachment.contentType}
                    </p>
                  </div>
                </div>

                <div className="flex shrink-0 items-center gap-1.5">
                  <button
                    type="button"
                    disabled={downloadingId === attachment.id || isDeleting}
                    onClick={() => void handleDownload(attachment)}
                    aria-label={t('taskAttachments.download', { filename: attachment.filename })}
                    className="inline-flex min-h-8 items-center gap-1 rounded-lg border border-slate-200 bg-white px-2.5 py-1 text-xs font-semibold text-slate-700 transition hover:border-indigo-300 hover:text-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
                  >
                    {downloadingId === attachment.id ? (
                      <LoadingSpinner className="size-3.5 text-indigo-600" />
                    ) : (
                      <DownloadIcon className="size-3.5" />
                    )}
                    <span>{t('taskAttachments.download2')}</span>
                  </button>

                  {canEdit && (
                    isConfirmingDelete ? (
                      <div className="inline-flex items-center gap-1 rounded-lg border border-rose-200 bg-rose-50 px-2 py-1 text-xs">
                        <button
                          type="button"
                          disabled={isDeleting}
                          onClick={() => void handleDelete(attachment)}
                          className="font-semibold text-rose-700 hover:underline disabled:opacity-50"
                        >
                          {isDeleting ? t('boardCustomFields.deleting') : t('taskAttachments.confirm')}
                        </button>
                        <button
                          type="button"
                          disabled={isDeleting}
                          onClick={() => setConfirmDeleteId(null)}
                          className="text-slate-600 hover:underline"
                        >
                          {t('common.cancel')}
                        </button>
                      </div>
                    ) : (
                      <button
                        type="button"
                        disabled={deletingId !== null}
                        onClick={() => {
                          setActionError(null);
                          setConfirmDeleteId(attachment.id);
                        }}
                        aria-label={t('taskAttachments.delete', { filename: attachment.filename })}
                        className="grid size-8 place-items-center rounded-lg text-slate-500 transition hover:bg-rose-50 hover:text-rose-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500 disabled:opacity-45"
                      >
                        <TrashIcon className="size-3.5" />
                      </button>
                    )
                  )}
                </div>
              </li>
            );
          })}
        </ul>
      )}

      {expandedImage && (
        <div
          className="mt-3 rounded-xl border border-slate-200 bg-slate-950/5 p-3"
          data-testid="attachment-image-preview"
        >
          <div className="mb-2 flex items-center justify-between gap-2">
            <span className="truncate text-xs font-semibold text-slate-800">{expandedImage.filename}</span>
            <button
              type="button"
              onClick={() => setExpandedImage(null)}
              aria-label={t('taskAttachments.closeImagePreview')}
              className="grid size-7 place-items-center rounded-lg text-slate-600 hover:bg-white hover:text-slate-900"
            >
              <XIcon className="size-4" />
            </button>
          </div>
          <img
            src={expandedImage.url}
            alt={expandedImage.filename}
            className="max-h-72 w-full rounded-lg bg-white object-contain"
          />
        </div>
      )}
    </section>
  );
}
