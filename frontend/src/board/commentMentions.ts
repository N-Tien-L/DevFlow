import type { TaskCommentMention } from '../types/board';

/** Maximum number of distinct members a single comment may mention (mirrors the Board contract). */
export const MAX_COMMENT_MENTIONS = 10;

/** A mention selected in the composer before it is serialized into the request. */
export interface DraftMention {
  userId: string;
  /** The exact token text inserted at [start, end) in the composer text. */
  text: string;
  start: number;
  end: number;
}

export interface MentionTrigger {
  /** UTF-16 offset of the '@' character. */
  start: number;
  /** Text typed after '@', without whitespace. */
  query: string;
}

export interface SerializedMentions {
  content: string;
  mentions: Array<Pick<TaskCommentMention, 'userId' | 'start' | 'end'>>;
}

export interface CommentSegment {
  text: string;
  mention: boolean;
}

/**
 * Finds an in-progress `@query` token that ends at the caret. Mentions are word-boundary tokens made of non-space
 * characters, so an email-like `a@b` never opens the picker.
 */
export function findMentionTrigger(text: string, caret: number): MentionTrigger | null {
  const before = text.slice(0, Math.max(0, Math.min(caret, text.length)));
  const match = /(?:^|\s)@([^\s@]{0,40})$/.exec(before);
  if (!match) return null;
  return { start: match.index + match[0].lastIndexOf('@'), query: match[1] };
}

/** Replaces the active `@query` token with `@Label` and returns the range the caller should record. */
export function insertMention(
  text: string,
  caret: number,
  member: { userId: string; label: string },
): { text: string; caret: number; mention: DraftMention } | null {
  const trigger = findMentionTrigger(text, caret);
  if (!trigger) return null;
  const token = `@${member.label.replace(/\s+/g, '')}`;
  const insertion = `${token} `;
  const next = text.slice(0, trigger.start) + insertion + text.slice(caret);
  return {
    text: next,
    caret: trigger.start + insertion.length,
    mention: {
      userId: member.userId,
      text: token,
      start: trigger.start,
      end: trigger.start + token.length,
    },
  };
}

/** Drops selections whose recorded text no longer matches the composer content. */
export function pruneDraftMentions(text: string, mentions: DraftMention[]): DraftMention[] {
  return mentions.filter((mention) =>
    mention.start >= 0
    && mention.end <= text.length
    && mention.end > mention.start
    && text.slice(mention.start, mention.end) === mention.text);
}

/**
 * Trims the composer content exactly as the send path does, shifts ranges by the removed leading whitespace, and
 * drops stale, duplicate or out-of-range selections before calling the API.
 */
export function serializeMentions(raw: string, mentions: DraftMention[]): SerializedMentions {
  const leading = raw.length - raw.trimStart().length;
  const content = raw.trim();
  const trailingEnd = raw.trimEnd().length;
  const seen = new Set<string>();
  const serialized: SerializedMentions['mentions'] = [];
  for (const mention of [...mentions].sort((left, right) => left.start - right.start)) {
    if (mention.start < leading || mention.end > trailingEnd) continue;
    if (raw.slice(mention.start, mention.end) !== mention.text) continue;
    if (seen.has(mention.userId)) continue;
    const start = mention.start - leading;
    const end = mention.end - leading;
    if (start < 0 || end > content.length || content.charAt(start) !== '@') continue;
    seen.add(mention.userId);
    serialized.push({ userId: mention.userId, start, end });
    if (serialized.length >= MAX_COMMENT_MENTIONS) break;
  }
  return { content, mentions: serialized };
}

/** Splits sanitized plain text into escaped text and mention segments, ignoring invalid or overlapping ranges. */
export function commentSegments(
  content: string,
  mentions: ReadonlyArray<{ start: number; end: number; userId?: string }> | null | undefined,
): CommentSegment[] {
  if (!content) return [];
  const valid = (mentions ?? [])
    .filter((mention) => Number.isInteger(mention.start)
      && Number.isInteger(mention.end)
      && mention.start >= 0
      && mention.end > mention.start
      && mention.end <= content.length)
    .sort((left, right) => left.start - right.start);
  const segments: CommentSegment[] = [];
  let cursor = 0;
  for (const mention of valid) {
    if (mention.start < cursor) continue;
    if (mention.start > cursor) segments.push({ text: content.slice(cursor, mention.start), mention: false });
    segments.push({ text: content.slice(mention.start, mention.end), mention: true });
    cursor = mention.end;
  }
  if (cursor < content.length) segments.push({ text: content.slice(cursor), mention: false });
  return segments;
}
