import { describe, expect, it } from 'vitest';
import {
  BOARD_DRAFT_MAX_BOARD_NAME_LENGTH,
  BOARD_DRAFT_MAX_TASK_DESCRIPTION_LENGTH,
  BOARD_DRAFT_MAX_TASK_TITLE_LENGTH,
  TASK_SUMMARY_MAX_ITEM_LENGTH,
  TASK_SUMMARY_MAX_OVERVIEW_LENGTH,
  parseBoardDraftProposal,
  parseTaskSummaryGitContext,
  parseTaskSummaryProposal,
} from './ai';

const validGitContext = {
  commitCount: 3,
  latestCommitShortSha: 'abc1234',
  latestCommitMessagePreview: 'fix: handle retry edge case',
  latestCommitAt: '2026-12-15T10:00:00Z',
  prCount: 2,
  openPrCount: 1,
  primaryPrNumber: 42,
  primaryPrTitle: 'feat: task summary endpoint',
  primaryPrStatus: 'OPEN',
  ciStatus: 'COMPLETED',
  ciConclusion: 'SUCCESS',
  ciStaleForLatestCommit: false,
};

const validSummary = {
  workspaceId: 'ws-1',
  taskId: 'task-1',
  overview: 'Nhóm đã thống nhất dùng bộ đệm theo ngân sách prompt động.',
  decisions: ['Ưu tiên bình luận mới nhất khi vượt giới hạn'],
  openQuestions: ['Có cần thêm cảnh báo cho bình luận bị cắt không?'],
  nextActions: ['Hoàn thiện UI đánh giá trước khi lưu'],
  includedCommentCount: 12,
  totalCommentCount: 18,
  truncated: true,
  selectionStrategy: 'NEWEST_FIRST',
  gitContextIncluded: true,
  gitContext: validGitContext,
};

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
  describe('parseTaskSummaryGitContext', () => {
    it('parses valid Git/CI context and normalizes missing optional fields to null', () => {
      expect(parseTaskSummaryGitContext(validGitContext)).toEqual(validGitContext);
      expect(
        parseTaskSummaryGitContext({
          commitCount: 1,
          prCount: 0,
          openPrCount: 0,
          ciStaleForLatestCommit: true,
        }),
      ).toEqual({
        commitCount: 1,
        latestCommitShortSha: null,
        latestCommitMessagePreview: null,
        latestCommitAt: null,
        prCount: 0,
        openPrCount: 0,
        primaryPrNumber: null,
        primaryPrTitle: null,
        primaryPrStatus: null,
        ciStatus: null,
        ciConclusion: null,
        ciStaleForLatestCommit: true,
      });
    });

    it('rejects negative counts or non-boolean stale flag', () => {
      expect(parseTaskSummaryGitContext({ ...validGitContext, commitCount: -1 })).toBeNull();
      expect(parseTaskSummaryGitContext({ ...validGitContext, prCount: 1.5 })).toBeNull();
      expect(parseTaskSummaryGitContext({ ...validGitContext, ciStaleForLatestCommit: 'false' })).toBeNull();
    });
  });

  describe('parseTaskSummaryProposal', () => {
    it('parses a valid task summary with and without Git/CI context', () => {
      expect(parseTaskSummaryProposal(validSummary, 'task-1', 'ws-1')).toEqual(validSummary);

      const noGit = {
        ...validSummary,
        decisions: [],
        openQuestions: [],
        nextActions: [],
        includedCommentCount: 5,
        totalCommentCount: 5,
        truncated: false,
        selectionStrategy: 'ALL',
        gitContextIncluded: false,
        gitContext: null,
      };
      expect(parseTaskSummaryProposal(noGit, 'task-1')).toEqual(noGit);
    });

    it('rejects mismatched taskId/workspaceId, invalid counts, bad strategy, or cap violations', () => {
      expect(parseTaskSummaryProposal(validSummary, 'task-other')).toBeNull();
      expect(parseTaskSummaryProposal(validSummary, 'task-1', 'ws-other')).toBeNull();
      expect(parseTaskSummaryProposal({ ...validSummary, includedCommentCount: 20, totalCommentCount: 18 })).toBeNull();
      expect(parseTaskSummaryProposal({ ...validSummary, selectionStrategy: 'OLDEST_FIRST' })).toBeNull();
      expect(parseTaskSummaryProposal({ ...validSummary, overview: '   ' })).toBeNull();
      expect(
        parseTaskSummaryProposal({ ...validSummary, overview: 'a'.repeat(TASK_SUMMARY_MAX_OVERVIEW_LENGTH + 1) }),
      ).toBeNull();
      expect(
        parseTaskSummaryProposal({ ...validSummary, decisions: ['1', '2', '3', '4', '5', '6', '7'] }),
      ).toBeNull();
      expect(
        parseTaskSummaryProposal({
          ...validSummary,
          nextActions: ['x'.repeat(TASK_SUMMARY_MAX_ITEM_LENGTH + 1)],
        }),
      ).toBeNull();
      expect(parseTaskSummaryProposal({ ...validSummary, gitContextIncluded: false, gitContext: validGitContext })).toBeNull();
      expect(parseTaskSummaryProposal({ ...validSummary, gitContextIncluded: true, gitContext: null })).toBeNull();
    });
  });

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
