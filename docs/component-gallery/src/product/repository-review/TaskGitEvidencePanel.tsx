import { useEffect, useState } from "react";
import {
  AlertTriangle,
  ArrowUpRight,
  CheckCircle2,
  Clock,
  GitCommitHorizontal,
  GitPullRequest,
  RefreshCw,
  ShieldAlert,
  XCircle,
} from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import {
  applyHeadChecks,
  getTaskGitActivity,
  isSafeHttpUrl,
  type CiStatus,
  type EvidenceProvenance,
  type PrCheckItem,
  type TaskGitActivity,
} from "./model";

function ciTone(status: CiStatus): string {
  switch (status) {
    case "FAILED":
      return "text-destructive";
    case "PASSED":
      return "text-(--success)";
    case "RUNNING":
    case "PENDING":
      return "text-amber-600 dark:text-amber-400";
    default:
      return "text-muted-foreground";
  }
}

function CiIcon({ status }: { status: CiStatus }) {
  if (status === "FAILED") return <XCircle size={14} className="text-destructive" />;
  if (status === "PASSED") return <CheckCircle2 size={14} className="text-(--success)" />;
  return <Clock size={14} className="text-muted-foreground" />;
}

function ProvenanceBadge({ provenance }: { provenance: EvidenceProvenance }) {
  const { t } = useGallery();
  return provenance === "simulated_run" ? (
    <DemoOnly><Badge variant="outline" data-testid="b6-provenance-simulated" className="text-[10px]">
      {t("Run mô phỏng", "Simulated run")}
    </Badge></DemoOnly>
  ) : (
    <DemoOnly><Badge variant="secondary" data-testid="b6-provenance-provider" className="text-[10px]">
      {t("Provider mẫu", "Sample provider")}
    </Badge></DemoOnly>
  );
}

export interface TaskGitEvidencePanelProps {
  workspaceId?: string;
  taskId: string;
  onOpenClusters?: (repositoryId: string) => void;
  onOpenTriage?: () => void;
}

export function TaskGitEvidencePanel({
  workspaceId = "devflow",
  taskId,
  onOpenClusters,
  onOpenTriage,
}: TaskGitEvidencePanelProps) {
  const { t } = useGallery();
  const [commitsLimit, setCommitsLimit] = useState(2);
  const [simulateDown, setSimulateDown] = useState(false);
  const [activity, setActivity] = useState<TaskGitActivity | null>(null);
  const [error, setError] = useState<string>("");
  const [selectedHeadByPr, setSelectedHeadByPr] = useState<Record<string, string>>({});
  const [checksOverrideByPr, setChecksOverrideByPr] = useState<Record<string, PrCheckItem[]>>({});
  const [staleDroppedNote, setStaleDroppedNote] = useState<string>("");

  function load(opts?: { limit?: number; down?: boolean }) {
    const res = getTaskGitActivity(workspaceId, taskId, {
      commitsLimit: opts?.limit ?? commitsLimit,
      prsLimit: 10,
      simulateProviderDown: opts?.down ?? simulateDown,
    });
    if (!res.ok) {
      setError(`${res.code}: ${res.message}`);
      return;
    }
    setError("");
    setActivity(res.data);
  }

  useEffect(() => {
    setCommitsLimit(2);
    setSelectedHeadByPr({});
    setChecksOverrideByPr({});
    setStaleDroppedNote("");
    setSimulateDown(false);
    load({ limit: 2, down: false });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [workspaceId, taskId]);

  function simulateLateStaleCheck(prKey: string, currentHeadSha: string, oldHeadSha: string) {
    const incoming = {
      headSha: oldHeadSha,
      checks: [
        {
          id: "late-stale",
          name: "ci/late-stale-check",
          status: "PASSED" as CiStatus,
          headSha: oldHeadSha,
          attempt: 1,
          url: "https://github.com/devflow/web/actions/runs/000",
          completedAt: new Date().toISOString(),
          provenance: "provider_sample" as EvidenceProvenance,
        },
      ],
    };
    const applied = applyHeadChecks(currentHeadSha, incoming);
    if (applied === null) {
      setStaleDroppedNote(
        t(
          `Đã bỏ qua check cũ về muộn (${oldHeadSha} ≠ head hiện tại ${currentHeadSha}).`,
          `Ignored late stale check (${oldHeadSha} ≠ active head ${currentHeadSha}).`,
        ),
      );
    } else {
      setChecksOverrideByPr((prev) => ({ ...prev, [prKey]: applied }));
    }
  }

  return (
    <section
      data-testid="b6-task-git-evidence"
      className="min-w-0 space-y-3 rounded-xl border border-border bg-card p-4 text-sm sm:p-5"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="text-base font-semibold">{t("Git và CI", "Git and CI")}</h3>
        <div className="flex flex-wrap items-center gap-1.5">
          <DemoOnly><Button
            type="button"
            variant="ghost"
            size="sm"
            data-testid="b6-git-toggle-down"
            onClick={() => {
              const next = !simulateDown;
              setSimulateDown(next);
              load({ down: next });
            }}
          >
            {simulateDown ? t("Bật lại provider", "Restore provider") : t("Thử lỗi provider", "Simulate down")}
          </Button></DemoOnly>
          {onOpenTriage && (
            <Button type="button" variant="outline" size="sm" onClick={onOpenTriage}>
              {t("Mở triage CI", "Open CI triage")}
              <ArrowUpRight data-icon="inline-end" />
            </Button>
          )}
        </div>
      </div>

      {error && (
        <div
          role="alert"
          data-testid="b6-git-error"
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-3 text-xs text-destructive"
        >
          <span className="flex items-center gap-1.5">
            <AlertTriangle size={14} />
            {error}
          </span>
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() => {
              setSimulateDown(false);
              load({ down: false });
            }}
          >
            <RefreshCw data-icon="inline-start" />
            {t("Thử lại", "Retry")}
          </Button>
        </div>
      )}

      {staleDroppedNote && (
        <p role="status" data-testid="b6-stale-dropped" className="rounded-lg bg-muted p-2 text-xs text-muted-foreground">
          {staleDroppedNote}
        </p>
      )}

      {!error && activity && activity.pullRequests.length === 0 && activity.commits.length === 0 && (
        <p data-testid="b6-git-empty" className="text-xs text-muted-foreground">
          {t("Chưa có PR hoặc commit liên kết với công việc này.", "No pull requests or commits linked to this task.")}
        </p>
      )}

      {!error && activity && activity.pullRequests.length > 0 && (
        <div className="space-y-3">
          {activity.pullRequests.map((pr) => {
            const activeHead = selectedHeadByPr[pr.prKey] ?? pr.headSha;
            const checks = checksOverrideByPr[pr.prKey] ?? pr.checksByHead[activeHead] ?? [];
            const reviews = pr.reviewsByHead[activeHead] ?? [];
            const safePrUrl = isSafeHttpUrl(pr.url);
            const olderHead = pr.availableHeads.find((h) => h !== activeHead);
            return (
              <div
                key={pr.prKey}
                data-testid={`b6-pr-${pr.prKey}`}
                className="space-y-2 rounded-lg border bg-background/60 p-3"
              >
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <GitPullRequest size={14} className="shrink-0" />
                      {safePrUrl ? (
                        <a
                          href={pr.url}
                          target="_blank"
                          rel="noopener noreferrer"
                          className="font-semibold hover:underline"
                        >
                          {pr.repositoryName}#{pr.number}
                        </a>
                      ) : (
                        <span className="font-semibold">{pr.repositoryName}#{pr.number}</span>
                      )}
                      <ProvenanceBadge provenance={pr.provenance} />
                      {pr.stale && (
                        <Badge variant="outline" data-testid={`b6-pr-stale-${pr.prKey}`} className="text-[10px] text-amber-600">
                          {t("Dữ liệu cũ", "Stale")}
                        </Badge>
                      )}
                    </div>
                    <p className="text-xs font-medium wrap-break-word">{pr.title}</p>
                    <p className="font-mono text-[11px] text-muted-foreground">
                      {pr.branch} → {pr.baseBranch} · head {activeHead}
                    </p>
                  </div>
                  <span className={"inline-flex items-center gap-1 text-xs font-semibold " + ciTone(pr.ciStatus)}>
                    <CiIcon status={pr.ciStatus} />
                    {pr.ciStatus}
                  </span>
                </div>

                {pr.availableHeads.length > 1 && (
                  <div className="flex flex-wrap items-center gap-1.5">
                    <span className="text-[11px] text-muted-foreground">{t("Head:", "Head:")}</span>
                    {pr.availableHeads.map((sha) => (
                      <Button
                        key={sha}
                        type="button"
                        size="sm"
                        variant={activeHead === sha ? "secondary" : "outline"}
                        data-testid={`b6-head-${pr.prKey}-${sha}`}
                        className="h-6 px-2 font-mono text-[11px]"
                        onClick={() => {
                          setSelectedHeadByPr((prev) => ({ ...prev, [pr.prKey]: sha }));
                          setChecksOverrideByPr((prev) => {
                            const next = { ...prev };
                            delete next[pr.prKey];
                            return next;
                          });
                          setStaleDroppedNote("");
                        }}
                      >
                        {sha}
                      </Button>
                    ))}
                    {olderHead && (
                      <DemoOnly><Button
                        type="button"
                        variant="ghost"
                        size="sm"
                        data-testid={`b6-late-check-${pr.prKey}`}
                        className="h-6 px-2 text-[11px]"
                        onClick={() => simulateLateStaleCheck(pr.prKey, activeHead, olderHead)}
                      >
                        {t("Thử check cũ về muộn", "Simulate late check")}
                      </Button></DemoOnly>
                    )}
                  </div>
                )}

                <div className="space-y-1 border-t pt-2 text-xs">
                  {checks.map((chk) => (
                    <div key={chk.id} className="flex flex-wrap items-center justify-between gap-2">
                      <span className="inline-flex min-w-0 items-center gap-1.5">
                        <CiIcon status={chk.status} />
                        <span className="truncate font-mono text-[11px]">{chk.name}</span>
                        <span className="text-[10px] text-muted-foreground">#{chk.attempt}</span>
                        <ProvenanceBadge provenance={chk.provenance} />
                      </span>
                      <span className={ciTone(chk.status)}>{chk.status}</span>
                    </div>
                  ))}
                  {reviews.length > 0 && (
                    <p className="text-[11px] text-muted-foreground">
                      {t("Review:", "Reviews:")}{" "}
                      {reviews.map((r) => `${r.reviewer} (${r.state})`).join(" · ")}
                    </p>
                  )}
                </div>

                {onOpenClusters && (
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    data-testid={`b6-open-clusters-${pr.repositoryId}`}
                    className="h-7 px-2 text-xs"
                    onClick={() => onOpenClusters(pr.repositoryId)}
                  >
                    {t(`Xem cụm lỗi ${pr.repositoryName}`, `View ${pr.repositoryName} clusters`)}
                    <ArrowUpRight data-icon="inline-end" />
                  </Button>
                )}
              </div>
            );
          })}
        </div>
      )}

      {!error && activity && activity.commits.length > 0 && (
        <div className="space-y-2 border-t pt-3">
          <div className="flex items-center justify-between text-xs font-semibold text-muted-foreground">
            <span className="inline-flex items-center gap-1.5">
              <GitCommitHorizontal size={14} />
              {t("Commit", "Commits")} ({activity.commits.length}/{activity.commitsTotal})
            </span>
          </div>
          <ul className="space-y-1.5 text-xs">
            {activity.commits.map((commit) => {
              const safe = isSafeHttpUrl(commit.url);
              return (
                <li key={commit.sha} className="flex flex-wrap items-center justify-between gap-2 rounded-md border px-2.5 py-1.5">
                  <div className="min-w-0 flex-1">
                    <span className="mr-1.5 font-mono text-[11px] text-primary">{commit.sha}</span>
                    <span className="wrap-break-word">{commit.message}</span>
                    <span className="ml-1.5 text-[11px] text-muted-foreground">· {commit.repositoryName}</span>
                  </div>
                  {safe ? (
                    <a
                      href={commit.url}
                      target="_blank"
                      rel="noopener noreferrer"
                      className="text-[11px] text-primary hover:underline"
                    >
                      {t("Liên kết", "Link")}
                    </a>
                  ) : (
                    <span
                      data-testid={`b6-blocked-url-${commit.sha}`}
                      className="inline-flex items-center gap-1 text-[11px] text-amber-600"
                    >
                      <ShieldAlert size={12} />
                      {t("URL không tin cậy đã chặn", "Untrusted URL blocked")}
                    </span>
                  )}
                </li>
              );
            })}
          </ul>
          {activity.commits.length < activity.commitsTotal && (
            <Button
              type="button"
              variant="outline"
              size="sm"
              data-testid="b6-commits-more"
              onClick={() => {
                const nextLimit = commitsLimit + 2;
                setCommitsLimit(nextLimit);
                load({ limit: nextLimit });
              }}
            >
              {t("Xem thêm commit", "Load more commits")}
            </Button>
          )}
        </div>
      )}
    </section>
  );
}
