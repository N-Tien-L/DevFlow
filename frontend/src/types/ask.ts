/** Mirrors io.devflow.ai.api: ProjectFilter, ProjectQuestionRequest, ProjectAnswer, ProjectHome, ProjectExplanation. */

import type { RiskReason, RiskSeverity } from './risk';

export interface ProjectFilter {
  /** User id or 'none'. */
  assignee?: string;
  status?: 'OPEN' | 'TODO' | 'IN_PROGRESS' | 'IN_REVIEW' | 'DONE';
  priority?: 'URGENT' | 'HIGH_UP' | 'MEDIUM' | 'LOW';
  due?: 'OVERDUE' | 'TODAY' | 'SOON' | 'THIS_WEEK' | 'NONE';
  /** Sprint id or 'none'. */
  sprint?: string;
  code?: 'CI_FAILED' | 'PR_OPEN';
  blocked?: 'YES';
  completed?: 'LAST_7_DAYS';
  label?: string;
  text?: string;
}

export type FilterField = keyof ProjectFilter;

export interface ProjectQuestionRequest {
  workspaceId: string;
  boardId?: string;
  question?: string;
  filter?: ProjectFilter;
  previous?: ProjectFilter;
  timeZone?: string;
  language?: 'en' | 'vi';
}

export type TaskStatusCategory = 'TODO' | 'IN_PROGRESS' | 'IN_REVIEW' | 'DONE';

export interface AnswerTask {
  id: string;
  key?: string;
  title: string;
  boardId: string;
  boardName?: string;
  status: TaskStatusCategory;
  assignees: string[];
  /** People who still have the task but whose name is no longer known here. */
  formerAssignees: number;
  dueAt?: string;
  overdue: boolean;
  priority: 'LOW' | 'MEDIUM' | 'HIGH' | 'URGENT';
  points?: number;
  sprintName?: string;
  prNumber?: number;
  prStatus?: string;
  ciStatus?: string;
  blockedBy: string[];
}

export interface NamedChoice {
  id: string;
  name: string;
  /** The caller, or the active sprint. */
  current: boolean;
}

export interface AnswerList {
  filter: ProjectFilter;
  changed: FilterField[];
  total: number;
  overdue: number;
  /** At most 50, the earliest due first. */
  tasks: AnswerTask[];
  drops: { field: FilterField; total: number }[];
  choices: { people: NamedChoice[]; sprints: NamedChoice[]; labels: string[] };
}

export interface ProjectChange {
  kind: 'CREATED' | 'MOVED' | 'COMPLETED' | 'REOPENED' | 'DUE_CHANGED' | 'BLOCKED' | 'CI_FAILED';
  taskId: string;
  boardId: string;
  key?: string;
  title: string;
  status?: TaskStatusCategory;
  detail?: string;
  at: string;
}

export interface SprintFigures {
  sprintId: string;
  sprintName: string;
  unit: 'POINTS' | 'TASKS';
  total: number;
  done: number;
  doneLast7Days: number;
  endDate?: string;
  daysLeft?: number;
  atRisk: AnswerTask[];
}

export interface ProjectAnswer {
  kind: 'LIST' | 'CHANGES' | 'JUDGEMENT' | 'CHOICE' | 'MISSING' | 'UNKNOWN' | 'CHAT' | 'GREETING' | 'PLAN';
  gitKnown: boolean;
  list?: AnswerList;
  changes?: { completed: number; ciFailed: number; items: ProjectChange[]; more: boolean };
  figures?: SprintFigures;
  options?: { label: string; filter: ProjectFilter }[];
  missing?: 'REVIEWERS' | 'SPRINT' | 'PERSON';
  notUnderstood?: string;
  ai: { state: 'NOT_USED' | 'USED' | 'LIMITED' | 'UNAVAILABLE'; retryAfterSeconds?: number };
}

export interface AtRiskTask {
  id: string;
  key?: string;
  title: string;
  boardId: string;
  severity: RiskSeverity;
  reasons: RiskReason[];
}

export interface ProjectHome {
  gitKnown: boolean;
  overdue: number;
  ciFailing: number;
  blocked: number;
  unassigned: number;
  atRisk: number;
  atRiskTasks: AtRiskTask[];
  changes: ProjectChange[];
}

export interface ProjectExplanation {
  text: string;
  taskKeys: string[];
}

export interface AiFeatures {
  projectAsk: boolean;
  taskHelp: boolean;
  planning: boolean;
  riskLabels: boolean;
}
