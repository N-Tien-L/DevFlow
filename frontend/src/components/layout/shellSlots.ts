import { createContext } from 'react';

/** Places in the shell header that a page may fill instead of drawing a second bar. */
export interface ShellSlots {
  crumbs: HTMLElement | null;
  account: HTMLElement | null;
  /** The page provides its own breadcrumb and account menu until the returned function runs. */
  claim(): () => void;
}

export const ShellSlotsContext = createContext<ShellSlots | null>(null);
