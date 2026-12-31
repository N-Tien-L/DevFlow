import clsx from 'clsx';
import { useDraftPr } from '../../hooks/useDraftPr';
import { isDraftPrPreviewExpired, type DraftPrPreview as DraftPrPreviewData } from '../../types/draftPr';
import { LoadingSpinner } from '../common/UiPrimitives';
import { DraftPrConfirmation } from './DraftPrConfirmation';
import { DraftPrStatus } from './DraftPrStatus';

function formatExpiry(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return date.toLocaleString('vi-VN', { dateStyle: 'short', timeStyle: 'medium' });
}

export function DraftPrPreview({
  preview,
  repositoryName,
}: {
  preview: DraftPrPreviewData;
  repositoryName: string | null;
}) {
  if (isDraftPrPreviewExpired(preview)) return null;
  return (
    <div
      className="space-y-2.5 rounded-xl border border-slate-200 bg-white p-3"
      data-testid="draft-pr-preview"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="text-xs font-bold text-slate-700">Bản xem trước Draft PR</h4>
        <span className="rounded bg-indigo-50 px-1.5 py-0.5 text-[10px] font-bold text-indigo-700 ring-1 ring-inset ring-indigo-200">
          Chưa ghi lên GitHub
        </span>
      </div>

      <dl className="grid gap-1.5 text-[11px] leading-4 text-slate-600 sm:grid-cols-2">
        <div>
          <dt className="font-semibold text-slate-700">Kho lưu trữ đích</dt>
          <dd className="break-all">{repositoryName ?? 'Không xác định'}</dd>
        </div>
        <div>
          <dt className="font-semibold text-slate-700">Nhánh đích</dt>
          <dd className="font-mono-code break-all">{preview.branch}</dd>
        </div>
        <div>
          <dt className="font-semibold text-slate-700">Bản gốc (base revision)</dt>
          <dd className="font-mono-code break-all">{preview.baseSha}</dd>
        </div>
        <div>
          <dt className="font-semibold text-slate-700">Hết hạn</dt>
          <dd>
            <time dateTime={preview.expiresAt}>{formatExpiry(preview.expiresAt)}</time>
          </dd>
        </div>
      </dl>

      <div>
        <p className="text-[11px] font-semibold text-slate-700">
          Tệp thay đổi ({preview.files.length})
        </p>
        <ul className="mt-1 list-disc space-y-0.5 pl-4 text-[11px] leading-4 text-slate-600">
          {preview.files.map((file) => (
            <li key={file} className="font-mono-code break-all">{file}</li>
          ))}
        </ul>
      </div>

      <div className="space-y-1">
        <p className="text-[11px] font-semibold text-slate-700">Nội dung diff chính xác</p>
        <pre className="max-h-72 overflow-auto rounded-xl bg-slate-900/95 p-2.5 text-[11px] leading-4 text-slate-100">
          <code className="font-mono-code whitespace-pre">{preview.diff}</code>
        </pre>
        <p className="text-[10px] leading-4 text-slate-500">
          Diff được hiển thị nguyên văn dưới dạng văn bản; mọi thẻ HTML trong diff không được thực thi.
        </p>
      </div>
    </div>
  );
}

const FEEDBACK_STYLE = {
  info: 'border-sky-200 bg-sky-50/90 text-sky-900',
  success: 'border-emerald-200 bg-emerald-50/90 text-emerald-900',
  warning: 'border-amber-200 bg-amber-50/90 text-amber-950',
  error: 'border-rose-200 bg-rose-50/90 text-rose-900',
} as const;

export function DraftPrPanel({
  workspaceId,
  taskId,
  canEdit,
}: {
  workspaceId: string;
  taskId: string;
  canEdit: boolean;
}) {
  const draft = useDraftPr(workspaceId, taskId);
  const retryBlocked = draft.retryAt !== null && draft.retryAt > Date.now();
  const activePreview = draft.preview && !isDraftPrPreviewExpired(draft.preview)
    ? draft.preview
    : null;
  const inspectOperation = draft.operation ?? draft.priorOperation ?? null;
  const showStart = !activePreview && !draft.hasSubmitted && !draft.grantRequired;
  const showStatus = inspectOperation !== null || draft.hasSubmitted;

  return (
    <section
      className="space-y-3 rounded-2xl border border-slate-200/90 bg-slate-50/75 p-4"
      aria-label="Draft PR từ bản vá AI"
      data-testid="draft-pr-section"
      aria-busy={draft.busy}
    >
      <div>
        <h3 className="text-xs font-bold uppercase tracking-wider text-slate-500">Draft PR từ bản vá AI</h3>
        <p className="mt-1 text-[11px] leading-5 text-slate-500">
          Chọn tạo bản xem trước để đọc bản vá, kể cả sau khi cấp quyền GitHub. Chỉ khi bạn xác nhận, DevFlow mới
          xuất bản bản vá lên GitHub.
        </p>
      </div>

      {!canEdit && (
        <p className="text-[11px] leading-4 text-slate-500">
          Công việc đang ở trạng thái chỉ đọc nên không thể tạo hoặc tiếp tục xuất bản Draft PR.
        </p>
      )}

      {draft.feedback && (
        <div
          className={clsx('rounded-xl border p-2.5 text-[11px] leading-5', FEEDBACK_STYLE[draft.feedback.tone])}
          role={draft.feedback.tone === 'error' || draft.feedback.tone === 'warning' ? 'alert' : 'status'}
        >
          {draft.feedback.message}
        </div>
      )}

      {showStart && (
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={!canEdit || !draft.canStartPreview}
            onClick={() => void draft.startPreview()}
            className="inline-flex min-h-8 items-center rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 text-xs font-semibold text-indigo-800 transition hover:border-indigo-300 hover:bg-indigo-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            Tạo bản xem trước Draft PR
          </button>
          {!draft.operation && !draft.priorOperation && (
            <button
              type="button"
              disabled={!draft.canCheckLatest}
              onClick={() => void draft.checkLatest()}
              className="inline-flex min-h-8 items-center rounded-lg border border-slate-300 bg-white px-2.5 text-xs font-semibold text-slate-700 transition hover:border-slate-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
            >
              Kiểm tra Draft PR gần nhất
            </button>
          )}
        </div>
      )}

      {draft.grantRequired && (
        <div className="space-y-1.5">
          <button
            type="button"
            disabled={!canEdit || !draft.canAuthorize}
            onClick={() => void draft.authorizeGitHub()}
            className="inline-flex min-h-8 items-center rounded-lg bg-indigo-600 px-2.5 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            Cấp quyền GitHub
          </button>
        </div>
      )}

      {draft.busy && !activePreview && !showStatus && (
        <p className="inline-flex items-center gap-1.5 text-[11px] text-slate-500" role="status">
          <LoadingSpinner className="size-3.5 text-indigo-600" />
          Đang xử lý yêu cầu Draft PR…
        </p>
      )}

      {activePreview && (
        <>
          <DraftPrPreview preview={activePreview} repositoryName={draft.repositoryName} />
          <DraftPrConfirmation
            preview={activePreview}
            repositoryName={draft.repositoryName}
            busy={draft.busy}
            disabled={!canEdit || retryBlocked}
            onConfirm={() => void draft.confirmPreview()}
            onCancel={() => void draft.cancelPreview()}
          />
        </>
      )}

      {showStatus && (
        <DraftPrStatus
          operation={inspectOperation}
          polling={draft.polling}
          busy={draft.busy}
          hasSubmitted={draft.hasSubmitted}
          canCheckStatus={draft.canCheckStatus}
          showResume={draft.showResume}
          canResume={canEdit && draft.canResume}
          resumeDisabledReason={
            !canEdit
              ? 'Công việc đang ở trạng thái chỉ đọc.'
              : draft.previewExpired
                ? 'Bản xem trước đã hết hạn nên không thể tiếp tục xuất bản; chỉ có thể kiểm tra trạng thái thao tác.'
                : retryBlocked
                  ? 'Vui lòng chờ theo hướng dẫn trước khi thao tác lại.'
                  : !draft.polling && !draft.canResume
                    ? 'Hãy kiểm tra trạng thái trước khi tiếp tục xuất bản.'
                    : undefined
          }
          onCheckStatus={() => void draft.checkStatus()}
          onResume={() => void draft.resumePublish()}
        />
      )}
    </section>
  );
}
