import { describe, expect, it } from 'vitest';
import {
  BOARD_DRAFT_MAX_BOARD_NAME_LENGTH,
  BOARD_DRAFT_MAX_CHECKLIST_ITEMS,
  BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH,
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
    { columnIndex: 0, title: 'Thiết kế schema đơn hàng', description: 'Tạo migration ban đầu', priority: null, checklist: [] },
    { columnIndex: 1, title: 'Xây dựng API tạo đơn', description: null, priority: 'HIGH', checklist: ['Bước một'] },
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
      expect(parseBoardDraftProposal(omittedDesc, 'ws-1')?.tasks[0]).toEqual({
        columnIndex: 0,
        title: 'Task không có mô tả',
        description: null,
        priority: null,
        checklist: [],
      });
    });

    it('parses optional priority and checklist and rejects values outside plan limits', () => {
      expect(parseBoardDraftProposal(validBoardDraft, 'ws-1')).toEqual(validBoardDraft);

      const withDetails = {
        ...validBoardDraft,
        tasks: [
          {
            columnIndex: 0,
            title: 'Task',
            description: 'Desc',
            priority: 'URGENT',
            checklist: ['Step one', 'Step two'],
          },
        ],
      };
      expect(parseBoardDraftProposal(withDetails, 'ws-1')?.tasks[0]).toEqual({
        columnIndex: 0,
        title: 'Task',
        description: 'Desc',
        priority: 'URGENT',
        checklist: ['Step one', 'Step two'],
      });

      const badPriority = {
        ...validBoardDraft,
        tasks: [{ columnIndex: 0, title: 'Task', priority: 'CRITICAL' }],
      };
      expect(parseBoardDraftProposal(badPriority, 'ws-1')).toBeNull();

      const tooManyItems = {
        ...validBoardDraft,
        tasks: [{
          columnIndex: 0,
          title: 'Task',
          checklist: Array.from({ length: BOARD_DRAFT_MAX_CHECKLIST_ITEMS + 1 }, (_, i) => `Item ${i + 1}`),
        }],
      };
      expect(parseBoardDraftProposal(tooManyItems, 'ws-1')).toBeNull();

      const tooLongItem = {
        ...validBoardDraft,
        tasks: [{ columnIndex: 0, title: 'Task', checklist: ['x'.repeat(BOARD_DRAFT_MAX_CHECKLIST_ITEM_LENGTH + 1)] }],
      };
      expect(parseBoardDraftProposal(tooLongItem, 'ws-1')).toBeNull();

      const blankItem = {
        ...validBoardDraft,
        tasks: [{ columnIndex: 0, title: 'Task', checklist: ['  '] }],
      };
      expect(parseBoardDraftProposal(blankItem, 'ws-1')).toBeNull();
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
