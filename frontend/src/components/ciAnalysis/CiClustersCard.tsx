import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { fetchGitHubRepositories, fetchTaskGitActivity } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { mapWithConcurrency } from '../../board/boardSyncCoordinator';
import type { CiTask } from '../../hooks/useBoardCiTasks';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import type { TaskGitActivityResponse } from '../../types/gitci';
import { CiFailureClustersPanel } from '../board/CiFailureClustersPanel';
import { LayersIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

/** The most tasks whose failed runs are read for one repository; each costs one request. */
const FAILED_TASK_LIMIT = 10;
/** How many repositories without a known id are looked for at a time; each costs one request. */
const REPOSITORY_BATCH = 10;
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
  roleFailed: boolean;
  onRetryRole(): void;
  rows: readonly CiTask[];
  /** The rows are complete for the tasks read so far. */
  rowsReady: boolean;
  readOnly: boolean;
  repositoryId: string | null;
  onSelect(repositoryId: string): void;
  hrefOf(taskId: string): string;
}

/**
 * The histories of tasks, each read once. Reads of one mount share a signal, so a new choice neither cancels nor
 * repeats a request that is under way.
 */
function useTaskHistories(workspaceId: string) {
  const { request } = useAuth();
  const [histories, setHistories] = useState<ReadonlyMap<string, TaskGitActivityResponse | null>>(() => new Map());
  const store = useRef({ controller: new AbortController(), read: new Map<string, TaskGitActivityResponse | null>(), pending: new Map<string, Promise<void>>() });

  useEffect(() => {
    const current = store.current;
    current.controller = new AbortController();
    current.pending.clear();
    return () => current.controller.abort();
  }, []);

  /** Reads what is missing of these tasks and publishes all of it in one update. A null stands for a failed read. */
  const load = useCallback(async (taskIds: string[], wanted: () => boolean = () => true) => {
    const { controller: { signal }, read, pending } = store.current;
    await mapWithConcurrency(taskIds, ACTIVITY_CONCURRENCY, async (taskId) => {
      if (signal.aborted || !wanted() || read.has(taskId)) return;
      let started = pending.get(taskId);
      if (!started) {
        started = fetchTaskGitActivity(request, workspaceId, taskId, signal, 1).catch(() => null).then((activity) => {
          if (signal.aborted) return;
          pending.delete(taskId);
          read.set(taskId, activity);
        });
        pending.set(taskId, started);
      }
      await started;
    });
    if (!signal.aborted) setHistories(new Map(read));
    return !signal.aborted;
  }, [request, workspaceId]);

  const forgetFailures = useCallback(() => {
    const { read } = store.current;
    for (const [taskId, activity] of read) if (!activity) read.delete(taskId);
    setHistories(new Map(read));
  }, []);

  return { histories, load, forgetFailures };
}

export function CiClustersCard({
  workspaceId, boardId, canManage, roleFailed, onRetryRole, rows, rowsReady, readOnly, repositoryId, onSelect, hrefOf,
}: CiClustersCardProps) {
  const { t } = useI18n();
  const { request } = useAuth();
  const { histories, load, forgetFailures } = useTaskHistories(workspaceId);
  const [connections, setConnections] = useState<Connections>({ state: 'loading' });
  /** Names of repositories that were looked for in a history, found or not. */
  const [tried, setTried] = useState<ReadonlySet<string>>(() => new Set());
  const [budget, setBudget] = useState(REPOSITORY_BATCH);
  const [attempt, setAttempt] = useState(0);
  const searching = useRef<symbol | null>(null);
  useEffect(() => () => { searching.current = null; }, []);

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

  // A run names its repository, only a history gives the id. A history can also hold repositories of older runs.
  const repositories = useMemo(() => {
    const known = new Map<string, Repository>();
    if (connections.state === 'ready') for (const item of connections.repositories) known.set(item.id, item);
    for (const activity of histories.values()) {
      for (const run of activity?.ciRuns ?? []) {
        if (run.repositoryId && !known.has(run.repositoryId)) known.set(run.repositoryId, { id: run.repositoryId, name: run.repositoryName });
      }
    }
    return [...known.values()];
  }, [connections, histories]);
  const rowNames = useMemo(() => [...new Set(rows.map((row) => row.ci.repositoryName))], [rows]);
  const knownNames = new Set(repositories.map((item) => item.name.toLowerCase()));
  const searchable = connections.state !== 'loading' && rowsReady;
  const missing = searchable ? rowNames.filter((name) => !knownNames.has(name.toLowerCase())) : [];
  const unsearched = missing.filter((name) => !tried.has(name));
  const next = unsearched.slice(0, Math.max(0, budget - tried.size));
  const nextKey = next.join('\n');

  useEffect(() => {
    // One batch at a time, never restarted: rows that arrive meanwhile wait for the next one.
    if (!nextKey || searching.current) return;
    const search = Symbol('search');
    searching.current = search;
    const names = nextKey.split('\n');
    const taskIds = names.flatMap((name) => {
      const candidates = rows.filter((row) => row.ci.repositoryName === name);
      return (candidates.find((row) => row.ci.status === 'FAILED') ?? candidates[0])?.task.id ?? [];
    });
    void load(taskIds).then((finished) => {
      if (searching.current === search) searching.current = null;
      if (finished) setTried((current) => new Set([...current, ...names]));
    });
  }, [load, nextKey, rows, tried]);

  const unreadable = missing.filter((name) => tried.has(name));
  const resolving = !searchable || next.length > 0;
  const selected = repositories.find((item) => item.id === repositoryId) ?? repositories[0];
  const selectedId = selected?.id;

  const failedTasks = selected && rowsReady && !readOnly
    ? rows.filter((row) => row.ci.status === 'FAILED' && row.ci.repositoryName.toLowerCase() === selected.name.toLowerCase())
    : [];
  const failedKey = failedTasks.slice(0, FAILED_TASK_LIMIT).map((row) => row.task.id).join('\n');

  useEffect(() => {
    if (!failedKey) return undefined;
    let wanted = true;
    void load(failedKey.split('\n'), () => wanted);
    return () => { wanted = false; };
  }, [attempt, failedKey, load]);

  const runs = useMemo(() => [...histories.values()]
    .flatMap((activity) => activity?.ciRuns.filter((run) => run.repositoryId === selectedId) ?? [])
    .sort((left, right) => (right.finishedAt ?? '').localeCompare(left.finishedAt ?? '')), [histories, selectedId]);
  const unread = failedTasks.slice(0, FAILED_TASK_LIMIT).filter((row) => histories.get(row.task.id) === null).length;
  const read = [...histories.values()].filter(Boolean).length;
  const cut = rows.flatMap((row) => {
    const activity = histories.get(row.task.id);
    return activity && activity.ciRuns.length < activity.totalCiRuns
      ? [{ id: row.task.id, label: `${row.task.taskKey} (${activity.ciRuns.length}/${activity.totalCiRuns})` }] : [];
  });

  const retry = () => {
    forgetFailures();
    setTried((current) => new Set([...current].filter((name) => !unreadable.includes(name))));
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

      {roleFailed && (
        <div role="alert" className="flex flex-wrap items-center gap-3 text-[var(--destructive)]">
          <p className="min-w-0">{t('ciAnalysis.roleFailed')}</p>
          <button type="button" className="df-tool" onClick={onRetryRole}>{t('common.retry')}</button>
        </div>
      )}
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
            repositoryId={selected.id} repositoryName={selected.name} runs={readOnly ? [] : runs} runsTitle={t('ciAnalysis.failedRuns')} />
          {failedTasks.length > FAILED_TASK_LIMIT && (
            <p className="text-[var(--df-ink-muted)]">{t('ciAnalysis.failedRunsPart', { read: FAILED_TASK_LIMIT, total: failedTasks.length })}</p>
          )}
          {unread > 0 && (
            <div role="alert" className="flex flex-wrap items-center gap-3 text-[var(--destructive)]">
              {t('ciAnalysis.failedRunsError', { count: unread })}{retryButton}
            </div>
          )}
        </div>
      )}
      {unsearched.length > next.length && (
        <div className="flex flex-wrap items-center gap-3 text-xs text-[var(--df-ink-muted)]">
          <p className="min-w-0">{t('ciAnalysis.repositoriesSearched', { read: rowNames.length - unsearched.length, total: rowNames.length })}</p>
          <button type="button" className="df-tool" disabled={resolving} onClick={() => setBudget((value) => value + REPOSITORY_BATCH)}>{t('ciAnalysis.searchMore')}</button>
        </div>
      )}
      {selected && read > 0 && (
        <div className="space-y-1 text-xs text-[var(--df-ink-muted)]">
          <p>{t('ciAnalysis.scope', { count: read })}</p>
          {cut.length > 0 && (
            <p className="flex flex-wrap gap-x-2 gap-y-1">
              {t('ciAnalysis.historyCut')}
              {cut.map((item) => <Link key={item.id} to={hrefOf(item.id)} className="font-medium text-[var(--df-brand)] hover:underline">{item.label}</Link>)}
            </p>
          )}
        </div>
      )}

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
