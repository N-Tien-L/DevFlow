import { describe, expect, it } from 'vitest';
import { orderAround } from './taskOrder';

describe('orderAround', () => {
  it('follows the list and keeps the place of an open task that left it', () => {
    expect(orderAround(['a', 'b', 'c'], ['a', 'c'], 'a')).toEqual(['a', 'c']);
    expect(orderAround(['a', 'b', 'c'], ['a', 'c'], 'b')).toEqual(['a', 'b', 'c']);
    expect(orderAround(['a', 'b', 'c'], ['b', 'c'], 'a')).toEqual(['a', 'b', 'c']);
    expect(orderAround(['a', 'b', 'c'], ['c', 'b', 'a'], 'b')).toEqual(['c', 'b', 'a']);
  });

  it('returns the same list when nothing changed', () => {
    const order = ['a', 'b'];
    expect(orderAround(order, ['a', 'b'], 'a')).toBe(order);
  });
});
