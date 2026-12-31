import clsx from 'clsx';
import type { BadgeTone } from '../common/UiPrimitives';
import type { RepositoryConnection } from '../../hooks/useGitHubAppConnection';
import { formatRelativeTime } from '../../utils/formatRelativeTime';

const MANUAL_STATUS_META: Record<string, { label: string; tone: BadgeTone }> = {
  PENDING: { label: 'Chờ ping', tone: 'warning' },
  VERIFIED: { label: 'Đã xác minh', tone: 'success' },
  DEGRADED: { label: 'Có lỗi gần đây', tone: 'danger' },
  VERIFIED_LEGACY: { label: 'Đã xác minh (cấu hình cũ)', tone: 'info' },
};

const APP_STATUS_META: Record<string, { label: string; tone: BadgeTone }> = {
  ACTIVE: { label: 'Đang hoạt động', tone: 'success' },
  SUSPENDED: { label: 'Tạm ngưng', tone: 'warning' },
  REMOVED: { label: 'Đã gỡ khỏi repository', tone: 'danger' },
  DELETED: { label: 'Đã xóa installation', tone: 'danger' },
  PENDING: { label: 'Chờ xác minh', tone: 'warning' },
};

export function connectionStatusMeta(connection: RepositoryConnection): { label: string; tone: BadgeTone } {
  if (connection.connectionMode === 'APP') {
    const key = connection.appAccess ?? connection.status;
    return APP_STATUS_META[key] ?? { label: 'Không khả dụng', tone: 'danger' };
  }
  return MANUAL_STATUS_META[connection.status] ?? { label: 'Không khả dụng', tone: 'danger' };
}

export function RepositoryHealth({ connection }: { connection: RepositoryConnection }) {
  const app = connection.connectionMode === 'APP';
  const modeLabel = app ? 'GitHub App' : 'Webhook thủ công';
  const statusLabel = app
    ? connectionStatusMeta(connection).label
    : (connection.verified ? 'Đã xác minh' : 'Chưa xác minh');
  const secretLabel = app
    ? 'Xác thực bằng GitHub App, không cần webhook repository riêng'
    : connection.managedSecret
      ? 'Secret do DevFlow quản lý'
      : 'Secret cấu hình triển khai';

  return (
    <div className="mt-3">
      <dl className="grid grid-cols-2 gap-3 border-y border-[var(--df-border)] py-3 text-xs lg:grid-cols-[1fr_1fr_2fr]">
        <div>
          <dt className="text-slate-500">Chế độ kết nối</dt>
          <dd className="font-semibold text-[var(--df-ink)]">{modeLabel}</dd>
        </div>
        <div>
          <dt className="text-slate-500">{app ? 'Trạng thái truy cập' : 'Xác minh webhook'}</dt>
          <dd className="font-semibold text-[var(--df-ink)]">{statusLabel}</dd>
        </div>
        <div>
          <dt className="text-slate-500">{app ? 'Sự kiện GitHub App' : 'Lần gửi gần nhất'}</dt>
          <dd className="font-semibold text-[var(--df-ink)]">
            {app && (
              <span className="block">
                {connection.verified && connection.lastDeliveryAt
                  ? 'Đã nhận sự kiện GitHub App đã xác minh'
                  : 'Chưa nhận sự kiện GitHub App đã xác minh'}
              </span>
            )}
            {connection.lastDeliveryAt && (!app || connection.verified)
              ? <time dateTime={connection.lastDeliveryAt}>{formatRelativeTime(connection.lastDeliveryAt)}</time>
              : !app && 'Chưa có'}
          </dd>
        </div>
        <div>
          <dt className="text-slate-500">Lỗi xử lý trong 24 giờ</dt>
          <dd className={clsx(
            'font-semibold',
            connection.recentFailureCount > 0
              ? 'text-rose-700 dark:text-rose-300'
              : 'text-[var(--df-ink)]',
          )}>
            {connection.recentFailureCount}
          </dd>
        </div>
        <div className="col-span-2 lg:col-span-2">
          <dt className="text-slate-500">{app ? 'URL webhook GitHub App' : 'Callback URL'}</dt>
          <dd className="select-all break-all font-mono text-xs text-[var(--df-ink-secondary)]">
            {connection.callbackUrl ?? 'Chưa cấu hình HTTPS công khai'}
          </dd>
        </div>
        <div className="col-span-2">
          <dt className="text-slate-500">Cách xác thực</dt>
          <dd className="text-[var(--df-ink-secondary)]">{secretLabel}</dd>
        </div>
      </dl>

      {connection.removalPending && (
        <section
          role="alert"
          aria-label="Cảnh báo quyền truy cập GitHub App còn lại"
          className="mt-3 rounded-lg border border-amber-300 bg-amber-50/90 p-3 text-sm text-amber-950 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-100"
        >
          <h4 className="font-bold">Quyền truy cập GitHub App có thể vẫn còn</h4>
          <p className="mt-1 leading-6">
            DevFlow đã tắt webhook App và các thao tác ghi mới. Token đã cấp có thể vẫn dùng được cho đến khi hết hạn hoặc bị thu hồi. Bạn có thể xác minh webhook thủ công trong khi chờ GitHub xác nhận đã gỡ quyền.
          </p>
          <p className="mt-2 font-semibold">Các bước gỡ quyền trên GitHub</p>
          <ol className="mt-1 list-decimal space-y-0.5 pl-5 leading-6">
            <li>Mở GitHub → Settings → Applications → Installed GitHub Apps (hoặc phần cài đặt của tổ chức).</li>
            <li>Chọn ứng dụng DevFlow → Configure.</li>
            <li>Gỡ quyền truy cập repository này bằng cách bỏ chọn repository. Chỉ chọn Uninstall nếu installation dành riêng cho repository này.</li>
            <li>Quay lại DevFlow và làm mới trạng thái kết nối để xem GitHub đã xác nhận gỡ quyền hay chưa.</li>
          </ol>
        </section>
      )}
    </div>
  );
}
