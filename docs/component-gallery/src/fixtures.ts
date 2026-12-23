export type Column = "backlog" | "progress" | "review" | "done";
export type Priority = "high" | "medium" | "low" | "urgent";

export type Task = {
  id: string;
  title: string;
  en: string;
  column: Column;
  tag: string;
  owner: string;
  priority: Priority;
  start: string;
  due: string | null;
};

export const today = "2026-12-16";
export const columns: Column[] = ["backlog", "progress", "review", "done"];

export const initialTasks: Task[] = [
  {
    id: "T-201", title: "Đồng bộ board qua STOMP khi reconnect", en: "Resync the board over STOMP after reconnecting",
    column: "backlog", tag: "board", owner: "TL", priority: "high", start: "2026-12-16", due: "2026-12-16",
  },
  {
    id: "T-198", title: "Chuẩn hoá ProblemDetail cho AI module", en: "Standardize ProblemDetail for the AI module",
    column: "backlog", tag: "ai", owner: "TL", priority: "medium", start: "2026-12-17", due: null,
  },
  {
    id: "T-189", title: "Rate limit cho webhook GitHub", en: "Rate-limit GitHub webhooks",
    column: "backlog", tag: "gitci", owner: "XL", priority: "high", start: "2026-12-21", due: "2026-12-29",
  },
  {
    id: "T-204", title: "Command palette điều hướng task", en: "Navigate to tasks from the command palette",
    column: "progress", tag: "ui", owner: "XL", priority: "medium", start: "2026-12-16", due: "2026-12-21",
  },
  {
    id: "T-196", title: "Tối ưu query board projection", en: "Optimize board projection queries",
    column: "progress", tag: "board", owner: "TL", priority: "medium", start: "2026-12-16", due: "2026-12-23",
  },
  {
    id: "T-187", title: "Retry CI pipeline với backoff", en: "Retry CI pipelines with backoff",
    column: "progress", tag: "gitci", owner: "XL", priority: "high", start: "2026-12-16", due: "2026-12-22",
  },
  {
    id: "T-181", title: "Risk score cho PR lớn", en: "Score risk for large pull requests",
    column: "review", tag: "ai", owner: "TL", priority: "high", start: "2026-12-16", due: "2026-12-18",
  },
  {
    id: "T-173", title: "Email digest tuần", en: "Weekly email digest",
    column: "review", tag: "notify", owner: "XL", priority: "low", start: "2026-12-16", due: "2026-12-24",
  },
  {
    id: "T-165", title: "Đăng nhập Google OAuth", en: "Sign in with Google OAuth",
    column: "done", tag: "auth", owner: "TL", priority: "medium", start: "2026-12-16", due: "2026-12-16",
  },
  {
    id: "T-160", title: "Tạo migration Flyway cho board", en: "Create a Flyway migration for the board",
    column: "done", tag: "board", owner: "XL", priority: "low", start: "2026-12-16", due: "2026-12-16",
  },
  {
    id: "T-205", title: "Việt hoá phím tắt và trạng thái hiện diện", en: "Localize keyboard shortcuts and presence status",
    column: "progress", tag: "ui", owner: "XL", priority: "medium", start: "2026-12-16", due: "2026-12-22",
  },
  {
    id: "T-206", title: "Duyệt checklist AI từ lỗi CI", en: "Review the AI checklist for a CI failure",
    column: "review", tag: "ai", owner: "TL", priority: "high", start: "2026-12-16", due: "2026-12-23",
  },
  {
    id: "T-207", title: "Cấu hình thông báo Slack, Discord và Teams", en: "Configure Slack, Discord, and Teams notifications",
    column: "backlog", tag: "notify", owner: "TL", priority: "medium", start: "2026-12-21", due: "2026-12-30",
  },
  {
    id: "T-208", title: "Giữ cảnh báo liên kết task khi đồng bộ lại", en: "Keep task link warnings visible after resync",
    column: "review", tag: "board", owner: "AL", priority: "high", start: "2026-12-16", due: "2026-12-17",
  },
  {
    id: "T-209", title: "Bật reaction cho bình luận task", en: "Enable reactions on task comments",
    column: "done", tag: "board", owner: "TL", priority: "low", start: "2026-12-16", due: null,
  },
];
