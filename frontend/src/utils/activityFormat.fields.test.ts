import { describe, expect, it } from 'vitest';
import { formatChangedFields } from './activityFormat';

describe('formatChangedFields', () => {
  it('names every field the backend writes and keeps an unknown one', () => {
    expect(formatChangedFields(['startDate', 'endDate', 'goal', 'status', 'wipLimit', 'ownerId', 'role', 'futureField']))
      .toBe('ngày bắt đầu, ngày kết thúc, mục tiêu, trạng thái, giới hạn WIP, chủ sở hữu, vai trò, futureField');
  });
});
