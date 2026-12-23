import { useEffect, useMemo, useRef, useState } from "react";
import { AlertTriangle, Layers, Send } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import {
  createInitialClusters,
  createInitialRepoState,
  listFailureClusters,
  listWorkspaceConnections,
  submitSampleFailure,
  type CiFailureCluster,
  type CiFailureClusterPage,
  type RepoRole,
} from "./model";

export interface CiFailureClustersSectionProps {
  workspaceId?: string;
  role?: RepoRole;
  initialRepositoryId?: string;
}

export function CiFailureClustersSection({
  workspaceId = "devflow",
  role = "OWNER",
  initialRepositoryId,
}: CiFailureClustersSectionProps) {
  const { t } = useGallery();
  const repoState = useMemo(() => createInitialRepoState(), []);
  const repos = useMemo(
    () => listWorkspaceConnections(repoState.connections, workspaceId),
    [repoState.connections, workspaceId],
  );
  const [clusters, setClusters] = useState<CiFailureCluster[]>(() => createInitialClusters());
  const seenReqIds = useRef<Set<string>>(new Set());
  const reqToken = useRef(0);

  const [repositoryId, setRepositoryId] = useState<string>(
    initialRepositoryId && repos.some((r) => r.id === initialRepositoryId)
      ? initialRepositoryId
      : repos[0]?.id ?? "",
  );
  const [page, setPage] = useState(0);
  const [pageData, setPageData] = useState<CiFailureClusterPage | null>(null);
  const [error, setError] = useState("");
  const [signature, setSignature] = useState("");
  const [sampleLog, setSampleLog] = useState("");
  const [simulateFallback, setSimulateFallback] = useState(false);
  const [lastReqId, setLastReqId] = useState<string>("");
  const [submitNote, setSubmitNote] = useState<string>("");

  useEffect(() => {
    const nextRepo =
      initialRepositoryId && repos.some((r) => r.id === initialRepositoryId)
        ? initialRepositoryId
        : repos[0]?.id ?? "";
    setRepositoryId(nextRepo);
    setPage(0);
    setPageData(null);
    setError("");
    setSubmitNote("");
  }, [workspaceId, initialRepositoryId, repos]);

  // Guard against stale results when switching repository mid-query.
  useEffect(() => {
    const token = ++reqToken.current;
    if (!repositoryId) {
      setPageData(null);
      return;
    }
    const res = listFailureClusters(clusters, repoState.connections, {
      workspaceId,
      repositoryId,
      page,
      size: 2,
    });
    if (token !== reqToken.current) return;
    if (!res.ok) {
      setPageData(null);
      setError(`${res.code}: ${res.message}`);
      return;
    }
    setError("");
    setPageData(res.data);
  }, [clusters, repoState.connections, workspaceId, repositoryId, page]);

  function handleSubmit(event: React.FormEvent, reuseLastId = false) {
    event.preventDefault();
    setError("");
    setSubmitNote("");
    const clientRequestId = reuseLastId && lastReqId ? lastReqId : `req-${Date.now()}`;
    const res = submitSampleFailure(clusters, repoState.connections, seenReqIds.current, {
      workspaceId,
      repositoryId,
      signature,
      sampleLog,
      clientRequestId,
      simulateFallback,
    });
    if (!res.ok) {
      setError(`${res.code}: ${res.message}`);
      return;
    }
    seenReqIds.current = res.data.seenRequestIds;
    setClusters(res.data.clusters);
    setLastReqId(clientRequestId);
    setSubmitNote(
      res.data.submission.deduplicated
        ? t(
            `Đã chặn gửi trùng (${clientRequestId}) · giữ nguyên cụm hiện có.`,
            `Duplicate prevented (${clientRequestId}) · kept existing cluster.`,
          )
        : t(
            `Đã ghi nhận lỗi (${res.data.submission.method}${res.data.submission.similarity !== null ? ` · ${Math.round(res.data.submission.similarity * 100)}%` : ""}).`,
            `Recorded failure (${res.data.submission.method}${res.data.submission.similarity !== null ? ` · ${Math.round(res.data.submission.similarity * 100)}%` : ""}).`,
          ),
    );
  }

  return (
    <section data-testid="b6-ci-clusters" className="space-y-4 rounded-xl border bg-card p-4 text-sm sm:p-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="space-y-0.5">
          <h3 className="flex items-center gap-2 text-base font-semibold">
            <Layers size={16} />
            {t("Cụm lỗi CI theo repository", "CI failure clusters by repository")}
          </h3>
          <p className="text-xs text-muted-foreground">
            {t(
              `Workspace: ${workspaceId} · Vai trò: ${role} · Dữ liệu mô phỏng cục bộ.`,
              `Workspace: ${workspaceId} · Role: ${role} · Local simulated data.`,
            )}
          </p>
        </div>
        {repos.length > 0 && (
          <select
            aria-label={t("Chọn kho mã", "Select repository")}
            data-testid="b6-cluster-repo-select"
            value={repositoryId}
            onChange={(e) => {
              setPageData(null);
              setRepositoryId(e.target.value);
              setPage(0);
              setSubmitNote("");
            }}
            className="min-h-9 rounded-lg border bg-background px-3 text-xs font-medium"
          >
            {repos.map((r) => (
              <option key={r.id} value={r.id}>
                {r.fullName}
              </option>
            ))}
          </select>
        )}
      </div>

      {error && (
        <div
          role="alert"
          data-testid="b6-cluster-error"
          className="flex items-center gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-3 text-xs text-destructive"
        >
          <AlertTriangle size={14} />
          {error}
        </div>
      )}

      {submitNote && (
        <p role="status" data-testid="b6-cluster-status" className="rounded-lg bg-muted p-2.5 text-xs">
          {submitNote}
        </p>
      )}

      {pageData && (
        <div className="space-y-2.5">
          {pageData.items.length === 0 ? (
            <p className="text-xs text-muted-foreground">
              {t("Chưa có cụm lỗi nào cho kho mã này.", "No failure clusters for this repository.")}
            </p>
          ) : (
            pageData.items.map((cluster) => (
              <article
                key={cluster.id}
                data-testid={`b6-cluster-card-${cluster.id}`}
                className="space-y-1.5 rounded-lg border bg-background/60 p-3"
              >
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h4 className="font-semibold wrap-break-word">{cluster.title}</h4>
                  <div className="flex flex-wrap items-center gap-1.5">
                    <Badge variant="secondary">{cluster.count}x</Badge>
                    <Badge variant="outline" className="text-[10px]">
                      {cluster.method}
                      {cluster.similarity !== null ? ` · ${Math.round(cluster.similarity * 100)}%` : ""}
                    </Badge>
                  </div>
                </div>
                <p className="font-mono text-[11px] text-muted-foreground">{cluster.signature}</p>
                {cluster.fallbackReason && (
                  <p className="text-[11px] text-amber-600 dark:text-amber-400">
                    {t("Fallback:", "Fallback:")} {cluster.fallbackReason}
                  </p>
                )}
                <p className="text-[11px] text-muted-foreground">
                  {cluster.runIds.join(" · ")}
                </p>
              </article>
            ))
          )}

          <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className="text-muted-foreground">
              {t(`Trang ${pageData.page + 1} · Tổng ${pageData.total} cụm`, `Page ${pageData.page + 1} · Total ${pageData.total} clusters`)}
            </span>
            <div className="flex gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={pageData.page === 0}
                onClick={() => setPage((p) => Math.max(0, p - 1))}
              >
                {t("Trước", "Prev")}
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={!pageData.hasNext}
                data-testid="b6-cluster-next"
                onClick={() => setPage((p) => p + 1)}
              >
                {t("Sau", "Next")}
              </Button>
            </div>
          </div>
        </div>
      )}

      {repos.length > 0 && (
        <form onSubmit={(e) => handleSubmit(e, false)} className="grid gap-2 border-t pt-3">
          <p className="text-xs font-semibold">{t("Gửi lỗi mẫu để gom cụm", "Submit sample failure")}</p>
          <input
            data-testid="b6-cluster-sig-input"
            type="text"
            placeholder={t("Chữ ký lỗi (ví dụ: timeout: auth-session)", "Failure signature (e.g. timeout: auth-session)")}
            value={signature}
            onChange={(e) => setSignature(e.target.value)}
            className="min-h-9 rounded-lg border bg-background px-3 text-xs"
          />
          <input
            data-testid="b6-cluster-log-input"
            type="text"
            placeholder={t("Dòng log mẫu", "Sample log line")}
            value={sampleLog}
            onChange={(e) => setSampleLog(e.target.value)}
            className="min-h-9 rounded-lg border bg-background px-3 text-xs"
          />
          <div className="flex flex-wrap items-center justify-between gap-2">
            <label className="flex items-center gap-2 text-xs text-muted-foreground">
              <input
                type="checkbox"
                checked={simulateFallback}
                onChange={(e) => setSimulateFallback(e.target.checked)}
                className="accent-primary"
              />
              {t("Mô phỏng fallback", "Simulate fallback")}
            </label>
            <div className="flex flex-wrap gap-2">
              {lastReqId && (
                <Button
                  type="button"
                  variant="outline"
                  size="sm"
                  data-testid="b6-cluster-retry-dup"
                  onClick={(e) => handleSubmit(e, true)}
                >
                  {t("Gửi lại (test trùng)", "Retry (dedupe)")}
                </Button>
              )}
              <Button type="submit" size="sm" data-testid="b6-cluster-submit">
                <Send data-icon="inline-start" />
                {t("Gửi lỗi mẫu", "Submit")}
              </Button>
            </div>
          </div>
        </form>
      )}
    </section>
  );
}
