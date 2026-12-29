// @vitest-environment jsdom
import type { DragDropManager } from '@dnd-kit/dom';
import { act, useRef, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { BoardColumnView } from '../components/board/BoardColumnView';
import type { BoardColumn, TaskListItem } from '../types/board';
import { locateTask, moveTaskBefore } from './mutations';
import { useCardDrag } from './useCardDrag';

vi.mock('@dnd-kit/react', () => ({
  useDraggable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false }),
}));
vi.mock('@dnd-kit/react/sortable', () => ({
  useSortable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false, isDropTarget: false }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const LANE_TOP = 100;
const LANE_WIDTH = 300;
const GAP = 8;
/** Cards of different height, so that the middle and the edge of a card are not mixed up. */
const HEIGHT: Record<string, number> = { a: 60, b: 120, c: 90, d: 60, x: 80, y: 140 };

const task = (id: string, columnId: string, position: number): TaskListItem => ({
  id, taskKey: id.toUpperCase(), columnId, title: `Task ${id}`, priority: 'LOW', assigneeId: null, dueDate: null, position,
  statusCategory: 'TODO', labels: [], updatedAt: '2026-12-01T08:00:00Z',
});
const lane = (id: string, position: number, ids: string[], complete = true): BoardColumn => ({
  id, boardId: 'board', name: id, position, statusCategory: 'TODO', createdAt: '2026-12-01T08:00:00Z', updatedAt: '2026-12-01T08:00:00Z',
  tasks: ids.map((item, index) => task(item, id, index)), totalElements: complete ? ids.length : ids.length + 5, totalPages: 1, loadedPages: 1,
  complete, loading: false, error: null,
});

let dragged: string | null = null;
let api: ReturnType<typeof useCardDrag>;
let columnsNow: BoardColumn[];
let setColumnsNow: (columns: BoardColumn[]) => void;
let allowed = true;
const manager = {} as DragDropManager;

function Board({ initial }: { initial: BoardColumn[] }) {
  const ref = useRef<HTMLDivElement>(null);
  const [columns, setColumns] = useState(initial);
  columnsNow = columns;
  setColumnsNow = setColumns;
  api = useCardDrag(ref, columns, () => allowed);
  return (
    <div ref={ref} data-testid="board">
      {columns.map((column, index) => (
        <BoardColumnView
          key={column.id} column={column} visibleTasks={column.tasks} availableColumns={columns} membersById={new Map()} index={index}
          landing={api.drag && api.slot?.columnId === column.id ? { height: api.drag.height, beforeTaskId: api.slot.beforeTaskId } : undefined}
          activeFilters={false} canReorder canMoveCards={column.complete}
          onMoveTask={vi.fn()} onOpenTask={vi.fn()} onClearFilters={vi.fn()} onRetry={vi.fn()} onLoadMore={vi.fn()}
        />
      ))}
    </div>
  );
}

const idOf = (element: Element) => element.id.replace('task-drop-', '');
const isItem = (element: Element) => element.matches('article, [data-drop-slot]') && idOf(element) !== dragged;
const heightOf = (element: Element) => element.matches('[data-drop-slot]') ? Number.parseFloat((element as HTMLElement).style.height) : HEIGHT[idOf(element)] ?? 0;
/** What the browser would answer: cards and the block stand below each other, the lifted card takes no room. */
function topOf(element: Element): number {
  let top = 0;
  for (let item = element.previousElementSibling; item; item = item.previousElementSibling) if (isItem(item)) top += heightOf(item) + GAP;
  return top;
}

let container: HTMLDivElement;
let root: Root;
const lanes = () => Array.from(container.querySelectorAll<HTMLElement>('[data-column-id]'));
const block = () => container.querySelector<HTMLElement>('[data-drop-slot]');
const blockPlace = () => {
  const item = block();
  return item && { columnId: item.closest<HTMLElement>('[data-column-id]')!.dataset.columnId, top: topOf(item) };
};
const card = (id: string) => container.querySelector<HTMLElement>(`#task-drop-${id}`)!;
const cardPlace = (id: string) => ({ columnId: card(id).closest<HTMLElement>('[data-column-id]')!.dataset.columnId, top: topOf(card(id)) });

async function show(columns: BoardColumn[]) {
  await act(async () => root.render(<Board initial={columns} />));
}
/** Picks the card up at `grip` px from its top. */
async function lift(id: string, grip = 10) {
  const box = card(id).getBoundingClientRect();
  const x = box.left + 20;
  await act(async () => {
    api.start(id, manager, new MouseEvent('pointerdown', { clientX: x, clientY: box.top + grip }));
    dragged = id;
  });
}
const pointer = (type: string, x: number, y: number) => act(async () => { window.dispatchEvent(new MouseEvent(type, { clientX: x, clientY: y })); });
async function drop(id: string) {
  await act(async () => {
    const slot = api.finish();
    dragged = null;
    if (slot) setColumnsNow(moveTaskBefore(columnsNow, id, slot.columnId, slot.beforeTaskId));
  });
}

beforeEach(() => {
  dragged = null;
  allowed = true;
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  const layout = (name: 'offsetTop' | 'offsetHeight' | 'offsetParent', get: (this: HTMLElement) => unknown) =>
    Object.defineProperty(HTMLElement.prototype, name, { configurable: true, get });
  layout('offsetTop', function () { return topOf(this); });
  layout('offsetHeight', function () { return heightOf(this); });
  layout('offsetParent', function () { return this.closest('[data-column-id]'); });
  vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (this: HTMLElement) {
    const column = lanes().indexOf(this.closest<HTMLElement>('[data-column-id]')!);
    const inLane = this.matches('article, [data-drop-slot]');
    return new DOMRect(column * LANE_WIDTH, LANE_TOP + (inLane ? topOf(this) : 0), LANE_WIDTH - 12, inLane ? heightOf(this) : 700);
  });
  document.elementsFromPoint = (x, y) => {
    const board = container.querySelector('[data-testid="board"]')!;
    if (y < 0 || x < 0) return [document.body];
    const column = x % LANE_WIDTH < LANE_WIDTH - 12 ? lanes()[Math.floor(x / LANE_WIDTH)] : undefined;
    return column ? [column, board] : [board];
  };
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
  for (const name of ['offsetTop', 'offsetHeight', 'offsetParent']) Reflect.deleteProperty(HTMLElement.prototype, name);
  Reflect.deleteProperty(document, 'elementsFromPoint');
});

const board = () => [lane('one', 0, ['a', 'b', 'c', 'd']), lane('two', 1, ['x', 'y']), lane('none', 2, [])];
const FAR_DOWN = 690;

describe('dragging a card', () => {
  it('marks the own place as soon as the card is lifted, also the first one', async () => {
    await show(board());
    const before = cardPlace('a');
    await lift('a');
    expect(blockPlace()).toEqual(before);
    expect(block()!.style.height).toBe('60px');
    expect(lanes()[0].className).toContain('ring-2');
    await drop('a');
    expect(block()).toBeNull();
    expect(cardPlace('a')).toEqual(before);
  });

  // [lifted card, column, pointer y, expected index]
  it.each([
    ['down by one', 'a', 0, 215, 1],
    ['down to the end', 'a', 0, FAR_DOWN, 3],
    ['down past the middle of the list', 'b', 0, 300, 2],
    ['up to the start', 'd', 0, LANE_TOP, 0],
    ['up into the middle', 'd', 0, 180, 1],
    ['up to the start from the middle', 'c', 0, LANE_TOP - 10, 0],
    ['first in another column', 'a', 1, LANE_TOP, 0],
    ['between two cards of another column', 'd', 1, 190, 1],
    ['last in another column', 'b', 1, FAR_DOWN, 2],
    ['into an empty column', 'c', 2, 300, 0],
  ])('lands where the block stands: %s', async (_, id, column, y, index) => {
    await show(board());
    await lift(id);
    // In small steps, as a hand moves, so the block passes the places on the way.
    const from = card(id).getBoundingClientRect().top + 10;
    for (let step = 1; step <= 20; step += 1) await pointer('pointermove', column * LANE_WIDTH + 20, from + ((y - from) * step) / 20);
    const marked = blockPlace();
    expect(marked?.columnId).toBe(['one', 'two', 'none'][column]);
    await drop(id);
    expect(cardPlace(id)).toEqual(marked);
    expect(locateTask(columnsNow, id)).toEqual({ columnId: ['one', 'two', 'none'][column], index });
  });

  it('decides by the middle of the dragged card, not by the pointer', async () => {
    await show(board());
    // The middle of x is at 140. Held at its lower edge, the middle of c is 40 above the pointer.
    await lift('c', 85);
    await pointer('pointermove', LANE_WIDTH + 20, 179);
    expect(blockPlace()).toEqual({ columnId: 'two', top: 0 });
    await drop('c');
    await show(board());
    await act(async () => setColumnsNow(board()));
    await lift('c', 5);
    await pointer('pointermove', LANE_WIDTH + 20, 139);
    expect(blockPlace()).toEqual({ columnId: 'two', top: HEIGHT.x + GAP });
  });

  it('takes the place of the release itself', async () => {
    await show(board());
    await lift('a');
    await pointer('pointerup', LANE_WIDTH + 20, FAR_DOWN);
    await drop('a');
    expect(locateTask(columnsNow, 'a')).toEqual({ columnId: 'two', index: 2 });
  });

  it('keeps the block between two columns and returns it outside the board', async () => {
    await show(board());
    const own = cardPlace('b');
    await lift('b');
    await pointer('pointermove', LANE_WIDTH + 20, LANE_TOP);
    const marked = blockPlace();
    expect(marked?.columnId).toBe('two');
    await pointer('pointermove', LANE_WIDTH * 2 - 5, LANE_TOP);
    expect(blockPlace()).toEqual(marked);
    await pointer('pointermove', -1, LANE_TOP);
    expect(blockPlace()).toEqual(own);
  });

  it('offers no place in a column that is not fully loaded', async () => {
    await show([lane('one', 0, ['a', 'b']), lane('part', 1, ['x', 'y'], false)]);
    const own = cardPlace('a');
    await lift('a');
    await pointer('pointermove', LANE_WIDTH + 20, FAR_DOWN);
    expect(blockPlace()).toEqual(own);
    await drop('a');
    expect(locateTask(columnsNow, 'a')).toEqual({ columnId: 'one', index: 0 });
  });

  it('returns the block when the board changes under the drag and stays there', async () => {
    await show(board());
    await lift('a');
    await pointer('pointermove', LANE_WIDTH + 20, FAR_DOWN);
    allowed = false;
    await act(async () => { api.release(); setColumnsNow([lane('one', 0, ['b', 'a']), lane('two', 1, ['x'])]); });
    expect(blockPlace()).toEqual({ columnId: 'one', top: HEIGHT.b + GAP });
    await pointer('pointermove', LANE_WIDTH + 20, FAR_DOWN);
    expect(blockPlace()?.columnId).toBe('one');
  });

  it('follows the board when it scrolls under a resting pointer', async () => {
    await show(board());
    await lift('a');
    await pointer('pointermove', LANE_WIDTH + 20, LANE_TOP);
    expect(blockPlace()?.top).toBe(0);
    vi.mocked(HTMLElement.prototype.getBoundingClientRect).mockImplementation(() => new DOMRect(0, -400, 0, 0));
    await act(async () => { container.dispatchEvent(new Event('scroll')); });
    expect(blockPlace()?.top).toBe(HEIGHT.x + HEIGHT.y + 2 * GAP);
  });

  describe('sliding', () => {
    const animate = vi.fn();
    beforeEach(() => {
      animate.mockReset().mockReturnValue({ cancel: vi.fn(), playState: 'finished' });
      Object.defineProperty(HTMLElement.prototype, 'animate', { configurable: true, value: function (this: HTMLElement, ...args: unknown[]) { return animate(idOf(this), ...args); } });
    });
    afterEach(() => {
      Reflect.deleteProperty(HTMLElement.prototype, 'animate');
      Reflect.deleteProperty(window, 'matchMedia');
    });

    it('moves a neighbour once per change of place, 150 ms, and none at the drop', async () => {
      await show(board());
      await lift('a');
      expect(animate).not.toHaveBeenCalled();
      await pointer('pointermove', LANE_WIDTH + 20, LANE_TOP);
      expect(animate.mock.calls.map(([id]) => id).sort()).toEqual(['b', 'c', 'd', 'x', 'y']);
      expect(animate).toHaveBeenCalledWith('x', [{ translate: `0 ${-(HEIGHT.a + GAP)}px` }, { translate: '0 0' }], { duration: 150, easing: 'ease-out' });
      await pointer('pointermove', LANE_WIDTH + 21, LANE_TOP + 1);
      await drop('a');
      expect(animate).toHaveBeenCalledTimes(5);
    });

    it('does not slide with reduced motion', async () => {
      window.matchMedia = vi.fn().mockReturnValue({ matches: true });
      await show(board());
      await lift('a');
      await pointer('pointermove', LANE_WIDTH + 20, LANE_TOP);
      expect(blockPlace()?.columnId).toBe('two');
      expect(animate).not.toHaveBeenCalled();
    });
  });

  it('moves the block with the arrow keys, skips a column that cannot take the card and carries the card along', async () => {
    const move = vi.fn();
    const keyboard = { dragOperation: { shape: { current: { center: { x: 0, y: 0 } } } }, actions: { move } } as unknown as DragDropManager;
    Element.prototype.scrollIntoView = vi.fn();
    await show([lane('one', 0, ['a', 'b', 'c']), lane('part', 1, ['x'], false), lane('two', 2, ['y'])]);
    await act(async () => { api.start('a', keyboard, new KeyboardEvent('keydown', { code: 'Space' })); dragged = 'a'; });
    const press = (key: string) => act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key, cancelable: true })); });
    await press('ArrowUp');
    expect(blockPlace()).toEqual({ columnId: 'one', top: 0 });
    await press('ArrowDown');
    expect(blockPlace()).toEqual({ columnId: 'one', top: HEIGHT.b + GAP });
    expect(move).toHaveBeenCalled();
    await press('ArrowRight');
    expect(blockPlace()).toEqual({ columnId: 'two', top: HEIGHT.y + GAP });
    const marked = blockPlace();
    await drop('a');
    expect(cardPlace('a')).toEqual(marked);
    expect(document.activeElement).toBe(card('a').querySelector('.df-grip'));
    Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
  });
});
