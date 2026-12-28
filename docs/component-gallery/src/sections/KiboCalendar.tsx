import { useRef, useState } from "react";
import {
  CalendarBody, CalendarDate, CalendarDatePagination, CalendarDatePicker,
  CalendarHeader, CalendarMonthPicker, CalendarProvider, CalendarYearPicker,
} from "@/components/kibo-ui/calendar";
import {
  MiniCalendar, MiniCalendarDay, MiniCalendarDays, MiniCalendarNavigation,
} from "@/components/kibo-ui/mini-calendar";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { today } from "@/fixtures";
import { ErrorText } from "@/product/errors";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { useOptionalBoardWork } from "@/product/board-review/session";
import { addDaysIso } from "@/product/board-review/planning";
import { asLocalDate, dateKey, statusTone } from "./kiboDates";

export function CalendarDemo({ alternate = false, boardId }: { alternate?: boolean; boardId?: string }) {
  const { t, lang, tasks, title, status, date, openTask, comparing, select, current, product } = useGallery();
  const work = useOptionalBoardWork();
  const selectedDay = useRef<HTMLButtonElement>(null);
  const [selected, setSelected] = useState(today);
  const [firstDay, setFirstDay] = useState(today);
  const [mode, setMode] = useState<"month" | "week">("month");
  const [scheduleError, setScheduleError] = useState("");
  const locale = lang === "vi" ? "vi-VN" : "en-GB";
  const selectedDate = asLocalDate(selected);
  const resolvedBoardId = boardId ?? "platform";
  const readOnly = !!work?.state.boards.find(b => b.id === resolvedBoardId)?.archived;
  const features = tasks.flatMap((task) => task.due ? [{
    id: task.id,
    name: title(task),
    startAt: asLocalDate(task.start),
    endAt: asLocalDate(task.due),
    status: { id: task.column, name: status(task.column), color: statusTone[task.column] },
  }] : []);
  const dueTasks = tasks.filter((task) => task.due === selected);
  const unscheduledTasks = tasks.filter((task) => !task.due);
  const weekOffset = (asLocalDate(selected).getDay() + 6) % 7;
  const weekStart = addDaysIso(selected, -weekOffset);
  const weekDays = Array.from({ length: 7 }, (_, i) => addDaysIso(weekStart, i));
  const year = selectedDate.getFullYear();
  const upcoming = new Map<string, string[]>();
  if (!alternate) {
    for (const task of tasks) {
      if (!task.due || task.due <= selected || task.column === "done") continue;
      const names = upcoming.get(task.due) ?? [];
      names.push(title(task));
      upcoming.set(task.due, names);
    }
  }
  const nextDays = [...upcoming.keys()].sort().slice(0, 3);

  function chooseDay(day: Date) {
    setSelected(dateKey(day));
  }

  function changeMonth(month: Date) {
    const lastDay = new Date(month.getFullYear(), month.getMonth() + 1, 0).getDate();
    const next = dateKey(new Date(month.getFullYear(), month.getMonth(), Math.min(lastDay, selectedDate.getDate())));
    setSelected(next);
    setFirstDay(next);
  }

  return (
    <div className={alternate ? undefined : "@container/month"}>
      {product && !alternate && (
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <div className="flex gap-1 rounded-lg border bg-muted p-1">
            {(["month", "week"] as const).map(item => (
              <Button key={item} size="sm" variant={mode === item ? "outline" : "ghost"} aria-pressed={mode === item}
                onClick={() => setMode(item)}>
                {item === "month" ? t("Tháng", "Month") : t("Tuần", "Week")}
              </Button>
            ))}
          </div>
          {scheduleError && <p role="alert" className="text-xs text-destructive"><ErrorText code={scheduleError}/></p>}
        </div>
      )}
      {product && !alternate && mode === "week" ? (
        <div className="grid gap-3 sm:grid-cols-7" data-calendar-week>
          {weekDays.map(dayKey => {
            const list = tasks.filter(task => task.due === dayKey);
            const dayObj = asLocalDate(dayKey);
            return (
              <section key={dayKey} className={cn("min-w-0 rounded-lg border bg-card p-2", dayKey === today && "border-primary")}>
                <header className="mb-2 flex items-center justify-between text-xs font-semibold">
                  <span>{dayObj.toLocaleDateString(locale, { weekday: "short" })}</span>
                  <span className="tabular-nums">{dayObj.getDate()}/{dayObj.getMonth() + 1}</span>
                </header>
                <ul className="space-y-1">
                  {list.slice(0, 4).map(task => (
                    <li key={task.id}>
                      <button type="button" className="w-full rounded border bg-background px-1.5 py-1 text-left text-xs hover:bg-accent"
                        onClick={() => openTask(task.id)}>
                        <span className="block truncate font-medium">{title(task)}</span>
                        <span className="font-mono text-[10px] text-muted-foreground">{task.id}</span>
                      </button>
                    </li>
                  ))}
                  {list.length > 4 && (
                    <li className="text-[11px] text-muted-foreground">+{list.length - 4} {t("task khác", "more")}</li>
                  )}
                  {list.length === 0 && <li className="text-[11px] text-muted-foreground">—</li>}
                </ul>
              </section>
            );
          })}
        </div>
      ) : (
      <CalendarProvider
        className="gap-2 @min-[31rem]/month:grid @min-[31rem]/month:grid-cols-[minmax(0,2fr)_minmax(0,3fr)] @min-[31rem]/month:items-start @min-[31rem]/month:gap-4"
        locale={locale}
        month={selectedDate}
        onMonthChange={changeMonth}
        startDay={1}
      >
        <div className="min-w-0 rounded-lg border @min-[31rem]/month:col-start-2 @min-[31rem]/month:row-start-1">
          <CalendarDate>
            <CalendarDatePicker className="w-full sm:w-auto">
              <CalendarMonthPicker />
              <CalendarYearPicker start={Math.min(year, 2025)} end={Math.max(year, 2027)} />
            </CalendarDatePicker>
            <CalendarDatePagination />
          </CalendarDate>
          {!alternate && (
            <div className="px-2 pb-2">
              <CalendarHeader className="gap-1" />
              <div className="[&>div]:gap-1 [&>div>div]:aspect-square [&>div>div]:border-0 [&>div>div>div]:grid [&>div>div>div]:place-items-center [&>div>div>div]:rounded-lg">
                <CalendarBody features={features} renderDay={(day, entries) => {
                  const key = dateKey(day);
                  const count = entries.length;
                  const isSelected = selected === key;
                  return (
                    <button
                      type="button"
                      ref={isSelected ? selectedDay : undefined}
                      aria-current={key === today ? "date" : undefined}
                      aria-label={product && count
                        ? `${day.getDate()} · ${count} ${t("việc đến hạn vào", count === 1 ? "task due on" : "tasks due on")} ${date(key)}`
                        : `${date(key)} · ${count} ${t("việc đến hạn", count === 1 ? "task due" : "tasks due")}`}
                      aria-pressed={isSelected}
                      className={cn(
                        "month-cell relative flex h-full w-full flex-col items-center justify-center rounded-lg border text-xs focus-visible:outline-2 focus-visible:-outline-offset-4",
                        key === today && !isSelected && "border-primary ring-1 ring-inset ring-primary",
                        isSelected
                          ? "border-primary bg-primary font-bold text-primary-foreground hover:bg-primary/90 focus-visible:outline-primary-foreground"
                          : "bg-card hover:bg-accent focus-visible:outline-ring",
                      )}
                      onClick={() => {
                        chooseDay(day);
                        setFirstDay(key);
                      }}
                    >
                      <span className="tabular-nums leading-none">{day.getDate()}</span>{" "}
                      {count > 0 && (
                        <span className={cn("month-count rounded-full px-1 font-bold tabular-nums", isSelected ? "bg-primary-foreground text-primary" : "bg-primary text-primary-foreground")}>
                          {count}
                        </span>
                      )}
                    </button>
                  );
                }} />
              </div>
            </div>
          )}
        </div>
        {alternate && (
          <MiniCalendar
            aria-label={t("Lịch hạn việc 5 ngày", "Five-day deadline calendar")}
            days={5}
            locale={locale}
            role="group"
            startDate={asLocalDate(firstDay)}
            today={asLocalDate(today)}
            value={selectedDate}
            onStartDateChange={(day) => {
              if (!day) return;
              setFirstDay(dateKey(day));
              chooseDay(day);
            }}
            onValueChange={(day) => day && chooseDay(day)}
          >
            <MiniCalendarNavigation direction="prev" />
            <MiniCalendarDays>{(day) => <MiniCalendarDay date={day} key={dateKey(day)} />}</MiniCalendarDays>
            <MiniCalendarNavigation direction="next" />
          </MiniCalendar>
        )}
        <div className="min-w-0 rounded-lg border bg-card p-3 @min-[64rem]/month:p-5 @min-[31rem]/month:col-start-1 @min-[31rem]/month:row-start-1">
          <div className="flex flex-wrap items-center justify-between gap-2 @min-[31rem]/month:items-start">
            <h3 className="text-sm font-medium" aria-live="polite">
              <span className={alternate ? undefined : "sr-only"}>{date(selected)}</span>
              {!alternate && (
                <span aria-hidden="true" className="grid gap-1">
                  <span className="text-5xl leading-none font-bold tracking-tight text-primary tabular-nums @min-[31rem]/month:text-6xl @min-[56rem]/month:text-[5rem] @min-[72rem]/month:text-[6rem]">{selectedDate.getDate()}</span>
                  <span className="text-base font-semibold @min-[48rem]/month:text-lg @min-[72rem]/month:text-xl">
                    {new Intl.DateTimeFormat(locale, { month: "long", year: "numeric" }).format(selectedDate)}
                  </span>
                </span>
              )}
            </h3>
            <Button size="sm" variant="ghost" onClick={() => { setSelected(today); setFirstDay(today); }}>
              {t("Hôm nay", "Today")}
            </Button>
          </div>
          {dueTasks.length > 0 ? (
            <ul className="mt-4 grid gap-1 border-t pt-2">
              {dueTasks.map((task) => (
                <li key={task.id}>
                  <button
                    type="button"
                    aria-pressed={comparing ? current.id === task.id : undefined}
                    className="flex w-full flex-wrap items-center gap-x-2 gap-y-1 rounded-md p-2 text-left text-sm hover:bg-accent focus-visible:outline-2 focus-visible:outline-ring"
                    onClick={() => comparing ? select(task.id) : openTask(task.id)}
                  >
                    <span className="font-mono text-xs text-muted-foreground">{task.id}</span>
                    <span className="min-w-24 flex-1 [overflow-wrap:anywhere]">{title(task)}</span>
                    <Badge variant="outline" style={{ color: statusTone[task.column] }}>{status(task.column)}</Badge>
                  </button>
                </li>
              ))}
            </ul>
          ) : <p className="mt-4 border-t pt-3 text-sm text-muted-foreground">{t("Không có việc đến hạn.", "No tasks due.")}</p>}
          {nextDays.length > 0 && dueTasks.length <= 3 && (
            <section className="mt-4 hidden border-t pt-4 @min-[64rem]/month:block">
              <h4 className="mb-2 font-semibold">{t("Hạn tiếp theo", "Upcoming deadlines")}</h4>
              {nextDays.map(key => {
                const names = upcoming.get(key)!;
                return (
                  <button
                    key={key}
                    data-next-day={key}
                    type="button"
                    className="grid min-h-12 w-full grid-cols-[auto_1fr_auto] items-center gap-3 rounded-lg px-2 text-left text-sm hover:bg-accent focus-visible:outline-2 focus-visible:outline-ring"
                    onClick={() => {
                      setSelected(key);
                      setFirstDay(key);
                      requestAnimationFrame(() => selectedDay.current?.focus());
                    }}
                  >
                    <time dateTime={key} className="font-semibold tabular-nums text-primary">
                      {asLocalDate(key).toLocaleDateString(locale, {day: "2-digit", month: "2-digit"})}
                    </time>
                    <span className="truncate">{names[0]}</span>
                    {names.length > 1 && <span className="text-xs text-muted-foreground">+{names.length - 1}</span>}
                  </button>
                );
              })}
            </section>
          )}
        </div>
      </CalendarProvider>
      )}
      {product && !alternate && (
        <section className="mt-4 rounded-xl border bg-card p-4" data-unscheduled-tasks>
          <h4 className="mb-2 text-sm font-semibold">
            {t("Task chưa đặt hạn", "Tasks without due date")} ({unscheduledTasks.length})
          </h4>
          {unscheduledTasks.length === 0 ? (
            <p className="text-xs text-muted-foreground">{t("Tất cả task đã có hạn.", "All tasks have due dates.")}</p>
          ) : (
            <ul className="divide-y rounded-lg border">
              {unscheduledTasks.map(task => (
                <li key={task.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-sm">
                  <button type="button" className="text-left hover:underline" onClick={() => openTask(task.id)}>
                    <span className="mr-2 font-mono text-xs text-muted-foreground">{task.id}</span>{title(task)}
                  </button>
                  {work && !readOnly && (
                    <div className="flex flex-wrap items-center gap-1.5">
                      <input type="date" aria-label={t("Đặt hạn cho ", "Set due date for ") + task.id}
                        className="h-8 rounded border bg-background px-2 text-xs"
                        defaultValue={task.start >= selected ? task.start : selected}
                        onChange={e => {
                          if (!e.target.value) return;
                          try {
                            work.updateSchedule(resolvedBoardId, task.id, task.start, e.target.value);
                            setScheduleError("");
                          } catch (reason) { setScheduleError((reason as Error).message); }
                        }} />
                    </div>
                  )}
                </li>
              ))}
            </ul>
          )}
        </section>
      )}
    </div>
  );
}
