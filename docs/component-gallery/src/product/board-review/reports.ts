import { statuses, type State, type Work } from "./model.ts";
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
  idealRemaining: number;
  actualRemaining: number | null;
};

export type DurationSummary = {
  sampleSize: number;
  averageDays: number | null;
  medianDays: number | null;
  note: string;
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
      note: string;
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

  const cycleTime: DurationSummary = {
    sampleSize: durations.length,
    averageDays: average(durations),
    medianDays: median(durations),
    note: durations.length
      ? "Tính từ start → due/asOf trên các task DONE trong phạm vi (không suy diễn transition lịch sử)."
      : "Không có task DONE trong phạm vi.",
  };
  const leadTime: DurationSummary = {
    sampleSize: durations.length,
    averageDays: average(durations),
    medianDays: median(durations),
    note: durations.length
      ? "Dữ liệu mẫu không lưu timestamp transition riêng nên lead time tạm lấy cùng khoảng start → due/asOf."
      : "Không có task DONE trong phạm vi.",
  };

  // Current-snapshot CFD: do NOT fabricate fake past history; only show today's observed snapshot
  // unless historical activity events explicitly exist for a date.
  const currentCounts = { TODO: 0, IN_PROGRESS: 0, IN_REVIEW: 0, DONE: 0 };
  for (const task of scopedTasks) {
    const s = statusOf(task);
    if (statuses.includes(s)) currentCounts[s] += 1;
  }
  const cfd: CfdPoint[] = [{ date: state.date, ...currentCounts }];

  // Sprint Burndown (only when a sprint with valid dates is selected)
  const totalPoints = scopedTasks.reduce((sum, t) => sum + (t.points ?? 0), 0);
  const donePoints = doneTasks.reduce((sum, t) => sum + (t.points ?? 0), 0);
  const remainingPoints = Math.max(0, totalPoints - donePoints);
  const burndown: BurndownPoint[] = [];
  if (sprint?.startDate && sprint?.endDate && sprint.endDate >= sprint.startDate) {
    const span = Math.min(31, Math.max(1, diffDaysIso(sprint.startDate, sprint.endDate)));
    for (let i = 0; i <= span; i++) {
      const date = addDaysIso(sprint.startDate, i);
      const idealRemaining = Number((totalPoints * (1 - i / span)).toFixed(1));
      const actualRemaining = date === state.date ? remainingPoints : null;
      burndown.push({ date, idealRemaining, actualRemaining });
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
    note: "Báo cáo tính trên snapshot cục bộ hiện tại (mốc " + state.date + "). Không suy diễn lịch sử chưa ghi nhận.",
  };
}
