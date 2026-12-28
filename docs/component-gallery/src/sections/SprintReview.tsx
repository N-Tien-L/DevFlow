import { useState } from "react";
import { columns, today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { Button } from "@/components/ui/button";
import { useOptionalBoardWork } from "@/product/board-review/session";
import { addDaysIso } from "@/product/board-review/planning";
import { ErrorText } from "@/product/errors";
import { asLocalDate } from "./kiboDates";
import { RoadmapDemo } from "./KiboSection";

const offset = (key: string, start: string) => (Date.parse(key) - Date.parse(start)) / 86400000;
const colors = {
  backlog: "bg-muted-foreground", progress: "bg-primary", review: "bg-[var(--warning)]", done: "bg-[var(--success)]",
};

export default function SprintReview({ boardId }: { boardId?: string } = {}) {
  const { t, lang, tasks, title, status, openTask, date, product } = useGallery();
  const work = useOptionalBoardWork();
  const [original, setOriginal] = useState(false);
  const [filter, setFilter] = useState("all");
  const [zoom, setZoom] = useState<"week" | "sprint" | "month">("sprint");
  const [rangeStart, setRangeStart] = useState(today);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [draftStart, setDraftStart] = useState("");
  const [draftDue, setDraftDue] = useState("");
  const [scheduleError, setScheduleError] = useState("");

  const resolvedBoardId = boardId ?? "platform";
  const readOnly = !!work?.state.boards.find(b => b.id === resolvedBoardId)?.archived;
  const spanDays = zoom === "week" ? 7 : zoom === "month" ? 30 : 15;
  const days = Array.from({ length: spanDays }, (_, i) => addDaysIso(rangeStart, i));
  const last = days[days.length - 1];
  const visible = tasks.filter(task => filter === "all" || task.column === filter);
  const short = (key: string) => asLocalDate(key).toLocaleDateString(lang === "vi" ? "vi-VN" : "en-GB",
    { day: "2-digit", month: "2-digit" });
  const done = tasks.filter(task => task.column === "done").length;

  return (
    <section className="space-y-4">
      {!product && <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 className="text-xl font-bold">{t("Tiến độ", "Timeline")}</h2>
        <div className="flex flex-wrap gap-1 rounded-lg border bg-muted p-1">
          {[true, false].map(a => (
            <Button key={String(a)} size="sm" variant={original === a ? "outline" : "ghost"}
              aria-pressed={original === a} onClick={() => setOriginal(a)}>
              {a ? t("A · Bản gốc", "A · Original") : t("B · Vừa sprint", "B · Fit sprint")}
            </Button>
          ))}
        </div>
      </div>}
      {original ? <RoadmapDemo /> : (
        <div data-sprint className="@container rounded-xl border bg-card">
          <header className="flex flex-wrap items-center justify-between gap-3 p-4">
            <div>
              <h3 className="text-lg font-bold">Sprint 14 <span className="ml-1 text-sm font-medium text-muted-foreground">{short(rangeStart)} – {short(last)}</span></h3>
              <p className="mt-1 text-sm text-muted-foreground">
                {done}/{tasks.length} {t("việc hoàn tất", "tasks completed")}<span className="hidden @min-[38rem]:inline"> · {t("Thanh màu biểu thị thời gian dự kiến", "Bars show scheduled dates")}</span>
              </p>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              {product && (
                <>
                  <div className="flex gap-1 rounded-lg border bg-muted p-0.5" role="group" aria-label={t("Phóng to thu nhỏ", "Timeline zoom")}>
                    {(["week", "sprint", "month"] as const).map(level => (
                      <Button key={level} size="sm" variant={zoom === level ? "outline" : "ghost"} aria-pressed={zoom === level}
                        onClick={() => setZoom(level)}>
                        {level === "week" ? t("7 ngày", "7d") : level === "month" ? t("30 ngày", "30d") : t("15 ngày", "15d")}
                      </Button>
                    ))}
                  </div>
                  <Button size="sm" variant="outline" onClick={() => setRangeStart(addDaysIso(rangeStart, -7))}>←</Button>
                  <Button size="sm" variant="outline" onClick={() => setRangeStart(today)}>{t("Hôm nay", "Today")}</Button>
                  <Button size="sm" variant="outline" onClick={() => setRangeStart(addDaysIso(rangeStart, 7))}>→</Button>
                </>
              )}
              <select aria-label={t("Lọc trạng thái", "Filter by status")} className="h-10 rounded-lg border bg-background px-3 text-sm"
                value={filter} onChange={e => setFilter(e.target.value)}>
                <option value="all">{t("Tất cả trạng thái", "All statuses")}</option>
                {columns.map(c => <option key={c} value={c}>{status(c)} ({tasks.filter(task => task.column === c).length})</option>)}
              </select>
            </div>
          </header>
          {scheduleError && <p role="alert" className="mx-4 mb-2 rounded border border-destructive/40 bg-destructive/10 px-3 py-1.5 text-xs text-destructive"><ErrorText code={scheduleError}/></p>}
          <div className="sticky top-0 z-10 hidden grid-cols-[35%_1fr] items-center rounded-none border-y bg-muted text-xs @min-[38rem]:grid">
            <span className="px-4 font-semibold">{t("Công việc", "Task")}</span>
            <div className="grid text-center" style={{ gridTemplateColumns: `repeat(${spanDays}, minmax(0, 1fr))` }}>
              {days.map(key => {
                const day = asLocalDate(key);
                return (
                  <div key={key} className={key === today ? "bg-primary py-2 font-bold text-primary-foreground" : "py-2"}>
                    {spanDays <= 15 && <div>{lang === "vi" ? (day.getDay() ? "T" + (day.getDay() + 1) : "CN") : day.toLocaleDateString("en-GB", { weekday: "short" })}</div>}
                    <div className="font-bold">{day.getDate()}</div>
                  </div>
                );
              })}
            </div>
          </div>
          {visible.map(task => {
            const start = Math.max(0, offset(task.start, rangeStart));
            const end = task.due ? Math.min(days.length, offset(task.due, rangeStart) + 1) : 0;
            const inRange = task.due && task.due >= task.start && task.start <= last && end > start;
            const span = task.due ? short(task.start) + (task.start === task.due ? "" : " – " + short(task.due)) : t("Chưa đặt hạn", "No deadline");
            const isEditing = editingId === task.id;
            return (
              <div key={task.id} data-schedule={task.id} className="border-b last:border-0">
                <div className="grid w-full grid-cols-1 text-left text-sm hover:bg-accent/40 @min-[38rem]:grid-cols-[35%_1fr]">
                  <div className="grid min-w-0 gap-1 px-4 py-2">
                    <button type="button" onClick={() => openTask(task.id)}
                      aria-label={product ? undefined : task.id + " · " + title(task) + " · " + status(task.column) + " · " + date(task.start) + " – " + date(task.due)}
                      className="min-h-6 min-w-0 text-left font-semibold wrap-anywhere hover:underline focus-visible:outline-2 focus-visible:outline-ring">
                      {title(task)}
                    </button>
                    <span className="flex flex-wrap items-center gap-x-2 text-xs text-muted-foreground">
                      <span className="font-mono">{task.id}</span>
                      <span className={"size-2 rounded-full " + colors[task.column]} />
                      {status(task.column)} · {span}
                      {product && work && !readOnly && (
                        <button type="button" className="min-h-6 text-primary underline" onClick={() => {
                          setEditingId(isEditing ? null : task.id);
                          setDraftStart(task.start);
                          setDraftDue(task.due ?? "");
                          setScheduleError("");
                        }}>{t("Sửa ngày", "Edit dates")}</button>
                      )}
                    </span>
                  </div>
                  <span aria-hidden className="relative hidden items-center @min-[38rem]:grid" style={{ gridTemplateColumns: `repeat(${spanDays}, minmax(0, 1fr))` }}>
                    {days.map((key, i) => {
                      const day = asLocalDate(key);
                      return <span style={{ gridColumn: i + 1 }} key={key} className={"row-start-1 h-full border-l border-border/60 " +
                        (key === today ? "bg-primary/5" : [0, 6].includes(day.getDay()) ? "bg-muted/70" : "")} />;
                    })}
                    {inRange ? (
                      <span data-duration={end - start} className={"z-[1] mx-1 h-4 rounded-md " + colors[task.column]}
                        style={{ gridRow: 1, gridColumn: `${start + 1} / ${end + 1}` }} />
                    ) : (
                      <span className="absolute left-3 text-xs text-muted-foreground">
                        {task.due ? t("Ngoài khoảng", "Outside range") : t("Chưa đặt hạn", "No deadline")}
                      </span>
                    )}
                  </span>
                </div>
                {isEditing && work && (
                  <form className="flex flex-wrap items-end gap-2 border-t bg-muted/25 px-4 py-2 text-xs" onSubmit={e => {
                    e.preventDefault();
                    try {
                      work.updateSchedule(resolvedBoardId, task.id, draftStart, draftDue || null);
                      setScheduleError("");
                      setEditingId(null);
                    } catch (reason) {
                      setScheduleError((reason as Error).message);
                    }
                  }}>
                    <label className="grid gap-1">{t("Bắt đầu", "Start")}
                      <input type="date" className="h-8 rounded border bg-background px-2" value={draftStart} onChange={e => setDraftStart(e.target.value)} />
                    </label>
                    <label className="grid gap-1">{t("Hạn", "Due")}
                      <input type="date" className="h-8 rounded border bg-background px-2" value={draftDue} onChange={e => setDraftDue(e.target.value)} />
                    </label>
                    <Button type="submit" size="sm">{t("Lưu", "Save")}</Button>
                    <Button type="button" size="sm" variant="ghost" onClick={() => setEditingId(null)}>{t("Hủy", "Cancel")}</Button>
                  </form>
                )}
              </div>
            );
          })}
          {!visible.length && <p role="status" className="p-4 text-sm">{t("Không có công việc phù hợp.", "No matching tasks.")}</p>}
        </div>
      )}
    </section>
  );
}
