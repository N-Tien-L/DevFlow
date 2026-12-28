import { useState } from "react";
import { CircleCheck, CircleX, CircleMinus, ChevronDown, Clock3 } from "lucide-react";
import { useGallery, type Translate } from "@/gallery";
import { cn } from "@/lib/utils";
import type { Failure } from "./failure";

export const incidentBranch = "fix/board-reconnect";

export function pipelineRun(failure: Failure, t: Translate) {
  const passed = failure.phase === "resolved";
  const pending = failure.phase === "checking";
  return {
    id: "CI #" + (882 + failure.attempts),
    state: passed ? t("đạt", "passed") : pending ? t("đang chạy", "running") : t("thất bại", "failed"),
    tone: passed ? "text-(--success)" : pending ? "text-(--warning)" : "text-destructive",
    Icon: passed ? CircleCheck : pending ? Clock3 : CircleX,
    passed,
    pending,
  };
}

export function PipelineEvidence() {
  const { t, product, failure } = useGallery();
  const [job, setJob] = useState(2);
  const run = pipelineRun(failure, t);
  const passed = product && run.passed;
  const pending = product && run.pending;
  const green = t("Đạt", "Passed");
  const stages = [
    ["Lint", "14s", "eslint src --max-warnings 0\n0 errors · 0 warnings"],
    ["TypeScript", "23s", "tsc --noEmit\nExit code 0"],
    ["Unit tests", pending ? "—" : "51s", passed
      ? "PASS  reconnect / restores moved card\n127 passed · 0 failed"
      : t("Đang chạy board-sync.test.ts…", "Running board-sync.test.ts…")],
    ["Build", passed ? "12s" : "—", passed ? "Build completed · Exit code 0" : pending
      ? t("Đang chờ Unit tests.", "Waiting for Unit tests.")
      : t("Bỏ qua vì Unit tests thất bại.", "Skipped because Unit tests failed.")],
  ];
  const labels = [green, green, passed ? green : pending ? t("Đang chạy", "Running") : t("Thất bại", "Failed"),
    passed ? green : pending ? t("Đang chờ", "Queued") : t("Bỏ qua", "Skipped")];
  const Status = product ? run.Icon : CircleX;
  return <section className="min-w-0 overflow-hidden rounded-xl border bg-card text-sm">
    <div className="flex flex-wrap items-center justify-between gap-2 px-4 py-3">
      <h3 className={cn("flex items-center gap-2 font-bold", product ? run.tone : "text-destructive")}>
        <Status size={17}/>{product ? run.id + " " + run.state : t("CI #882 thất bại","CI #882 failed")}
      </h3>
      <span className="text-xs text-muted-foreground">
        {(!product || !failure.attempts) && "10:42 · 1m 28s · "}
        {t("Lần chạy", "Attempt")} {product ? failure.attempts + 1 : 1}
      </span>
    </div>
    <div className="grid grid-cols-2 border-y bg-muted/30 @min-[32rem]:grid-cols-4">
      {stages.map(([name,time],i)=>{
        const Icon = i===2 && !passed ? (pending ? Clock3 : CircleX) : i===3 && !passed ? CircleMinus : CircleCheck;
        const tone = i===2 && !passed ? (pending ? run.tone : "text-destructive")
          : i===3 && !passed ? "text-muted-foreground" : "text-(--success)";
        return <button key={name} type="button" aria-pressed={job===i} onClick={()=>setJob(i)}
          className={cn("flex items-start gap-2 border-b-2 px-3 py-3 text-left text-xs hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-primary",job===i?"border-primary bg-primary/5":"border-transparent")}>
          <Icon size={16} className={cn("shrink-0", tone)}/>
          <span className="grid gap-1"><b>{name}</b><span className="text-muted-foreground">{labels[i]} · {time}</span></span>
        </button>
      })}
    </div>
    <div className="p-4" aria-live="polite">
      {job!==2 || passed || pending ? <pre className="rounded-lg bg-muted p-4 font-mono text-xs leading-6 whitespace-pre-wrap wrap-anywhere">{stages[job][2]}</pre> :
      <>
        <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
          <b>board-sync.test.ts:84</b>
          <span className="text-xs text-muted-foreground">{t("126 đạt · 1 thất bại","126 passed · 1 failed")}</span>
        </div>
        <div className="rounded-lg bg-[#202022] py-3 font-mono text-xs leading-6 text-stone-200">
          {["FAIL  reconnect / restores moved card","AssertionError: column mismatch","Expected: progress","Received: backlog","at board-sync.test.ts:84:26"].map((line,i)=>
            <div key={line} className={cn("flex gap-3 px-3",i===2 && "text-emerald-300",i===3 && "bg-rose-400/10 text-rose-300")}>
              <span aria-hidden className="select-none text-stone-400">{80+i}</span><span className="wrap-anywhere">{line}</span>
            </div>)}
        </div>
        <details className="group mt-2">
          <summary className="flex min-h-10 cursor-pointer items-center justify-between gap-2 font-semibold">
            {t("Nhật ký kết nối STOMP","STOMP connection log")} <ChevronDown size={16} className="group-open:rotate-180"/>
          </summary>
          <pre className="rounded-lg bg-muted p-3 text-xs leading-6 whitespace-pre-wrap wrap-anywhere">{`+000ms  move → progress
+034ms  socket disconnected
+110ms  reconnect started
+119ms  refreshBoard() → backlog
+207ms  STOMP CONNECTED
+220ms  assert column → FAIL`}</pre>
        </details>
      </>}
    </div>
  </section>
}
