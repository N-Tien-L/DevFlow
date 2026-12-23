import { useEffect, useState } from "react";
import { AlertCircle, Plus, RefreshCw, Sparkles, X } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import {
  generateTaskSummary,
  TASK_SUMMARY_MAX_ITEMS_PER_SECTION,
  TASK_SUMMARY_MAX_OVERVIEW_LENGTH,
  type TaskSummaryProposal,
} from "./model";

export interface TaskSummaryPanelProps {
  workspaceId: string;
  taskId: string;
  taskTitle: string;
  commentCount: number;
  boardArchived?: boolean;
}

export function TaskSummaryPanel({
  workspaceId,
  taskId,
  taskTitle,
  commentCount,
  boardArchived = false,
}: TaskSummaryPanelProps) {
  const { t } = useGallery();
  const [summary, setSummary] = useState<TaskSummaryProposal | null>(null);
  const [overview, setOverview] = useState("");
  const [nextActions, setNextActions] = useState<string[]>([]);
  const [newAction, setNewAction] = useState("");
  const [error, setError] = useState<{ code: string; message: string; retryable: boolean } | null>(null);
  const [simGitError, setSimGitError] = useState(false);

  useEffect(() => {
    setSummary(null);
    setOverview("");
    setNextActions([]);
    setNewAction("");
    setError(null);
  }, [workspaceId, taskId]);

  function handleGenerate(overrideNoInput = false) {
    setError(null);
    const res = generateTaskSummary({
      workspaceId,
      taskId,
      taskTitle,
      commentCount: overrideNoInput ? 0 : commentCount,
      boardArchived,
      simulateGitError: simGitError,
    });
    if (!res.ok) {
      setError({ code: res.code, message: res.message, retryable: res.retryable });
      return;
    }
    setSummary(res.data);
    setOverview(res.data.overview);
    setNextActions(res.data.nextActions);
  }

  function handleAddAction(e: React.FormEvent) {
    e.preventDefault();
    const trimmed = newAction.trim();
    if (!trimmed || nextActions.length >= TASK_SUMMARY_MAX_ITEMS_PER_SECTION) return;
    setNextActions((prev) => [...prev, trimmed]);
    setNewAction("");
  }

  function handleDiscard() {
    setSummary(null);
    setOverview("");
    setNextActions([]);
    setError(null);
  }

  return (
    <section
      data-testid="b7-task-summary"
      className="min-w-0 space-y-3 rounded-xl border bg-card p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Sparkles size={15} className="text-primary" />
          <h3 className="text-sm font-semibold">
            {t("Tóm tắt task (cục bộ · tách khỏi phân tích CI)", "Task summary (local · separate from CI analysis)")}
          </h3>
        </div>
        {summary && (
          <Badge variant="outline" data-testid="b7-summary-source">
            {summary.sourceLabel}
          </Badge>
        )}
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button
          size="sm"
          variant="outline"
          data-testid="b7-summary-generate"
          onClick={() => handleGenerate(false)}
          disabled={boardArchived}
        >
          <RefreshCw size={13} className="mr-1" />
          {summary ? t("Tạo lại", "Retry") : t("Tạo tóm tắt", "Generate summary")}
        </Button>
        <label className="flex items-center gap-1.5 text-xs text-muted-foreground">
          <input
            type="checkbox"
            checked={simGitError}
            onChange={(e) => setSimGitError(e.target.checked)}
            data-testid="b7-summary-sim-git-error"
          />
          {t("Giả lập lỗi Git", "Simulate Git error")}
        </label>
        <Button
          size="sm"
          variant="ghost"
          data-testid="b7-summary-sim-empty"
          onClick={() => handleGenerate(true)}
        >
          {t("Thử thiếu đầu vào", "Test no input")}
        </Button>
      </div>

      {error && (
        <div
          role="alert"
          data-testid="b7-summary-error"
          className="flex items-start gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive"
        >
          <AlertCircle size={14} className="mt-0.5 shrink-0" />
          <span>
            <strong>{error.code}:</strong> {error.message}
          </span>
        </div>
      )}

      {summary && (
        <div className="space-y-3 rounded-lg border bg-muted/30 p-3 text-xs">
          {summary.gitContext.degraded && (
            <p data-testid="b7-summary-git-warning" className="text-amber-700 dark:text-amber-400">
              {summary.gitContext.warning}
            </p>
          )}
          <div className="space-y-1">
            <label htmlFor={`b7-summary-overview-${taskId}`} className="font-medium">
              {t("Tổng quan (chỉnh sửa cục bộ, không ghi task)", "Overview (local edit, does not mutate task)")}
            </label>
            <textarea
              id={`b7-summary-overview-${taskId}`}
              data-testid="b7-summary-overview"
              maxLength={TASK_SUMMARY_MAX_OVERVIEW_LENGTH}
              value={overview}
              onChange={(e) => setOverview(e.target.value)}
              rows={2}
              className="w-full rounded-md border bg-background p-2 text-xs"
            />
          </div>

          <div className="space-y-1.5">
            <p className="font-medium">{t("Hành động tiếp theo", "Next actions")}</p>
            <ul className="space-y-1">
              {nextActions.map((item, idx) => (
                <li
                  key={`${idx}-${item}`}
                  className="flex items-center justify-between gap-2 rounded border bg-background px-2 py-1"
                >
                  <span className="min-w-0 wrap-break-word">{item}</span>
                  <button
                    type="button"
                    aria-label={t("Bỏ mục", "Remove item")}
                    data-testid={`b7-summary-remove-${idx}`}
                    onClick={() => setNextActions((prev) => prev.filter((_, i) => i !== idx))}
                    className="text-muted-foreground hover:text-destructive"
                  >
                    <X size={13} />
                  </button>
                </li>
              ))}
            </ul>
            <form onSubmit={handleAddAction} className="flex gap-2">
              <Input
                value={newAction}
                onChange={(e) => setNewAction(e.target.value)}
                placeholder={t("Thêm mục cục bộ…", "Add local item…")}
                data-testid="b7-summary-add-input"
                className="h-8 text-xs"
              />
              <Button type="submit" size="sm" variant="outline" data-testid="b7-summary-add-btn">
                <Plus size={13} />
              </Button>
            </form>
          </div>

          <div className="flex justify-end">
            <Button size="sm" variant="ghost" data-testid="b7-summary-discard" onClick={handleDiscard}>
              {t("Bỏ nháp (không ghi task)", "Discard (no write)")}
            </Button>
          </div>
        </div>
      )}
    </section>
  );
}
