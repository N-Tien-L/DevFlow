import { describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from './boardApi';
import {
  createChatWebhook,
  deleteChatWebhook,
  listChatWebhooks,
  testChatWebhook,
  updateChatWebhook,
} from './workspaceWebhookApi';
import { buildChatWebhookBody, type ChatWebhookDestination } from '../types/webhook';

const WS_ID = '11111111-1111-4111-8111-111111111111';
const WEBHOOK_ID = '33333333-3333-4333-8333-333333333333';
const BASE = `/api/v1/workspaces/${WS_ID}/webhooks`;
const MASKED = 'https://hooks.slack.com/services/…/****Q2ZP';
const RAW_SLACK = 'https://hooks.slack.com/services/workspace-fixture/channel-fixture/fixture-webhook-path-token-8KQ2ZP';

const DESTINATION = {
  id: WEBHOOK_ID,
  label: 'Kênh CI',
  platform: 'SLACK',
  maskedUrl: MASKED,
  enabled: true,
  events: ['CI_FAILURE', 'PR_MERGED'],
  circuitBreakerState: 'CLOSED',
};

function capture(result?: unknown) {
  const calls: Array<{ path: string; init?: RequestInit }> = [];
  const request = vi.fn(async (path: string, init?: RequestInit) => {
    calls.push({ path, init });
    return result;
  }) as unknown as ApiRequest;
  return { request, calls };
}

function bodyOf(call: { init?: RequestInit }): Record<string, unknown> {
  return JSON.parse(String(call.init?.body)) as Record<string, unknown>;
}

describe('workspaceWebhookApi', () => {
  it('lists destinations from the relative workspace webhooks path and forwards the abort signal', async () => {
    const { request, calls } = capture([DESTINATION]);
    const signal = new AbortController().signal;

    const destinations = await listChatWebhooks(request, WS_ID, signal);

    expect(calls[0].path).toBe(BASE);
    expect(calls[0].init).toEqual({ signal });
    expect(destinations).toEqual([DESTINATION]);
    expect(destinations[0]).not.toHaveProperty('url');
  });

  it('drops an unexpected raw url field from a server response instead of exposing it', async () => {
    const { request } = capture([{ ...DESTINATION, url: RAW_SLACK }]);

    const destinations = await listChatWebhooks(request, WS_ID);

    expect(destinations).toHaveLength(1);
    expect(destinations[0]).not.toHaveProperty('url');
    expect(JSON.stringify(destinations)).not.toContain(RAW_SLACK);
  });

  it('creates a destination with the supplied credential URL', async () => {
    const { request, calls } = capture(DESTINATION);

    const created = await createChatWebhook(request, WS_ID, {
      label: '  Kênh CI  ',
      platform: 'SLACK',
      url: `  ${RAW_SLACK}  `,
      events: ['CI_FAILURE'],
      enabled: true,
    });

    expect(created).toEqual(DESTINATION);
    expect(calls[0].path).toBe(BASE);
    expect(calls[0].init?.method).toBe('POST');
    expect(bodyOf(calls[0])).toEqual({
      label: 'Kênh CI',
      platform: 'SLACK',
      url: RAW_SLACK,
      events: ['CI_FAILURE'],
      enabled: true,
    });
  });

  it('omits url completely on a metadata-only update', async () => {
    const { request, calls } = capture({ ...DESTINATION, label: 'Kênh chính' });

    await updateChatWebhook(request, WS_ID, WEBHOOK_ID, {
      label: 'Kênh chính',
      platform: 'SLACK',
      events: ['CI_FAILURE', 'PR_MERGED'],
      enabled: true,
    });

    expect(calls[0].path).toBe(`${BASE}/${WEBHOOK_ID}`);
    expect(calls[0].init?.method).toBe('PUT');
    const body = bodyOf(calls[0]);
    expect(body).toEqual({
      label: 'Kênh chính',
      platform: 'SLACK',
      events: ['CI_FAILURE', 'PR_MERGED'],
      enabled: true,
    });
    expect(Object.prototype.hasOwnProperty.call(body, 'url')).toBe(false);
  });

  it('sends a replacement url only when one is supplied', async () => {
    const { request, calls } = capture(DESTINATION);

    await updateChatWebhook(request, WS_ID, WEBHOOK_ID, {
      label: 'Kênh CI',
      platform: 'SLACK',
      url: RAW_SLACK,
      events: ['CI_FAILURE'],
      enabled: false,
    });

    expect(bodyOf(calls[0])).toEqual({
      label: 'Kênh CI',
      platform: 'SLACK',
      url: RAW_SLACK,
      events: ['CI_FAILURE'],
      enabled: false,
    });
  });

  it('deletes without reading a body', async () => {
    const { request, calls } = capture();

    await deleteChatWebhook(request, WS_ID, WEBHOOK_ID);

    expect(calls[0].path).toBe(`${BASE}/${WEBHOOK_ID}`);
    expect(calls[0].init?.method).toBe('DELETE');
    expect(calls[0].init?.body).toBeUndefined();
  });

  it('posts a test send and parses the outcome with the breaker state', async () => {
    const { request, calls } = capture({
      success: false,
      outcome: 'WEBHOOK_REDIRECT_BLOCKED',
      httpStatus: 301,
      circuitBreakerState: 'HALF_OPEN',
    });

    const result = await testChatWebhook(request, WS_ID, WEBHOOK_ID);

    expect(calls[0].path).toBe(`${BASE}/${WEBHOOK_ID}/test`);
    expect(calls[0].init?.method).toBe('POST');
    expect(result).toEqual({
      success: false,
      outcome: 'WEBHOOK_REDIRECT_BLOCKED',
      httpStatus: 301,
      circuitBreakerState: 'HALF_OPEN',
    });
  });

  it('rejects a malformed destination instead of rendering unchecked data', async () => {
    const { request } = capture([{ ...DESTINATION, maskedUrl: `${RAW_SLACK}?token=leak` }]);

    await expect(listChatWebhooks(request, WS_ID)).rejects.toThrow(/invalid chat webhook/i);
  });

  it('rejects an unknown outcome shape from the test endpoint', async () => {
    const { request } = capture({
      success: 'yes',
      outcome: 'sent',
      httpStatus: 200,
      circuitBreakerState: 'CLOSED',
    });

    await expect(testChatWebhook(request, WS_ID, WEBHOOK_ID)).rejects.toThrow(/invalid chat webhook test/i);
  });

  it('builds the body without url for blank values and keeps the DTO field set closed', () => {
    const body = buildChatWebhookBody({
      label: ' Kênh CI ',
      platform: 'DISCORD',
      url: '   ',
      events: ['PR_OPENED'],
      enabled: true,
    });

    expect(body).toEqual({
      label: 'Kênh CI',
      platform: 'DISCORD',
      events: ['PR_OPENED'],
      enabled: true,
    });
    expect(body).not.toHaveProperty('url');
  });
});

export type { ChatWebhookDestination };
