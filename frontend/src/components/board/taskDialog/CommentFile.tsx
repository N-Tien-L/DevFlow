import { useEffect, useState } from 'react';
import { getTaskAttachmentDownloadUrl } from '../../../api/boardApi';
import { useAuth } from '../../../auth/AuthProvider';
import { useI18n } from '../../../i18n/I18nProvider';
import type { TaskAttachment } from '../../../types/board';
import { PaperclipIcon } from '../../common/Icons';
import { formatBytes } from '../attachmentText';

function isHttpUrl(value: unknown): value is string {
  if (typeof value !== 'string') return false;
  try {
    return ['https:', 'http:'].includes(new URL(value).protocol);
  } catch {
    return false;
  }
}

/** An image in place, any other file as a line with name and size. */
export function CommentFile({ file }: { file: TaskAttachment }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [preview, setPreview] = useState<string | null>(null);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    if (!file.image) return undefined;
    const controller = new AbortController();
    getTaskAttachmentDownloadUrl(request, file.id, 'inline', controller.signal).then((response) => {
      if (!controller.signal.aborted && isHttpUrl(response?.downloadUrl)) setPreview(response.downloadUrl);
    }).catch(() => { /* The line below still offers the download. */ });
    return () => controller.abort();
  }, [file.id, file.image, request]);

  const download = async () => {
    setFailed(false);
    try {
      const response = await getTaskAttachmentDownloadUrl(request, file.id, 'attachment');
      if (!isHttpUrl(response?.downloadUrl)) { setFailed(true); return; }
      const link = document.createElement('a');
      link.href = response.downloadUrl;
      link.rel = 'noopener noreferrer';
      link.target = '_blank';
      link.click();
    } catch {
      setFailed(true);
    }
  };

  return (
    <div className="min-w-0 space-y-1">
      {preview ? (
        <button type="button" onClick={() => void download()} aria-label={t('taskAttachments.download', { filename: file.filename })}
          className="block max-w-full overflow-hidden rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)]">
          <img src={preview} alt={file.filename} referrerPolicy="no-referrer" onError={() => setPreview(null)} className="max-h-48 max-w-full object-contain" />
        </button>
      ) : (
        <button type="button" onClick={() => void download()} aria-label={t('taskAttachments.download', { filename: file.filename })}
          className="inline-flex min-h-9 max-w-full items-center gap-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm hover:bg-[var(--df-surface-subtle)] pointer-coarse:min-h-11">
          <PaperclipIcon className="size-4 shrink-0" />
          <span className="min-w-0 truncate">{file.filename}</span>
          <span className="shrink-0 text-xs text-[var(--df-ink-muted)]">{formatBytes(file.byteSize)}</span>
        </button>
      )}
      {failed && <p role="alert" className="text-xs text-rose-700">{t('taskAttachments.theDownloadLinkIsNot')}</p>}
    </div>
  );
}
