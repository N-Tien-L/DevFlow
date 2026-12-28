import { createContext, createElement, useContext, useState, type ReactNode } from "react";
import type { Task } from "@/fixtures";
import { useGallery } from "@/gallery";
import { useIdentity } from "../identity/contract";
import { roleOf } from "../workspace/model";
import { fixture, mutate, type Action, type Criteria, type State, type Work } from "./model";
import { seedPlanning, validateScheduleUpdate, type PlanningState } from "./planning";
import { seedCustomFields, type CustomFieldsState } from "./customFields";
import { seedAutomation, type AutomationState } from "./automation";
import {
  applyTaskUpdateWithVersion,
  applyUndo,
  archiveOrRestoreTasks,
  deleteTaskPermanently,
  normalizeAssigneeIds,
  reconcileRealtimeEvent,
  seedTaskOps,
  validateTaskDraft,
  type RealtimeEvent,
  type TaskDraft,
  type TaskOpsState,
  type UndoEntry,
} from "./taskOps";
import { computeBlockedCounts, seedLabelsDeps, type LabelsDepsState } from "./labelsDeps";
import { seedDiscussion, type DiscussionState } from "./discussion";

const asOf = "2026-12-22";
type TaskFields = Partial<Pick<Work, "columnId" | "type" | "points" | "blocked" | "archived">>;

function useBoardWorkState() {
  const identity = useIdentity();
  const { tasks, setTasks, settings } = useGallery();
  const [seed] = useState(() => fixture(identity.workspaces, tasks, asOf));
  const [otherTasks, setOtherTasks] = useState(() => seed.tasks.filter(task => task.boardId !== "platform"));
  const [data, setData] = useState(() => ({
    boards: seed.boards, activity: seed.activity, receipts: seed.receipts,
  }));
  const [planning, setPlanning] = useState<PlanningState>(() => seedPlanning(seed));
  const [customFields, setCustomFields] = useState<CustomFieldsState>(() => seedCustomFields(seed));
  const [automation, setAutomation] = useState<AutomationState>(() => seedAutomation(seed));
  const [taskOps, setTaskOps] = useState<TaskOpsState>(() => seedTaskOps(seed));
  const [labelsDeps, setLabelsDeps] = useState<LabelsDepsState>(() => seedLabelsDeps(seed));
  const [discussion, setDiscussion] = useState<DiscussionState>(() => seedDiscussion(seed));
  const [filters, setFilters] = useState<Record<string, Criteria>>({});
  const [simulateNextError, setSimulateNextError] = useState<string | null>(null);
  const [partialColumnLoad, setPartialColumnLoad] = useState(false);
  const workspaces = identity.workspaces.map(space => ({
    id: space.id, name: space.name, role: roleOf(space), defaultBoardId: space.access?.defaultBoardId ?? null,
  }));
  const boards = data.boards.filter(board => identity.workspaces.some(space =>
    space.id === board.workspaceId && space.boards.some(item => item.id === board.id)));
  const platform = tasks.map((task: Task & TaskFields, index): Work => ({
    ...task,
    boardId: "platform",
    columnId: task.columnId ?? task.column,
    type: task.type ?? seed.tasks.find(item => item.id === task.id)?.type ?? "TASK",
    points: task.points ?? 1 + index % 5,
    blocked: task.blocked ?? index % 7 === 3,
    archived: task.archived || settings["archived-" + task.id] === "yes",
  }));
  const state: State = {
    ...data, boards, workspaces, date: asOf,
    tasks: [...platform, ...otherTasks.map(task => settings["archived-" + task.id] === "yes" ? { ...task, archived: true } : task)],
  };

  function apply(boardId: string, action: Action) {
    const next = mutate(state, boardId, action);
    if (next === state) return next;
    setData({ boards: next.boards, receipts: next.receipts, activity: next.activity });
    if (action.kind === "bulk" || action.kind === "realtime" || action.kind === "delete") {
      if (boardId === "platform") setTasks(next.tasks.filter(task => task.boardId === boardId));
      else setOtherTasks(next.tasks.filter(task => task.boardId !== "platform"));
    }
    if (action.kind === "edit" || action.kind === "archive" || action.kind === "delete") {
      const original = boards.find(board => board.id === boardId)!;
      const replacement = next.boards.find(board => board.id === boardId);
      const workspace = next.workspaces.find(space => space.id === original.workspaceId)!;
      identity.setWorkspaces(previous => previous.map(space => space.id !== workspace.id ? space : {
        ...space,
        boards: space.boards.flatMap(item => item.id !== boardId ? [item] : replacement ?
          [{ ...item, name: replacement.name, description: replacement.description, archived: replacement.archived }] : []),
        access: space.access && { ...space.access, defaultBoardId: workspace.defaultBoardId },
      }));
    }
    return next;
  }

  function updateTasks(boardId: string, next: Work[]) {
    if (!boards.some(board => board.id === boardId && !board.archived &&
      workspaces.some(space => space.id === board.workspaceId && space.role))) return;
    if (boardId === "platform") setTasks(next);
    else setOtherTasks(previous => [...previous.filter(task => task.boardId !== boardId), ...next]);
  }

  function addTask(boardId: string, task: Work) {
    const board = boards.find(item => item.id === boardId);
    const workspace = workspaces.find(space => space.id === board?.workspaceId);
    if (!board || !workspace?.role) throw new Error("NOT_FOUND");
    if (board.archived) throw new Error("BOARD_ARCHIVED");
    const boardTasks = state.tasks.filter(item => item.boardId === boardId);
    updateTasks(boardId, [task, ...boardTasks]);
    setPlanning(prev => ({
      ...prev,
      version: prev.version + 1,
      backlogOrder: {
        ...prev.backlogOrder,
        [boardId]: [task.id, ...(prev.backlogOrder[boardId] ?? []).filter(id => id !== task.id)],
      },
    }));
    setData(prev => ({
      ...prev,
      activity: [{ boardId, action: "created", taskId: task.id, date: asOf }, ...prev.activity],
    }));
  }

  function nextTaskId() {
    const maxNum = Math.max(200, ...state.tasks.map(task => Number(task.id.slice(2)) || 0));
    return "T-" + (maxNum + 1);
  }

  function updateSchedule(boardId: string, taskId: string, start: string, due: string | null) {
    const validated = validateScheduleUpdate(state, boardId, taskId, start, due);
    const boardTasks = state.tasks.filter(task => task.boardId === boardId);
    updateTasks(boardId, boardTasks.map(task =>
      task.id === taskId ? { ...task, start: validated.start, due: validated.due } : task,
    ));
    setData(prev => ({
      ...prev,
      activity: [{ boardId, action: "realtime", taskId, date: asOf }, ...prev.activity],
    }));
    return validated;
  }

  function createFullTask(boardId: string, draft: TaskDraft, labelIds: string[] = []): string {
    const valid = validateTaskDraft(state, boardId, draft);
    if (!valid.ok) throw new Error(valid.code);
    const board = boards.find(b => b.id === boardId)!;
    const col = board.columns.find(c => c.id === draft.columnId)!;
    const legacyCol = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[col.status] as Task["column"];
    const id = nextTaskId();
    const cleanTitle = draft.title.normalize("NFC").trim();
    const firstLabel = labelIds.length ? labelsDeps.labels.find(l => l.id === labelIds[0])?.name : undefined;
    const normalizedAssignees = normalizeAssigneeIds(draft.assigneeIds, draft.owner);
    const task: Work = {
      id,
      title: cleanTitle,
      en: cleanTitle,
      boardId,
      column: legacyCol,
      columnId: draft.columnId,
      owner: normalizedAssignees[0] ?? "",
      assigneeIds: normalizedAssignees,
      tag: firstLabel ?? "board",
      start: draft.start || asOf,
      due: draft.due,
      priority: draft.priority,
      type: draft.type,
      points: draft.points,
      blocked: false,
      archived: false,
    };
    addTask(boardId, task);
    setTaskOps(prev => ({
      ...prev,
      versions: { ...prev.versions, [id]: 1 },
      descriptions: { ...prev.descriptions, [id]: draft.description },
    }));
    if (labelIds.length) {
      setLabelsDeps(prev => ({
        ...prev,
        taskLabels: { ...prev.taskLabels, [id]: [...new Set(labelIds)] },
      }));
    }
    return id;
  }

  function saveTaskVersioned(boardId: string, taskId: string, expectedEtag: string, draft: TaskDraft) {
    if (simulateNextError === "NETWORK") {
      setSimulateNextError(null);
      throw new Error("NETWORK_ERROR");
    }
    const result = applyTaskUpdateWithVersion(state, taskOps, boardId, taskId, expectedEtag, draft);
    const updatedBoardTasks = result.state.tasks.filter(t => t.boardId === boardId);
    updateTasks(boardId, updatedBoardTasks);
    setTaskOps(result.ops);
    return result;
  }

  function archiveTasks(boardId: string, taskIds: string[], archived: boolean): UndoEntry {
    const result = archiveOrRestoreTasks(state, taskOps, boardId, taskIds, archived);
    updateTasks(boardId, result.state.tasks.filter(t => t.boardId === boardId));
    setTaskOps(result.ops);
    setData(prev => ({
      ...prev,
      activity: [{ boardId, action: archived ? "archived" : "restored", taskId: taskIds[0], date: asOf }, ...prev.activity],
    }));
    return result.undo;
  }

  function removeTaskPermanently(boardId: string, taskId: string) {
    const result = deleteTaskPermanently(state, taskOps, boardId, taskId);
    updateTasks(boardId, result.state.tasks.filter(t => t.boardId === boardId));
    setTaskOps(result.ops);
    setLabelsDeps(prev => {
      const nextTaskLabels = { ...prev.taskLabels };
      delete nextTaskLabels[taskId];
      return {
        ...prev,
        taskLabels: nextTaskLabels,
        dependencies: prev.dependencies.filter(e => e.blockerId !== taskId && e.blockedId !== taskId),
      };
    });
  }

  function runUndo(entry: UndoEntry) {
    const result = applyUndo(state, taskOps, entry);
    updateTasks(entry.boardId, result.state.tasks.filter(t => t.boardId === entry.boardId));
    setTaskOps(result.ops);
    return result;
  }

  function pushRealtimeEvent(boardId: string, event: RealtimeEvent) {
    const res = reconcileRealtimeEvent(state, taskOps, boardId, event);
    if (res.applied) {
      updateTasks(boardId, res.state.tasks.filter(t => t.boardId === boardId));
      setTaskOps(res.ops);
    }
    return res;
  }

  function getBlockedMap(boardId: string) {
    return computeBlockedCounts(state, labelsDeps, boardId);
  }

  return {
    state, apply, updateTasks, addTask, nextTaskId, updateSchedule,
    createFullTask, saveTaskVersioned, archiveTasks, removeTaskPermanently, runUndo, pushRealtimeEvent, getBlockedMap,
    planning, setPlanning,
    customFields, setCustomFields,
    automation, setAutomation,
    taskOps, setTaskOps,
    labelsDeps, setLabelsDeps,
    discussion, setDiscussion,
    simulateNextError, setSimulateNextError,
    partialColumnLoad, setPartialColumnLoad,
    filters,
    setCriteria: (boardId: string, criteria: Criteria) => setFilters(previous => ({ ...previous, [boardId]: criteria })),
  };
}

export type BoardWork = ReturnType<typeof useBoardWorkState>;
const BoardWorkContext = createContext<BoardWork | null>(null);

export function BoardWorkProvider({ children }: { children: ReactNode }) {
  return createElement(BoardWorkContext.Provider, { value: useBoardWorkState() }, children);
}

export function useBoardWork() {
  const value = useContext(BoardWorkContext);
  if (!value) throw new Error("Missing board work provider");
  return value;
}

export function useOptionalBoardWork() {
  return useContext(BoardWorkContext);
}
