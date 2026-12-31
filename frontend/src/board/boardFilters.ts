import type { BoardFilterCriteria, TaskIssueType, TaskListItem, TaskPriority } from '../types/board';
import { resolveTaskAssigneeIds } from './boardValidation';

export type DueFilter = '' | 'OVERDUE' | 'TODAY' | 'THIS_WEEK';

export interface BoardFilterState {
  /** Free text matched against the task key and title. */
  text: string;
  /** '' for any assignee, 'unassigned' for cards without one, otherwise a workspace member id. */
  assigneeId: string;
  priority: '' | TaskPriority;
  /** A card matches when it carries at least one of the selected labels. */
  labelIds: readonly string[];
  due: DueFilter;
  /** Optional issue type filter (used by saved filter presets and table/list views). */
  issueType?: '' | TaskIssueType;
  /** Optional blocked-only filter. */
  blockedOnly?: boolean;
  /** Only these tasks, from "Filter the board by this result". Never part of a saved preset. */
  onlyTaskIds?: readonly string[] | null;
}

export const EMPTY_BOARD_FILTERS: BoardFilterState = {
  text: '',
  assigneeId: '',
  priority: '',
  labelIds: [],
  due: '',
  issueType: '',
  blockedOnly: false,
};

/** Local midnight for the browser's calendar, so DST boundaries stay correct. */
export function startOfLocalDay(now: Date): Date {
  return new Date(now.getFullYear(), now.getMonth(), now.getDate());
}

export function addLocalDays(day: Date, days: number): Date {
  const next = new Date(day.getFullYear(), day.getMonth(), day.getDate());
  next.setDate(next.getDate() + days);
  return next;
}

/** Monday 00:00 of the browser's current week. */
export function startOfLocalWeek(now: Date): Date {
  const today = startOfLocalDay(now);
  const offsetFromMonday = (today.getDay() + 6) % 7;
  return addLocalDays(today, -offsetFromMonday);
}

function matchesDue(task: TaskListItem, due: DueFilter, now: Date): boolean {
  if (!due) return true;
  if (!task.dueDate) return false;
  const timestamp = Date.parse(task.dueDate);
  if (Number.isNaN(timestamp)) return false;
  const today = startOfLocalDay(now).getTime();
  const tomorrow = addLocalDays(new Date(today), 1).getTime();
  switch (due) {
    case 'OVERDUE':
      return task.statusCategory !== 'DONE' && timestamp < today;
    case 'TODAY':
      return timestamp >= today && timestamp < tomorrow;
    case 'THIS_WEEK': {
      const weekStart = startOfLocalWeek(now).getTime();
      const weekEnd = addLocalDays(new Date(weekStart), 7).getTime();
      return timestamp >= weekStart && timestamp < weekEnd;
    }
    default:
      return true;
  }
}

function matchesLabels(task: TaskListItem, labelIds: readonly string[]): boolean {
  if (labelIds.length === 0) return true;
  const taskLabelIds = new Set((task.labels ?? []).map((label) => label.id));
  return labelIds.some((labelId) => taskLabelIds.has(labelId));
}

/** Shared predicate for the text, assignee, priority, label, due-date, issue-type and blocked filters. */
export function matchesBoardFilters(task: TaskListItem, filters: BoardFilterState, now: Date = new Date()): boolean {
  if (task.archived) return false;
  if (filters.onlyTaskIds && !filters.onlyTaskIds.includes(task.id)) return false;
  const term = filters.text.trim().toLocaleLowerCase();
  if (term && !task.title.toLocaleLowerCase().includes(term)
    && !task.taskKey.toLocaleLowerCase().includes(term)
    && !(task.labels ?? []).some((label) => label.name.toLocaleLowerCase().includes(term))) {
    return false;
  }
  const taskAssignees = resolveTaskAssigneeIds(task);
  if (filters.assigneeId === 'unassigned') {
    if (taskAssignees.length > 0) return false;
  } else if (filters.assigneeId && !taskAssignees.includes(filters.assigneeId)) {
    return false;
  }
  if (filters.priority && task.priority !== filters.priority) return false;
  if (filters.issueType && (task.issueType ?? 'TASK') !== filters.issueType) return false;
  if (filters.blockedOnly && !(task.blocked || (task.blockedByCount ?? 0) > 0)) return false;
  if (!matchesLabels(task, filters.labelIds)) return false;
  return matchesDue(task, filters.due, now);
}

/** Filters without reordering: "any selected label" and AND across filter types. */
export function filterBoardTasks<T extends TaskListItem>(
  tasks: T[],
  filters: BoardFilterState,
  now: Date = new Date(),
): T[] {
  return tasks.filter((task) => matchesBoardFilters(task, filters, now));
}

export function activeFilterCount(filters: BoardFilterState): number {
  return (filters.text.trim() ? 1 : 0)
    + (filters.assigneeId ? 1 : 0)
    + (filters.priority ? 1 : 0)
    + (filters.labelIds.length > 0 ? 1 : 0)
    + (filters.due ? 1 : 0)
    + (filters.issueType ? 1 : 0)
    + (filters.blockedOnly ? 1 : 0)
    + (filters.onlyTaskIds ? 1 : 0);
}

export function filterStateToCriteria(filters: BoardFilterState): BoardFilterCriteria {
  const trimmedText = filters.text.trim();
  return {
    text: trimmedText.length > 0 ? trimmedText : null,
    assigneeId: filters.assigneeId ? filters.assigneeId : null,
    priority: filters.priority ? filters.priority : null,
    labelIds: [...new Set(filters.labelIds)],
    due: filters.due ? filters.due : null,
    issueType: filters.issueType ? filters.issueType : null,
    blockedOnly: filters.blockedOnly ? true : null,
  };
}

export function criteriaToFilterState(
  criteria: BoardFilterCriteria,
  validLabelIds?: ReadonlySet<string>,
): BoardFilterState {
  const rawLabels = Array.isArray(criteria.labelIds) ? criteria.labelIds : [];
  const labelIds = validLabelIds
    ? rawLabels.filter((id) => validLabelIds.has(id))
    : [...rawLabels];
  return {
    text: criteria.text ?? '',
    assigneeId: criteria.assigneeId ?? '',
    priority: criteria.priority ?? '',
    labelIds: [...new Set(labelIds)],
    due: criteria.due ?? '',
    issueType: criteria.issueType ?? '',
    blockedOnly: Boolean(criteria.blockedOnly),
  };
}

export function areFilterStatesEqual(left: BoardFilterState, right: BoardFilterState): boolean {
  const leftLabels = [...new Set(left.labelIds)].sort();
  const rightLabels = [...new Set(right.labelIds)].sort();
  if (leftLabels.length !== rightLabels.length) return false;
  for (let i = 0; i < leftLabels.length; i += 1) {
    if (leftLabels[i] !== rightLabels[i]) return false;
  }
  return left.text.trim() === right.text.trim()
    && left.assigneeId === right.assigneeId
    && left.priority === right.priority
    && left.due === right.due
    && (left.issueType ?? '') === (right.issueType ?? '')
    && Boolean(left.blockedOnly) === Boolean(right.blockedOnly);
}
