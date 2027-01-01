// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, MemoryRouter, RouterProvider } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest, ApiRequestInit } from '../../api/boardApi';
import { I18nProvider } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import { PlanTasksModal } from './PlanTasksModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const PLANS = '/api/v1/ai/plans';

const tasksPlan = {
  kind: 'TASKS', similar: [], questions: [],
  tasks: [
    { title: 'Tích hợp VNPay', description: 'Gọi API', priority: 'HIGH', checklist: ['Đăng ký sandbox', 'Ký dữ liệu'] },
    { title: 'Viết test', description: null, priority: null, checklist: [] },
  ],
};
const similarPlan = {
  kind: 'SIMILAR', questions: [], tasks: [],
  similar: [{ id: 't9', key: 'DF-9', title: 'Thanh toán VNPay', boardId: 'b2', boardName: 'Web', status: 'IN_PROGRESS' }],
};
const questionsPlan = { kind: 'QUESTIONS', similar: [], tasks: [], questions: ['Phần nào chậm?', 'Cho ai?'] };
const created = { replayed: false, tasks: [{ id: 'n1', key: 'DF-20', title: 'Tích hợp VNPay' }] };

const column = (id: string, statusCategory: string, position: number) => ({ id, name: id, statusCategory, position });
const problem = (status: number, code: string, retryAfterSeconds?: number) =>
  new ApiError('raw server message', status, { status, code, retryAfterSeconds });
const timeout = () => new ApiError('timed out', 0, undefined, true);

describe('PlanTasksModal', () => {
  let container: HTMLDivElement;
  let root: Root;
  let calls: { method: string; path: string; body?: Record<string, any>; signal?: AbortSignal | null }[]; // eslint-disable-line @typescript-eslint/no-explicit-any
  let plans: unknown[];
  let creates: unknown[];
  const onClose = vi.fn();
  const onCreated = vi.fn();

  /** The last reply of a queue repeats; a function is a promise the test controls. */
  const next = (queue: unknown[]) => (queue.length > 1 ? queue.shift() : queue[0]);

  const request: ApiRequest = (<T,>(path: string, init: ApiRequestInit = {}) => {
    const method = init.method ?? 'GET';
    calls.push({ method, path, body: init.body ? JSON.parse(init.body as string) : undefined, signal: init.signal });
    let reply: unknown;
    if (path === PLANS) reply = next(plans);
    else if (path.endsWith('/planned-tasks')) reply = next(creates);
    else if (path.includes('/members')) reply = { items: [{ userId: 'u1', fullName: 'An', avatarUrl: null }], totalPages: 1 };
    else if (path.includes('/workspaces/ws/boards')) reply = { items: [{ id: 'b1', name: 'Web' }, { id: 'b2', name: 'App' }] };
    else if (path.endsWith('/columns')) {
      const board = path.split('/')[4];
      reply = [column(`${board}-doing`, 'IN_PROGRESS', 0), column(`${board}-todo`, 'TODO', 1)];
    } else if (path.endsWith('/sprints')) {
      reply = [{ id: 's1', name: 'Sprint 1', status: 'ACTIVE' }, { id: 's0', name: 'Cũ', status: 'COMPLETED' }];
    } else throw new Error(`Unexpected ${path}`);
    if (reply instanceof Error) return Promise.reject(reply);
    if (typeof reply === 'function') return (reply as () => Promise<T>)();
    return Promise.resolve(reply as T);
  }) as ApiRequest;

  beforeEach(() => {
    calls = [];
    plans = [tasksPlan];
    creates = [created];
    onClose.mockReset();
    onCreated.mockReset();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
  });

  const render = async (props: { boardId?: string; initialRequest?: string; taskId?: string } = { boardId: 'b1', initialRequest: 'Thanh toán VNPay' }) => {
    await act(async () => {
      root.render(
        <I18nProvider initialLocale="vi">
          <MemoryRouter>
            <PlanTasksModal request={request} workspaceId="ws" onClose={onClose} onCreated={onCreated} {...props} />
          </MemoryRouter>
        </I18nProvider>,
      );
    });
  };

  const text = () => container.textContent ?? '';
  const button = (label: string) => Array.from(container.querySelectorAll('button')).find((item) => item.textContent === label);
  const click = async (element: Element | string) => {
    const target = typeof element === 'string' ? button(element) : element;
    if (!target) throw new Error(`No ${String(element)} in: ${text()}`);
    await act(async () => { (target as HTMLElement).click(); });
  };
  const byLabel = <T extends HTMLElement = HTMLInputElement>(label: string) => container.querySelector<T>(`[aria-label="${label}"]`)!;
  const type = async (element: HTMLElement, value: string) => {
    const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype
      : element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
    await act(async () => {
      Object.getOwnPropertyDescriptor(proto, 'value')!.set!.call(element, value);
      element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
    });
  };
  const posts = (path: string) => calls.filter((call) => call.method === 'POST' && call.path.endsWith(path));
  const createCalls = () => posts('/planned-tasks');
  const review = async (props?: { boardId?: string; initialRequest?: string }) => {
    await render(props);
    await click('Lập kế hoạch');
  };
  const frozen = () => container.querySelector('fieldset')!.disabled;

  it('sends nothing before a click', async () => {
    await render();
    expect(calls).toEqual([]);

    await click('Lập kế hoạch');
    expect(posts(PLANS)[0].body).toEqual({
      workspaceId: 'ws', boardId: 'b1', request: 'Thanh toán VNPay', answers: [], ignoreSimilar: false, language: 'vi',
    });
  });

  it('says when only part of a large workspace was searched', async () => {
    plans = [{ ...tasksPlan, partialSearch: true }];
    await render();
    await click('Lập kế hoạch');
    expect(text()).toContain('Workspace có nhiều thẻ nên chỉ tìm thẻ giống trong một phần danh sách.');

    await act(async () => { root.unmount(); });
    root = createRoot(container);
    plans = [tasksPlan];
    await render();
    await click('Lập kế hoạch');
    expect(text()).not.toContain('Workspace có nhiều thẻ nên chỉ tìm thẻ giống trong một phần danh sách.');
  });

  it('sends the task that is being split', async () => {
    await render({ boardId: 'b1', initialRequest: 'Chia thẻ T-002 thành các thẻ nhỏ hơn', taskId: 't1' });
    await click('Lập kế hoạch');
    expect(posts(PLANS)[0].body).toMatchObject({ taskId: 't1' });
  });

  it('names the missing, archived or unreadable task and keeps the text', async () => {
    plans = [problem(404, 'TASK_NOT_FOUND')];
    await render({ boardId: 'b1', initialRequest: 'Chia thẻ T-002 thành các thẻ nhỏ hơn', taskId: 't1' });
    await click('Lập kế hoạch');
    expect(text()).toContain('Không tìm thấy thẻ này.');

    plans = [problem(409, 'TASK_ARCHIVED')];
    await click('Lập kế hoạch');
    expect(text()).toContain('Thẻ này đã được lưu trữ.');

    plans = [problem(503, 'PROJECT_DATA_UNAVAILABLE')];
    await click('Lập kế hoạch');
    expect(text()).toContain('Chưa đọc được nội dung của thẻ.');
    expect(container.querySelector('textarea')!.value).toBe('Chia thẻ T-002 thành các thẻ nhỏ hơn');
  });

  it('shows similar tasks, closes when one is followed, and plans anyway on demand', async () => {
    plans = [similarPlan, tasksPlan];
    await review();
    expect(text()).toContain('Đã có thẻ giống');
    const link = container.querySelector<HTMLAnchorElement>('a')!;
    expect(link.getAttribute('href')).toBe('/boards/b2?task=t9');

    await click('Vẫn lập kế hoạch');
    expect(posts(PLANS)[1].body!.ignoreSimilar).toBe(true);
    expect(container.querySelectorAll('[data-testid="plan-task"]')).toHaveLength(2);
  });

  it('closes the modal when a similar task is opened', async () => {
    plans = [similarPlan];
    await review();
    await click(container.querySelector('a')!);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('asks the questions and sends only the answered ones', async () => {
    plans = [questionsPlan, tasksPlan];
    await review();
    expect(button('Tiếp tục')!.disabled).toBe(true);

    const answers = container.querySelectorAll<HTMLInputElement>('input');
    await type(answers[1], ' Khách hàng ');
    await click('Tiếp tục');
    expect(posts(PLANS)[1].body!.answers).toEqual([{ question: 'Cho ai?', answer: 'Khách hàng' }]);
    expect(container.querySelectorAll('[data-testid="plan-task"]')).toHaveLength(2);
  });

  it('creates only the ticked tasks, with their checklist as items, and links to them', async () => {
    await review();
    await click(byLabel('Tạo việc 2'));
    await type(byLabel<HTMLSelectElement>('Người phụ trách của việc 1'), 'u1');
    await type(byLabel('Hạn của việc 1'), '2027-02-03');
    await type(byLabel<HTMLSelectElement>('Sprint của việc 1'), 's1');
    await click(byLabel('Chi tiết của việc 1'));
    await type(byLabel<HTMLTextAreaElement>('Danh sách việc nhỏ (mỗi dòng một mục) của việc 1'), 'Một\n\n  Hai  ');
    await click('Tạo 1 thẻ');

    expect(createCalls()[0].path).toBe('/api/v1/boards/b1/planned-tasks');
    expect(createCalls()[0].body).toEqual({
      planId: expect.stringMatching(/^[0-9a-f-]{36}$/),
      columnId: 'b1-todo',
      proposed: 2,
      edited: 1,
      tasks: [{
        title: 'Tích hợp VNPay', description: 'Gọi API', priority: 'HIGH', assigneeId: 'u1',
        dueDate: new Date('2027-02-03T23:59').toISOString(), sprintId: 's1', storyPoints: null, checklist: ['Một', 'Hai'],
      }],
    });
    expect(onCreated).toHaveBeenCalledWith(created.tasks);
    expect(container.querySelector('a')!.getAttribute('href')).toBe('/boards/b1?task=n1');
    expect(text()).not.toContain('Cũ');
  });

  it('shows the request above the review and keeps a pasted title on one line', async () => {
    await review({ initialRequest: 'Thanh toán bằng ví' });
    expect(text()).toContain('Yêu cầu của bạnThanh toán bằng ví');
    const title = byLabel<HTMLTextAreaElement>('Tên việc của việc 1');
    await type(title, 'Tích hợp\nví');
    expect(title.value).toBe('Tích hợp ví');
  });

  it('cannot create with nothing ticked', async () => {
    await review();
    await click(byLabel('Tạo việc 1'));
    await click(byLabel('Tạo việc 2'));
    expect(button('Tạo 0 thẻ')!.disabled).toBe(true);
  });

  it('uses the first board and its TODO column, and drops the sprint when the board changes', async () => {
    await review({ initialRequest: 'VNPay' });
    expect(posts(PLANS)[0].body!.boardId).toBeNull();
    const [board, columnSelect] = Array.from(container.querySelectorAll('select'));
    expect([board.value, columnSelect.value]).toEqual(['b1', 'b1-todo']);
    await type(byLabel<HTMLSelectElement>('Sprint của việc 1'), 's1');
    await type(byLabel<HTMLSelectElement>('Người phụ trách của việc 1'), 'u1');

    await type(board, 'b2');
    await click('Tạo 2 thẻ');
    expect(createCalls()[0].path).toBe('/api/v1/boards/b2/planned-tasks');
    expect(createCalls()[0].body!.columnId).toBe('b2-todo');
    expect(createCalls()[0].body!.tasks[0]).toMatchObject({ sprintId: null, assigneeId: 'u1' });
  });

  it('locks the content after a timeout and retries the same plan, also past a limit', async () => {
    creates = [timeout(), problem(429, 'RATE_LIMIT_EXCEEDED', 0), created];
    await review();
    await click('Tạo 2 thẻ');
    expect(frozen()).toBe(true);
    expect(text()).toContain('không tạo trùng');

    await click('Thử lại');
    expect(frozen()).toBe(true);
    expect(createCalls()[1].body).toEqual(createCalls()[0].body);
  });

  it('gets the tasks of an unchanged retry, and asks before closing while the outcome is unknown', async () => {
    creates = [timeout(), { ...created, replayed: true }];
    await review();
    await click('Tạo 2 thẻ');
    await click(container.querySelector('[aria-label="Đóng"]')!);
    expect(onClose).not.toHaveBeenCalled();
    expect(text()).toContain('Thẻ có thể đã được tạo.');
    await click('Hủy');

    await click('Thử lại');
    expect(createCalls()[1].body!.planId).toBe(createCalls()[0].body!.planId);
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('keeps the planId for the same content after a refusal, and takes a new one after an edit', async () => {
    creates = [problem(400, 'INVALID_ASSIGNEE'), problem(400, 'INVALID_ASSIGNEE'), created];
    await review();
    await click('Tạo 2 thẻ');
    expect(frozen()).toBe(false);
    expect(text()).not.toContain('raw server message');
    await click('Tạo 2 thẻ');
    await type(byLabel('Tên việc của việc 1'), 'Tên mới');
    await click('Tạo 2 thẻ');

    const ids = createCalls().map((call) => call.body!.planId);
    expect(ids[1]).toBe(ids[0]);
    expect(ids[2]).not.toBe(ids[0]);
    expect(createCalls()[2].body!.tasks[0].title).toBe('Tên mới');
  });

  it('reads a conflict as already created or changed', async () => {
    creates = [problem(409, 'PLAN_CONFLICT')];
    await review();
    await click('Tạo 2 thẻ');
    expect(text()).toContain('đã được tạo thẻ hoặc đã thay đổi');
    expect(container.querySelector('a')!.getAttribute('href')).toBe('/boards/b1');
  });

  it('counts down a limit and blocks another try', async () => {
    plans = [problem(429, 'AI_RATE_LIMITED', 90)];
    await review();
    expect(text()).toContain('Bạn đã dùng hết lượt');
    expect(text()).toContain('1:30');
    expect(button('Thử lại')!.disabled).toBe(true);
    expect(button('Lập kế hoạch')!.disabled).toBe(true);
  });

  it('refuses an answer it cannot read and offers a retry', async () => {
    plans = [{ kind: 'TASKS', tasks: [{ description: 'no title' }] }, tasksPlan];
    await review();
    expect(text()).toContain('dữ liệu không đọc được');
    await click('Thử lại');
    expect(container.querySelectorAll('[data-testid="plan-task"]')).toHaveLength(2);
  });

  it('stops waiting and ignores the late answer', async () => {
    let answer: (value: unknown) => void = () => {};
    plans = [() => new Promise((resolve) => { answer = resolve; })];
    await review();
    expect(text()).toContain('Có thể mất đến một phút');

    await click('Dừng');
    expect(posts(PLANS)[0].signal!.aborted).toBe(true);
    await act(async () => { answer(tasksPlan); });
    expect(container.querySelector('[data-testid="plan-task"]')).toBeNull();
    expect(button('Lập kế hoạch')!.disabled).toBe(false);
  });

  it('asks before discarding edits, not before closing an untouched proposal', async () => {
    await review();
    await click(container.querySelector('[aria-label="Đóng"]')!);
    expect(onClose).toHaveBeenCalledTimes(1);

    await type(byLabel('Tên việc của việc 1'), 'Đã sửa');
    await click(container.querySelector('[aria-label="Đóng"]')!);
    expect(onClose).toHaveBeenCalledTimes(1);
    await click('Đóng và bỏ');
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('lets the content be edited when retries stay unclear, and then sends a new plan', async () => {
    creates = [timeout(), timeout(), created];
    await review();
    await click('Tạo 2 thẻ');
    expect(button('Sửa lại rồi tạo')).toBeUndefined();
    await click('Thử lại');
    await click('Sửa lại rồi tạo');
    expect(frozen()).toBe(false);
    await click('Tạo 2 thẻ');
    expect(createCalls()[2].body!.planId).not.toBe(createCalls()[0].body!.planId);
  });

  it('names the refused task by its row', async () => {
    creates = [new ApiError('x', 400, { status: 400, code: 'INVALID_ASSIGNEE', detail: 'tasks[0]: not a member' })];
    await review();
    await click(container.querySelectorAll('input[type=checkbox]')[0]);
    await click('Tạo 1 thẻ');
    expect(text()).toContain('Việc 2: ');
  });

  it('moves the focus to the answer', async () => {
    await review();
    expect(document.activeElement?.textContent).toBe('Duyệt 2 thẻ đề xuất');
  });

  it('holds the Back button while there are edits', async () => {
    const router = createMemoryRouter([
      { path: '/a', element: <p>trang trước</p> },
      { path: '/b', element: <PlanTasksModal request={request} workspaceId="ws" boardId="b1" initialRequest="x" onClose={onClose} /> },
    ], { initialEntries: ['/a', '/b'] });
    await act(async () => { root.render(<I18nProvider initialLocale="vi"><RouterProvider router={router} /></I18nProvider>); });
    await click('Lập kế hoạch');
    await click(container.querySelectorAll('input[type=checkbox]')[0]);
    await act(async () => { await router.navigate(-1); });
    expect(router.state.location.pathname).toBe('/b');
    expect(text()).toContain('Bỏ nội dung chưa lưu?');
    await click('Hủy');
    expect(router.state.location.pathname).toBe('/b');
    await act(async () => { await router.navigate(-1); });
    await click('Đóng và bỏ');
    expect(router.state.location.pathname).toBe('/a');
  });
});
