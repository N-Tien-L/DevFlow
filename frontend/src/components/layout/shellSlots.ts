import { createContext } from 'react';
import type { BoardSummary, WorkspaceSummary } from '../../types/board';

/** What the sidebar, the breadcrumb and the account menu need to know about the board page that is open. */
export interface PageAccount {
  workspaceId: string;
  activeWorkspace: WorkspaceSummary | null;
  workspaces: WorkspaceSummary[];
  boards: BoardSummary[];
  /** How many pages of boards the workspace has; `boards` holds the first. */
  boardPages?: number;
  boardId?: string;
  /** The open board, which may be missing from `boards`. */
  currentBoard?: Pick<BoardSummary, 'id' | 'name' | 'archived'>;
  /** Set by the board view, which clears the old board before it moves. */
  onWorkspaceChange?(workspaceId: string): void;
  onCreateBoard?(): void;
  onCreateBoardWithAi?(): void;
}

/** The open board, also when the first page of boards does not include it. */
export function openBoardOf({ boards, boardId, currentBoard }: PageAccount) {
  return currentBoard?.id === boardId && currentBoard ? currentBoard : boards.find((board) => board.id === boardId);
}

/** Lets a page fill the shell instead of drawing a second bar. */
export interface ShellSlots {
  crumbs: HTMLElement | null;
  /**
   * The page provides the workspace, the boards and their actions; null hands them back to the shell.
   * The menu itself stays mounted in the shell, so one that is open keeps its focus.
   */
  setPageAccount(account: PageAccount | null): void;
}

export const ShellSlotsContext = createContext<ShellSlots | null>(null);

/** Where a page puts its own button beside the assistant. */
export const PageActionsContext = createContext<HTMLElement | null>(null);
