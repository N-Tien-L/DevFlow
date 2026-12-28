import { useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import { downloadBoardExport, triggerBlobDownload } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { ApiError, type BoardExportFormat } from '../../types/board';
import { AlertCircleIcon, ChevronDownIcon, DownloadIcon, FileTextIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';
import { type Translate } from '../../utils/translate';

export interface BoardExportMenuProps {
  boardId: string;
  disabled?: boolean;
}

function exportErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return t('boardExport.youAreExportingTooFast', { value: retryAfterSeconds(reason) ?? 10 });
  }
  if (code === 'INVALID_WINDOW_DAYS' || (reason instanceof ApiError && reason.status === 400)) {
    return t('boardExport.theExportParametersAreNot');
  }
  if (reason instanceof ApiError && reason.status === 401) {
    return t('boardExport.yourSessionHasExpiredPlease');
  }
  if (reason instanceof ApiError && (reason.status === 403 || reason.status === 404)) {
    return t('boardExport.theBoardNoLongerExists');
  }
  if (reason instanceof ApiError && reason.status === 0) {
    return t('boardExport.couldNotReachTheServer');
  }
  return t('boardExport.theBoardReportCannotBe');
}

export function BoardExportMenu({ boardId, disabled = false }: BoardExportMenuProps) {
  const { t } = useI18n();
  const { getValidAccessToken } = useAuth();
  const containerRef = useRef<HTMLDivElement>(null);
  const panelId = useId();
  const triggerRef = useRef<HTMLButtonElement>(null);
  const panelRef = useRef<HTMLDivElement>(null);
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

  useLayoutEffect(() => {
    if (!open && !error) return;
    const align = () => {
      const panel = panelRef.current;
      const trigger = triggerRef.current;
      if (!panel || !trigger) return;
      const viewport = document.documentElement;
      const anchor = trigger.getBoundingClientRect();
      const rightSpace = viewport.clientWidth - anchor.left - 12;
      const spaceAbove = anchor.top - 18;
      const spaceBelow = viewport.clientHeight - anchor.bottom - 18;
      const openAbove = panel.scrollHeight > spaceBelow && spaceAbove > spaceBelow;

      panel.style.translate = `${Math.min(0, rightSpace - panel.offsetWidth)}px`;
      panel.style.top = openAbove ? 'auto' : '';
      panel.style.bottom = openAbove ? 'calc(100% + 0.375rem)' : '';
      panel.style.maxHeight = `${Math.max(0, openAbove ? spaceAbove : spaceBelow)}px`;
    };
    align();
    window.addEventListener('resize', align);
    return () => window.removeEventListener('resize', align);
  }, [open, error]);

  useEffect(() => {
    if (!open) return undefined;
    const handlePointerDown = (event: MouseEvent) => {
      if (containerRef.current && !containerRef.current.contains(event.target as Node)) {
        setOpen(false);
      }
    };
    const handleKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        triggerRef.current?.focus();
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
        setError(exportErrorMessage(reason, t));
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
    <div ref={containerRef} className="relative inline-flex flex-col items-stretch"
      onBlur={(event) => {
        if (event.relatedTarget && !event.currentTarget.contains(event.relatedTarget)) setOpen(false);
      }}>
      <button
        type="button"
        disabled={disabled || busy}
        ref={triggerRef}
        aria-controls={open ? panelId : undefined}
        aria-expanded={open}
        onClick={() => {
          setError(null);
          setOpen((current) => !current);
        }}
        className={clsx(
          'inline-flex min-h-10 items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-xs font-semibold text-slate-700 hover:bg-slate-100 focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:cursor-not-allowed disabled:opacity-50',
          open && 'bg-indigo-50 text-indigo-700',
        )}
        title={t('boardExport.exportTheBoardAndProgress')}
      >
        {busy ? <LoadingSpinner className="size-3.5 text-indigo-600" /> : <DownloadIcon className="size-4 shrink-0" />}
        <span>{busy ? (busyFormat === 'csv' ? t('boardExport.exportingCsv') : t('boardExport.exportingPdf')) : t('boardExport.export')}</span>
        <ChevronDownIcon className="hidden size-3 text-slate-500 sm:block" />
      </button>

      {open && (
        <div
          ref={panelRef}
          id={panelId}
          role="group"
          aria-label={t('boardExport.boardExportOptions')}
          className="absolute left-0 top-full z-40 mt-1.5 w-64 max-w-[calc(100vw-1.5rem)] overflow-y-auto rounded-2xl border border-slate-200/90 bg-white p-2 text-left shadow-xl shadow-slate-900/10"
        >
          <button
            type="button"
            disabled={disabled || busy}
            onClick={() => void handleExport('csv')}
            className="flex w-full items-start gap-2.5 rounded-xl px-3 py-2 text-left transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            <FileTextIcon className="mt-0.5 size-4 shrink-0 text-emerald-600" />
            <span className="min-w-0">
              <span className="block text-xs font-semibold text-slate-900">{t('boardExport.exportCsvCsv')}</span>
              <span className="block text-[11px] text-slate-500">{t('boardExport.formulaSafeUtf8Including')}</span>
            </span>
          </button>

          <button
            type="button"
            disabled={disabled || busy}
            onClick={() => void handleExport('pdf')}
            className="mt-0.5 flex w-full items-start gap-2.5 rounded-xl px-3 py-2 text-left transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-50"
          >
            <FileTextIcon className="mt-0.5 size-4 shrink-0 text-rose-600" />
            <span className="min-w-0">
              <span className="block text-xs font-semibold text-slate-900">{t('boardExport.exportPdfPdf')}</span>
              <span className="block text-[11px] text-slate-500">{t('boardExport.printableProgressReportAndTask')}</span>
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
            <span>{t('boardExport.includeArchivedCards')}</span>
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
                aria-label={t('boardExport.dismissExportError')}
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
          ref={panelRef}
          role="alert"
          className="absolute left-0 top-full z-40 mt-1.5 flex w-64 max-w-[calc(100vw-1.5rem)] items-start justify-between gap-2 overflow-y-auto rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-[11px] font-medium text-rose-800 shadow-lg"
        >
          <span className="flex items-start gap-1.5">
            <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
            <span>{error}</span>
          </span>
          <button
            type="button"
            aria-label={t('boardExport.dismissExportError')}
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
