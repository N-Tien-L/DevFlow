import { useCallback, useContext, useEffect, useRef, useState, type ReactNode } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { getBoard } from '../api/boardApi';
import { useAuth } from '../auth/AuthProvider';
import { CiClustersCard } from '../components/ciAnalysis/CiClustersCard';
import { CiTaskDetail } from '../components/ciAnalysis/CiTaskDetail';
import { CiWaitingResolutionsCard } from '../components/ciAnalysis/CiWaitingResolutionsCard';
import { ciFilterOf, CiTaskList, type CiFilter } from '../components/ciAnalysis/CiTaskList';
import { AlertCircleIcon, LockIcon, RefreshIcon, WifiOffIcon } from '../components/common/Icons';
import { EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import { useBoardShell } from '../components/layout/useBoardShell';
import { WorkspaceListContext } from '../components/layout/workspaceList';
import { useBoardCiTasks } from '../hooks/useBoardCiTasks';
import { isDenied } from '../hooks/useLoaded';
import { useOnline } from '../hooks/useOnline';
import { useI18n } from '../i18n/I18nProvider';
import type { BoardResponse, ColumnResponse } from '../types/board';

const NO_COLUMNS: ColumnResponse[] = [];

/** Whether two readings of a board name the same columns, so that the results of its tasks can stay. */
function sameBoard(left: BoardResponse, right: BoardResponse) {
  const shape = ({ workspaceId, name, archived, columns }: BoardResponse) => JSON.stringify([workspaceId, name, archived, columns.map(({ id, name: column }) => [id, column])]);
  return shape(left) === shape(right);
}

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
  const [searchParams, setSearchParams] = useSearchParams();
  const taskId = searchParams.get('task');
  const filter = ciFilterOf(searchParams.get('tab'));

  const [board, setBoard] = useState<BoardResponse | null>(null);
  const [boardError, setBoardError] = useState<'denied' | 'failed' | null>(null);
  const [attempt, setAttempt] = useState(0);
  const [boardLoading, setBoardLoading] = useState(true);
  const [canManage, setCanManage] = useState<boolean | null>(null);
  const [repositoryId, setRepositoryId] = useState<string | null>(null);
  const [refreshes, setRefreshes] = useState(0);
  const [roleFailed, setRoleFailed] = useState(false);
  const [roleAttempt, setRoleAttempt] = useState(0);
  /** The list was allowed since it was last opened. A detail takes this back: the access may end meanwhile. */
  const [confirmed, setConfirmed] = useState(false);
  const rereadRef = useRef(true);
  const cameFrom = useRef<string | null>(null);
  const titleRef = useRef<HTMLHeadingElement>(null);
  const onList = !taskId;
  useBoardShell(request, board);

  useEffect(() => {
    const controller = new AbortController();
    setBoardError(null);
    setBoardLoading(true);
    if (!onList) setConfirmed(false);
    getBoard(request, boardId, controller.signal).then(
      (next) => {
        if (controller.signal.aborted) return;
        const sorted = { ...next, columns: [...next.columns].sort((left, right) => left.position - right.position) };
        const reread = rereadRef.current;
        rereadRef.current = false;
        setBoard((current) => (current && !reread && sameBoard(current, sorted) ? current : sorted));
        if (onList) setConfirmed(true);
        setBoardLoading(false);
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        const denied = isDenied(reason);
        if (denied) setBoard(null);
        setBoardError(denied ? 'denied' : 'failed');
        setBoardLoading(false);
      },
    );
    return () => controller.abort();
  }, [attempt, boardId, onList, request]);

  const recheck = useCallback(() => setAttempt((value) => value + 1), []);

  const workspaceId = board?.workspaceId ?? '';
  useEffect(() => {
    if (!workspaceId) return undefined;
    const controller = new AbortController();
    setCanManage(null);
    setRoleFailed(false);
    listWorkspaces(request, controller.signal).then(
      (workspaces) => {
        const role = workspaces.find((workspace) => workspace.id === workspaceId)?.role;
        if (!controller.signal.aborted) setCanManage(role === 'OWNER' || role === 'ADMIN');
      },
      // Without the role the card goes on as for a member, who sees a part of the same data, and says so.
      () => {
        if (controller.signal.aborted) return;
        setCanManage(false);
        setRoleFailed(true);
      },
    );
    return () => controller.abort();
  }, [listWorkspaces, request, roleAttempt, workspaceId]);

  const list = useBoardCiTasks({ request, workspaceId, columns: board?.columns ?? NO_COLUMNS, enabled: board !== null && onList });

  // A refused column can mean that the access to the board has ended.
  const refused = isDenied(list.error);
  useEffect(() => {
    if (refused) recheck();
  }, [refused, recheck]);

  // Back from a detail the focus returns to its row, or to the title when the row is gone.
  const listShown = onList && confirmed && list.settled;
  useEffect(() => {
    if (taskId) cameFrom.current = taskId;
    if (!listShown || !cameFrom.current) return;
    const row = Array.from(document.querySelectorAll<HTMLElement>('a[data-task]')).find((link) => link.dataset.task === cameFrom.current);
    cameFrom.current = null;
    (row ?? titleRef.current)?.focus();
  }, [listShown, taskId]);
  const listSeen = useRef(false);
  if (listShown) listSeen.current = true;

  if (!board || (onList && !confirmed)) {
    return (
      <main className="mx-auto w-full max-w-7xl px-3 py-5 sm:px-6 sm:py-7">
        {boardError ? (
          <EmptyStatePanel
            icon={boardError === 'denied' ? <LockIcon className="size-6" /> : <AlertCircleIcon className="size-6" />}
            title={t(boardError === 'denied' ? 'ciAnalysis.noAccessTitle' : 'ciAnalysis.boardFailedTitle')}
            description={t(boardError === 'denied' ? 'ciAnalysis.noAccess' : online ? 'ciAnalysis.boardFailed' : 'ciAnalysis.offline')}
            actions={boardError === 'denied'
              ? <Link to="/boards" className="df-tool df-tool-primary">{t('ciAnalysis.toBoards')}</Link>
              : <button type="button" className="df-tool df-tool-primary" onClick={recheck}>{t('common.retry')}</button>}
          />
        ) : (
          <p role="status" className="flex items-center justify-center gap-2 py-16 text-sm text-[var(--df-ink-muted)]">
            <LoadingSpinner className="size-4 text-[var(--df-brand)]" />{t('ciAnalysis.loadingBoard')}
          </p>
        )}
      </main>
    );
  }

  const hrefOf = (task: string | null) => {
    const query = new URLSearchParams({ ...(filter !== 'failed' && { tab: filter }), ...(task && { task }) }).toString();
    return `/boards/${boardId}/ci-analysis${query && `?${query}`}`;
  };
  const selectFilter = (tab: CiFilter) => setSearchParams(tab === 'failed' ? {} : { tab }, { replace: true });
  const refresh = () => {
    rereadRef.current = true;
    recheck();
    // The new card waits for the role, otherwise it would read the connections twice.
    setCanManage(null);
    setRoleAttempt((value) => value + 1);
    setRefreshes((value) => value + 1);
  };
  return (
    <main className="mx-auto w-full min-w-0 max-w-7xl space-y-5 px-3 py-5 text-[var(--df-ink)] sm:px-6 sm:py-7 lg:pb-20">
      {!online && <Notice icon={<WifiOffIcon className="mt-0.5 size-4 shrink-0" />}>{t('ciAnalysis.offline')}</Notice>}
      {board.archived && <Notice icon={<LockIcon className="mt-0.5 size-4 shrink-0" />}>{t('ciAnalysis.archived')}</Notice>}
      {taskId ? <CiTaskDetail key={taskId} board={board} taskId={taskId} backTo={hrefOf(null)} focusHeading={listSeen.current} onMissing={recheck} /> : (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h1 ref={titleRef} tabIndex={-1} className="text-2xl font-bold outline-none">{t('subnav.ci-analysis')}</h1>
            <button type="button" className="df-tool" disabled={list.loading || boardLoading || !online}
              onClick={refresh}>
              <RefreshIcon className="size-3.5" />{t('ciAnalysis.refresh')}
            </button>
          </div>
          {boardError && (
            <div role="alert" className="flex flex-wrap items-center gap-3 text-sm text-[var(--destructive)]">
              {t('ciAnalysis.boardFailedTitle')}
              <button type="button" className="df-tool" onClick={refresh}>{t('common.retry')}</button>
            </div>
          )}
          <CiTaskList list={list} filter={filter} onFilter={selectFilter} hrefOf={hrefOf} />
          {canManage && <CiWaitingResolutionsCard key={`waiting-${refreshes}`} workspaceId={board.workspaceId} readOnly={board.archived} />}
          <CiClustersCard key={refreshes} workspaceId={board.workspaceId} boardId={boardId} canManage={canManage}
            roleFailed={roleFailed} onRetryRole={() => setRoleAttempt((value) => value + 1)} hrefOf={hrefOf}
            rows={list.rows} rowsReady={list.settled} readOnly={board.archived} repositoryId={repositoryId} onSelect={setRepositoryId} />
        </>
      )}
    </main>
  );
}
