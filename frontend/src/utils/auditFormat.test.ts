import { describe, expect, it } from 'vitest';
import type { WorkspaceMember } from '../types/board';
import { memberDirectory } from './auditFormat';

const TWO = '22222222-2222-4222-8222-222222222222';
const THREE = '33333333-3333-4333-8333-333333333333';
const FOUR = '44444444-4444-4444-8444-444444444444';
const labels = (...people: [string, string][]) => [...memberDirectory(
  people.map(([userId, fullName]) => ({ userId, fullName, avatarUrl: null, role: 'MEMBER' }) as WorkspaceMember), true,
).names.values()];

describe('member labels', () => {
  it('adds an ID to the same names only', () => {
    expect(labels([TWO, 'Demo'], [THREE, 'Demo'], [FOUR, 'An'])).toEqual(['Demo (22222222)', 'Demo (33333333)', 'An']);
  });

  it('never makes a label that is the real name of somebody else', () => {
    expect(labels([TWO, 'Demo'], [THREE, 'Demo'], [FOUR, 'Demo (22222222)']))
      .toEqual(['Demo (22222222-2222)', 'Demo (33333333)', 'Demo (22222222) (44444444)']);
  });

  it('shows more of IDs that start alike', () => {
    const near = '22222222-2222-4222-8222-222222222223';
    expect(labels([TWO, 'Demo'], [near, 'Demo'])).toEqual([`Demo (${TWO})`, `Demo (${near})`]);
  });

  it('stays unique when a name copies a whole ID', () => {
    const all = labels([TWO, 'Demo'], [THREE, 'Demo'], [FOUR, `Demo (${TWO})`], ['5', 'Demo (22222222)'], ['6', 'Demo (22222222-2222)']);
    expect(new Set(all).size).toBe(5);
  });
});
