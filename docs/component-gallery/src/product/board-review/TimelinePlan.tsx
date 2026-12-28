import { useEffect, useState, type ReactNode } from "react";
import { AlertTriangle } from "lucide-react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import { ErrorText } from "../errors";
import type { Work } from "./model";
import { Field } from "./Review";
import type { BoardWork } from "./session";

/** Column load, schedule editing and the list of tasks without a due date around the Timeline chart. */
export function TimelinePlan({ work, boardId, children }: { work: BoardWork; boardId: string; children: ReactNode }) {
  const { t, title, date, current, select, tasks: visible } = useGallery();
  const board = work.state.boards.find(item => item.id === boardId);
  const tasks = (visible as Work[]).filter(task => task.boardId === boardId && !task.archived);
  const task = tasks.find(item => item.id === current.id);
  const [start, setStart] = useState("");
  const [due, setDue] = useState("");
  const [error, setError] = useState("");
  useEffect(() => {
    setStart(task?.start ?? "");
    setDue(task?.due ?? "");
    setError("");
  }, [task?.id, task?.start, task?.due]);
  if (!board) return null;
  const all = work.state.tasks.filter(item => item.boardId === boardId && !item.archived);
  const unscheduled = tasks.filter(item => !item.due);

  return <div className="space-y-4">
    <ul data-timeline-wip aria-label={t("Số công việc theo cột", "Tasks per column")} className="flex flex-wrap gap-2 text-sm">
      {board.columns.map(column => {
        const count = all.filter(item => item.columnId === column.id).length;
        const over = column.wip !== null && count > column.wip;
        return <li key={column.id}><Badge variant={over ? "destructive" : "outline"} data-wip-over={over || undefined} className="tabular-nums">
          {over && <AlertTriangle aria-hidden/>}{column.name} {column.wip === null ? count : `${count}/${column.wip}`}
          {over && <span className="sr-only">{t("vượt giới hạn WIP", "over the WIP limit")}</span>}
        </Badge></li>;
      })}
    </ul>
    {children}
    {task && !board.archived && <form data-timeline-edit className="flex flex-wrap items-end gap-3 rounded-xl border bg-card p-4" onSubmit={event => {
      event.preventDefault();
      try {
        work.updateSchedule(boardId, task.id, start, due || null);
        setError("");
        toast.success(t(`Đã cập nhật lịch ${task.id}.`, `Updated the schedule for ${task.id}.`));
      } catch (reason) { setError((reason as Error).message); }
    }}>
      <p className="w-full text-sm font-semibold wrap-anywhere">{t("Sửa ngày", "Edit dates")} · {task.id} · {title(task)}</p>
      <Field label={t("Bắt đầu", "Start")}><Input type="date" required value={start} onChange={event => setStart(event.target.value)}/></Field>
      <Field label={t("Hạn", "Due")}><Input type="date" value={due} onChange={event => setDue(event.target.value)}/></Field>
      <Button type="submit" disabled={start === task.start && due === (task.due ?? "")}>{t("Lưu", "Save")}</Button>
      {error && <p role="alert" className="w-full text-sm text-destructive"><ErrorText code={error}/></p>}
    </form>}
    <section data-timeline-unscheduled className="rounded-xl border bg-card p-4 text-sm">
      <h3 className="font-semibold">{t("Công việc chưa đặt hạn", "Tasks without a due date")} ({unscheduled.length})</h3>
      {unscheduled.length > 0 && <ul className="mt-2 divide-y">
        {unscheduled.map(item => <li key={item.id} className="flex flex-wrap items-center justify-between gap-2 py-2">
          <span className="min-w-0 wrap-anywhere"><span className="mr-2 font-mono text-xs text-muted-foreground">{item.id}</span>{title(item)}</span>
          <span className="flex items-center gap-2 text-xs text-muted-foreground">{t("Bắt đầu", "Starts")} {date(item.start)}
            {!board.archived && <Button size="sm" variant="outline" aria-label={t(`Đặt hạn cho ${item.id}`, `Set a due date for ${item.id}`)} onClick={() => select(item.id)}>{t("Đặt hạn", "Set due date")}</Button>}
          </span>
        </li>)}
      </ul>}
    </section>
  </div>;
}
