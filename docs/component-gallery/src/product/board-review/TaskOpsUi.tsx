import { useRef, useState } from "react";
import { Archive, ArchiveRestore, Link2, Lock, MessageSquare, Pencil, Plus, SlidersHorizontal, Tag, Trash2, X } from "lucide-react";
import { toast } from "sonner";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { useGallery } from "@/gallery";
import { patchTaskCollabSnapshot } from "../task-collaboration/sessionStore";
import { DemoOnly } from "../demo-mode";
import { priorityLabels, typeLabels } from "./automationLabels";
import { ErrorText, errorText } from "../errors";
import { useCloseGuard, useLeaveDetail, useUnsaved } from "../unsaved";
import { priorities, types, type Work } from "./model";
import type { BoardWork } from "./session";
import { TaskCustomFieldsSection } from "./CustomFieldsUi";
import {
  ALLOWED_MEMBERS,
  codePointLength,
  COMMENT_MAX_LENGTH,
  formatEtag,
  getTaskAssigneeIds,
  listArchivedTasks,
  MAX_TASK_ASSIGNEES,
  parseStoryPointsInput,
  sanitizeMarkdownText,
  TASK_DESCRIPTION_MAX_LENGTH,
  TASK_TITLE_MAX_LENGTH,
  VALID_STORY_POINTS,
  validateTaskDraft,
} from "./taskOps";
import {
  addDependency,
  attachLabel,
  createLabel,
  DEFAULT_LABEL_COLORS,
  deleteLabel,
  detachLabel,
  getTaskDependencies,
  getTaskLabels,
  removeDependency,
  updateLabel,
} from "./labelsDeps";
import {
  addComment,
  deleteComment,
  editComment,
  listCommentsPage,
  mentionCandidates,
  toggleCommentReaction,
} from "./discussion";

const fieldClass = "min-h-9 min-w-0 w-full rounded-lg border border-input bg-background px-2.5 py-1.5 text-sm outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40 disabled:opacity-60";

/** Multi-select member chip picker matching production contract (assigneeIds[], max 10). */
function AssigneeMultiPicker({
  value,
  onChange,
  disabled,
  label,
}: {
  value: string[];
  onChange: (next: string[]) => void;
  disabled?: boolean;
  label: string;
}) {
  const { t } = useGallery();
  const members = ALLOWED_MEMBERS.filter(Boolean);
  function toggle(id: string) {
    if (value.includes(id)) onChange(value.filter(x => x !== id));
    else if (value.length < MAX_TASK_ASSIGNEES) onChange([...value, id]);
  }
  return (
    <div className="flex flex-wrap items-center gap-1.5" role="group" aria-label={label} data-assignee-picker>
      {members.map(m => {
        const selected = value.includes(m);
        return (
          <button key={m} type="button" disabled={disabled} aria-pressed={selected} onClick={() => toggle(m)}
            className={"inline-flex min-h-7 items-center gap-1 rounded-full border px-2 text-xs font-medium " +
              (selected ? "border-primary bg-primary/10 text-primary" : "bg-background text-muted-foreground hover:text-foreground")}>
            <span className="grid size-4 place-items-center rounded-full bg-accent text-[9px] font-bold text-accent-foreground">{m}</span>
            {m}
          </button>
        );
      })}
      {value.length > 0 && !disabled && (
        <button type="button" onClick={() => onChange([])} className="px-1.5 text-[11px] text-muted-foreground underline">
          {t("Bỏ giao", "Clear")}
        </button>
      )}
      <span className="ml-auto text-[10px] text-muted-foreground tabular-nums">{value.length}/{MAX_TASK_ASSIGNEES}</span>
    </div>
  );
}

function RoleOf(work: BoardWork, boardId: string) {
  const board = work.state.boards.find(b => b.id === boardId);
  const ws = work.state.workspaces.find(w => w.id === board?.workspaceId);
  return { board, ws, role: ws?.role ?? null, archived: !!board?.archived };
}

/* ============================================================================
 * 1. CreateTaskFullDialog (GAP-029)
 * ============================================================================ */
export function CreateTaskFullDialog({
  work,
  boardId,
  open,
  onOpenChange,
  onCreated,
}: {
  work: BoardWork;
  boardId: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  onCreated?: (taskId: string) => void;
}) {
  const { t } = useGallery();
  const { board, archived } = RoleOf(work, boardId);
  const firstCol = board?.columns[0]?.id ?? "backlog";
  const [title, setTitle] = useState("");
  const [description, setDescription] = useState("");
  const [columnId, setColumnId] = useState(firstCol);
  const [assigneeIds, setAssigneeIds] = useState<string[]>([]);
  const [priority, setPriority] = useState<Work["priority"]>("medium");
  const [type, setType] = useState<Work["type"]>("TASK");
  const [pointsRaw, setPointsRaw] = useState("");
  const [start, setStart] = useState(work.state.date);
  const [due, setDue] = useState("");
  const [selectedLabels, setSelectedLabels] = useState<string[]>([]);
  const [error, setError] = useState("");
  const [confirmDiscard, setConfirmDiscard] = useState(false);

  const templates = work.automation.templates.filter(item => item.boardId === boardId);
  const [templateId, setTemplateId] = useState("");
  const template = templates.find(item => item.id === templateId);
  function applyTemplate(id: string) {
    setTemplateId(id);
    const next = templates.find(item => item.id === id);
    if (!next) return;
    setDescription(next.description);
    setPriority(next.defaultPriority);
    setType(next.defaultType);
    setPointsRaw(next.defaultPoints?.toString() ?? "");
  }

  const isDirty = !!(title || description || assigneeIds.length || due || pointsRaw || selectedLabels.length);
  const boardLabels = work.labelsDeps.labels.filter(l => l.boardId === boardId);

  function resetForm() {
    setTitle("");
    setTemplateId("");
    setDescription("");
    setColumnId(firstCol);
    setAssigneeIds([]);
    setPriority("medium");
    setType("TASK");
    setPointsRaw("");
    setStart(work.state.date);
    setDue("");
    setSelectedLabels([]);
    setError("");
    setConfirmDiscard(false);
  }

  function requestClose() {
    if (isDirty && !confirmDiscard) {
      setConfirmDiscard(true);
      return;
    }
    resetForm();
    onOpenChange(false);
  }

  function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    const pts = parseStoryPointsInput(pointsRaw);
    if (pts.error) {
      setError(pts.error);
      return;
    }
    const draft = {
      title,
      description,
      columnId,
      owner: assigneeIds[0] ?? "",
      assigneeIds,
      priority,
      type,
      points: pts.value,
      start: start || work.state.date,
      due: due || null,
    };
    const valid = validateTaskDraft(work.state, boardId, draft);
    if (!valid.ok) {
      setError(valid.code);
      return;
    }
    try {
      const id = work.createFullTask(boardId, draft, selectedLabels);
      if (template?.checklist.length && board) patchTaskCollabSnapshot(board.workspaceId, boardId, id, current => ({ ...current,
        items: template.checklist.map((item, position) => ({ id: `chk-${id}-${position}`, taskId: id, title: item, completed: false,
          position, source: "MANUAL", updatedAt: work.state.date + "T00:00:00Z" })) }));
      toast.success(t(`Đã tạo ${id}`, `Created ${id}`));
      resetForm();
      onOpenChange(false);
      onCreated?.(id);
    } catch (reason) {
      setError((reason as Error).message);
    }
  }

  return (
    <Dialog open={open} onOpenChange={next => { if (!next) requestClose(); else onOpenChange(true); }}>
      <DialogContent className="max-h-[92dvh] gap-3 overflow-y-auto p-4 sm:max-w-xl sm:p-6" data-create-task-full>
        <DialogTitle className="text-lg font-semibold">{t("Tạo task chi tiết", "Create task")}</DialogTitle>
        <DialogDescription className="text-xs text-muted-foreground">
          {t("Tiêu đề tối đa 255 ký tự, mô tả tối đa 10.000 ký tự.", "Title up to 255 characters, description up to 10,000.")}
        </DialogDescription>
        {archived && <p role="status" className="text-sm text-destructive">{t("Board đã lưu trữ · Chỉ đọc", "Archived board · Read only")}</p>}
        <form className="grid gap-3" onSubmit={handleSubmit}>
          <label className="grid gap-1 text-sm font-medium">{t("Mẫu", "Template")}
            <select className={fieldClass} value={templateId} onChange={event => applyTemplate(event.target.value)} disabled={archived} data-create-template>
              <option value="">{t("Không dùng mẫu", "No template")}</option>
              {templates.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
            {!!template?.checklist.length && <span className="text-xs font-normal text-muted-foreground">{t(`Thêm sẵn ${template.checklist.length} mục checklist`, `Adds ${template.checklist.length} checklist items`)}</span>}
          </label>
          <label className="grid gap-1 text-sm font-medium">
            <span>{t("Tiêu đề", "Title")} <span className="text-xs font-normal text-muted-foreground">({codePointLength(title)}/{TASK_TITLE_MAX_LENGTH})</span></span>
            <Input value={title} onChange={e => { setTitle(e.target.value); setError(""); }} disabled={archived} aria-label={t("Tiêu đề task", "Task title")} />
          </label>
          <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
            <label className="grid gap-1 text-xs font-medium">
              {t("Cột", "Column")}
              <select className={fieldClass} value={columnId} onChange={e => setColumnId(e.target.value)} disabled={archived} aria-label={t("Cột", "Column")}>
                {(board?.columns ?? []).map(c => <option key={c.id} value={c.id}>{c.name}</option>)}
              </select>
            </label>
            <div className="col-span-2 grid gap-1 text-xs font-medium sm:col-span-3">
              <span>{t("Phụ trách (nhiều người)", "Assignees")}</span>
              <AssigneeMultiPicker value={assigneeIds} onChange={setAssigneeIds} disabled={archived} label={t("Phụ trách", "Assignees")} />
            </div>
            <label className="grid gap-1 text-xs font-medium">
              {t("Ưu tiên", "Priority")}
              <select className={fieldClass} value={priority} onChange={e => setPriority(e.target.value as Work["priority"])} disabled={archived} aria-label={t("Ưu tiên", "Priority")}>
                {priorities.map(p => <option key={p} value={p}>{t(...priorityLabels[p])}</option>)}
              </select>
            </label>
            <label className="grid gap-1 text-xs font-medium">
              {t("Loại việc", "Issue type")}
              <select className={fieldClass} value={type} onChange={e => setType(e.target.value as Work["type"])} disabled={archived} aria-label={t("Loại việc", "Issue type")}>
                {types.map(tp => <option key={tp} value={tp}>{t(...typeLabels[tp])}</option>)}
              </select>
            </label>
            <label className="grid gap-1 text-xs font-medium">
              {t("Story points", "Story points")}
              <Input type="text" inputMode="numeric" placeholder={"0–21"}
                value={pointsRaw} onChange={e => setPointsRaw(e.target.value)} disabled={archived} aria-label="Story points" />
              <span className="font-normal text-muted-foreground">{t("Để trống hoặc 0, 1, 2, 3, 5, 8, 13, 21", "Empty, or 0, 1, 2, 3, 5, 8, 13, 21")}</span>
            </label>
          </div>
          <div className="grid grid-cols-2 gap-3">
            <label className="grid gap-1 text-xs font-medium">
              {t("Ngày bắt đầu", "Start date")}
              <Input type="date" value={start} onChange={e => setStart(e.target.value)} disabled={archived} aria-label={t("Ngày bắt đầu", "Start date")} />
            </label>
            <label className="grid gap-1 text-xs font-medium">
              {t("Hạn chót", "Due date")}
              <Input type="date" value={due} onChange={e => setDue(e.target.value)} disabled={archived} aria-label={t("Hạn chót", "Due date")} />
            </label>
          </div>
          <label className="grid gap-1 text-xs font-medium">
            <span>{t("Mô tả (Markdown an toàn)", "Description (safe Markdown)")} ({codePointLength(description)}/{TASK_DESCRIPTION_MAX_LENGTH})</span>
            <textarea className={fieldClass + " min-h-20 resize-y"} value={description}
              onChange={e => setDescription(e.target.value)} disabled={archived} aria-label={t("Mô tả task", "Task description")} />
          </label>
          {boardLabels.length > 0 && (
            <fieldset className="space-y-1">
              <legend className="text-xs font-medium">{t("Nhãn", "Labels")}</legend>
              <div className="flex flex-wrap gap-1.5">
                {boardLabels.map(lbl => {
                  const active = selectedLabels.includes(lbl.id);
                  return (
                    <button key={lbl.id} type="button" aria-pressed={active}
                      onClick={() => setSelectedLabels(prev => active ? prev.filter(x => x !== lbl.id) : [...prev, lbl.id])}
                      className={"flex min-h-7 items-center gap-1.5 rounded-full border px-2.5 text-xs " + (active ? "border-primary bg-primary/10 font-semibold" : "bg-background")}>
                      <span className="size-2.5 rounded-full" style={{ backgroundColor: lbl.color }} />
                      {lbl.name}
                    </button>
                  );
                })}
              </div>
            </fieldset>
          )}
          {error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>}
          {confirmDiscard && (
            <div role="alertdialog" className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/5 p-2.5 text-xs">
              <span>{t("Bạn có thay đổi chưa lưu. Bỏ nháp này?", "You have unsaved changes. Discard this draft?")}</span>
              <div className="flex gap-2">
                <Button type="button" size="sm" variant="outline" onClick={() => setConfirmDiscard(false)}>{t("Tiếp tục sửa", "Keep editing")}</Button>
                <Button type="button" size="sm" variant="destructive" onClick={() => { resetForm(); onOpenChange(false); }}>{t("Bỏ nháp", "Discard")}</Button>
              </div>
            </div>
          )}
          <div className="flex justify-end gap-2 border-t pt-3">
            <Button type="button" variant="outline" onClick={requestClose}>{t("Hủy", "Cancel")}</Button>
            <Button type="submit" disabled={archived}>{t("Tạo task", "Create task")}</Button>
          </div>
        </form>
      </DialogContent>
    </Dialog>
  );
}

/* ============================================================================
 * 2. BoardLabelsManager (GAP-032)
 * ============================================================================ */
export function BoardLabelsManager({ work, boardId }: { work: BoardWork; boardId: string }) {
  const { t } = useGallery();
  const { archived } = RoleOf(work, boardId);
  const [name, setName] = useState("");
  const [color, setColor] = useState<string>(DEFAULT_LABEL_COLORS[0]);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [error, setError] = useState("");

  const boardLabels = work.labelsDeps.labels.filter(l => l.boardId === boardId);

  function submit(e: React.FormEvent) {
    e.preventDefault();
    try {
      if (editingId) {
        const next = updateLabel(work.state, work.labelsDeps, boardId, editingId, name, color);
        work.setLabelsDeps(next);
        setEditingId(null);
      } else {
        const next = createLabel(work.state, work.labelsDeps, boardId, name, color).ld;
        work.setLabelsDeps(next);
      }
      setName("");
      setError("");
    } catch (reason) {
      setError((reason as Error).message);
    }
  }

  return (
    <div className="space-y-3" data-labels-manager>
      {archived && <p role="status" className="text-sm text-destructive">{t("Board lưu trữ · Chỉ đọc", "Archived board · Read only")}</p>}
      <DemoOnly><label className="flex items-center gap-2 text-xs text-muted-foreground">
        <input type="checkbox" className="size-4 accent-primary"
          checked={!!work.labelsDeps.simulate429}
          onChange={e => work.setLabelsDeps(prev => ({ ...prev, simulate429: e.target.checked }))} />
        {t("Mô phỏng lỗi 429 (rate limit)", "Simulate 429 rate limit")}
      </label></DemoOnly>
      <form className="flex flex-wrap items-end gap-2" onSubmit={submit}>
        <label className="grid min-w-0 flex-1 gap-1 text-xs font-medium">
          {editingId ? t("Sửa tên nhãn", "Edit label name") : t("Tên nhãn mới", "New label name")}
          <Input value={name} onChange={e => setName(e.target.value)} disabled={archived} placeholder="bug, backend..." />
        </label>
        <label className="grid gap-1 text-xs font-medium">
          {t("Màu", "Color")}
          <input type="color" className="h-9 w-12 cursor-pointer rounded border" value={color} onChange={e => setColor(e.target.value)} disabled={archived} />
        </label>
        <Button type="submit" size="sm" disabled={archived}>
          <Plus className="size-4" />{editingId ? t("Lưu nhãn", "Save") : t("Thêm nhãn", "Add")}
        </Button>
        {editingId && (
          <Button type="button" size="sm" variant="outline" onClick={() => { setEditingId(null); setName(""); setError(""); }}>
            {t("Hủy", "Cancel")}
          </Button>
        )}
      </form>
      {error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>}
      <ul className="divide-y rounded-lg border">
        {boardLabels.map(lbl => (
          <li key={lbl.id} className="flex items-center gap-2 px-3 py-2 text-sm">
            <span className="size-3 shrink-0 rounded-full" style={{ backgroundColor: lbl.color }} />
            <span className="min-w-0 flex-1 truncate font-medium">{lbl.name}</span>
            <code className="hidden text-xs text-muted-foreground sm:inline">{lbl.color}</code>
            {!archived && (
              <>
                <Button size="icon" variant="ghost" aria-label={t(`Sửa ${lbl.name}`, `Edit ${lbl.name}`)}
                  onClick={() => { setEditingId(lbl.id); setName(lbl.name); setColor(lbl.color); setError(""); }}>
                  <Pencil className="size-3.5" />
                </Button>
                <Button size="icon" variant="ghost" aria-label={t(`Xóa ${lbl.name}`, `Delete ${lbl.name}`)}
                  onClick={() => {
                    try {
                      work.setLabelsDeps(deleteLabel(work.state, work.labelsDeps, boardId, lbl.id));
                      setError("");
                    } catch (reason) { setError((reason as Error).message); }
                  }}>
                  <Trash2 className="size-3.5 text-destructive" />
                </Button>
              </>
            )}
          </li>
        ))}
        {boardLabels.length === 0 && <li className="px-3 py-4 text-center text-xs text-muted-foreground">{t("Chưa có nhãn nào.", "No labels yet.")}</li>}
      </ul>
    </div>
  );
}

/* ============================================================================
 * 3. ArchivedCardsDrawer (GAP-031)
 * ============================================================================ */
export function ArchivedCardsDrawer({ work, boardId }: { work: BoardWork; boardId: string }) {
  const { t, title: taskTitle } = useGallery();
  const { archived: boardArchived } = RoleOf(work, boardId);
  const [page, setPage] = useState(0);
  const [error, setError] = useState("");
  const size = 5;
  const data = listArchivedTasks(work.state, boardId, page, size);
  const pageCount = Math.max(1, Math.ceil(data.total / size));

  return (
    <div className="space-y-3" data-archived-drawer>
      <p className="text-xs text-muted-foreground">
        {t(`Tổng cộng ${data.total} task đã lưu trữ.`, `${data.total} archived task(s).`)}
      </p>
      {error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>}
      <ul className="divide-y rounded-lg border">
        {data.rows.map(task => (
          <li key={task.id} className="space-y-2 px-3 py-2.5 text-sm">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="min-w-0 flex-1">
                <span className="font-mono text-xs text-muted-foreground">{task.id}</span>{" "}
                <span className="font-medium break-words">{taskTitle(task)}</span>
              </div>
              <div className="flex gap-1.5">
                <Button size="sm" variant="outline" disabled={boardArchived}
                  onClick={() => {
                    try {
                      work.archiveTasks(boardId, [task.id], false);
                      setError("");
                      toast.success(t(`Đã khôi phục ${task.id}`, `Restored ${task.id}`));
                    } catch (reason) { setError((reason as Error).message); }
                  }}>
                  <ArchiveRestore className="size-3.5" />{t("Khôi phục", "Restore")}
                </Button>
              </div>
            </div>
          </li>
        ))}
        {data.rows.length === 0 && (
          <li className="px-3 py-6 text-center text-xs text-muted-foreground">
            {t("Không có task nào trong lưu trữ.", "No archived tasks.")}
          </li>
        )}
      </ul>
      {pageCount > 1 && (
        <div className="flex items-center justify-between text-xs">
          <Button size="sm" variant="outline" disabled={page === 0} onClick={() => setPage(p => Math.max(0, p - 1))}>
            {t("Trước", "Prev")}
          </Button>
          <span>{page + 1} / {pageCount}</span>
          <Button size="sm" variant="outline" disabled={page + 1 >= pageCount} onClick={() => setPage(p => Math.min(pageCount - 1, p + 1))}>
            {t("Sau", "Next")}
          </Button>
        </div>
      )}
    </div>
  );
}

/* ============================================================================
 * 4A. TaskDescriptionBlock (clean read view + click-to-edit Markdown)
 * ============================================================================ */
export function TaskDescriptionBlock({
  work,
  boardId,
  taskId,
  fallback,
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
  fallback?: string;
}) {
  const { t } = useGallery();
  const { archived: boardArchived } = RoleOf(work, boardId);
  const task = work.state.tasks.find(item => item.boardId === boardId && item.id === taskId);
  const saved = work.taskOps.descriptions[taskId] ?? "";
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState(saved);
  const [error, setError] = useState("");
  const currentVersion = work.taskOps.versions[taskId] ?? 1;
  useUnsaved(editing && draft !== saved);

  if (!task || work.taskOps.deleted[taskId]) return null;

  function saveDesc() {
    if (!task) return;
    try {
      work.saveTaskVersioned(boardId, taskId, formatEtag(currentVersion), {
        title: task.title,
        description: draft,
        columnId: task.columnId,
        owner: task.owner,
        priority: task.priority,
        type: task.type,
        points: task.points,
        start: task.start,
        due: task.due,
      });
      setEditing(false);
      setError("");
      toast.success(t("Đã lưu mô tả", "Description saved"));
    } catch (reason) {
      setError((reason as Error).message);
    }
  }

  return (
    <div className="space-y-1.5" data-task-description>
      <div className="flex items-center justify-between gap-2">
        <span className="text-xs font-medium text-muted-foreground">{t("Mô tả", "Description")}</span>
        {!boardArchived && !editing && (
          <Button type="button" variant="ghost" size="sm" className="h-6 px-2 text-xs" onClick={() => { setDraft(saved); setEditing(true); setError(""); }}>
            <Pencil className="size-3" />{t("Sửa", "Edit")}
          </Button>
        )}
      </div>
      {editing ? (
        <div className="space-y-2">
          <textarea
            className={fieldClass + " min-h-24 resize-y"}
            value={draft}
            onChange={e => setDraft(e.target.value)}
            placeholder={t("Thêm mô tả (Markdown an toàn)…", "Add a description (safe Markdown)…")}
            aria-label={t("Mô tả công việc", "Task description")}
          />
          {error && <p role="alert" className="text-xs text-destructive"><ErrorText code={error}/></p>}
          <div className="flex items-center justify-between gap-2">
            <span className="text-[11px] text-muted-foreground tabular-nums">{codePointLength(draft)}/{TASK_DESCRIPTION_MAX_LENGTH}</span>
            <div className="flex gap-1.5">
              <Button type="button" size="sm" variant="outline" onClick={() => { setEditing(false); setError(""); }}>{t("Hủy", "Cancel")}</Button>
              <Button type="button" size="sm" onClick={saveDesc}>{t("Lưu mô tả", "Save")}</Button>
            </div>
          </div>
        </div>
      ) : (
        <p className="max-w-prose whitespace-pre-wrap text-sm leading-relaxed text-foreground/90" data-markdown-preview>
          {saved ? sanitizeMarkdownText(saved) : (fallback || t("Chưa có mô tả.", "No description yet."))}
        </p>
      )}
    </div>
  );
}

/* ============================================================================
 * 4B. TaskDependenciesPanel (tab inside main column)
 * ============================================================================ */
export function TaskDependenciesPanel({
  work,
  boardId,
  taskId,
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
}) {
  const { t, openTask } = useGallery();
  const { archived: boardArchived } = RoleOf(work, boardId);
  const deps = getTaskDependencies(work.labelsDeps, boardId, taskId);
  const otherTasks = work.state.tasks.filter(item => item.boardId === boardId && !item.archived && item.id !== taskId);
  const [depTarget, setDepTarget] = useState("");
  const [depDir, setDepDir] = useState<"blockedBy" | "blocking">("blockedBy");
  const [depError, setDepError] = useState("");

  return (
    <section className="space-y-3" data-task-dependencies>
      <div className="flex flex-wrap items-center gap-2 text-xs">
        <Badge variant={deps.blockedBy.length ? "destructive" : "secondary"}>
          {t(`Bị chặn bởi: ${deps.blockedBy.length}`, `Blocked by: ${deps.blockedBy.length}`)}
        </Badge>
        <Badge variant="outline">
          {t(`Đang chặn: ${deps.blocking.length}`, `Blocking: ${deps.blocking.length}`)}
        </Badge>
      </div>
      <div className="grid gap-3 sm:grid-cols-2">
        <div className="space-y-1.5">
          <p className="text-xs font-medium text-muted-foreground">{t("Bị chặn bởi", "Blocked by")}</p>
          {deps.blockedBy.map(id => (
            <div key={id} className="flex items-center justify-between gap-2 rounded-lg border bg-background px-2.5 py-1.5 text-xs">
              <button type="button" className="font-mono text-primary hover:underline" onClick={() => openTask(id)}>{id}</button>
              {!boardArchived && (
                <Button size="icon" variant="ghost" className="size-6" aria-label={t(`Gỡ ${id}`, `Remove ${id}`)}
                  onClick={() => work.setLabelsDeps(removeDependency(work.state, work.labelsDeps, boardId, id, taskId))}>
                  <X className="size-3" />
                </Button>
              )}
            </div>
          ))}
          {deps.blockedBy.length === 0 && <p className="text-xs text-muted-foreground">{t("Không có.", "None.")}</p>}
        </div>
        <div className="space-y-1.5">
          <p className="text-xs font-medium text-muted-foreground">{t("Đang chặn", "Blocking")}</p>
          {deps.blocking.map(id => (
            <div key={id} className="flex items-center justify-between gap-2 rounded-lg border bg-background px-2.5 py-1.5 text-xs">
              <button type="button" className="font-mono text-primary hover:underline" onClick={() => openTask(id)}>{id}</button>
              {!boardArchived && (
                <Button size="icon" variant="ghost" className="size-6" aria-label={t(`Gỡ ${id}`, `Remove ${id}`)}
                  onClick={() => work.setLabelsDeps(removeDependency(work.state, work.labelsDeps, boardId, taskId, id))}>
                  <X className="size-3" />
                </Button>
              )}
            </div>
          ))}
          {deps.blocking.length === 0 && <p className="text-xs text-muted-foreground">{t("Không có.", "None.")}</p>}
        </div>
      </div>
      {!boardArchived && (
        <div className="flex flex-wrap items-center gap-2 border-t pt-3">
          <select className={fieldClass + " w-auto"} value={depDir} onChange={e => setDepDir(e.target.value as typeof depDir)}>
            <option value="blockedBy">{t("Bị chặn bởi", "Blocked by")}</option>
            <option value="blocking">{t("Đang chặn", "Blocking")}</option>
          </select>
          <select className={fieldClass + " w-auto min-w-0 flex-1"} value={depTarget} onChange={e => { setDepTarget(e.target.value); setDepError(""); }}>
            <option value="">{t("Chọn task liên quan…", "Select task…")}</option>
            {otherTasks.map(item => <option key={item.id} value={item.id}>{item.id} · {item.title.slice(0, 32)}</option>)}
          </select>
          <Button size="sm" variant="outline" disabled={!depTarget} onClick={() => {
            try {
              work.setLabelsDeps(
                depDir === "blockedBy"
                  ? addDependency(work.state, work.labelsDeps, boardId, depTarget, taskId)
                  : addDependency(work.state, work.labelsDeps, boardId, taskId, depTarget),
              );
              setDepTarget("");
              setDepError("");
            } catch (reason) {
              setDepError((reason as Error).message);
            }
          }}><Link2 className="size-3.5" />{t("Liên kết", "Link")}</Button>
        </div>
      )}
      {depError && <p role="alert" className="text-xs text-destructive"><ErrorText code={depError}/></p>}
    </section>
  );
}

/* ============================================================================
 * 4C. TaskPropertiesInspector (compact right sidebar: fields + labels + QA)
 * ============================================================================ */
export function TaskPropertiesInspector({
  work,
  boardId,
  taskId,
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
}) {
  const { t } = useGallery();
  const { board, archived: boardArchived } = RoleOf(work, boardId);
  const task = work.state.tasks.find(item => item.boardId === boardId && item.id === taskId);
  const isDeleted = !!work.taskOps.deleted[taskId];
  const currentVersion = work.taskOps.versions[taskId] ?? 1;

  const [loadedVersion, setLoadedVersion] = useState(currentVersion);
  const [columnId, setColumnId] = useState(task?.columnId ?? board?.columns[0]?.id ?? "backlog");
  const [assigneeIds, setAssigneeIds] = useState<string[]>(() => (task ? getTaskAssigneeIds(task) : []));
  const [priority, setPriority] = useState<Work["priority"]>(task?.priority ?? "medium");
  const [type, setType] = useState<Work["type"]>(task?.type ?? "TASK");
  const [pointsRaw, setPointsRaw] = useState(task?.points === null || task?.points === undefined ? "" : String(task.points));
  const [start, setStart] = useState(task?.start ?? work.state.date);
  const [due, setDue] = useState(task?.due ?? "");
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState<null | { serverVersion: number }>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const leaveDetail = useLeaveDetail();
  useUnsaved(!!task && (columnId !== task.columnId || priority !== task.priority || type !== task.type ||
    pointsRaw !== (task.points === null ? "" : String(task.points)) || start !== task.start || due !== (task.due ?? "") ||
    assigneeIds.join() !== getTaskAssigneeIds(task).join()));

  if (isDeleted || !task) {
    return (
      <section role="alert" className="rounded-xl border border-destructive/40 bg-destructive/5 p-3 text-sm text-destructive" data-remote-deleted>
        <Lock className="mr-1.5 inline size-4" />
        {t("Task đã bị xóa từ phiên khác. Không thể lưu thay đổi.", "Task was deleted remotely. Editing is locked.")}
      </section>
    );
  }

  const boardLabels = work.labelsDeps.labels.filter(l => l.boardId === boardId);
  const attachedIds = new Set(getTaskLabels(work.labelsDeps, task).map(l => l.id));

  function saveDetails() {
    if (!task) return;
    const pts = parseStoryPointsInput(pointsRaw);
    if (pts.error) { setError(pts.error); return; }
    try {
      const res = work.saveTaskVersioned(boardId, taskId, formatEtag(loadedVersion), {
        title: task.title,
        description: work.taskOps.descriptions[taskId] ?? "",
        columnId,
        owner: assigneeIds[0] ?? "",
        assigneeIds,
        priority,
        type,
        points: pts.value,
        start,
        due: due || null,
      });
      setLoadedVersion(res.version);
      setConflict(null);
      setError("");
      toast.success(t("Đã lưu thuộc tính", "Fields saved"));
    } catch (reason) {
      const code = (reason as Error).message;
      if (code === "VERSION_CONFLICT") {
        setConflict({ serverVersion: work.taskOps.versions[taskId] ?? currentVersion });
      }
      setError(code);
    }
  }

  function reloadFromLatest() {
    if (!task) return;
    setLoadedVersion(work.taskOps.versions[taskId] ?? 1);
    setColumnId(task.columnId);
    setAssigneeIds(getTaskAssigneeIds(task));
    setPriority(task.priority);
    setType(task.type);
    setPointsRaw(task.points === null || task.points === undefined ? "" : String(task.points));
    setStart(task.start);
    setDue(task.due ?? "");
    setConflict(null);
    setError("");
  }

  function simulateConflict() {
    work.setTaskOps(prev => ({
      ...prev,
      versions: { ...prev.versions, [taskId]: (prev.versions[taskId] ?? 1) + 1 },
    }));
    toast.info(t("Đã mô phỏng cập nhật từ phiên khác (If-Match cũ).", "Simulated remote version bump (stale If-Match)."));
  }

  return (
    <section className="space-y-4 rounded-xl border border-border bg-card p-4" data-task-extras>
      <div className="flex items-center justify-between gap-2">
        <h3 className="text-xs font-semibold uppercase tracking-wide text-muted-foreground">
          {t("Thuộc tính", "Properties")}
        </h3>
        {!boardArchived && (
          <div className="flex gap-1.5">
          <Button size="sm" variant="outline" className="h-7 px-2 text-xs" onClick={() => {
            const undo = work.archiveTasks(boardId, [taskId], !task.archived);
            toast.success(t(`Đã lưu trữ ${taskId}`, `Archived ${taskId}`), {
              action: {
                label: t("Hoàn tác", "Undo"),
                onClick: () => {
                  const res = work.runUndo(undo);
                  if (res.skippedDeletedIds.length) toast.error(t("Không thể hoàn tác task đã bị xóa.", "Cannot undo a deleted task."));
                },
              },
            });
          }}>
            <Archive className="size-3.5" />{task.archived ? t("Khôi phục", "Restore") : t("Lưu trữ", "Archive")}
          </Button>
          {!task.archived && <Button size="sm" variant="outline" className="h-7 px-2 text-xs text-destructive" data-delete-task
            onClick={() => setConfirmDelete(true)}>
            <Trash2 className="size-3.5" />{t("Xóa", "Delete")}
          </Button>}
          </div>
        )}
      </div>
      {confirmDelete && (
        <div role="alertdialog" aria-label={t("Xóa vĩnh viễn công việc", "Permanently delete task")}
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-destructive/10 px-3 py-2 text-xs">
          <span>{t(`Xóa vĩnh viễn ${taskId}? Không thể hoàn tác.`, `Permanently delete ${taskId}? This cannot be undone.`)}</span>
          <div className="flex gap-1.5">
            <Button autoFocus size="sm" variant="outline" onClick={() => setConfirmDelete(false)}>{t("Hủy", "Cancel")}</Button>
            <Button size="sm" variant="destructive" onClick={() => leaveDetail(() => {
              try {
                work.removeTaskPermanently(boardId, taskId);
                toast.success(t(`Đã xóa vĩnh viễn ${taskId}`, `Deleted ${taskId}`));
              } catch (reason) { toast.error(errorText((reason as Error).message, t)); }
            })}>{t("Xác nhận xóa", "Confirm delete")}</Button>
          </div>
        </div>
      )}

      {/* Compact key-value rows (Linear-style) */}
      <div className="grid grid-cols-[5.5rem_minmax(0,1fr)] items-center gap-x-2 gap-y-2 text-xs">
        <span className="text-muted-foreground">{t("Cột", "Column")}</span>
        <select className={fieldClass + " min-h-8 py-1 text-xs"} value={columnId} onChange={e => setColumnId(e.target.value)} disabled={boardArchived} aria-label={t("Cột", "Column")}>
          {(board?.columns ?? []).map(c => <option key={c.id} value={c.id}>{c.name}</option>)}
        </select>

        <span className="text-muted-foreground">{t("Phụ trách", "Assignees")}</span>
        <AssigneeMultiPicker value={assigneeIds} onChange={setAssigneeIds} disabled={boardArchived} label={t("Phụ trách", "Assignees")} />

        <span className="text-muted-foreground">{t("Ưu tiên", "Priority")}</span>
        <select className={fieldClass + " min-h-8 py-1 text-xs"} value={priority} onChange={e => setPriority(e.target.value as Work["priority"])} disabled={boardArchived} aria-label={t("Ưu tiên", "Priority")}>
          {priorities.map(p => <option key={p} value={p}>{t(...priorityLabels[p])}</option>)}
        </select>

        <span className="text-muted-foreground">{t("Loại việc", "Type")}</span>
        <select className={fieldClass + " min-h-8 py-1 text-xs"} value={type} onChange={e => setType(e.target.value as Work["type"])} disabled={boardArchived} aria-label={t("Loại việc", "Type")}>
          {types.map(tp => <option key={tp} value={tp}>{t(...typeLabels[tp])}</option>)}
        </select>

        <span className="text-muted-foreground">{t("Điểm", "Points")}</span>
        <Input className="h-8 text-xs" type="text" inputMode="numeric" value={pointsRaw} placeholder={t("Trống / 0..21", "Empty / 0..21")}
          onChange={e => setPointsRaw(e.target.value)} disabled={boardArchived} aria-label={t("Story points của task", "Task story points")} />

        <span className="text-muted-foreground">{t("Bắt đầu", "Start")}</span>
        <Input className="h-8 text-xs" type="date" value={start} onChange={e => setStart(e.target.value)} disabled={boardArchived} aria-label={t("Bắt đầu", "Start")} />

        <span className="text-muted-foreground">{t("Hạn chót", "Due")}</span>
        <Input className="h-8 text-xs" type="date" value={due} onChange={e => setDue(e.target.value)} disabled={boardArchived} aria-label={t("Hạn chót", "Due")} />
      </div>

      {error && <p role="alert" className="text-xs text-destructive"><ErrorText code={error}/></p>}
      {conflict && (
        <div role="alertdialog" className="space-y-2 rounded-lg border border-amber-500/50 bg-amber-500/10 p-2.5 text-xs">
          <p>{t("Bản nháp của bạn vẫn được giữ. Tải bản mới sẽ thay thế bản nháp.",
            "Your draft is kept. Loading the latest version replaces it.")}</p>
          <div className="flex gap-1.5">
            <Button size="sm" variant="outline" onClick={reloadFromLatest}>{t("Tải bản mới", "Reload latest")}</Button>
            <Button size="sm" variant="ghost" onClick={() => { setConflict(null); setError(""); }}>{t("Giữ nháp", "Keep draft")}</Button>
          </div>
        </div>
      )}
      {!boardArchived && (
        <Button size="sm" className="w-full" onClick={saveDetails}>{t("Lưu thuộc tính", "Save fields")}</Button>
      )}

      {/* Multi-label picker (GAP-032) */}
      <div className="space-y-2 border-t pt-3" data-task-label-picker>
        <h4 className="flex items-center gap-1.5 text-xs font-semibold uppercase tracking-wide text-muted-foreground">
          <Tag className="size-3.5" />{t("Nhãn", "Labels")} ({attachedIds.size})
        </h4>
        <div className="flex flex-wrap gap-1.5">
          {boardLabels.map(lbl => {
            const attached = attachedIds.has(lbl.id);
            return (
              <button key={lbl.id} type="button" disabled={boardArchived} aria-pressed={attached}
                onClick={() => {
                  try {
                    work.setLabelsDeps(attached
                      ? detachLabel(work.state, work.labelsDeps, boardId, taskId, lbl.id)
                      : attachLabel(work.state, work.labelsDeps, boardId, taskId, lbl.id));
                  } catch (reason) { toast.error(errorText((reason as Error).message, t)); }
                }}
                className={"flex min-h-6 items-center gap-1.5 rounded-full border px-2 text-xs " + (attached ? "border-primary bg-primary/10 font-semibold" : "bg-background")}>
                <span className="size-2 rounded-full" style={{ backgroundColor: lbl.color }} />
                {lbl.name}
                {attached && <X className="size-3" />}
              </button>
            );
          })}
        </div>
      </div>

      {/* Collapsible QA / Simulation tools */}
      {!boardArchived && (
        <DemoOnly><details className="border-t pt-2.5 text-xs" data-qa-tools>
          <summary className="cursor-pointer select-none text-[11px] font-medium text-muted-foreground hover:text-foreground">
            {t("Thử nghiệm QA", "QA tools")} · <code className="font-mono">{formatEtag(loadedVersion)}</code>
          </summary>
          <div className="mt-2 space-y-2">
            <Button size="sm" variant="outline" className="h-7 w-full text-xs" onClick={simulateConflict}>
              {t("Mô phỏng conflict", "Simulate conflict")}
            </Button>
            <label className="flex items-center gap-1.5 text-[11px] text-muted-foreground">
              <input type="checkbox" className="size-3.5 accent-primary"
                checked={!!work.discussion.simulateSendError}
                onChange={e => work.setDiscussion(prev => ({ ...prev, simulateSendError: e.target.checked }))} />
              {t("Mô phỏng lỗi gửi bình luận", "Simulate comment send error")}
            </label>
            <p className="text-[11px] text-muted-foreground">
              {t("Story points hợp lệ: ", "Allowed points: ")}{VALID_STORY_POINTS.join(", ")}
            </p>
          </div>
        </details></DemoOnly>
      )}
    </section>
  );
}

/* ============================================================================
 * 4D. TaskMetaSummary (read-only badges, colored labels, compact meta row)
 * ============================================================================ */
export function TaskMetaSummary({
  work,
  boardId,
  taskId,
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
}) {
  const { t, date } = useGallery();
  const task = work.state.tasks.find(item => item.boardId === boardId && item.id === taskId);
  if (!task) return null;
  const labels = getTaskLabels(work.labelsDeps, task);
  const deps = getTaskDependencies(work.labelsDeps, boardId, taskId);
  const cfDefs = work.customFields.definitions.filter(d => d.boardId === boardId);
  const cfVals = work.customFields.values[taskId] ?? {};
  const filledCf = cfDefs.filter(d => {
    const v = cfVals[d.id];
    return v !== undefined && v !== null && String(v).trim() !== "";
  });

  const priorityTone =
    task.priority === "urgent"
      ? "border-destructive/50 bg-destructive/10 text-destructive"
      : task.priority === "high"
        ? "border-amber-500/50 bg-amber-500/10 text-amber-700 dark:text-amber-400"
        : "";

  return (
    <div className="space-y-2" data-task-meta-summary>
      <div className="flex flex-wrap items-center gap-1.5">
        <Badge variant="outline" className={"text-[11px] " + priorityTone}>{t(...priorityLabels[task.priority])}</Badge>
        <Badge variant="outline" className="text-[11px]">{t(...typeLabels[task.type])}</Badge>
        {task.points !== null && task.points !== undefined && (
          <Badge variant="secondary" className="text-[11px] tabular-nums">{task.points} pts</Badge>
        )}
        {deps.blockedBy.length > 0 && (
          <Badge variant="destructive" className="text-[11px]">
            {t(`Bị chặn (${deps.blockedBy.length})`, `Blocked (${deps.blockedBy.length})`)}
          </Badge>
        )}
        {labels.map(lbl => (
          <span
            key={lbl.id}
            className="inline-flex items-center gap-1.5 rounded-full border px-2 py-0.5 text-[11px] font-medium"
            style={{ borderColor: lbl.color, backgroundColor: `${lbl.color}18` }}
          >
            <span className="size-2 rounded-full" style={{ backgroundColor: lbl.color }} />
            {lbl.name}
          </span>
        ))}
      </div>
      <dl className="flex flex-wrap items-center gap-x-4 gap-y-1 text-xs text-muted-foreground">
        <div className="flex items-center gap-1.5">
          <dt className="inline">{t("Phụ trách:", "Assignees:")}</dt>
          <dd className="inline-flex items-center gap-1 font-medium text-foreground" data-task-assignees>
            {(() => {
              const ids = getTaskAssigneeIds(task);
              if (!ids.length) return t("Chưa giao", "Unassigned");
              return (
                <>
                  <span aria-hidden="true" className="flex -space-x-1.5">
                    {ids.slice(0, 3).map(id => (
                      <span key={id} className="grid size-5 place-items-center rounded-full border border-background bg-accent text-[9px] font-bold text-accent-foreground">{id}</span>
                    ))}
                    {ids.length > 3 && (
                      <span className="grid size-5 place-items-center rounded-full border border-background bg-muted text-[9px] font-bold">+{ids.length - 3}</span>
                    )}
                  </span>
                  <span>{ids.join(", ")}</span>
                </>
              );
            })()}
          </dd>
        </div>
        <div>
          <dt className="inline">{t("Lịch:", "Schedule:")} </dt>
          <dd className="inline font-medium text-foreground">
            {date(task.start)} → {task.due ? date(task.due) : t("Chưa có hạn", "No due")}
          </dd>
        </div>
        {filledCf.map(d => (
          <div key={d.id}>
            <dt className="inline">{d.name}: </dt>
            <dd className="inline font-medium text-foreground">{String(cfVals[d.id])}</dd>
          </div>
        ))}
      </dl>
    </div>
  );
}

/* ============================================================================
 * 4E. TaskConfigButton (single button opening Properties + Labels + Deps + CF modal)
 * ============================================================================ */
export function TaskConfigButton({
  work,
  boardId,
  taskId,
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
}) {
  const { t } = useGallery();
  const [open, setOpen] = useState(false);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const { request, guard } = useCloseGuard(() => setOpen(false));
  return (
    <>
      <Button ref={triggerRef} type="button" variant="outline" size="sm" data-open-task-config onClick={() => setOpen(true)}>
        <SlidersHorizontal className="size-3.5" />
        {t("Cấu hình", "Configure")}
      </Button>
      <Dialog open={open} onOpenChange={next => next ? setOpen(true) : request()}>
        <DialogContent
          className="max-h-[90dvh] gap-4 overflow-y-auto p-4 sm:max-w-xl sm:p-6"
          data-task-config-dialog
          onCloseAutoFocus={(event) => {
            event.preventDefault();
            triggerRef.current?.focus({ preventScroll: true });
          }}
        >
          <div className="space-y-1 pr-6">
            <DialogTitle className="text-lg font-semibold">
              {t(`Cấu hình ${taskId}`, `Configure ${taskId}`)}
            </DialogTitle>
            <DialogDescription className="text-xs text-muted-foreground">
              {t("Thuộc tính, nhãn, phụ thuộc và trường tùy chỉnh của công việc.", "Properties, labels, dependencies and custom fields.")}
            </DialogDescription>
          </div>
          {guard(<>
          <TaskPropertiesInspector key={taskId + ":props"} work={work} boardId={boardId} taskId={taskId} />
          <div className="rounded-xl border border-border bg-card p-4 space-y-2">
            <h3 className="text-xs font-semibold uppercase tracking-wide text-muted-foreground">
              {t("Phụ thuộc", "Dependencies")}
            </h3>
            <TaskDependenciesPanel key={taskId + ":deps"} work={work} boardId={boardId} taskId={taskId} />
          </div>
          <TaskCustomFieldsSection key={taskId + ":cf"} work={work} boardId={boardId} taskId={taskId} />
          </>)}
        </DialogContent>
      </Dialog>
    </>
  );
}

/* ============================================================================
 * 5. TaskDiscussionPanel (GAP-034 inside TaskDetail)
 * ============================================================================ */
export function TaskDiscussionPanel({
  work,
  boardId,
  taskId,
  currentUserId = "TL",
  currentUserName = "Tien Lam",
}: {
  work: BoardWork;
  boardId: string;
  taskId: string;
  currentUserId?: string;
  currentUserName?: string;
}) {
  const { t } = useGallery();
  const { role, archived: boardArchived } = RoleOf(work, boardId);
  const [page, setPage] = useState(0);
  const [draft, setDraft] = useState("");
  const [replyTo, setReplyTo] = useState<string | null>(null);
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editBody, setEditBody] = useState("");
  const [editVersion, setEditVersion] = useState(1);
  const [error, setError] = useState("");
  const sendingRef = useRef(false);
  useUnsaved(!!draft.trim() || (!!editingId && editBody !== work.discussion.comments.find(c => c.id === editingId)?.body));

  const size = 5;
  const pageData = listCommentsPage(work.discussion, boardId, taskId, page, size);
  const pageCount = Math.max(1, Math.ceil(pageData.total / size));
  const candidates = mentionCandidates(work.state, boardId);
  const emojis = ["👍", "❤️", "😂", "🎉", "🚀", "👀"] as const;

  function sendComment(e: React.FormEvent) {
    e.preventDefault();
    if (sendingRef.current) return;
    sendingRef.current = true;
    const clientRequestId = `req-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`;
    try {
      const res = addComment(work.state, work.discussion, {
        boardId, taskId, authorId: currentUserId, authorName: currentUserName,
        body: draft, parentId: replyTo, clientRequestId,
      });
      work.setDiscussion(res.disc);
      setDraft("");
      setReplyTo(null);
      setError("");
    } catch (reason) {
      // Preserve draft on error!
      setError((reason as Error).message);
    } finally {
      sendingRef.current = false;
    }
  }

  return (
    <section className="space-y-3" data-task-discussion>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="flex items-center gap-1.5 text-sm font-semibold">
          <MessageSquare className="size-4" />{t(`Thảo luận (${pageData.total})`, `Discussion (${pageData.total})`)}
        </h4>
      </div>

      <ul className="space-y-2.5">
        {pageData.rows.map(c => {
          const isAuthor = c.authorId === currentUserId;
          const canDelete = (isAuthor || role === "ADMIN" || role === "OWNER") && !boardArchived;
          return (
            <li key={c.id} className={"rounded-lg border p-2.5 text-sm " + (c.parentId ? "ml-4 bg-muted/20" : "bg-background")} data-comment-id={c.id}>
              <div className="flex flex-wrap items-center justify-between gap-1 text-xs">
                <span className="font-semibold">{c.authorName} <span className="font-normal text-muted-foreground">· v{c.version}</span></span>
                <div className="flex gap-1">
                  {!boardArchived && (
                    <Button size="sm" variant="ghost" className="h-6 px-1.5 text-[11px]" onClick={() => setReplyTo(c.id)}>
                      {t("Trả lời", "Reply")}
                    </Button>
                  )}
                  {isAuthor && !boardArchived && (
                    <Button size="sm" variant="ghost" className="h-6 px-1.5 text-[11px]"
                      onClick={() => { setEditingId(c.id); setEditBody(c.body); setEditVersion(c.version); setError(""); }}>
                      {t("Sửa", "Edit")}
                    </Button>
                  )}
                  {canDelete && (
                    <Button size="sm" variant="ghost" className="h-6 px-1.5 text-[11px] text-destructive"
                      onClick={() => {
                        try {
                          work.setDiscussion(deleteComment(work.state, work.discussion, { boardId, commentId: c.id, actorId: currentUserId }));
                        } catch (reason) { setError((reason as Error).message); }
                      }}>
                      {t("Xóa", "Delete")}
                    </Button>
                  )}
                </div>
              </div>
              {editingId === c.id ? (
                <div className="mt-2 space-y-1.5">
                  <textarea className={fieldClass} value={editBody} onChange={e => setEditBody(e.target.value)} />
                  <div className="flex gap-1.5">
                    <Button size="sm" onClick={() => {
                      try {
                        work.setDiscussion(editComment(work.state, work.discussion, {
                          boardId, commentId: c.id, actorId: currentUserId, body: editBody, expectedVersion: editVersion,
                        }));
                        setEditingId(null);
                        setError("");
                      } catch (reason) { setError((reason as Error).message); }
                    }}>{t("Lưu sửa", "Save edit")}</Button>
                    <Button size="sm" variant="outline" onClick={() => setEditingId(null)}>{t("Hủy", "Cancel")}</Button>
                  </div>
                </div>
              ) : (
                <p className="mt-1 whitespace-pre-wrap wrap-anywhere text-sm">{c.body}</p>
              )}
              <div className="mt-2 flex flex-wrap gap-1.5">
                {emojis.map(emoji => {
                  const users = c.reactions[emoji] ?? [];
                  const pressed = users.includes(currentUserId);
                  return (
                    <button key={emoji} type="button" disabled={boardArchived} aria-pressed={pressed}
                      onClick={() => {
                        try {
                          work.setDiscussion(toggleCommentReaction(work.state, work.discussion, {
                            boardId, commentId: c.id, userId: currentUserId, emoji,
                          }));
                        } catch (reason) { setError((reason as Error).message); }
                      }}
                      className={"rounded-full border px-2 py-0.5 text-xs tabular-nums " + (pressed ? "border-primary bg-primary/10 font-semibold" : "bg-background")}>
                      {emoji} {users.length}
                    </button>
                  );
                })}
              </div>
            </li>
          );
        })}
        {pageData.rows.length === 0 && <li className="text-xs text-muted-foreground">{t("Chưa có bình luận nào.", "No comments yet.")}</li>}
      </ul>

      {pageCount > 1 && (
        <div className="flex items-center justify-between text-xs">
          <Button size="sm" variant="outline" disabled={page === 0} onClick={() => setPage(p => Math.max(0, p - 1))}>{t("Trước", "Prev")}</Button>
          <span>{page + 1} / {pageCount}</span>
          <Button size="sm" variant="outline" disabled={page + 1 >= pageCount} onClick={() => setPage(p => Math.min(pageCount - 1, p + 1))}>{t("Sau", "Next")}</Button>
        </div>
      )}

      {!boardArchived && (
        <form className="space-y-2" onSubmit={sendComment}>
          {replyTo && (
            <p className="flex items-center gap-2 text-xs text-muted-foreground">
              {t(`Đang trả lời ${replyTo}`, `Replying to ${replyTo}`)}
              <button type="button" className="underline" onClick={() => setReplyTo(null)}>{t("Hủy", "Cancel")}</button>
            </p>
          )}
          <div className="flex flex-wrap gap-1">
            {candidates.map(m => (
              <button key={m.id} type="button"
                onClick={() => setDraft(prev => `${prev}${prev && !prev.endsWith(" ") ? " " : ""}@${m.handle} `)}
                className="rounded border bg-muted/40 px-2 py-0.5 text-[11px] hover:bg-muted">
                @{m.handle}
              </button>
            ))}
          </div>
          <textarea className={fieldClass + " min-h-16 resize-y"} aria-label={t("Nội dung bình luận", "Comment body")}
            placeholder={t("Viết bình luận (tối đa 5.000 ký tự)…", "Write a comment (max 5,000 chars)…")}
            value={draft} onChange={e => setDraft(e.target.value)} />
          <div className="flex items-center justify-between gap-2">
            <span className="text-[11px] text-muted-foreground tabular-nums">{codePointLength(draft)} / {COMMENT_MAX_LENGTH}</span>
            <Button type="submit" size="sm" disabled={!draft.trim()}>{t("Gửi bình luận", "Post comment")}</Button>
          </div>
        </form>
      )}
      {error && <p role="alert" className="text-xs text-destructive"><ErrorText code={error}/></p>}
    </section>
  );
}
