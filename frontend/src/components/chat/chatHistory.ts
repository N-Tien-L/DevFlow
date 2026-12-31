import type { ChatMessage, ChatMessageRequest, ChatTurn } from '../../types/chat';

/** The server uses no more than this, so more would only take room from the question. */
const MAX_TURNS = 3;
const MAX_QUESTION_LENGTH = 300;
const MAX_ANSWER_LENGTH = 400;
/** A draft that is to be changed is sent whole, or its last items are lost. */
const MAX_DRAFT_LENGTH = 2_000;
/** The gateway drops frames above 8,192 bytes. The rest is room for the STOMP headers. */
export const MAX_BODY_BYTES = 7_500;

function cut(text: string, length: number) {
  const trimmed = text.trim();
  if (trimmed.length <= length) return trimmed;
  // Never leave half of a surrogate pair behind.
  return trimmed.slice(0, length).replace(/[\uD800-\uDBFF]$/, '').trimEnd();
}

/** Text that stands for an answer in a later question. Of a proposal, the titles say what it was about. */
function answerText(answer: ChatMessage) {
  const titles = answer.proposals?.map((proposal) => proposal.title).join('; ');
  if (titles) return `${answer.content} ${titles}`;
  const card = answer.card && cardText(answer.card);
  // What an action produced says more than the sentence that introduces it.
  return card || answer.content;
}

/** The result of an action as plain text, for copying and for later turns. */
export function cardText(card: NonNullable<ChatMessage['card']>): string {
  if (card.fix) {
    return [card.fix.sign, card.fix.cause, card.fix.summary, card.fix.reference].filter(Boolean).join('\n');
  }
  return card.items?.join('\n') ?? card.text ?? '';
}

/** One turn that fits the limits of the server. */
export function actionTurn(question: string, answer: string): ChatTurn {
  return { question: cut(question, MAX_QUESTION_LENGTH), answer: cut(answer, MAX_DRAFT_LENGTH) };
}

/** The newest completely answered questions about this workspace, oldest first. */
export function recentTurns(messages: ChatMessage[], workspaceId: string): ChatTurn[] {
  const turns: ChatTurn[] = [];
  messages.forEach((answer, index) => {
    const asked = messages[index - 1];
    if (answer.role !== 'assistant' || answer.status !== 'done' || answer.workspaceId !== workspaceId) return;
    if (asked?.role !== 'user') return;
    const turn = { question: cut(asked.content, MAX_QUESTION_LENGTH), answer: cut(answerText(answer), MAX_ANSWER_LENGTH) };
    if (turn.question && turn.answer) turns.push(turn);
  });
  return turns.slice(-MAX_TURNS);
}

/** Adds as many turns as fit into one frame. The question always goes out whole, the oldest turns go first. */
export function withHistory(request: ChatMessageRequest, turns: ChatTurn[]): ChatMessageRequest {
  const bytes = (value: ChatMessageRequest) => new TextEncoder().encode(JSON.stringify(value)).length;
  for (let from = 0; from < turns.length; from += 1) {
    const candidate = { ...request, history: turns.slice(from) };
    if (bytes(candidate) <= MAX_BODY_BYTES) return candidate;
  }
  return request;
}
