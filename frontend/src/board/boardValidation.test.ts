import { describe, expect, it } from 'vitest';
import { ApiError } from '../types/board';
import {
  BOARD_DESCRIPTION_MAX_LENGTH,
  BOARD_NAME_MAX_LENGTH,
  COLUMN_NAME_MAX_LENGTH,
  DEFAULT_KANBAN_COLUMNS,
  TASK_DESCRIPTION_MAX_LENGTH,
  TASK_TITLE_MAX_LENGTH,
  boardCrudErrorMessage,
  localizedFieldError,
  validateBoardDescription,
  validateBoardName,
  validateColumnName,
  validateTaskDescription,
  validateTaskTitle,
} from './boardValidation';

describe('boardValidation', () => {
  it('defines the 4 standard Kanban default columns in workflow order', () => {
    expect(DEFAULT_KANBAN_COLUMNS.map((column) => column.statusCategory)).toEqual([
      'TODO',
      'IN_PROGRESS',
      'IN_REVIEW',
      'DONE',
    ]);
  });

  it('validates board name and description boundaries', () => {
    expect(validateBoardName('   ')).toBeTruthy();
    expect(validateBoardName('a'.repeat(BOARD_NAME_MAX_LENGTH))).toBeUndefined();
    expect(validateBoardName('a'.repeat(BOARD_NAME_MAX_LENGTH + 1))).toBeTruthy();
    expect(validateBoardDescription('a'.repeat(BOARD_DESCRIPTION_MAX_LENGTH))).toBeUndefined();
    expect(validateBoardDescription('a'.repeat(BOARD_DESCRIPTION_MAX_LENGTH + 1))).toBeTruthy();
  });

  it('validates column name and task title/description boundaries', () => {
    expect(validateColumnName('')).toBeTruthy();
    expect(validateColumnName('a'.repeat(COLUMN_NAME_MAX_LENGTH))).toBeUndefined();
    expect(validateColumnName('a'.repeat(COLUMN_NAME_MAX_LENGTH + 1))).toBeTruthy();
    expect(validateTaskTitle('   ')).toBeTruthy();
    expect(validateTaskTitle('a'.repeat(TASK_TITLE_MAX_LENGTH))).toBeUndefined();
    expect(validateTaskTitle('a'.repeat(TASK_TITLE_MAX_LENGTH + 1))).toBeTruthy();
    expect(validateTaskDescription('a'.repeat(TASK_DESCRIPTION_MAX_LENGTH))).toBeUndefined();
    expect(validateTaskDescription('a'.repeat(TASK_DESCRIPTION_MAX_LENGTH + 1))).toBeTruthy();
  });

  it('maps RFC 7807 ProblemDetail codes and uncertain errors cleanly', () => {
    const notEmpty = boardCrudErrorMessage(new ApiError('raw', 409, { code: 'COLUMN_NOT_EMPTY' }));
    expect(notEmpty).toContain('còn công việc');
    expect(notEmpty).toContain('lưu trữ');
    expect(boardCrudErrorMessage(new ApiError('raw', 409, { code: 'BOARD_ARCHIVED' }))).toContain('lưu trữ');
    expect(boardCrudErrorMessage(new ApiError('raw', 409, { code: 'COLUMN_LIMIT_REACHED' }))).toContain('100 cột');
    expect(boardCrudErrorMessage(new ApiError('raw', 409, { code: 'TASK_LIMIT_REACHED' }))).toContain('giới hạn');
    expect(boardCrudErrorMessage(new ApiError('raw', 400, { code: 'INVALID_STORY_POINTS' }))).toContain('1, 2, 3, 5, 8, 13, 21');
    expect(boardCrudErrorMessage(new ApiError('raw', 400, { code: 'ISSUE_TYPE_REQUIRED' }))).toContain('Loại công việc');
    expect(boardCrudErrorMessage(new ApiError('raw', 400, { code: 'INVALID_IF_MATCH' }))).toContain('ETag');
    expect(
      boardCrudErrorMessage(new ApiError('raw', 429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 12 })),
    ).toContain('12 giây');
    expect(boardCrudErrorMessage(new ApiError('network', 0, undefined, true))).toContain('mất kết nối');
    expect(boardCrudErrorMessage(new Error('unexpected'), 'Fallback riêng')).toBe('Fallback riêng');
  });

  it('localizes server Bean Validation field keys instead of leaking raw English messages', () => {
    expect(localizedFieldError('columnName', '')).toContain('Vui lòng nhập tên cột');
    expect(localizedFieldError('columnName', '😀'.repeat(60))).toContain('tối đa 100 ký tự');
    expect(localizedFieldError('columnStatusCategory')).toContain('nhóm trạng thái');
    expect(localizedFieldError('taskTitle', '<b></b>')).toContain('Tiêu đề công việc không hợp lệ');
    expect(localizedFieldError('boardName', '<b></b>')).toContain('Tên board cần có ký tự hiển thị');
  });
});
