import { useEffect, useRef, useState } from "react";
import { CalendarDays, ChartGantt, Columns3, Keyboard, List, Plus, Search } from "lucide-react";
import { BoardDemo, type KanbanBoard } from "@/components/kibo-ui/kanban";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { today } from "@/fixtures";
import { useGallery } from "@/gallery";
import { BoardPresenceStrip } from "@/product/task-collaboration/BoardPresenceStrip";

export function Board({
  list,
  calendar,
  roadmap,
  onView,
  model, controls, readOnly = false, boardId, boardName, createTask,
}: {
  list: React.ReactNode;
  calendar: React.ReactNode;
  roadmap: React.ReactNode;
  onView?: (index: number) => void;
  model?: KanbanBoard;
  controls?: React.ReactNode;
  readOnly?: boolean;
  boardId?: string;
  boardName?: string;
  createTask?: (title: string) => string;
}) {
  const { t, tasks, setTasks, notify, select } = useGallery();
  const [view, setView] = useState(0);
  const { boardQuery: query, setBoardQuery: setQuery, boardOrigin } = useGallery();
  const container = useRef<HTMLElement>(null);
  useEffect(() => {
    const origin = boardOrigin.current;
    if (!origin) return;
    boardOrigin.current = null;
    const card = container.current?.querySelector<HTMLButtonElement>(`[data-task="${origin}"] [data-open]`);
    (card ?? search.current)?.focus();
  }, [boardOrigin]);
  const search = useRef<HTMLInputElement>(null);
  const create = useRef<HTMLDialogElement>(null);
  const help = useRef<HTMLDialogElement>(null);
  const labels = ["Kanban", t("Danh sách", "List"), t("Tiến độ", "Timeline"), t("Lịch", "Calendar")];
  const icons = [Columns3, List, ChartGantt, CalendarDays];
  const shortcuts = [
    ["N", t("Tạo công việc", "New task")],
    ["/", t("Tìm trên bảng", "Search board")],
    ["1–4", labels.join(" · ")],
    ["? ", t("Trợ giúp", "Help")],
    ["Ctrl / ⌘ K", t("Lệnh nhanh", "Commands")],
    ["Esc", t("Đóng hoặc huỷ", "Close or cancel")],
  ];
  function openForm() {
    if (readOnly) return;
    create.current?.querySelector("form")?.reset();
    create.current?.querySelector("input")?.setCustomValidity("");
    create.current?.showModal();
    create.current?.querySelector("input")?.focus();
  }
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (
        e.defaultPrevented ||
        e.repeat ||
        e.isComposing ||
        e.keyCode === 229 ||
        e.altKey ||
        e.metaKey ||
        e.ctrlKey ||
        document.querySelector(
          "dialog[open],[role=dialog],[role=menu],[role=listbox],[data-task] [aria-pressed=true]",
        ) ||
        (e.target instanceof Element &&
          e.target.closest("input,textarea,select,[contenteditable],[role=textbox]"))
      )
        return;
      if (e.key.toLowerCase() === "n") openForm();
      else if (e.key === "/") {
        setView(0);
        requestAnimationFrame(() => search.current?.focus());
      } else if (e.key === "?") help.current?.showModal();
      else if (/^[1-4]$/.test(e.key)) (onView ?? setView)(Number(e.key) - 1);
      else return;
      e.preventDefault();
    };
    window.addEventListener("keydown", key);
    return () => window.removeEventListener("keydown", key);
  }, [onView, readOnly]);
  return (
    <section ref={container} className="board-screen min-w-0 space-y-3 sm:space-y-4">
      <BoardPresenceStrip key={boardId ?? "platform"} boardId={boardId ?? "platform"} />
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-2xl font-bold">{boardName ?? "Sprint 14"}</h2>
          <p className="text-sm text-muted-foreground">
            16–30/12/2026 · {tasks.length} {t("công việc", "tasks")}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {["TL", "XL", "AL"].map((name, i) => (
            <button
              key={name}
              className="relative grid aria-pressed:ring-2 aria-pressed:ring-primary size-9 place-items-center rounded-full bg-accent text-xs font-bold text-accent-foreground"
              title={name + " · " + (i === 2 ? t("Rời bàn", "Away") : t("Trực tuyến", "Online"))}
              onClick={() => setQuery(query === name ? "" : name)}
              aria-pressed={query === name}
              disabled={view !== 0}
            >
              {name}
              <span
                aria-hidden
                className={
                  "absolute right-0 bottom-0 size-3 rounded-full border-2 border-background " +
                  (i === 2 ? "bg-amber-500" : "bg-emerald-600")
                }
              />
              <span className="sr-only">{i === 2 ? t("Rời bàn", "Away") : t("Trực tuyến", "Online")}</span>
            </button>
          ))}
          <span className="mr-1 hidden sm:block text-xs text-muted-foreground">
            {t("AL rời bàn", "AL away")}
          </span>
          <Button
            variant="outline"
            size="icon"
            aria-label={t("Phím tắt", "Shortcuts")}
            onClick={() => help.current?.showModal()}
          >
            <Keyboard />
          </Button>
          <Button onClick={openForm} disabled={readOnly}>
            <Plus />
            {shortcuts[0][1]}
          </Button>
        </div>
      </div>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap gap-1">
          {icons.map((Icon, i) => (
            <Button
              key={i}
              size="sm"
              variant={i === view ? "secondary" : "ghost"}
              aria-pressed={view === i}
              onClick={() => (onView ?? setView)(i)}
            >
              <Icon />
              {labels[i]}
            </Button>
          ))}
        </div>
        {view === 0 && (
          <label className="flex w-full items-center gap-2 sm:w-auto">
            <Search size={16} />
            <Input
              type="search"
              ref={search}
              placeholder={shortcuts[1][1] + "  /"}
              aria-label={shortcuts[1][1]}
              value={query}
              onChange={(e) => setQuery(e.target.value)}
            />
          </label>
        )}
      </div>
      {controls}
      {[<BoardDemo query={model ? "" : query} board={model} />, list, roadmap, calendar][view]}
      <dialog ref={create} aria-labelledby="create-title" className="gallery-dialog">
        <form
          className="grid gap-4"
          onSubmit={(e) => {
            e.preventDefault();
            const title = String(new FormData(e.currentTarget).get("title")).trim();
            const input = e.currentTarget.elements.namedItem("title") as HTMLInputElement;
            if (!title || Array.from(title).length > 255) {
              input.setCustomValidity(t("Nhập tiêu đề từ 1 đến 255 ký tự.", "Enter a title of 1 to 255 characters."));
              input.reportValidity();
              return;
            }
            if (readOnly) return;
            const id = createTask ? createTask(title) : "T-" + (1 + Math.max(200, ...tasks.map((task) => Number(task.id.slice(2)))));
            if (!createTask) setTasks([
              {
                id,
                title,
                en: title,
                column: "backlog",
                owner: "TL",
                tag: "board",
                start: today,
                due: null,
                priority: "medium",
              },
              ...tasks,
            ]);
            select(id);
            setQuery("");
            setView(0);
            notify(id + " đã tạo", id + " created");
            create.current?.close();
          }}
        >
          <h2 className="text-xl font-bold" id="create-title">
            {shortcuts[0][1]}
          </h2>
          <label>
            {t("Tiêu đề", "Title")}
            <Input autoFocus name="title" required pattern={".*\\S.*"} onInput={e => e.currentTarget.setCustomValidity("")} />
          </label>
          <div className="flex justify-end gap-2">
            <Button type="button" variant="outline" onClick={() => create.current?.close()}>
              {t("Huỷ", "Cancel")}
            </Button>
            <Button type="submit">{t("Tạo", "Create")}</Button>
          </div>
        </form>
      </dialog>
      <dialog ref={help} aria-labelledby="help-title" className="gallery-dialog">
        <h2 className="text-xl font-bold" id="help-title">
          {t("Phím tắt", "Shortcuts")}
        </h2>
        <dl className="my-4 grid grid-cols-[auto_1fr] gap-3 text-sm">
          {shortcuts.map(([key, label]) => (
            <div key={key} className="contents">
              <dt className="font-mono">{key}</dt>
              <dd>{label}</dd>
            </div>
          ))}
        </dl>
        <Button onClick={() => help.current?.close()}>{t("Đóng", "Close")}</Button>
      </dialog>
    </section>
  );
}
