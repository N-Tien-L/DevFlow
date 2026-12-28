import { createContext } from 'react';
import type { BoardSummary, WorkspaceSummary } from '../../types/board';

/** What the sidebar, the breadcrumb and the account menu need to know about the board page that is open. */
export interface PageAccount {
  workspaceId: string;
  activeWorkspace: WorkspaceSummary | null;
  workspaces: WorkspaceSummary[];
  boards: BoardSummary[];
  boardId?: string;
  /** Set by the board view, which clears the old board before it moves. */
  onWorkspaceChange?(workspaceId: string): void;
  onCreateBoard?(): void;
  onCreateBoardWithAi?(): void;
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
