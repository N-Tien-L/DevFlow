import type { ReactNode } from "react";
import type { Screen } from "@/gallery";
import type { Notice } from "@/notices";

export type Page = Exclude<Screen, "detail"> | "sprint";
export const scopes = {
  core: { workspace: "DevFlow", board: "Platform" },
  mobile: { workspace: "DevFlow", board: "Mobile" },
  studio: { workspace: "Studio", board: "Design" },
};
export type Scope = keyof typeof scopes;
export type ShellProps = {
  page: Page;
  scope: Scope;
  navigate: (page: Page) => void;
  switchScope: (scope: Scope) => void;
  changeLang: () => void;
  openNotice: (notice: Notice) => void;
  demo: ReactNode;
  children: ReactNode;
};
export type WorkflowProps = { pr?: number; page: "dashboard" | "triage" | "notifications" | "settings" };
export type DetailProps = { open: boolean; close: () => void; restoreFocus: () => void };

