import { useState } from "react";
import { ArrowLeft, ChevronRight, CircleCheck } from "lucide-react";
import { useGallery } from "@/gallery";
import { Button } from "@/components/ui/button";
import { Triage } from "@/sections/Triage";
import { reviews } from "@/sections/dashboardReviews";
import { incidentBranch, pipelineRun } from "@/sections/PipelineEvidence";
import { CiFailureClustersSection } from "@/product/repository-review/CiFailureClustersSection";
import { CiProvenanceBar } from "@/product/ai-review/CiProvenanceBar";

export function Runs({ pr }: { pr?: number }) {
  const { t, title, tasks, failure, openTask } = useGallery();
  const run = pipelineRun(failure, t);
  const [filter, setFilter] = useState("failed");
  const rows = [
    { id:142, task:"T-201", author:"Xuan Le", branch:incidentBranch,
      status:run.pending ? "running" : run.passed ? "passed" : "failed",
      Icon:run.Icon, tone:run.tone, label:run.id + " " + run.state },
    ...reviews.map(review => ({ ...review, status:"passed", Icon:CircleCheck,
      tone:"text-(--success)", label:t("CI đạt", "CI passed") })),
  ].map(row => ({ ...row, name:title(tasks.find(task => task.id === row.task)!) }));
  const selected = reviews.find(row => row.id === pr);
  const visible = rows.filter(row => filter === "all" || filter === row.status);
  const filters = [
    ["failed", t("Thất bại","Failed")], ["passed", t("Đạt","Passed")],
    ["all", t("Tất cả","All")],
  ];
  if (pr) return <div className="space-y-4">
    <a href="#product/triage" className="inline-flex items-center gap-2 text-sm text-muted-foreground hover:text-foreground">
      <ArrowLeft size={16}/>{t("Danh sách PR và CI", "Pull requests and CI")}
    </a>
    {selected ? <section className="space-y-4 rounded-xl border bg-card p-5">
      <div className="flex flex-wrap items-center gap-3 text-sm font-semibold">
        PR #{pr} · {selected.task}
        <span className="inline-flex items-center gap-1 text-(--success)"><CircleCheck size={16}/>{t("CI đạt","CI passed")}</span>
      </div>
      <h2 className="text-2xl font-bold wrap-anywhere">{rows.find(r => r.id === pr)?.name}</h2>
      <p className="text-sm wrap-anywhere">{selected.author} · <code>{selected.branch} → develop</code></p>
      <p className="text-sm">{selected.files} {t("tệp thay đổi","files changed")} · +{selected.added} / −{selected.removed} · {t("Chờ bạn duyệt", "Review requested")}</p>
      <Button variant="outline" onClick={() => openTask(selected.task)}>{t("Xem công việc","View task")}</Button>
    </section> : <Triage key={failure.attempts}/>}
  </div>;
  return <section data-runs className="space-y-5">
    <h2 className="text-2xl font-bold">{t("Phân tích AI","AI triage")}</h2>
    <div className="flex flex-wrap gap-1 border-b">
      {filters.map(([key, label]) => <button key={key} aria-pressed={filter === key}
        onClick={() => setFilter(key)}
        className="flex items-center gap-2 border-b-2 border-transparent px-2 py-3 text-sm font-medium text-muted-foreground hover:text-foreground aria-pressed:border-primary aria-pressed:text-foreground sm:px-4">
        {label}<span className="rounded-md bg-muted px-1.5 text-xs">{rows.filter(r => key === "all" || key === r.status).length}</span>
      </button>)}
    </div>
    <div className="divide-y overflow-hidden rounded-xl border bg-card">
      {visible.map(({ id, name, author, task, branch, tone, Icon, label }) =>
        <a key={id} data-pr={id} href={"#product/triage/" + id}
          className="flex items-center gap-3 p-4 hover:bg-muted/60 focus-visible:outline-offset-[-3px] sm:p-5">
          <div className="flex min-w-0 flex-1 flex-wrap items-center justify-between gap-3">
            <div className="min-w-0 space-y-1.5 wrap-anywhere">
              <h3 className="font-semibold"><span className="mr-2 text-primary">PR #{id}</span>{name}</h3>
              <p className="text-sm text-muted-foreground">{task} · {author} · <code className="text-xs">{branch}</code></p>
            </div>
            <span className={"inline-flex items-center gap-2 text-sm font-semibold " + tone}><Icon size={17}/>{label}</span>
          </div>
          <ChevronRight size={17} className="shrink-0 text-muted-foreground"/>
        </a>)}
      {!visible.length && <div className="space-y-3 p-8 text-center">
        <p role="status">{t("Không có PR nào có CI thất bại.", "No pull requests with failed CI.")}</p>
        <Button variant="outline" onClick={() => setFilter("all")}>{t("Xem tất cả","View all")}</Button>
      </div>}
    </div>
    <CiProvenanceBar />
    <CiFailureClustersSection />
  </section>;
}
