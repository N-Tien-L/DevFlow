import { create } from 'zustand';

/** "Filter the board by this result": the board shows only these tasks until cleared or left. */
export interface AskBoardFilter {
  boardId: string;
  taskIds: readonly string[];
  /** The conditions of the answer, as shown on the board. */
  label: string;
}

interface AskState {
  filter: AskBoardFilter | null;
  setFilter(filter: AskBoardFilter): void;
  clearFilter(): void;
}

export const useAskStore = create<AskState>((set) => ({
  filter: null,
  setFilter: (filter) => set({ filter }),
  clearFilter: () => set({ filter: null }),
}));
