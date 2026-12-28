import { useId, useRef, useState } from "react";
import { ArrowDown, ArrowUp, CheckCircle2, Play, Plus, RefreshCw } from "lucide-react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { ErrorText } from "../errors";
import { sprintStatusLabels } from "./automationLabels";
import {
  assignTasksToSprint, completeSprint, createSprint, getBoardBacklog,
  removeTaskFromSprint, reorderBacklog, startSprint, updateSprint, type Sprint,
} from "./planning";
import { Choice, Field } from "./Review";
import type { BoardWork } from "./session";

export function SprintsPage({ work, boardId, openTask }: {
  work: BoardWork;
  boardId: string;
  openTask: (id: string) => void;
}) {
  const { t, title } = useGallery();
  const board = work.state.boards.find(item => item.id === boardId);
  const idPrefix = useId();
  const seq = useRef(0);
  const [error, setError] = useState("");
  const [creating, setCreating] = useState(false);
  const [newName, setNewName] = useState("");
  const [newGoal, setNewGoal] = useState("");
  const [newStart, setNewStart] = useState(work.state.date);
  const [newEnd, setNewEnd] = useState("2027-01-14");
  const [editing, setEditing] = useState<Sprint | null>(null);
  const [completing, setCompleting] = useState<Sprint | null>(null);
  const [destination, setDestination] = useState<string>("BACKLOG");
  const [assignTarget, setAssignTarget] = useState<Record<string, string>>({});
  const [dragTaskId, setDragTaskId] = useState<string | null>(null);
  const [staleConflict, setStaleConflict] = useState(false);

  if (!board) return null;
  const sprints = work.planning.sprints.filter(s => s.boardId === boardId);
  const activeSprint = sprints.find(s => s.status === "ACTIVE");
  const plannedSprints = sprints.filter(s => s.status === "PLANNED");
  const completedSprints = sprints.filter(s => s.status === "COMPLETED");
  const backlog = getBoardBacklog(work.state, work.planning, boardId);
  const taskById = new Map(work.state.tasks.filter(task => task.boardId === boardId).map(task => [task.id, task]));
  const doneCols = new Set(board.columns.filter(c => c.status === "DONE").map(c => c.id));
  const readOnly = board.archived;

  function run(fn: () => void, successMsg?: string) {
    try {
      fn();
      setError("");
      if (successMsg) toast.success(successMsg);
    } catch (reason) {
      const code = (reason as Error).message;
      setError(code);
      if (code === "CONFLICT") {
        toast.error(t("Dữ liệu sprint đã thay đổi. Đã tải lại bản mới nhất.", "Sprint data changed. Refreshed to latest."));
        setStaleConflict(false);
      }
    }
  }

  const expectedVersion = staleConflict ? work.planning.version - 1 : work.planning.version;

  return (
    <section className="min-w-0 space-y-5" data-sprints-page>
      <header className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-2xl font-bold">{t("Lập kế hoạch sprint", "Sprint planning")}</h2>
          <p className="text-sm text-muted-foreground">
            {board.name} · {t(`Phiên bản v${work.planning.version}`, `Version v${work.planning.version}`)}
            {readOnly && ` · ${t("Chỉ đọc (lưu trữ)", "Read only (archived)")}`}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button size="sm" variant="outline" onClick={() => { setStaleConflict(false); setError(""); toast.info(t("Đã làm mới dữ liệu sprint.", "Sprint data refreshed.")); }}>
            <RefreshCw className="size-4" />{t("Làm mới", "Refresh")}
          </Button>
          {!readOnly && (
            <Button size="sm" onClick={() => setCreating(true)}>
              <Plus className="size-4" />{t("Tạo sprint", "Create sprint")}
            </Button>
          )}
        </div>
      </header>

      {error && <p role="alert" className="rounded-lg border border-destructive/40 bg-destructive/10 px-3 py-2 text-sm text-destructive"><ErrorText code={error}/></p>}

      {!readOnly && (
        <DemoOnly><label className="flex min-h-9 items-center gap-2 text-xs text-muted-foreground">
          <input type="checkbox" className="size-4 accent-primary" checked={staleConflict} onChange={e => setStaleConflict(e.target.checked)} />
          {t("Mô phỏng xung đột phiên bản (CONFLICT) ở thao tác kế tiếp", "Simulate version conflict (CONFLICT) on next action")}
        </label></DemoOnly>
      )}

      {sprints.filter(s => s.status !== "COMPLETED").map(sprint => {
        const sprintTasks = sprint.taskIds.map(id => taskById.get(id)).filter(Boolean) as typeof backlog;
        const doneCount = sprintTasks.filter(task => doneCols.has(task.columnId)).length;
        return (
          <section key={sprint.id} className="space-y-3 rounded-xl border bg-card p-4" data-sprint-card={sprint.id}>
            <div className="flex flex-wrap items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="flex flex-wrap items-center gap-2">
                  <h3 className="text-lg font-semibold">{sprint.name}</h3>
                  <Badge variant={sprint.status === "ACTIVE" ? "default" : "secondary"}>{t(...sprintStatusLabels[sprint.status])}</Badge>
                  <span className="text-xs text-muted-foreground tabular-nums">{doneCount}/{sprintTasks.length} {t("hoàn tất", "done")}</span>
                </div>
                {sprint.goal && <p className="mt-1 text-sm text-muted-foreground">{sprint.goal}</p>}
                <p className="mt-0.5 text-xs text-muted-foreground tabular-nums">
                  {sprint.startDate ?? "—"} → {sprint.endDate ?? "—"}
                </p>
              </div>
              {!readOnly && (
                <div className="flex flex-wrap gap-2">
                  <Button size="sm" variant="outline" onClick={() => setEditing(sprint)}>{t("Sửa", "Edit")}</Button>
                  {sprint.status === "PLANNED" && (
                    <Button size="sm" disabled={!!activeSprint} onClick={() => run(() => {
                      work.setPlanning(startSprint(work.state, work.planning, boardId, sprint.id, undefined, expectedVersion));
                    }, t("Đã bắt đầu sprint.", "Sprint started."))}>
                      <Play className="size-3.5" />{t("Bắt đầu", "Start")}
                    </Button>
                  )}
                  {sprint.status === "ACTIVE" && (
                    <Button size="sm" onClick={() => { setCompleting(sprint); setDestination(plannedSprints[0]?.id ?? "BACKLOG"); }}>
                      <CheckCircle2 className="size-3.5" />{t("Hoàn tất", "Complete")}
                    </Button>
                  )}
                </div>
              )}
            </div>
            {sprintTasks.length === 0 ? (
              <p className="rounded-lg bg-muted/40 px-3 py-2 text-sm text-muted-foreground">{t("Chưa có task trong sprint này.", "No tasks assigned to this sprint.")}</p>
            ) : (
              <ul className="divide-y rounded-lg border">
                {sprintTasks.map(task => (
                  <li key={task.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                    <div className="min-w-0">
                      <button type="button" className="text-left font-medium hover:underline" onClick={() => openTask(task.id)}>
                        <span className="mr-2 font-mono text-xs text-muted-foreground">{task.id}</span>{title(task)}
                      </button>
                      <span className="ml-2 text-xs text-muted-foreground">{board?.columns.find(column => column.id === task.columnId)?.name}</span>
                    </div>
                    {!readOnly && (
                      <Button size="sm" variant="ghost" onClick={() => run(() => {
                        work.setPlanning(removeTaskFromSprint(work.state, work.planning, boardId, sprint.id, task.id, expectedVersion));
                      })}>{t("Bỏ khỏi sprint", "Move to backlog")}</Button>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </section>
        );
      })}

      <section className="space-y-3 rounded-xl border bg-card p-4" data-backlog-rank>
        <div className="flex flex-wrap items-center justify-between gap-2">
          <h3 className="text-lg font-semibold">{t("Hàng đợi Backlog", "Backlog queue")}</h3>
          <span className="text-xs text-muted-foreground tabular-nums">{backlog.length} {t("task", "tasks")}</span>
        </div>
        {backlog.length === 0 ? (
          <p className="rounded-lg bg-muted/40 px-3 py-2 text-sm text-muted-foreground">{t("Backlog đang trống.", "Backlog is empty.")}</p>
        ) : (
          <ol className="divide-y rounded-lg border">
            {backlog.map((task, index) => {
              const targetOptions = sprints.filter(s => s.status !== "COMPLETED");
              const chosenSprint = assignTarget[task.id] ?? activeSprint?.id ?? plannedSprints[0]?.id ?? "";
              return (
                <li key={task.id} draggable={!readOnly}
                  onDragStart={() => setDragTaskId(task.id)}
                  onDragOver={e => { if (!readOnly) e.preventDefault(); }}
                  onDrop={() => {
                    if (!dragTaskId || dragTaskId === task.id || readOnly) return;
                    run(() => {
                      work.setPlanning(reorderBacklog(work.state, work.planning, boardId, dragTaskId, index, expectedVersion));
                    });
                    setDragTaskId(null);
                  }}
                  className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                  <div className="flex min-w-0 items-center gap-2">
                    <span className="w-6 text-xs text-muted-foreground tabular-nums">#{index + 1}</span>
                    <button type="button" className="min-w-0 text-left font-medium hover:underline" onClick={() => openTask(task.id)}>
                      <span className="mr-2 font-mono text-xs text-muted-foreground">{task.id}</span>{title(task)}
                    </button>
                  </div>
                  {!readOnly && (
                    <div className="flex flex-wrap items-center gap-1.5">
                      <Button size="icon-sm" variant="outline" disabled={index === 0} aria-label={t("Đưa lên ", "Move up ") + task.id}
                        onClick={() => run(() => {
                          work.setPlanning(reorderBacklog(work.state, work.planning, boardId, task.id, index - 1, expectedVersion));
                        })}><ArrowUp className="size-3.5" /></Button>
                      <Button size="icon-sm" variant="outline" disabled={index === backlog.length - 1} aria-label={t("Đưa xuống ", "Move down ") + task.id}
                        onClick={() => run(() => {
                          work.setPlanning(reorderBacklog(work.state, work.planning, boardId, task.id, index + 1, expectedVersion));
                        })}><ArrowDown className="size-3.5" /></Button>
                      {targetOptions.length > 0 && (
                        <>
                          <select aria-label={t("Chọn sprint cho ", "Select sprint for ") + task.id}
                            className="h-8 rounded-md border bg-background px-2 text-xs"
                            value={chosenSprint}
                            onChange={e => setAssignTarget(prev => ({ ...prev, [task.id]: e.target.value }))}>
                            {targetOptions.map(s => <option key={s.id} value={s.id}>{s.name}</option>)}
                          </select>
                          <Button size="sm" variant="outline" onClick={() => run(() => {
                            work.setPlanning(assignTasksToSprint(work.state, work.planning, boardId, chosenSprint, [task.id], expectedVersion));
                          })}>{t("Thêm", "Add")}</Button>
                        </>
                      )}
                    </div>
                  )}
                </li>
              );
            })}
          </ol>
        )}
      </section>

      <section className="space-y-3 rounded-xl border bg-card p-4" data-completed-sprints>
        <h3 className="text-lg font-semibold">{t("Lịch sử sprint đã hoàn tất", "Completed sprint history")}</h3>
        {completedSprints.length === 0 ? (
          <p className="text-sm text-muted-foreground">{t("Chưa có sprint hoàn tất.", "No completed sprints yet.")}</p>
        ) : (
          <ul className="divide-y rounded-lg border">
            {completedSprints.map(sprint => (
              <li key={sprint.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                <div>
                  <strong>{sprint.name}</strong>
                  <span className="ml-2 text-xs text-muted-foreground tabular-nums">
                    {t("Hoàn tất", "Completed")} {sprint.completedAt ?? "—"} · {sprint.taskIds.length} {t("task", "tasks")}
                  </span>
                </div>
                <Badge variant="outline">{t(...sprintStatusLabels.COMPLETED)}</Badge>
              </li>
            ))}
          </ul>
        )}
      </section>

      <Dialog open={creating} onOpenChange={setCreating}>
        <DialogContent className="sm:max-w-md">
          <DialogTitle>{t("Tạo sprint dự kiến", "Create planned sprint")}</DialogTitle>
          <DialogDescription>{board.name}</DialogDescription>
          <form className="space-y-3" onSubmit={e => {
            e.preventDefault();
            run(() => {
              const id = `${idPrefix}-sprint-${++seq.current}`;
              work.setPlanning(createSprint(work.state, work.planning, boardId, {
                id, name: newName, goal: newGoal, startDate: newStart, endDate: newEnd,
              }, expectedVersion));
              setNewName(""); setNewGoal(""); setCreating(false);
            }, t("Đã tạo sprint.", "Sprint created."));
          }}>
            <Field label={t("Tên sprint", "Sprint name")}><Input required maxLength={120} value={newName} onChange={e => setNewName(e.target.value)} /></Field>
            <Field label={t("Mục tiêu", "Goal")}><Input maxLength={1000} value={newGoal} onChange={e => setNewGoal(e.target.value)} /></Field>
            <div className="grid grid-cols-2 gap-3">
              <Field label={t("Bắt đầu", "Start")}><Input type="date" value={newStart} onChange={e => setNewStart(e.target.value)} /></Field>
              <Field label={t("Kết thúc", "End")}><Input type="date" value={newEnd} onChange={e => setNewEnd(e.target.value)} /></Field>
            </div>
            <div className="flex justify-end gap-2">
              <Button type="button" variant="outline" onClick={() => setCreating(false)}>{t("Hủy", "Cancel")}</Button>
              <Button type="submit">{t("Lưu", "Save")}</Button>
            </div>
          </form>
        </DialogContent>
      </Dialog>

      <Dialog open={!!editing} onOpenChange={open => { if (!open) setEditing(null); }}>
        {editing && (
          <DialogContent className="sm:max-w-md">
            <DialogTitle>{t("Sửa sprint", "Edit sprint")}</DialogTitle>
            <DialogDescription>{editing.status}</DialogDescription>
            <form className="space-y-3" onSubmit={e => {
              e.preventDefault();
              const fd = new FormData(e.currentTarget);
              run(() => {
                work.setPlanning(updateSprint(work.state, work.planning, boardId, editing.id, {
                  name: String(fd.get("name") ?? ""),
                  goal: String(fd.get("goal") ?? ""),
                  startDate: String(fd.get("startDate") ?? "") || null,
                  endDate: String(fd.get("endDate") ?? "") || null,
                }, expectedVersion));
                setEditing(null);
              }, t("Đã cập nhật sprint.", "Sprint updated."));
            }}>
              <Field label={t("Tên sprint", "Sprint name")}><Input name="name" required maxLength={120} defaultValue={editing.name} /></Field>
              <Field label={t("Mục tiêu", "Goal")}><Input name="goal" maxLength={1000} defaultValue={editing.goal} /></Field>
              <div className="grid grid-cols-2 gap-3">
                <Field label={t("Bắt đầu", "Start")}><Input name="startDate" type="date" defaultValue={editing.startDate ?? ""} /></Field>
                <Field label={t("Kết thúc", "End")}><Input name="endDate" type="date" defaultValue={editing.endDate ?? ""} /></Field>
              </div>
              <div className="flex justify-end gap-2">
                <Button type="button" variant="outline" onClick={() => setEditing(null)}>{t("Hủy", "Cancel")}</Button>
                <Button type="submit">{t("Lưu", "Save")}</Button>
              </div>
            </form>
          </DialogContent>
        )}
      </Dialog>

      <Dialog open={!!completing} onOpenChange={open => { if (!open) setCompleting(null); }}>
        {completing && (
          <DialogContent className="sm:max-w-md">
            <DialogTitle>{t("Hoàn tất sprint", "Complete sprint")} · {completing.name}</DialogTitle>
            <DialogDescription>
              {t("Chọn nơi chuyển các task chưa hoàn tất (khác DONE).", "Choose where to move unfinished (non-DONE) tasks.")}
            </DialogDescription>
            <div className="space-y-3">
              <Choice label={t("Đích task còn lại", "Move remaining tasks to")} value={destination}
                options={[["BACKLOG", t("Backlog", "Backlog")], ...plannedSprints.map(s => [s.id, s.name] as const)]}
                change={setDestination} />
              <div className="flex justify-end gap-2">
                <Button type="button" variant="outline" onClick={() => setCompleting(null)}>{t("Hủy", "Cancel")}</Button>
                <Button onClick={() => run(() => {
                  const res = completeSprint(work.state, work.planning, boardId, completing.id, destination, expectedVersion);
                  work.setPlanning(res.planning);
                  setCompleting(null);
                  toast.success(t(`Hoàn tất: ${res.completedCount} xong, ${res.movedCount} chuyển đi.`, `Completed: ${res.completedCount} done, ${res.movedCount} moved.`));
                })}>{t("Xác nhận hoàn tất", "Confirm completion")}</Button>
              </div>
            </div>
          </DialogContent>
        )}
      </Dialog>
    </section>
  );
}
