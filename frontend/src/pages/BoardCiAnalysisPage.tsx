import { useContext, useEffect, useState, type ReactNode } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { getBoard } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { CiClustersCard } from '../components/ciAnalysis/CiClustersCard';
import { CiTaskDetail } from '../components/ciAnalysis/CiTaskDetail';
import { CiTaskList } from '../components/ciAnalysis/CiTaskList';
import { AlertCircleIcon, LockIcon, RefreshIcon, WifiOffIcon } from '../components/common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import { useBoardShell } from '../components/layout/useBoardShell';
import { WorkspaceListContext } from '../components/layout/workspaceList';
import { useBoardCiTasks } from '../hooks/useBoardCiTasks';
import { useOnline } from '../hooks/useOnline';
import { useI18n } from '../i18n/I18nProvider';
import { ApiError, type BoardResponse, type ColumnResponse } from '../types/board';

const NO_COLUMNS: ColumnResponse[] = [];

export default function BoardCiAnalysisPage() {
  const { boardId = '' } = useParams();
  return <BoardCiAnalysis key={boardId} boardId={boardId} />;
}

function Notice({ icon, children }: { icon: ReactNode; children: ReactNode }) {
  return (
    <p role="status" className="flex items-start gap-2.5 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-4 py-3 text-sm">
      {icon}<span className="min-w-0">{children}</span>
    </p>
  );
}

function BoardCiAnalysis({ boardId }: { boardId: string }) {
  const { t } = useI18n();
  const { request } = useAuth();
  const online = useOnline();
  const listWorkspaces = useContext(WorkspaceListContext);
  const [searchParams] = useSearchParams();
  const taskId = searchParams.get('task');

  const [board, setBoard] = useState<BoardResponse | null>(null);
  const [boardError, setBoardError] = useState<'denied' | 'failed' | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [boardLoading, setBoardLoading] = useState(true);
  const [canManage, setCanManage] = useState<boolean | null>(null);
  const [repositoryId, setRepositoryId] = useState<string | null>(null);
  const [refreshes, setRefreshes] = useState(0);
  useBoardShell(request, board);

  useEffect(() => {
    const controller = new AbortController();
    setBoardError(null);
    setBoardLoading(true);
    getBoard(request, boardId, controller.signal).then(
      (next) => {
        if (controller.signal.aborted) return;
        setBoard({ ...next, columns: [...next.columns].sort((left, right) => left.position - right.position) });
        setBoardLoading(false);
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        const denied = reason instanceof ApiError && (reason.status === 403 || reason.status === 404);
        if (denied) setBoard(null);
        setBoardError(denied ? 'denied' : 'failed');
        setBoardLoading(false);
      },
    );
    return () => controller.abort();
  }, [attempt, boardId, request]);

  const workspaceId = board?.workspaceId ?? '';
  useEffect(() => {
    if (!workspaceId) return undefined;
    const controller = new AbortController();
    listWorkspaces(request, controller.signal).then(
      (workspaces) => {
        const role = workspaces.find((workspace) => workspace.id === workspaceId)?.role;
        if (!controller.signal.aborted) setCanManage(role === 'OWNER' || role === 'ADMIN');
      },
      // Without the role the card goes on as for a member, who sees a part of the same data.
      () => { if (!controller.signal.aborted) setCanManage(false); },
    );
    return () => controller.abort();
  }, [listWorkspaces, request, workspaceId]);

  const list = useBoardCiTasks({ request, workspaceId, columns: board?.columns ?? NO_COLUMNS, enabled: board !== null && !taskId });

  if (!board) {
    return (
      <main className="mx-auto w-full max-w-7xl px-3 py-5 sm:px-6 sm:py-7">
        {boardError ? (
          <EmptyStatePanel
            icon={boardError === 'denied' ? <LockIcon className="size-6" /> : <AlertCircleIcon className="size-6" />}
            title={t(boardError === 'denied' ? 'ciAnalysis.noAccessTitle' : 'ciAnalysis.boardFailedTitle')}
            description={t(boardError === 'denied' ? 'ciAnalysis.noAccess' : online ? 'ciAnalysis.boardFailed' : 'ciAnalysis.offline')}
            actions={boardError === 'denied'
              ? <Link to="/boards" className="df-tool df-tool-primary">{t('ciAnalysis.toBoards')}</Link>
              : <button type="button" className="df-tool df-tool-primary" onClick={() => setAttempt((value) => value + 1)}>{t('common.retry')}</button>}
          />
        ) : (
          <p role="status" className="flex items-center justify-center gap-2 py-16 text-sm text-[var(--df-ink-muted)]">
            <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('ciAnalysis.loadingBoard')}
          </p>
        )}
      </main>
    );
  }

  const path = `/boards/${boardId}/ci-analysis`;
  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl space-y-5 px-3 py-5 text-[var(--df-ink)] sm:px-6 sm:py-7 lg:pb-20">
      {!online && <Notice icon={<WifiOffIcon className="mt-0.5 size-4 shrink-0" />}>{t('ciAnalysis.offline')}</Notice>}
      {board.archived && <Notice icon={<LockIcon className="mt-0.5 size-4 shrink-0" />}>{t('ciAnalysis.archived')}</Notice>}
      {taskId ? <CiTaskDetail key={taskId} board={board} taskId={taskId} backTo={path} /> : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h1 className="text-2xl font-bold">{t('subnav.ci-analysis')}</h1>
            <button type="button" className="df-tool" disabled={list.loading || boardLoading || !online}
              onClick={() => { setAttempt((value) => value + 1); setRefreshes((value) => value + 1); }}>
              <RefreshIcon className="size-3.5" />{t('ciAnalysis.refresh')}
            </button>
          </div>
          {boardError && (
            <div role="alert" className="flex flex-wrap items-center gap-3 text-sm text-[var(--destructive)]">
              {t('ciAnalysis.boardFailedTitle')}
              <button type="button" className="df-tool" onClick={() => setAttempt((value) => value + 1)}>{t('common.retry')}</button>
            </div>
          )}
          <CiTaskList list={list} hrefOf={(id) => `${path}?task=${encodeURIComponent(id)}`} />
          <CiClustersCard key={refreshes} workspaceId={board.workspaceId} boardId={boardId} canManage={canManage}
            rows={list.rows} rowsReady={list.settled} readOnly={board.archived} repositoryId={repositoryId} onSelect={setRepositoryId} />
        </>
      )}
    </main>
  );
}
