import { useEffect, useState } from "react";
import { AlertCircle, CheckCircle2, Copy, RefreshCw, Wrench } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { addChecklistItem } from "@/product/task-collaboration/model";
import {
  getTaskCollabSnapshot,
  patchTaskCollabSnapshot,
} from "@/product/task-collaboration/sessionStore";
import {
  buildMcpCommand,
  formatRemediationMarkdown,
  requestSuggestedFixSample,
  sampleAiChecklistForAttempt,
  type AiChecklistSuggestionItem,
  type SuggestedFix,
} from "./model";

export interface TaskAiFixPanelProps {
  workspaceId: string;
  boardId: string;
  taskId: string;
  boardArchived?: boolean;
  onChecklistSaved?: () => void;
}

type FixMode = "normal" | "null-diff" | "no-link" | "processing" | "summarizing" | "terminal" | "denied" | "expired";
type ItemStatus = "idle" | "saved" | "error";

export function TaskAiFixPanel({
  workspaceId,
  boardId,
  taskId,
  boardArchived = false,
  onChecklistSaved,
}: TaskAiFixPanelProps) {
  const { t } = useGallery();
  const [attempt, setAttempt] = useState<number>(1);
  const [mode, setMode] = useState<FixMode>("normal");
  const [fix, setFix] = useState<SuggestedFix | null>(null);
  const [error, setError] = useState<{ code: string; message: string; retryable: boolean } | null>(null);
  const [copiedLabel, setCopiedLabel] = useState<string>("");

  const [suggestions, setSuggestions] = useState<AiChecklistSuggestionItem[]>([]);
  const [selected, setSelected] = useState<Record<string, boolean>>({});
  const [itemStatus, setItemStatus] = useState<Record<string, ItemStatus>>({});
  const [failSecondItem, setFailSecondItem] = useState(true);

  useEffect(() => {
    setFix(null);
    setError(null);
    setCopiedLabel("");
    setSuggestions([]);
    setSelected({});
    setItemStatus({});
  }, [workspaceId, boardId, taskId, attempt]);

  function handleLoadFix(overrideMode?: FixMode) {
    const activeMode = overrideMode ?? mode;
    setError(null);
    setCopiedLabel("");
    const res = requestSuggestedFixSample({ taskId, attempt, mode: activeMode });
    if (!res.ok) {
      setFix(null);
      setError({ code: res.code, message: res.message, retryable: res.retryable });
      return;
    }
    setFix(res.data);
    const items = sampleAiChecklistForAttempt(taskId, attempt);
    setSuggestions(items);
    const sel: Record<string, boolean> = {};
    for (const item of items) sel[item.id] = true;
    setSelected(sel);
    setItemStatus({});
  }

  async function handleCopy(kind: "md" | "mcp") {
    if (!fix) return;
    const text =
      kind === "md"
        ? formatRemediationMarkdown(fix)
        : buildMcpCommand(workspaceId, taskId);
    try {
      await navigator.clipboard?.writeText(text);
    } catch {
      // Clipboard may be unavailable in restricted contexts.
    }
    setCopiedLabel(
      kind === "md"
        ? t("Đã sao chép Markdown", "Copied Markdown")
        : t("Đã sao chép lệnh MCP (không thực thi)", "Copied MCP command (not executed)"),
    );
  }

  function saveChecklistItems(onlyFailed: boolean) {
    if (boardArchived) return;
    const snap = getTaskCollabSnapshot(workspaceId, boardId, taskId);
    let currentItems = snap.items;
    const nextStatus = { ...itemStatus };
    let changed = false;

    suggestions.forEach((item, index) => {
      if (!selected[item.id]) return;
      if (nextStatus[item.id] === "saved") return;
      if (onlyFailed && nextStatus[item.id] !== "error") return;

      // Prevent duplicates by title+source when retrying or reopening.
      if (currentItems.some((existing) => existing.title === item.title)) {
        nextStatus[item.id] = "saved";
        return;
      }

      if (!onlyFailed && failSecondItem && index === 1) {
        nextStatus[item.id] = "error";
        return;
      }

      const res = addChecklistItem(currentItems, {
        taskId,
        title: item.title,
        source: "AI",
        boardArchived,
      });
      if (res.ok) {
        currentItems = res.data;
        nextStatus[item.id] = "saved";
        changed = true;
      } else {
        nextStatus[item.id] = "error";
      }
    });

    if (changed) {
      patchTaskCollabSnapshot(workspaceId, boardId, taskId, (s) => ({
        ...s,
        items: currentItems,
        activity: [
          {
            id: `act-ai-${Date.now()}`,
            taskId,
            actor: "AI Proposal (confirmed)",
            action: "CHECKLIST_ADDED",
            detail: `Confirmed checklist items for attempt #${attempt}`,
            at: new Date().toISOString(),
          },
          ...s.activity,
        ],
      }));
      onChecklistSaved?.();
    }
    setItemStatus(nextStatus);
  }

  const hasFailedItems = suggestions.some((s) => itemStatus[s.id] === "error");

  return (
    <section
      data-testid="b7-ai-fix"
      className="min-w-0 space-y-3 rounded-xl border bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Wrench size={15} className="text-primary" />
          <h3 className="text-sm font-semibold">
            {t("Đề xuất sửa lỗi CI & Checklist AI", "Suggested Fix & AI Checklist")}
          </h3>
        </div>
        <div className="flex items-center gap-1">
          {[1, 2].map((a) => (
            <Button
              key={a}
              size="sm"
              variant={attempt === a ? "default" : "outline"}
              data-testid={`b7-fix-attempt-${a}`}
              onClick={() => setAttempt(a)}
            >
              Attempt #{a}
            </Button>
          ))}
        </div>
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <DemoOnly><select
          value={mode}
          onChange={(e) => setMode(e.target.value as FixMode)}
          aria-label={t("Kịch bản phản hồi", "Response scenario")}
          data-testid="b7-fix-mode"
          className="h-8 rounded-md border bg-background px-2 text-xs"
        >
          <option value="normal">{t("Có diff", "With diff")}</option>
          <option value="null-diff">{t("Diff null (không tự dựng)", "Null diff (no fabrication)")}</option>
          <option value="no-link">CI_SUMMARY_NOT_FOUND (no-link)</option>
          <option value="processing">CI_SUMMARY_NOT_FOUND (processing)</option>
          <option value="summarizing">CI_SUMMARY_NOT_FOUND (summarizing)</option>
          <option value="terminal">CI_SUMMARY_NOT_FOUND (terminal)</option>
          <option value="denied">WORKSPACE_ACCESS_DENIED</option>
          <option value="expired">CI_SUMMARY_EXPIRED</option>
        </select></DemoOnly>
        <Button size="sm" variant="outline" data-testid="b7-fix-load" onClick={() => handleLoadFix()}>
          <RefreshCw size={13} className="mr-1" />
          {t("Tải đề xuất", "Load suggestion")}
        </Button>
      </div>

      {error && (
        <div
          role="alert"
          data-testid="b7-fix-error"
          className="flex items-start gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive"
        >
          <AlertCircle size={14} className="mt-0.5 shrink-0" />
          <span>
            <strong>{error.code}:</strong> {error.message}
          </span>
        </div>
      )}

      {fix && (
        <div className="space-y-3 rounded-lg border bg-muted/30 p-3 text-xs">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span className="font-medium">{fix.summary}</span>
            <Badge variant="secondary">
              Run #{fix.runId} · attempt #{fix.attempt} · {fix.confidence}
            </Badge>
          </div>

          {fix.diff !== null ? (
            <pre
              data-testid="b7-fix-diff"
              className="overflow-x-auto rounded border bg-background p-2 font-mono text-[11px]"
            >
              {fix.diff}
            </pre>
          ) : (
            <p data-testid="b7-fix-no-diff" className="text-muted-foreground italic">
              {t("Không có diff từ server (diff = null). Không tự dựng bản vá.", "No diff returned (diff = null). No patch fabricated.")}
            </p>
          )}

          <div className="flex flex-wrap items-center gap-2">
            <Button size="sm" variant="outline" data-testid="b7-copy-md" onClick={() => handleCopy("md")}>
              <Copy size={13} className="mr-1" />
              {t("Copy Markdown", "Copy Markdown")}
            </Button>
            <Button size="sm" variant="outline" data-testid="b7-copy-mcp" onClick={() => handleCopy("mcp")}>
              <Copy size={13} className="mr-1" />
              {t("Copy lệnh MCP", "Copy MCP command")}
            </Button>
            <code className="font-mono text-[11px] text-muted-foreground break-all" data-testid="b7-mcp-preview">
              {buildMcpCommand(workspaceId, taskId)}
            </code>
          </div>
          {copiedLabel && (
            <p role="status" data-testid="b7-copy-status" className="text-(--success)">
              {copiedLabel}
            </p>
          )}

          <div className="space-y-2 border-t pt-2">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="font-medium">
                {t("Đề xuất checklist (xác nhận lưu từng mục)", "Checklist proposal (confirm per item)")}
              </p>
              <DemoOnly><label className="flex items-center gap-1.5 text-[11px] text-muted-foreground">
                <input
                  type="checkbox"
                  checked={failSecondItem}
                  onChange={(e) => setFailSecondItem(e.target.checked)}
                  data-testid="b7-fix-sim-partial-fail"
                />
                {t("Giả lập lỗi mục #2", "Simulate fail on item #2")}
              </label></DemoOnly>
            </div>
            <ul className="space-y-1">
              {suggestions.map((item, idx) => {
                const st = itemStatus[item.id] ?? "idle";
                return (
                  <li
                    key={item.id}
                    className="flex items-center justify-between gap-2 rounded border bg-background px-2 py-1.5"
                  >
                    <label className="flex min-w-0 items-center gap-2">
                      <input
                        type="checkbox"
                        checked={Boolean(selected[item.id])}
                        disabled={st === "saved"}
                        onChange={(e) =>
                          setSelected((prev) => ({ ...prev, [item.id]: e.target.checked }))
                        }
                        data-testid={`b7-ai-chk-${idx}`}
                      />
                      <span className="min-w-0 wrap-break-word">{item.title}</span>
                    </label>
                    {st === "saved" && (
                      <Badge variant="outline" data-testid={`b7-ai-chk-status-${idx}`} className="text-(--success)">
                        <CheckCircle2 size={11} className="mr-1" />
                        {t("Đã lưu", "Saved")}
                      </Badge>
                    )}
                    {st === "error" && (
                      <Badge variant="destructive" data-testid={`b7-ai-chk-status-${idx}`}>
                        {t("Lỗi lưu", "Failed")}
                      </Badge>
                    )}
                  </li>
                );
              })}
            </ul>
            <div className="flex flex-wrap gap-2">
              <Button
                size="sm"
                data-testid="b7-ai-chk-save"
                disabled={boardArchived}
                onClick={() => saveChecklistItems(false)}
              >
                {t("Xác nhận lưu mục đã chọn", "Confirm save selected")}
              </Button>
              {hasFailedItems && (
                <Button
                  size="sm"
                  variant="outline"
                  data-testid="b7-ai-chk-retry-failed"
                  disabled={boardArchived}
                  onClick={() => saveChecklistItems(true)}
                >
                  {t("Retry mục lỗi", "Retry failed items")}
                </Button>
              )}
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
