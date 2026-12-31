import { describe, expect, it } from 'vitest';
import {
  BOARD_DRAFT_MAX_BOARD_NAME_LENGTH,
  BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH,
  BOARD_DRAFT_MAX_TASK_TITLE_LENGTH,
  parseBoardDraftProposal,
} from './ai';

const validBoardDraft = {
  workspaceId: 'ws-1',
  sourceDescriptionSummary: 'Ứng dụng theo dõi đơn hàng nội bộ',
  boardName: 'Order Tracker MVP',
  columns: [
    { name: 'Backlog', statusCategory: 'TODO' },
    { name: 'Đang làm', statusCategory: 'IN_PROGRESS' },
    { name: 'Hoàn thành', statusCategory: 'DONE' },
  ],
  tasks: [
    { columnIndex: 0, title: 'Thiết kế schema đơn hàng', description: 'Tạo migration ban đầu' },
    { columnIndex: 1, title: 'Xây dựng API tạo đơn', description: null },
  ],
};

describe('AI runtime parsers (T-073)', () => {
  describe('parseBoardDraftProposal', () => {
    it('parses a valid board draft proposal and normalizes omitted task descriptions to null', () => {
      expect(parseBoardDraftProposal(validBoardDraft, 'ws-1')).toEqual(validBoardDraft);
      const omittedDesc = {
        ...validBoardDraft,
        tasks: [{ columnIndex: 0, title: 'Task không có mô tả' }],
      };
      expect(parseBoardDraftProposal(omittedDesc, 'ws-1')?.tasks[0].description).toBeNull();
    });

    it('rejects duplicate column names (case-insensitive trimmed), invalid categories, and out-of-range columnIndex', () => {
      expect(parseBoardDraftProposal(validBoardDraft, 'ws-other')).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          columns: [
            { name: 'Todo', statusCategory: 'TODO' },
            { name: '  todo ', statusCategory: 'IN_PROGRESS' },
          ],
        }),
      ).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          columns: [
            { name: 'Todo', statusCategory: 'TODO' },
            { name: 'Blocked', statusCategory: 'BLOCKED' },
          ],
        }),
      ).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          columns: [{ name: 'Only One', statusCategory: 'TODO' }],
        }),
      ).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          tasks: [{ columnIndex: 3, title: 'Out of bounds' }],
        }),
      ).toBeNull();
      expect(parseBoardDraftProposal({ ...validBoardDraft, tasks: [] })).toBeNull();
      expect(
        parseBoardDraftProposal({ ...validBoardDraft, boardName: 'b'.repeat(BOARD_DRAFT_MAX_BOARD_NAME_LENGTH + 1) }),
      ).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          tasks: [{ columnIndex: 0, title: 't'.repeat(BOARD_DRAFT_MAX_TASK_TITLE_LENGTH + 1) }],
        }),
      ).toBeNull();
      expect(
        parseBoardDraftProposal({
          ...validBoardDraft,
          tasks: [{ columnIndex: 0, title: 'Ok', description: 'd'.repeat(BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH + 1) }],
        }),
      ).toBeNull();
    });
  });
});
