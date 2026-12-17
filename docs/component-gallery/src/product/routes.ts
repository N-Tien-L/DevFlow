import { reviews } from "@/sections/dashboardReviews";
import type { Page, Scope } from "./contract";

export const pages: Page[] = ["dashboard", "board", "backlog", "calendar", "sprint", "triage", "notifications", "settings"];
export type Route = { page: Page; scope: Scope; pr?: number; taskId?: string; invalid: boolean };

export function parseRoute(hash: string): Route {
  const parts = hash.split("/");
  parts.shift();
  const scope = parts[0] === "mobile" || parts[0] === "studio" ? parts.shift() as Scope : "core";
  const pr = scope === "core" && parts[0] === "triage" &&
    (parts[1] === "142" || reviews.some(r => String(r.id) === parts[1]))
    ? Number(parts.splice(1, 1)[0]) : undefined;
  const [page, kind, taskId] = parts;
  const known = pages.find(key => key === page);
  const detail = parts.length === 3 && kind === "task" && /^T-\d+$/.test(taskId);
  return {
    scope, pr, page: known ?? "dashboard", taskId: detail ? taskId : undefined,
    invalid: !known || (parts.length !== 1 && !detail),
  };
}

export function path(page: Page, scope: Scope = "core") {
  return "#product/" + (scope === "core" ? "" : scope + "/") + page;
}

// Tag only entries created by an in-app task click. A pasted deep link may
// have an unrelated previous page, so closing it must stay in the product.
export function showDetail(page: Page, taskId: string, pr?: number) {
  const source = path(page) + (pr ? "/" + pr : "");
  history.pushState({ source }, "", source + "/task/" + taskId);
  window.dispatchEvent(new Event("hashchange"));
}

export function replaceRoute(hash: string) {
  history.replaceState(null, "", hash);
  window.dispatchEvent(new Event("hashchange"));
}
