import type { ReactNode } from "react";
import type { Screen } from "@/gallery";
import type { Task } from "@/fixtures";
import type { Notice } from "@/notices";

export type Page = Exclude<Screen, "detail"> | "sprint" | "sprints" | "timeline" | "my-tasks" | "automation" | "reports";
export const scopes = {
  core: { workspace: "DevFlow", board: "Platform" },
  mobile: { workspace: "DevFlow", board: "Mobile" },
  studio: { workspace: "Studio", board: "Design" },
};
export type Scope = keyof typeof scopes;
export const workspaceFor = (scope: Scope) => scope === "studio" ? "studio" : "devflow";
export const boardFor = { core: "platform", mobile: "mobile", studio: "design" } satisfies Record<Scope, string>;
export type ShellProps = {
  page: Page;
  scope: Scope;
  navigate: (page: Page) => void;
  switchScope: (scope: Scope) => void;
  changeLang: () => void;
  openNotice: (notice: Notice) => void;
  searchData: { tasks: Task[]; settings: Record<string, string>; scoped?: boolean };
  openSearchTask: (id: string, scope: Scope) => void;
  demo: ReactNode;
  children: ReactNode;
};
export type WorkflowProps = { pr?: number; scope: Scope; settingsView?: "general" | "audit"; page: "dashboard" | "triage" | "notifications" | "settings" };
export type DetailProps = { open: boolean; readOnly?: boolean; close: () => void; restoreFocus: () => void };

