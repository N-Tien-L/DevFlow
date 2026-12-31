// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, RouterProvider } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { ApiError } from '../types/board';
import BoardCiAnalysisPage from './BoardCiAnalysisPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const id = (n: number) => `${String(n).padStart(8, '0')}-0000-4000-8000-000000000000`;
const [WS, BOARD, T1, T2] = [1, 2, 3, 4].map(id);

const group = (n: number, extra: object = {}) => ({
  groupId: id(100 + n), failureId: id(200 + n), pipelineId: id(300 + n), label: `Failure ${n}`, repositoryName: 'org/api',
  count: n, latestAt: '2026-12-31T07:00:00Z', runUrl: 'https://github.com/org/api/actions/runs/7/attempts/1', branch: 'main',
  taskIds: [T1], hasTeamFix: false, fixedAt: null, ...extra,
});

interface World {
  role: string;
  failing: unknown[][];
  fixed: unknown[];
  repositories: number;
  states: unknown;
  settings: Record<string, unknown>;
  board: unknown;
}

describe('BoardCiAnalysisPage (CI failures)', () => {
  let root: Root;
  let container: HTMLDivElement;
  let world: World;
  let calls: { method: string; path: string; body: unknown }[];
  let router: ReturnType<typeof createMemoryRouter>;

  async function respond(path: string, init?: { method?: string; body?: string }) {
    const method = init?.method ?? 'GET';
    calls.push({ method, path, body: init?.body ? JSON.parse(init.body) : null });
    const url = new URL(path, 'https://x.test');
    if (url.pathname === `/api/v1/boards/${BOARD}`) {
      if (world.board instanceof Error) throw world.board;
      return { id: BOARD, workspaceId: WS, name: 'Web', archived: false, columns: [] };
    }
    if (url.pathname === '/api/v1/auth/workspaces') return [{ id: WS, name: 'Alpha', slug: 'a', role: world.role, createdAt: '' }];
    if (url.pathname.endsWith('/failure-groups')) {
      const page = Number(url.searchParams.get('page'));
      const failing = url.searchParams.get('state') === 'FAILING';
      const items = failing ? world.failing[page] ?? [] : world.fixed;
      return { items, hasMore: failing && page + 1 < world.failing.length, repositoryCount: world.repositories };
    }
    if (url.pathname.endsWith('/ci-analysis-states')) {
      if (world.states instanceof Error) throw world.states;
      return { items: world.states };
    }
    if (url.pathname.endsWith('/ci-analysis-settings')) {
      if (method === 'PUT') world.settings = { ...world.settings, ...JSON.parse(init!.body!) };
      return world.settings;
    }
    if (url.pathname === `/api/v1/tasks/${T1}`) return { id: T1, taskKey: 'T-003' };
    if (url.pathname === `/api/v1/tasks/${T2}`) return { id: T2, taskKey: 'T-011' };
    throw new ApiError('unexpected', 404);
  }

  beforeEach(() => {
    world = {
      role: 'OWNER', failing: [[group(1, { hasTeamFix: true })]], fixed: [], repositories: 1, states: [], board: null,
      settings: { available: true, enabled: true, dailyLimit: 50, language: 'vi', usedToday: 3, canEdit: true },
    };
    calls = [];
    const auth = { user: { id: 'u-1', fullName: 'An' }, ready: true, sessionGeneration: 1, request: vi.fn(respond) };
    vi.spyOn(authModule, 'useAuth').mockReturnValue(auth as unknown as ReturnType<typeof authModule.useAuth>);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(async () => {
    await act(async () => root.unmount());
    container.remove();
    vi.restoreAllMocks();
  });

  const settle = () => act(() => new Promise<void>((resolve) => { setTimeout(resolve, 10); }));
  async function open(search = '') {
    router = createMemoryRouter([
      { path: '/boards/:boardId/ci-analysis', element: <BoardCiAnalysisPage /> },
      { path: '/boards/:boardId', element: <p>board</p> },
    ], { initialEntries: [`/boards/${BOARD}/ci-analysis${search}`] });
    await act(async () => root.render(<RouterProvider router={router} />));
    await settle();
  }
  const text = () => container.textContent ?? '';
  const rows = () => Array.from(container.querySelectorAll('li > a, li > button'));
  const button = (label: string) => Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.trim() === label)!;
  const press = async (element: Element) => { await act(async () => { (element as HTMLElement).click(); }); await settle(); };
  const requests = (suffix: string) => calls.filter((call) => new URL(call.path, 'https://x.test').pathname.endsWith(suffix));

  it('lists one row per failure with its tasks and what is known, asking the AI once per page', async () => {
    world.failing = [[group(1, { hasTeamFix: true }), group(2, { taskIds: [T2] }), group(3, { taskIds: [] })]];
    world.states = [{ pipelineId: id(302), state: 'READY' }, { pipelineId: id(303), state: 'SKIPPED', reason: 'NO_TASK' }];
    await open();
    expect(rows()).toHaveLength(3);
    expect(rows()[0].textContent).toContain('Team từng sửa');
    expect(rows()[0].textContent).toContain('Ảnh hưởng T-003');
    expect(rows()[1].textContent).toContain('AI đã phân tích');
    expect(rows()[1].textContent).toContain('2 lần');
    expect(rows()[2].textContent).toContain('Chỉ có tóm tắt');
    expect(rows()[2].textContent).toContain('Chưa gắn với task nào');
    expect(text()).toContain('Đang lỗi (3)');
    expect(text()).toContain('Đã khắc phục (0)');
    // One request for the page that has rows.
    expect(requests('/ci-analysis-states')).toHaveLength(1);
  });

  it('opens the AI tab of the task of a row', async () => {
    await open();
    await press(rows()[0]);
    expect(router.state.location.pathname).toBe(`/boards/${BOARD}`);
    expect(router.state.location.search).toBe(`?task=${T1}&tab=ai`);
  });

  it('lets the member choose among several tasks', async () => {
    world.failing = [[group(1, { taskIds: [T1, T2] })]];
    await open();
    await press(rows()[0]);
    const links = Array.from(container.querySelectorAll('li ul a'));
    expect(links.map((link) => link.textContent)).toEqual(['T-003', 'T-011']);
    expect(links[1].getAttribute('href')).toBe(`/boards/${BOARD}?task=${T2}&tab=ai`);
  });

  it('names three tasks and reads the others when the row is opened', async () => {
    const many = Array.from({ length: 6 }, (_, index) => `9999999${index}-9999-4999-8999-999999999999`);
    world.failing = [[group(1, { taskIds: many })]];
    await open();
    expect(container.textContent).toContain('và 3 task khác');
    const reads = () => many.filter((id) => requests(`/tasks/${id}`).length > 0).length;
    expect(reads()).toBe(3);
    await press(rows()[0]);
    expect(reads()).toBe(6);
  });

  it('shows the summary and the run of a failure without a task', async () => {
    world.failing = [[group(1, { taskIds: [] })]];
    world.states = [{ pipelineId: id(301), state: 'SKIPPED', summaryMarkdown: '<b>Không tải được thư viện</b>' }];
    await open();
    await press(rows()[0]);
    expect(text()).toContain('<b>Không tải được thư viện</b>');
    expect(container.querySelector('a[target="_blank"]')?.getAttribute('href')).toContain('/actions/runs/7/attempts/1');
  });

  it('separates fixed failures and loads more on request', async () => {
    world.failing = [[group(1)], [group(2)]];
    world.fixed = [group(5, { fixedAt: '2026-12-31T08:00:00Z' })];
    await open();
    expect(text()).toContain('Đang lỗi (1+)');
    await press(button('Tải thêm'));
    expect(rows()).toHaveLength(2);
    await press(button('Đã khắc phục (1)'));
    expect(router.state.location.search).toBe('?state=fixed');
    expect(rows()).toHaveLength(1);
    expect(rows()[0].textContent).toContain('Failure 5');
  });

  it('keeps the rows when the AI states cannot be read, and retries', async () => {
    world.failing = [[group(1)]];
    world.states = new ApiError('down', 503);
    await open();
    expect(rows()[0].textContent).toContain('Chưa rõ');
    world.states = [{ pipelineId: id(301), state: 'READY' }];
    await press(button('Thử lại'));
    expect(rows()[0].textContent).toContain('AI đã phân tích');
  });

  it('says that nothing is failing', async () => {
    world.failing = [[]];
    await open();
    expect(text()).toContain('Không có lỗi nào đang xảy ra.');
  });

  it.each([['OWNER', true], ['ADMIN', true], ['MEMBER', false]])('with no repository offers a %s the connection: %s', async (role, offered) => {
    world.role = role;
    world.repositories = 0;
    world.failing = [[]];
    await open();
    expect(text()).toContain('Bảng này chưa kết nối kho mã nào.');
    expect(Boolean(container.querySelector(`a[href="/workspaces/${WS}/repositories"]`))).toBe(offered);
  });

  it('lets an owner change the settings', async () => {
    await open();
    await press(button('Tự động phân tích: Bật'));
    expect(text()).toContain('Hôm nay đã dùng 3/50.');
    await press(container.querySelector('dialog input[type="checkbox"]')!);
    await press(button('Lưu cài đặt'));
    expect(calls.filter((call) => call.method === 'PUT').map((call) => call.body)).toEqual([{ enabled: false, dailyLimit: 50, language: 'vi' }]);
    expect(text()).toContain('Tự động phân tích: Tắt');
  });

  it('explains that the operator has turned it off', async () => {
    world.settings = { ...world.settings, available: false };
    await open();
    await press(button('Tự động phân tích: Tắt'));
    expect(text()).toContain('Người vận hành đã tắt');
  });

  it('only shows the state to a member without the role', async () => {
    world.settings = { ...world.settings, canEdit: false };
    await open();
    expect(text()).toContain('Tự động phân tích: Bật');
    expect(button('Tự động phân tích: Bật')).toBeUndefined();
  });

  it('leads the old address of a detail to the task', async () => {
    await open(`?task=${T1}`);
    expect(router.state.location.pathname).toBe(`/boards/${BOARD}`);
    expect(router.state.location.search).toBe(`?task=${T1}&tab=ai`);
    expect(calls).toEqual([]);
  });

  it('shows nothing of a board that the person may not see', async () => {
    world.board = new ApiError('none', 404);
    await open();
    expect(text()).toContain('Không mở được bảng này');
    expect(rows()).toHaveLength(0);
  });
});
