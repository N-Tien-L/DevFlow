import type { BoardSummary, WorkspaceSummary } from '../types/board';

/** A board may only be opened or offered as a default when the server explicitly reports `archived === false`. */
export function isActiveBoard(board: Pick<BoardSummary, 'archived'> | null | undefined): boolean {
  return board?.archived === false;
}

export function activeBoardsOf(boards: readonly BoardSummary[]): BoardSummary[] {
  return boards.filter((board) => isActiveBoard(board));
}

/**
 * Picks the board to open for an ordinary member entering a workspace: the workspace's optional
 * `defaultBoardId` hint is used only when that board is loaded and active, otherwise the first active board.
 * Never calls the admin settings endpoint.
 */
export function pickEntryBoard(
  boards: readonly BoardSummary[],
  workspace: Pick<WorkspaceSummary, 'defaultBoardId'> | null | undefined,
): BoardSummary | null {
  const active = activeBoardsOf(boards);
  if (active.length === 0) return null;
  const hintedId = workspace?.defaultBoardId ?? null;
  if (hintedId) {
    const hinted = active.find((board) => board.id === hintedId);
    if (hinted) return hinted;
  }
  return active[0] ?? null;
}
