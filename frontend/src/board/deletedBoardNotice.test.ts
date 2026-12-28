// @vitest-environment jsdom
import { afterEach, expect, it } from 'vitest';
import { deletedBoardFor, forgetDeletedBoard, rememberDeletedBoard, showDeletedBoardOn } from './deletedBoardNotice';

afterEach(() => sessionStorage.clear());

it('shows the name only to the same user and only on the board that opened instead', () => {
  rememberDeletedBoard('user-1', 'Alpha');
  expect(deletedBoardFor('user-1', undefined)).toBe('Alpha');
  expect(deletedBoardFor('user-1', 'bravo')).toBeNull();
  showDeletedBoardOn('bravo');
  expect(deletedBoardFor('user-1', 'bravo')).toBe('Alpha');
  expect(deletedBoardFor('user-1', 'charlie')).toBeNull();
  expect(deletedBoardFor('user-1', undefined)).toBeNull();
  expect(deletedBoardFor('user-2', 'bravo')).toBeNull();
  expect(deletedBoardFor(undefined, 'bravo')).toBeNull();
  forgetDeletedBoard();
  expect(deletedBoardFor('user-1', 'bravo')).toBeNull();
});

it('ignores a damaged entry', () => {
  rememberDeletedBoard('user-1', 'Alpha');
  sessionStorage.setItem(sessionStorage.key(0)!, '{"userId":1');
  expect(deletedBoardFor('user-1', undefined)).toBeNull();
});
