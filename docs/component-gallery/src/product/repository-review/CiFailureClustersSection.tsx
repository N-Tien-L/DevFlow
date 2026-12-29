import { useEffect, useMemo, useRef, useState } from "react";
import { AlertTriangle, Layers, Send } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import {
  createInitialClusters,
  createInitialRepoState,
  listFailureClusters,
  listWorkspaceConnections,
  failedRuns,
  submitSampleFailure,
  type CiFailureCluster,
  type CiFailureClusterPage,
} from "./model";

const methods = {
  EXACT_SIGNATURE: ["Trùng chữ ký", "Same signature"],
  EMBEDDING_SIMILARITY: ["Tương đồng ngữ nghĩa", "Similar meaning"],
  LEXICAL_FALLBACK: ["Tương đồng từ ngữ", "Similar wording"],
} as const;

export interface CiFailureClustersSectionProps {
  workspaceId?: string;
  initialRepositoryId?: string;
}

export function CiFailureClustersSection({
  workspaceId = "devflow",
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
  const [simulateFallback, setSimulateFallback] = useState(false);
  const [sent, setSent] = useState<string[]>([]);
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

  const runs = failedRuns.filter(run => run.repositoryId === repositoryId);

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

  function handleSubmit(run: typeof failedRuns[number]) {
    setError("");
    setSubmitNote("");
    const res = submitSampleFailure(clusters, repoState.connections, seenReqIds.current, {
      workspaceId,
      repositoryId,
      signature: run.signature,
      sampleLog: run.log,
      clientRequestId: run.failureId,
      simulateFallback,
    });
    if (!res.ok) {
      setError(`${res.code}: ${res.message}`);
      return;
    }
    seenReqIds.current = res.data.seenRequestIds;
    setClusters(res.data.clusters);
    setSent(previous => [...new Set([...previous, run.failureId])]);
    const { deduplicated, similarity } = res.data.submission;
    const match = similarity === null ? "" : ` · ${Math.round(similarity * 100)}%`;
    setSubmitNote(
      deduplicated
        ? t(`CI #${run.run} đã được phân nhóm trước đó.`, `CI #${run.run} was already grouped.`)
        : t(`Đã phân nhóm CI #${run.run}${match}.`, `Grouped CI #${run.run}${match}.`),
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
              `Các lần CI thất bại có cùng nguyên nhân được gom thành một cụm.`,
              `CI failures with the same cause are grouped into one cluster.`,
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
                      {t(methods[cluster.method][0], methods[cluster.method][1])}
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

      {runs.length > 0 && (
        <div className="grid gap-2 border-t pt-3">
          <h4 className="text-xs font-semibold">{t("Lần chạy lỗi có thể phân nhóm", "Failed runs you can group")}</h4>
          <ul className="divide-y rounded-lg border">
            {runs.map(run => {
              const label = `CI #${run.run} · ${t("lần", "attempt")} ${run.attempt}`;
              const done = sent.includes(run.failureId);
              return <li key={run.failureId} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-xs">
                <span className="font-medium">{label}</span>
                <Button type="button" size="sm" variant="outline" data-testid={`b6-cluster-submit-${run.failureId}`}
                  aria-label={`${done ? t("Kiểm tra trạng thái", "Check status") : t("Gửi phân nhóm", "Send for grouping")} · ${label}`}
                  onClick={() => handleSubmit(run)}>
                  <Send data-icon="inline-start"/>{done ? t("Kiểm tra trạng thái", "Check status") : t("Gửi phân nhóm", "Send for grouping")}
                </Button>
              </li>;
            })}
          </ul>
          <DemoOnly><label className="flex items-center gap-2 text-xs text-muted-foreground">
            <input type="checkbox" checked={simulateFallback} onChange={event => setSimulateFallback(event.target.checked)} className="accent-primary"/>
            {t("Mô phỏng fallback", "Simulate fallback")}
          </label></DemoOnly>
        </div>
      )}
    </section>
  );
}
