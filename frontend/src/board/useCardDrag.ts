import type { DragDropManager } from '@dnd-kit/dom';
import { useCallback, useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import type { BoardColumn } from '../types/board';
import { columnAt, isOverBoard } from './dropPoint';
import { locateTask } from './mutations';

/** Where a card lands: before another card, or at the end of the column. */
export interface CardSlot { columnId: string; beforeTaskId?: string }

interface CardDrag {
  taskId: string;
  height: number;
  byKeyboard: boolean;
  /** Null means the place that the card came from. */
  slot: CardSlot | null;
}

const SLIDE_MS = 150;

const cardId = (element: Element) => element.id.slice('task-drop-'.length);

function cardsIn(root: Element, draggedId: string): HTMLElement[] {
  return Array.from(root.querySelectorAll<HTMLElement>('article[id^="task-drop-"]')).filter((card) => cardId(card) !== draggedId);
}

/** The top of a card in its layout, so a card that is still sliding counts where it is going to be. */
function layoutTop(card: HTMLElement): number {
  const parent = card.offsetParent;
  return (parent ? parent.getBoundingClientRect().top + parent.clientTop : 0) + card.offsetTop;
}

export function ownSlot(columns: BoardColumn[], taskId: string): CardSlot | null {
  const place = locateTask(columns, taskId);
  if (!place) return null;
  return { columnId: place.columnId, beforeTaskId: columns.find((column) => column.id === place.columnId)?.tasks[place.index + 1]?.id };
}

/** The place in words that a person can hear: the column, and the position among its cards once the card is there. */
export function spokenPlace(columns: BoardColumn[], taskId: string, slot: CardSlot): { name: string; position: number; total: number } | null {
  const column = columns.find((item) => item.id === slot.columnId);
  if (!column) return null;
  const others = column.tasks.filter((task) => task.id !== taskId);
  const before = others.findIndex((task) => task.id === slot.beforeTaskId);
  return { name: column.name, position: (before < 0 ? others.length : before) + 1, total: others.length + 1 };
}

/** The place one step away with the arrow keys; columns that are not fully loaded are skipped. */
function stepSlot(columns: BoardColumn[], taskId: string, from: CardSlot, key: string): CardSlot {
  const others = (column: BoardColumn) => column.tasks.filter((task) => task.id !== taskId);
  const position = columns.findIndex((column) => column.id === from.columnId);
  if (position < 0) return from;
  const cards = others(columns[position]);
  const before = cards.findIndex((task) => task.id === from.beforeTaskId);
  const index = before < 0 ? cards.length : before;
  if (key === 'ArrowUp' || key === 'ArrowDown') {
    const next = Math.min(cards.length, Math.max(0, index + (key === 'ArrowUp' ? -1 : 1)));
    return { columnId: from.columnId, beforeTaskId: cards[next]?.id };
  }
  const beside = key === 'ArrowLeft' ? columns.slice(0, position).reverse() : columns.slice(position + 1);
  const target = beside.find((column) => column.complete);
  return target ? { columnId: target.id, beforeTaskId: others(target)[index]?.id } : from;
}

/**
 * Follows a lifted card and names the place where it lands. The card itself stays where React put it until the drop;
 * only the block that marks the place moves, and the other cards slide out of its way.
 */
export function useCardDrag(
  boardRef: RefObject<HTMLElement | null>,
  columns: BoardColumn[],
  canLand: () => boolean,
  /** After every arrow key, also when the card is at the edge and stays. */
  onStep?: (taskId: string, slot: CardSlot) => void,
) {
  const [drag, setDrag] = useState<CardDrag | null>(null);
  const dragRef = useRef<CardDrag | null>(null);
  const latest = useRef({ columns, canLand, onStep });
  latest.current = { columns, canLand, onStep };
  const managerRef = useRef<DragDropManager | null>(null);
  const watchRef = useRef<AbortController | null>(null);
  useEffect(() => () => watchRef.current?.abort(), []);

  const update = useCallback((next: CardDrag | null) => {
    dragRef.current = next;
    setDrag(next);
  }, []);

  const place = useCallback((slot: CardSlot | null) => {
    const current = dragRef.current;
    if (!current) return;
    if (current.slot?.columnId === slot?.columnId && current.slot?.beforeTaskId === slot?.beforeTaskId) return;
    update({ ...current, slot });
  }, [update]);

  const start = useCallback((taskId: string, manager: DragDropManager, activator: Event | null | undefined) => {
    watchRef.current?.abort();
    const watch = new AbortController();
    watchRef.current = watch;
    managerRef.current = manager;
    const byKeyboard = activator instanceof KeyboardEvent;
    const rect = document.getElementById(`task-drop-${taskId}`)?.getBoundingClientRect();
    const height = rect?.height ?? 0;
    update({ taskId, height, byKeyboard, slot: null });

    if (byKeyboard) {
      // Runs before the sensor of the library, which would move the card by a few pixels instead.
      window.addEventListener('keydown', (event) => {
        if (!['ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(event.key)) return;
        event.preventDefault();
        event.stopPropagation();
        const current = dragRef.current;
        const from = current && (current.slot ?? ownSlot(latest.current.columns, taskId));
        if (!from) return;
        const next = latest.current.canLand() ? stepSlot(latest.current.columns, taskId, from, event.key) : from;
        place(next);
        latest.current.onStep?.(taskId, next);
      }, { capture: true, signal: watch.signal });
      return;
    }

    // From the pointer to the middle of the card: the middle decides, wherever the card was picked up.
    const toMiddle = rect && activator instanceof MouseEvent ? rect.top + height / 2 - activator.clientY : 0;
    let pointer: { x: number; y: number } | null = null;
    const follow = () => {
      const board = boardRef.current;
      if (!board || !pointer) return;
      if (!latest.current.canLand() || !isOverBoard(board, pointer.x, pointer.y)) return place(null);
      const lane = columnAt(board, pointer.x, pointer.y);
      if (!lane) return;
      const column = latest.current.columns.find((item) => item.id === lane.dataset.columnId);
      const source = locateTask(latest.current.columns, taskId);
      const sourceComplete = latest.current.columns.find((item) => item.id === source?.columnId)?.complete;
      if (!column?.complete || !sourceComplete) return place(null);
      const middle = pointer.y + toMiddle;
      const before = cardsIn(lane, taskId).find((card) => middle < layoutTop(card) + card.offsetHeight / 2);
      place({ columnId: column.id, beforeTaskId: before && cardId(before) });
    };
    const track = (event: PointerEvent) => {
      pointer = { x: event.clientX, y: event.clientY };
      follow();
    };
    const listen = { capture: true, signal: watch.signal };
    window.addEventListener('pointermove', track, listen);
    window.addEventListener('pointerup', track, listen);
    // The board also moves under a pointer that rests at its edge.
    window.addEventListener('scroll', follow, listen);
  }, [boardRef, place, update]);

  // The grip that held the focus is gone or locked right after a keyboard drop; it gets the focus back once it works again.
  const refocusRef = useRef<string | null>(null);
  useEffect(() => {
    if (!refocusRef.current || dragRef.current) return;
    const grip = document.querySelector<HTMLButtonElement>(`#task-drop-${refocusRef.current} .df-grip`);
    if (grip?.disabled) return;
    refocusRef.current = null;
    if (document.activeElement === null || document.activeElement === document.body) grip?.focus();
  });

  /** Ends the drag and returns where the card lands, or null for its old place. */
  const finish = useCallback((): CardSlot | null => {
    watchRef.current?.abort();
    const slot = dragRef.current?.slot ?? null;
    if (dragRef.current?.byKeyboard) refocusRef.current = dragRef.current.taskId;
    update(null);
    return slot;
  }, [update]);

  const release = useCallback(() => place(null), [place]);

  const tops = useRef(new Map<HTMLElement, { top: number; slide?: Animation }>());
  useLayoutEffect(() => {
    const known = tops.current;
    const board = boardRef.current;
    if (!drag || !board) {
      known.forEach(({ slide }) => slide?.cancel());
      known.clear();
      return;
    }
    const still = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    // Read everything first, so that the browser lays the board out only once.
    const moves = cardsIn(board, drag.taskId).map((card) => {
      const old = known.get(card);
      const top = card.offsetTop;
      const underWay = old && old.top !== top && old.slide?.playState === 'running'
        ? Number.parseFloat(getComputedStyle(card).translate.split(' ')[1] ?? '') || 0
        : 0;
      return { card, old, top, distance: old && old.top !== top ? old.top - top + underWay : 0 };
    });
    for (const { card, old, top, distance } of moves) {
      if (old?.top === top) continue;
      old?.slide?.cancel();
      const slide = distance && !still && typeof card.animate === 'function'
        ? card.animate([{ translate: `0 ${distance}px` }, { translate: '0 0' }], { duration: SLIDE_MS, easing: 'ease-out' })
        : undefined;
      known.set(card, { top, slide });
    }
  }, [boardRef, drag, columns]);

  // With the keyboard nothing carries the card, so it follows the block.
  useLayoutEffect(() => {
    const manager = managerRef.current;
    if (!drag?.byKeyboard || !manager) return;
    const block = boardRef.current?.querySelector('[data-drop-slot]');
    const shape = manager.dragOperation.shape?.current;
    if (!block || !shape) return;
    block.scrollIntoView({ block: 'nearest', inline: 'nearest' });
    const target = block.getBoundingClientRect();
    const by = { x: target.left + target.width / 2 - shape.center.x, y: target.top + target.height / 2 - shape.center.y };
    if (by.x || by.y) manager.actions.move({ by });
  }, [boardRef, drag]);

  const slot = drag ? drag.slot ?? ownSlot(columns, drag.taskId) : null;
  return { drag, slot, start, finish, release };
}
