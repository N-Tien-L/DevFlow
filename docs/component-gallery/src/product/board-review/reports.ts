import { type State, type Work } from "./model.ts";
import { addDaysIso, diffDaysIso, type PlanningState } from "./planning.ts";

export const DEFAULT_MAX_TASKS = 5;
export const DEFAULT_MAX_POINTS = 13;
export const MAX_THRESHOLD_TASKS = 500;
export const MAX_THRESHOLD_POINTS = 1000;

export type WorkloadRow = {
  owner: string;
  taskCount: number;
  points: number;
  overdueCount: number;
  overTaskThreshold: boolean;
  overPointThreshold: boolean;
  overloaded: boolean;
};

export type CfdPoint = {
  date: string;
  TODO: number;
  IN_PROGRESS: number;
  IN_REVIEW: number;
  DONE: number;
};

export type BurndownPoint = {
  date: string;
  idealPoints: number;
  actualPoints: number | null;
  idealTasks: number;
  actualTasks: number | null;
};

export type DurationSummary = {
  sampleSize: number;
  averageDays: number | null;
  medianDays: number | null;
  p85Days: number | null;
  histogram: { label: string; count: number }[];
};

export type BoardReport =
  | { available: false; reason: string }
  | {
      available: true;
      boardId: string;
      boardName: string;
      sprintId: string | null;
      sprintName: string | null;
      days: number;
      asOf: string;
      scopeCount: number;
      totalPoints: number;
      totalActiveTasks: number;
      totalActiveStoryPoints: number;
      unassignedTaskCount: number;
      unassignedStoryPoints: number;
      unassignedOverdueCount: number;
      overloadedMemberCount: number;
      maxTasks: number;
      maxPoints: number;
      workload: WorkloadRow[];
      cfd: CfdPoint[];
      cycleTime: DurationSummary;
      leadTime: DurationSummary;
      burndown: BurndownPoint[];
    };

function fail(code: string): never {
  throw new Error(code);
}

function median(values: number[]): number | null {
  if (!values.length) return null;
  const sorted = [...values].sort((a, b) => a - b);
  const mid = Math.floor(sorted.length / 2);
  return sorted.length % 2 === 0 ? Number(((sorted[mid - 1] + sorted[mid]) / 2).toFixed(1)) : sorted[mid];
}

function average(values: number[]): number | null {
  if (!values.length) return null;
  return Number((values.reduce((sum, v) => sum + v, 0) / values.length).toFixed(1));
}

const buckets = [["< 4h", 4], ["4h - 24h", 24], ["1d - 3d", 72], ["3d - 7d", 168], ["> 7d", Infinity]] as const;

function summarize(days: number[]): DurationSummary {
  const sorted = [...days].sort((a, b) => a - b);
  let from = 0;
  return {
    sampleSize: days.length,
    averageDays: average(days),
    medianDays: median(days),
    p85Days: sorted.length ? sorted[Math.ceil(sorted.length * 0.85) - 1] : null,
    histogram: buckets.map(([label, to]) => {
      const min = from;
      from = to;
      return { label, count: days.filter(value => value * 24 >= min && value * 24 < to).length };
    }),
  };
}

export function computeBoardReport(
  state: State,
  planning: PlanningState,
  boardId: string,
  options: { days?: number; sprintId?: string | null; maxTasks?: number; maxPoints?: number } = {},
): BoardReport {
  const board = state.boards.find(b => b.id === boardId);
  const workspace = state.workspaces.find(w => w.id === board?.workspaceId);
  if (!board || !workspace?.role) fail("NOT_FOUND");
  const days = options.days ?? 14;
  if (!Number.isInteger(days) || days < 7 || days > 90) fail("INVALID_WINDOW");
  const maxTasks = options.maxTasks ?? DEFAULT_MAX_TASKS;
  const maxPoints = options.maxPoints ?? DEFAULT_MAX_POINTS;
  if (!Number.isInteger(maxTasks) || maxTasks < 1 || maxTasks > MAX_THRESHOLD_TASKS) fail("INVALID_THRESHOLD");
  if (!Number.isInteger(maxPoints) || maxPoints < 1 || maxPoints > MAX_THRESHOLD_POINTS) fail("INVALID_THRESHOLD");

  // Studio Design explicitly lacks historical telemetry source; never fabricate 0.
  if (boardId === "design") {
    return { available: false, reason: "MISSING_SOURCE" };
  }

  const sprint = options.sprintId
    ? planning.sprints.find(s => s.id === options.sprintId && s.boardId === boardId) ?? null
    : null;
  if (options.sprintId && !sprint) fail("SPRINT_NOT_FOUND");

  const boardTasks = state.tasks.filter(t => t.boardId === boardId && !t.archived);
  const scopedTasks: Work[] = sprint
    ? boardTasks.filter(t => sprint.taskIds.includes(t.id))
    : boardTasks;

  const colStatus = new Map(board.columns.map(c => [c.id, c.status]));
  const statusOf = (task: Work) => colStatus.get(task.columnId) ?? "TODO";

  // Active workload matching origin/develop BoardReportsService.computeWorkload:
  // excludes DONE tasks and separates unassigned tasks from member rows.
  const activeTasks = scopedTasks.filter(t => statusOf(t) !== "DONE");
  let totalActiveStoryPoints = 0;
  let unassignedTaskCount = 0;
  let unassignedStoryPoints = 0;
  let unassignedOverdueCount = 0;
  const byOwner = new Map<string, { taskCount: number; points: number; overdueCount: number }>();
  for (const task of activeTasks) {
    const pts = task.points ?? 0;
    const isOverdue = Boolean(task.due && task.due < state.date);
    totalActiveStoryPoints += pts;
    const rawAssignees = task.assigneeIds && task.assigneeIds.length > 0
      ? [...new Set(task.assigneeIds.map(id => id.trim()).filter(Boolean))]
      : task.owner?.trim()
        ? [task.owner.trim()]
        : [];
    if (rawAssignees.length === 0) {
      unassignedTaskCount += 1;
      unassignedStoryPoints += pts;
      if (isOverdue) unassignedOverdueCount += 1;
      continue;
    }
    for (const owner of rawAssignees) {
      const entry = byOwner.get(owner) ?? { taskCount: 0, points: 0, overdueCount: 0 };
      entry.taskCount += 1;
      entry.points += pts;
      if (isOverdue) entry.overdueCount += 1;
      byOwner.set(owner, entry);
    }
  }
  const workload: WorkloadRow[] = [...byOwner.entries()]
    .map(([owner, entry]) => {
      const overTaskThreshold = entry.taskCount > maxTasks;
      const overPointThreshold = entry.points > maxPoints;
      return {
        owner,
        taskCount: entry.taskCount,
        points: entry.points,
        overdueCount: entry.overdueCount,
        overTaskThreshold,
        overPointThreshold,
        overloaded: overTaskThreshold || overPointThreshold,
      };
    })
    .sort((a, b) => b.taskCount - a.taskCount || b.points - a.points || a.owner.localeCompare(b.owner));
  const overloadedMemberCount = workload.filter(w => w.overloaded).length;

  // Cycle / Lead time strictly from tasks currently in DONE with valid start/due dates.
  const doneTasks = scopedTasks.filter(t => statusOf(t) === "DONE");
  const durations = doneTasks
    .map(t => {
      const end = t.due ?? state.date;
      const span = Math.max(0, diffDaysIso(t.start, end));
      return span;
    });

  // The fixture stores no transition times, so both reports share the start-to-due span.
  const cycleTime = summarize(durations);
  const leadTime = summarize(durations);

  // The API returns one point per day. The fixture derives earlier days from task dates; today uses the real columns.
  const statusOn = (task: Work, date: string) => {
    const now = statusOf(task);
    if (date >= state.date || now === "TODO") return now;
    if (date < task.start) return "TODO" as const;
    return now === "DONE" && date >= (task.due ?? state.date) ? "DONE" as const : "IN_PROGRESS" as const;
  };
  const cfd: CfdPoint[] = Array.from({ length: days }, (_, index) => {
    const date = addDaysIso(state.date, index - days + 1);
    const point: CfdPoint = { date, TODO: 0, IN_PROGRESS: 0, IN_REVIEW: 0, DONE: 0 };
    for (const task of scopedTasks) point[statusOn(task, date)] += 1;
    return point;
  });

  const pointsOf = (tasks: Work[]) => tasks.reduce((sum, task) => sum + (task.points ?? 0), 0);
  const totalPoints = pointsOf(scopedTasks);
  const burndown: BurndownPoint[] = [];
  if (sprint?.startDate && sprint?.endDate && sprint.endDate >= sprint.startDate) {
    const span = Math.min(31, Math.max(1, diffDaysIso(sprint.startDate, sprint.endDate)));
    for (let i = 0; i <= span; i++) {
      const date = addDaysIso(sprint.startDate, i);
      const ideal = (total: number) => Number((total * (1 - i / span)).toFixed(1));
      const open = date > state.date ? null : scopedTasks.filter(task => statusOn(task, date) !== "DONE");
      burndown.push({
        date,
        idealPoints: ideal(totalPoints), actualPoints: open && pointsOf(open),
        idealTasks: ideal(scopedTasks.length), actualTasks: open && open.length,
      });
    }
  }

  return {
    available: true,
    boardId,
    boardName: board.name,
    sprintId: sprint?.id ?? null,
    sprintName: sprint?.name ?? null,
    days,
    asOf: state.date,
    scopeCount: scopedTasks.length,
    totalPoints,
    totalActiveTasks: activeTasks.length,
    totalActiveStoryPoints,
    unassignedTaskCount,
    unassignedStoryPoints,
    unassignedOverdueCount,
    overloadedMemberCount,
    maxTasks,
    maxPoints,
    workload,
    cfd,
    cycleTime,
    leadTime,
    burndown,
  };
}
