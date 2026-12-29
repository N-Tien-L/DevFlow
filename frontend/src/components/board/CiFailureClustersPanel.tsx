import { useCallback, useEffect, useRef, useState } from 'react';
import clsx from 'clsx';
import {
  CI_FAILURE_CLUSTER_MAX_PAGE,
  fetchCiFailureClusters,
  submitCiFailureCluster,
} from '../../api/gitciApi';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import type {
  CiFailureClusterPage,
  CiFailureClusterSubmission,
  CiFailureMatchMethod,
  TaskGitCiRunItem,
} from '../../types/gitci';
import { useI18n } from '../../i18n/I18nProvider';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';

const dateFormat = (locale: string) => new Intl.DateTimeFormat(locale, { dateStyle: 'medium', timeStyle: 'short' });
const similarityFormat = (locale: string) => new Intl.NumberFormat(locale, { style: 'percent', maximumFractionDigits: 1 });
const actionStyle = 'min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 font-semibold text-[var(--df-brand)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-45';

interface CiFailureClustersPanelProps {
  id: string;
  workspaceId: string;
  repositoryId: string;
  repositoryName: string;
  runs: TaskGitCiRunItem[];
  /** Heading of the failed runs; the default names the task that they belong to. */
  runsTitle?: string;
  /** Inside a card that already names the repository: no frame or heading, a reload button only after an error, and the failed runs after the groups. */
  embedded?: boolean;
}

type ClusterList =
  | { page: number; state: 'loading' }
  | { page: number; state: 'ready'; data: CiFailureClusterPage }
  | { page: number; state: 'error'; message: string; throttled: boolean };

interface SubmissionState {
  result?: CiFailureClusterSubmission;
  error?: { message: string; throttled: boolean };
}

function matchLabel({ method, similarity }: { method: CiFailureMatchMethod; similarity: number | null }, t: Translate) {
  if (similarity !== null) return t('ciFailureClusters.similarity') + similarityFormat(t('board.numberLocale')).format(similarity);
  return method === 'STACK_HASH' ? t('ciFailureClusters.hashMatch') : t('ciFailureClusters.firstFailure');
}

function FailureTime({ value }: { value: string }) {
  const { t } = useI18n();
  return <time dateTime={value}>{dateFormat(t('board.numberLocale')).format(new Date(value))}</time>;
}

function errorMessage(reason: unknown, submission = false, t: Translate): string {
  if (reason instanceof ApiError) {
    switch (reason.status) {
      case 401: return t('boardBulkErrors.yourSessionHasExpiredPlease');
      case 404: return submission ? t('ciFailureClusters.theCiFailureWasNot') : t('ciFailureClusters.thisRepositoryIsNoLonger');
      case 409:
        if (submission) return t('ciFailureClusters.thisCiFailureIsNot');
        break;
      case 503:
        if (submission) return t('ciFailureClusters.theClusteringServiceIsBusy');
        break;
    }
  }
  return submission ? t('ciFailureClusters.couldNotSendTheClustering') : t('ciFailureClusters.couldNotLoadCiFailure');
}

function retryMessage(message: string, remaining: number, t: Translate): string {
  return message + (remaining > 0 ? t('ciFailureClusters.tryAgainIn') + remaining + t('ciFailureClusters.seconds') : t('ciFailureClusters.youCanTryAgain'));
}

export function CiFailureClustersPanel({ id, workspaceId, repositoryId, repositoryName, runs, runsTitle, embedded = false }: CiFailureClustersPanelProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [list, setList] = useState<ClusterList>({ page: 0, state: 'loading' });
  const [hasPages, setHasPages] = useState(false);
  const [submissions, setSubmissions] = useState<Record<string, SubmissionState>>({});
  const [sendingFailureId, setSendingFailureId] = useState<string | null>(null);
  const readController = useRef<AbortController | null>(null);
  const writeController = useRef<AbortController | null>(null);
  const listWait = useCountdown();
  const submitWait = useCountdown();
  const startListWait = listWait.start;

  const load = useCallback(async (page: number) => {
    readController.current?.abort();
    const controller = new AbortController();
    readController.current = controller;
    setList({ page, state: 'loading' });
    try {
      const data = await fetchCiFailureClusters(request, { workspaceId, repositoryId }, page, controller.signal);
      if (!controller.signal.aborted) {
        setList({ page, state: 'ready', data });
        if (data.hasNext || page > 0) setHasPages(true);
      }
    } catch (reason) {
      if (controller.signal.aborted) return;
      const throttled = reason instanceof ApiError && reason.status === 429;
      if (throttled) startListWait(retryAfterSeconds(reason) ?? 5);
      const message = throttled ? t('ciFailureClusters.theClusterLoadingLimitHas') : errorMessage(reason, undefined, t);
      setList({ page, state: 'error', message, throttled });
    }
  }, [request, workspaceId, repositoryId, startListWait, t]);

  useEffect(() => {
    void load(0);
    return () => readController.current?.abort();
  }, [load]);

  useEffect(() => () => writeController.current?.abort(), []);

  async function submit(failureId: string) {
    if (writeController.current || submitWait.active) return;
    const controller = new AbortController();
    writeController.current = controller;
    setSendingFailureId(failureId);
    try {
      const result = await submitCiFailureCluster(request, { workspaceId, repositoryId, failureId }, controller.signal);
      if (!controller.signal.aborted) setSubmissions((current) => ({ ...current, [failureId]: { result } }));
    } catch (reason) {
      if (controller.signal.aborted) return;
      const throttled = reason instanceof ApiError && reason.status === 429;
      if (throttled) submitWait.start(retryAfterSeconds(reason) ?? 5);
      const ineligible = reason instanceof ApiError && reason.status === 409;
      const message = throttled ? t('ciFailureClusters.theRequestLimitHasBeen') : errorMessage(reason, true, t);
      setSubmissions((current) => ({
        ...current,
        [failureId]: {
          result: ineligible ? undefined : current[failureId]?.result,
          error: { message, throttled },
        },
      }));
    } finally {
      writeController.current = null;
      if (!controller.signal.aborted) setSendingFailureId(null);
    }
  }

  const eligible = new Map<string, TaskGitCiRunItem>();
  for (const run of runs) {
    if (run.repositoryId === repositoryId && run.failureId && run.status === 'FAILED') eligible.set(run.failureId, run);
  }
  const { page } = list;
  const loading = list.state === 'loading';
  const hasNext = list.state === 'ready' && list.data.hasNext && page < CI_FAILURE_CLUSTER_MAX_PAGE;
  const Heading = embedded ? 'h3' : 'h5';
  const failedRuns = eligible.size > 0 && (
    <div className={clsx('space-y-1.5 border-[var(--df-border)]', embedded ? 'border-t pt-3' : 'border-b pb-2')}>
      <Heading className="font-semibold text-[var(--df-ink-secondary)]">{runsTitle ?? t('ciFailureClusters.ciFailuresLinkedToThis')}</Heading>
      <ul className="space-y-1.5">
        {Array.from(eligible, ([failureId, run]) => {
          const { result, error } = submissions[failureId] ?? {};
          const runLabel = 'Run #' + run.runId + t('ciFailureClusters.attempt') + run.runAttempt + ')';
          const action = result?.status === 'PENDING' ? t('ciFailureClusters.checkStatus') : t('ciFailureClusters.submitForClustering');
          return (
            <li key={failureId} className="space-y-1 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 py-1.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <span className="break-all font-medium text-[var(--df-ink-secondary)]">{runLabel}</span>
                {result?.status !== 'ASSIGNED' && (
                  <button
                    type="button"
                    className={actionStyle}
                    disabled={sendingFailureId !== null || submitWait.active}
                    aria-label={action + ' · ' + runLabel}
                    onClick={() => void submit(failureId)}
                  >
                    {sendingFailureId === failureId ? t('ciFailureClusters.sending') : action}
                  </button>
                )}
              </div>
              {result && <p role="status" className="text-[var(--df-brand)]">
                {result.status === 'PENDING' ? t('ciFailureClusters.waitingToBeClustered') : t('ciFailureClusters.clustered') + matchLabel(result, t)}
              </p>}
              {error && <p role="alert" className="text-[var(--destructive)]">
                {error.throttled ? retryMessage(error.message, submitWait.remaining, t) : error.message}
              </p>}
            </li>
          );
        })}
      </ul>
    </div>
  );

  return (
    <section id={id} aria-label={t('ciFailureClusters.ciFailureClustersOf') + repositoryName} className={clsx('min-w-0 space-y-3', !embedded && 'rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3')}>
      {(!embedded || list.state === 'error') && <div className="flex flex-wrap items-center justify-between gap-2">
        {!embedded && <h4 className="min-w-0 break-all font-semibold text-[var(--df-ink)]">{t('ciFailureClusters.ciFailureClusters', { repositoryName })}</h4>}
        <button type="button" className={actionStyle} onClick={() => void load(page)} disabled={loading || listWait.active}>
          {t('ciFailureClusters.reloadClusters')}
        </button>
      </div>}

      {!embedded && failedRuns}

      {loading && <p role="status" className="text-[var(--df-ink-muted)]">{t('ciFailureClusters.loadingCiFailureClusters')}</p>}
      {list.state === 'error' && (
        <p role="alert" className="text-[var(--destructive)]">
          {list.throttled ? retryMessage(list.message, listWait.remaining, t) : list.message}
        </p>
      )}
      {list.state === 'ready' && (list.data.items.length === 0
        ? <p className="text-[var(--df-ink-muted)]">{page === 0 ? t('ciFailureClusters.thisRepositoryHasNoCi') : t('ciFailureClusters.thereAreNoMoreCi')}</p>
        : <ul className="space-y-2">
            {list.data.items.map((item) => (
              <li key={item.clusterId} className="space-y-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-2.5">
                <div className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1">
                  <Heading className="min-w-0 break-all font-semibold text-[var(--df-ink)]">{item.label}</Heading>
                  <span className="font-semibold text-[var(--df-brand)]">{t('ciFailureClusters.failures', { count: item.count.toLocaleString(t('board.numberLocale')) })}</span>
                </div>
                <p className="text-[var(--df-ink-secondary)]">{t('ciFailureClusters.latest')}{' '}<FailureTime value={item.latestAt} /> · {matchLabel(item, t)}</p>
                {item.attempts.length > 0 && (
                  <div className="border-t border-[var(--df-border)] pt-1.5">
                    <p className="font-medium text-[var(--df-ink-secondary)]">{t('ciFailureClusters.relatedRuns')}</p>
                    <ul className="mt-1 space-y-1">
                      {item.attempts.map((attempt) => (
                        <li key={attempt.failureId} className="flex flex-wrap gap-x-2 text-[var(--df-ink-muted)]">
                          <span className="break-all font-medium text-[var(--df-ink-secondary)]">{t('ciFailureClusters.runAttempt', { runId: attempt.runId, runAttempt: attempt.runAttempt })}</span>
                          <span><FailureTime value={attempt.occurredAt} /> · {matchLabel(attempt, t)}</span>
                        </li>
                      ))}
                    </ul>
                  </div>
                )}
              </li>
            ))}
          </ul>
      )}

      {hasPages && (
        <nav aria-label={t('ciFailureClusters.ciFailureClusterPages')} className="flex flex-wrap items-center justify-between gap-2">
          <button type="button" className={actionStyle} disabled={page === 0 || loading || listWait.active} onClick={() => void load(page - 1)}>
            {t('audit.prev')}
          </button>
          <span className="text-slate-600" role="status">{t('board.page', { page: page + 1 })}</span>
          <button type="button" className={actionStyle} disabled={!hasNext || listWait.active} onClick={() => void load(page + 1)}>
            {t('board.nextPage')}
          </button>
        </nav>
      )}

      {embedded && failedRuns}
    </section>
  );
}
