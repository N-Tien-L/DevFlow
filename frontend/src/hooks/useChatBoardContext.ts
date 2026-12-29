import { useEffect, useState } from 'react';
import { matchPath } from 'react-router-dom';
import { getBoard, listBoards, listWorkspaces, type ApiRequest } from '../api/boardApi';
import type { ColumnResponse } from '../types/board';

export interface ChatBoardContext {
  workspaceId: string | null;
  workspaceName: string | null;
  boardId: string | null;
  boardName: string | null;
  /** Columns of the board new tasks go to, in board order. */
  columns: ColumnResponse[];
  loading: boolean;
  failed: boolean;
}

const EMPTY: ChatBoardContext = {
  workspaceId: null,
  workspaceName: null,
  boardId: null,
  boardName: null,
  columns: [],
  loading: false,
  failed: false,
};

/**
 * The panel is mounted outside `<Routes>`, so its context comes from the current board or
 * workspace path. Other pages use the workspace query or the first accessible workspace.
 * Each open refreshes the board and its columns.
 */
export function useChatBoardContext(request: ApiRequest, active: boolean, pathname: string, search: string) {
  const [context, setContext] = useState<ChatBoardContext>(EMPTY);
  const routeBoardId = matchPath('/boards/:boardId/*', pathname)?.params.boardId ?? null;
  const routeWorkspaceId = matchPath('/workspaces/new', pathname)
    ? null
    : matchPath('/workspaces/:workspaceId/*', pathname)?.params.workspaceId;
  const requestedWorkspaceId = routeWorkspaceId ?? new URLSearchParams(search).get('workspace');

  useEffect(() => {
    if (!active) return undefined;
    const controller = new AbortController();
    const { signal } = controller;
    setContext({ ...EMPTY, loading: true });

    const load = async (): Promise<ChatBoardContext> => {
      const workspaces = await listWorkspaces(request, signal);
      if (signal.aborted) return EMPTY;
      if (routeBoardId) {
        const board = await getBoard(request, routeBoardId, signal);
        const workspace = workspaces.find((item) => item.id === board.workspaceId);
        return {
          ...EMPTY,
          workspaceId: board.workspaceId,
          workspaceName: workspace?.name ?? null,
          boardId: board.id,
          boardName: board.name,
          columns: [...board.columns].sort((a, b) => a.position - b.position),
        };
      }
      const workspace = requestedWorkspaceId
        ? workspaces.find((item) => item.id === requestedWorkspaceId)
        : workspaces[0];
      if (!workspace) return EMPTY;
      const boards = await listBoards(request, workspace.id, 0, signal);
      if (signal.aborted) return EMPTY;
      const firstBoard = boards.items.find((board) => !board.archived);
      if (!firstBoard) {
        return { ...EMPTY, workspaceId: workspace.id, workspaceName: workspace.name };
      }
      const board = await getBoard(request, firstBoard.id, signal);
      return {
        ...EMPTY,
        workspaceId: workspace.id,
        workspaceName: workspace.name,
        boardId: board.id,
        boardName: board.name,
        columns: [...board.columns].sort((a, b) => a.position - b.position),
      };
    };

    load()
      .then((next) => {
        if (!signal.aborted) setContext(next);
      })
      .catch(() => {
        if (!signal.aborted) setContext({ ...EMPTY, failed: true });
      });

    return () => controller.abort();
  }, [active, request, routeBoardId, requestedWorkspaceId]);

  return context;
}
