import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore, type ReactNode } from 'react';
import { Link, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import { getBoard, listBoardSprints } from '../api/boardApi';
import { retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { addLocalDays, startOfLocalDay } from '../board/boardFilters';
import { scopesFromBoardMutation } from '../board/boardSyncCoordinator';
import { boardCrudErrorMessage } from '../board/boardValidation';
import { currentSprint } from '../board/sprintSchedule';
import { AlertCircleIcon, ArchiveIcon, CalendarIcon, GanttChartIcon, RefreshIcon } from '../components/common/Icons';
import { Badge, EmptyStatePanel, LoadingSpinner } from '../components/common/UiPrimitives';
import { useBoardShell } from '../components/layout/useBoardShell';
import { LeaveDraftGuard } from '../components/sprint/LeaveDraftGuard';
import { SprintPicker, SprintScheduleCard } from '../components/sprint/SprintScheduleCard';
import { SprintTaskDialog, type DialogVersions } from '../components/sprint/SprintTaskDialog';
import { useBoardSync } from '../hooks/useBoardSync';
import { useCountdown } from '../hooks/useCountdown';
import { isDenied, useLoaded } from '../hooks/useLoaded';
import { useI18n } from '../i18n/I18nProvider';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import { invalidateTaskPullRequests, removeTaskPullRequests } from '../stores/taskPullRequestCache';
import { ApiError, type SprintResponse, type TaskDetail } from '../types/board';

/** Changes arrive in bursts. One reload answers all of them, at most every two seconds. */
const RELOAD_DELAY = 400;
const RELOAD_INTERVAL = 2_000;
const noop = () => undefined;

function subscribeOnline(notify: () => void) {
  window.addEventListener('online', notify);
  window.addEventListener('offline', notify);
  return () => {
    window.removeEventListener('online', notify);
    window.removeEventListener('offline', notify);
  };
}

/** The start of today; moves on at midnight. */
function useToday() {
  const [today, setToday] = useState(() => startOfLocalDay(new Date()));
  useEffect(() => {
    const check = () => setToday((current) => {
      const next = startOfLocalDay(new Date());
      return next.getTime() === current.getTime() ? current : next;
    });
    const timer = window.setTimeout(check, addLocalDays(today, 1).getTime() - Date.now() + 1_000);
    document.addEventListener('visibilitychange', check);
    return () => {
      window.clearTimeout(timer);
      document.removeEventListener('visibilitychange', check);
    };
  }, [today]);
  return today;
}

export default function BoardSprintPage() {
  const { boardId = '' } = useParams();
  return <BoardSprintContent key={boardId} boardId={boardId} />;
}

function BoardSprintContent({ boardId }: { boardId: string }) {
  const { t } = useI18n();
  const navigate = useNavigate();
  const { user, ready, request, getValidAccessToken, sessionGeneration } = useAuth();
  const [searchParams, setSearchParams] = useSearchParams();
  const online = useSyncExternalStore(subscribeOnline, () => navigator.onLine);
  const today = useToday();
  const enabled = ready && Boolean(user);

  const loadBoard = useCallback((signal: AbortSignal) => getBoard(request, boardId, signal), [boardId, request]);
  const loadSprints = useCallback((signal: AbortSignal) => listBoardSprints(request, boardId, signal), [boardId, request]);
  const board = useLoaded(loadBoard, enabled);
  const sprintList = useLoaded(loadSprints, enabled);
  const { reload: reloadBoard } = board;
  const { reload: reloadSprints, setState: setSprintState } = sprintList;
  useBoardShell(request, board.data);

  const wait = useCountdown();
  const { start: startWait } = wait;
  useEffect(() => {
    const limited = [board.error, sprintList.error].find((error) => error instanceof ApiError && error.status === 429);
    if (limited) startWait(retryAfterSeconds(limited) ?? 5);
  }, [board.error, sprintList.error, startWait]);

  const timerRef = useRef<number | undefined>(undefined);
  const boardDueRef = useRef(false);
  const lastReloadRef = useRef(0);
  const [refreshVersion, setRefreshVersion] = useState(0);
  const scheduleReload = useCallback((withBoard: boolean) => {
    boardDueRef.current ||= withBoard;
    if (timerRef.current !== undefined) return;
    timerRef.current = window.setTimeout(() => {
      timerRef.current = undefined;
      lastReloadRef.current = Date.now();
      reloadSprints();
      setRefreshVersion((version) => version + 1);
      if (boardDueRef.current) reloadBoard();
      boardDueRef.current = false;
    }, Math.max(RELOAD_DELAY, RELOAD_INTERVAL - (Date.now() - lastReloadRef.current)));
  }, [reloadBoard, reloadSprints]);
  useEffect(() => () => {
    window.clearTimeout(timerRef.current);
    timerRef.current = undefined;
  }, [scheduleReload]);
  const refreshAll = useCallback(() => scheduleReload(true), [scheduleReload]);
  const refreshSprints = useCallback(() => scheduleReload(false), [scheduleReload]);

  const [openTask, setOpenTask] = useState<{ id: string; order: string[]; deleted: boolean } | null>(null);
  const [versions, setVersions] = useState<DialogVersions>({ detail: 0, comments: 0, checklist: 0, attachments: 0, links: 0, git: 0, labels: 0 });
  const [moveError, setMoveError] = useState<string | null>(null);
  const triggerRef = useRef<HTMLElement | null>(null);
  /** A row holds dates that are typed but not saved. */
  const [draft, setDraft] = useState(false);
  const shownRef = useRef<SprintResponse | null>(null);
  const openTaskId = openTask?.id ?? null;

  const onMessage = useCallback((message: BoardMutationMessage) => {
    if (message.type === 'BOARD_DELETED') {
      // With a draft the page stays: the reload finds the board gone and says so above the typed dates.
      if (draft) refreshAll();
      else navigate('/boards', { replace: true });
      return;
    }
    const { taskId } = message.data;
    const workspaceId = board.data?.workspaceId;
    const git = (message.type === 'CARD_UPDATED' && message.data.changedFields.includes('gitActivity'))
      || (message.type === 'CARD_MOVED' && message.actorId === null);
    if (workspaceId && message.type === 'CARD_DELETED' && taskId) removeTaskPullRequests(workspaceId, taskId);
    if (workspaceId && git) {
      const affected = taskId ? [taskId] : [...(sprintList.data ?? []).flatMap((item) => item.tasks.map((task) => task.id)), ...(openTaskId ? [openTaskId] : [])];
      for (const id of new Set(affected)) invalidateTaskPullRequests(workspaceId, id);
    }
    if (openTaskId) {
      if (message.type === 'CARD_DELETED' && message.data.taskId === openTaskId) {
        setOpenTask((current) => current && { ...current, deleted: true });
      }
      const links = message.type === 'CARD_LINKS_CHANGED';
      const scopes = scopesFromBoardMutation(message, openTaskId, null, links);
      setVersions((current) => ({
        detail: current.detail + Number(scopes.refreshTaskDetail),
        comments: current.comments + Number(scopes.refreshComments),
        checklist: current.checklist + Number(Boolean(scopes.refreshChecklist)),
        attachments: current.attachments + Number(Boolean(scopes.refreshAttachments)),
        links: current.links + Number(links),
        git: current.git + Number(git && (!taskId || taskId === openTaskId)),
        labels: current.labels + Number(message.type === 'LABEL_CATALOG_CHANGED' || message.data.refresh.includes('LABEL_CATALOG')),
      }));
    }
    if (message.type === 'BOARD_UPDATED' || message.type.startsWith('COLUMN_')) refreshAll();
    else if (/^(SPRINT_UPDATED|BACKLOG_UPDATED|BOARD_BULK_MUTATED|CARD_(UPDATED|DELETED|MOVED|ARCHIVED|RESTORED))$/.test(message.type)) refreshSprints();
  }, [board.data?.workspaceId, draft, navigate, openTaskId, refreshAll, refreshSprints, sprintList.data]);

  const onConnected = useCallback((reconnected: boolean) => {
    if (!reconnected) return;
    // Messages were missed, for the page and for the open task.
    refreshAll();
    setVersions((current) => ({
      detail: current.detail + 1, comments: current.comments + 1, checklist: current.checklist + 1, attachments: current.attachments + 1, links: current.links + 1,
      git: current.git + 1, labels: current.labels + 1,
    }));
  }, [refreshAll]);

  useBoardSync({
    boardId, enabled: enabled && !isDenied(board.error), sessionGeneration, getValidAccessToken, onMessage, onMalformedMessage: refreshAll, onConnected, onStatus: noop,
  });

  const wasOnlineRef = useRef(online);
  useEffect(() => {
    if (online && !wasOnlineRef.current) refreshAll();
    wasOnlineRef.current = online;
  }, [online, refreshAll]);

  const sprints = useMemo(() => sprintList.data ?? [], [sprintList.data]);
  const requested = searchParams.get('sprint');
  const find = (id: string | null | undefined) => sprints.find((item) => item.id === id);
  // Someone else may start, complete or delete a sprint. The one on screen stays, and with a draft even when it is gone.
  const shown = shownRef.current;
  const sprint = draft && shown ? find(shown.id) ?? shown : find(requested) ?? find(shown?.id) ?? currentSprint(sprints);
  useEffect(() => { shownRef.current = sprint; }, [sprint]);
  const chooseSprint = (id: string) => setSearchParams((current) => {
    const next = new URLSearchParams(current);
    next.set('sprint', id);
    return next;
  }, { replace: true });

  const onSaved = (updated: TaskDetail) => {
    // Shows the new dates at once; the reload brings the rest.
    setSprintState((current) => ({
      ...current,
      data: current.data && current.data.map((item): SprintResponse => ({
        ...item,
        tasks: item.tasks.map((task) => (task.id === updated.id ? { ...task, dueDate: updated.dueDate } : task)),
      })),
    }));
    refreshSprints();
  };
  const closeTask = () => {
    setOpenTask(null);
    const trigger = triggerRef.current;
    requestAnimationFrame(() => { if (trigger?.isConnected) trigger.focus(); });
  };

  const archived = board.data?.archived ?? false;
  const canEdit = Boolean(board.data) && !archived && online && !isDenied(sprintList.error);
  const denied = isDenied(sprintList.error) || isDenied(board.error);
  const keepsDraft = draft && sprint !== null;
  const planLink = (
    <Link to={`/boards/${boardId}/backlog`} className="df-tool df-tool-primary min-h-9! px-4!">{t('sprint.plan')}</Link>
  );
  const retry = (action: () => void, loading: boolean) => (
    <button type="button" className="df-tool" disabled={wait.active || loading} onClick={action}>
      {loading ? <LoadingSpinner className="size-3.5" /> : <RefreshIcon className="size-3.5" />}
      {wait.active ? t('sprint.retryIn', { remaining: wait.remaining }) : t('common.retry')}
    </button>
  );
  const notice = (text: string, action?: ReactNode) => (
    <div role="alert" className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3 py-2 text-sm">
      <span>{text}</span>{action}
    </div>
  );

  let content: ReactNode;
  if (denied && !keepsDraft) {
    content = (
      <EmptyStatePanel icon={<AlertCircleIcon className="size-6" />} title={t('sprint.noAccess')} description={t('sprint.noAccessHint')}
        actions={<Link to="/boards" className="df-tool df-tool-primary min-h-9! px-4!">{t('sprint.toBoards')}</Link>} />
    );
  } else if (!sprintList.data && sprintList.error && !keepsDraft) {
    content = (
      <EmptyStatePanel icon={<AlertCircleIcon className="size-6" />} title={t('sprint.loadFailed')}
        description={<span role="alert">{boardCrudErrorMessage(sprintList.error, t('sprint.loadFailedHint'), t)}</span>}
        actions={retry(reloadSprints, sprintList.loading)} />
    );
  } else if (!sprintList.data && !keepsDraft) {
    content = (
      <div role="status" aria-label={t('sprint.loading')} className="space-y-px overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
        <div className="h-20 animate-pulse bg-[var(--df-surface-subtle)]/60 motion-reduce:animate-none" />
        {[0, 1, 2, 3, 4].map((row) => <div key={row} className="h-14 animate-pulse bg-[var(--df-surface-subtle)]/30 motion-reduce:animate-none" />)}
      </div>
    );
  } else if (!sprint) {
    content = (
      <>
        {sprints.length > 0 && <div className="flex justify-end"><SprintPicker sprints={sprints} value="" onChange={chooseSprint} /></div>}
        <EmptyStatePanel icon={<GanttChartIcon className="size-6" />} title={t(sprints.length ? 'sprint.noCurrent' : 'sprint.empty')}
          description={t(sprints.length ? 'sprint.noCurrentHint' : 'sprint.emptyHint')} actions={planLink} />
      </>
    );
  } else {
    content = (
      <>
        {denied ? notice(t('sprint.noAccessHint'), retry(refreshAll, sprintList.loading || board.loading))
          : Boolean(sprintList.error) && notice(t('sprint.stale'), retry(reloadSprints, sprintList.loading))}
        <SprintScheduleCard key={sprint.id} sprint={sprint} sprints={sprints} today={today} refreshVersion={refreshVersion} canEdit={canEdit} readOnly={!board.data || archived} draft={draft} onDraftChange={setDraft}
          onChooseSprint={chooseSprint} onStale={refreshAll} onSaved={onSaved}
          onOpenTask={(id, trigger) => {
            // The dialog needs the workspace of the board. Without it the board page opens the task and reports its own errors.
            if (!board.data) {
              navigate(`/boards/${boardId}?view=calendar&task=${id}`);
              return;
            }
            triggerRef.current = trigger;
            setMoveError(null);
            setOpenTask({ id, order: sprint.tasks.map((task) => task.id), deleted: false });
          }} />
      </>
    );
  }

  return (
    <main className="mx-auto w-full min-w-0 max-w-[1600px] space-y-4 px-3 pb-24 pt-4 text-[var(--df-ink)] sm:px-6 sm:pt-6">
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-2">
          <h1 className="text-2xl font-bold">{t('boardViews.calendar')}</h1>
          {archived && <Badge tone="warning"><ArchiveIcon className="size-3" />{t('common.archivedReadOnly')}</Badge>}
        </div>
        <nav aria-label={t('sprint.viewSwitch')} className="flex gap-1 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-1 text-sm font-medium">
          <Link to={`/boards/${boardId}?view=calendar`} className="inline-flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 hover:bg-[var(--df-surface)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
            <CalendarIcon className="size-4" />{t('boardViews.month')}
          </Link>
          <span aria-current="page" className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5">
            <GanttChartIcon className="size-4" />{t('boardViews.sprint')}
          </span>
        </nav>
      </header>
      <LeaveDraftGuard draft={draft} />
      {!online && notice(t('sprint.offline'))}
      {Boolean(board.error) && !denied && notice(board.data ? t('sprint.stale') : t('sprint.boardFailed'), retry(reloadBoard, board.loading))}
      {moveError && notice(moveError)}
      {content}
      {openTask && board.data && (
        <SprintTaskDialog board={board.data} sprints={sprints} taskId={openTask.id} order={openTask.order} canEdit={canEdit} remoteDeleted={openTask.deleted}
          versions={versions} onSelectTask={(id) => setOpenTask((current) => current && { ...current, id, deleted: false })}
          onChanged={refreshSprints} onMoveFailed={setMoveError} onClose={closeTask} />
      )}
    </main>
  );
}
