import { reviews } from "@/sections/dashboardReviews";
import { futureFeatures } from "./demo-mode";
import { boardFor, workspaceFor, type Page, type Scope } from "./contract";

import type { WorkspaceSettingsView } from "./workspace/ReviewSettings";

const allPages: Page[] = ["dashboard", "my-tasks", "board", "backlog", "sprints", "calendar", "timeline", "sprint", "reports", "automation", "triage", "notifications", "settings"];
export const pages = allPages.filter(page => futureFeatures || page !== "dashboard");
const home = pages[0];
export type Route = { page: Page; scope: Scope; pr?: number; settingsView?: WorkspaceSettingsView; taskId?: string; invalid: boolean };

export function parseRoute(hash: string): Route {
  const [pathname, search] = hash.split("?", 2);
  const params = new URLSearchParams(search);
  const requestedWorkspace = params.get("workspace");
  const parts = pathname.split("/");
  parts.shift();
  if (parts[0] === "boards" && parts.length === 2) {
    const board = (Object.keys(boardFor) as Scope[]).find(key => boardFor[key] === parts[1]);
    const taskId = params.get("task") ?? undefined;
    return { scope: board ?? "core", page: "board", taskId,
      invalid: !board || (!!requestedWorkspace && workspaceFor(board) !== requestedWorkspace)
        || (params.has("task") && !taskId) };
  }
  const scope = parts[0] === "mobile" || parts[0] === "studio" ? parts.shift() as Scope : requestedWorkspace === "studio" ? "studio" : "core";
  const pr = scope === "core" && parts[0] === "triage" &&
    (parts[1] === "142" || reviews.some(r => String(r.id) === parts[1]))
    ? Number(parts.splice(1, 1)[0]) : undefined;
  const [page, kind, taskId] = parts;
  const known = pages.find(key => key === page) ?? (page === "dashboard" ? home : undefined);
  const settingsView = page === "settings" && parts.length === 2 && (kind === "general" || kind === "audit") ? kind : undefined;
  const detail = parts.length === 3 && kind === "task" && /^T-\d+$/.test(taskId);
  return {
    scope, pr, settingsView, page: known ?? home, taskId: detail ? taskId : undefined,
    invalid: !known || (parts.length !== 1 && !detail && !settingsView)
      || (!!requestedWorkspace && workspaceFor(scope) !== requestedWorkspace),
  };
}

export function path(page: Page, scope: Scope = "core") {
  return "#product/" + (scope === "core" ? "" : scope + "/") + page;
}

// Tag only entries created by an in-app task click. A pasted deep link may
// have an unrelated previous page, so closing it must stay in the product.
export function showDetail(page: Page, taskId: string, pr?: number, scope: Scope = "core", target = scope) {
  const source = location.hash;
  const parent = path(page, scope) + (pr ? "/" + pr : "");
  const destination = target === scope ? parent + "/task/" + taskId
    : "#product/boards/" + boardFor[target] + "?" + new URLSearchParams({ task: taskId, workspace: workspaceFor(target) });
  if (destination === source) return;
  history.pushState({ source, taskDestination: destination }, "", destination);
  window.dispatchEvent(new Event("hashchange"));
}

export function replaceRoute(hash: string) {
  history.replaceState(null, "", hash);
  window.dispatchEvent(new Event("hashchange"));
}
