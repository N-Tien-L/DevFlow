import { useEffect, useRef, useState } from 'react';
import { RotateCcwIcon, XIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

export interface UndoToastItem {
  id: string;
  label: string;
  durationMs?: number;
}

interface UndoToastProps {
  item: UndoToastItem | null;
  undoing: boolean;
  onUndo: (item: UndoToastItem) => void;
  onDismiss: (itemId: string) => void;
}

const DEFAULT_UNDO_WINDOW_MS = 6_000;

/**
 * Accessible countdown Undo toast (default 6 seconds).
 * Timers and expiration callbacks run purely inside effect callbacks (never inside setState updaters)
 * so behavior stays deterministic under React <StrictMode>.
 */
export function UndoToast({ item, undoing, onUndo, onDismiss }: UndoToastProps) {
  const { t } = useI18n();
  const itemId = item?.id ?? null;
  const durationMs = item?.durationMs ?? DEFAULT_UNDO_WINDOW_MS;
  const [remainingMs, setRemainingMs] = useState(durationMs);
  const expiredRef = useRef(false);
  const onDismissRef = useRef(onDismiss);
  onDismissRef.current = onDismiss;

  useEffect(() => {
    if (!itemId) return undefined;
    expiredRef.current = false;
    setRemainingMs(durationMs);
    if (undoing) return undefined;

    const deadline = Date.now() + durationMs;
    const expireTimer = window.setTimeout(() => {
      expiredRef.current = true;
      setRemainingMs(0);
      onDismissRef.current(itemId);
    }, durationMs);

    const tickInterval = window.setInterval(() => {
      const next = Math.max(0, deadline - Date.now());
      setRemainingMs(next);
    }, 200);

    return () => {
      window.clearTimeout(expireTimer);
      window.clearInterval(tickInterval);
    };
  }, [durationMs, itemId, undoing]);

  if (!item) return null;

  const remainingSeconds = Math.max(1, Math.ceil(remainingMs / 1000));
  const progressPercent = Math.max(0, Math.min(100, Math.round((remainingMs / durationMs) * 100)));

  return (
    <div
      role="status"
      aria-live="polite"
      data-testid="undo-toast"
      className="fixed bottom-5 left-1/2 z-50 w-[min(92vw,460px)] -translate-x-1/2 overflow-hidden rounded-2xl border border-slate-700/80 bg-slate-900 text-white shadow-xl shadow-slate-950/30"
    >
      <div className="flex items-center justify-between gap-3 px-4 py-3">
        <div className="min-w-0 flex-1">
          <p className="truncate text-xs font-semibold leading-5 text-white sm:text-sm">
            {item.label}
          </p>
          <p className="tabular-nums text-[11px] text-slate-300">
            {undoing ? t('undoToast.undoing') : t('undoToast.closesInSeconds', { remainingSeconds })}
          </p>
        </div>

        <div className="flex shrink-0 items-center gap-1.5">
          <button
            type="button"
            disabled={undoing}
            data-testid="undo-toast-action"
            onClick={() => {
              if (expiredRef.current || undoing) return;
              onUndo(item);
            }}
            className="inline-flex min-h-8 items-center gap-1.5 rounded-xl bg-indigo-500 px-3 py-1 text-xs font-semibold text-white transition hover:bg-indigo-400 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-300 disabled:cursor-not-allowed disabled:opacity-60"
          >
            {undoing ? <LoadingSpinner className="size-3.5 text-white" /> : <RotateCcwIcon className="size-3.5" />}
            <span>{undoing ? t('undoToast.undoing2') : t('undoToast.undo')}</span>
          </button>
          <button
            type="button"
            disabled={undoing}
            aria-label={t('undoToast.dismissUndoNotice')}
            onClick={() => onDismiss(item.id)}
            className="grid size-8 place-items-center rounded-lg text-slate-300 transition hover:bg-white/10 hover:text-white focus:outline-none focus-visible:ring-2 focus-visible:ring-white/40 disabled:opacity-40"
          >
            <XIcon className="size-4" />
          </button>
        </div>
      </div>
      <div className="h-1 w-full bg-slate-800" aria-hidden="true">
        <div
          className="h-full bg-indigo-400 transition-[width] duration-200 ease-linear motion-reduce:transition-none"
          style={{ width: `${undoing ? 100 : progressPercent}%` }}
        />
      </div>
    </div>
  );
}
