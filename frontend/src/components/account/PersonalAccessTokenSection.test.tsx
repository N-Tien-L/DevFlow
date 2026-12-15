// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { PersonalAccessTokenSection } from './PersonalAccessTokenSection';

const authState = vi.hoisted(() => ({
  user: { id: 'user-1', email: 'one@example.test', fullName: 'One', avatarUrl: null },
  request: vi.fn(),
}));

vi.mock('../../auth/AuthProvider', () => ({ useAuth: () => authState }));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const rawToken = 'dfp_123456789012abcdefghijklmnopqrstuvwx';
const createdToken = {
  id: 'pat-1',
  name: 'Editor',
  tokenPrefix: rawToken.substring(0, 16),
  expiresAt: '2027-12-12T00:00:00Z',
  lastUsedAt: null,
  createdAt: '2026-12-12T00:00:00Z',
  expired: false,
  token: rawToken,
};
let root: Root | null = null;
let container: HTMLDivElement;

async function settle() {
  await act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));
}

async function mount() {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(<PersonalAccessTokenSection />));
  await settle();
}

function buttonNamed(label: string) {
  const button = Array.from(container.querySelectorAll('button')).find((element) => element.textContent?.includes(label));
  if (!button) throw new Error(`No button "${label}"`);
  return button;
}

function setValue(selector: string, value: string) {
  const input = container.querySelector<HTMLInputElement | HTMLSelectElement>(selector);
  if (!input) throw new Error(`No input ${selector}`);
  const prototype = input instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event('input', { bubbles: true }));
  input.dispatchEvent(new Event('change', { bubbles: true }));
}

beforeAll(() => {
  if (!HTMLDialogElement.prototype.showModal) {
    HTMLDialogElement.prototype.showModal = function showModal() { this.setAttribute('open', ''); };
  }
  if (!HTMLDialogElement.prototype.close) {
    HTMLDialogElement.prototype.close = function close() { this.removeAttribute('open'); };
  }
});

beforeEach(() => {
  authState.user = { id: 'user-1', email: 'one@example.test', fullName: 'One', avatarUrl: null };
  authState.request.mockReset();
  authState.request.mockImplementation(async (path: string) => {
    if (path === '/api/v1/auth/tokens') return [];
    throw new Error(`Unexpected request ${path}`);
  });
});

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  vi.unstubAllGlobals();
});

describe('PersonalAccessTokenSection', () => {
  it('creates with the selected lifetime, shows the secret once, and keeps it visible if clipboard access fails', async () => {
    authState.request.mockImplementation(async (path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/tokens' && init?.method === 'POST') return createdToken;
      if (path === '/api/v1/auth/tokens') return [{ ...createdToken, token: undefined }];
      throw new Error(`Unexpected request ${path}`);
    });
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: vi.fn().mockRejectedValue(new Error('clipboard denied')) },
    });
    await mount();
    await act(async () => {
      setValue('input[placeholder="Tên token"]', 'Editor');
      setValue('select', '365');
    });
    await act(async () => buttonNamed('Tạo token').click());
    await settle();

    const createCall = authState.request.mock.calls.find(([path, init]: [string, RequestInit]) =>
      path === '/api/v1/auth/tokens' && init.method === 'POST');
    expect(JSON.parse(String(createCall?.[1].body))).toEqual({ name: 'Editor', expiresInDays: 365 });
    expect(container.textContent).toContain(rawToken);
    expect(container.querySelector('li')?.textContent).not.toContain(rawToken);
    expect(container.textContent).toContain(`${window.location.origin}/sse`);

    await act(async () => buttonNamed('Sao chép token').click());
    await settle();
    expect(container.textContent).toContain('Không sao chép được');
    expect(container.textContent).toContain(rawToken);
    await act(async () => buttonNamed('Đóng').click());
    expect(container.textContent).not.toContain(rawToken);
  });

  it('shows token creation dates and keeps revoke failures inside the open dialog', async () => {
    const listedToken = {
      id: 'pat-1',
      name: 'Editor',
      tokenPrefix: 'dfp_123456789012',
      expiresAt: null,
      lastUsedAt: null,
      createdAt: '2026-12-11T00:00:00Z',
      expired: false,
    };
    authState.request.mockImplementation(async (path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/tokens') return [listedToken];
      if (path === '/api/v1/auth/tokens/pat-1' && init?.method === 'DELETE') {
        throw new Error('revoke denied');
      }
      throw new Error(`Unexpected request ${path}`);
    });
    await mount();

    expect(container.querySelector('li')?.textContent)
      .toContain(new Date(listedToken.createdAt).toLocaleDateString('vi-VN'));
    await act(async () => buttonNamed('Thu hồi').click());
    const dialog = container.querySelector('dialog[open]');
    expect(dialog?.textContent).toContain(listedToken.name);
    const confirmButton = Array.from(dialog?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.includes('Thu hồi'));
    expect(confirmButton).toBeDefined();
    await act(async () => confirmButton?.click());
    await settle();

    expect(dialog?.querySelector('[role="alert"]')?.textContent).toContain('Không thu hồi được token');
  });

  it('omits expiry for never-expiring tokens and cancels revoke without a request', async () => {
    authState.request.mockImplementation(async (path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/tokens' && init?.method === 'POST') return createdToken;
      if (path === '/api/v1/auth/tokens') return [{
        id: 'pat-1',
        name: 'Editor',
        tokenPrefix: 'dfp_123456789012',
        expiresAt: null,
        lastUsedAt: null,
        createdAt: '2026-12-12T00:00:00Z',
        expired: false,
      }];
      throw new Error(`Unexpected request ${path}`);
    });
    await mount();
    await act(async () => {
      setValue('input[placeholder="Tên token"]', 'Editor');
      setValue('select', 'never');
    });
    await act(async () => buttonNamed('Tạo token').click());
    await settle();

    const createCall = authState.request.mock.calls.find(([path, init]: [string, RequestInit]) =>
      path === '/api/v1/auth/tokens' && init.method === 'POST');
    expect(JSON.parse(String(createCall?.[1].body))).toEqual({ name: 'Editor' });
    await act(async () => buttonNamed('Đóng').click());
    await act(async () => buttonNamed('Thu hồi').click());
    await act(async () => container.querySelector('dialog[open]')?.querySelector<HTMLButtonElement>('button')?.click());
    expect(authState.request.mock.calls.some(([path, init]: [string, RequestInit]) =>
      path === '/api/v1/auth/tokens/pat-1' && init.method === 'DELETE')).toBe(false);
    expect(container.textContent).toContain('dfp_123456789012');
  });

  it('does not restore a previous account secret when creation resolves after account change', async () => {
    let resolveCreate!: (value: typeof createdToken) => void;
    authState.request.mockImplementation((path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/tokens' && init?.method === 'POST') {
        return new Promise((resolve) => { resolveCreate = resolve; });
      }
      if (path === '/api/v1/auth/tokens') return Promise.resolve([]);
      throw new Error(`Unexpected request ${path}`);
    });
    await mount();
    await act(async () => setValue('input[placeholder="Tên token"]', 'Old account token'));
    await act(async () => buttonNamed('Tạo token').click());

    authState.user = { id: 'user-2', email: 'two@example.test', fullName: 'Two', avatarUrl: null };
    await act(async () => root?.render(<PersonalAccessTokenSection />));
    await settle();
    await act(async () => resolveCreate(createdToken));
    await settle();

    expect(container.textContent).not.toContain(rawToken);
    expect(container.textContent).not.toContain('Old account token');
  });

  it('keeps a successfully created secret visible and reports a failed list refresh separately', async () => {
    authState.request.mockImplementation(async (path: string, init?: RequestInit) => {
      if (path === '/api/v1/auth/tokens' && init?.method === 'POST') return createdToken;
      if (path === '/api/v1/auth/tokens') throw new Error('list unavailable');
      throw new Error(`Unexpected request ${path}`);
    });
    await mount();
    await act(async () => setValue('input[placeholder="Tên token"]', 'Editor'));
    await act(async () => buttonNamed('Tạo token').click());
    await settle();

    expect(container.textContent).toContain(rawToken);
    expect(container.textContent).toContain('Token đã được tạo, nhưng không thể tải lại danh sách token');
  });
});
