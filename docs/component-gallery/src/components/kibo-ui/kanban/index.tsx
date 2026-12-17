import { useEffect, useLayoutEffect, useId, useRef, useState, type KeyboardEvent } from "react";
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
import { columns, type Column, type Task } from "@/fixtures";
import { useGallery } from "@/gallery";

type Target = { column: Column; index: number };
const members = (tasks: Task[], column: Column) => tasks.filter((task) => task.column === column);

export function moveCard(tasks: Task[], id: string, target: Target) {
  const item = tasks.find((task) => task.id === id);
  if (!item) return tasks;
  const rest = tasks.filter((task) => task.id !== id);
  const before = members(rest, target.column)[target.index];
  rest.splice(before ? rest.indexOf(before) : rest.length, 0, { ...item, column: target.column });
  return rest;
}
function Lane({ column, children, count }: { column: Column; children: React.ReactNode; count: number }) {
  const { status } = useGallery();
  const { setNodeRef, isOver } = useDroppable({ id: "lane:" + column });
  return (
    <section
      data-column={column}
      ref={setNodeRef}
      aria-label={status(column)}
      className={"min-h-44 rounded-xl border bg-muted/60 p-2 " + (isOver ? "ring-2 ring-primary" : "")}
    >
      <h3 className="flex items-center gap-2 px-2 pt-1 pb-3 text-sm font-bold">
        <span
          className="size-2 rounded-full"
          style={{ background: "var(--chart-" + (columns.indexOf(column) + 1) + ")" }}
        />
        {status(column)} <span className="ml-auto text-muted-foreground">{count}</span>
      </h3>
      <div className="relative grid gap-2">{children}</div>
    </section>
  );
}
type Move = (id: string, target: Target, focus?: boolean) => void;
function Ticket({
  task,
  move,
  alternate,
  keyboard,
  sourceTop,
  onKey,
  hint,
}: {
  task: Task;
  move: Move;
  alternate: boolean;
  keyboard: boolean;
  sourceTop?: number;
  onKey: (event: KeyboardEvent, task: Task) => void;
  hint: string;
}) {
  const { title, t, openTask, boardOrigin, comparing, status, tasks, date, product } = useGallery();
  const openButton = useRef<HTMLButtonElement>(null);
  const { setNodeRef: setDrag, listeners, attributes, isDragging } = useDraggable({ id: task.id });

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
        {...attributes}
        {...listeners}
        onClick={event => {
          if (event.detail && !keyboard && !isDragging && !(event.target as Element).closest("svg"))
            openButton.current?.click();
        }}
        onKeyDown={(e) => onKey(e, task)}
        aria-label={t("Kéo thẻ ", "Drag card ") + task.id + (product ? " " + task.tag : "")}
        aria-describedby={hint}
        aria-pressed={keyboard}
        aria-roledescription={t("thẻ có thể di chuyển", "movable card")}
        className="grid min-h-6 touch-none cursor-grab gap-1.5 text-left text-sm active:cursor-grabbing"
      >
        <span className="flex items-center gap-2 text-xs font-bold text-muted-foreground">
          {task.id} <span className="ml-auto rounded bg-muted px-1.5 py-0.5">{task.tag}</span>
          <GripVertical size={16} />
        </span>
        {alternate && <span className="font-semibold">{title(task)}</span>}
      </button>
      {!alternate &&
        (comparing ? (
          <strong className="text-sm">{title(task)}</strong>
        ) : (
          <button ref={openButton} data-open onClick={() => {
            boardOrigin.current = task.id;
            openTask(task.id);
          }} className="min-h-6 justify-self-start cursor-pointer text-left text-sm font-bold">
            {title(task)}
          </button>
        ))}
      <div className="flex items-center gap-1.5 text-xs">
        <span className="grid size-7 shrink-0 place-items-center rounded-full bg-accent font-bold text-accent-foreground">
          {task.owner}
        </span>
        {!alternate && <span className="text-muted-foreground">{date(task.due)}</span>}
        <label
          className={
            "relative ml-auto flex min-h-8 items-center gap-1 rounded-md border px-2 hover:bg-muted focus-within:ring-2 focus-within:ring-primary " +
            (alternate ? "flex-1" : "")
          }
        >
          <ArrowRightLeft size={14} />
          {alternate && status(task.column)}
          <select
            aria-label={t("Chuyển thẻ ", "Move card ") + task.id}
            className="absolute inset-0 size-full cursor-pointer opacity-0"
            value={task.column}
            onChange={(event) => {
              const column = columns.find((c) => c === event.target.value);
              if (column) move(task.id, { column, index: members(tasks, column).length }, true);
            }}
          >
            {columns.map((c) => (
              <option key={c} value={c}>
                {status(c)}
              </option>
            ))}
          </select>
        </label>
      </div>
    </article>
  );
}
export function BoardDemo({ alternate = false, query = "" }: { alternate?: boolean; query?: string }) {
  const { tasks, setTasks, t, title, status, select } = useGallery();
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
  const board = useRef<HTMLDivElement>(null);
  const sensors = useSensors(
    useSensor(MouseSensor, { activationConstraint: { distance: 5 } }),
    useSensor(TouchSensor, { activationConstraint: { delay: 120, tolerance: 6 } }),
  );
  // Animate siblings from their last layout position without moving the drop target.
  const previousTops = useRef(new Map<HTMLElement, number>());
  useLayoutEffect(() => {
    const tops = previousTops.current;
    if (!drag || !board.current || matchMedia("(prefers-reduced-motion: reduce)").matches) {
      tops.clear();
      return;
    }
    for (const card of board.current.querySelectorAll<HTMLElement>("[data-task]")) {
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
      if (!lane || !board.current?.contains(lane)) {
        destination.current = undefined;
        return;
      }
      const column = lane.dataset.column as Column;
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
    id + " · " + status(target.column) + " · " + t("Vị trí ", "Position ") + (target.index + 1);
  const move: Move = (id, target, focus = false) => {
    setTasks((list) => moveCard(list, id, target));
    select(id);
    announce(describe(id, target));
    if (focus)
      requestAnimationFrame(() =>
        board.current?.querySelector<HTMLButtonElement>('[data-task="' + id + '"] button')?.focus(),
      );
  };
  function key(event: KeyboardEvent, task: Task) {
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
    const column = columns[columns.indexOf(lift.column) + dx] ?? lift.column;
    const index = Math.max(
      0,
      Math.min(lift.index + dy, members(tasks, column).length - Number(task.column === column)),
    );
    setLift({ ...lift, column, index });
    announce(describe(task.id, { column, index }));
  }
  return (
    <div
      ref={board}
      className="min-w-0 space-y-3"
      onBlur={(e) => {
        if (e.target !== e.relatedTarget) setLift(undefined);
      }}
    >
      <p id={hint} className="sr-only text-xs text-muted-foreground sm:not-sr-only">
        {t(
          "Kéo thân thẻ hoặc nhấn Space, dùng phím mũi tên rồi Space để thả. Esc để huỷ.",
          "Drag the card body or press Space, use arrow keys and Space to drop. Esc cancels.",
        )}
      </p>
      <p className="text-xs text-muted-foreground sm:hidden">
        {t("Giữ mã để kéo hoặc nhấn ⇄ để chuyển thẻ.", "Hold the ID to drag or tap ⇄ to move.")}
      </p>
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
          const node = board.current?.querySelector<HTMLElement>(`[data-task="${active.id}"]`);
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
          {columns.map((column) => {
            const list = members(tasks, column).filter((task) =>
              [title(task), task.id, task.tag, task.owner]
                .join(" ")
                .toLowerCase()
                .includes(query.trim().toLowerCase()),
            );
            const items = list.map((task) => (
              <Ticket key={task.id} task={task} move={move} alternate={alternate}
                sourceTop={drag?.id === task.id ? drag.sourceTop : undefined}
                keyboard={lift?.id === task.id} onKey={key} hint={hint} />
            ));
            if (drag && slot?.column === column) {
              const before = members(tasks, column).filter(task => task.id !== drag.id)[slot.index];
              const index = list.findIndex(task => task === before);
              items.splice(index < 0 ? items.length : index, 0,
                <div key="gap" data-placeholder aria-hidden className="rounded-lg bg-neutral-500/20 dark:bg-neutral-400/25"
                  style={{ height: drag.height }} />);
            }
            return (
              <Lane column={column} key={column} count={list.length}>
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
