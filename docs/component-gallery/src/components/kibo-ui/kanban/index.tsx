import { useEffect, useLayoutEffect, useId, useRef, useState, type KeyboardEvent, type ReactNode } from "react";
import { createPortal } from "react-dom";
import {
  DndContext,
  DragOverlay,
  MouseSensor,
  TouchSensor,
  pointerWithin,
  useDraggable,
  useDroppable,
  useSensor,
  useSensors,

} from "@dnd-kit/core";
import { ArrowRightLeft, GripVertical } from "lucide-react";
import { columns as sampleColumns, type Column, type Task } from "@/fixtures";
import { useGallery } from "@/gallery";

export type Target = { column: string; index: number };
export type KanbanTask = {
  id: string;
  title: string;
  en?: string;
  column: string;
  tag?: string;
  owner?: string;
  due?: string | null;
  description?: string;
};
export type KanbanBoard = {
  columns: readonly string[];
  tasks: KanbanTask[];
  setTasks: (updater: (tasks: KanbanTask[]) => KanbanTask[]) => void;
  status: (column: string) => string;
  openTask: (id: string) => void;
  select?: (id: string) => void;
  custom?: boolean;
  readOnly?: boolean;
  columnFooter?: (column: string, index: number) => ReactNode;
};
const members = <T extends { column: string }>(tasks: T[], column: string) =>
  tasks.filter((task) => task.column === column);

export function moveCard<T extends { id: string; column: string }>(tasks: T[], id: string, target: Target) {
  const item = tasks.find((task) => task.id === id);
  if (!item) return tasks;
  const rest = tasks.filter((task) => task.id !== id);
  const before = members(rest, target.column)[target.index];
  rest.splice(before ? rest.indexOf(before) : rest.length, 0, { ...item, column: target.column });
  return rest;
}
function Lane({ column, label, color, custom, children, count, footer }: {
  column: string;
  label: string;
  color: number;
  custom: boolean;
  children: React.ReactNode;
  count: number;
  footer?: ReactNode;
}) {
  const { t } = useGallery();
  const { setNodeRef, isOver } = useDroppable({ id: "lane:" + column });
  const Heading = custom ? "h2" : "h3";
  return (
    <section
      data-column={column}
      ref={setNodeRef}
      aria-label={label}
      className={"flex flex-col rounded-xl border bg-muted/60 p-2.5 " + (custom ? "min-h-64 " : "min-h-44 ") + (isOver ? "ring-2 ring-primary" : "")}
    >
      <Heading className="flex items-center gap-2 px-1.5 pt-0.5 pb-3 text-sm font-bold">
        <span
          className="size-2 rounded-full"
          style={{ background: "var(--chart-" + color + ")" }}
        />
        {label} <span className="ml-auto text-xs font-semibold tabular-nums text-muted-foreground">{count}</span>
      </Heading>
      <div className="relative grid gap-2">{children}</div>
      {custom && count === 0 && (
        <div aria-hidden="true" className="flex flex-1 flex-col items-center justify-center rounded-lg border border-dashed border-border/60 bg-background/40 px-3 py-6 text-center text-xs text-muted-foreground">
          {t("Chưa có công việc", "No tasks yet")}
        </div>
      )}
      {footer}
    </section>
  );
}
type Move = (id: string, target: Target, focus?: boolean) => void;
function Ticket({
  task,
  label,
  move,
  alternate,
  keyboard,
  sourceTop,
  onKey,
  hint,
  columns,
  statusOf,
  custom,
  open,
  dateText,
  destinationIndex,
  readOnly,
}: {
  task: KanbanTask;
  label: string;
  move: Move;
  alternate: boolean;
  keyboard: boolean;
  sourceTop?: number;
  onKey: (event: KeyboardEvent, task: KanbanTask) => void;
  hint: string;
  columns: readonly string[];
  statusOf: (column: string) => string;
  custom: boolean;
  open: () => void;
  dateText?: string;
  destinationIndex: (column: string) => number;
  readOnly?: boolean;
}) {
  const { t, product, comparing } = useGallery();
  const openButton = useRef<HTMLButtonElement>(null);
  const { setNodeRef: setDrag, listeners, attributes, isDragging } = useDraggable({ id: task.id, disabled: readOnly });

  return (
    <article
      data-task={task.id}
      ref={setDrag}
      onClick={(event) => {
        if (event.defaultPrevented || isDragging || keyboard) return;
        const target = event.target as Element;
        if (target.closest("button, input, select, label, a, textarea, [role=checkbox], [role=button]")) return;
        openButton.current?.click();
      }}
      onMouseDown={(event) => {
        if (!(event.target as Element).closest("button, input, select, label, a, textarea, [role=checkbox]"))
          listeners?.onMouseDown(event);
      }}
      // DragOverlay measures this node after lift. Keep its original position
      // relative to the lane while the placeholder takes over its grid space.
      style={sourceTop === undefined ? undefined : {
        position: "absolute", insetInline: 0, top: sourceTop, visibility: "hidden", pointerEvents: "none",
      }}
      className={
        "grid min-w-0 select-none cursor-grab gap-2 rounded-lg border bg-card p-3 shadow-xs wrap-anywhere " +
        (keyboard ? "ring-2 ring-primary" : "")
      }
    >
      <button
        disabled={readOnly}
        {...attributes}
        {...listeners}
        onClick={event => {
          if (event.detail && !keyboard && !isDragging && !(event.target as Element).closest("svg"))
            openButton.current?.click();
        }}
        onKeyDown={(e) => onKey(e, task)}
        aria-label={t("Kéo thẻ ", "Drag card ") + task.id + (custom ? " · " + label : product && task.tag ? " " + task.tag : "")}
        aria-describedby={hint}
        aria-pressed={keyboard}
        aria-roledescription={t("thẻ có thể di chuyển", "movable card")}
        className="grid min-h-6 touch-none cursor-grab gap-1.5 text-left text-sm active:cursor-grabbing"
      >
        {!custom && (
          <span className="flex items-center gap-2 text-xs font-bold text-muted-foreground">
            {task.id} <span className="ml-auto rounded bg-muted px-1.5 py-0.5">{task.tag}</span>
            <GripVertical size={16} />
          </span>
        )}
        {custom && <span className="flex justify-end text-muted-foreground"><GripVertical size={16} /></span>}
        {alternate && <span className="font-semibold">{label}</span>}
      </button>
      {!alternate &&
        (comparing && !custom ? (
          <strong className="text-sm">{label}</strong>
        ) : custom ? (
          <h3 className="min-w-0 text-left text-sm font-bold">
            <button ref={openButton} data-open onClick={open} className="min-h-6 cursor-pointer text-left wrap-anywhere">
              {label}
            </button>
          </h3>
        ) : (
          <button ref={openButton} data-open onClick={open} className="min-h-6 justify-self-start cursor-pointer text-left text-sm font-bold">
            {label}
          </button>
        ))}
      <div className="flex items-center gap-1.5 text-xs">
        {!custom && <span className="grid size-7 shrink-0 place-items-center rounded-full bg-accent font-bold text-accent-foreground">
          {task.owner}
        </span>}
        {!custom && !alternate && <span className="text-muted-foreground">{dateText}</span>}
        <label
          className={
            "relative ml-auto flex min-h-8 items-center gap-1 rounded-md border px-2 hover:bg-muted focus-within:ring-2 focus-within:ring-primary " +
            (alternate ? "flex-1" : "")
          }
        >
          <ArrowRightLeft size={14} />
          {alternate && statusOf(task.column)}
          <select
            disabled={readOnly}
            aria-label={t("Chuyển thẻ ", "Move card ") + task.id + (custom ? " · " + label : "")}
            className="absolute inset-0 size-full cursor-pointer opacity-0"
            value={custom ? String(columns.indexOf(task.column)) : task.column}
            onChange={(event) => {
              const column = custom ? columns[Number(event.target.value)] : columns.find((c) => c === event.target.value);
              if (column) move(task.id, { column, index: destinationIndex(column) }, true);
            }}
          >
            {columns.map((c) => (
              <option key={c} value={custom ? String(columns.indexOf(c)) : c}>
                {statusOf(c)}
              </option>
            ))}
          </select>
        </label>
      </div>
    </article>
  );
}
export function BoardDemo({ alternate = false, query = "", board }: {
  alternate?: boolean;
  query?: string;
  board?: KanbanBoard;
}) {
  const gallery = useGallery();
  const { tasks: sampleTasks, setTasks: setSampleTasks, t, title, status, select, openTask, boardOrigin } = gallery;
  const model: KanbanBoard = board ?? {
    columns: sampleColumns,
    tasks: sampleTasks,
    setTasks: (updater) => setSampleTasks((list) => updater(list) as Task[]),
    status: (column) => status(column as Column),
    openTask,
    select,
  };
  const custom = !!model.custom;
  const tasks = model.tasks;
  const labelOf = (task: KanbanTask) => custom ? task.title : title(task as Task);
  const dateText = (task: KanbanTask) => custom ? undefined : gallery.date(task.due ?? null);
  const [drag, setDrag] = useState<{
    id: string;
    sourceTop: number;
    height: number;
    offset: number;
    origin: string;
    ghost: HTMLElement;
  }>();
  const [slot, setSlot] = useState<Target>();
  const destination = useRef<Target | undefined>(undefined);
  const [lift, setLift] = useState<Target & { id: string }>();
  const [announcement, announce] = useState("");
  const hint = useId();
  const boardRef = useRef<HTMLDivElement>(null);
  const sensors = useSensors(
    useSensor(MouseSensor, { activationConstraint: { distance: 5 } }),
    useSensor(TouchSensor, { activationConstraint: { delay: 120, tolerance: 6 } }),
  );
  // Animate siblings from their last layout position without moving the drop target.
  const previousTops = useRef(new Map<HTMLElement, number>());
  useLayoutEffect(() => {
    const tops = previousTops.current;
    if (!drag || !boardRef.current || matchMedia("(prefers-reduced-motion: reduce)").matches) {
      tops.clear();
      return;
    }
    for (const card of boardRef.current.querySelectorAll<HTMLElement>("[data-task]")) {
      if (card.dataset.task === drag.id) continue;
      const top = card.offsetTop;
      const delta = (tops.get(card) ?? top) - top;
      tops.set(card, top);
      if (delta) card.animate([{ transform: `translateY(${delta}px)` }, { transform: "none" }],
        { duration: 150, easing: "ease-out" });
    }
  }, [drag, slot]);
  // Keep the source mounted for touch events. Only the gap moves until drop.
  useEffect(() => {
    if (!drag) return;
    const offset = drag.offset;
    function point(x: number, y: number) {
      const lane = document.elementFromPoint(x, y)?.closest<HTMLElement>("[data-column]");
      if (!lane || !boardRef.current?.contains(lane)) {
        destination.current = undefined;
        return;
      }
      const column = lane.dataset.column as string;
      const cards = members(tasks, column).filter(task => task.id !== drag?.id);
      const before = Array.from(lane.querySelectorAll<HTMLElement>("[data-task]")).find(node => {
        if (node.dataset.task === drag?.id) return false;
        const parent = node.offsetParent as HTMLElement;
        return y + offset < parent.getBoundingClientRect().top + node.offsetTop + node.offsetHeight / 2;
      });
      const index = before ? cards.findIndex(task => task.id === before.dataset.task) : cards.length;
      const next = { column, index };
      destination.current = next;
      setSlot(prev => prev?.column === column && prev.index === index ? prev : next);
    }
    const mouse = (e: MouseEvent) => point(e.clientX, e.clientY);
    const touch = (e: TouchEvent) => point(e.touches[0].clientX, e.touches[0].clientY);
    window.addEventListener("mousemove", mouse, true);
    window.addEventListener("touchmove", touch, true);
    return () => {
      window.removeEventListener("mousemove", mouse, true);
      window.removeEventListener("touchmove", touch, true);
    };
  }, [drag, tasks]);
  const describe = (id: string, target: Target) =>
    id + " · " + model.status(target.column) + " · " + t("Vị trí ", "Position ") + (target.index + 1);
  const move: Move = (id, target, focus = false) => {
    model.setTasks((list) => moveCard(list, id, target));
    model.select?.(id);
    announce(describe(id, target));
    if (focus) {
      requestAnimationFrame(() => {
        const card = boardRef.current?.querySelector<HTMLElement>('[data-task="' + id + '"]');
        card?.querySelector("button")?.focus();
        // Focusing a partly visible grip can leave most of the destination card off screen.
        if (custom) card?.scrollIntoView({ block: "nearest", inline: "nearest" });
      });
    }
  };
  function key(event: KeyboardEvent, task: KanbanTask) {
    if (event.key === " " || event.key === "Enter") {
      event.preventDefault();
      if (lift) {
        move(task.id, lift, true);
        setLift(undefined);
      } else {
        const start = { id: task.id, column: task.column, index: members(tasks, task.column).indexOf(task) };
        setLift(start);
        announce(describe(task.id, start));
      }
      return;
    }
    if (!lift) return;
    if (["Escape", "Tab"].includes(event.key)) {
      setLift(undefined);
      announce(t("Đã huỷ", "Cancelled"));
      return;
    }
    if (!event.key.startsWith("Arrow")) return;
    event.preventDefault();
    const dx = Number(event.key === "ArrowRight") - Number(event.key === "ArrowLeft");
    const dy = Number(event.key === "ArrowDown") - Number(event.key === "ArrowUp");
    const column = model.columns[model.columns.indexOf(lift.column) + dx] ?? lift.column;
    const index = Math.max(
      0,
      Math.min(lift.index + dy, members(tasks, column).length - Number(task.column === column)),
    );
    setLift({ ...lift, column, index });
    announce(describe(task.id, { column, index }));
  }
  return (
    <div
      ref={boardRef}
      className="min-w-0 space-y-3"
      onBlur={(e) => {
        if (e.target !== e.relatedTarget) setLift(undefined);
      }}
    >
      {tasks.length > 0 && <>
        <p id={hint} className="sr-only text-xs text-muted-foreground sm:not-sr-only">
          {custom ? t(
            "Kéo tay nắm hoặc nhấn Space, dùng phím mũi tên rồi Space để thả. Esc để huỷ.",
            "Drag the grip or press Space, use arrow keys and Space to drop. Esc cancels.",
          ) : t(
            "Kéo thân thẻ hoặc nhấn Space, dùng phím mũi tên rồi Space để thả. Esc để huỷ.",
            "Drag the card body or press Space, use arrow keys and Space to drop. Esc cancels.",
          )}
        </p>
        <p className="text-xs text-muted-foreground sm:hidden">
          {custom ? t("Giữ tay nắm để kéo hoặc nhấn ⇄ để chuyển thẻ.", "Hold the grip to drag or tap ⇄ to move.")
            : t("Giữ mã để kéo hoặc nhấn ⇄ để chuyển thẻ.", "Hold the ID to drag or tap ⇄ to move.")}
        </p>
      </>}
      <div role="status" className={lift ? "text-sm font-bold" : "sr-only"}>
        {announcement}
      </div>
      <DndContext
        sensors={sensors}
        collisionDetection={pointerWithin}
        accessibility={{
          announcements: {
            onDragStart: () => "",
            onDragOver: () => "",
            onDragEnd: () => "",
            onDragCancel: () => "",
          },
        }}
        onDragStart={({ active, activatorEvent }) => {
          setLift(undefined);
          const task = tasks.find(item => item.id === active.id);
          const node = boardRef.current?.querySelector<HTMLElement>(`[data-task="${active.id}"]`);
          if (!task || !node) return;
          const ghost = node.cloneNode(true) as HTMLElement;
          ghost.removeAttribute("data-task");
          ghost.inert = true;
          const start = { column: task.column, index: members(tasks, task.column).indexOf(task) };
          destination.current = start;
          setSlot(start);
          const rect = node.getBoundingClientRect();
          const point = activatorEvent instanceof MouseEvent
            ? activatorEvent
            : (activatorEvent as TouchEvent).touches[0];
          const x = point ? point.clientX - rect.left : rect.width / 2;
          const y = point ? point.clientY - rect.top : rect.height / 2;
          setDrag({
            id: task.id, sourceTop: node.offsetTop, height: rect.height,
            offset: rect.height / 2 - y, origin: `${x}px ${y}px`, ghost,
          });
        }}
        onDragCancel={() => setDrag(undefined)}
        onDragEnd={({ active, over }) => {
          setDrag(undefined);
          if (over && destination.current) move(String(active.id), destination.current);
        }}
      >
        <div
          role="region"
          tabIndex={0}
          aria-label={t("Bảng công việc", "Task board")}
          className="devflow-scroll grid auto-cols-[minmax(min(264px,95%),1fr)] grid-flow-col gap-3 overflow-x-auto p-1 pb-4"
        >
          {model.columns.map((column, columnIndex) => {
            const list = members(tasks, column).filter((task) =>
              [labelOf(task), task.id, task.tag ?? "", task.owner ?? ""]
                .join(" ")
                .toLowerCase()
                .includes(query.trim().toLowerCase()),
            );
            const items = list.map((task) => (
              <Ticket key={task.id} task={task} label={labelOf(task)} move={move} alternate={alternate}
                sourceTop={drag?.id === task.id ? drag.sourceTop : undefined}
                keyboard={lift?.id === task.id} onKey={key} hint={hint}
                columns={model.columns} statusOf={model.status} custom={custom} readOnly={model.readOnly}
                dateText={dateText(task)}
                destinationIndex={(column) => members(tasks, column).length}
                open={() => {
                  if (!custom) boardOrigin.current = task.id;
                  model.openTask(task.id);
                }} />
            ));
            if (drag && slot?.column === column) {
              const before = members(tasks, column).filter(task => task.id !== drag.id)[slot.index];
              const index = list.findIndex(task => task === before);
              items.splice(index < 0 ? items.length : index, 0,
                <div key="gap" data-placeholder aria-hidden className="rounded-lg bg-neutral-500/20 dark:bg-neutral-400/25"
                  style={{ height: drag.height }} />);
            }
            return (
              <Lane column={column} key={column} color={(columnIndex % 4) + 1} custom={custom}
                label={model.status(column)} count={list.length}
                footer={model.columnFooter?.(column, columnIndex)}>
                {items}
              </Lane>
            );
          })}
        </div>
        {createPortal(
          <DragOverlay style={{ pointerEvents: "none" }} dropAnimation={null}>
            {drag && (
              <div aria-hidden className="pointer-events-none rotate-3 rounded-lg shadow-xl"
                style={{ transformOrigin: drag.origin }}
                ref={node => { if (node) node.replaceChildren(drag.ghost); }} />
            )}
          </DragOverlay>,
          document.body,
        )}
      </DndContext>
    </div>
  );
}
