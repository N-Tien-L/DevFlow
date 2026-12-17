import { useState } from "react";
import { columns, today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { Button } from "@/components/ui/button";
import { asLocalDate } from "./kiboDates";
import { RoadmapDemo } from "./KiboSection";

// Sprint 14 uses the same fixed demo dates as the gallery's Gantt view.
const days = Array.from({ length: 15 }, (_, i) => new Date(2026, 11, 16 + i, 12));
const last = "2026-12-30";
const offset = (key: string) => (Date.parse(key) - Date.parse(today)) / 86400000;
const colors = {
  backlog: "bg-muted-foreground", progress: "bg-primary", review: "bg-[var(--warning)]", done: "bg-[var(--success)]",
};

export default function SprintReview() {
  const { t, lang, tasks, title, status, openTask, date, product } = useGallery();
  const [original, setOriginal] = useState(false);
  const [filter, setFilter] = useState("all");
  const visible = tasks.filter(task => filter === "all" || task.column === filter);
  const short = (key: string) => asLocalDate(key).toLocaleDateString(lang === "vi" ? "vi-VN" : "en-GB",
    {day:"2-digit", month:"2-digit"});
  const done = tasks.filter(task => task.column === "done").length;
  return (
    <section className="space-y-4">
      {!product && <div className="flex flex-wrap items-center justify-between gap-3">
        <h2 className="text-xl font-bold">{t("Tiến độ", "Timeline")}</h2>
        <div className="flex flex-wrap gap-1 rounded-lg border bg-muted p-1">
          {[true,false].map(a => (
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
              <h3 className="text-lg font-bold">Sprint 14 <span className="ml-1 text-sm font-medium text-muted-foreground">{t("16–30 tháng 12, 2026", "16–30 December 2026")}</span></h3>
              <p className="mt-1 text-sm text-muted-foreground">
                {done}/{tasks.length} {t("việc hoàn tất", "tasks completed")}<span className="hidden @min-[38rem]:inline"> · {t("Thanh màu biểu thị thời gian dự kiến", "Bars show scheduled dates")}</span>
              </p>
            </div>
            <select aria-label={t("Lọc trạng thái", "Filter by status")} className="h-10 rounded-lg border bg-background px-3 text-sm"
              value={filter} onChange={e => setFilter(e.target.value)}>
              <option value="all">{t("Tất cả trạng thái", "All statuses")}</option>
              {columns.map(c => <option key={c} value={c}>{status(c)} ({tasks.filter(task => task.column === c).length})</option>)}
            </select>
          </header>
          <div className="sticky top-0 z-10 hidden grid-cols-[35%_1fr] items-center rounded-none border-y bg-muted text-xs @min-[38rem]:grid">
            <span className="px-4 font-semibold">{t("Công việc", "Task")}</span>
            <div className="grid grid-cols-15 text-center">
              {days.map(day => (
                <div key={day.getDate()} className={day.getDate() === 16 ? "bg-primary py-2 font-bold text-primary-foreground" : "py-2"}>
                  <div>{lang === "vi" ? (day.getDay() ? "T"+(day.getDay()+1) : "CN") : day.toLocaleDateString("en-GB",{weekday:"short"})}</div>
                  <div className="font-bold">{day.getDate()}</div>
                </div>
              ))}
            </div>
          </div>
          {visible.map(task => {
            const start = Math.max(0, offset(task.start));
            const end = task.due ? Math.min(days.length, offset(task.due)+1) : 0;
            const inRange = task.due && task.due >= task.start && task.start <= last && end > start;
            const span = task.due ? short(task.start) + (task.start === task.due ? "" : " – "+short(task.due)) : t("Chưa đặt hạn", "No deadline");
            return (
              <button type="button" key={task.id} data-schedule={task.id} onClick={() => openTask(task.id)}
                aria-label={product ? undefined : task.id+" · "+title(task)+" · "+status(task.column)+" · "+date(task.start)+" – "+date(task.due)}
                className="grid w-full grid-cols-1 border-b text-left text-sm last:border-0 hover:bg-accent/40 focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring @min-[38rem]:grid-cols-[35%_1fr]">
                <span className="grid min-w-0 gap-1 px-4 py-2">
                  <span className="font-semibold wrap-anywhere">{title(task)}</span>
                  <span className="flex flex-wrap items-center gap-x-2 text-xs text-muted-foreground">
                    <span className="font-mono">{task.id}</span>
                    <span className={"size-2 rounded-full "+colors[task.column]} />
                    {status(task.column)} · {span}
                  </span>
                </span>
                <span aria-hidden className="relative hidden grid-cols-15 items-center @min-[38rem]:grid">
                  {days.map((day, i) => <span style={{gridColumn:i+1}} key={day.getDate()} className={"row-start-1 h-full border-l border-border/60 " +
                    (day.getDate() === 16 ? "bg-primary/5" : [0,6].includes(day.getDay()) ? "bg-muted/70" : "")} />)}
                  {inRange ? (
                    <span data-duration={end-start} className={"z-[1] mx-1 h-4 rounded-md "+colors[task.column]}
                      style={{gridRow:1,gridColumn:`${start+1} / ${end+1}`}} />
                  ) : (
                    <span className="absolute left-3 text-xs text-muted-foreground">
                      {task.due ? t("Ngoài sprint", "Outside sprint") : t("Chưa đặt hạn", "No deadline")}
                    </span>
                  )}
                </span>
              </button>
            );
          })}
          {!visible.length && <p role="status" className="p-4 text-sm">{t("Không có công việc phù hợp.", "No matching tasks.")}</p>}
        </div>
      )}
    </section>
  );
}
