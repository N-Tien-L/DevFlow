import { useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { downloadBoardExport, triggerBlobDownload } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { ApiError, type BoardExportFormat } from '../../types/board';
import { AlertCircleIcon, ChevronDownIcon, DownloadIcon, FileTextIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

export interface BoardExportMenuProps {
  boardId: string;
  disabled?: boolean;
}

function exportErrorMessage(reason: unknown): string {
  const code = problemCode(reason);
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return `Bạn xuất dữ liệu quá nhanh. Vui lòng thử lại sau ${retryAfterSeconds(reason) ?? 10} giây.`;
  }
  if (code === 'INVALID_WINDOW_DAYS' || (reason instanceof ApiError && reason.status === 400)) {
    return 'Tham số xuất báo cáo không hợp lệ.';
  }
  if (reason instanceof ApiError && reason.status === 401) {
    return 'Phiên đăng nhập đã hết hạn. Vui lòng đăng nhập lại trước khi xuất dữ liệu.';
  }
  if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
    return 'Bảng không còn tồn tại hoặc bạn không có quyền xuất dữ liệu.';
  }
  if (reason instanceof ApiError && reason.status === 0) {
    return 'Không kết nối được máy chủ để xuất dữ liệu. Hãy kiểm tra kết nối mạng.';
  }
  return 'Không thể xuất báo cáo bảng lúc này. Vui lòng thử lại sau.';
}

export function BoardExportMenu({ boardId, disabled = false }: BoardExportMenuProps) {
  const { getValidAccessToken } = useAuth();
  const containerRef = useRef<HTMLDivElement>(null);
  const mountedRef = useRef(true);
  const busyRef = useRef(false);
  const controllerRef = useRef<AbortController | null>(null);

  const [open, setOpen] = useState(false);
  const [includeArchived, setIncludeArchived] = useState(false);
  const [busyFormat, setBusyFormat] = useState<BoardExportFormat | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      controllerRef.current?.abort();
      controllerRef.current = null;
      busyRef.current = false;
    };
  }, []);

  useEffect(() => {
    controllerRef.current?.abort();
    controllerRef.current = null;
    busyRef.current = false;
    setBusyFormat(null);
    setOpen(false);
    setError(null);
  }, [boardId]);

  useEffect(() => {
    if (!open) return undefined;
    const handlePointerDown = (event: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setOpen(false);
      }
    };
    document.addEventListener('mousedown', handlePointerDown);
    document.addEventListener('keydown', handleKeyDown);
    return () => {
      document.removeEventListener('mousedown', handlePointerDown);
      document.removeEventListener('keydown', handleKeyDown);
    };
  }, [open]);

  const handleExport = async (format: BoardExportFormat) => {
    if (disabled || busyRef.current) return;
    const controller = new AbortController();
    controllerRef.current = controller;
    busyRef.current = true;
    setBusyFormat(format);
    setError(null);
    try {
      const downloaded = await downloadBoardExport(getValidAccessToken, boardId, format, {
        includeArchived,
        signal: controller.signal,
      });
      if (controller.signal.aborted || !mountedRef.current) return;
      triggerBlobDownload(downloaded.blob, downloaded.filename);
      setOpen(false);
    } catch (reason) {
      if (!controller.signal.aborted && mountedRef.current) {
        setError(exportErrorMessage(reason));
      }
    } finally {
      if (controllerRef.current === controller) {
        controllerRef.current = null;
      }
      busyRef.current = false;
      if (mountedRef.current) {
        setBusyFormat(null);
      }
    }
  };

  const busy = busyFormat !== null;

  return (
    <div ref={containerRef} className="relative inline-flex flex-col items-end">
      <button
        type="button"
        disabled={disabled || busy}
        aria-haspopup="menu"
        aria-expanded={open}
        onClick={() => {
          setError(null);
          setOpen((current) => !current);
        }}
        className={clsx(
          'inline-flex min-h-9 items-center gap-1.5 rounded-xl border border-slate-200/90 bg-white px-3 py-1.5 text-xs font-semibold text-slate-700 shadow-2xs transition hover:border-slate-300 hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50',
          open && 'border-indigo-300 bg-indigo-50/70 text-indigo-700',
        )}
        title="Xuất bảng và báo cáo tiến độ ra CSV hoặc PDF"
      >
        {busy ? <LoadingSpinner className="size-3.5 text-indigo-600" /> : <DownloadIcon className="size-3.5" />}
        <span>{busy ? (busyFormat === 'csv' ? 'Đang xuất CSV…' : 'Đang xuất PDF…') : 'Xuất dữ liệu'}</span>
        <ChevronDownIcon className="size-3 text-slate-400" />
      </button>

      {open && (
        <div
          role="menu"
          aria-label="Tùy chọn xuất dữ liệu bảng"
          className="absolute right-0 top-full z-40 mt-1.5 w-64 rounded-2xl border border-slate-200/90 bg-white p-2 text-left shadow-xl shadow-slate-900/10"
        >
          <button
            type="button"
            role="menuitem"
            disabled={disabled || busy}
            onClick={() => void handleExport('csv')}
            className="flex w-full items-start gap-2.5 rounded-xl px-3 py-2 text-left transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            <FileTextIcon className="mt-0.5 size-4 shrink-0 text-emerald-600" />
            <span className="min-w-0">
              <span className="block text-xs font-semibold text-slate-900">Xuất CSV (.csv)</span>
              <span className="block text-[11px] text-slate-500">UTF-8 an toàn công thức, kèm trường tùy chỉnh</span>
            </span>
          </button>

          <button
            type="button"
            role="menuitem"
            disabled={disabled || busy}
            onClick={() => void handleExport('pdf')}
            className="mt-0.5 flex w-full items-start gap-2.5 rounded-xl px-3 py-2 text-left transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            <FileTextIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
            <span className="min-w-0">
              <span className="block text-xs font-semibold text-slate-900">Xuất PDF (.pdf)</span>
              <span className="block text-[11px] text-slate-500">Báo cáo tiến độ và danh sách công việc để in</span>
            </span>
          </button>

          <label className="mt-1.5 flex cursor-pointer items-center gap-2 border-t border-slate-100 px-3 pt-2 pb-1 text-[11px] font-medium text-slate-600">
            <input
              type="checkbox"
              checked={includeArchived}
              disabled={busy}
              onChange={(event) => setIncludeArchived(event.target.checked)}
              className="size-3.5 rounded border-slate-300 text-indigo-600"
            />
            <span>Bao gồm thẻ đã lưu trữ</span>
          </label>

          {error && (
            <div
              role="alert"
              className="mt-2 flex items-start justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-2.5 py-2 text-[11px] font-medium text-rose-800"
            >
              <span className="flex items-start gap-1.5">
                <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
                <span>{error}</span>
              </span>
              <button
                type="button"
                aria-label="Đóng thông báo lỗi xuất dữ liệu"
                onClick={() => setError(null)}
                className="text-rose-500 hover:text-rose-800"
              >
                <XIcon className="size-3" />
              </button>
            </div>
          )}
        </div>
      )}

      {!open && error && (
        <div
          role="alert"
          className="absolute right-0 top-full z-40 mt-1.5 flex w-64 items-start justify-between gap-2 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-[11px] font-medium text-rose-800 shadow-lg"
        >
          <span className="flex items-start gap-1.5">
            <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
            <span>{error}</span>
          </span>
          <button
            type="button"
            aria-label="Đóng thông báo lỗi xuất dữ liệu"
            onClick={() => setError(null)}
            className="text-rose-500 hover:text-rose-800"
          >
            <XIcon className="size-3" />
          </button>
        </div>
      )}
    </div>
  );
}
