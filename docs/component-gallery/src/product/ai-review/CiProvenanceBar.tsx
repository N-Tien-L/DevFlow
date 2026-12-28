import { useState } from "react";
import { AlertTriangle, CheckCircle2, Clock, ShieldAlert, XCircle } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import {
  applyWebhookEvidenceEvent,
  INITIAL_CI_EVIDENCE,
  prIdentityKey,
  type CiEvidenceRecord,
  type CiRunState,
} from "./model";

const ciStatusLabels: Record<CiRunState, readonly [string, string]> = {
  PASSED: ["Đạt", "Passed"], FAILED: ["Thất bại", "Failed"], PENDING: ["Đang chờ", "Pending"], RUNNING: ["Đang chạy", "Running"], MISSING_LOG: ["Thiếu log", "Log missing"],
};

export function CiProvenanceBar() {
  const { t } = useGallery();
  const [records, setRecords] = useState<CiEvidenceRecord[]>(INITIAL_CI_EVIDENCE);
  const [selectedId, setSelectedId] = useState<string>(INITIAL_CI_EVIDENCE[0].id);
  const [feedback, setFeedback] = useState<string>("");

  const current = records.find((r) => r.id === selectedId) ?? records[0];

  function updateRecord(next: CiEvidenceRecord, msg: string) {
    setRecords((prev) => prev.map((r) => (r.id === next.id ? next : r)));
    setFeedback(msg);
  }

  function simulateLateWebhook() {
    const res = applyWebhookEvidenceEvent(current, {
      repositoryId: current.repositoryId,
      prNumber: current.prNumber,
      headSha: current.headSha,
      runId: "881",
      attempt: Math.max(0, current.attempt - 1),
      status: "PASSED",
      source: "provider_sample",
      logAvailable: true,
      updatedAt: "2026-12-22T08:00:00Z",
    });
    updateRecord(res.record, res.reason);
  }

  function simulateClientPromote() {
    const res = applyWebhookEvidenceEvent(current, {
      repositoryId: current.repositoryId,
      prNumber: current.prNumber,
      headSha: current.headSha,
      runId: current.runId,
      attempt: current.attempt,
      status: "PASSED",
      source: "provider_sample",
      logAvailable: true,
      updatedAt: new Date().toISOString(),
      clientOverride: true,
    });
    updateRecord(res.record, res.reason);
  }

  function simulateNewHead() {
    const res = applyWebhookEvidenceEvent(current, {
      repositoryId: current.repositoryId,
      prNumber: current.prNumber,
      headSha: current.headSha === "d4e5f6a" ? "7f4a21c" : "d4e5f6a",
      runId: "884",
      attempt: current.attempt + 1,
      status: "PENDING",
      source: "provider_sample",
      logAvailable: false,
      updatedAt: new Date().toISOString(),
    });
    updateRecord(res.record, res.reason);
  }

  function statusIcon(status: CiEvidenceRecord["status"]) {
    if (status === "FAILED") return <XCircle size={14} className="text-destructive" />;
    if (status === "PASSED") return <CheckCircle2 size={14} className="text-(--success)" />;
    if (status === "MISSING_LOG") return <AlertTriangle size={14} className="text-amber-600 dark:text-amber-400" />;
    return <Clock size={14} className="text-amber-600 dark:text-amber-400" />;
  }

  return (
    <section
      data-testid="b7-ci-provenance"
      className="min-w-0 space-y-3 rounded-xl border bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="space-y-0.5">
          <h3 className="text-sm font-semibold">
            {t("Bằng chứng CI", "CI evidence")}
          </h3>
          <p className="text-xs text-muted-foreground">
            {t(
              "Trạng thái lấy từ lần chạy CI của PR và chỉ thay đổi khi CI gửi kết quả mới.",
              "Status comes from the pull request’s CI run and changes only when CI reports a new result.",
            )}
          </p>
        </div>
        <DemoOnly><Badge variant="outline" data-testid="b7-gap041-deferred">
          <ShieldAlert size={12} className="mr-1" />
          {t("Phân công lỗi: chờ quyết định", "Failure ownership: awaiting decision")}
        </Badge></DemoOnly>
      </div>

      <div className="flex flex-wrap gap-2">
        {records.map((r) => (
          <Button
            key={r.id}
            size="sm"
            variant={r.id === current.id ? "default" : "outline"}
            data-testid={`b7-ci-record-${r.id}`}
            onClick={() => {
              setSelectedId(r.id);
              setFeedback("");
            }}
          >
            {statusIcon(r.status)}
            <span className="ml-1 font-mono text-xs">{prIdentityKey(r)}</span>
            <span className="ml-1 text-xs">a#{r.attempt}</span>
          </Button>
        ))}
      </div>

      <div className="grid gap-2 rounded-lg border bg-muted/40 p-3 text-xs sm:grid-cols-2">
        <div>
          <span className="text-muted-foreground">{t("Kho / PR / Head:", "Repo / PR / Head:")}</span>{" "}
          <code className="font-mono font-medium">
            {current.repository} #{current.prNumber} @ {current.headSha}
          </code>
        </div>
        <div>
          <span className="text-muted-foreground">{t("Lần chạy / Lần thử:", "Run / Attempt:")}</span>{" "}
          <code className="font-mono font-medium">
            #{current.runId} / #{current.attempt}
          </code>
        </div>
        <div>
          <span className="text-muted-foreground">{t("Trạng thái:", "Status:")}</span>{" "}
          <Badge variant="secondary" data-testid="b7-ci-status" data-ci-status={current.status}>{t(...ciStatusLabels[current.status])}</Badge>
          {!current.logAvailable && (
            <span className="ml-2 text-amber-600 dark:text-amber-400">
              {t("Chưa có log", "Log unavailable")}
            </span>
          )}
        </div>
        <div className="text-muted-foreground" data-testid="b7-ci-attribution">
          {t(current.attributionNote.replace("Commit author", "Tác giả commit").replace("PR author", "Tác giả PR"), current.attributionNote)}
        </div>
      </div>

      <DemoOnly><div className="flex flex-wrap gap-2">
        <Button size="sm" variant="outline" data-testid="b7-sim-late-webhook" onClick={simulateLateWebhook}>
          {t("Thử webhook muộn", "Simulate late webhook")}
        </Button>
        <Button size="sm" variant="outline" data-testid="b7-sim-client-promote" onClick={simulateClientPromote}>
          {t("Thử ép PASSED ở client", "Try client force PASSED")}
        </Button>
        <Button size="sm" variant="outline" data-testid="b7-sim-new-head" onClick={simulateNewHead}>
          {t("Nhận head mới", "Receive new head")}
        </Button>
      </div></DemoOnly>

      {feedback && (
        <p role="status" data-testid="b7-ci-feedback" className="rounded-lg bg-muted p-2 text-xs font-mono">
          {feedback}
        </p>
      )}
    </section>
  );
}
