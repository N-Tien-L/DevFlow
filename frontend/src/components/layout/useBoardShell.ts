import { useContext, useLayoutEffect } from 'react';
import { listBoards, type ApiRequest } from '../../api/boardApi';
import type { BoardResponse } from '../../types/board';
import { ShellSlotsContext } from './shellSlots';
import { WorkspaceListContext } from './workspaceList';

/** Shows the workspace and board menus in the sidebar on the backlog, report and automation pages of a board. */
export function useBoardShell(request: ApiRequest, board: BoardResponse | null) {
  const setPageAccount = useContext(ShellSlotsContext)?.setPageAccount;
  const listWorkspaces = useContext(WorkspaceListContext);
  const workspaceId = board?.workspaceId;
  const boardId = board?.id;
  const name = board?.name ?? '';
  const archived = board?.archived ?? false;

  // A layout effect, so that leaving this page clears its menus before the next page sets its own.
  useLayoutEffect(() => {
    if (!setPageAccount || !workspaceId || !boardId) return undefined;
    const controller = new AbortController();
    Promise.all([listWorkspaces(request, controller.signal), listBoards(request, workspaceId, 0, controller.signal)]).then(
      ([workspaces, page]) => {
        const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId);
        if (controller.signal.aborted || !activeWorkspace) return;
        setPageAccount({ workspaceId, activeWorkspace, workspaces, boards: page.items, boardPages: page.totalPages, boardId, currentBoard: name ? { id: boardId, name, archived } : undefined });
      },
      // The page itself works without the menus and reports its own errors.
      () => undefined,
    );
    return () => {
      controller.abort();
      setPageAccount(null);
    };
  }, [setPageAccount, listWorkspaces, request, workspaceId, boardId, name, archived]);
}
