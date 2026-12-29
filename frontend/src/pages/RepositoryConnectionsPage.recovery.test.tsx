// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { WorkspaceListContext } from '../components/layout/workspaceList';
import { I18nProvider } from '../i18n/I18nProvider';
import { ApiError } from '../types/board';
import RepositoryConnectionsPage from './RepositoryConnectionsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS = '11111111-1111-4111-8111-111111111111';
const BOARD = '22222222-2222-4222-8222-222222222222';
const connection = (digit: string, repository: string) => {
  const id = `${digit.repeat(8)}-${digit.repeat(4)}-4${digit.repeat(3)}-8${digit.repeat(3)}-${digit.repeat(12)}`;
  return {
    id, workspaceId: WS, boardId: BOARD, repository, repositoryUrl: `https://github.com/${repository}`,
    callbackUrl: `https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=${id}`,
    status: 'VERIFIED', verified: true, managedSecret: true, lastDeliveryAt: null, recentFailureCount: 0, previousSecretValidUntil: null,
  };
};
const FIRST = connection('3', 'devflow/app');
const SECOND = connection('5', 'devflow/docs');
const LIST = `GET /api/v1/gitci/workspaces/${WS}/repositories`;
const row = (method: string, suffix = '', id = FIRST.id) => `${method} /api/v1/gitci/workspaces/${WS}/repositories/${id}${suffix}`;
const problem = (status: number, code: string, retryAfterSeconds?: number) =>
  new ApiError('Server detail', status, { status, code, detail: 'Server detail', retryAfterSeconds } as ApiError['problem']);

let root: Root;
let host: HTMLDivElement;
let answers: Record<string, () => unknown>;
const request = vi.fn(async (path: string, init?: { method?: string }) => {
  const key = `${init?.method ?? 'GET'} ${path.split('?')[0]}`;
  if (!answers[key]) throw new Error(`Unexpected request ${key}`);
  return answers[key]();
});
const calls = (key: string) => request.mock.calls.filter(([path, init]) => `${init?.method ?? 'GET'} ${path.split('?')[0]}` === key).length;
const settle = () => act(async () => { for (let turn = 0; turn < 10; turn += 1) await Promise.resolve(); });
const buttons = (text: string) => Array.from(host.querySelectorAll('button')).filter((element) => element.textContent?.includes(text));
const click = async (text: string, index = 0) => { await act(async () => buttons(text)[index].click()); await settle(); };
const toggle = () => host.querySelector<HTMLButtonElement>('button[aria-controls="repository-form"]')!;
const form = () => host.querySelector<HTMLElement>('#repository-form')!;
const type = (element: HTMLInputElement | HTMLSelectElement, value: string) => act(async () => {
  Object.getOwnPropertyDescriptor(Object.getPrototypeOf(element), 'value')!.set!.call(element, value);
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
});
const disconnectFirst = async () => { await click('Ngắt kết nối'); await click('Xác nhận ngắt'); };

beforeEach(async () => {
  request.mockClear();
  answers = {
    [LIST]: () => ({ repositories: [FIRST, SECOND] }),
    [`GET /api/v1/workspaces/${WS}/boards`]: () => ({
      items: [{ id: BOARD, workspaceId: WS, name: 'Sprint', description: null, archived: false, createdAt: '2026-01-01T00:00:00Z', updatedAt: '2026-01-01T00:00:00Z' }],
      page: 0, size: 100, totalElements: 1, totalPages: 1,
    }),
  };
  vi.spyOn(authModule, 'useAuth').mockReturnValue({
    user: { id: 'u-1' }, ready: true, sessionGeneration: 1, request,
  } as unknown as ReturnType<typeof authModule.useAuth>);
  host = document.body.appendChild(document.createElement('div'));
  root = createRoot(host);
});
afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

const workspaces = async () => [{ id: WS, name: 'Acme', slug: 'acme', role: 'OWNER' as const, createdAt: '2026-01-01T00:00:00Z' }];
async function mount() {
  await act(async () => root.render(
    <I18nProvider>
      <WorkspaceListContext value={workspaces}>
        <MemoryRouter initialEntries={[`/workspaces/${WS}/repositories`]}>
          <Routes><Route path="/workspaces/:workspaceId/repositories" element={<RepositoryConnectionsPage />} /></Routes>
        </MemoryRouter>
      </WorkspaceListContext>
    </I18nProvider>,
  ));
  await settle();
}

describe('recovery on the repositories page', () => {
  it('opens the form with its draft again when the last repository is disconnected', async () => {
    answers[LIST] = () => ({ repositories: [FIRST] });
    answers[row('DELETE')] = () => undefined;
    await mount();
    await act(async () => toggle().click());
    await type(form().querySelector('input')!, 'devflow/draft');
    await act(async () => toggle().click());
    expect(form().hidden).toBe(true);
    await disconnectFirst();
    expect(host.querySelector('article')).toBeNull();
    expect(form().hidden).toBe(false);
    expect(form().querySelector('input')!.value).toBe('devflow/draft');
  });

  it('keeps saying that a disconnect is uncertain when the list cannot be reloaded, and offers a retry', async () => {
    await mount();
    const boardLoads = calls(`GET /api/v1/workspaces/${WS}/boards`);
    answers[row('DELETE')] = () => { throw new ApiError('connection lost', 0, undefined, true); };
    answers[LIST] = () => { throw problem(503, 'UNAVAILABLE'); };
    await disconnectFirst();
    expect(host.querySelectorAll('article')).toHaveLength(2);
    expect(host.textContent).toContain('Chưa rõ kết quả ngắt kết nối');
    expect(host.textContent).not.toContain('Danh sách đã được tải lại');

    answers[LIST] = () => ({ repositories: [SECOND] });
    await click('Thử tải lại');
    expect(host.querySelectorAll('article')).toHaveLength(1);
    expect(host.textContent).toContain('Danh sách đã được tải lại');
    expect(buttons('Thử tải lại')).toHaveLength(0);
    expect(calls(row('DELETE'))).toBe(1);
    expect(calls(`GET /api/v1/workspaces/${WS}/boards`)).toBe(boardLoads);
  });

  it('keeps an uncertain disconnect on the page while another repository is disconnected', async () => {
    await mount();
    answers[row('DELETE')] = () => { throw new ApiError('connection lost', 0, undefined, true); };
    answers[LIST] = () => { throw problem(503, 'UNAVAILABLE'); };
    await disconnectFirst();

    answers[row('DELETE', '', SECOND.id)] = () => undefined;
    await click('Ngắt kết nối', 1);
    await click('Xác nhận ngắt');
    expect(calls(row('DELETE', '', SECOND.id))).toBe(1);
    expect(host.querySelectorAll('article')).toHaveLength(1);
    expect(host.textContent).toContain('Đã ngắt kết nối devflow/docs');
    expect(host.textContent).toContain('Chưa rõ kết quả ngắt kết nối');

    answers[LIST] = () => ({ repositories: [] });
    await click('Thử tải lại');
    expect(host.querySelector('article')).toBeNull();
    expect(buttons('Thử tải lại')).toHaveLength(0);
    expect(calls(row('DELETE'))).toBe(1);
  });

  it('clears the page when the reload after an uncertain disconnect is refused', async () => {
    await mount();
    answers[row('DELETE')] = () => { throw new ApiError('connection lost', 0, undefined, true); };
    answers[LIST] = () => { throw problem(403, 'WORKSPACE_ADMIN_REQUIRED'); };
    await disconnectFirst();
    expect(host.querySelector('article')).toBeNull();
    expect(form()).toBeNull();
  });

  it('waits for Retry-After before any other repository action', async () => {
    vi.useFakeTimers();
    await mount();
    answers[row('POST', '/test')] = () => { throw problem(429, 'RATE_LIMIT_EXCEEDED', 30); };
    await click('Kiểm tra kết nối');
    expect(host.textContent).toContain('Thử lại sau 30 giây');
    expect(host.textContent).not.toContain('Server detail');
    for (const label of ['Kiểm tra kết nối', 'Xoay secret', 'Ngắt kết nối']) {
      expect(buttons(label).map((element) => element.disabled)).toEqual([true, true]);
    }
    await act(async () => toggle().click());
    expect(form().querySelector<HTMLButtonElement>('button[type="submit"]')!.disabled).toBe(true);
    await click('Kiểm tra kết nối');
    expect(calls(row('POST', '/test'))).toBe(1);

    await act(async () => { vi.advanceTimersByTime(30_500); });
    expect(host.textContent).not.toContain('Thử lại sau');
    expect(buttons('Kiểm tra kết nối')[0].disabled).toBe(false);
  });

  it('starts the same wait when registering is limited', async () => {
    await mount();
    answers[LIST.replace('GET', 'POST')] = () => { throw problem(429, 'RATE_LIMIT_EXCEEDED', 12); };
    await act(async () => toggle().click());
    await type(form().querySelector('input')!, 'devflow/new');
    await type(form().querySelector('select')!, BOARD);
    await act(async () => form().querySelector<HTMLButtonElement>('button[type="submit"]')!.click());
    await settle();
    expect(form().textContent).toContain('Thử lại sau 12 giây');
    expect(buttons('Kiểm tra kết nối')[0].disabled).toBe(true);
  });
});
