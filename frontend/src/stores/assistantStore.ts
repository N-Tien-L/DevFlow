import { create } from 'zustand';
import type { AssistantAction } from '../types/ai';
import type { ProposedPlanTask } from '../types/planning';

/** The task that the assistant panel is about. Only the task ID is sent to the server. */
export interface AssistantContext {
  taskId: string;
  taskKey: string;
  title: string;
  workspaceId: string;
  /** The board of the task. */
  projectId: string;
  /** An action that the panel starts by itself, after a button that asked for it. */
  initialAction?: AssistantAction;
}

/** Work to plan: from a text, or tasks that the chat has proposed already. */
export interface PlannerStart {
  workspaceId: string;
  boardId?: string;
  request?: string;
  tasks?: ProposedPlanTask[];
  taskId?: string;
}

interface AssistantState {
  context: AssistantContext | null;
  open: boolean;
  /** Counts the fixes saved from the panel, so that a task shown beside it reads its state again. */
  savedFixes: number;
  /** The server offers planning; the assistant panel reads it once and also shows the planner. */
  planning: boolean;
  planner: PlannerStart | null;
  setPlanning(planning: boolean): void;
  openPlanner(start: PlannerStart): void;
  closePlanner(): void;
  openWithContext(context: AssistantContext): void;
  /** Later questions are normal project questions; the panel stays as it is. */
  clearContext(): void;
  fixSaved(): void;
  close(): void;
  reset(): void;
}

export const useAssistantStore = create<AssistantState>((set) => ({
  context: null,
  open: false,
  savedFixes: 0,
  planning: false,
  planner: null,
  setPlanning: (planning) => set({ planning }),
  openPlanner: (planner) => set({ planner }),
  closePlanner: () => set({ planner: null }),
  openWithContext: (context) => set({ context, open: true }),
  clearContext: () => set({ context: null }),
  fixSaved: () => set((state) => ({ savedFixes: state.savedFixes + 1 })),
  close: () => set({ open: false }),
  reset: () => set({ context: null, open: false, planner: null }),
}));
