import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import { getTaskDetail } from '../../api/boardApi';
import { fetchTaskGitSummaries } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { isDenied } from '../../hooks/useLoaded';
import { useI18n } from '../../i18n/I18nProvider';
import type { BoardResponse, TaskDetail } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import { TaskGitActivitySection, type FailedCiState } from '../board/TaskGitActivitySection';
import { ChevronLeftIcon, GitPullRequestIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { LeaveDraftGuard } from '../sprint/LeaveDraftGuard';
import { CiResolutionCard } from './CiResolutionCard';
import { CiTaskAnalysis } from './CiTaskAnalysis';

type Loaded = { state: 'loading' } | { state: 'ready'; task: TaskDetail } | { state: 'missing' } | { state: 'error' };

/** The CI evidence and the AI analysis of one task, made of the parts of the task dialog. */
export function CiTaskDetail({ board, taskId, backTo, focusHeading, onMissing }: {
  board: BoardResponse;
  taskId: string;
  backTo: string;
  /** Opened from the list, where the focus was on the row. */
  focusHeading: boolean;
  /** The task was refused or not found: the board itself may be out of reach. */
  onMissing(): void;
}) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [loaded, setLoaded] = useState<Loaded>({ state: 'loading' });
  const [summary, setSummary] = useState<TaskGitSummary>();
  const [attempt, setAttempt] = useState(0);
  const [failedCi, setFailedCi] = useState<FailedCiState>({ status: 'loading' });

  const [fixDirty, setFixDirty] = useState(false);
  useEffect(() => {
    if (!fixDirty) return;
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [fixDirty]);

  const headingRef = useRef<HTMLHeadingElement>(null);
  const ready = loaded.state === 'ready';
  useEffect(() => {
    if (ready && focusHeading) headingRef.current?.focus();
  }, [ready, focusHeading]);

  useEffect(() => {
    const controller = new AbortController();
    setLoaded({ state: 'loading' });
    getTaskDetail(request, taskId, controller.signal).then(
      (task) => {
        if (!controller.signal.aborted) setLoaded(task.boardId === board.id ? { state: 'ready', task } : { state: 'missing' });
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        const missing = isDenied(reason);
        setLoaded({ state: missing ? 'missing' : 'error' });
        if (missing) onMissing();
      },
    );
    // Only the heading uses it: the card below reads the runs itself and reports its own errors.
    fetchTaskGitSummaries(request, board.workspaceId, [taskId], controller.signal).then(
      (summaries) => { if (!controller.signal.aborted) setSummary(summaries.get(taskId)); },
      () => undefined,
    );
    return () => controller.abort();
  }, [attempt, board.id, board.workspaceId, onMissing, request, taskId]);

  // A failed reload of the runs must not take away the analysis of a failure that is known.
  const reportFailedCi = useCallback((state: FailedCiState) => setFailedCi((current) => (
    state.status === 'unavailable' && current.status === 'ready' ? current : state)), []);

  const back = (
    <Link to={backTo} className="inline-flex items-center gap-2 rounded-sm text-sm text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]">
      <ChevronLeftIcon className="size-4" />{t('ciAnalysis.back')}
    </Link>
  );

  if (loaded.state !== 'ready') {
    return (
      <div className="space-y-4">
        {back}
        <div className="flex flex-col items-center gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-8 text-sm">
          {loaded.state === 'loading'
            ? <p role="status" className="flex items-center gap-2 text-[var(--df-ink-muted)]"><LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('ciAnalysis.loadingTask')}</p>
            : <p role="alert">{t(loaded.state === 'missing' ? 'ciAnalysis.taskMissing' : 'ciAnalysis.taskFailed')}</p>}
          {loaded.state === 'error' && <button type="button" className="df-tool" onClick={() => setAttempt((value) => value + 1)}>{t('common.retry')}</button>}
        </div>
      </div>
    );
  }

  const { task } = loaded;
  const facts = [
    board.columns.find((column) => column.id === task.columnId)?.name,
    task.dueDate ? t('ciAnalysis.due', { date: new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium' }).format(new Date(task.dueDate)) }) : undefined,
  ].filter(Boolean);
  const pr = summary?.primaryPr;
  const ci = summary?.ci;
  // Two lines of their own: nothing says that the run belongs to the pull request.
  const sources = [
    ci && t('ciAnalysis.runSource', { run: ci.runId, repository: ci.repositoryName, sha: ci.commitSha.slice(0, 7) }),
    pr && t('ciAnalysis.taskPullRequest', { repository: pr.repositoryName, branch: pr.sourceBranch }),
  ].filter(Boolean);
  const readOnly = board.archived || Boolean(task.archived);

  return (
    <div className="space-y-4">
      <LeaveDraftGuard draft={fixDirty} param="task" />
      {back}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0">
          <p className="mb-2 flex items-center gap-2 text-sm font-bold text-[var(--df-brand)]"><GitPullRequestIcon className="size-4" />{task.taskKey}{pr && ` / PR #${pr.prNumber}`}</p>
          <h1 ref={headingRef} tabIndex={-1} className="text-2xl font-bold outline-none [overflow-wrap:anywhere]">{task.title}</h1>
          {facts.length > 0 && <p className="mt-1 text-sm text-[var(--df-ink-muted)]">{facts.join(' · ')}</p>}
          {sources.map((source) => <p key={source} className="mt-1 text-sm text-[var(--df-ink-muted)] [overflow-wrap:anywhere]">{source}</p>)}
        </div>
        <Link to={`/boards/${board.id}?task=${task.id}`} className="df-tool">{t('ciAnalysis.viewTask')}</Link>
      </div>
      <div className="grid items-start gap-4 lg:grid-cols-[1.15fr_1fr]">
        <TaskGitActivitySection workspaceId={board.workspaceId} taskId={task.id} onFailedCi={reportFailedCi} readOnly={readOnly} />
        <div className="grid min-w-0 gap-4">
          <CiTaskAnalysis workspaceId={board.workspaceId} taskId={task.id} canEdit={!readOnly} failedCi={failedCi} />
          <CiResolutionCard workspaceId={board.workspaceId} taskId={task.id} canEdit={!readOnly} failedCi={failedCi} onDirtyChange={setFixDirty} />
        </div>
      </div>
    </div>
  );
}
