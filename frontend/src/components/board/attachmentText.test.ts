import { describe, expect, it } from 'vitest';
import { ApiError } from '../../types/board';
import { attachmentErrorMessage, formatBytes } from './attachmentText';

describe('attachment texts', () => {
  it('maps ProblemDetail error codes and formats byte sizes cleanly', () => {
    expect(formatBytes(512)).toBe('512 B');
    expect(formatBytes(2048)).toBe('2.0 KB');
    expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB');

    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'EXECUTABLE_FILE_REJECTED' })))
      .toContain('Tệp thực thi');
    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'MIME_TYPE_MISMATCH' })))
      .toContain('không khớp');
    expect(attachmentErrorMessage(new ApiError('x', 413, { code: 'FILE_TOO_LARGE' }), 10 * 1024 * 1024))
      .toContain('10.0 MB');
    expect(attachmentErrorMessage(new ApiError('x', 429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 12 })))
      .toContain('12 giây');
    expect(attachmentErrorMessage(new ApiError('x', 503, { code: 'STORAGE_UNAVAILABLE' })))
      .toContain('tạm thời không khả dụng');
    expect(attachmentErrorMessage(new ApiError('x', 400, { code: 'INVALID_FILENAME' })))
      .toContain('Tên tệp không hợp lệ');
    expect(attachmentErrorMessage(new ApiError('x', 409, { code: 'BOARD_BUSY' })))
      .toContain('Bảng đang được cập nhật');
    expect(attachmentErrorMessage(new ApiError('x', 409, { code: 'UPLOAD_CONFLICT' })))
      .toContain('đã thay đổi');
  });
});
