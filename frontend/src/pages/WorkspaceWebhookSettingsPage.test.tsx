// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { BrowserRouter } from 'react-router-dom';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import App from '../App';

vi.hoisted(() => {
  if (!('ResizeObserver' in globalThis)) {
    (globalThis as { ResizeObserver?: unknown }).ResizeObserver = class {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  }
});

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const STORAGE_KEY = 'devflow.session.v1';
const USER = { id: 'u1', email: 'owner@devflow.dev', fullName: 'Owner', avatarUrl: null };
const WS = '11111111-1111-4111-8111-111111111111';
const OTHER_WS = '44444444-4444-4444-8444-444444444444';
const WORKSPACE = { id: WS, name: 'Acme', slug: 'acme', role: 'OWNER', createdAt: '2026-01-01T00:00:00Z' };
const OTHER_WORKSPACE = { ...WORKSPACE, id: OTHER_WS, name: 'Beta', slug: 'beta', role: 'OWNER' };

const WEBHOOK_ID = '33333333-3333-4333-8333-333333333333';
const SECOND_ID = '55555555-5555-4555-8555-555555555555';
const MASKED = 'https://hooks.slack.com/services/…/****Q2ZP';
const RAW = 'https://hooks.slack.com/services/workspace-fixture/channel-fixture/fixture-webhook-path-token-8KQ2ZP';
const REPLACEMENT = 'https://discord.com/api/webhooks/fixture-channel/fixture-webhook-path-token-7KW1YZ';

const DESTINATION = {
  id: WEBHOOK_ID,
  label: 'Kênh CI',
  platform: 'SLACK',
  maskedUrl: MASKED,
  enabled: true,
  events: ['CI_FAILURE', 'DEADLINE_RISK'],
  circuitBreakerState: 'CLOSED',
};

let root: Root | null = null;
let container: HTMLDivElement;
let fetchMock: ReturnType<typeof vi.fn>;

function json(status: number, body: unknown, headers: Record<string, string> = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json', ...headers },
  });
}

interface StubOptions {
  role?: string;
  destinations?: unknown[];
  listResult?: () => Response;
  createResult?: () => Response;
  updateResult?: () => Response;
  deleteResult?: () => Response;
  testResults?: Array<() => Response | Promise<Response>>;
}

function stubServer(options: StubOptions = {}) {
  const destinations = options.destinations ?? [DESTINATION];
  const testResults = [...(options.testResults ?? [])];
  fetchMock = vi.fn(async (input, init) => {
    const method = (init?.method ?? 'GET').toUpperCase();
    const url = String(input);
    if (url === '/api/v1/auth/me') return json(200, USER);
    if (url === '/api/v1/auth/workspaces') {
      return json(200, [{ ...WORKSPACE, role: options.role ?? 'OWNER' }, OTHER_WORKSPACE]);
    }
    const base = `/api/v1/workspaces/${WS}/webhooks`;
    if (url === base && method === 'GET') {
      return options.listResult ? options.listResult() : json(200, destinations);
    }
    if (url === `/api/v1/workspaces/${OTHER_WS}/webhooks` && method === 'GET') {
      return options.listResult ? options.listResult() : json(200, []);
    }
    if (url === base && method === 'POST') {
      return options.createResult ? options.createResult() : json(201, { ...DESTINATION, id: SECOND_ID, label: 'Kênh mới' });
    }
    if (url.startsWith(`${base}/`) && method === 'PUT') {
      return options.updateResult ? options.updateResult() : json(200, DESTINATION);
    }
    if (url.startsWith(`${base}/`) && !url.endsWith('/test') && method === 'DELETE') {
      return options.deleteResult ? options.deleteResult() : new Response(null, { status: 204 });
    }
    if (url.endsWith('/test') && method === 'POST') {
      const next = testResults.shift();
      return next ? next() : json(200, { success: true, outcome: 'sent', httpStatus: 200, circuitBreakerState: 'CLOSED' });
    }
    throw new Error(`Unexpected request ${method} ${url}`);
  });
  vi.stubGlobal('fetch', fetchMock);
}

async function mountPage(workspaceId = WS) {
  sessionStorage.setItem(STORAGE_KEY, JSON.stringify({ accessToken: 'a', refreshToken: 'r', user: USER }));
  window.history.replaceState(null, '', `/workspaces/${workspaceId}/webhooks`);
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(
    <StrictMode>
      <BrowserRouter>
        <App />
      </BrowserRouter>
    </StrictMode>,
  ));
  await settle();
  await settle();
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

type FetchCall = [unknown, RequestInit | undefined];

function callsMatching(method: string, suffix: string): FetchCall[] {
  return (fetchMock.mock.calls as unknown as FetchCall[]).filter(([input, init]) =>
    (init?.method ?? 'GET').toUpperCase() === method && String(input).endsWith(suffix));
}

function createSection() {
  const section = container.querySelector<HTMLElement>('section[aria-labelledby="webhook-add-heading"]');
  if (!section) throw new Error('No create section');
  return section;
}

function cardFor(label: string) {
  const card = container.querySelector<HTMLElement>(`article[aria-label="Đích ${label}"]`);
  if (!card) throw new Error(`No card for "${label}"`);
  return card;
}

function buttonIn(scope: ParentNode, label: string) {
  const button = Array.from(scope.querySelectorAll('button')).find((element) =>
    element.textContent?.includes(label));
  if (!button) throw new Error(`No button "${label}"`);
  return button;
}

async function setInput(input: HTMLInputElement | HTMLSelectElement, value: string) {
  const prototype = input instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  await act(async () => {
    Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(input, value);
    input.dispatchEvent(new Event(input instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
    await new Promise<void>((resolve) => setTimeout(resolve, 0));
  });
}

async function click(element: HTMLElement) {
  await act(async () => {
    element.click();
    await new Promise<void>((resolve) => setTimeout(resolve, 0));
  });
}

function bodyOfCall(call: FetchCall) {
  return JSON.parse(String(call[1]?.body)) as Record<string, unknown>;
}

beforeAll(() => {
  Object.defineProperty(navigator, 'clipboard', {
    configurable: true,
    value: { writeText: vi.fn(async () => undefined) },
  });
});

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
  localStorage.clear();
  vi.unstubAllGlobals();
});

describe('WorkspaceWebhookSettingsPage', () => {
  it('lists destinations with the masked url, platform, events and breaker state, never a raw url', async () => {
    // The server also (incorrectly) echoes a raw url: the page must ignore it.
    stubServer({ destinations: [{ ...DESTINATION, url: RAW }] });
    await mountPage();

    expect(container.textContent).toContain('Webhook thông báo chat');
    expect(container.textContent).toContain(MASKED);
    expect(container.textContent).toContain('Slack');
    expect(container.textContent).toContain('CI thất bại');
    expect(container.textContent).toContain('Rủi ro deadline');
    expect(container.textContent).toContain('CLOSED');
    expect(container.textContent).not.toContain(RAW);
    expect(container.querySelector('input[value*="hooks.slack.com"]')).toBeNull();
  });

  it('uses a password-style url input and never prefills the credential after a create', async () => {
    stubServer();
    await mountPage();

    const section = createSection();
    const urlInput = section.querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]');
    expect(urlInput).not.toBeNull();
    expect(urlInput?.type).toBe('password');
    expect(urlInput?.getAttribute('autocomplete')).toBe('off');
    expect(urlInput?.value).toBe('');

    await setInput(section.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh mới');
    await setInput(urlInput!, RAW);
    await click(buttonIn(section, 'Thêm đích'));

    const creates = callsMatching('POST', `/workspaces/${WS}/webhooks`);
    expect(creates).toHaveLength(1);
    expect(bodyOfCall(creates[0])).toEqual({
      label: 'Kênh mới',
      platform: 'SLACK',
      url: RAW,
      events: ['CI_FAILURE'],
      enabled: true,
    });
    expect(cardFor('Kênh mới')).toBeTruthy();
    expect(container.textContent).not.toContain(RAW);
    expect(section.querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')?.value).toBe('');
    expect(section.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')?.value).toBe('');
  });

  it('omits url on a metadata-only edit and keeps the stored credential', async () => {
    stubServer({ updateResult: () => json(200, { ...DESTINATION, label: 'Kênh chính' }) });
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Sửa'));

    const replacement = card.querySelector<HTMLInputElement>('input[aria-label="URL thay thế"]');
    expect(replacement).not.toBeNull();
    expect(replacement?.type).toBe('password');
    expect(replacement?.getAttribute('autocomplete')).toBe('off');
    expect(replacement?.value).toBe('');
    expect(card.textContent).not.toContain(RAW);

    await setInput(card.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh chính');
    await click(buttonIn(card, 'Lưu thay đổi'));

    const updates = callsMatching('PUT', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}`);
    expect(updates).toHaveLength(1);
    const body = bodyOfCall(updates[0]);
    expect(Object.prototype.hasOwnProperty.call(body, 'url')).toBe(false);
    expect(body).toEqual({ label: 'Kênh chính', platform: 'SLACK', events: ['CI_FAILURE', 'DEADLINE_RISK'], enabled: true });
    expect(container.textContent).toContain(MASKED);
  });

  it('sends the replacement url when the admin supplies one', async () => {
    stubServer();
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Gửi thử'));
    expect(card.textContent).toContain('Gửi thử thành công');
    await click(buttonIn(card, 'Sửa'));
    await setInput(card.querySelector<HTMLInputElement>('input[aria-label="URL thay thế"]')!, REPLACEMENT);
    await click(buttonIn(card, 'Lưu thay đổi'));

    const updates = callsMatching('PUT', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}`);
    expect(updates).toHaveLength(1);
    expect(bodyOfCall(updates[0])).toMatchObject({ url: REPLACEMENT, label: 'Kênh CI', enabled: true });
    expect(container.textContent).not.toContain(REPLACEMENT);
    expect(card.textContent).not.toContain('Gửi thử thành công');
  });

  it('ignores a test completed after the webhook URL changes', async () => {
    let finish!: (response: Response) => void;
    stubServer({ testResults: [() => new Promise((resolve) => { finish = resolve; })] });
    await mountPage();
    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Sửa'));
    await setInput(card.querySelector<HTMLInputElement>('input[aria-label="URL thay thế"]')!, REPLACEMENT);
    await click(buttonIn(card, 'Gửi thử'));
    await click(buttonIn(card, 'Lưu thay đổi'));
    await act(async () => {
      finish(json(200, { success: true, outcome: 'sent', httpStatus: 200, circuitBreakerState: 'CLOSED' }));
    });
    await settle();
    expect(container.textContent).not.toContain('Gửi thử thành công');
  });

  it('toggles a destination with a metadata-only PUT', async () => {
    stubServer({ updateResult: () => json(200, { ...DESTINATION, enabled: false }) });
    await mountPage();

    await click(buttonIn(cardFor('Kênh CI'), 'Tạm dừng'));

    const updates = callsMatching('PUT', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}`);
    expect(updates).toHaveLength(1);
    expect(bodyOfCall(updates[0])).toEqual({
      label: 'Kênh CI',
      platform: 'SLACK',
      events: ['CI_FAILURE', 'DEADLINE_RISK'],
      enabled: false,
    });
    expect(cardFor('Kênh CI').textContent).toContain('Đang tạm dừng');
  });

  it('renders both a successful and a failing test outcome with the breaker state', async () => {
    stubServer({
      testResults: [
        () => json(200, { success: true, outcome: 'sent', httpStatus: 200, circuitBreakerState: 'CLOSED' }),
        () => json(200, { success: false, outcome: 'WEBHOOK_REDIRECT_BLOCKED', httpStatus: 301, circuitBreakerState: 'HALF_OPEN' }),
        () => json(200, { success: false, outcome: 'breaker_open', httpStatus: 0, circuitBreakerState: 'OPEN' }),
      ],
    });
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Gửi thử'));
    expect(card.textContent).toContain('Gửi thử thành công');
    expect(card.textContent).toContain('CLOSED');
    expect(callsMatching('POST', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}/test`)).toHaveLength(1);

    await click(buttonIn(card, 'Gửi thử'));
    expect(card.textContent).toContain('Gửi thử thất bại');
    expect(card.textContent).toContain('WEBHOOK_REDIRECT_BLOCKED');
    expect(card.textContent).toContain('HALF_OPEN');

    await click(buttonIn(card, 'Gửi thử'));
    expect(card.textContent).toContain('Không nhận được phản hồi');
    expect(card.textContent).toContain('breaker_open');
    expect(card.textContent).toContain('OPEN');
  });

  it('deletes only after an explicit confirmation', async () => {
    stubServer();
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Xoá'));
    expect(callsMatching('DELETE', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}`)).toHaveLength(0);
    expect(card.textContent).toContain('Xác nhận xoá');

    await click(buttonIn(card, 'Xác nhận xoá'));
    expect(callsMatching('DELETE', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}`)).toHaveLength(1);
    expect(container.textContent).not.toContain(MASKED);
  });

  it('opens the form with its draft again when the last destination is deleted', async () => {
    stubServer();
    await mountPage();
    const form = () => container.querySelector<HTMLElement>('#webhook-form')!;
    const toggle = () => container.querySelector<HTMLButtonElement>('button[aria-controls="webhook-form"]')!;
    await click(toggle());
    await setInput(form().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Bản nháp');
    await click(toggle());
    expect(form().hidden).toBe(true);
    await click(buttonIn(cardFor('Kênh CI'), 'Xoá'));
    await click(buttonIn(cardFor('Kênh CI'), 'Xác nhận xoá'));
    expect(container.querySelector('article')).toBeNull();
    expect(form().hidden).toBe(false);
    expect(form().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!.value).toBe('Bản nháp');
  });

  it('shows manager-only copy for a member and localizes WORKSPACE_ADMIN_REQUIRED', async () => {
    const detail = 'Only workspace owners and administrators can manage chat webhooks.';
    stubServer({ role: 'MEMBER', listResult: () => json(403, { code: 'WORKSPACE_ADMIN_REQUIRED', detail }) });
    await mountPage();

    expect(container.textContent).toContain('Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý webhook thông báo chat.');
    expect(container.textContent).not.toContain(detail);
    expect(container.querySelector('section[aria-labelledby="webhook-add-heading"]')).toBeNull();
  });

  it('surfaces validation field errors, a blocked target, a missing storage key and rate limiting', async () => {
    stubServer({
      createResult: () => json(400, {
        code: 'INVALID_WEBHOOK_REQUEST',
        detail: 'Invalid chat webhook request.',
        errors: { label: 'Use a label of 1 to 80 characters.' },
      }),
    });
    await mountPage();

    const section = createSection();
    await setInput(section.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh CI');
    await setInput(section.querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(section, 'Thêm đích'));
    expect(section.textContent).toContain('Use a label of 1 to 80 characters.');

    stubServer({
      createResult: () => json(400, { code: 'WEBHOOK_TARGET_BLOCKED', detail: 'Webhook URL is blocked.' }),
    });
    await act(async () => root?.unmount());
    root = null;
    container.remove();
    await mountPage();
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh CI');
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(createSection(), 'Thêm đích'));
    expect(container.textContent).toContain('URL webhook bị chặn');
    expect(container.textContent).not.toContain('Webhook URL is blocked.');

    stubServer({
      createResult: () => json(503, { code: 'WEBHOOK_SECRET_STORAGE_UNAVAILABLE', detail: 'Secret storage is unavailable.' }),
    });
    await act(async () => root?.unmount());
    root = null;
    container.remove();
    await mountPage();
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh CI');
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(createSection(), 'Thêm đích'));
    expect(container.textContent).toContain('chưa cấu hình khoá mã hoá webhook');
    expect(container.textContent).not.toContain('Secret storage is unavailable.');

    stubServer({
      createResult: () => json(429, {
        code: 'NOTIFICATION_RATE_LIMITED',
        detail: 'Too many requests.',
        retryAfterSeconds: 30,
      }, { 'Retry-After': '30' }),
    });
    await act(async () => root?.unmount());
    root = null;
    container.remove();
    await mountPage();
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh CI');
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(createSection(), 'Thêm đích'));
    expect(container.textContent).toContain('quá nhanh');
    expect(container.textContent).toContain('30 giây');
    expect(buttonIn(createSection(), 'Thêm đích').disabled).toBe(true);
    // Absorb one countdown tick so the live Retry-After timer settles inside act().
    await act(async () => new Promise<void>((resolve) => setTimeout(resolve, 300)));
  });

  it('aborts the pending list request on unmount', async () => {
    let signal: AbortSignal | null | undefined;
    fetchMock = vi.fn(async (input, init) => {
      const url = String(input);
      if (url === '/api/v1/auth/me') return json(200, USER);
      if (url === '/api/v1/auth/workspaces') return json(200, [WORKSPACE]);
      if (url === `/api/v1/workspaces/${WS}/webhooks`) {
        signal = init?.signal;
        return new Promise<Response>(() => {});
      }
      throw new Error(`Unexpected request ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await mountPage();

    expect(signal).toBeDefined();
    expect(signal?.aborted).toBe(false);
    await act(async () => root?.unmount());
    root = null;
    expect(signal?.aborted).toBe(true);
  });

  it('resets the create form and edit state when the workspace route param changes', async () => {
    stubServer();
    await mountPage();

    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Nháp');
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(cardFor('Kênh CI'), 'Sửa'));
    expect(cardFor('Kênh CI').querySelector('input[aria-label="URL thay thế"]')).not.toBeNull();

    await act(async () => {
      window.history.pushState(null, '', `/workspaces/${OTHER_WS}/webhooks`);
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    await settle();

    expect(container.textContent).toContain('Beta');
    expect(container.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')?.value).toBe('');
    expect(container.querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')?.value).toBe('');
    expect(container.querySelector('input[aria-label="URL thay thế"]')).toBeNull();
    expect(container.textContent).not.toContain(MASKED);
    expect(callsMatching('GET', `/workspaces/${OTHER_WS}/webhooks`)).not.toHaveLength(0);
  });

  it.each([[403, "WORKSPACE_ADMIN_REQUIRED"], [404, "WORKSPACE_NOT_FOUND"]] as const)('clears protected destinations, drafts, and test results when a mutation returns %i', async (status, code) => {
    const detail = 'Only workspace owners and administrators can manage chat webhooks.';
    stubServer({
      testResults: [
        () => json(200, { success: true, outcome: 'sent', httpStatus: 200, circuitBreakerState: 'CLOSED' }),
        () => json(status, { code, detail }),
      ],
    });
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Gửi thử'));
    expect(card.textContent).toContain('Gửi thử thành công');
    await setInput(createSection().querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    await click(buttonIn(card, 'Sửa'));
    await click(buttonIn(card, 'Gửi thử'));

    expect(container.textContent).toContain('Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý webhook thông báo chat.');
    expect(container.textContent).not.toContain(detail);
    expect(container.textContent).not.toContain(MASKED);
    expect(container.textContent).not.toContain(RAW);
    expect(container.querySelector('section[aria-labelledby="webhook-add-heading"]')).toBeNull();
    expect(container.querySelector(`article[aria-label="Đích ${DESTINATION.label}"]`)).toBeNull();
  });

  it('guards against duplicate create and test submissions while a request is pending', async () => {
    let resolveCreate: ((value: Response) => void) | null = null;
    let resolveTest: ((value: Response) => void) | null = null;
    fetchMock = vi.fn(async (input, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const url = String(input);
      if (url === '/api/v1/auth/me') return json(200, USER);
      if (url === '/api/v1/auth/workspaces') return json(200, [WORKSPACE, OTHER_WORKSPACE]);
      const base = `/api/v1/workspaces/${WS}/webhooks`;
      if (url === base && method === 'GET') return json(200, [DESTINATION]);
      if (url === base && method === 'POST') {
        return new Promise<Response>((resolve) => { resolveCreate = resolve; });
      }
      if (url.endsWith('/test') && method === 'POST') {
        return new Promise<Response>((resolve) => { resolveTest = resolve; });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await mountPage();

    const section = createSection();
    await setInput(section.querySelector<HTMLInputElement>('input[aria-label="Tên gợi nhớ"]')!, 'Kênh mới');
    await setInput(section.querySelector<HTMLInputElement>('input[aria-label="Webhook URL"]')!, RAW);
    const submitBtn = buttonIn(section, 'Thêm đích');
    const form = section.querySelector('form')!;
    await act(async () => {
      submitBtn.click();
      form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    });
    expect(callsMatching('POST', `/workspaces/${WS}/webhooks`)).toHaveLength(1);
    await act(async () => {
      resolveCreate?.(json(201, { ...DESTINATION, id: SECOND_ID, label: 'Kênh mới' }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });

    const card = cardFor('Kênh CI');
    const testBtn = buttonIn(card, 'Gửi thử');
    await act(async () => {
      testBtn.click();
      testBtn.click();
    });
    expect(callsMatching('POST', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}/test`)).toHaveLength(1);
    await act(async () => {
      resolveTest?.(json(200, { success: true, outcome: 'sent', httpStatus: 200, circuitBreakerState: 'CLOSED' }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(card.textContent).toContain('Gửi thử thành công');
  });

  it('aborts and ignores a stale test result after switching workspaces', async () => {
    let testSignal: AbortSignal | null | undefined;
    let resolveTest: ((value: Response) => void) | null = null;
    fetchMock = vi.fn(async (input, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      const url = String(input);
      if (url === '/api/v1/auth/me') return json(200, USER);
      if (url === '/api/v1/auth/workspaces') return json(200, [WORKSPACE, OTHER_WORKSPACE]);
      if (url === `/api/v1/workspaces/${WS}/webhooks` && method === 'GET') return json(200, [DESTINATION]);
      if (url === `/api/v1/workspaces/${OTHER_WS}/webhooks` && method === 'GET') return json(200, []);
      if (url.endsWith('/test') && method === 'POST') {
        testSignal = init?.signal;
        return new Promise<Response>((resolve) => { resolveTest = resolve; });
      }
      throw new Error(`Unexpected request ${method} ${url}`);
    });
    vi.stubGlobal('fetch', fetchMock);
    await mountPage();

    await click(buttonIn(cardFor('Kênh CI'), 'Gửi thử'));
    expect(testSignal?.aborted).toBe(false);

    await act(async () => {
      window.history.pushState(null, '', `/workspaces/${OTHER_WS}/webhooks`);
      window.dispatchEvent(new PopStateEvent('popstate'));
    });
    await settle();
    await settle();
    expect(testSignal?.aborted).toBe(true);

    await act(async () => {
      resolveTest?.(json(200, { success: false, outcome: 'breaker_open', httpStatus: 0, circuitBreakerState: 'OPEN' }));
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(container.textContent).toContain('Beta');
    expect(container.textContent).not.toContain('breaker_open');
    expect(container.textContent).not.toContain('Gửi thử thất bại');
    expect(container.textContent).not.toContain(MASKED);
  });

  it('identifies the affected destination on a safe test failure without echoing provider payloads or retrying', async () => {
    const providerLeak = 'provider-secret-payload-xyz';
    stubServer({
      testResults: [
        () => json(502, {
          code: 'WEBHOOK_DELIVERY_FAILED',
          detail: providerLeak,
        }),
      ],
    });
    await mountPage();

    const card = cardFor('Kênh CI');
    await click(buttonIn(card, 'Gửi thử'));
    expect(callsMatching('POST', `/workspaces/${WS}/webhooks/${WEBHOOK_ID}/test`)).toHaveLength(1);
    expect(card.textContent).toContain('Kênh CI');
    expect(card.textContent).toContain('Gửi thử thất bại');
    expect(card.textContent).not.toContain(providerLeak);
    expect(card.textContent).not.toContain(RAW);
  });
});
