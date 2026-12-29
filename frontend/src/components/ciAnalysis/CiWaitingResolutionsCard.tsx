import { useCallback, useEffect, useRef, useState } from 'react';
import { approveCiResolution, fetchWaitingCiResolutions, withdrawCiResolution } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import { CI_RESOLUTIONS_OFF, type CiResolution, type CiWaitingResolutions } from '../../types/gitci';
import { HistoryIcon } from '../common/Icons';
import { CiResolutionEntry, ResolutionNoticeLine, useMemberNames, useResolutionWrites, WithdrawButton } from './CiResolutionEntry';

/**
 * The texts of the workspace that wait for an owner or admin. Mount it for those two only: the server refuses others.
 * It appears once there is something to decide.
 */
export function CiWaitingResolutionsCard({ workspaceId, readOnly }: { workspaceId: string; readOnly: boolean }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [data, setData] = useState<CiWaitingResolutions | null>(null);
  const [state, setState] = useState<'loading' | 'ready' | 'failed' | 'hidden'>('loading');
  const controllerRef = useRef<AbortController | null>(null);

  const read = useCallback(() => {
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setState('loading');
    fetchWaitingCiResolutions(request, workspaceId, controller.signal).then(
      (answer) => {
        if (controller.signal.aborted) return;
        if (answer !== CI_RESOLUTIONS_OFF) setData(answer);
        setState(answer === CI_RESOLUTIONS_OFF ? 'hidden' : 'ready');
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        // Without the feature or without the role there is nothing to show.
        setState(reason instanceof ApiError && (reason.status === 404 || reason.status === 403) ? 'hidden' : 'failed');
      },
    );
  }, [request, workspaceId]);
  useEffect(() => {
    read();
    return () => controllerRef.current?.abort();
  }, [read]);

  const { busy, notice, run } = useResolutionWrites(read);
  const items = data?.items ?? [];
  const nameOf = useMemberNames(workspaceId, items);
  if (state === 'hidden' || (state !== 'failed' && items.length === 0 && !notice)) return null;

  const decide = (item: CiResolution, work: () => Promise<unknown>, done: 'ciAnalysis.solvedApprovedNow' | 'ciAnalysis.solvedRemoved') => void run(async () => {
    await work();
    setData((current) => current && { ...current, items: current.items.filter((other) => other.failureId !== item.failureId) });
  }, () => done);

  return (
    <section aria-labelledby="ci-waiting-title" className="space-y-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm sm:p-5">
      <div className="space-y-0.5">
        <h2 id="ci-waiting-title" className="flex items-center gap-2 text-base font-semibold"><HistoryIcon className="size-4 shrink-0" />{t('ciAnalysis.solvedWaiting')}</h2>
        <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.solvedWaitingHint')}</p>
      </div>
      {state === 'failed' && (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-xs text-[var(--destructive)]">
          {t('ciAnalysis.solvedLoadFailed')}
          <button type="button" className="df-tool" onClick={read}>{t('common.retry')}</button>
        </div>
      )}
      <ResolutionNoticeLine notice={notice} />
      {items.length > 0 && (
        <div className="grid items-start gap-3 lg:grid-cols-2">
          {items.map((item) => (
            <CiResolutionEntry key={`${item.failureId}:${item.version}`} item={item} nameOf={nameOf} showSource>
              {!readOnly && (
                <>
                  <button type="button" className="df-tool df-tool-primary" disabled={busy}
                    onClick={() => decide(item, () => approveCiResolution(request, workspaceId, item.failureId, item.version), 'ciAnalysis.solvedApprovedNow')}>
                    {t('ciAnalysis.solvedApprove')}
                  </button>
                  <WithdrawButton approved={false} disabled={busy}
                    onWithdraw={() => decide(item, () => withdrawCiResolution(request, workspaceId, item.failureId, item.version), 'ciAnalysis.solvedRemoved')} />
                </>
              )}
            </CiResolutionEntry>
          ))}
        </div>
      )}
      {data && items.length === 0 && state === 'ready' && <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.solvedWaitingDone')}</p>}
      {data?.hasMore && <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.solvedWaitingMore', { count: items.length })}</p>}
    </section>
  );
}
