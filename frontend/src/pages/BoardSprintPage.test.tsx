// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, Link, Route, RouterProvider, Routes, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { I18nProvider } from '../i18n/I18nProvider';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import { ApiError, type BacklogTaskItem, type BoardResponse, type SprintResponse } from '../types/board';
import BoardSprintPage from './BoardSprintPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const sync = vi.hoisted(() => ({ onMessage: undefined as undefined | ((message: unknown) => void) }));
vi.mock('../hooks/useBoardSync', () => ({
  useBoardSync: (options: { onMessage(message: unknown): void }) => {
    sync.onMessage = options.onMessage;
    return { status: 'connected', retry: () => undefined };
  },
}));
vi.mock('../components/board/TaskDetailModal', () => ({
  TaskDetailModal: ({ taskId, canEdit, boardTasks, columns, gitActivityRefreshVersion, labelCatalogRefreshVersion, onMoveTask, onClose }: {
    gitActivityRefreshVersion?: number; labelCatalogRefreshVersion?: number;
    taskId: string; canEdit: boolean; boardTasks: { id: string }[]; columns: { id: string }[];
    onMoveTask(id: string, column: string): Promise<void>; onClose(): void;
  }) => (
    <div role="dialog" data-git={gitActivityRefreshVersion} data-labels={labelCatalogRefreshVersion} data-can-edit={canEdit} data-tasks={boardTasks.map((task) => task.id).join()}>
      {taskId}
      <button type="button" onClick={() => void onMoveTask(taskId, columns[1].id)}>move</button>
      <button type="button" onClick={onClose}>close</button>
    </div>
  ),
}));

const NOW = new Date(2026, 11, 29, 10); // a Tuesday
const at = (month: number, day: number, hour = 9, year = 2026) => new Date(year, month - 1, day, hour).toISOString();
const COLUMNS = [['c-1', 'TODO'], ['c-2', 'DONE']].map(([id, statusCategory], position) => ({
  id, boardId: 'b-1', name: id, position, statusCategory, createdAt: '', updatedAt: '',
})) as BoardResponse['columns'];
const BOARD: BoardResponse = { id: 'b-1', workspaceId: 'w-1', name: 'Platform', description: null, archived: false, createdAt: '', updatedAt: '', columns: COLUMNS };

function makeTask(id: string, over: Partial<BacklogTaskItem> = {}): BacklogTaskItem {
  return {
    id, taskKey: id.toUpperCase(), columnId: 'c-1', columnName: 'c-1', statusCategory: 'TODO', title: `Title ${id}`, priority: 'MEDIUM', issueType: 'TASK',
    storyPoints: null, assigneeId: null, startDate: null, dueDate: null, sprintId: 's-1', backlogRank: null, labels: [], blockedByCount: 0, blocked: false,
    checklistCompleted: 0, checklistTotal: 0, attachmentCount: 0, createdAt: '', updatedAt: '', ...over,
  };
}
const TASKS = [
  makeTask('t-1', { statusCategory: 'IN_PROGRESS', startDate: at(12, 29), dueDate: at(12, 31, 18) }),
  makeTask('t-2', { statusCategory: 'DONE', startDate: at(12, 20), dueDate: at(12, 28) }),
  makeTask('t-3'),
  makeTask('t-4', { startDate: at(12, 30) }),
  makeTask('t-5', { startDate: at(3, 1, 9, 2027), dueDate: at(3, 2, 9, 2027) }),
];
function makeSprint(id: string, over: Partial<SprintResponse> = {}): SprintResponse {
  const tasks = over.tasks ?? [];
  return {
    id, boardId: 'b-1', name: `Sprint ${id}`, goal: null, status: 'PLANNED', startDate: null, endDate: null, startedAt: null, completedAt: null, createdBy: null,
    createdAt: '', updatedAt: '', totalTaskCount: tasks.length, doneTaskCount: tasks.filter((task) => task.statusCategory === 'DONE').length,
    totalStoryPoints: 0, doneStoryPoints: 0, tasks, ...over,
  };
}
/** As the API answers: a task of a sprint has no start, the schedule has it. */
const listed = (tasks: BacklogTaskItem[]) => tasks.map((task) => ({ ...task, startDate: undefined }));
const ACTIVE = makeSprint('s-1', { status: 'ACTIVE', goal: 'Ship the split', startDate: '2026-12-28', endDate: '2027-01-08', tasks: listed(TASKS) });
const SCHEDULE = {
  boardId: 'b-1', truncated: false, columns: [],
  tasks: TASKS.filter((task) => task.startDate || task.dueDate).map(({ id, startDate, dueDate }) => ({ id, startDate, dueDate })),
};
const PLANNED = makeSprint('s-2', { startDate: '2027-01-11', endDate: '2027-01-22', tasks: [makeTask('t-9')] });
const COMPLETED = makeSprint('s-0', { status: 'COMPLETED' });
const problem = (status: number, code: string) => new ApiError('refused', status, { code });

type Handler = (path: string, init: RequestInit) => unknown;
let handlers: Record<string, unknown>;
let calls: { path: string; init: RequestInit }[];
/** Stable like the real one: the page loads again when it changes. */
const request = ((path: string, init: RequestInit = {}) => {
  calls.push({ path, init });
  const key = `${init.method ?? 'GET'} ${path.replace('/api/v1', '').replace(/schedule\?.*/, 'schedule')}`;
  const handler = handlers[key];
  if (handler === undefined) return new Promise(() => undefined);
  try {
    return Promise.resolve(typeof handler === 'function' ? (handler as Handler)(path, init) : handler);
  } catch (reason) {
    return Promise.reject(reason);
  }
}) as ReturnType<typeof authModule.useAuth>['request'];
const change = (type: string, data = {}) => ({
  type, actorId: 'u-2', data: { taskId: 't-1', affectedColumnIds: [], changedFields: [], refresh: [], ...data },
}) as unknown as BoardMutationMessage;
const fail = (reason: unknown) => () => { throw reason; };
const count = (key: string) => calls.filter(({ path, init }) => `${init.method ?? 'GET'} ${path.replace('/api/v1', '')}` === key).length;

describe('BoardSprintPage', () => {
  let root: Root;
  let container: HTMLDivElement;
  let url = '';

  function Where() {
    const location = useLocation();
    url = location.pathname + location.search;
    return null;
  }
  const flush = (ms = 0) => act(async () => { await vi.advanceTimersByTimeAsync(ms); });
  let router: ReturnType<typeof createMemoryRouter>;
  // The data router of the app, because only that one can hold back Back and Forward.
  async function render(path = '/boards/b-1/sprint', locale: 'vi' | 'en' = 'vi') {
    router = createMemoryRouter([{
      path: '*',
      element: (
        <>
          <Where />
          <Link to="/my-tasks">my tasks</Link>
          <Routes><Route path="/boards/:boardId/sprint" element={<BoardSprintPage />} /><Route path="*" element={<p>elsewhere</p>} /></Routes>
        </>
      ),
    }], { initialEntries: ['/before', path, '/after'], initialIndex: 1 });
    await act(async () => root.render(
      <I18nProvider initialLocale={locale}>
        <RouterProvider router={router} />
      </I18nProvider>,
    ));
    await flush();
  }
  const text = () => container.textContent ?? '';
  const row = (id: string) => container.querySelector<HTMLElement>(`[data-schedule="${id}"]`)!;
  const button = (name: string, scope: ParentNode = container) => Array.from(scope.querySelectorAll('button'))
    .find((item) => (item.getAttribute('aria-label') ?? item.textContent) === name || item.textContent === name)!;
  const click = async (target: Element) => { await act(async () => target.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }))); await flush(); };
  const type = (input: HTMLInputElement | HTMLSelectElement, value: string) => act(async () => {
    const prototype = input instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    Object.getOwnPropertyDescriptor(prototype, 'value')!.set!.call(input, value);
    input.dispatchEvent(new Event(input instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
  });
  const select = (label: string) => container.querySelector<HTMLSelectElement>(`select[aria-label="${label}"]`)!;
  const inputs = () => Array.from(container.querySelectorAll<HTMLInputElement>('form input'));
  const submit = async () => { await act(async () => { container.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true })); }); await flush(); };
  const range = () => container.querySelector('[data-range]')?.textContent;
  const openEditor = async (id: string) => { await click(button(`Sửa ngày của ${id.toUpperCase()}`)); };

  beforeEach(() => {
    vi.useFakeTimers({ now: NOW });
    calls = [];
    handlers = {
      'GET /boards/b-1': BOARD,
      'GET /boards/b-1/sprints': [ACTIVE, PLANNED, COMPLETED],
      'GET /boards/b-1/schedule': SCHEDULE,
      'GET /boards/b-1/backlog': { items: [makeTask('t-7')] },
      'GET /tasks/t-1': { ...TASKS[0], boardId: 'b-1', archived: false, version: 4 },
    };
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1' }, ready: true, request, getValidAccessToken: async () => 'token', sessionGeneration: 1,
    } as unknown as ReturnType<typeof authModule.useAuth>);
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });
  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.restoreAllMocks();
    vi.useRealTimers();
  });

  it('shows the active sprint with its dates, goal and progress, one row per task', async () => {
    await render();
    expect(text()).toContain('Sprint s-1');
    expect(text()).toContain('28/12 – 08/01');
    expect(text()).toContain('Mục tiêu: Ship the split');
    expect(text()).toContain('1/5 việc hoàn tất');
    expect(container.querySelectorAll('[data-schedule]')).toHaveLength(5);
    expect(row('t-1').textContent).toContain('T-1');
    expect(row('t-1').textContent).toContain('Đang làm · 29/12 – 31/12');
    // 28 December opens the range, so the bar of 29 to 31 December takes columns 2 to 4.
    const bar = row('t-1').querySelector<HTMLElement>('[data-duration]')!;
    expect([bar.dataset.duration, bar.style.gridColumn]).toEqual(['3', '2 / 5']);
    expect(bar.className).toContain('--df-brand');
    expect(row('t-2').querySelector('[data-duration]')?.className).toContain('--success');
    expect(row('t-3').textContent).toContain('Cần làm · Chưa đặt hạn');
    expect(row('t-3').querySelector('[data-duration]')).toBeNull();
    expect(row('t-4').textContent).toContain('Bắt đầu 30/12 · Chưa đặt hạn');
    expect(row('t-5').textContent).toContain('Ngoài khoảng');
    expect(container.querySelectorAll('[data-today]')).toHaveLength(1);
    expect(container.querySelector('[data-today]')?.textContent).toBe('T329');
    expect(row('t-1').querySelectorAll('[data-weekend]')).toHaveLength(4);
    expect(calls.map(({ path }) => path.replace('/api/v1/boards/b-1', ''))).toEqual(['', '/sprints', '/schedule?from=2026-06-30&to=2027-06-01']);
  });

  it('shows 7, 15 or 30 days and moves back, forward and to today', async () => {
    await render();
    expect(range()).toBe('28/12 – 11/01');
    await click(button('7 ngày'));
    expect(button('7 ngày').getAttribute('aria-pressed')).toBe('true');
    expect(range()).toBe('28/12 – 03/01');
    await click(button('30 ngày'));
    expect(range()).toBe('28/12 – 26/01');
    await click(button('Tiến 7 ngày'));
    expect(range()).toBe('04/01 – 02/02');
    await click(button('Lùi 7 ngày'));
    await click(button('Lùi 7 ngày'));
    expect(range()).toBe('21/12 – 19/01');
    await click(button('Hôm nay'));
    expect(range()).toBe('29/12 – 27/01');
  });

  it('filters by status and says when nothing matches', async () => {
    await render();
    const filter = select('Lọc trạng thái');
    expect(Array.from(filter.options).map((option) => option.textContent)).toEqual([
      'Tất cả trạng thái', 'Cần làm (3)', 'Đang làm (1)', 'Chờ duyệt (0)', 'Hoàn thành (1)',
    ]);
    await type(filter, 'DONE');
    expect(Array.from(container.querySelectorAll<HTMLElement>('[data-schedule]')).map((item) => item.dataset.schedule)).toEqual(['t-2']);
    await type(filter, 'IN_REVIEW');
    expect(text()).toContain('Không có công việc phù hợp.');
  });

  it('opens another sprint from the list and keeps it in the address', async () => {
    await render();
    await type(select('Chọn sprint'), 's-2');
    await flush();
    expect(url).toBe('/boards/b-1/sprint?sprint=s-2');
    expect(text()).toContain('Chưa bắt đầu');
    expect(range()).toBe('11/01 – 25/01');
    expect(row('t-9')).not.toBeNull();
  });

  it('opens the next planned sprint when none is active', async () => {
    handlers['GET /boards/b-1/sprints'] = [PLANNED, COMPLETED];
    await render();
    expect(text()).toContain('11/01 – 22/01');
  });

  it('links to sprint planning without a sprint, and offers completed ones', async () => {
    handlers['GET /boards/b-1/sprints'] = [];
    await render();
    expect(text()).toContain('Chưa có sprint');
    expect(container.querySelector('a[href="/boards/b-1/backlog"]')?.textContent).toBe('Lập kế hoạch sprint');
    expect(select('Chọn sprint')).toBeNull();

    handlers['GET /boards/b-1/sprints'] = [COMPLETED];
    act(() => root.unmount());
    root = createRoot(container);
    await render();
    expect(text()).toContain('Không có sprint đang chạy hoặc sắp tới');
    await type(select('Chọn sprint'), 's-0');
    await flush();
    expect(text()).toContain('Sprint này chưa có công việc.');
  });

  it('reads the version when the editor opens and saves with it', async () => {
    const patch = vi.fn((_path: string, init: RequestInit) => ({ ...TASKS[0], version: 5, ...JSON.parse(String(init.body)) }));
    handlers['PATCH /tasks/t-1/schedule'] = patch;
    await render();
    await openEditor('t-1');
    expect(inputs().map((input) => input.value)).toEqual(['2026-12-29T09:00', '2026-12-31T18:00']);
    expect(document.activeElement).toBe(inputs()[0]);
    await type(inputs()[1], '2027-01-02T18:00');
    await submit();
    const init = patch.mock.calls[0][1];
    expect(init.headers).toEqual({ 'If-Match': '"task-t-1-v4"' });
    expect(JSON.parse(String(init.body))).toEqual({ startDate: at(12, 29), dueDate: at(1, 2, 18, 2027) });
    expect(container.querySelector('form')).toBeNull();
    expect(text()).toContain('Đã cập nhật ngày của T-1.');
    expect(row('t-1').textContent).toContain('29/12 – 02/01');
    expect(document.activeElement).toBe(button('Sửa ngày của T-1'));
  });

  it('refuses a start after the deadline without a request', async () => {
    await render();
    await openEditor('t-1');
    await type(inputs()[0], '2027-01-05T09:00');
    await submit();
    expect(container.querySelector('form [role="alert"]')).not.toBeNull();
    expect(calls.some(({ init }) => init.method === 'PATCH')).toBe(false);
  });

  it('keeps the typed dates after a conflict, shows the current ones and saves with the new version', async () => {
    let version = 4;
    handlers['GET /tasks/t-1'] = () => ({ ...TASKS[0], version, dueDate: version === 4 ? TASKS[0].dueDate : at(1, 4, 12, 2027) });
    const headers: unknown[] = [];
    handlers['PATCH /tasks/t-1/schedule'] = (_path: string, init: RequestInit) => {
      headers.push(init.headers);
      if (version === 4) { version = 7; throw problem(412, 'TASK_CHANGED'); }
      return { ...TASKS[0], ...JSON.parse(String(init.body)) };
    };
    await render();
    await openEditor('t-1');
    await type(inputs()[0], '2026-12-30T08:00');
    await submit();
    // The start was typed and stays; the deadline was not and follows the server.
    expect(inputs().map((input) => input.value)).toEqual(['2026-12-30T08:00', '2027-01-04T12:00']);
    expect(container.querySelector('form [role="alert"]')?.textContent).toContain('Ngày bạn nhập vẫn được giữ; bấm Lưu');
    await submit();
    expect(headers).toEqual([{ 'If-Match': '"task-t-1-v4"' }, { 'If-Match': '"task-t-1-v7"' }]);
    expect(container.querySelector('form')).toBeNull();
  });

  it('says so when the dates changed between the list and the editor', async () => {
    let answer: (value: unknown) => void = () => undefined;
    handlers['GET /tasks/t-1'] = () => new Promise((resolve) => { answer = resolve; });
    handlers['PATCH /tasks/t-1/schedule'] = (_path: string, init: RequestInit) => ({ ...TASKS[0], ...JSON.parse(String(init.body)) });
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    await submit();
    expect(calls.some(({ init }) => init.method === 'PATCH')).toBe(false);
    answer({ ...TASKS[0], version: 9, dueDate: at(1, 4, 12, 2027) });
    await flush();
    expect(inputs()[1].value).toBe('2027-01-02T18:00');
    expect(container.querySelector('form [role="alert"]')?.textContent).toContain('Ngày bạn nhập vẫn được giữ; bấm Lưu');
    await submit();
    expect(calls.find(({ init }) => init.method === 'PATCH')?.init.headers).toEqual({ 'If-Match': '"task-t-1-v9"' });
  });

  const COMPLETED_NOW = { ...ACTIVE, status: 'COMPLETED' as const, tasks: [] };
  it.each<[string, () => void, string]>([
    ['the sprint is completed and its task goes to the backlog', () => { handlers['GET /boards/b-1/sprints'] = [PLANNED, COMPLETED_NOW]; }, 'không còn trong sprint này'],
    ['another sprint starts', () => { handlers['GET /boards/b-1/sprints'] = [{ ...PLANNED, status: 'ACTIVE' }, { ...ACTIVE, status: 'PLANNED' }]; }, 'Sprint s-1'],
    ['the sprint is deleted', () => { handlers['GET /boards/b-1/sprints'] = [PLANNED]; }, 'Sprint s-1'],
    ['the last sprint is deleted', () => { handlers['GET /boards/b-1/sprints'] = []; }, 'Sprint s-1'],
    ['the task moves to another sprint', () => { handlers['GET /boards/b-1/sprints'] = [{ ...ACTIVE, tasks: ACTIVE.tasks.slice(1) }, { ...PLANNED, tasks: ACTIVE.tasks.slice(0, 1) }]; }, 'không còn trong sprint này'],
    ['the reload fails', () => { handlers['GET /boards/b-1/sprints'] = fail(problem(500, 'X')); }, 'Dữ liệu bên dưới có thể đã cũ'],
    ['access is lost', () => { handlers['GET /boards/b-1/sprints'] = fail(problem(403, 'X')); }, 'Hiện chưa lưu được'],
    ['the board is archived', () => { handlers['GET /boards/b-1'] = { ...BOARD, archived: true }; }, 'Hiện chưa lưu được'],
  ])('keeps typed dates when %s', async (_name, happen, message) => {
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    const field = inputs()[1];
    happen();
    act(() => { sync.onMessage?.(change('BOARD_UPDATED')); });
    await flush(3_000);
    expect(count('GET /boards/b-1/sprints')).toBeGreaterThan(1);
    // The same field, not a new one with the same text.
    expect(inputs()[1]).toBe(field);
    expect(field.value).toBe('2027-01-02T18:00');
    expect(text()).toContain(message);
    await click(button('Hủy'));
    expect(container.querySelector('form')).toBeNull();
  });

  it('saves typed dates after the task left the sprint', async () => {
    const patch = vi.fn<Handler>((_path, init) => ({ ...TASKS[0], version: 5, ...JSON.parse(String(init.body)) }));
    handlers['PATCH /tasks/t-1/schedule'] = patch;
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    handlers['GET /boards/b-1/sprints'] = [PLANNED, COMPLETED_NOW];
    act(() => { sync.onMessage?.(change('SPRINT_UPDATED')); });
    await flush(3_000);
    await submit();
    expect(patch).toHaveBeenCalledTimes(1);
    expect(text()).toContain('Đã cập nhật ngày của T-1.');
    expect(row('t-1')).toBeNull();
  });

  it('keeps typed dates when the board is deleted, and leaves at once without any', async () => {
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    handlers['GET /boards/b-1'] = fail(problem(404, 'X'));
    handlers['GET /boards/b-1/sprints'] = fail(problem(404, 'X'));
    act(() => { sync.onMessage?.(change('BOARD_DELETED')); });
    await flush(3_000);
    expect(url).toBe('/boards/b-1/sprint');
    expect(inputs()[1].value).toBe('2027-01-02T18:00');
    await click(button('Hủy'));
    expect(text()).toContain('Không mở được sprint này');
  });

  it('asks before the browser leaves with typed dates', async () => {
    await render();
    await openEditor('t-1');
    const leave = () => { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented; };
    expect(leave()).toBe(false);
    await type(inputs()[1], '2027-01-02T18:00');
    expect(leave()).toBe(true);
  });

  describe('leaving inside the app', () => {
    const question = () => container.querySelector('[role="alertdialog"]');
    const myTasks = () => Array.from(container.querySelectorAll('a')).find((link) => link.textContent === 'my tasks')!;
    const ways: [string, string, () => Promise<void>][] = [
      ['a link', '/my-tasks', () => click(myTasks())],
      ['Back', '/before', async () => { await act(async () => { await router.navigate(-1); }); await flush(); }],
      ['Forward', '/after', async () => { await act(async () => { await router.navigate(1); }); await flush(); }],
    ];
    beforeEach(() => {
      HTMLDialogElement.prototype.showModal = function showModal() { this.open = true; };
      HTMLDialogElement.prototype.close = function close() { this.open = false; };
    });

    it.each(ways)('asks before %s drops typed dates', async (_way, target, leave) => {
      await render();
      await openEditor('t-1');
      await type(inputs()[1], '2027-01-02T18:00');
      await leave();
      expect(url).toBe('/boards/b-1/sprint');
      expect(question()?.textContent).toContain('Bỏ nội dung chưa lưu?');
      await click(button('Tiếp tục sửa'));
      expect(question()).toBeNull();
      expect(url).toBe('/boards/b-1/sprint');
      expect(inputs()[1].value).toBe('2027-01-02T18:00');

      await leave();
      await click(button('Bỏ thay đổi'));
      expect(url).toBe(target);
    });

    it.each(ways)('lets %s go without typed dates', async (_way, target, leave) => {
      await render();
      await openEditor('t-1');
      await leave();
      expect(question()).toBeNull();
      expect(url).toBe(target);
    });

    it('goes on by itself when a save finishes under the question', async () => {
      let answer: (value: unknown) => void = () => undefined;
      handlers['PATCH /tasks/t-1/schedule'] = () => new Promise((resolve) => { answer = resolve; });
      await render();
      await openEditor('t-1');
      await type(inputs()[1], '2027-01-02T18:00');
      await submit();
      await click(myTasks());
      expect(question()).not.toBeNull();
      await act(async () => { answer({ ...TASKS[0], version: 5 }); });
      await flush();
      expect(url).toBe('/my-tasks');
    });

    it('does not open a task over typed dates, whose guard would replace this one', async () => {
      await render();
      await openEditor('t-1');
      await type(inputs()[1], '2027-01-02T18:00');
      await click(row('t-1').querySelector('button[aria-haspopup="dialog"]')!);
      expect(container.querySelector('[role="dialog"]')).toBeNull();
      expect(container.querySelector('form [role="alert"]')?.textContent).toBeTruthy();
      await click(button('Hủy'));
      await click(row('t-1').querySelector('button[aria-haspopup="dialog"]')!);
      expect(container.querySelector('[role="dialog"]')).not.toBeNull();
    });
  });

  it.each([[false, '2027-01-04T12:00'], [true, '2027-01-02T18:00']])('follows a new deadline of the row while the form is open (typed: %s)', async (typed, value) => {
    await render();
    await openEditor('t-1');
    if (typed) await type(inputs()[1], '2027-01-02T18:00');
    const dueDate = at(1, 4, 12, 2027);
    handlers['GET /tasks/t-1'] = { ...TASKS[0], version: 6, dueDate };
    handlers['GET /boards/b-1/sprints'] = [{ ...ACTIVE, tasks: ACTIVE.tasks.map((task) => (task.id === 't-1' ? { ...task, dueDate } : task)) }];
    act(() => { sync.onMessage?.(change('CARD_UPDATED')); });
    await flush(6_000);
    expect(inputs()[1].value).toBe(value);
    expect(container.querySelector('form [role="alert"]')?.textContent).toContain(typed ? 'bấm Lưu để ghi đè' : 'vừa được thay đổi');
    expect(count('GET /tasks/t-1')).toBe(2);
  });

  it('passes Git and label changes on to the open task', async () => {
    await render();
    await click(button('Title t-1'));
    await flush();
    const dialog = () => container.querySelector<HTMLElement>('[role="dialog"]')!.dataset;
    expect([dialog().git, dialog().labels]).toEqual(['0', '0']);
    act(() => { sync.onMessage?.(change('CARD_UPDATED', { changedFields: ['gitActivity'] })); });
    expect([dialog().git, dialog().labels]).toEqual(['1', '0']);
    act(() => { sync.onMessage?.(change('CARD_UPDATED', { taskId: 't-2', changedFields: ['gitActivity'] })); });
    act(() => { sync.onMessage?.(change('LABEL_CATALOG_CHANGED', { taskId: null })); });
    expect([dialog().git, dialog().labels]).toEqual(['1', '1']);
  });

  it.each([[0, 'Ngày bắt đầu không hợp lệ.'], [1, 'Hạn hoàn thành không hợp lệ.']])('refuses a half-typed date instead of deleting the date (%i)', async (index, message) => {
    await render();
    await openEditor('t-1');
    await type(inputs()[index], '');
    Object.defineProperty(inputs()[index], 'validity', { value: { badInput: true } });
    await submit();
    expect(container.querySelector('form [role="alert"]')?.textContent).toBe(message);
    expect(calls.some(({ init }) => init.method === 'PATCH')).toBe(false);
  });

  it('ignores a late answer for a task whose editor was closed', async () => {
    let answer: (value: unknown) => void = () => undefined;
    handlers['GET /tasks/t-1'] = () => new Promise((resolve) => { answer = resolve; });
    handlers['GET /tasks/t-3'] = { ...TASKS[2], version: 1 };
    await render();
    await openEditor('t-1');
    await openEditor('t-3');
    await type(inputs()[0], '2027-01-03T08:00');
    answer({ ...TASKS[0], version: 9, startDate: at(1, 9, 12, 2027) });
    await flush();
    expect(container.querySelector('form')?.closest('[data-schedule]')).toBe(row('t-3'));
    expect(inputs().map((input) => input.value)).toEqual(['2027-01-03T08:00', '']);
    expect(container.querySelector('form [role="alert"]')).toBeNull();
  });

  it('keeps the typed dates when saving fails, and does not leave them for another task or sprint', async () => {
    handlers['PATCH /tasks/t-1/schedule'] = fail(problem(500, 'X'));
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    await submit();
    expect(inputs()[1].value).toBe('2027-01-02T18:00');
    await openEditor('t-3');
    expect(container.querySelectorAll('form')).toHaveLength(1);
    expect(container.querySelector('form')?.closest('[data-schedule]')).toBe(row('t-1'));
    expect(text()).toContain('Hãy lưu hoặc hủy thay đổi này trước.');
    await type(select('Chọn sprint'), 's-2');
    expect(url).toBe('/boards/b-1/sprint');
    // The status filter cannot hide it either.
    await type(select('Lọc trạng thái'), 'DONE');
    expect(inputs()[1].value).toBe('2027-01-02T18:00');
    await click(button('Hủy'));
    expect(container.querySelector('form')).toBeNull();
  });

  it('offers to read the task again when its version cannot be read', async () => {
    const good = handlers['GET /tasks/t-1'];
    handlers['GET /tasks/t-1'] = fail(problem(500, 'X'));
    await render();
    await openEditor('t-1');
    await type(inputs()[1], '2027-01-02T18:00');
    expect(button('Lưu').disabled).toBe(true);
    handlers['GET /tasks/t-1'] = good;
    await click(button('Thử lại', container.querySelector('form')!));
    expect(button('Lưu').disabled).toBe(false);
    expect(inputs()[1].value).toBe('2027-01-02T18:00');
  });

  it('opens the task over the sprint with the tasks of the board and returns the focus', async () => {
    await render();
    const title = button('Title t-1');
    await click(title);
    await flush();
    const dialog = container.querySelector<HTMLElement>('[role="dialog"]')!;
    expect(dialog.textContent).toContain('t-1');
    expect(dialog.dataset.canEdit).toBe('true');
    expect(dialog.dataset.tasks).toBe('t-1,t-2,t-3,t-4,t-5,t-9,t-7');
    handlers['GET /columns/c-2/tasks?page=0&size=100'] = { items: [], totalElements: 3, totalPages: 1 };
    const move = vi.fn<Handler>(() => ({}));
    handlers['PATCH /tasks/t-1/move'] = move;
    await click(button('move'));
    expect(JSON.parse(String(move.mock.calls[0][1].body))).toEqual({ columnId: 'c-2', position: 3 });
    await click(button('close'));
    await flush(50);
    expect(container.querySelector('[role="dialog"]')).toBeNull();
    expect(document.activeElement).toBe(title);
  });

  it('draws no bar while the start of a task is unknown, and recovers with its own button', async () => {
    handlers['GET /boards/b-1/schedule'] = fail(problem(500, 'X'));
    await render();
    expect(text()).toContain('Không tải được ngày bắt đầu');
    expect(container.querySelector('[data-duration]')).toBeNull();
    expect(row('t-1').textContent).toContain('Đang làm · Hạn 31/12');
    expect(row('t-1').textContent).toContain('Chưa đọc được ngày bắt đầu');
    // The editor reads the start itself, and that is not a change by someone else.
    await openEditor('t-1');
    expect(inputs()[0].value).toBe('2026-12-29T09:00');
    expect(container.querySelector('form [role="alert"]')).toBeNull();
    handlers['GET /boards/b-1/schedule'] = { ...SCHEDULE, truncated: true };
    await click(button('Thử lại'));
    expect(row('t-1').querySelector<HTMLElement>('[data-duration]')?.dataset.duration).toBe('3');
    expect(text()).toContain('chỉ đọc được một phần ngày bắt đầu');
  });

  it('asks for the schedule again only when the range reaches another month', async () => {
    await render();
    await click(button('Tiến 7 ngày'));
    await click(button('Tiến 7 ngày'));
    expect(calls.filter(({ path }) => path.includes('/schedule')).map(({ path }) => path.split('?')[1])).toEqual([
      'from=2026-06-30&to=2027-06-01', 'from=2026-07-31&to=2027-07-01',
    ]);
  });

  it('is read-only on an archived board', async () => {
    handlers['GET /boards/b-1'] = { ...BOARD, archived: true };
    await render();
    expect(text()).toContain('Đã lưu trữ · Chỉ xem');
    expect(text()).not.toContain('Sửa ngày');
    expect(row('t-1')).not.toBeNull();
  });

  it('keeps the sprint when only the board fails, and recovers with its own button', async () => {
    handlers['GET /boards/b-1'] = fail(problem(500, 'X'));
    await render();
    expect(row('t-1')).not.toBeNull();
    expect(text()).toContain('chưa sửa được ngày');
    expect(button('Sửa ngày của T-1')).toBeUndefined();
    handlers['GET /boards/b-1'] = BOARD;
    await click(button('Thử lại'));
    expect(button('Sửa ngày của T-1')).toBeDefined();
    expect(count('GET /boards/b-1/sprints')).toBe(1);
  });

  it('offers a retry when the sprints fail, and waits after a rate limit', async () => {
    handlers['GET /boards/b-1/sprints'] = fail(problem(500, 'X'));
    await render();
    expect(text()).toContain('Không tải được sprint');
    handlers['GET /boards/b-1/sprints'] = fail(new ApiError('slow', 429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 7 }));
    await click(button('Thử lại'));
    const waiting = Array.from(container.querySelectorAll('button')).find((item) => item.textContent?.includes('Thử lại sau'))!;
    expect(waiting.disabled).toBe(true);
    handlers['GET /boards/b-1/sprints'] = [ACTIVE];
    await flush(8_000);
    await click(button('Thử lại'));
    expect(row('t-1')).not.toBeNull();
  });

  it('says that the board cannot be opened without permission', async () => {
    handlers['GET /boards/b-1'] = fail(problem(403, 'WORKSPACE_ACCESS_DENIED'));
    handlers['GET /boards/b-1/sprints'] = fail(problem(403, 'WORKSPACE_ACCESS_DENIED'));
    await render();
    expect(text()).toContain('bạn không có quyền xem');
    expect(container.querySelector('a[href="/boards"]')).not.toBeNull();
    expect(text()).not.toContain('Thử lại');
  });

  it('answers a burst of changes with one reload and keeps the rows while it runs', async () => {
    await render();
    act(() => { for (let i = 0; i < 20; i += 1) sync.onMessage?.(change('CARD_UPDATED')); });
    delete handlers['GET /boards/b-1/sprints'];
    await flush(5_000);
    expect(count('GET /boards/b-1/sprints')).toBe(2);
    expect(count('GET /boards/b-1')).toBe(1);
    expect(row('t-1')).not.toBeNull();
    act(() => sync.onMessage?.(change('CARD_LABELS_CHANGED')));
    await flush(5_000);
    expect(count('GET /boards/b-1/sprints')).toBe(2);
    act(() => sync.onMessage?.(change('BOARD_DELETED')));
    expect(url).toBe('/boards');
  });

  it('cancels its requests on leaving', async () => {
    handlers = {};
    await render();
    act(() => root.unmount());
    expect(calls.map(({ init }) => init.signal?.aborted)).toEqual([true, true]);
    root = createRoot(container);
  });

  it('stays readable offline, without editing, and reloads afterwards', async () => {
    await render();
    const online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    await act(async () => window.dispatchEvent(new Event('offline')));
    expect(text()).toContain('Mất kết nối mạng');
    expect(row('t-1')).not.toBeNull();
    expect(button('Sửa ngày của T-1').disabled).toBe(true);
    online.mockReturnValue(true);
    await act(async () => window.dispatchEvent(new Event('online')));
    await flush(3_000);
    expect(count('GET /boards/b-1/sprints')).toBe(2);
    expect(button('Sửa ngày của T-1').disabled).toBe(false);
  });

  it('is available in English', async () => {
    await render('/boards/b-1/sprint', 'en');
    for (const part of ['Planning', '1/5 tasks completed', 'Goal: Ship the split', 'No deadline', 'Edit dates', 'Outside range', 'All statuses']) expect(text()).toContain(part);
    expect(container.querySelector('[data-today]')?.textContent).toBe('Tue29');
  });
});
