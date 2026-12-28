import type { Task } from "@/fixtures";
import type { Scope } from "../contract";

export const mobileTask: Task = {
  id: "T-301", title: "Kiểm tra thông báo trên điện thoại", en: "Check notifications on mobile",
  column: "backlog", tag: "mobile", owner: "TL", priority: "medium", start: "2026-12-22", due: null,
};

export function taskIdMatches(key: string, value: string) {
  const number = /^T-(\d+)$/.exec(key)?.[1];
  return key === value || (number !== undefined && number.length <= 12
    && value.toLowerCase() === "00000000-0000-4000-8000-" + number.padStart(12, "0"));
}

export function searchTasks(scope: Scope, tasks: Task[], settings: Record<string, string>, query: string, scoped = false) {
  const candidates: { task: Task; scope: Scope }[] = scoped ? tasks.flatMap<{ task: Task; scope: Scope }>(task => {
    const boardId = (task as Task & { boardId?: string }).boardId;
    if (scope === "studio") return boardId === "design" ? [{ task, scope: "studio" as const }] : [];
    return boardId === "design" ? [] : [{ task, scope: boardId === "mobile" ? "mobile" as const : "core" as const }];
  }) : scope === "studio" ? [] : [
    ...tasks.map(task => ({ task, scope: "core" as const })),
    { task: mobileTask, scope: "mobile" },
  ];
  const words = query.trim().toLowerCase().split(/\s+/);
  return candidates.filter(({ task, scope: board }) => {
    if (settings["archived-" + task.id] === "yes") return false;
    const haystack = [task.id, task.title, task.en, board === "core" ? "Platform" : "Mobile"].join(" ").toLowerCase();
    return taskIdMatches(task.id, query) || words.every(word => haystack.includes(word));
  });
}
