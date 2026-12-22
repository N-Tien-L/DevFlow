import { useEffect, useId, useRef, useState, type KeyboardEvent as ReactKeyboardEvent } from 'react';

export type SessionRow = {
  sessionId: string;
  startedAt: string;
  lastIssuedAt: string;
  deviceLabel: string | null;
  current: boolean | null;
};

export type SessionListProps = {
  sessions: readonly SessionRow[];
  loading: boolean;
  error: string | null;
  hasMore: boolean;
  revoking: boolean;
  onMore: () => void;
  onRetry: () => void;
  onRevoke: (id: string) => void;
};

const TIMESTAMP_FORMATTER = new Intl.DateTimeFormat('vi-VN', {
  day: '2-digit',
  month: '2-digit',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
});

const FOCUSABLE_SELECTOR =
  'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

function formatTimestamp(value: string): string {
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) {
    return 'Không rõ thời gian';
  }
  return TIMESTAMP_FORMATTER.format(date);
}

function getDeviceLabel(deviceLabel: string | null): string {
  const normalized = deviceLabel?.trim();
  return normalized ? normalized : 'Không rõ thiết bị';
}

export function SessionList({
  sessions,
  loading,
  error,
  hasMore,
  revoking,
  onMore,
  onRetry,
  onRevoke,
}: SessionListProps) {
  const [selectedSessionId, setSelectedSessionId] = useState<string | null>(null);
  const triggerRef = useRef<HTMLButtonElement | null>(null);
  const dialogRef = useRef<HTMLDivElement | null>(null);
  const cancelButtonRef = useRef<HTMLButtonElement | null>(null);
  const headingId = useId();
  const dialogDescriptionId = useId();

  const selectedSession =
    selectedSessionId === null
      ? null
      : (sessions.find((session) => session.sessionId === selectedSessionId) ?? null);

  const openSessionId = selectedSession?.sessionId ?? null;

  useEffect(() => {
    if (openSessionId !== null) {
      cancelButtonRef.current?.focus();
    }
  }, [openSessionId]);

  // A removed session must not reopen its dialog if it reappears after a refresh.
  if (selectedSessionId !== null && selectedSession === null) {
    setSelectedSessionId(null);
  }

  const restoreTriggerFocus = () => {
    triggerRef.current?.focus();
  };

  const closeDialog = () => {
    setSelectedSessionId(null);
    restoreTriggerFocus();
  };

  const handleOpenDialog = (sessionId: string, trigger: HTMLButtonElement) => {
    triggerRef.current = trigger;
    setSelectedSessionId(sessionId);
  };

  const handleConfirmRevoke = () => {
    if (!selectedSession || revoking) {
      return;
    }

    onRevoke(selectedSession.sessionId);
    setSelectedSessionId(null);
    restoreTriggerFocus();
  };

  const handleDialogKeyDown = (event: ReactKeyboardEvent<HTMLDivElement>) => {
    if (event.key === 'Escape') {
      event.preventDefault();
      event.stopPropagation();
      closeDialog();
      return;
    }

    if (event.key !== 'Tab') {
      return;
    }

    const dialog = dialogRef.current;
    if (!dialog) {
      return;
    }

    const focusableElements = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR));

    if (focusableElements.length === 0) {
      event.preventDefault();
      return;
    }

    const currentIndex = focusableElements.findIndex((element) => element === document.activeElement);

    const nextIndex = event.shiftKey
      ? currentIndex <= 0
        ? focusableElements.length - 1
        : currentIndex - 1
      : currentIndex === -1 || currentIndex === focusableElements.length - 1
        ? 0
        : currentIndex + 1;

    event.preventDefault();
    focusableElements[nextIndex]?.focus();
  };

  return (
    <section
      aria-labelledby={headingId}
      className="rounded-xl border p-4 border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink)] shadow-sm dark:border-[var(--df-border)] dark:bg-[var(--df-surface)] dark:text-[var(--df-ink)] dark:shadow-black/30"
    >
      <div className="flex flex-col gap-3 sm:flex-row sm:items-start sm:justify-between">
        <div className="min-w-0">
          <h2 id={headingId} className="text-lg font-semibold tracking-tight text-[var(--df-ink)] sm:text-xl">
            Phiên đăng nhập đang hoạt động
          </h2>
          <p className="mt-1 text-sm text-slate-600 dark:text-slate-300">
            Quản lý các thiết bị đang truy cập vào tài khoản của bạn.
          </p>
        </div>

        {loading ? (
          <div
            role="status"
            aria-live="polite"
            className="inline-flex shrink-0 items-center gap-2 self-start rounded-full border border-[var(--df-border)] px-3 py-1 text-xs font-medium text-slate-600 dark:text-slate-300"
          >
            <span
              aria-hidden="true"
              className="h-3 w-3 animate-spin rounded-full border-2 border-current border-t-transparent"
            />
            <span>{sessions.length > 0 ? 'Đang tải thêm phiên…' : 'Đang tải danh sách phiên…'}</span>
          </div>
        ) : null}
      </div>

      {error !== null ? (
        <div
          role="alert"
          className="mt-4 flex flex-col gap-3 rounded-lg border border-red-200 bg-red-50 p-3 text-red-900 sm:flex-row sm:items-center sm:justify-between dark:border-red-900/60 dark:bg-red-950/40 dark:text-red-100"
        >
          <div className="min-w-0">
            <p className="text-sm font-semibold">Không thể cập nhật danh sách phiên</p>
            <p className="mt-0.5 break-words text-sm">{error}</p>
          </div>
          <button
            type="button"
            onClick={onRetry}
            disabled={loading || revoking}
            className="shrink-0 self-start rounded-lg bg-blue-600 px-3 py-2 text-sm font-medium text-white transition-colors hover:bg-blue-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] sm:self-auto dark:bg-blue-500 dark:hover:bg-blue-400 dark:focus-visible:ring-blue-400"
          >
            Thử lại
          </button>
        </div>
      ) : null}

      {!loading && sessions.length === 0 && error === null ? (
        <div className="mt-4 rounded-lg border border-dashed border-[var(--df-border)] p-6 text-center text-sm text-slate-600 dark:text-slate-300">
          Chưa có phiên đăng nhập nào.
        </div>
      ) : null}

      {sessions.length > 0 ? (
        <ul className="mt-4 grid list-none grid-cols-1 gap-3 p-0 sm:grid-cols-2 lg:grid-cols-3">
          {sessions.map((session) => {
            const deviceName = getDeviceLabel(session.deviceLabel);

            return (
              <li
                key={session.sessionId}
                className="min-w-0 rounded-xl border p-4 border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink)] shadow-sm dark:border-[var(--df-border)] dark:bg-[var(--df-surface)] dark:text-[var(--df-ink)] dark:shadow-black/20"
              >
                <div className="flex items-start justify-between gap-3">
                  <div className="min-w-0">
                    <h3 className="break-words text-base font-semibold text-[var(--df-ink)]">{deviceName}</h3>

                    <div className="mt-2">
                      {session.current === true ? (
                        <span className="inline-flex rounded-full bg-emerald-100 px-2.5 py-0.5 text-xs font-medium text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300">
                          Phiên hiện tại
                        </span>
                      ) : session.current === false ? (
                        <span className="inline-flex rounded-full bg-slate-100 px-2.5 py-0.5 text-xs font-medium text-slate-700 dark:bg-slate-800 dark:text-slate-300">
                          Phiên khác
                        </span>
                      ) : (
                        <span className="inline-flex rounded-full bg-amber-100 px-2.5 py-0.5 text-xs font-medium text-amber-800 dark:bg-amber-950/60 dark:text-amber-300">
                          Không rõ trạng thái hiện tại
                        </span>
                      )}
                    </div>
                  </div>

                  <button
                    type="button"
                    onClick={(event) => handleOpenDialog(session.sessionId, event.currentTarget)}
                    disabled={revoking}
                    aria-label={`Thu hồi phiên trên ${deviceName}`}
                    className="shrink-0 rounded-lg border border-[var(--df-border)] bg-transparent px-3 py-1.5 text-sm font-medium text-[var(--df-ink)] transition-colors hover:border-red-300 hover:bg-red-50 hover:text-red-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] disabled:cursor-not-allowed disabled:opacity-50 dark:hover:border-red-900 dark:hover:bg-red-950/40 dark:hover:text-red-300 dark:focus-visible:ring-blue-400"
                  >
                    Thu hồi
                  </button>
                </div>

                <dl className="mt-4 grid grid-cols-1 gap-3 text-sm sm:grid-cols-2">
                  <div className="min-w-0">
                    <dt className="text-xs font-medium text-slate-500 dark:text-slate-400">Bắt đầu</dt>
                    <dd className="mt-0.5 break-words font-medium text-[var(--df-ink)]">
                      <time dateTime={session.startedAt} lang="vi-VN">
                        {formatTimestamp(session.startedAt)}
                      </time>
                    </dd>
                  </div>

                  <div className="min-w-0">
                    <dt className="text-xs font-medium text-slate-500 dark:text-slate-400">
                      Lần cấp mã gần nhất
                    </dt>
                    <dd className="mt-0.5 break-words font-medium text-[var(--df-ink)]">
                      <time dateTime={session.lastIssuedAt} lang="vi-VN">
                        {formatTimestamp(session.lastIssuedAt)}
                      </time>
                    </dd>
                  </div>
                </dl>
              </li>
            );
          })}
        </ul>
      ) : null}

      {hasMore ? (
        <div className="mt-4 flex justify-center">
          <button
            type="button"
            onClick={() => {
              if (!loading) {
                onMore();
              }
            }}
            disabled={loading || revoking}
            className="rounded-lg border border-[var(--df-border)] bg-transparent px-4 py-2 text-sm font-medium text-[var(--df-ink)] transition-colors hover:bg-black/5 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] disabled:cursor-not-allowed disabled:opacity-50 dark:hover:bg-white/10 dark:focus-visible:ring-blue-400"
          >
            Xem thêm
          </button>
        </div>
      ) : null}

      {selectedSession !== null ? (
        <div className="fixed inset-0 z-50 flex items-center justify-center bg-slate-950/60 p-4 backdrop-blur-sm dark:bg-black/70">
          <div
            ref={dialogRef}
            role="dialog"
            aria-modal="true"
            aria-label="Xác nhận thu hồi phiên đăng nhập"
            aria-describedby={dialogDescriptionId}
            onKeyDown={handleDialogKeyDown}
            className="max-h-[calc(100vh-2rem)] w-full max-w-md overflow-y-auto rounded-xl border p-4 border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink)] shadow-2xl dark:border-[var(--df-border)] dark:bg-[var(--df-surface)] dark:text-[var(--df-ink)]"
          >
            <h3 className="text-lg font-semibold text-[var(--df-ink)]">Thu hồi phiên đăng nhập?</h3>

            <p id={dialogDescriptionId} className="mt-3 text-sm leading-6 text-slate-600 dark:text-slate-300">
              {selectedSession.current === true ? (
                <>
                  Đây là phiên hiện tại của bạn. Xác nhận thu hồi sẽ đăng xuất khỏi thiết bị này và bạn có thể
                  cần đăng nhập lại.
                </>
              ) : selectedSession.current === null ? (
                <>
                  Không rõ đây có phải phiên hiện tại hay không. Nếu đúng, thao tác này có thể đăng xuất thiết
                  bị của bạn.
                </>
              ) : (
                <>
                  Phiên trên thiết bị{' '}
                  <strong className="font-semibold text-[var(--df-ink)]">
                    {getDeviceLabel(selectedSession.deviceLabel)}
                  </strong>{' '}
                  sẽ không thể gia hạn. Thiết bị vẫn có thể truy cập cho đến khi mã truy cập hiện tại hết hạn.
                </>
              )}
            </p>

            <div className="mt-5 flex flex-col-reverse gap-2 sm:flex-row sm:justify-end">
              <button
                ref={cancelButtonRef}
                type="button"
                onClick={() => closeDialog()}
                className="rounded-lg border border-[var(--df-border)] bg-transparent px-4 py-2 text-sm font-medium text-[var(--df-ink)] transition-colors hover:bg-black/5 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-blue-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] dark:hover:bg-white/10 dark:focus-visible:ring-blue-400"
              >
                Hủy
              </button>

              <button
                type="button"
                onClick={() => handleConfirmRevoke()}
                disabled={revoking}
                className="rounded-lg bg-red-600 px-4 py-2 text-sm font-semibold text-white transition-colors hover:bg-red-700 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-red-500 focus-visible:ring-offset-2 focus-visible:ring-offset-[var(--df-surface)] disabled:cursor-not-allowed disabled:opacity-50 dark:bg-red-500 dark:hover:bg-red-400 dark:focus-visible:ring-red-400"
              >
                Xác nhận thu hồi
              </button>
            </div>
          </div>
        </div>
      ) : null}
    </section>
  );
}
