import { useEffect, useRef, useState } from 'react';
import { listArchivedCards, setTaskArchived, type ApiRequest } from '../../api/boardApi';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useCountdown } from '../../hooks/useCountdown';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import { ApiError, type ArchivedCard, type ArchivedCardPage, type TaskDetail } from '../../types/board';
import { useStableT } from '../../utils/useStableT';

interface ArchivedCardsDrawerProps {
  boardId: string;
  refreshVersion: number;
  canRestore: boolean;
  request: ApiRequest;
  onChanged(task: TaskDetail): void;
  onClose(): void;
  onOpenCard(taskId: string): void;
}

const buttonStyle = 'rounded-lg border border-slate-300 px-3 py-2 text-sm font-semibold hover:bg-slate-100 disabled:opacity-50';

export function ArchivedCardsDrawer({
  boardId, refreshVersion, canRestore, request, onChanged, onClose, onOpenCard,
}: ArchivedCardsDrawerProps) {
  const t = useStableT();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const mutationRef = useRef<AbortController | null>(null);
  const [page, setPage] = useState(0);
  const [result, setResult] = useState<ArchivedCardPage | null>(null);
  const [retry, setRetry] = useState(0);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [restoreError, setRestoreError] = useState<string | null>(null);
  const [restoring, setRestoring] = useState<string | null>(null);
  const { active: waiting, remaining, start: startWait } = useCountdown();

  useEffect(() => {
    dialogRef.current?.showModal();
    return () => mutationRef.current?.abort();
  }, []);

  useEffect(() => {
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    void listArchivedCards(request, boardId, page, controller.signal).then((next) => {
      if (controller.signal.aborted) return;
      if (!Array.isArray(next?.items)) throw new Error(t('archivedCards.couldNotLoadTheArchive'));
      if (page > 0 && next.items.length === 0) {
        setPage(Math.max(0, Math.min(page - 1, next.totalPages - 1)));
        return;
      }
      setResult(next);
    }).catch((reason: unknown) => {
      if (controller.signal.aborted) return;
      setLoadError(reason instanceof ApiError && reason.status !== 0
        ? boardCrudErrorMessage(reason, t('archivedCards.couldNotLoadTheArchive2'), t)
        : t('archivedCards.couldNotLoadTheArchive2'));
      if (reason instanceof ApiError && reason.status === 429) startWait(retryAfterSeconds(reason) ?? 5);
    }).finally(() => {
      if (!controller.signal.aborted) setLoading(false);
    });
    return () => controller.abort();
  }, [boardId, page, refreshVersion, request, retry, startWait, t]);

  const restore = async (card: ArchivedCard) => {
    if (mutationRef.current || loading || !canRestore || !result?.restoreAllowed || waiting) return;
    const controller = new AbortController();
    mutationRef.current = controller;
    setRestoring(card.id);
    setRestoreError(null);
    try {
      const task = await setTaskArchived(request, card, false, controller.signal);
      if (!controller.signal.aborted) {
        onChanged(task);
      }
    } catch (reason) {
      if (controller.signal.aborted) return;
      setRestoreError(boardCrudErrorMessage(reason, t('archivedCards.couldNotRestoreTheCard'), t));
      if (reason instanceof ApiError) {
        if (reason.status === 429) startWait(retryAfterSeconds(reason) ?? 5);
        if ([404, 409, 412].includes(reason.status) || reason.uncertain) setRetry((value) => value + 1);
      }
    } finally {
      if (!controller.signal.aborted) {
        mutationRef.current = null;
        setRestoring(null);
      }
    }
  };

  return (
    <dialog ref={dialogRef} aria-labelledby="archived-cards-title"
      onCancel={(event) => { event.preventDefault(); onClose(); }}
      className="devflow-dialog fixed inset-y-0 right-0 left-auto m-0 h-dvh max-h-none w-full max-w-md border-0 bg-white p-0 text-slate-900 shadow-xl">
      <section className="flex h-full flex-col p-4 sm:p-6">
        <header className="flex items-center justify-between gap-3 border-b border-slate-200 pb-4">
          <h2 id="archived-cards-title" className="text-lg font-bold">{t('board.archivedCards')}</h2>
          <button type="button" onClick={onClose} className={buttonStyle}>{t('common.close')}</button>
        </header>
        <div className="min-h-0 flex-1 overflow-y-auto py-4" aria-busy={loading}>
          {loading && <p role="status">{t('archivedCards.loadingArchive')}</p>}
          {loadError && (
            <div role="alert" className="space-y-2 text-rose-700">
              <p>{loadError}</p>
              <button type="button" disabled={waiting} className={buttonStyle}
                onClick={() => setRetry((value) => value + 1)}>
                {waiting ? t('aiBoardDraft.tryAgainInSeconds', { remaining }) : t('common.retry')}
              </button>
            </div>
          )}
          {restoreError && <p role="alert" className="mb-3 text-rose-700">{restoreError}</p>}
          {!loading && !loadError && result?.items.length === 0 && <p className="py-8 text-center text-sm text-slate-600">{t('archivedCards.noArchivedCardsYet')}</p>}
          {!loadError && result && result.page === page && (
            <ul className="divide-y divide-slate-200">
              {result.items.map((card) => (
                <li key={card.id} className="flex items-center gap-3 py-3">
                  <div className="min-w-0 flex-1">
                    <button type="button" onClick={() => onOpenCard(card.id)}
                      className="block w-full wrap-anywhere text-left text-sm font-semibold text-slate-900 hover:text-indigo-700 hover:underline">
                      {card.title}
                    </button>
                    <p className="mt-1 text-xs text-slate-600">
                      {card.taskKey && <span className="mr-2 font-mono-code">{card.taskKey}</span>}
                      <time dateTime={card.archivedAt}>{new Date(card.archivedAt).toLocaleDateString(t('board.numberLocale'))}</time>
                    </p>
                  </div>
                  {result.restoreAllowed && canRestore && (
                    <button type="button" className={buttonStyle}
                      disabled={restoring !== null || loading || waiting} onClick={() => void restore(card)}>
                      {restoring === card.id ? t('archivedCards.restoring') : t('archivedCards.restore')}
                    </button>
                  )}
                </li>
              ))}
            </ul>
          )}
        </div>
        {result && result.totalPages > 1 && (
          <footer className="flex items-center justify-between gap-2 border-t border-slate-200 pt-4">
            <button type="button" className={buttonStyle} disabled={page === 0 || loading || restoring !== null}
              onClick={() => setPage(page - 1)}>{t('audit.prev')}</button>
            <span>{t('board.pageOf', { page: page + 1, total: result.totalPages })}</span>
            <button type="button" className={buttonStyle} disabled={page + 1 >= result.totalPages || loading || restoring !== null}
              onClick={() => setPage(page + 1)}>{t('board.nextPage')}</button>
          </footer>
        )}
      </section>
    </dialog>
  );
}
