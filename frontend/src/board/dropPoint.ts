/** The elements at a point, topmost first, without the card or column that is being dragged there. */
function layersAt(x: number, y: number): Element[] {
  return document.elementsFromPoint(x, y).filter((element) => !element.closest('[data-dnd-dragging]'));
}

const MARGIN = 16;

/** A finger that scrolls the board sideways rests in the narrow page margin beside it, and still means the board. */
function reach(board: Element, x: number): number {
  const { left, right } = board.getBoundingClientRect();
  if (right - left < 2 * MARGIN) return x;
  if (x >= right && x < right + MARGIN) return right - MARGIN / 2;
  return x < left && x >= left - MARGIN ? left + MARGIN / 2 : x;
}

/** Whether the board can be seen at this point: inside the window and not under the header or an open panel. */
export function isOverBoard(board: Element, x: number, y: number): boolean {
  const [top] = layersAt(reach(board, x), y);
  return Boolean(top) && board.contains(top);
}

/** The column at this point, or null between two columns. */
export function columnAt(board: Element, x: number, y: number): HTMLElement | null {
  const [top] = layersAt(reach(board, x), y);
  return top && board.contains(top) ? top.closest<HTMLElement>('[data-column-id]') : null;
}
