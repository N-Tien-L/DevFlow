/** The elements at a point, topmost first, without the card or column that is being dragged there. */
function layersAt(x: number, y: number): Element[] {
  return document.elementsFromPoint(x, y).filter((element) => !element.closest('[data-dnd-dragging]'));
}

/** Whether the board can be seen at this point: inside the window and not under the header or an open panel. */
export function isOverBoard(board: Element, x: number, y: number): boolean {
  const [top] = layersAt(x, y);
  return Boolean(top) && board.contains(top);
}

/** The column at this point, or null between two columns. */
export function columnAt(board: Element, x: number, y: number): HTMLElement | null {
  const [top] = layersAt(x, y);
  return top && board.contains(top) ? top.closest<HTMLElement>('[data-column-id]') : null;
}
