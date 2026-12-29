import { describe, expect, it } from 'vitest';
import {
  commentSegments,
  findMentionTrigger,
  insertMention,
  serializeMentions,
  type DraftMention,
} from './commentMentions';

function draft(userId: string, text: string, start: number, end: number): DraftMention {
  return { userId, text, start, end };
}

describe('commentMentions', () => {
  it('opens the picker only for an @ token at a word boundary', () => {
    expect(findMentionTrigger('hello @an', 9)).toEqual({ start: 6, query: 'an' });
    expect(findMentionTrigger('@an', 3)).toEqual({ start: 0, query: 'an' });
    expect(findMentionTrigger('mail me at a@b', 14)).toBeNull();
    expect(findMentionTrigger('hello @an ', 10)).toBeNull();
    expect(findMentionTrigger('hello', 5)).toBeNull();
  });

  it('inserts a mention token and records its exact range', () => {
    const inserted = insertMention('hi @an', 6, { userId: 'user-2', label: 'An Nguyen' });
    expect(inserted).not.toBeNull();
    expect(inserted?.text).toBe('hi @AnNguyen ');
    expect(inserted?.caret).toBe(13);
    expect(inserted?.mention).toEqual({ userId: 'user-2', text: '@AnNguyen', start: 3, end: 12 });
  });

  it('serializes ranges against trimmed comment content and drops stale ones', () => {
    const raw = '  @Bob please review';
    const result = serializeMentions(raw, [draft('user-3', '@Bob', 2, 6)]);
    expect(result).toEqual({ content: '@Bob please review', mentions: [{ userId: 'user-3', start: 0, end: 4 }] });

    const stale = serializeMentions('@Rob please', [draft('user-3', '@Bob', 0, 4)]);
    expect(stale).toEqual({ content: '@Rob please', mentions: [] });

    const outside = serializeMentions('   ', [draft('user-3', '@Bob', 0, 4)]);
    expect(outside.mentions).toEqual([]);
  });

  it('keeps one range per user and never serializes a duplicated id', () => {
    const raw = '@Bob @Bob';
    const result = serializeMentions(raw, [
      draft('user-3', '@Bob', 0, 4),
      draft('user-3', '@Bob', 5, 9),
    ]);
    expect(result.mentions).toEqual([{ userId: 'user-3', start: 0, end: 4 }]);
  });

  it('renders only valid non-overlapping ranges as mention segments', () => {
    expect(commentSegments('@Alice please review', [{ userId: 'u1', start: 0, end: 6 }])).toEqual([
      { text: '@Alice', mention: true },
      { text: ' please review', mention: false },
    ]);
    expect(commentSegments('plain text', [])).toEqual([{ text: 'plain text', mention: false }]);
    expect(commentSegments('@Alice', [{ userId: 'u1', start: 0, end: 99 }])).toEqual([
      { text: '@Alice', mention: false },
    ]);
    expect(commentSegments('@Alice @Bob', [
      { userId: 'u1', start: 0, end: 6 },
      { userId: 'u2', start: 3, end: 9 },
    ])).toEqual([
      { text: '@Alice', mention: true },
      { text: ' @Bob', mention: false },
    ]);
  });
});
