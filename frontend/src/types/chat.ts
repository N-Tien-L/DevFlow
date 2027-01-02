import type { AssistantAction, AssistantActionResult } from './ai';

/** The task that an assistant card saves into. */
export interface ActionTarget {
  taskId: string;
  taskKey: string;
  workspaceId: string;
  projectId: string;
}

/**
 * Chat over STOMP (T-034 backend, T-036 panel).
 *
 * The client sends to `/app/chat` and `/app/chat/cancel` and receives only its own frames on
 * `/user/queue/chat`. The panel uses a fresh `conversationId` for every question: it names one
 * answer stream, and frames of any other stream (another tab of the same user, a cancelled
 * answer) are dropped. The server keeps no conversation. The panel sends the last answered
 * turns along instead, so that a follow-up question can refer to them.
 */

export type ChatFrameType = 'CHUNK' | 'TASK_PROPOSAL' | 'END' | 'ERROR';

export interface ChatMessageRequest {
  conversationId: string;
  workspaceId: string;
  message: string;
  /** IANA zone of the browser. Without one the server uses its default. */
  timeZone?: string;
  /** Earlier turns, oldest first. */
  history?: ChatTurn[];
  /** The task that the question is about; the server loads its context after checking membership. */
  contextTaskId?: string;
}

export interface ChatTurn {
  question: string;
  answer: string;
}

export interface ProposedTask {
  title: string;
  description: string;
  checklist?: string[] | null;
}

/** One frame from `/user/queue/chat`. END carries the chunk count as `seq`; -1 marks a cancel ack or an ERROR. */
export interface ChatFrame {
  conversationId: string;
  seq: number;
  type: ChatFrameType;
  content: string;
  metadata?: { proposals?: ProposedTask[]; code?: string; offline?: boolean } | null;
}

export type ChatMessageStatus = 'streaming' | 'done' | 'cancelled' | 'error';

export interface ChatMessage {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  timestamp: string;
  status?: ChatMessageStatus;
  proposals?: ProposedTask[];
  /** Workspace that an answer is about. */
  workspaceId?: string;
  /** The server answered without an AI provider. */
  offline?: boolean;
  /** Question to resend when the answer failed for a retryable reason. */
  retryText?: string;
  /** A result of an assistant action that a person confirms. */
  card?: AssistantActionResult;
  /** The task that the action was run for; saving always goes there. */
  target?: ActionTarget;
  /** A failed action that can be run again. */
  retryAction?: AssistantAction;
  /** The card answers a change that the person asked for. */
  revised?: boolean;
  /** The task holds only a title: the person adds a description or goes on with the title. */
  needsDetail?: boolean;
}

export type ChatConnectionStatus = 'idle' | 'connecting' | 'connected' | 'reconnecting' | 'offline' | 'error';

export const CHAT_MAX_MESSAGE_LENGTH = 2000;
