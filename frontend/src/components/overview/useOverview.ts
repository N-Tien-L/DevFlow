import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import {
  getBoard, getBoardBacklog, listBoardActivity, listBoardSprints, listWorkspaceMembers, type ApiRequest,
} from '../../api/boardApi';
import { useBoardGitSummaries } from '../../hooks/useBoardGitSummaries';
import type { WorkspaceMember } from '../../types/board';
import { boardTasks } from './overviewData';

export const ACTIVITY_SIZE = 5;
/** Coming back to the tab reloads the page when its numbers are older than this. */
const FRESH_MS = 60_000;
/** 20 people a page. Anybody after that is shown as a member of the workspace. */
const MAX_MEMBER_PAGES = 10;

export interface Resource<T> {
  data: T | null;
  error: unknown;
  loading: boolean;
  reload(): void;
}

/** One request with its own state. A failed reload keeps the data that is already there. */
function useResource<T>(load: ((signal: AbortSignal) => Promise<T>) | null): Resource<T> {
  const [state, setState] = useState<{ data: T | null; error: unknown; loading: boolean }>({ data: null, error: null, loading: true });
  const controllerRef = useRef<AbortController | null>(null);

  const reload = useCallback(() => {
    if (!load) return;
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    setState((current) => ({ ...current, loading: true }));
    load(controller.signal).then(
      (data) => { if (!controller.signal.aborted) setState({ data, error: null, loading: false }); },
      (error: unknown) => { if (!controller.signal.aborted) setState((current) => ({ ...current, error, loading: false })); },
    );
  }, [load]);

  useEffect(() => {
    reload();
    return () => controllerRef.current?.abort();
  }, [reload]);

  return useMemo(() => ({ ...state, reload }), [state, reload]);
}

async function loadMembers(request: ApiRequest, workspaceId: string, signal: AbortSignal): Promise<Map<string, WorkspaceMember>> {
  const members = new Map<string, WorkspaceMember>();
  for (let page = 0; page < MAX_MEMBER_PAGES; page += 1) {
    const result = await listWorkspaceMembers(request, workspaceId, '', page, signal);
    for (const member of result.items) members.set(member.userId, member);
    if (page + 1 >= result.totalPages) break;
  }
  return members;
}

/** Everything the overview shows. Each part loads and fails on its own; the numbers all come from the same tasks. */
export function useOverview(request: ApiRequest, boardId: string, sessionGeneration: number) {
  const board = useResource(useCallback((signal: AbortSignal) => getBoard(request, boardId, signal), [request, boardId]));
  const backlog = useResource(useCallback((signal: AbortSignal) => getBoardBacklog(request, boardId, signal), [request, boardId]));
  const sprints = useResource(useCallback((signal: AbortSignal) => listBoardSprints(request, boardId, signal), [request, boardId]));
  const activity = useResource(useCallback(
    (signal: AbortSignal) => listBoardActivity(request, boardId, 0, ACTIVITY_SIZE, signal), [request, boardId]));

  const workspaceId = board.data?.workspaceId ?? backlog.data?.workspaceId ?? '';
  const members = useResource(useMemo(
    () => (workspaceId ? (signal: AbortSignal) => loadMembers(request, workspaceId, signal) : null), [request, workspaceId]));

  const tasks = useMemo(
    () => (backlog.data && sprints.data ? boardTasks(backlog.data.items, sprints.data) : null), [backlog.data, sprints.data]);

  const git = useBoardGitSummaries({ request, workspaceId, boardId, sessionGeneration, enabled: Boolean(workspaceId) });
  const refreshGit = git.refreshAll;
  const reloadGit = useCallback(() => {
    if (tasks) refreshGit(tasks.map((task) => task.id));
  }, [tasks, refreshGit]);
  // One read once both halves of the board have settled, not one for each of them.
  const tasksSettled = !backlog.loading && !sprints.loading;
  useEffect(() => {
    if (tasksSettled) reloadGit();
  }, [tasksSettled, reloadGit]);

  const parts = [board, backlog, sprints, activity, members];
  const reloadAllRef = useRef(() => {});
  reloadAllRef.current = () => parts.forEach((part) => part.reload());
  const [online, setOnline] = useState(() => navigator.onLine);

  useEffect(() => {
    let loadedAt = Date.now();
    const reloadAll = () => {
      loadedAt = Date.now();
      reloadAllRef.current();
    };
    const onOnline = () => { setOnline(true); reloadAll(); };
    const onOffline = () => setOnline(false);
    const onVisible = () => {
      if (document.visibilityState === 'visible' && navigator.onLine && Date.now() - loadedAt > FRESH_MS) reloadAll();
    };
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, []);

  return {
    board, backlog, sprints, activity, members, tasks, online,
    git: { summaries: git.summariesByTaskId, error: git.error, loading: git.loading, reload: reloadGit },
  };
}
