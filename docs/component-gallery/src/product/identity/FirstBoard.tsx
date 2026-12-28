import { useEffect, useRef, useState } from "react";
import { AlertTriangle, ArrowLeft, Columns3, Plus, Sparkles } from "lucide-react";
import { useGallery } from "@/gallery";
import { BoardDemo, type KanbanBoard, type KanbanTask } from "@/components/kibo-ui/kanban";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Dialog, DialogContent, DialogDescription, DialogHeader, DialogTitle, DialogFooter } from "@/components/ui/dialog";
import { WorkspaceAvatar } from "../onboarding/Presentation";
import { useIdentity, type BoardFixture, type BoardTask, type WorkspaceFixture } from "./contract";

const taskId = (task: BoardTask, index: number) => task.id || `T-${index + 1}`;
const dotColors = ["var(--chart-1)", "var(--chart-2)", "var(--chart-3)", "var(--chart-4)"];

export function FirstBoard({ board, workspace }: { board: BoardFixture; workspace: WorkspaceFixture }) {
  const { t } = useGallery();
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus({ preventScroll: true }); }, []);
  const { go, setWorkspaces } = useIdentity();
  const [adding, setAdding] = useState<number | "column" | null>(null);
  const [draft, setDraft] = useState("");
  const [error, setError] = useState("");
  const [detailId, setDetailId] = useState<string>();
  const [detailTitle, setDetailTitle] = useState("");
  const [detailError, setDetailError] = useState("");
  const column = adding === "column";
  const standardColumns = [t("Cần làm", "To do"), t("Đang làm", "In progress"), t("Chờ duyệt", "In review"), t("Hoàn thành", "Done")];
  const tasks: KanbanTask[] = (board.tasks ?? []).map((task, index) => ({
    id: taskId(task, index),
    title: task.title,
    description: task.description,
    column: board.columns[task.column] ?? String(task.column),
  }));
  const detail = tasks.find(task => task.id === detailId);
  const update = (patch: Partial<BoardFixture>) => setWorkspaces(all => all.map(space =>
    space.id !== workspace.id ? space : { ...space, boards: space.boards.map(b => b.id === board.id ? { ...b, ...patch } : b) }));
  function updateTasks(updater: (list: KanbanTask[]) => KanbanTask[]) {
    setWorkspaces(all => all.map(space => space.id !== workspace.id ? space : {
      ...space,
      boards: space.boards.map(item => {
        if (item.id !== board.id) return item;
        const current: KanbanTask[] = (item.tasks ?? []).map((task, index) => ({
          id: taskId(task, index),
          title: task.title,
          description: task.description,
          column: item.columns[task.column] ?? String(task.column),
        }));
        const next = updater(current);
        return {
          ...item,
          tasks: next.map(task => ({
            id: task.id,
            title: task.title,
            description: task.description,
            column: Math.max(0, item.columns.indexOf(task.column)),
          })),
        };
      }),
    }));
  }
  function close() {
    setAdding(null);
    setDraft("");
    setError("");
  }
  function closeDetail() {
    setDetailId(undefined);
    setDetailTitle("");
    setDetailError("");
  }
  function addPresetColumn(name: string) {
    if (board.columns.includes(name)) return;
    update({ columns: [...board.columns, name], warning: undefined });
  }
  const title = column ? t("Thêm cột", "Add column") : t("Tạo công việc", "Create task");
  const model: KanbanBoard = {
    columns: board.columns,
    tasks,
    setTasks: updateTasks,
    status: value => value,
    openTask: id => {
      const task = tasks.find(item => item.id === id);
      if (!task) return;
      setDetailId(id);
      setDetailTitle(task.title);
      setDetailError("");
    },
    custom: true,
    columnFooter: (_, index) => (
      <Button
        data-first-create={index}
        variant="ghost"
        className="mt-2.5 h-10 w-full justify-start rounded-lg border border-dashed border-border/80 bg-card/50 text-muted-foreground transition-colors hover:border-primary/40 hover:bg-card hover:text-foreground"
        onClick={() => setAdding(index)}
      >
        <Plus className="size-4" aria-hidden />{t("Tạo công việc", "Create task")}
      </Button>
    ),
  };

  return (
    <section data-first-board className="space-y-6">
      <div className="space-y-3 rounded-2xl border border-border bg-card p-4 shadow-[0_1px_2px_rgba(35,30,25,0.05)] sm:p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <Button variant="ghost" className="-ml-2.5 h-9 max-w-full gap-2 px-2.5 text-muted-foreground hover:text-foreground" onClick={() => go("boards")}>
            <ArrowLeft className="size-4 shrink-0" aria-hidden />
            <WorkspaceAvatar name={workspace.name} seed={workspace.id} size="sm" />
            <span className="truncate font-medium">{workspace.name}</span>
          </Button>
          <div className="flex items-center gap-2">
            <span className="inline-flex items-center rounded-full border border-border bg-muted/60 px-2.5 py-1 text-xs font-medium tabular-nums text-muted-foreground">
              {t(`${board.columns.length} cột · ${tasks.length} việc`, `${board.columns.length} ${board.columns.length === 1 ? "column" : "columns"} · ${tasks.length} ${tasks.length === 1 ? "task" : "tasks"}`)}
            </span>
            <Button variant="outline" className="h-10 gap-2 font-semibold" onClick={() => setAdding("column")}>
              <Columns3 className="size-4" aria-hidden />{t("Thêm cột", "Add column")}
            </Button>
          </div>
        </div>

        <div className="space-y-1">
          <h1 ref={heading} tabIndex={-1} className="outline-none! min-w-0 text-2xl font-bold tracking-tight wrap-anywhere sm:text-[1.75rem]">
            {board.name}
          </h1>
          {board.description && (
            <p className="max-w-3xl text-sm leading-relaxed text-muted-foreground wrap-anywhere">{board.description}</p>
          )}
        </div>
      </div>

      {board.warning && (
        <div role="status" className="flex items-start gap-2.5 rounded-xl border border-[var(--warning)]/35 bg-[var(--warning)]/10 p-3.5 text-sm text-[var(--warning)]">
          <AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden />
          <p className="min-w-0 leading-relaxed">{board.warning}</p>
        </div>
      )}

      {!board.columns.length && (
        <div className="flex flex-col items-center rounded-2xl border border-dashed border-border bg-card/80 bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:16px_16px] px-6 py-12 text-center sm:px-10 sm:py-16">
          <div aria-hidden="true" className="mb-6 grid w-full max-w-sm grid-cols-3 gap-2 rounded-xl border border-border/70 bg-card/90 p-2.5 shadow-xs">
            {[0, 1, 2].map((col) => (
              <div key={col} className="space-y-1.5 rounded-lg border border-dashed border-border bg-muted/40 p-2">
                <div className="flex items-center gap-1.5">
                  <span className="size-2 rounded-full" style={{ background: dotColors[col] }} />
                  <span className="h-1.5 w-10 rounded-full bg-muted-foreground/25" />
                </div>
                <div className="h-5 rounded bg-card/80" />
                <div className="h-4 w-4/5 rounded bg-card/60" />
              </div>
            ))}
          </div>

          <p className="text-lg font-bold tracking-tight text-foreground">
            {t("Board của bạn đang sẵn sàng", "Your board is ready to set up")}
          </p>
          <p className="mt-1.5 max-w-md text-sm leading-relaxed text-muted-foreground">
            {t("Thêm cột đầu tiên để bắt đầu tạo công việc.", "Add your first column to start creating tasks.")}
          </p>

          <div className="mt-6 flex flex-col gap-2.5 sm:flex-row sm:items-center">
            <Button className="min-h-11 gap-2 px-5 font-semibold" onClick={() => setAdding("column")}>
              <Plus className="size-4" aria-hidden />{t("Tạo cột đầu tiên", "Create first column")}
            </Button>
            <Button
              type="button"
              variant="outline"
              className="min-h-11 gap-2 px-4 font-semibold"
              onClick={() => update({ columns: standardColumns, warning: undefined })}
            >
              <Sparkles className="size-4" aria-hidden />{t("Áp dụng 4 cột Kanban", "Apply 4-column Kanban")}
            </Button>
          </div>

          <div className="mt-6 flex flex-wrap items-center justify-center gap-2">
            <span className="text-xs font-medium text-muted-foreground">{t("Hoặc thêm nhanh một cột:", "Or quick-add a column:")}</span>
            {standardColumns.map((col, idx) => (
              <button
                key={col}
                type="button"
                className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-border bg-card px-2.5 py-1 text-xs font-medium text-foreground transition-colors hover:border-primary/45 hover:bg-accent/40 focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                onClick={() => addPresetColumn(col)}
              >
                <span aria-hidden="true" className="size-1.5 rounded-full" style={{ background: dotColors[idx % dotColors.length] }} />
                <span>+ {col}</span>
              </button>
            ))}
          </div>
        </div>
      )}

      {!!board.columns.length && <BoardDemo board={model} />}

      <Dialog open={adding !== null} onOpenChange={open => { if (!open) close(); }}>
        <DialogContent>
          <DialogHeader><DialogTitle>{title}</DialogTitle><DialogDescription className="wrap-anywhere">{board.name}</DialogDescription></DialogHeader>
          <form className="space-y-4" onSubmit={e => {
            e.preventDefault();
            const text = draft.trim();
            if (!text || Array.from(text).length > (column ? 100 : 255)) return setError(t("Kiểm tra tên và độ dài.", "Check the name and its length."));
            if (column) {
              if (board.columns.includes(text)) return setError(t("Tên cột đã tồn tại.", "Column already exists."));
              update({ columns: [...board.columns, text], warning: undefined });
            } else if (adding !== null) {
              const next = Math.max(0, ...tasks.map(task => Number(task.id.match(/\d+/)?.[0] ?? 0))) + 1;
              updateTasks(list => [...list, { id: `T-${next}`, title: text, column: board.columns[adding] }]);
            }
            close();
          }}>
            <label className="grid gap-2 text-sm font-medium">{column ? t("Tên cột", "Column name") : t("Tiêu đề", "Title")}
              <Input autoFocus className="h-11" value={draft} aria-invalid={!!error} onChange={e => { setError(""); setDraft(e.target.value); }} />
            </label>
            {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" onClick={close}>{t("Hủy", "Cancel")}</Button>
              <Button type="submit">{title}</Button>
            </DialogFooter>
          </form>
        </DialogContent>
      </Dialog>

      <Dialog open={!!detail} onOpenChange={open => { if (!open) closeDetail(); }}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>{t("Chi tiết công việc", "Task details")}</DialogTitle>
            <DialogDescription className="wrap-anywhere">{board.name}</DialogDescription>
          </DialogHeader>
          {detail && <form className="space-y-4" onSubmit={e => {
            e.preventDefault();
            const text = detailTitle.trim();
            if (!text || Array.from(text).length > 255) return setDetailError(t("Kiểm tra tiêu đề và độ dài.", "Check the title and its length."));
            updateTasks(list => list.map(task => task.id === detail.id ? { ...task, title: text } : task));
            closeDetail();
          }}>
            <label className="grid gap-2 text-sm font-medium">{t("Tiêu đề", "Title")}
              <Input autoFocus className="h-11" value={detailTitle} aria-invalid={!!detailError}
                onChange={e => { setDetailError(""); setDetailTitle(e.target.value); }} />
            </label>
            {detail.description && <p className="text-sm text-muted-foreground wrap-anywhere">{detail.description}</p>}
            <p className="text-xs text-muted-foreground">{t("Cột hiện tại", "Current column")}: {model.status(detail.column)}</p>
            {detailError && <p role="alert" className="text-sm text-destructive">{detailError}</p>}
            <DialogFooter>
              <Button type="button" variant="outline" onClick={closeDetail}>{t("Hủy", "Cancel")}</Button>
              <Button type="submit">{t("Lưu thay đổi", "Save changes")}</Button>
            </DialogFooter>
          </form>}
        </DialogContent>
      </Dialog>
    </section>
  );
}
