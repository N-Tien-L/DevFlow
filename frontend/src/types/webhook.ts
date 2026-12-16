/** Workspace chat webhook destinations (T-063). These records mirror the backend DTOs verbatim. */

export const CHAT_WEBHOOK_PLATFORMS = ['SLACK', 'DISCORD', 'TEAMS'] as const;
export type ChatWebhookPlatform = (typeof CHAT_WEBHOOK_PLATFORMS)[number];

export const CHAT_WEBHOOK_EVENT_FAMILIES = ['CI_FAILURE', 'PR_OPENED', 'PR_MERGED', 'DEADLINE_RISK'] as const;
export type ChatWebhookEventFamily = (typeof CHAT_WEBHOOK_EVENT_FAMILIES)[number];

/** The admin projection. `maskedUrl` is the only URL-ish value a client ever receives. */
export interface ChatWebhookDestination {
  id: string;
  label: string;
  platform: ChatWebhookPlatform;
  maskedUrl: string;
  enabled: boolean;
  events: ChatWebhookEventFamily[];
  /** `CLOSED`, `OPEN` or `HALF_OPEN`; kept as a string so a new breaker state never breaks rendering. */
  circuitBreakerState: string;
}

/**
 * Create/update body. `url` is deliberately optional: a metadata-only `PUT` must omit the property
 * entirely so the backend keeps the stored credential, and an absent property cannot be confused with
 * `null`. The backend rejects unknown fields, so nothing else may be added here.
 */
export interface UpsertChatWebhookRequest {
  label: string;
  platform: ChatWebhookPlatform;
  url?: string;
  events: ChatWebhookEventFamily[];
  enabled: boolean;
}

/** Exactly the JSON fields the backend accepts; used so a client cannot drift into unknown fields. */
export interface ChatWebhookRequestBody {
  label: string;
  platform: ChatWebhookPlatform;
  url?: string;
  events: ChatWebhookEventFamily[];
  enabled: boolean;
}

export interface ChatWebhookTestResult {
  success: boolean;
  outcome: string;
  httpStatus: number;
  circuitBreakerState: string;
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
const ELLIPSIS = '\u2026';
const MAX_MASKED_URL_LENGTH = 255;
const MAX_LABEL_LENGTH = 80;
const MAX_OUTCOME_LENGTH = 64;
const MAX_BREAKER_STATE_LENGTH = 32;

export function isChatWebhookId(value: unknown): value is string {
  return typeof value === 'string' && UUID_RE.test(value);
}

export function isChatWebhookPlatform(value: unknown): value is ChatWebhookPlatform {
  return typeof value === 'string' && CHAT_WEBHOOK_PLATFORMS.includes(value as ChatWebhookPlatform);
}

export function isChatWebhookEventFamily(value: unknown): value is ChatWebhookEventFamily {
  return typeof value === 'string'
    && CHAT_WEBHOOK_EVENT_FAMILIES.includes(value as ChatWebhookEventFamily);
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * A display mask keeps the provider host and only `…/****abcd`. Rejects anything that looks like a
 * credential: a query, a fragment, embedded user-info or a path without the mask markers.
 */
export function isMaskedWebhookUrl(value: unknown): value is string {
  if (typeof value !== 'string' || value.length === 0 || value.length > MAX_MASKED_URL_LENGTH) return false;
  if (!value.includes(ELLIPSIS) || !value.includes('****')) return false;
  try {
    const parsed = new URL(value);
    return parsed.protocol === 'https:' && parsed.username === '' && parsed.password === ''
      && parsed.search === '' && parsed.hash === '';
  } catch {
    return false;
  }
}

function parseEvents(raw: unknown): ChatWebhookEventFamily[] | null {
  if (!Array.isArray(raw) || raw.length > CHAT_WEBHOOK_EVENT_FAMILIES.length) return null;
  const events: ChatWebhookEventFamily[] = [];
  for (const entry of raw) {
    if (!isChatWebhookEventFamily(entry) || events.includes(entry)) return null;
    events.push(entry);
  }
  return events;
}

function parseDestination(raw: unknown): ChatWebhookDestination | null {
  if (!isRecord(raw)) return null;
  const events = parseEvents(raw.events);
  if (
    !isChatWebhookId(raw.id) ||
    typeof raw.label !== 'string' || raw.label.trim().length === 0 || raw.label.length > MAX_LABEL_LENGTH ||
    !isChatWebhookPlatform(raw.platform) ||
    !isMaskedWebhookUrl(raw.maskedUrl) ||
    typeof raw.enabled !== 'boolean' ||
    events === null ||
    typeof raw.circuitBreakerState !== 'string' || raw.circuitBreakerState.length === 0 ||
    raw.circuitBreakerState.length > MAX_BREAKER_STATE_LENGTH
  ) {
    return null;
  }
  // Constructed field by field on purpose: a server that leaks a raw `url` (or any other extra field)
  // can never reach the client through this projection.
  return {
    id: raw.id,
    label: raw.label,
    platform: raw.platform,
    maskedUrl: raw.maskedUrl,
    enabled: raw.enabled,
    events,
    circuitBreakerState: raw.circuitBreakerState,
  };
}

export function parseChatWebhookList(raw: unknown): ChatWebhookDestination[] {
  if (!Array.isArray(raw)) throw new Error('The server returned an invalid chat webhook list.');
  const destinations: ChatWebhookDestination[] = [];
  for (const entry of raw) {
    const destination = parseDestination(entry);
    if (!destination) throw new Error('The server returned an invalid chat webhook destination.');
    destinations.push(destination);
  }
  return destinations;
}

export function parseChatWebhookDestination(raw: unknown): ChatWebhookDestination {
  const destination = parseDestination(raw);
  if (!destination) throw new Error('The server returned an invalid chat webhook destination.');
  return destination;
}

export function parseChatWebhookTestResult(raw: unknown): ChatWebhookTestResult {
  if (
    !isRecord(raw) ||
    typeof raw.success !== 'boolean' ||
    typeof raw.outcome !== 'string' || raw.outcome.length === 0 || raw.outcome.length > MAX_OUTCOME_LENGTH ||
    typeof raw.httpStatus !== 'number' || !Number.isInteger(raw.httpStatus) ||
    raw.httpStatus < 0 || raw.httpStatus > 599 ||
    typeof raw.circuitBreakerState !== 'string' || raw.circuitBreakerState.length === 0 ||
    raw.circuitBreakerState.length > MAX_BREAKER_STATE_LENGTH
  ) {
    throw new Error('The server returned an invalid chat webhook test result.');
  }
  return {
    success: raw.success,
    outcome: raw.outcome,
    httpStatus: raw.httpStatus,
    circuitBreakerState: raw.circuitBreakerState,
  };
}

/**
 * Builds the exact JSON body for a create or update. The label is trimmed and the URL is trimmed and
 * omitted when blank, so a metadata-only update never sends a credential (or an empty string) back.
 */
export function buildChatWebhookBody(input: UpsertChatWebhookRequest): ChatWebhookRequestBody {
  const url = typeof input.url === 'string' ? input.url.trim() : '';
  const body: ChatWebhookRequestBody = {
    label: input.label.trim(),
    platform: input.platform,
    events: [...input.events],
    enabled: input.enabled,
  };
  if (url.length > 0) body.url = url;
  return body;
}
