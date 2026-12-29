import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { fetchGitHubRepositories, fetchTaskGitActivity } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { mapWithConcurrency } from '../../board/boardSyncCoordinator';
import type { CiTask } from '../../hooks/useBoardCiTasks';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import type { TaskGitActivityResponse, TaskGitCiRunItem } from '../../types/gitci';
import { CiFailureClustersPanel } from '../board/CiFailureClustersPanel';
import { LayersIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

/** The most tasks whose failed runs are read for one repository; each costs one request. */
const FAILED_TASK_LIMIT = 10;
const ACTIVITY_CONCURRENCY = 3;

interface Repository {
  id: string;
  name: string;
}

type Connections = { state: 'loading' | 'error' | 'hidden' } | { state: 'ready'; repositories: Repository[] };

interface CiClustersCardProps {
  workspaceId: string;
  boardId: string;
  /** Only an owner or admin may list the connections; null while the role is unknown. */
  canManage: boolean | null;
  rows: readonly CiTask[];
  /** The rows are complete for the tasks read so far. */
  rowsReady: boolean;
  readOnly: boolean;
  repositoryId: string | null;
  onSelect(repositoryId: string): void;
}

export function CiClustersCard({ workspaceId, boardId, canManage, rows, rowsReady, readOnly, repositoryId, onSelect }: CiClustersCardProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [connections, setConnections] = useState<Connections>({ state: 'loading' });
  /** Repositories named by a run but not listed: the id stands in the activity of a task. Null when it could not be read. */
  const [found, setFound] = useState<Readonly<Record<string, string | null>>>({});
  const [failures, setFailures] = useState<{ key: string; runs: TaskGitCiRunItem[]; unread: number } | null>(null);
  const [attempt, setAttempt] = useState(0);
  const activities = useRef(new Map<string, TaskGitActivityResponse>());

  const rowsRef = useRef(rows);
  rowsRef.current = rows;

  const readActivity = useCallback(async (taskId: string, signal: AbortSignal) => {
    const known = activities.current.get(taskId);
    if (known) return known;
    const activity = await fetchTaskGitActivity(request, workspaceId, taskId, signal, 1);
    if (activity) activities.current.set(taskId, activity);
    return activity;
  }, [request, workspaceId]);

  useEffect(() => {
    if (canManage === null) return undefined;
    if (!canManage) {
      setConnections({ state: 'hidden' });
      return undefined;
    }
    const controller = new AbortController();
    setConnections({ state: 'loading' });
    fetchGitHubRepositories(request, workspaceId, controller.signal).then(
      (list) => {
        if (controller.signal.aborted) return;
        setConnections({
          state: 'ready',
          repositories: list.filter((item) => item.boardId === boardId).map((item) => ({ id: item.id, name: item.repository })),
        });
      },
      (reason: unknown) => {
        // A role that changed meanwhile: go on with what the tasks show, as for a member.
        if (!controller.signal.aborted) setConnections({ state: reason instanceof ApiError && reason.status === 403 ? 'hidden' : 'error' });
      },
    );
    return () => controller.abort();
  }, [attempt, boardId, canManage, request, workspaceId]);

  const listed = connections.state === 'ready' ? connections.repositories : [];
  const listedKey = connections.state === 'loading' ? null : listed.map((item) => item.name.toLowerCase()).join('\n');
  const rowNames = useMemo(() => [...new Set(rows.map((row) => row.ci.repositoryName))].sort(), [rows]);
  const missing = listedKey === null || !rowsReady ? [] : rowNames.filter((name) => !listedKey.split('\n').includes(name.toLowerCase()));
  const wanted = missing.filter((name) => found[name] === undefined).join('\n');

  useEffect(() => {
    if (!wanted) return undefined;
    const controller = new AbortController();
    void mapWithConcurrency(wanted.split('\n'), ACTIVITY_CONCURRENCY, async (name) => {
      const candidates = rowsRef.current.filter((row) => row.ci.repositoryName === name);
      const row = candidates.find((candidate) => candidate.ci.status === 'FAILED') ?? candidates[0];
      let id: string | null = null;
      try {
        const activity = row ? await readActivity(row.task.id, controller.signal) : null;
        id = activity?.ciRuns.find((run) => run.repositoryName === name && run.repositoryId)?.repositoryId ?? null;
      } catch {
        // The card names the repository as not readable and offers a retry.
      }
      if (!controller.signal.aborted) setFound((current) => ({ ...current, [name]: id }));
    });
    return () => controller.abort();
  }, [readActivity, wanted]);

  const repositories: Repository[] = [...listed, ...missing.flatMap((name) => (found[name] ? [{ id: found[name], name }] : []))];
  const unreadable = missing.filter((name) => found[name] === null);
  const resolving = connections.state === 'loading' || !rowsReady || wanted !== '';
  const selected = repositories.find((item) => item.id === repositoryId) ?? repositories[0];

  const failedTasks = selected && rowsReady && !readOnly
    ? rows.filter((row) => row.ci.status === 'FAILED' && row.ci.repositoryName.toLowerCase() === selected.name.toLowerCase())
    : [];
  const failedKey = failedTasks.slice(0, FAILED_TASK_LIMIT).map((row) => row.task.id).join('\n');
  const selectedId = selected?.id;

  useEffect(() => {
    if (!failedKey || !selectedId) return undefined;
    const controller = new AbortController();
    const runs: TaskGitCiRunItem[] = [];
    let unread = 0;
    void mapWithConcurrency(failedKey.split('\n'), ACTIVITY_CONCURRENCY, async (taskId) => {
      try {
        const activity = await readActivity(taskId, controller.signal);
        if (activity) runs.push(...activity.ciRuns.filter((run) => run.repositoryId === selectedId));
        else unread += 1;
      } catch {
        unread += 1;
      }
    }).then(() => {
      if (controller.signal.aborted) return;
      runs.sort((left, right) => (right.finishedAt ?? '').localeCompare(left.finishedAt ?? ''));
      setFailures({ key: selectedId + failedKey, runs, unread });
    });
    return () => controller.abort();
  }, [attempt, failedKey, readActivity, selectedId]);

  const shownFailures = failures && failures.key === `${selectedId}${failedKey}` ? failures : null;
  const retry = () => {
    setFound((current) => Object.fromEntries(Object.entries(current).filter(([, id]) => id !== null)));
    setAttempt((value) => value + 1);
  };
  const retryButton = <button type="button" className="df-tool" onClick={retry}>{t('common.retry')}</button>;

  return (
    <section aria-labelledby="ci-clusters-title" className="space-y-4 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm sm:p-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="min-w-0 space-y-0.5">
          <h2 id="ci-clusters-title" className="flex items-center gap-2 text-base font-semibold"><LayersIcon className="size-4 shrink-0" />{t('ciAnalysis.clusters')}</h2>
          <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.clustersHint')}</p>
        </div>
        {selected && (
          <select aria-label={t('ciAnalysis.selectRepository')} value={selected.id} onChange={(event) => onSelect(event.target.value)}
            className="df-field min-h-9 max-w-full text-xs font-medium pointer-coarse:min-h-11">
            {repositories.map((item) => <option key={item.id} value={item.id}>{item.name}</option>)}
          </select>
        )}
      </div>

      {connections.state === 'error' && (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-[var(--destructive)]">{t('ciAnalysis.repositoriesFailed')}{retryButton}</div>
      )}
      {unreadable.length > 0 && (
        <div role="alert" className="flex flex-wrap items-center gap-3 break-words text-[var(--destructive)]">
          {t('ciAnalysis.repositoriesPart', { names: unreadable.join(', ') })}{retryButton}
        </div>
      )}

      {selected && (
        <div className="space-y-3 text-xs">
          <CiFailureClustersPanel key={`${selected.id}:${attempt}`} id="ci-clusters-panel" embedded workspaceId={workspaceId}
            repositoryId={selected.id} repositoryName={selected.name} runs={shownFailures?.runs ?? []} runsTitle={t('ciAnalysis.failedRuns')} />
          {failedTasks.length > FAILED_TASK_LIMIT && (
            <p className="text-[var(--df-ink-muted)]">{t('ciAnalysis.failedRunsPart', { read: FAILED_TASK_LIMIT, total: failedTasks.length })}</p>
          )}
          {shownFailures !== null && shownFailures.unread > 0 && (
            <div role="alert" className="flex flex-wrap items-center gap-3 text-[var(--destructive)]">
              {t('ciAnalysis.failedRunsError', { count: shownFailures.unread })}{retryButton}
            </div>
          )}
        </div>
      )}
      {connections.state === 'hidden' && selected && <p className="text-xs text-[var(--df-ink-muted)]">{t('ciAnalysis.repositoriesFromTasks')}</p>}

      {!selected && resolving && (
        <p role="status" className="flex items-center gap-2 text-[var(--df-ink-muted)]"><LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('ciAnalysis.loadingRepositories')}</p>
      )}
      {!selected && !resolving && unreadable.length === 0 && connections.state !== 'error' && (
        <div className="flex flex-wrap items-center gap-3 text-[var(--df-ink-muted)]">
          <p className="min-w-0">{t(connections.state === 'ready' ? 'ciAnalysis.noRepository' : 'ciAnalysis.noRepositoryMember')}</p>
          {connections.state === 'ready' && !readOnly && (
            <Link to={`/workspaces/${workspaceId}/repositories`} className="df-tool">{t('ciAnalysis.connectRepository')}</Link>
          )}
        </div>
      )}
    </section>
  );
}
