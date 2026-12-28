import { createContext } from 'react';
import type { WorkspaceSummary } from '../../types/board';

/** What the account menu needs to know about the page that is open. */
export interface PageAccount {
  workspaceId: string;
  activeWorkspace: WorkspaceSummary | null;
  onCreateBoard?(): void;
  onCreateBoardWithAi?(): void;
}

/** Lets a page fill the shell header instead of drawing a second bar. */
export interface ShellSlots {
  crumbs: HTMLElement | null;
  /**
   * The page provides its own breadcrumb and the context of the account menu; null hands both back.
   * The menu itself stays mounted in the shell, so one that is open keeps its focus.
   */
  setPageAccount(account: PageAccount | null): void;
}

export const ShellSlotsContext = createContext<ShellSlots | null>(null);
