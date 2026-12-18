import { describe, expect, it } from 'vitest';
import { activeBoardsOf, isActiveBoard, pickEntryBoard } from './workspaceDefaultBoard';
import type { BoardSummary } from '../types/board';

function board(id: string, archived: boolean | undefined): BoardSummary {
  return {
    id,
    workspaceId: 'ws-1',
    name: id,
    description: null,
    archived: archived as boolean,
    createdAt: '2026-12-16T00:00:00Z',
    updatedAt: '2026-12-16T00:00:00Z',
  };
}

describe('workspaceDefaultBoard', () => {
  it('requires an explicit archived === false before treating a board as active', () => {
    expect(isActiveBoard(board('b1', false))).toBe(true);
    expect(isActiveBoard(board('b2', true))).toBe(false);
    expect(isActiveBoard({ archived: undefined as unknown as boolean })).toBe(false);
    expect(activeBoardsOf([board('b1', true), board('b2', false), board('b3', undefined)]).map((item) => item.id)).toEqual(['b2']);
  });

  it('uses the defaultBoardId hint only when that board is loaded and active', () => {
    const boards = [board('archived-first', true), board('default', false), board('other', false)];
    expect(pickEntryBoard(boards, { defaultBoardId: 'default' })?.id).toBe('default');
    expect(pickEntryBoard(boards, { defaultBoardId: 'archived-first' })?.id).toBe('default');
    expect(pickEntryBoard(boards, { defaultBoardId: 'missing' })?.id).toBe('default');
    expect(pickEntryBoard(boards, { defaultBoardId: null })?.id).toBe('default');
    expect(pickEntryBoard(boards, null)?.id).toBe('default');
  });

  it('returns null when there is no active board', () => {
    expect(pickEntryBoard([board('archived', true)], { defaultBoardId: 'archived' })).toBeNull();
    expect(pickEntryBoard([], { defaultBoardId: 'b1' })).toBeNull();
  });
});
