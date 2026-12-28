import { afterEach, describe, expect, it } from 'vitest';
import { compareInstants, fieldsToInstant, instantToFields } from './localDateRange';

const originalZone = process.env.TZ;
afterEach(() => {
  if (originalZone === undefined) delete process.env.TZ;
  else process.env.TZ = originalZone;
});

const from = (date: string, time = '') => fieldsToInstant({ date, time }, 'from');
const to = (date: string, time = '') => fieldsToInstant({ date, time }, 'to');

describe('local date range', () => {
  it('reads the fields in the time zone of the user and includes the whole last day or minute', () => {
    process.env.TZ = 'Asia/Ho_Chi_Minh';
    expect(new Date('2026-12-28T00:00:00Z').getTimezoneOffset()).toBe(-420);
    expect(from('2026-12-28')).toBe('2026-12-27T17:00:00Z');
    expect(to('2026-12-28')).toBe('2026-12-28T16:59:59.999999Z');
    expect(from('2026-12-28', '09:30')).toBe('2026-12-28T02:30:00Z');
    expect(to('2026-12-28', '09:30')).toBe('2026-12-28T02:30:59.999999Z');
  });

  it('covers a day of 23 and a day of 25 hours', () => {
    process.env.TZ = 'America/New_York';
    expect([from('2026-03-08'), to('2026-03-08')]).toEqual(['2026-03-08T05:00:00Z', '2026-03-09T03:59:59.999999Z']);
    expect([from('2026-11-01'), to('2026-11-01')]).toEqual(['2026-11-01T04:00:00Z', '2026-11-02T04:59:59.999999Z']);
  });

  it('includes both passes of an hour that the clock repeats', () => {
    process.env.TZ = 'America/New_York';
    expect(from('2026-11-01', '01:30')).toBe('2026-11-01T05:30:00Z');
    expect(to('2026-11-01', '01:30')).toBe('2026-11-01T06:30:59.999999Z');
  });

  it('uses the moment of the change for a time that the clock skips', () => {
    process.env.TZ = 'America/New_York';
    expect(from('2026-03-08', '02:30')).toBe('2026-03-08T07:00:00Z');
    expect(to('2026-03-08', '02:30')).toBe('2026-03-08T06:59:59.999999Z');
  });

  it('starts a day without midnight at its first moment', () => {
    process.env.TZ = 'America/Santiago';
    expect(from('2026-09-06')).toBe('2026-09-06T04:00:00Z');
    expect(to('2026-09-05')).toBe('2026-09-06T03:59:59.999999Z');
  });

  it.each(['Asia/Ho_Chi_Minh', 'America/New_York', 'America/Santiago', 'UTC'])('shows what was entered again in %s', (zone) => {
    process.env.TZ = zone;
    for (const date of ['2026-03-08', '2026-09-05', '2026-09-06', '2026-11-01', '2026-12-31']) {
      for (const time of ['', '09:30', '23:59']) {
        expect(instantToFields(from(date, time)!, 'from')).toEqual({ date, time });
        // 23:59 as the end is the end of the day.
        expect(instantToFields(to(date, time)!, 'to')).toEqual({ date, time: time === '23:59' ? '' : time });
      }
    }
  });

  it('orders two instants to the microsecond, and never a missing one', () => {
    const [early, late] = ['2026-12-01T00:00:00.123456Z', '2026-12-01T00:00:00.123457Z'];
    expect(compareInstants(late, early)).toBeGreaterThan(0);
    expect(compareInstants(early, late)).toBeLessThan(0);
    expect(compareInstants(early, early)).toBe(0);
    for (const [left, right] of [[early, ''], ['', early], ['soon', early], ['', '']]) {
      expect(compareInstants(left, right)).toBeNaN();
    }
  });

  it('answers nothing for empty or unreadable values', () => {
    expect(from('')).toBeNull();
    expect(from('2026-02-31')).toBeNull();
    expect(from('', '10:00')).toBeNull();
    expect(instantToFields('soon', 'from')).toEqual({ date: '', time: '' });
    expect(instantToFields('', 'to')).toEqual({ date: '', time: '' });
  });
});
