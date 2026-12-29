"use client";

import { getDay, getDaysInMonth, isSameDay } from "date-fns";
import {
  Check,
  ChevronLeftIcon,
  ChevronRightIcon,
  ChevronsUpDown,
} from "lucide-react";
import {
  createContext,
  memo,
  type ReactNode,
  useContext,
  useState,
} from "react";
import { Button } from "@/components/ui/button";
import {
  Command,
  CommandEmpty,
  CommandGroup,
  CommandInput,
  CommandItem,
  CommandList,
} from "@/components/ui/command";
import {
  Popover,
  PopoverContent,
  PopoverTrigger,
} from "@/components/ui/popover";
import { cn } from "@/lib/utils";

type CalendarContextProps = {
  locale: string;
  startDay: number;
  month: Date;
  onMonthChange: (date: Date) => void;
};

const CalendarContext = createContext<CalendarContextProps | null>(null);

export function useCalendar() {
  const context = useContext(CalendarContext);
  if (!context) throw new Error("Calendar controls require a CalendarProvider");
  return context;
}

export type Status = {
  id: string;
  name: string;
  color: string;
};

export type Feature = {
  id: string;
  name: string;
  startAt: Date;
  endAt: Date;
  status: Status;
};

type ComboboxProps = {
  value: string;
  setValue: (value: string) => void;
  data: {
    value: string;
    label: string;
  }[];
  labels: {
    button: string;
    empty: string;
    search: string;
  };
  className?: string;
};

export const monthsForLocale = (
  localeName: Intl.LocalesArgument,
  monthFormat: Intl.DateTimeFormatOptions["month"] = "long"
) => {
  const format = new Intl.DateTimeFormat(localeName, { month: monthFormat })
    .format;

  return [...new Array(12).keys()].map((m) =>
    format(new Date(Date.UTC(2021, m, 2)))
  );
};

export const daysForLocale = (
  locale: Intl.LocalesArgument,
  startDay: number
) => {
  const weekdays: string[] = [];
  const baseDate = new Date(2024, 0, startDay);

  for (let i = 0; i < 7; i++) {
    weekdays.push(
      new Intl.DateTimeFormat(locale, { weekday: "short" }).format(baseDate)
    );
    baseDate.setDate(baseDate.getDate() + 1);
  }

  return weekdays;
};

const Combobox = ({
  value,
  setValue,
  data,
  labels,
  className,
}: ComboboxProps) => {
  const [open, setOpen] = useState(false);
  const selectedLabel = data.find((item) => item.value === value)?.label;

  return (
    <Popover onOpenChange={setOpen} open={open}>
      <PopoverTrigger asChild>
        <Button
          aria-label={`${labels.button} · ${selectedLabel ?? value}`}
          className={cn("w-full min-w-0 justify-between gap-1 sm:w-32", className)}
          variant="outline"
        >
          <span className="truncate">{selectedLabel ?? labels.button}</span>
          <ChevronsUpDown aria-hidden="true" className="size-4 shrink-0 opacity-50" />
        </Button>
      </PopoverTrigger>
      <PopoverContent aria-label={labels.button} className="w-44 max-w-[var(--radix-popover-content-available-width)] p-0">
        <Command
          filter={(value, search) => {
            const label = data.find((item) => item.value === value)?.label;

            return label?.toLowerCase().includes(search.toLowerCase()) ? 1 : 0;
          }}
        >
          <CommandInput aria-label={labels.search} placeholder={labels.search} />
          <CommandList>
            <CommandEmpty>{labels.empty}</CommandEmpty>
            <CommandGroup>
              {data.map((item) => (
                <CommandItem
                  className="capitalize"
                  key={item.value}
                  onSelect={(currentValue) => {
                    setValue(currentValue);
                    setOpen(false);
                  }}
                  value={item.value}
                >
                  <Check
                    className={cn(
                      "mr-2 h-4 w-4",
                      value === item.value ? "opacity-100" : "opacity-0"
                    )}
                  />
                  {item.label}
                </CommandItem>
              ))}
            </CommandGroup>
          </CommandList>
        </Command>
      </PopoverContent>
    </Popover>
  );
};

type OutOfBoundsDayProps = {
  day: number;
};

const OutOfBoundsDay = ({ day }: OutOfBoundsDayProps) => (
  <div className="relative h-full w-full bg-secondary p-1 text-muted-foreground text-xs">
    {day}
  </div>
);

export type CalendarBodyProps = {
  features: Feature[];
  children?: (props: { feature: Feature }) => ReactNode;
  renderDay?: (date: Date, features: Feature[]) => ReactNode;
};

export function CalendarBody({ features, children, renderDay }: CalendarBodyProps) {
  const { month, startDay, locale } = useCalendar();
  const year = month.getFullYear();
  const index = month.getMonth();
  const firstDay = (getDay(month) - startDay + 7) % 7;
  const monthDays = getDaysInMonth(month);
  const cellCount = Math.ceil((firstDay + monthDays) / 7) * 7;

  return (
    <div className="grid grid-cols-7">
      {Array.from({ length: cellCount }, (_, offset) => {
        const day = new Date(year, index, offset - firstDay + 1);
        const inMonth = day.getMonth() === index;
        const items = inMonth ? features.filter(({ endAt }) => isSameDay(day, endAt)) : [];
        return (
          <div className="min-w-0 border-t border-r last:border-r-0 [&:nth-child(7n)]:border-r-0" key={day.getTime()}>
            {inMonth ? (
              renderDay?.(day, items) ?? (
                <div className="flex min-h-10 flex-col gap-1 p-1 text-xs">
                  {day.getDate()}
                  {items.slice(0, 3).map((feature) => children?.({ feature }))}
                  {items.length > 3 && (
                    <span>{locale.startsWith("vi") ? `+${items.length - 3} việc` : `+${items.length - 3} more`}</span>
                  )}
                </div>
              )
            ) : <OutOfBoundsDay day={day.getDate()} />}
          </div>
        );
      })}
    </div>
  );
}

export function CalendarDatePicker({ className, children }: { className?: string; children: ReactNode }) {
  return <div className={cn("grid min-w-0 grid-cols-2 gap-2 sm:flex", className)}>{children}</div>;
}

export function CalendarMonthPicker({ className }: { className?: string }) {
  const { month, locale, onMonthChange } = useCalendar();
  const vi = locale.startsWith("vi");
  const data = monthsForLocale(locale).map((label, index) => ({ label, value: String(index) }));
  return (
    <Combobox
      className={className}
      data={data}
      labels={vi
        ? { button: "Chọn tháng", empty: "Không tìm thấy tháng", search: "Tìm tháng" }
        : { button: "Select month", empty: "No months found", search: "Find a month" }}
      setValue={(value) => onMonthChange(new Date(month.getFullYear(), Number(value), 1))}
      value={String(month.getMonth())}
    />
  );
}

export function CalendarYearPicker({ className, start, end }: { className?: string; start: number; end: number }) {
  const { month, locale, onMonthChange } = useCalendar();
  const vi = locale.startsWith("vi");
  return (
    <Combobox
      className={className}
      data={Array.from({ length: end - start + 1 }, (_, index) => {
        const value = String(start + index);
        return { label: value, value };
      })}
      labels={vi
        ? { button: "Chọn năm", empty: "Không tìm thấy năm", search: "Tìm năm" }
        : { button: "Select year", empty: "No years found", search: "Find a year" }}
      setValue={(value) => onMonthChange(new Date(Number(value), month.getMonth(), 1))}
      value={String(month.getFullYear())}
    />
  );
}

export function CalendarDatePagination({ className, firstYear, lastYear }: { className?: string; firstYear?: number; lastYear?: number }) {
  const { month, locale, onMonthChange } = useCalendar();
  const vi = locale.startsWith("vi");
  const year = month.getFullYear();
  const index = month.getMonth();
  return (
    <div className={cn("flex shrink-0 gap-1", className)}>
      <Button type="button" aria-label={vi ? "Tháng trước" : "Previous month"} disabled={year === firstYear && index === 0} onClick={() => onMonthChange(new Date(year, index - 1, 1))} size="icon" variant="outline">
        <ChevronLeftIcon aria-hidden="true" />
      </Button>
      <Button type="button" aria-label={vi ? "Tháng sau" : "Next month"} disabled={year === lastYear && index === 11} onClick={() => onMonthChange(new Date(year, index + 1, 1))} size="icon" variant="outline">
        <ChevronRightIcon aria-hidden="true" />
      </Button>
    </div>
  );
}

export function CalendarDate({ children }: { children: ReactNode }) {
  return <div className="flex flex-col items-start gap-2 p-2 sm:flex-row sm:flex-wrap sm:items-center sm:justify-between">{children}</div>;
}

export function CalendarHeader({ className }: { className?: string }) {
  const { locale, startDay } = useCalendar();
  return (
    <div className={cn("grid grid-cols-7 text-center", className)}>
      {daysForLocale(locale, startDay).map((day) => (
        <div className="min-w-0 py-1 text-xs font-medium text-muted-foreground" key={day}>{day}</div>
      ))}
    </div>
  );
}

export type CalendarItemProps = {
  feature: Feature;
  className?: string;
};

export const CalendarItem = memo(
  ({ feature, className }: CalendarItemProps) => (
    <div className={cn("flex items-center gap-2", className)}>
      <div
        className="h-2 w-2 shrink-0 rounded-full"
        style={{
          backgroundColor: feature.status.color,
        }}
      />
      <span className="truncate">{feature.name}</span>
    </div>
  )
);

CalendarItem.displayName = "CalendarItem";

export type CalendarProviderProps = {
  locale?: string;
  startDay?: number;
  month?: Date;
  onMonthChange?: (date: Date) => void;
  children: ReactNode;
  className?: string;
};

export function CalendarProvider({
  locale = "en-US", startDay = 0, month: controlledMonth, onMonthChange, children, className,
}: CalendarProviderProps) {
  const [localMonth, setLocalMonth] = useState(() => {
    const date = new Date();
    return new Date(date.getFullYear(), date.getMonth(), 1);
  });
  const selected = controlledMonth ?? localMonth;
  const month = new Date(selected.getFullYear(), selected.getMonth(), 1);

  function changeMonth(date: Date) {
    if (!controlledMonth) setLocalMonth(date);
    onMonthChange?.(date);
  }

  return (
    <CalendarContext.Provider value={{ locale, startDay, month, onMonthChange: changeMonth }}>
      <div className={cn("relative flex min-w-0 flex-col", className)}>{children}</div>
    </CalendarContext.Provider>
  );
}
