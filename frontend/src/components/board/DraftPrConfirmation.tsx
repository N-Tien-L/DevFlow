import type { DraftPrPreview } from '../../types/draftPr';

function formatExpiry(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return value;
  return date.toLocaleString('vi-VN', { dateStyle: 'short', timeStyle: 'medium' });
}

export interface DraftPrConfirmationProps {
  preview: DraftPrPreview;
  repositoryName: string | null;
  busy: boolean;
  disabled: boolean;
  onConfirm(): void;
  onCancel(): void;
}

export function DraftPrConfirmation({
  preview,
  repositoryName,
  busy,
  disabled,
  onConfirm,
  onCancel,
}: DraftPrConfirmationProps) {
  const blocked = busy || disabled;
  return (
    <section
      className="space-y-2.5 rounded-xl border border-amber-200 bg-amber-50/75 p-3"
      aria-labelledby="draft-pr-confirm-title"
      aria-busy={busy}
    >
      <div>
        <h4 id="draft-pr-confirm-title" className="text-xs font-bold text-amber-950">
          Xác nhận tạo Draft PR
        </h4>
        <p className="mt-1 text-[11px] leading-5 text-amber-900">
          Kho lưu trữ: <span className="font-semibold">{repositoryName ?? 'Không xác định'}</span>. Nhánh đích:{' '}
          <span className="font-mono-code break-all">{preview.branch}</span>. Hết hạn lúc{' '}
          <time dateTime={preview.expiresAt}>{formatExpiry(preview.expiresAt)}</time>.
        </p>
      </div>

      <p className="text-[11px] leading-5 text-amber-950">
        Tạo nhánh, commit và pull request nháp trên GitHub có thể kích hoạt GitHub Actions/CI và webhook của kho lưu
        trữ. Chỉ bấm xác nhận nếu bạn đã xem đúng nội dung diff ở trên.
      </p>
      <p className="text-[11px] leading-5 text-amber-900">
        DevFlow chỉ gửi digest của bản xem trước đã lưu; bạn không thể thay thế nội dung, nhánh hay kho lưu trữ ở bước
        xác nhận.
      </p>

      <div className="flex flex-wrap items-center gap-2">
        <button
          type="button"
          disabled={blocked}
          onClick={onConfirm}
          className="inline-flex min-h-8 items-center gap-1.5 rounded-lg bg-indigo-600 px-3 text-xs font-semibold text-white transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 focus-visible:ring-offset-1 disabled:opacity-45"
        >
          Xác nhận tạo Draft PR
        </button>
        <button
          type="button"
          disabled={blocked}
          onClick={onCancel}
          className="inline-flex min-h-8 items-center rounded-lg border border-slate-300 bg-white px-3 text-xs font-semibold text-slate-700 transition hover:border-slate-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-45"
        >
          Hủy bản xem trước
        </button>
      </div>
    </section>
  );
}
