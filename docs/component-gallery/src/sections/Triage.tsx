import { FailureOwner } from "./FailureOwner";
import { FutureOnly } from "@/product/demo-mode";
import { useEffect, useState } from "react";
import { Check, CircleAlert, GitPullRequest, LoaderCircle, Sparkles } from "lucide-react";
import { incidentBranch, PipelineEvidence } from "./PipelineEvidence";
import { suggestions } from "./suggestions";
import { useGallery } from "@/gallery";
import { Button } from "@/components/ui/button";
import { CopyAction } from "./CopyAction";
import { teamMembers } from "./shared";

export function Triage() {
  const {
    reviewTask: task,
    reviewKey,
    title,
    t,
    status,
    date,
    openTask,
    accepted,
    notify,
    settings,
    setSettings,
    go,
    product,
    failure,
  } = useGallery();
  const [run, setRun] = useState<"idle" | "failed" | "running" | "error">("idle");

  const loading = run === "running" || run === "failed";
  const ci = 882 + (product ? failure.attempts : 0);
  const analysisKey = reviewKey + (product ? "review:" + ci : "review");
  const showAnalysis = !product || (failure.phase !== "resolved" && failure.phase !== "checking");
  const timeout = product && showAnalysis && settings.aiTimeout;
  useEffect(() => {
    if (!timeout) return;
    setRun("failed");
    setSettings(previous => {
      if (previous.aiTimeout !== timeout) return previous;
      const next = { ...previous };
      delete next.aiTimeout;
      delete next[analysisKey];
      return next;
    });
  }, [timeout, analysisKey, setSettings]);
  useEffect(() => {
    if (!loading) return;
    const timer = setTimeout(() => {
      if (run === "failed") setRun("error");
      else {
        setSettings((s) => ({ ...s, [analysisKey]: "ready" }));
        setRun("idle");
      }
    }, 650);
    return () => clearTimeout(timer);
  }, [run, loading, setSettings, analysisKey]);
  const lines = suggestions(t);
  const selected = lines.flatMap((_, i) =>
    settings[reviewKey + "suggest" + i] === "selected" ? [String(i)] : [],
  );
  const ready = settings[analysisKey] === "ready" && run === "idle";
  const diagnosis = t("Bảng nhận dữ liệu cũ ở mốc 119 ms. STOMP kết nối xong ở mốc 207 ms, muộn hơn 88 ms. Thẻ có thể trở về cột cũ nếu ứng dụng bỏ lỡ sự kiện di chuyển.","The board reads stale data at 119 ms. STOMP connects at 207 ms, 88 ms later. If the client misses the move event, the card may revert.");
  const caveat = t("Cần kiểm chứng xem connect() có đợi STOMP xác nhận hay chỉ mở socket. Nếu chỉ mở socket, hãy tải lại trong onConnect.","Verify that connect() waits for STOMP confirmation. If it only opens a socket, refresh inside onConnect instead.");
  const owner = teamMembers.find(member => member.initials === task.owner);
  const demoId = task.id.replace(/\D/g, "").padStart(12,"0").slice(-12);
  const command = `lookupTaskFailure(workspaceId="00000000-0000-4000-8000-000000000001", taskId="00000000-0000-4000-8001-${demoId}")`;
  const markdown = [
    "## " + t("Gợi ý sửa lỗi CI · Mô phỏng","CI remediation · Simulation"),
    task.id + " · PR #142 · CI #" + ci + (ci===882 ? " · 8c4a1de" : ""),
    diagnosis, t("Độ tin cậy trung bình","Medium confidence"),
    "### " + t("Các bước","Steps"),
    lines.map((line,i)=>`${i+1}. ${line}`).join("\n"),
    "### board-sync.ts",
    "```diff\n- connect();\n+ await connect();\n  await refreshBoard();\n```",
    "### " + t("Lưu ý","Caveat"), caveat,
  ].join("\n\n");
  function decide(action: "accept" | "ignore") {
    setSettings((previous) => ({
      ...previous,
      ...Object.fromEntries(selected.map((id) => [reviewKey + "suggest" + id, action])),
    }));
    notify(
      task.id +
        " · " +
        (action === "accept" ? "Đã thêm vào checklist" : "Đã bỏ qua đề xuất") +
        " (" +
        selected.length +
        ")",
      task.id +
        " · " +
        (action === "accept" ? "Added to checklist" : "Skipped suggestions") +
        " (" +
        selected.length +
        ")",
    );
  }
  const results = ready && (
          <div className="grid leading-relaxed @min-[54rem]:grid-cols-[1.15fr_1fr]">
            <AnalysisEvidence diagnosis={diagnosis} caveat={caveat}/>
            <div className="grid min-w-0 content-start gap-3 border-t p-5 @min-[54rem]:border-t-0 @min-[54rem]:border-l">
              <h4 className="text-base font-bold">
                {t("Danh sách kiểm tra", "Checklist")} · {accepted.length}/{lines.length}
              </h4>
              <p className="text-xs text-muted-foreground">{t("Chọn các việc cần thêm vào","Select items to add to")} {task.id}. {t("Diff chỉ để tham khảo.","Diff is preview only.")}</p>
              {lines.map((line, i) => {
                const key = reviewKey + "suggest" + i;
                const state = settings[key];
                return (
                  <label key={i} className="flex min-h-10 items-start gap-2">
                    {state === "accept" ? (
                      <Check className="shrink-0 text-(--success)" size={18} />
                    ) : (
                      <input
                        className="mt-1 size-4 shrink-0 accent-primary"
                        type="checkbox"
                        disabled={state === "ignore"}
                        checked={state === "selected"}
                        onChange={(e) => {
                          const value = e.target.checked ? "selected" : "";
                          setSettings((s) => ({ ...s, [key]: value }));
                        }}
                      />
                    )}
                    <span className={state === "ignore" ? "line-through" : ""}>
                      {line}
                      {state === "ignore" && t(" (đã bỏ qua)", " (skipped)")}
                    </span>
                  </label>
                );
              })}
              {lines.some((_,i)=>settings[reviewKey+"suggest"+i]==="ignore") && (
                <Button variant="outline" size="sm" onClick={()=>setSettings(previous=>{
                  const next={...previous};
                  lines.forEach((_,i)=>{
                    const key=reviewKey+"suggest"+i;
                    if(next[key]==="ignore") delete next[key];
                  });
                  return next;
                })}>{t("Khôi phục mục đã bỏ qua","Restore skipped items")}</Button>
              )}
              <div className="flex flex-wrap gap-2">
                <Button disabled={!selected.length} onClick={() => decide("accept")}>
                  {t("Thêm vào checklist", "Add to checklist")} ({selected.length})
                </Button>
                <Button disabled={!selected.length} variant="outline" onClick={() => decide("ignore")}>
                  {t("Bỏ qua", "Skip")}
                </Button>
                <Button variant="ghost" onClick={() => go("notifications")}>
                  {t("Xem thông báo", "View notifications")}
                </Button>
              </div>
              <div className="border-t pt-4">
              <CopyAction key={markdown} label={t("Sao chép hướng dẫn sửa lỗi","Copy fix instructions")} value={markdown}/>
              </div>
            </div>
          </div>
  );
  const overview = showAnalysis && (
    <section data-analysis={product && ready ? undefined : ""} className="min-w-0 overflow-hidden rounded-xl border bg-card text-sm">
        <header className="flex flex-wrap items-center justify-between gap-3 border-b bg-muted/30 px-5 py-3">
          <h3 className="flex items-center gap-2 text-base font-bold">
            <Sparkles className="size-5 text-primary" />
            {t("Phân tích lỗi CI","CI failure analysis")}
            {!product && <span className="text-xs font-medium text-muted-foreground">· {t("Mô phỏng","Simulation")}</span>}
          </h3>
          <div className="flex min-w-0 flex-wrap items-center gap-2">
            {!product && <span className="text-xs text-muted-foreground">{t("ID mẫu","Sample IDs")}</span>}
            <CopyAction key={command} label={t("Sao chép lệnh MCP","Copy MCP command")} value={command}/>
          </div>
        </header>
      {(!ready || product) && (
          <div className={product ? "grid gap-2 px-4 py-3" : "grid items-center gap-5 p-5 @min-[54rem]:grid-cols-[1fr_auto]"}>
            <div className="grid gap-2 leading-relaxed">
              <h4 className="text-base font-bold">{t("Thẻ quay về cột cũ sau khi kết nối lại", "Card returns to its previous column after reconnecting")}</h4>
              {!product && <p>{t("Bài kiểm thử chuyển thẻ sang Đang làm. Sau khi kết nối lại, bảng vẫn hiển thị Chờ làm.", "The test moves a card to In progress. After reconnecting, the board still shows Backlog.")}</p>}
              <p className="text-xs text-muted-foreground">
                {product ? "CI #" + ci : "PR #142"} · Unit tests · board-sync.ts · {t("Log lỗi và nhật ký STOMP","Failure log and STOMP trace")}
              </p>
            </div>
            {ready ? <a href="#ci-results" onClick={event => {
              event.preventDefault();
              document.getElementById("ci-results")?.focus();
            }} className="inline-flex min-h-8 items-center font-medium text-primary underline underline-offset-4">{t("Xem kết quả phân tích", "View analysis results")} ↓</a> : <div className="grid max-w-sm gap-2">
            <div className="flex flex-wrap gap-2">
              <Button disabled={loading} onClick={() => setRun("running")}>
                {loading ? <LoaderCircle className="motion-safe:animate-spin" /> : <Sparkles />}
                {loading
                  ? t("Đang phân tích…", "Analyzing…")
                  : run === "error"
                    ? t("Thử lại", "Retry")
                    : t("Phân tích bằng AI", "Analyze with AI")}
              </Button>
              {!product && <Button variant="outline" disabled={loading} onClick={() => setRun("failed")}>
                {t("Mô phỏng lỗi", "Simulate error")}
              </Button>}
            </div>
            {run === "error" && (
              <p role="alert" className="mt-3 text-sm text-destructive">
                {t("Phân tích quá thời gian. Hãy thử lại.", "Analysis timed out. Please retry.")}
              </p>
            )}
              <p role="status" className={product && !loading ? "sr-only" : "text-xs text-muted-foreground"}>
                {loading ? t("Đang đối chiếu thứ tự sự kiện…","Checking event order…") :
                  t("AI đề xuất cách sửa và checklist để bạn duyệt. Mã nguồn giữ nguyên.","Review the suggested fix and checklist. Source code stays unchanged.")}
              </p>
            </div>}
          </div>
      )}
      {!product && results}
    </section>
  );
  return (
    <div className="@container space-y-5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p className="mb-2 flex items-center gap-2 text-sm font-bold text-primary">
            <GitPullRequest size={16} /> {task.id} / PR #142
          </p>
          <h2 className="text-2xl font-bold">{title(task)}</h2>
          <p className="mt-1 text-sm text-muted-foreground">
            {t("Phụ trách task", "Task assignee")} · {owner?.name ?? t("Chưa giao","Unassigned")} · {status(task.column)} · {date(task.due)} · {product ? incidentBranch : "feat/board-reconnect"}{ci===882 && " · 8c4a1de"}
          </p>
        </div>
        <Button variant="outline" onClick={() => openTask(task.id)}>
          {t("Xem công việc", "View task")}
        </Button>
      </div>
      <div data-incident className={product
        ? "grid items-start gap-4 @min-[54rem]:grid-cols-[1.15fr_1fr]"
        : "grid gap-4 @min-[54rem]:grid-cols-[1.15fr_1fr]"}>
        <PipelineEvidence />
        <div className={product ? "@container grid min-w-0 gap-4" : "contents"}>
          <FutureOnly><FailureOwner key={product ? failure.actor : undefined} /></FutureOnly>
          {product && overview}
          {product && !showAnalysis && !!failure.fixes?.length && <div className="grid gap-2 rounded-xl border bg-card p-4 text-sm">
            <h3 className="font-semibold">{t("Kiểm thử lại","Retest")} · CI #{ci}</h3>
            <p>{failure.fixes[0].actor} · {t("Đã gửi bản sửa","Fix submitted")} · {failure.fixes[0].submitted}</p>
            <button className="w-fit text-primary underline underline-offset-4" onClick={()=>document.getElementById("ci-history")?.focus()}>
              {t("Xem lịch sử CI và bản sửa","View CI and fix history")} ↓
            </button>
          </div>}
        </div>
      </div>
      {!product && overview}
      {product && showAnalysis && ready && <section id="ci-results" tabIndex={-1} data-analysis className="scroll-mt-24 overflow-hidden rounded-xl border bg-card text-sm">
        <h3 className="border-b px-5 py-3 font-semibold">{t("Phân tích hiện tại","Current analysis")} · CI #{ci}</h3>
        {results}
      </section>}
      {product && !!failure.fixes?.length && <section id="ci-history" tabIndex={-1} className="scroll-mt-24 space-y-3">
        <h3 className="text-lg font-semibold">{t("Lịch sử CI và bản sửa","CI and fix history")}</h3>
        {failure.fixes.map((fix,index)=>{
          const outcome=fix.result;
          const count=fix.decisions.filter(state=>state==="accept").length;
          return <details key={fix.ci} data-archive={fix.ci} open={index===0 && !ready}
            className="overflow-hidden rounded-xl border bg-card text-sm">
            <summary className="cursor-pointer p-4 hover:bg-muted/50">
              <span className="inline-flex max-w-full flex-wrap items-center gap-2 align-middle">
                <strong>CI #{fix.ci} {t("thất bại","failed")}</strong>
                <span className="rounded-md bg-muted px-2 py-1 text-xs">{fix.analyzed ? t("Phân tích cũ","Previous analysis") : t("Chưa phân tích","Not analyzed")}</span>
                <span>→ {fix.actor} · {t("Gửi bản sửa","Fix submitted")} {fix.submitted}</span>
                <strong className={!outcome ? "text-(--warning)" : outcome.passed ? "text-(--success)" : "text-destructive"}>
                  → CI #{fix.ci+1} {!outcome ? t("đang chạy","running") : outcome.passed ? t("đạt","passed") : t("thất bại","failed")} {outcome?.time}
                </strong>
              </span>
            </summary>
            {fix.analyzed ? <div className="grid border-t leading-relaxed @min-[54rem]:grid-cols-[1.15fr_1fr]">
              <AnalysisEvidence diagnosis={diagnosis} caveat={caveat}/>
              <div className="space-y-3 border-t p-5 @min-[54rem]:border-t-0 @min-[54rem]:border-l">
                <h4 className="font-semibold">{t("Checklist khi gửi bản sửa","Checklist at submission")} · {count}/{lines.length}</h4>
                {lines.map((line,i)=><p key={line} className="flex items-start gap-2">
                  {fix.decisions[i]==="accept" ? <Check className="mt-1 shrink-0 text-(--success)" size={16}/> : <span>–</span>}
                  {line}{fix.decisions[i]==="ignore" && t(" (đã bỏ qua)"," (skipped)")}
                </p>)}
                <p className="text-xs text-muted-foreground">{t("Chỉ đọc · Diff là đề xuất của AI. Chưa có diff của bản sửa thực tế.","Read only · The diff is an AI suggestion. The submitted patch is unavailable.")}</p>
              </div>
            </div> : <p className="border-t p-4">{t("Bản sửa đã được gửi trước khi có kết quả AI.","The fix was submitted before AI results were available.")}</p>}
          </details>;
        })}
      </section>}
    </div>
  );
}

function AnalysisEvidence({diagnosis,caveat}:{diagnosis:string;caveat:string}) {
  const {t}=useGallery();
  const [split,setSplit]=useState(true);
  return (
            <div className="@container grid min-w-0 content-start gap-3 p-5">
              <p role="status" className="flex items-center gap-2 font-bold text-(--warning)">
                <CircleAlert size={16} />
                {t("Độ tin cậy trung bình", "Medium confidence")}
              </p>
              <h4 className="text-base font-bold">{t("Có thể bảng đã tải lại quá sớm","The board may have refreshed too early")}</h4>
              <p>{diagnosis}</p>
              <p className="rounded-lg bg-muted p-3">{caveat}</p>
              <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                <h4 className="font-bold">{t("Thay đổi đề xuất","Suggested patch")} · board-sync.ts</h4>
              <Button className="hidden @min-[32rem]:inline-flex" variant="outline" size="sm" aria-pressed={split} onClick={() => setSplit(!split)}>
                {split ? t("Xem liền mạch", "Unified diff") : t("Xem cạnh nhau", "Split diff")}
              </Button>
              </div>
              <div className={"grid gap-1 font-mono text-xs " + (split ? "@min-[32rem]:grid-cols-2" : "")}>
                <div className="rounded-md bg-rose-50 p-3 text-rose-900">
                  <strong>{t("Trước", "Before")}</strong>
                  <pre className="mt-2 whitespace-pre-wrap wrap-anywhere">- connect();{"\n"} await refreshBoard();</pre>
                </div>
                <div className="rounded-md bg-emerald-50 p-3 text-emerald-900">
                  <strong>{t("Sau", "After")}</strong>
                  <pre className="mt-2 whitespace-pre-wrap wrap-anywhere">+ await connect();{"\n"} await refreshBoard();</pre>
                </div>
              </div>
            </div>
  );
}
