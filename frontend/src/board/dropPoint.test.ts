// @vitest-environment jsdom
import { afterEach, expect, it } from 'vitest';
import { columnAt, isOverBoard } from './dropPoint';

afterEach(() => { document.body.innerHTML = ''; });

it('counts the page margin beside the board, but not what is further out', () => {
  document.body.innerHTML = '<div id="board"><div data-column-id="last"></div></div>';
  const board = document.getElementById('board')!;
  const lane = board.firstElementChild!;
  board.getBoundingClientRect = () => ({ left: 12, right: 378 }) as DOMRect;
  document.elementsFromPoint = (x) => (x >= 12 && x < 378 ? [lane, board, document.body] : [document.body]);
  expect(isOverBoard(board, 384, 10)).toBe(true);
  expect(columnAt(board, 384, 10)).toBe(lane);
  expect(isOverBoard(board, 4, 10)).toBe(true);
  expect(isOverBoard(board, 420, 10)).toBe(false);
});
