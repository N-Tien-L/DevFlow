import { describe, expect, it } from 'vitest';
import type { SprintResponse } from '../types/board';
import { barPlacement, currentSprint, daysFrom, defaultRangeStart, instantFromInput, parseSprintDay, shortDay } from './sprintSchedule';

const sprint = (over: Partial<SprintResponse>) => ({ id: 's', status: 'PLANNED', startDate: null, endDate: null, ...over }) as SprintResponse;
const day = (date: number, month = 12, year = 2026) => new Date(year, month - 1, date);

describe('sprint schedule', () => {
  it('opens the active sprint, then the planned sprint that starts first', () => {
    const undated = sprint({ id: 'undated' });
    const later = sprint({ id: 'later', startDate: '2027-02-01' });
    const next = sprint({ id: 'next', startDate: '2027-01-11' });
    const active = sprint({ id: 'active', status: 'ACTIVE' });
    const done = sprint({ id: 'done', status: 'COMPLETED', startDate: '2026-12-01' });
    expect(currentSprint([undated, later, next, active, done])?.id).toBe('active');
    expect(currentSprint([undated, later, next, done])?.id).toBe('next');
    expect(currentSprint([undated, done])?.id).toBe('undated');
    expect(currentSprint([done])).toBeNull();
  });

  it('reads a sprint date as the same day in every time zone', () => {
    expect(parseSprintDay('2026-12-29')).toEqual(day(29));
    expect(parseSprintDay(null)).toBeNull();
  });

  it('starts at the sprint and falls back to today when a running sprint is longer than the range', () => {
    const active = sprint({ status: 'ACTIVE', startDate: '2026-12-20' });
    expect(defaultRangeStart(active, day(29), 15)).toEqual(day(20));
    expect(defaultRangeStart(active, day(29), 7)).toEqual(day(29));
    expect(defaultRangeStart(sprint({ startDate: '2027-01-11' }), day(29), 15)).toEqual(day(11, 1, 2027));
    expect(defaultRangeStart(sprint({ status: 'COMPLETED', startDate: '2026-11-01' }), day(29), 15)).toEqual(day(1, 11));
    expect(defaultRangeStart(sprint({}), day(29), 15)).toEqual(day(29));
  });

  it('cuts a bar at both ends of the range', () => {
    const at = (value: Date) => value.toISOString();
    const place = (startDate: string | null, dueDate: string | null) => barPlacement({ startDate, dueDate }, day(20), 15);
    expect(place(at(day(22)), at(new Date(2026, 11, 24, 23, 59)))).toEqual({ from: 2, to: 4 });
    expect(place(at(day(1)), at(day(20)))).toEqual({ from: 0, to: 0 });
    expect(place(at(day(1)), at(day(31, 1, 2027)))).toEqual({ from: 0, to: 14 });
    expect(place(null, at(day(25)))).toEqual({ from: 5, to: 5 });
    expect(place(at(day(1)), at(day(19)))).toBeNull();
    expect(place(at(day(4, 1, 2027)), at(day(5, 1, 2027)))).toBeNull();
    expect(place(at(day(22)), null)).toBeNull();
    expect(daysFrom(day(30), 7).at(-1)).toEqual(day(5, 1, 2027));
  });

  it('keeps an unchanged instant to the second and turns a typed one into an instant', () => {
    const original = new Date(2026, 11, 29, 9, 30, 42).toISOString();
    expect(instantFromInput('2026-12-29T09:30', original)).toBe(original);
    expect(instantFromInput('2026-12-29T10:00', original)).toBe(new Date(2026, 11, 29, 10).toISOString());
    expect(instantFromInput('', original)).toBeNull();
    expect(instantFromInput('nonsense', original)).toBeUndefined();
  });

  it('adds the year only to a day that is far away', () => {
    expect(shortDay(day(5, 1, 2027), day(29))).toBe('05/01');
    expect(shortDay(day(5, 1, 2025), day(29))).toBe('05/01/2025');
  });
});
