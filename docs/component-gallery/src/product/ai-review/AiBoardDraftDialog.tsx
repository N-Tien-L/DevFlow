import { useEffect, useRef, useState } from "react";
import { AlertCircle, CheckCircle2, Sparkles, X } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import {
  confirmCreateBoardFromDraft,
  proposeBoardDraft,
  type AiRole,
  type BoardDraftProposal,
  type CreatedDraftBoard,
} from "./model";

export interface AiBoardDraftDialogProps {
  workspaceId: string;
  role: AiRole;
  open: boolean;
  onClose: () => void;
  onCreated?: (board: CreatedDraftBoard) => void;
}

export function AiBoardDraftDialog({
  workspaceId,
  role,
  open,
  onClose,
  onCreated,
}: AiBoardDraftDialogProps) {
  const { t } = useGallery();
  const [prompt, setPrompt] = useState("Khởi tạo board phát triển tích hợp CI và kiểm thử E2E");
  const [draft, setDraft] = useState<BoardDraftProposal | null>(null);
  const [error, setError] = useState<{ code: string; message: string } | null>(null);
  const [created, setCreated] = useState<CreatedDraftBoard | null>(null);
  const [simMode, setSimMode] = useState<"ok" | "schema" | "timeout">("ok");
  const idempotencyKeyRef = useRef<string>("");

  useEffect(() => {
    if (draft && draft.workspaceId !== workspaceId) {
      setDraft(null);
      setError({
        code: "WORKSPACE_MISMATCH",
        message: t(
          "Workspace đã thay đổi. Đã hủy bản nháp cũ để tránh tạo nhầm.",
          "Workspace changed. Cleared draft to prevent wrong-scope creation.",
        ),
      });
    }
  }, [workspaceId, draft, t]);

  if (!open) return null;

  function handlePropose() {
    setError(null);
    setCreated(null);
    idempotencyKeyRef.current = `draft-${Date.now()}-${Math.random().toString(16).slice(2, 8)}`;
    const res = proposeBoardDraft({
      workspaceId,
      role,
      description: prompt,
      simulateSchemaError: simMode === "schema",
      simulateTimeout: simMode === "timeout",
    });
    if (!res.ok) {
      setDraft(null);
      setError({ code: res.code, message: res.message });
      return;
    }
    setDraft(res.data);
  }

  function handleConfirm() {
    if (!draft) return;
    setError(null);
    const res = confirmCreateBoardFromDraft({
      activeWorkspaceId: workspaceId,
      draft,
      role,
      idempotencyKey: idempotencyKeyRef.current || `draft-${Date.now()}`,
    });
    if (!res.ok) {
      setError({ code: res.code, message: res.message });
      return;
    }
    setCreated(res.data.board);
    onCreated?.(res.data.board);
  }

  return (
    <div
      role="dialog"
      aria-modal="true"
      aria-label={t("Tạo board từ bản nháp AI", "AI board draft")}
      data-testid="b7-board-draft-dialog"
      className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
    >
      <div className="max-h-[90vh] w-full max-w-lg space-y-4 overflow-y-auto rounded-xl border bg-card p-5 shadow-xl">
        <div className="flex items-center justify-between gap-2">
          <div className="flex items-center gap-2">
            <Sparkles size={16} className="text-primary" />
            <h3 className="text-base font-bold">
              {t("Tạo board bằng AI", "Create a board with AI")}
            </h3>
          </div>
          <Button variant="ghost" size="icon-sm" onClick={onClose} aria-label={t("Đóng", "Close")}>
            <X size={16} />
          </Button>
        </div>

        <p className="text-xs text-muted-foreground">
          {t("Phạm vi workspace:", "Workspace scope:")}{" "}
          <code className="font-mono font-semibold">{workspaceId}</code> · {t("Vai trò:", "Role:")}{" "}
          <Badge variant="outline">{role}</Badge>
        </p>

        <div className="space-y-2">
          <textarea
            value={prompt}
            onChange={(e) => setPrompt(e.target.value)}
            rows={3}
            data-testid="b7-draft-prompt"
            className="w-full rounded-md border bg-background p-2 text-sm"
            placeholder={t("Mô tả board cần khởi tạo…", "Describe the board to draft…")}
          />
          <div className="flex flex-wrap items-center gap-2">
            <DemoOnly><select
              value={simMode}
              onChange={(e) => setSimMode(e.target.value as "ok" | "schema" | "timeout")}
              data-testid="b7-draft-sim-mode"
              className="h-8 rounded-md border bg-background px-2 text-xs"
            >
              <option value="ok">{t("Phản hồi hợp lệ", "Valid response")}</option>
              <option value="schema">{t("Lỗi schema", "Schema error")}</option>
              <option value="timeout">{t("Quá thời gian chờ", "Timeout")}</option>
            </select></DemoOnly>
            <Button size="sm" data-testid="b7-draft-generate" onClick={handlePropose}>
              {t("Tạo bản nháp", "Generate draft")}
            </Button>
          </div>
        </div>

        {error && (
          <div
            role="alert"
            data-testid="b7-draft-error"
            className="flex items-start gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive"
          >
            <AlertCircle size={14} className="mt-0.5 shrink-0" />
            <span>
              <strong>{error.code}:</strong> {error.message}
            </span>
          </div>
        )}

        {draft && !created && (
          <div className="space-y-3 rounded-lg border bg-muted/30 p-3 text-xs">
            <div className="space-y-1">
              <label htmlFor="b7-draft-name" className="font-medium">
                {t("Tên board (chỉnh sửa trước khi lưu)", "Board name (edit before saving)")}
              </label>
              <Input
                id="b7-draft-name"
                data-testid="b7-draft-name"
                value={draft.boardName}
                onChange={(e) => setDraft({ ...draft, boardName: e.target.value })}
                className="h-8 text-xs"
              />
            </div>
            <div>
              <p className="font-medium">
                {t("Cột:", "Columns:")} {draft.columns.map((c) => c.name).join(" → ")}
              </p>
              <p className="mt-1 font-medium">
                {t("Công việc đề xuất:", "Draft tasks:")} {draft.tasks.length}
              </p>
            </div>
            <div className="flex justify-end gap-2">
              <Button
                size="sm"
                variant="outline"
                data-testid="b7-draft-discard"
                onClick={() => setDraft(null)}
              >
                {t("Bỏ nháp", "Discard")}
              </Button>
              <Button size="sm" data-testid="b7-draft-confirm" onClick={handleConfirm}>
                {t("Xác nhận tạo board", "Confirm & create board")}
              </Button>
            </div>
          </div>
        )}

        {created && (
          <div
            data-testid="b7-draft-created"
            className="flex items-center gap-2 rounded-lg border border-(--success)/40 bg-(--success)/10 p-3 text-xs"
          >
            <CheckCircle2 size={15} className="text-(--success)" />
            <span>
              {t("Đã tạo board", "Created board")} <strong>{created.name}</strong> (
              <code>{created.id}</code>) · workspace <code>{created.workspaceId}</code>.
            </span>
          </div>
        )}
      </div>
    </div>
  );
}
