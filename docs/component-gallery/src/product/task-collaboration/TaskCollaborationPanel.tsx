import { useEffect, useMemo, useRef, useState } from "react";
import {
  AlertTriangle,
  ArrowDown,
  ArrowUp,
  Bell,
  BellOff,
  CheckSquare,
  Download,
  Eye,
  History,
  Paperclip,
  Plus,
  RefreshCw,
  Trash2,
  Upload,
} from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import {
  addChecklistItem,
  checklistSummary,
  deleteChecklistItem,
  formatBytes,
  MAX_CHECKLIST_ITEMS,
  MAX_TASK_ATTACHMENTS,
  paginateActivity,
  reorderChecklistItem,
  runSimulatedUploadFlow,
  toggleSelfWatcher,
  updateChecklistItem,
  WORKSPACE_STORAGE_QUOTA_BYTES,
  type ActivityEntry,
  type ChecklistItem,
  type CollabRole,
  type FailStage,
  type TaskAttachment,
  type TaskWatcher,
} from "./model";

import {
  getTaskCollabSnapshot,
  patchTaskCollabSnapshot,
} from "./sessionStore";

export interface TaskCollaborationPanelProps {
  workspaceId?: string;
  taskId: string;
  boardId: string;
  role?: CollabRole;
  boardArchived?: boolean;
  currentUser?: TaskWatcher;
  revision?: number;
}

type TabKey = "checklist" | "attachments" | "history";

export function TaskCollaborationPanel({
  workspaceId = "devflow",
  taskId,
  boardId,
  role = "OWNER",
  boardArchived = false,
  currentUser = { userId: "u-tl", name: "Tien Lam", initials: "TL" },
  revision = 0,
}: TaskCollaborationPanelProps) {
  const { t } = useGallery();
  const [tab, setTab] = useState<TabKey>("checklist");

  const initial = useMemo(
    () => getTaskCollabSnapshot(workspaceId, boardId, taskId),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [workspaceId, boardId, taskId, revision],
  );

  // GAP-035: Checklist & Watchers state lifted to session store (persists across close/reopen).
  const [items, setItemsState] = useState<ChecklistItem[]>(() => initial.items);
  const [newTitle, setNewTitle] = useState("");
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editingTitle, setEditingTitle] = useState("");
  const [simChecklistError, setSimChecklistError] = useState(false);
  const [checklistError, setChecklistError] = useState("");
  const [watchers, setWatchersState] = useState<TaskWatcher[]>(() => initial.watchers);

  // GAP-036: Attachments state + ephemeral object URL tracking for revocation
  const [attachments, setAttachmentsState] = useState<TaskAttachment[]>(() => initial.attachments);
  const [failStage, setFailStage] = useState<FailStage>("none");
  const [uploadStageLabel, setUploadStageLabel] = useState("");
  const [attachError, setAttachError] = useState("");
  const [pendingUpload, setPendingUpload] = useState<{
    clientUploadId: string;
    fileName: string;
    mimeType: string;
    sizeBytes: number;
    previewText?: string;
  } | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [previewAttachment, setPreviewAttachment] = useState<TaskAttachment | null>(null);
  const objectUrlsRef = useRef<string[]>([]);

  // GAP-037: Activity history state
  const [activity, setActivityState] = useState<ActivityEntry[]>(() => initial.activity);
  const [activityPage, setActivityPage] = useState(0);

  function setItems(next: ChecklistItem[] | ((prev: ChecklistItem[]) => ChecklistItem[])) {
    setItemsState((prev) => {
      const value = typeof next === "function" ? next(prev) : next;
      patchTaskCollabSnapshot(workspaceId, boardId, taskId, (s) => ({ ...s, items: value }));
      return value;
    });
  }

  function setWatchers(next: TaskWatcher[] | ((prev: TaskWatcher[]) => TaskWatcher[])) {
    setWatchersState((prev) => {
      const value = typeof next === "function" ? next(prev) : next;
      patchTaskCollabSnapshot(workspaceId, boardId, taskId, (s) => ({ ...s, watchers: value }));
      return value;
    });
  }

  function setAttachments(next: TaskAttachment[] | ((prev: TaskAttachment[]) => TaskAttachment[])) {
    setAttachmentsState((prev) => {
      const value = typeof next === "function" ? next(prev) : next;
      patchTaskCollabSnapshot(workspaceId, boardId, taskId, (s) => ({ ...s, attachments: value }));
      return value;
    });
  }

  function setActivity(next: ActivityEntry[] | ((prev: ActivityEntry[]) => ActivityEntry[])) {
    setActivityState((prev) => {
      const value = typeof next === "function" ? next(prev) : next;
      patchTaskCollabSnapshot(workspaceId, boardId, taskId, (s) => ({ ...s, activity: value }));
      return value;
    });
  }

  function revokeAllObjectUrls() {
    for (const url of objectUrlsRef.current) {
      try {
        URL.revokeObjectURL(url);
      } catch {
        // ignore
      }
    }
    objectUrlsRef.current = [];
  }

  // Hydrate saved snapshot per workspace/board/task and always revoke ephemeral URLs on switch/unmount.
  useEffect(() => {
    const snap = getTaskCollabSnapshot(workspaceId, boardId, taskId);
    setItemsState(snap.items);
    setWatchersState(snap.watchers);
    setAttachmentsState(snap.attachments);
    setActivityState(snap.activity);
    setActivityPage(0);
    setChecklistError("");
    setAttachError("");
    setPendingUpload(null);
    setPreviewAttachment(null);
    setConfirmDeleteId(null);
    setEditingId(null);
    return () => {
      revokeAllObjectUrls();
    };
  }, [workspaceId, boardId, taskId, revision]);

  const summary = useMemo(() => checklistSummary(items), [items]);
  const watching = watchers.some((w) => w.userId === currentUser.userId);
  const usedBytes = useMemo(
    () => attachments.reduce((sum, a) => sum + a.sizeBytes, 0),
    [attachments],
  );
  const activitySlice = useMemo(
    () => paginateActivity(activity, taskId, activityPage),
    [activity, taskId, activityPage],
  );

  function recordActivity(action: string, detail: string) {
    setActivity((prev) => [
      {
        id: `act-${Date.now()}-${prev.length}`,
        taskId,
        actor: currentUser.name,
        action,
        detail,
        at: new Date().toISOString(),
      },
      ...prev,
    ]);
  }

  function handleAddChecklist(event: React.FormEvent) {
    event.preventDefault();
    setChecklistError("");
    const res = addChecklistItem(items, {
      taskId,
      title: newTitle,
      boardArchived,
      simulateError: simChecklistError,
    });
    if (!res.ok) {
      setChecklistError(`${res.code}: ${res.message}`);
      return;
    }
    setItems(res.data);
    setNewTitle("");
    recordActivity("CHECKLIST_ADDED", `Added "${res.data[res.data.length - 1].title}"`);
  }

  function handleFillTo50() {
    setChecklistError("");
    const needed = MAX_CHECKLIST_ITEMS - items.length;
    if (needed <= 0) return;
    const extras: ChecklistItem[] = Array.from({ length: needed }, (_, i) => ({
      id: `chk-fill-${items.length + i + 1}`,
      taskId,
      title: `Checklist item #${items.length + i + 1}`,
      completed: false,
      position: items.length + i,
      source: "MANUAL",
      updatedAt: new Date().toISOString(),
    }));
    setItems([...items, ...extras]);
  }

  function handleToggleWatcher() {
    setChecklistError("");
    const res = toggleSelfWatcher(watchers, currentUser, { boardArchived });
    if (!res.ok) {
      setChecklistError(`${res.code}: ${res.message}`);
      return;
    }
    setWatchers(res.data.watchers);
    recordActivity(
      res.data.watching ? "WATCHER_ADDED" : "WATCHER_REMOVED",
      res.data.watching ? `${currentUser.name} started watching` : `${currentUser.name} stopped watching`,
    );
  }

  function executeUpload(payload: {
    clientUploadId: string;
    fileName: string;
    mimeType: string;
    sizeBytes: number;
    previewText?: string;
  }, overrideFailStage?: FailStage) {
    setAttachError("");
    const activeFail = overrideFailStage ?? failStage;
    setUploadStageLabel(t("presign → upload → confirm", "presign → upload → confirm"));
    const res = runSimulatedUploadFlow(attachments, usedBytes, {
      taskId,
      ...payload,
      uploadedBy: currentUser.name,
      failStage: activeFail,
      boardArchived,
    });
    if (!res.ok) {
      setUploadStageLabel("");
      setPendingUpload(payload);
      setAttachError(`${res.code}: ${res.message}`);
      return;
    }
    setAttachments(res.data.attachments);
    setPendingUpload(null);
    setUploadStageLabel(
      res.data.deduplicated
        ? t("Đã chặn trùng khi retry.", "Duplicate prevented on retry.")
        : t("Hoàn tất tải lên.", "Upload completed."),
    );
    if (!res.data.deduplicated) {
      recordActivity("ATTACHMENT_ADDED", `Attached ${res.data.attachment.fileName}`);
    }
  }

  function handleFileChange(event: React.ChangeEvent<HTMLInputElement>) {
    const file = event.target.files?.[0];
    event.target.value = "";
    if (!file) return;
    executeUpload({
      clientUploadId: `up-${Date.now()}-${Math.random().toString(36).slice(2, 6)}`,
      fileName: file.name,
      mimeType: file.type || "application/octet-stream",
      sizeBytes: file.size,
      previewText: file.type.startsWith("text/") ? undefined : undefined,
    });
  }

  function handleSafeDownload(att: TaskAttachment) {
    const content = att.previewText ?? `Mock attachment metadata for ${att.fileName} (${formatBytes(att.sizeBytes)})`;
    const blob = new Blob([content], { type: "text/plain;charset=utf-8" });
    const url = URL.createObjectURL(blob);
    objectUrlsRef.current.push(url);
    const a = document.createElement("a");
    a.href = url;
    a.download = att.fileName;
    a.rel = "noopener noreferrer";
    a.click();
    setTimeout(() => {
      try {
        URL.revokeObjectURL(url);
      } catch {
        // ignore
      }
    }, 500);
  }

  return (
    <section
      data-testid="b6-task-collab"
      className="min-w-0 space-y-3 rounded-xl border border-border bg-card p-4 text-sm sm:p-5"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div role="tablist" aria-label={t("Cộng tác trên task", "Task collaboration")} className="flex flex-wrap gap-1">
          <Button
            type="button"
            role="tab"
            size="sm"
            variant={tab === "checklist" ? "secondary" : "ghost"}
            aria-selected={tab === "checklist"}
            data-testid="b6-tab-checklist"
            onClick={() => setTab("checklist")}
          >
            <CheckSquare data-icon="inline-start" />
            {t("Checklist", "Checklist")}
            <Badge variant="outline" data-testid="b6-checklist-badge" className="ml-1 text-[10px]">
              {summary.completed}/{summary.total}
            </Badge>
          </Button>
          <Button
            type="button"
            role="tab"
            size="sm"
            variant={tab === "attachments" ? "secondary" : "ghost"}
            aria-selected={tab === "attachments"}
            data-testid="b6-tab-attachments"
            onClick={() => setTab("attachments")}
          >
            <Paperclip data-icon="inline-start" />
            {t("Tệp", "Files")}
            <Badge variant="outline" className="ml-1 text-[10px]">
              {attachments.length}/{MAX_TASK_ATTACHMENTS}
            </Badge>
          </Button>
          <Button
            type="button"
            role="tab"
            size="sm"
            variant={tab === "history" ? "secondary" : "ghost"}
            aria-selected={tab === "history"}
            data-testid="b6-tab-history"
            onClick={() => setTab("history")}
          >
            <History data-icon="inline-start" />
            {t("Lịch sử", "History")}
          </Button>
        </div>

        <Button
          type="button"
          size="sm"
          variant={watching ? "secondary" : "outline"}
          disabled={boardArchived}
          data-testid="b6-watch-toggle"
          onClick={handleToggleWatcher}
        >
          {watching ? <BellOff data-icon="inline-start" /> : <Bell data-icon="inline-start" />}
          {watching ? t("Đang theo dõi", "Watching") : t("Theo dõi", "Watch")} ({watchers.length})
        </Button>
      </div>

      {boardArchived && (
        <p className="rounded-lg bg-muted p-2 text-xs text-muted-foreground">
          {t("Board đã lưu trữ — chế độ chỉ đọc.", "Board is archived — read-only mode.")}
        </p>
      )}

      {tab === "checklist" && (
        <div className="space-y-3" data-testid="b6-checklist-panel">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
            <span>
              {t("Người theo dõi:", "Watchers:")}{" "}
              <strong className="text-foreground">
                {watchers.length ? watchers.map((w) => w.name).join(", ") : t("Không có", "None")}
              </strong>
            </span>
            <div className="flex flex-wrap items-center gap-2">
              <label className="flex items-center gap-1.5">
                <input
                  type="checkbox"
                  checked={simChecklistError}
                  onChange={(e) => setSimChecklistError(e.target.checked)}
                  className="accent-primary"
                />
                {t("Mô phỏng lỗi lưu", "Simulate save error")}
              </label>
              <Button
                type="button"
                variant="outline"
                size="sm"
                className="h-7 px-2 text-[11px]"
                data-testid="b6-checklist-fill-50"
                disabled={items.length >= MAX_CHECKLIST_ITEMS || boardArchived}
                onClick={handleFillTo50}
              >
                {t("Điền đủ 50", "Fill to 50")}
              </Button>
            </div>
          </div>

          {checklistError && (
            <div role="alert" data-testid="b6-checklist-error" className="flex items-center gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive">
              <AlertTriangle size={14} />
              {checklistError}
            </div>
          )}

          <ul className="space-y-1.5">
            {items.map((item, idx) => (
              <li
                key={item.id}
                data-testid={`b6-chk-item-${idx}`}
                className="flex flex-wrap items-center gap-2 rounded-lg border bg-background/60 px-2.5 py-2 text-xs"
              >
                <input
                  type="checkbox"
                  checked={item.completed}
                  disabled={boardArchived}
                  aria-label={item.title}
                  onChange={() => {
                    setChecklistError("");
                    const res = updateChecklistItem(
                      items,
                      item.id,
                      { completed: !item.completed },
                      { boardArchived, simulateError: simChecklistError },
                    );
                    if (!res.ok) {
                      setChecklistError(`${res.code}: ${res.message}`);
                      return;
                    }
                    setItems(res.data);
                  }}
                  className="accent-primary"
                />
                {editingId === item.id ? (
                  <form
                    className="flex min-w-0 flex-1 gap-1.5"
                    onSubmit={(e) => {
                      e.preventDefault();
                      const res = updateChecklistItem(
                        items,
                        item.id,
                        { title: editingTitle },
                        { boardArchived, simulateError: simChecklistError },
                      );
                      if (!res.ok) {
                        setChecklistError(`${res.code}: ${res.message}`);
                        return;
                      }
                      setItems(res.data);
                      setEditingId(null);
                    }}
                  >
                    <input
                      value={editingTitle}
                      onChange={(e) => setEditingTitle(e.target.value)}
                      className="min-w-0 flex-1 rounded border bg-background px-2 py-1 text-xs"
                    />
                    <Button type="submit" size="sm" className="h-7 px-2 text-[11px]">
                      {t("Lưu", "Save")}
                    </Button>
                  </form>
                ) : (
                  <button
                    type="button"
                    disabled={boardArchived}
                    onClick={() => {
                      setEditingId(item.id);
                      setEditingTitle(item.title);
                    }}
                    className={`min-w-0 flex-1 text-left wrap-break-word ${item.completed ? "line-through text-muted-foreground" : ""}`}
                  >
                    {item.title}
                  </button>
                )}
                {item.source === "AI" && (
                  <Badge variant="secondary" data-testid="b6-chk-ai-badge" className="text-[10px]">
                    AI
                  </Badge>
                )}
                <div className="flex items-center gap-0.5">
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    className="h-6 w-6 p-0"
                    disabled={idx === 0 || boardArchived}
                    aria-label={t("Lên", "Move up")}
                    onClick={() => {
                      const res = reorderChecklistItem(items, item.id, "up", { boardArchived, simulateError: simChecklistError });
                      if (!res.ok) setChecklistError(`${res.code}: ${res.message}`);
                      else setItems(res.data);
                    }}
                  >
                    <ArrowUp size={13} />
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    className="h-6 w-6 p-0"
                    disabled={idx === items.length - 1 || boardArchived}
                    aria-label={t("Xuống", "Move down")}
                    onClick={() => {
                      const res = reorderChecklistItem(items, item.id, "down", { boardArchived, simulateError: simChecklistError });
                      if (!res.ok) setChecklistError(`${res.code}: ${res.message}`);
                      else setItems(res.data);
                    }}
                  >
                    <ArrowDown size={13} />
                  </Button>
                  <Button
                    type="button"
                    variant="ghost"
                    size="sm"
                    className="h-6 w-6 p-0 text-destructive"
                    disabled={boardArchived}
                    aria-label={t("Xóa", "Delete")}
                    onClick={() => {
                      const res = deleteChecklistItem(items, item.id, { boardArchived, simulateError: simChecklistError });
                      if (!res.ok) setChecklistError(`${res.code}: ${res.message}`);
                      else setItems(res.data);
                    }}
                  >
                    <Trash2 size={13} />
                  </Button>
                </div>
              </li>
            ))}
          </ul>

          <form onSubmit={handleAddChecklist} className="flex flex-wrap gap-2">
            <input
              data-testid="b6-checklist-input"
              type="text"
              disabled={boardArchived}
              placeholder={t("Thêm mục kiểm tra thủ công…", "Add manual checklist item…")}
              value={newTitle}
              onChange={(e) => setNewTitle(e.target.value)}
              className="min-h-9 min-w-0 flex-1 rounded-lg border bg-background px-3 text-xs"
            />
            <Button type="submit" size="sm" disabled={boardArchived || !newTitle.trim()} data-testid="b6-checklist-add">
              <Plus data-icon="inline-start" />
              {t("Thêm", "Add")}
            </Button>
          </form>
        </div>
      )}

      {tab === "attachments" && (
        <div className="space-y-3" data-testid="b6-attachments-panel">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
            <span>
              {t("Dung lượng workspace:", "Workspace quota:")}{" "}
              <strong className="text-foreground">
                {formatBytes(usedBytes)} / {formatBytes(WORKSPACE_STORAGE_QUOTA_BYTES)}
              </strong>
            </span>
            <label className="flex items-center gap-1.5">
              <span>{t("Lỗi giả lập:", "Fault injection:")}</span>
              <select
                data-testid="b6-upload-fail-stage"
                value={failStage}
                onChange={(e) => setFailStage(e.target.value as FailStage)}
                className="rounded border bg-background px-1.5 py-1 text-xs"
              >
                <option value="none">{t("Không lỗi", "None")}</option>
                <option value="presign">presign</option>
                <option value="upload">upload</option>
                <option value="confirm">confirm</option>
                <option value="expired_url">expired URL</option>
              </select>
            </label>
          </div>

          <div className="flex flex-wrap items-center gap-2 rounded-lg border border-dashed bg-muted/30 p-3">
            <label className="inline-flex cursor-pointer items-center gap-1.5 rounded-md border bg-background px-3 py-1.5 text-xs font-medium hover:bg-muted">
              <Upload size={14} />
              {t("Chọn tệp", "Choose file")}
              <input
                type="file"
                className="sr-only"
                disabled={boardArchived}
                onChange={handleFileChange}
              />
            </label>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={boardArchived}
              data-testid="b6-upload-sample-ok"
              onClick={() =>
                executeUpload({
                  clientUploadId: `sample-${Date.now()}`,
                  fileName: "sync-notes.txt",
                  mimeType: "text/plain",
                  sizeBytes: 1024,
                  previewText: "Sample safe text attachment. Never executed.",
                })
              }
            >
              {t("Tải tệp mẫu (.txt)", "Upload sample (.txt)")}
            </Button>
            <Button
              type="button"
              variant="outline"
              size="sm"
              disabled={boardArchived}
              data-testid="b6-upload-sample-blocked"
              onClick={() =>
                executeUpload({
                  clientUploadId: `bad-${Date.now()}`,
                  fileName: "payload.html",
                  mimeType: "text/html",
                  sizeBytes: 512,
                })
              }
            >
              {t("Thử tệp bị chặn (.html)", "Test blocked (.html)")}
            </Button>
          </div>

          {uploadStageLabel && (
            <p role="status" data-testid="b6-upload-stage" className="text-xs text-muted-foreground">
              {uploadStageLabel}
            </p>
          )}

          {attachError && (
            <div
              role="alert"
              data-testid="b6-attach-error"
              className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-2.5 text-xs text-destructive"
            >
              <span>{attachError}</span>
              {pendingUpload && (
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  data-testid="b6-upload-retry"
                  onClick={() => {
                    setFailStage("none");
                    executeUpload(pendingUpload, "none");
                  }}
                >
                  <RefreshCw data-icon="inline-start" />
                  {t("Thử lại (không nhân đôi)", "Retry (idempotent)")}
                </Button>
              )}
            </div>
          )}

          {attachments.length === 0 ? (
            <p className="text-xs text-muted-foreground">{t("Chưa có tệp đính kèm.", "No attachments yet.")}</p>
          ) : (
            <ul className="space-y-1.5">
              {attachments.map((att) => (
                <li
                  key={att.id}
                  data-testid={`b6-att-${att.id}`}
                  className="flex flex-wrap items-center justify-between gap-2 rounded-lg border bg-background/60 px-3 py-2 text-xs"
                >
                  <div className="min-w-0">
                    <div className="font-medium wrap-break-word">{att.fileName}</div>
                    <div className="text-[11px] text-muted-foreground">
                      {formatBytes(att.sizeBytes)} · {att.mimeType} · {att.uploadedBy}
                    </div>
                  </div>
                  <div className="flex flex-wrap items-center gap-1">
                    <Button
                      type="button"
                      variant="ghost"
                      size="sm"
                      className="h-7 px-2 text-xs"
                      onClick={() => setPreviewAttachment(previewAttachment?.id === att.id ? null : att)}
                    >
                      <Eye size={13} />
                    </Button>
                    <Button
                      type="button"
                      variant="ghost"
                      size="sm"
                      className="h-7 px-2 text-xs"
                      onClick={() => handleSafeDownload(att)}
                    >
                      <Download size={13} />
                    </Button>
                    {!boardArchived && (role === "OWNER" || role === "ADMIN" || att.uploadedBy === currentUser.name) && (
                      confirmDeleteId === att.id ? (
                        <>
                          <Button
                            type="button"
                            size="sm"
                            variant="destructive"
                            className="h-7 px-2 text-[11px]"
                            onClick={() => {
                              setAttachments((prev) => prev.filter((a) => a.id !== att.id));
                              setConfirmDeleteId(null);
                              if (previewAttachment?.id === att.id) setPreviewAttachment(null);
                            }}
                          >
                            {t("Xác nhận", "Confirm")}
                          </Button>
                          <Button type="button" size="sm" variant="outline" className="h-7 px-2 text-[11px]" onClick={() => setConfirmDeleteId(null)}>
                            {t("Huỷ", "Cancel")}
                          </Button>
                        </>
                      ) : (
                        <Button
                          type="button"
                          variant="ghost"
                          size="sm"
                          className="h-7 px-2 text-destructive"
                          onClick={() => setConfirmDeleteId(att.id)}
                        >
                          <Trash2 size={13} />
                        </Button>
                      )
                    )}
                  </div>
                </li>
              ))}
            </ul>
          )}

          {previewAttachment && (
            <pre
              data-testid="b6-att-preview"
              className="max-h-40 overflow-auto rounded-lg border bg-muted p-3 font-mono text-[11px] whitespace-pre-wrap"
            >
              {previewAttachment.previewText ??
                t("Xem trước an toàn dạng văn bản — không thực thi nội dung tệp.", "Safe text preview — file contents are never executed.")}
            </pre>
          )}
        </div>
      )}

      {tab === "history" && (
        <div className="space-y-2.5" data-testid="b6-history-panel">
          <ul className="divide-y rounded-lg border bg-background/60">
            {activitySlice.items.map((entry) => (
              <li key={entry.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-xs">
                <div className="min-w-0">
                  <span className="font-semibold">{entry.actor}</span> ·{" "}
                  <Badge variant="outline" className="text-[10px]">
                    {entry.action}
                  </Badge>
                  <p className="text-muted-foreground wrap-break-word">{entry.detail}</p>
                </div>
                <time className="text-[11px] text-muted-foreground">{entry.at.slice(11, 16)}</time>
              </li>
            ))}
          </ul>
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
            <span className="text-muted-foreground">
              {t(`Trang ${activitySlice.page + 1} · ${activitySlice.total} mục`, `Page ${activitySlice.page + 1} · ${activitySlice.total} entries`)}
            </span>
            <div className="flex gap-2">
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={activitySlice.page === 0}
                onClick={() => setActivityPage((p) => Math.max(0, p - 1))}
              >
                {t("Trước", "Prev")}
              </Button>
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={!activitySlice.hasNext}
                data-testid="b6-history-next"
                onClick={() => setActivityPage((p) => p + 1)}
              >
                {t("Sau", "Next")}
              </Button>
            </div>
          </div>
        </div>
      )}
    </section>
  );
}
