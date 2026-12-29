import type { Column } from "@/fixtures";

export function asLocalDate(day: string) {
  const [year, month, date] = day.split("-").map(Number);
  // Model a civil day in date-fns without converting an ISO date through UTC midnight.
  return new Date(year, month - 1, date, 12);
}

export function dateKey(day: Date) {
  const month = String(day.getMonth() + 1).padStart(2, "0");
  const date = String(day.getDate()).padStart(2, "0");
  return `${day.getFullYear()}-${month}-${date}`;
}

export const statusTone: Record<Column, string> = {
  backlog: "var(--muted-foreground)",
  progress: "var(--primary)",
  review: "var(--warning)",
  done: "var(--success)",
};
