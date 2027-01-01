/** Mirrors backend/ai-api `TaskBlockers` and `SavedTaskSummary`; absent fields are `undefined`. */
export type BlockerStatus = 'TODO' | 'IN_PROGRESS' | 'IN_REVIEW';

export interface BlockingTask {
  id: string;
  key: string;
  title: string;
  boardId: string;
  status?: BlockerStatus;
}

export interface TaskBlockers {
  taskId: string;
  done: boolean;
  /** False when pull requests and CI could not be read, so their absence means nothing. */
  gitKnown: boolean;
  blockedBy: BlockingTask[];
  overdue: boolean;
  dueAt?: string;
  unassigned: boolean;
  ciFailed: boolean;
  /** `url` is set only for an http or https address. */
  openPr?: { number: number; title: string; url?: string };
}

export interface SavedTaskSummary {
  state: 'NONE' | 'READY' | 'GENERATING';
  /** The task changed after this text was made. */
  stale: boolean;
  /** Set when there is a text; `GENERATING` can come with the older one. */
  overview?: string;
  decisions: string[];
  openQuestions: string[];
  nextActions: string[];
  createdAt?: string;
}
