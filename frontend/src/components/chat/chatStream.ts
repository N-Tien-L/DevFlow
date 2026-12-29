import type { MessageKey } from '../../i18n/I18nProvider';
import { translate } from '../../i18n/translate';
import type { ChatFrame, ChatFrameType, ProposedTask } from '../../types/chat';

/** The answer the panel is waiting for. Frames of any other conversation are ignored. */
export interface PendingStream {
  conversationId: string;
  messageId: string;
  question: string;
  nextSeq: number;
  buffered: Map<number, string>;
  /** Chunk count announced by END, once it arrived (END may overtake the last chunks). */
  endSeq: number | null;
  /** END said that no AI provider was used. */
  offline: boolean;
}

export type StreamUpdate =
  | { kind: 'ignore' }
  | { kind: 'text'; text: string; done: boolean }
  | { kind: 'proposal'; content: string; proposals: ProposedTask[]; done: boolean }
  | { kind: 'cancelled' }
  | { kind: 'error'; code: string | undefined; message: string };

const FRAME_TYPES: ReadonlySet<string> = new Set<ChatFrameType>(['CHUNK', 'TASK_PROPOSAL', 'END', 'ERROR']);

export function createPendingStream(conversationId: string, messageId: string, question: string): PendingStream {
  return { conversationId, messageId, question, nextSeq: 0, buffered: new Map(), endSeq: null, offline: false };
}

/** Parses a `/user/queue/chat` frame body; anything malformed yields null. */
export function parseChatFrame(body: string): ChatFrame | null {
  let value: unknown;
  try {
    value = JSON.parse(body);
  } catch {
    return null;
  }
  if (typeof value !== 'object' || value === null) return null;
  const frame = value as Record<string, unknown>;
  if (
    typeof frame.conversationId !== 'string' ||
    typeof frame.seq !== 'number' ||
    !Number.isInteger(frame.seq) ||
    typeof frame.type !== 'string' ||
    !FRAME_TYPES.has(frame.type)
  ) {
    return null;
  }
  const metadata = typeof frame.metadata === 'object' && frame.metadata !== null
    ? (frame.metadata as ChatFrame['metadata'])
    : null;
  return {
    conversationId: frame.conversationId,
    seq: frame.seq,
    type: frame.type as ChatFrameType,
    content: typeof frame.content === 'string' ? frame.content : '',
    metadata,
  };
}

function proposalsFrom(frame: ChatFrame): ProposedTask[] {
  const raw = frame.metadata?.proposals;
  if (!Array.isArray(raw)) return [];
  return raw.filter(
    (item): item is ProposedTask =>
      typeof item === 'object' && item !== null && typeof item.title === 'string' && item.title.trim().length > 0,
  ).map((item) => ({
    title: item.title,
    description: typeof item.description === 'string' ? item.description : '',
    checklist: Array.isArray(item.checklist) ? item.checklist.filter((step): step is string => typeof step === 'string') : [],
  }));
}

/** Takes the buffered text that is now in order, and tells whether every frame announced by END was applied. */
function drain(stream: PendingStream): { text: string; done: boolean } {
  let text = '';
  while (stream.buffered.has(stream.nextSeq)) {
    text += stream.buffered.get(stream.nextSeq);
    stream.buffered.delete(stream.nextSeq);
    stream.nextSeq += 1;
  }
  return { text, done: stream.endSeq !== null && stream.nextSeq >= stream.endSeq };
}

/**
 * Applies one frame to the pending stream, reordering chunks by `seq` (the server preserves order per
 * session, but a gap must never garble the answer). Mutates `stream`.
 */
export function applyFrame(stream: PendingStream | null, frame: ChatFrame): StreamUpdate {
  if (!stream || frame.conversationId !== stream.conversationId) return { kind: 'ignore' };

  switch (frame.type) {
    case 'CHUNK': {
      if (frame.seq < stream.nextSeq || stream.buffered.has(frame.seq)) return { kind: 'ignore' };
      stream.buffered.set(frame.seq, frame.content);
      const { text, done } = drain(stream);
      return text || done ? { kind: 'text', text, done } : { kind: 'ignore' };
    }
    case 'TASK_PROPOSAL': {
      stream.nextSeq = Math.max(stream.nextSeq, frame.seq + 1);
      const { text, done } = drain(stream);
      return { kind: 'proposal', content: frame.content + text, proposals: proposalsFrom(frame), done };
    }
    case 'END':
      if (frame.seq < 0) return { kind: 'cancelled' };
      stream.endSeq = frame.seq;
      stream.offline = frame.metadata?.offline === true;
      return stream.nextSeq >= frame.seq ? { kind: 'text', text: '', done: true } : { kind: 'ignore' };
    case 'ERROR':
      return { kind: 'error', code: frame.metadata?.code, message: frame.content };
    default:
      return { kind: 'ignore' };
  }
}

const ERROR_MESSAGES: Record<string, MessageKey> = {
  WORKSPACE_ACCESS_DENIED: 'chat.error.WORKSPACE_ACCESS_DENIED',
  WORKSPACE_REQUIRED: 'chat.error.WORKSPACE_REQUIRED',
  AUTHENTICATION_REQUIRED: 'chat.error.AUTHENTICATION_REQUIRED',
  AI_RATE_LIMITED: 'chat.error.AI_RATE_LIMITED',
  AI_CHAT_STREAMS_LIMIT: 'chat.error.AI_CHAT_STREAMS_LIMIT',
  AI_CHAT_BUSY: 'chat.error.AI_CHAT_BUSY',
  AI_CHAT_FAILED: 'chat.error.AI_CHAT_FAILED',
  AI_OUTPUT_INVALID: 'chat.error.AI_OUTPUT_INVALID',
  MEMBERSHIP_CHECK_UNAVAILABLE: 'chat.error.MEMBERSHIP_CHECK_UNAVAILABLE',
  PROJECT_DATA_UNAVAILABLE: 'chat.error.PROJECT_DATA_UNAVAILABLE',
  AI_MESSAGE_REQUIRED: 'chat.error.AI_MESSAGE_REQUIRED',
  AI_QUESTION_REQUIRED: 'chat.error.AI_QUESTION_REQUIRED',
  AI_DESCRIPTION_REQUIRED: 'chat.error.AI_DESCRIPTION_REQUIRED',
  AI_MESSAGE_TOO_LONG: 'chat.error.AI_MESSAGE_TOO_LONG',
  AI_QUESTION_TOO_LONG: 'chat.error.AI_QUESTION_TOO_LONG',
  AI_DESCRIPTION_TOO_LONG: 'chat.error.AI_DESCRIPTION_TOO_LONG',
};

const NOT_RETRYABLE = new Set([
  'WORKSPACE_ACCESS_DENIED',
  'WORKSPACE_REQUIRED',
  'AUTHENTICATION_REQUIRED',
  'AI_MESSAGE_REQUIRED',
  'AI_QUESTION_REQUIRED',
  'AI_DESCRIPTION_REQUIRED',
  'AI_MESSAGE_TOO_LONG',
  'AI_QUESTION_TOO_LONG',
  'AI_DESCRIPTION_TOO_LONG',
]);

export function chatErrorMessage(code: string | undefined, serverMessage: string) {
  return (code && ERROR_MESSAGES[code] && translate(ERROR_MESSAGES[code])) || serverMessage || translate('chat.error.AI_CHAT_FAILED');
}

export function isRetryable(code: string | undefined) {
  return !code || !NOT_RETRYABLE.has(code);
}
