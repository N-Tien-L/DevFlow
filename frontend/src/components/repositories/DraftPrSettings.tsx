import { useId } from 'react';
import type { ApiRequest } from '../../api/boardApi';
import { useDraftPrSettings } from '../../hooks/useDraftPrSettings';
import { FormAlert, SecondaryButton } from '../auth/FormControls';
import { LoadingSpinner } from '../common/UiPrimitives';

interface DraftPrSettingsProps {
  request: ApiRequest;
  workspaceId: string;
  repositoryId: string;
  canManage: boolean;
  locked?: boolean;
}

export function DraftPrSettings({
  request,
  workspaceId,
  repositoryId,
  canManage,
  locked = false,
}: DraftPrSettingsProps) {
  const headingId = useId();
  const checkboxId = useId();
  const controller = useDraftPrSettings({
    request,
    workspaceId,
    repositoryId,
    canManage,
  });

  if (!canManage) {
    return (
      <section aria-labelledby={headingId} className="mt-3 rounded-lg border border-[var(--df-border)] p-3">
        <h4 id={headingId} className="text-sm font-bold text-[var(--df-ink)]">Draft PR bằng AI</h4>
        <p className="mt-1 text-xs leading-5 text-[var(--df-ink-secondary)]">
          Chỉ OWNER hoặc ADMIN của workspace mới có thể xem hoặc thay đổi cài đặt draft PR.
        </p>
      </section>
    );
  }

  const retryBlocked = controller.retryAfterSeconds !== null &&
    controller.retryAfterSeconds > 0;
  const checkboxDisabled = locked || controller.loading ||
    controller.saving ||
    !controller.loaded ||
    retryBlocked ||
    (!controller.settings.available && !controller.settings.enabled);

  return (
    <section aria-labelledby={headingId} className="mt-3 rounded-lg border border-[var(--df-border)] p-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h4 id={headingId} className="text-sm font-bold text-[var(--df-ink)]">Draft PR bằng AI</h4>
          <p className="mt-1 text-xs leading-5 text-[var(--df-ink-secondary)]">
            Tính năng này mặc định tắt. Khi bật, thành viên có quyền ghi GitHub vẫn phải xem trước và xác nhận từng thay đổi.
          </p>
        </div>
        {controller.loading && (
          <span role="status" className="inline-flex items-center gap-2 text-xs text-[var(--df-ink-secondary)]">
            <LoadingSpinner className="size-4 text-indigo-600" />
            Đang tải cài đặt…
          </span>
        )}
      </div>

      {controller.error && (
        <FormAlert tone="error" className="mt-3">
          <p>{controller.error}</p>
          <div className="mt-2">
            <SecondaryButton
              disabled={controller.loading || retryBlocked}
              onClick={controller.reload}
              className="min-h-9 px-3 py-1 text-xs"
            >
              Tải lại cài đặt
            </SecondaryButton>
          </div>
        </FormAlert>
      )}

      <div className="mt-3 flex items-start gap-2.5">
        <input
          id={checkboxId}
          type="checkbox"
          checked={controller.settings.enabled}
          disabled={checkboxDisabled}
          aria-describedby={`${checkboxId}-hint`}
          onChange={(event) => void controller.update(event.target.checked)}
          className="mt-1 size-4 rounded border-[var(--df-border)]"
        />
        <div className="min-w-0">
          <label htmlFor={checkboxId} className="text-sm font-semibold text-[var(--df-ink)]">
            Cho phép tạo draft pull request bằng AI
          </label>
          <p id={`${checkboxId}-hint`} className="mt-1 text-xs leading-5 text-[var(--df-ink-secondary)]">
            {controller.saving
              ? 'Đang lưu cài đặt…'
              : controller.settings.available
                ? 'Chỉ áp dụng cho repository này và chỉ người có quyền quản lý mới thay đổi được.'
                : 'Draft PR chưa khả dụng cho kết nối GitHub App này cho đến khi quyền truy cập được xác minh.'}
          </p>
        </div>
      </div>
    </section>
  );
}
