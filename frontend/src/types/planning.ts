/** Mirrors backend `TaskPlanRequest`, `TaskPlan` (ai-api) and `PlannedTasksRequest`, `PlannedTasksResponse` (board-api). */
import type { Locale } from '../i18n/types';
import type { ColumnStatusCategory, TaskPriority } from './board';

export const PLAN_MAX_REQUEST_LENGTH = 4000;
export const PLAN_MAX_QUESTION_LENGTH = 300;
export const PLAN_MAX_ANSWER_LENGTH = 500;
export const PLANNED_MAX_TITLE_LENGTH = 200;
export const PLANNED_MAX_DESCRIPTION_LENGTH = 4000;
export const PLANNED_MAX_CHECKLIST_ITEMS = 10;
export const PLANNED_MAX_CHECKLIST_ITEM_LENGTH = 200;

export interface TaskPlanRequest {
  workspaceId: string;
  boardId: string | null;
  request: string;
  answers: { question: string; answer: string }[];
  ignoreSimilar: boolean;
  language: Locale;
  taskId?: string;
}

export interface SimilarTask {
  id: string;
  key: string;
  title: string;
  boardId: string;
  boardName: string;
  status?: ColumnStatusCategory;
}

export interface ProposedPlanTask {
  title: string;
  description: string;
  priority?: TaskPriority;
  checklist: string[];
}

export type TaskPlan = (
  | { kind: 'SIMILAR'; similar: SimilarTask[] }
  | { kind: 'QUESTIONS'; questions: string[] }
  | { kind: 'TASKS'; tasks: ProposedPlanTask[] }
) & { partialSearch: boolean };

export interface PlannedTaskInput {
  title: string;
  description: string;
  priority: TaskPriority | null;
  assigneeId: string | null;
  /** ISO instant. */
  dueDate: string | null;
  sprintId: string | null;
  storyPoints: number | null;
  checklist: string[];
}

export interface PlannedTasksRequest {
  planId: string;
  columnId: string;
  tasks: PlannedTaskInput[];
  proposed: number;
  edited: number;
}

export interface CreatedPlanTask {
  id: string;
  key: string;
  title: string;
}

export interface PlannedTasksResult {
  /** The tasks existed already. */
  replayed: boolean;
  tasks: CreatedPlanTask[];
}
