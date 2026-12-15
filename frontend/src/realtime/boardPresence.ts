import type { BoardPresenceResponse } from '../types/board';

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const MAX_PRESENCE_PAYLOAD_BYTES = 65_536;
const MAX_PRESENCE_USERS = 200;

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/** Validates an untrusted STOMP presence payload against the board-api contract. */
export function parseBoardPresenceMessage(body: string, activeBoardId: string): BoardPresenceResponse | null {
  if (new TextEncoder().encode(body).byteLength > MAX_PRESENCE_PAYLOAD_BYTES) {
    return null;
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(body) as unknown;
  } catch {
    return null;
  }
  if (
    !isRecord(parsed)
    || parsed.boardId !== activeBoardId
    || !Array.isArray(parsed.activeUserIds)
    || parsed.activeUserIds.length > MAX_PRESENCE_USERS
    || !parsed.activeUserIds.every((id) => typeof id === 'string' && UUID.test(id))
    || typeof parsed.memberCount !== 'number'
    || !Number.isInteger(parsed.memberCount)
    || parsed.memberCount < 0
    || typeof parsed.updatedAt !== 'string'
    || !Number.isFinite(Date.parse(parsed.updatedAt))
  ) {
    return null;
  }

  const deduped = [...new Set(parsed.activeUserIds as string[])];
  return {
    boardId: parsed.boardId,
    activeUserIds: deduped,
    memberCount: deduped.length,
    updatedAt: parsed.updatedAt,
  };
}
