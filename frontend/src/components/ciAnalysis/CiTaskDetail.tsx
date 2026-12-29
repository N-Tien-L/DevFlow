import { useCallback, useEffect, useState } from 'react';
import { Link } from 'react-router-dom';
import { getTaskDetail } from '../../api/boardApi';
import { fetchTaskGitSummaries } from '../../api/gitciApi';
import { useAuth } from '../../auth/AuthProvider';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError, type BoardResponse, type TaskDetail } from '../../types/board';
import type { TaskGitSummary } from '../../types/gitci';
import { TaskAiFixSection } from '../board/TaskAiFixSection';
import { TaskGitActivitySection, type FailedCiState } from '../board/TaskGitActivitySection';
import { ChevronLeftIcon, GitPullRequestIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';

type Loaded = { state: 'loading' } | { state: 'ready'; task: TaskDetail } | { state: 'missing' } | { state: 'error' };

/** The CI evidence and the AI analysis of one task, made of the parts of the task dialog. */
export function CiTaskDetail({ board, taskId, backTo }: { board: BoardResponse; taskId: string; backTo: string }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const [loaded, setLoaded] = useState<Loaded>({ state: 'loading' });
  const [summary, setSummary] = useState<TaskGitSummary>();
  const [attempt, setAttempt] = useState(0);
  const [failedCi, setFailedCi] = useState<FailedCiState>({ status: 'loading' });

  useEffect(() => {
    const controller = new AbortController();
    setLoaded({ state: 'loading' });
    getTaskDetail(request, taskId, controller.signal).then(
      (task) => {
        if (!controller.signal.aborted) setLoaded(task.boardId === board.id ? { state: 'ready', task } : { state: 'missing' });
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        setLoaded({ state: reason instanceof ApiError && (reason.status === 403 || reason.status === 404) ? 'missing' : 'error' });
      },
    );
    // Only the heading uses it: the card below reads the runs itself and reports its own errors.
    fetchTaskGitSummaries(request, board.workspaceId, [taskId], controller.signal).then(
      (summaries) => { if (!controller.signal.aborted) setSummary(summaries.get(taskId)); },
      () => undefined,
    );
    return () => controller.abort();
  }, [attempt, board.id, board.workspaceId, request, taskId]);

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
    summary?.primaryPr?.sourceBranch,
    summary?.ci?.commitSha.slice(0, 7),
  ].filter(Boolean);
  const analysed = failedCi.status === 'unavailable' || (failedCi.status === 'ready' && failedCi.runKey !== null);

  return (
    <div className="space-y-4">
      {back}
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0">
          <p className="mb-2 flex items-center gap-2 text-sm font-bold text-[var(--df-brand)]"><GitPullRequestIcon className="size-4" />{task.taskKey}{summary?.primaryPr && ` / PR #${summary.primaryPr.prNumber}`}</p>
          <h1 className="text-2xl font-bold [overflow-wrap:anywhere]">{task.title}</h1>
          {facts.length > 0 && <p className="mt-1 text-sm text-[var(--df-ink-muted)]">{facts.join(' · ')}</p>}
        </div>
        <Link to={`/boards/${board.id}?task=${task.id}`} className="df-tool">{t('ciAnalysis.viewTask')}</Link>
      </div>
      <div className="grid items-start gap-4 lg:grid-cols-[1.15fr_1fr]">
        <TaskGitActivitySection workspaceId={board.workspaceId} taskId={task.id} onFailedCi={reportFailedCi} />
        <div className="grid min-w-0 gap-4">
          {analysed && (
            <TaskAiFixSection workspaceId={board.workspaceId} taskId={task.id} canEdit={!board.archived && !task.archived} failedCi={failedCi} />
          )}
          {/* Later: how a similar failure was solved before. It needs a backend and shows nothing until then. */}
        </div>
      </div>
    </div>
  );
}
