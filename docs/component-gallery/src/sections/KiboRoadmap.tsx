import { useId, useState } from "react";
import {
  GanttFeatureItem, GanttFeatureList, GanttHeader, GanttProvider,
  GanttSidebar, GanttSidebarItem, GanttTimeline, GanttToday,
} from "@/components/kibo-ui/gantt";
import { Button } from "@/components/ui/button";
import { today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { asLocalDate, statusTone } from "./kiboDates";

const sprintStart = asLocalDate(today);
const sprintEnd = "2026-12-30";
const selectClass = "h-9 min-w-0 max-w-full rounded-md border bg-background px-2 text-sm focus-visible:outline-2 focus-visible:outline-ring";

export function KiboRoadmap({ alternate = false }: { alternate?: boolean }) {
  const { tasks, title, status, t, lang, date, current, select, comparing } = useGallery();
  const [sidebarVisible, setSidebarVisible] = useState(!alternate);
  const [zoom, setZoom] = useState(() => alternate ? 400 : matchMedia("(max-width: 639px)").matches ? 150 : 250);
  const [focus, setFocus] = useState<{ day: Date; featureId?: string }>(() => ({ day: sprintStart }));
  const sidebarId = useId();
  const features = tasks.map((task) => ({
    id: task.id,
    name: `${task.id} · ${title(task)}`,
    startAt: asLocalDate(task.start),
    endAt: asLocalDate(task.due ?? task.start),
    status: { id: task.column, name: status(task.column), color: statusTone[task.column] },
  }));

  function focusTask(id: string) {
    const task = tasks.find((item) => item.id === id);
    if (!task) return;
    select(id);
    setFocus({ day: asLocalDate(task.start), featureId: id });
  }

  return (
    <div className="flex h-full min-w-0 flex-col gap-2 p-2">
      <div className="flex flex-wrap items-center justify-between gap-1 text-sm text-muted-foreground">
        <p>Sprint 14 · {date(today)} – {date(sprintEnd)}</p>
        {!location.hash.startsWith("#product") && location.hash !== "#sprint" && !comparing && (
          <a className="font-semibold text-primary hover:underline" href="#sprint">{t("So sánh bố cục sprint", "Compare sprint layouts")}</a>
        )}
      </div>
      <div className="flex min-w-0 flex-wrap items-end gap-2">
        <label className="flex w-full min-w-0 flex-col gap-1 text-xs sm:max-w-64">
          {t("Đến công việc", "Jump to task")}
          <select
            className={selectClass}
            value={focus.featureId ?? ""}
            onChange={(event) => focusTask(event.target.value)}
          >
            <option value="" disabled>{t("Chọn công việc", "Select a task")}</option>
            {features.map(({ id, name }) => <option key={id} value={id}>{name}</option>)}
          </select>
        </label>
        <label className="flex flex-col gap-1 text-xs">
          {t("Thu phóng", "Zoom")}
          <select className={selectClass} value={zoom} onChange={(event) => setZoom(Number(event.target.value))}>
            {[150, 250, 400].map((value) => <option key={value} value={value}>{value}%</option>)}
          </select>
        </label>
        <div className="flex flex-wrap gap-2">
          <Button
            type="button"
            variant="outline"
            aria-controls={sidebarVisible ? sidebarId : undefined}
            aria-expanded={sidebarVisible}
            onClick={() => setSidebarVisible((shown) => !shown)}
          >
            {sidebarVisible ? t("Ẩn danh sách", "Hide tasks") : t("Hiện danh sách", "Show tasks")}
          </Button>
          <Button type="button" variant="outline" onClick={() => setFocus({ day: sprintStart })}>
            {t("Hôm nay", "Today")}
          </Button>
        </div>
      </div>
      <div className="min-h-0 flex-1">
        <GanttProvider
          focus={focus}
          initialDate={sprintStart}
          label={t("Tiến độ công việc theo thời gian", "Task timeline")}
          locale={lang === "vi" ? "vi-VN" : "en-GB"}
          sidebarWidth={sidebarVisible ? 144 : 0}
          zoom={zoom}
        >
          {sidebarVisible && (
            <GanttSidebar id={sidebarId} label={t("Công việc", "Tasks")}>
              <div>
                {features.map((feature) => (
                  <GanttSidebarItem
                    key={feature.id}
                    feature={feature}
                    onSelectItem={focusTask}
                    selected={feature.id === current.id}
                  />
                ))}
              </div>
            </GanttSidebar>
          )}
          <GanttTimeline
            className="col-start-2"
            style={{ minHeight: `calc(var(--gantt-header-height) + ${features.length} * var(--gantt-row-height))` }}
          >
            <GanttHeader />
            <GanttFeatureList>
              <div>
                {features.map((feature, index) => {
                  const task = tasks[index];
                  // A bar would invent a deadline, so an open-ended task keeps an empty row.
                  if (!task.due) return <div key={feature.id} data-unscheduled={feature.id} style={{ height: "var(--gantt-row-height)" }}/>;
                  return (
                    <GanttFeatureItem
                      key={feature.id}
                      {...feature}
                      ariaLabel={`${feature.name} · ${feature.status.name} · ${date(task.start)} – ${date(task.due)}`}
                      className={feature.id === current.id ? "ring-2 ring-ring" : undefined}
                    >
                      <span className="whitespace-nowrap rounded bg-card px-1 font-mono">{feature.id}</span>
                    </GanttFeatureItem>
                  );
                })}
              </div>
            </GanttFeatureList>
            <GanttToday date={sprintStart} label={t("Hôm nay", "Today")} />
          </GanttTimeline>
        </GanttProvider>
      </div>
      {!comparing && <p className="line-clamp-2 text-sm text-muted-foreground">{current.id} · {title(current)}</p>}
    </div>
  );
}
