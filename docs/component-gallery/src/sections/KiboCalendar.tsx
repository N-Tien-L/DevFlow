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
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { asLocalDate, dateKey, statusTone } from "./kiboDates";

export function CalendarDemo({ alternate = false }: { alternate?: boolean }) {
  const { t, lang, tasks, title, status, date, openTask, comparing, select, current, product } = useGallery();
  const selectedDay = useRef<HTMLButtonElement>(null);
  const [selected, setSelected] = useState(today);
  const [firstDay, setFirstDay] = useState(today);
  const locale = lang === "vi" ? "vi-VN" : "en-GB";
  const selectedDate = asLocalDate(selected);
  const features = tasks.flatMap((task) => task.due ? [{
    id: task.id,
    name: title(task),
    startAt: asLocalDate(task.start),
    endAt: asLocalDate(task.due),
    status: { id: task.column, name: status(task.column), color: statusTone[task.column] },
  }] : []);
  const dueTasks = tasks.filter((task) => task.due === selected);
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
    </div>
  );
}
