import type { Translate } from "@/gallery";

export type Failure = {
  source: string;
  actor: string;
  owner: string;
  phase: "pending" | "active" | "checking" | "resolved";
  transfer: string;
  helper: string;
  attempts: number;
  fixes?: {
    ci: number;
    actor: string;
    submitted: string;
    analyzed: boolean;
    decisions: string[];
    result?: { passed: boolean; time: string };
  }[];
  history: { vi:string; en:string; time:string }[];
};

export function initialFailure(source="pr", assignee="TL"): Failure {
  const owner = source==="pr" ? "XL" : source==="commit" ? "AL" : source==="task" ? assignee : "";
  return {source, owner, actor:owner || "TL", phase:"pending", transfer:"", helper:"", attempts:0, history:[]};
}

export function failureLabel(f: Failure,t: Translate) {
  return {
    pending:f.owner ? t("Chờ tiếp nhận","Awaiting acceptance") : t("Chưa phân công","Unassigned"),
    active:t("Đang xử lý","In progress"),
    checking:t("Chờ CI xác nhận","Awaiting CI"),
    resolved:t("Đã giải quyết","Resolved"),
  }[f.phase];
}
