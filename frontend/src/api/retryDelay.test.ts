import { describe, expect, it } from 'vitest';
import { RETRY_CAP_MS, retryDelayMs } from './retryDelay';

const none = () => 0;
const max = () => 0.999_999;

describe('retryDelayMs', () => {
  it('grows exponentially from 2 s and stops at the cap', () => {
    expect([0, 1, 2, 3, 4, 5, 9].map((attempt) => retryDelayMs(attempt, undefined, none)))
      .toEqual([2_000, 4_000, 8_000, 16_000, RETRY_CAP_MS, RETRY_CAP_MS, RETRY_CAP_MS]);
  });

  it('treats Retry-After as a floor, not as the delay', () => {
    // A short Retry-After never shortens the exponential wait of a later attempt.
    expect(retryDelayMs(3, 2, none)).toBe(16_000);
    // A long Retry-After is always respected.
    expect(retryDelayMs(0, 30, none)).toBe(30_000);
    expect(retryDelayMs(0, 120, none)).toBe(120_000);
  });

  it('never waits less than Retry-After, whatever the jitter', () => {
    for (let attempt = 0; attempt < 8; attempt += 1) {
      expect(retryDelayMs(attempt, 2, none)).toBeGreaterThanOrEqual(2_000);
      expect(retryDelayMs(attempt, 2, max)).toBeGreaterThanOrEqual(2_000);
    }
  });

  it('adds up to 50 % random jitter on top of the wait', () => {
    expect(retryDelayMs(0, 2, none)).toBe(2_000);
    expect(retryDelayMs(0, 2, () => 0.5)).toBe(2_500);
    expect(retryDelayMs(0, 2, max)).toBeLessThanOrEqual(3_000);
    expect(retryDelayMs(4, undefined, max)).toBeLessThanOrEqual(RETRY_CAP_MS * 1.5);
  });

  it('spreads clients that failed at the same moment', () => {
    const delays = Array.from({ length: 50 }, () => retryDelayMs(0, 2));
    expect(new Set(delays).size).toBeGreaterThan(10);
  });

  it('ignores a missing, zero, negative or non-finite Retry-After', () => {
    for (const value of [undefined, 0, -5, Number.NaN, Number.POSITIVE_INFINITY]) {
      expect(retryDelayMs(1, value, none)).toBe(4_000);
    }
  });
});
