import type { DraftPrPublishView, DraftPrStage } from '../../types/draftPr';
import { parseVerifiedDraftPrUrl } from '../../types/draftPr';
import { LoadingSpinner } from '../common/UiPrimitives';

const STAGE_LABEL: Record<DraftPrStage, string> = {
  CLAIMED: 'Đã tiếp nhận yêu cầu',
  TREE_PENDING: 'Đang chuẩn bị cây thay đổi',
  TREE_READY: 'Đã chuẩn bị cây thay đổi',
  COMMIT_PENDING: 'Đang tạo commit',
  COMMIT_READY: 'Đã tạo commit',
  REF_PENDING: 'Đang tạo nhánh',
  REF_READY: 'Đã tạo nhánh',
  PR_PENDING: 'Đang tạo pull request nháp',
  PR_READY: 'Đã tạo pull request nháp',
  SUCCEEDED: 'Đã tạo pull request nháp',
  RECONCILIATION_REQUIRED: 'Cần đối chiếu trạng thái GitHub',
};

export interface DraftPrStatusProps {
  operation: DraftPrPublishView | null;
  polling: boolean;
  busy: boolean;
  hasSubmitted: boolean;
  canCheckStatus: boolean;
  showResume: boolean;
  canResume: boolean;
  resumeDisabledReason?: string;
  onCheckStatus(): void;
  onResume(): void;
}

export function DraftPrStatus({
  operation,
  polling,
  busy,
  hasSubmitted,
  canCheckStatus,
  showResume,
  canResume,
  resumeDisabledReason,
  onCheckStatus,
  onResume,
}: DraftPrStatusProps) {
  const safeUrl = operation?.succeeded &&
    operation.pullRequestNumber !== null &&
    operation.pullRequestUrl !== null
    ? parseVerifiedDraftPrUrl(operation.pullRequestUrl, operation.pullRequestNumber)
    : null;

  return (
    <section className="space-y-2 rounded-xl border border-slate-200 bg-white/90 p-3" aria-label="Trạng thái xuất bản Draft PR">
      <h4 className="text-xs font-bold text-slate-700">Trạng thái xuất bản Draft PR</h4>

      {!operation && hasSubmitted && (
        <p className="text-[11px] leading-5 text-slate-600" role="status">
          Yêu cầu đã được gửi nhưng chưa đọc được trạng thái thao tác. Không tự động gửi lại; hãy kiểm tra trạng thái
          thủ công.
        </p>
      )}

      {operation && (
        <div className="space-y-1.5 text-[11px] leading-5 text-slate-600">
          <p data-stage={operation.stage}>
            <span className="font-semibold text-slate-800">{STAGE_LABEL[operation.stage]}</span>
          </p>
          {polling && (
            <p className="inline-flex items-center gap-1.5 text-indigo-700" role="status">
              <LoadingSpinner className="size-3.5" />
              Đang theo dõi trạng thái xuất bản…
            </p>
          )}
          {operation.stage === 'RECONCILIATION_REQUIRED' && (
            <p className="text-amber-900">
              Kiểm tra trạng thái để xác minh kết quả xuất bản trên GitHub.
            </p>
          )}
          {operation.succeeded && safeUrl && (
            <p>
              <a
                href={safeUrl}
                target="_blank"
                rel="noopener noreferrer"
                className="font-semibold text-indigo-700 underline hover:text-indigo-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                Mở pull request nháp trên GitHub
              </a>
            </p>
          )}
          {operation.succeeded && !safeUrl && (
            <p className="text-slate-600">
              Đã tạo pull request nháp nhưng chưa có liên kết GitHub đã xác minh để hiển thị.
            </p>
          )}
          {operation.baseDrift === true && (
            <p role="alert" className="rounded-lg border border-amber-200 bg-amber-50 px-2 py-1.5 text-amber-950">
              Nhánh cơ sở trên GitHub đã thay đổi so với bản xem trước. Kết quả xuất bản và liên kết (nếu có) vẫn được giữ lại, nhưng hãy kiểm tra pull request trên GitHub trước khi tiếp tục.
            </p>
          )}
        </div>
      )}

      {(hasSubmitted || (!operation?.succeeded && operation !== null)) && (
        <div className="flex flex-wrap items-center gap-2">
          <button
            type="button"
            disabled={busy || !canCheckStatus}
            onClick={onCheckStatus}
            className="inline-flex min-h-8 items-center rounded-lg border border-slate-300 bg-white px-2.5 text-xs font-semibold text-slate-700 transition hover:border-slate-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
          >
            Kiểm tra trạng thái
          </button>
          {showResume && (
            <button
              type="button"
              disabled={busy || !canResume}
              onClick={onResume}
              className="inline-flex min-h-8 items-center rounded-lg bg-indigo-600 px-2.5 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
            >
              Tiếp tục xuất bản
            </button>
          )}
        </div>
      )}

      {showResume && resumeDisabledReason && (
        <p className="text-[11px] leading-4 text-slate-500">{resumeDisabledReason}</p>
      )}
    </section>
  );
}
