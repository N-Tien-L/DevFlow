import type { ApiRequest } from './boardApi';
import {
  buildChatWebhookBody,
  parseChatWebhookDestination,
  parseChatWebhookList,
  parseChatWebhookTestResult,
  type ChatWebhookDestination,
  type ChatWebhookTestResult,
  type UpsertChatWebhookRequest,
} from '../types/webhook';

/**
 * Workspace chat webhook administration (T-063): relative `/api/v1/workspaces/{id}/webhooks` paths so the
 * SPA stays same-origin. `AuthProvider.request` supplies the JWT, the timeout and the 401 refresh; every
 * call takes an `AbortSignal` so a route change or unmount cancels in-flight work. The response parsers
 * reject malformed payloads and drop any unexpected field, so a raw URL can never reach the UI.
 */
function webhooksPath(workspaceId: string): string {
  return `/api/v1/workspaces/${encodeURIComponent(workspaceId)}/webhooks`;
}

export async function listChatWebhooks(
  request: ApiRequest,
  workspaceId: string,
  signal?: AbortSignal,
): Promise<ChatWebhookDestination[]> {
  const raw = await request<unknown>(webhooksPath(workspaceId), { signal });
  return parseChatWebhookList(raw);
}

/** Requires a credential URL: the destination cannot deliver without one. */
export async function createChatWebhook(
  request: ApiRequest,
  workspaceId: string,
  input: UpsertChatWebhookRequest,
  signal?: AbortSignal,
): Promise<ChatWebhookDestination> {
  const raw = await request<unknown>(webhooksPath(workspaceId), {
    method: 'POST',
    body: JSON.stringify(buildChatWebhookBody(input)),
    signal,
  });
  return parseChatWebhookDestination(raw);
}

/**
 * A metadata-only update omits `url` completely (never `null`, never the masked value): the backend then
 * keeps the stored ciphertext. Supplying a URL replaces the credential after full admission.
 */
export async function updateChatWebhook(
  request: ApiRequest,
  workspaceId: string,
  webhookId: string,
  input: UpsertChatWebhookRequest,
  signal?: AbortSignal,
): Promise<ChatWebhookDestination> {
  const raw = await request<unknown>(
    `${webhooksPath(workspaceId)}/${encodeURIComponent(webhookId)}`,
    { method: 'PUT', body: JSON.stringify(buildChatWebhookBody(input)), signal },
  );
  return parseChatWebhookDestination(raw);
}

export async function deleteChatWebhook(
  request: ApiRequest,
  workspaceId: string,
  webhookId: string,
  signal?: AbortSignal,
): Promise<void> {
  await request<undefined>(
    `${webhooksPath(workspaceId)}/${encodeURIComponent(webhookId)}`,
    { method: 'DELETE', signal },
  );
}

/** Sends one clearly marked sample message and reports the attempt plus the breaker state. */
export async function testChatWebhook(
  request: ApiRequest,
  workspaceId: string,
  webhookId: string,
  signal?: AbortSignal,
): Promise<ChatWebhookTestResult> {
  const raw = await request<unknown>(
    `${webhooksPath(workspaceId)}/${encodeURIComponent(webhookId)}/test`,
    { method: 'POST', signal },
  );
  return parseChatWebhookTestResult(raw);
}
