// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest, ApiRequestInit } from '../../api/boardApi';
import { I18nProvider, type Locale } from '../../i18n/I18nProvider';
import type { SavedTaskSummary, TaskBlockers } from '../../types/taskHelp';
import { ApiError } from '../../types/board';
import { TaskHelpPanel } from './TaskHelpPanel';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const LONG = 'x'.repeat(120);

const blockers = (over: Partial<TaskBlockers> = {}): TaskBlockers => ({
  taskId: 't1', done: false, gitKnown: true, blockedBy: [], overdue: false, unassigned: false, ciFailed: false, ...over,
});

/** As the server writes it: absent fields are null. */
const summary = (over: Record<string, unknown> = {}) => ({
  state: 'READY', stale: false, overview: 'Login is half done.', decisions: ['Use JWT'], openQuestions: [], nextActions: ['Add tests'],
  createdAt: '2026-12-20T09:00:00Z', ...over,
}) as unknown as SavedTaskSummary;

const NONE = summary({ state: 'NONE', overview: null, createdAt: null, decisions: [], nextActions: [] });
const GENERATING = summary({ state: 'GENERATING', overview: null, createdAt: null, decisions: [], nextActions: [] });

const problem = (status: number, code: string, retryAfterSeconds?: number) =>
  new ApiError('raw server message', status, { status, code, retryAfterSeconds });

type Reply = unknown;

describe('TaskHelpPanel', () => {
  let container: HTMLDivElement;
  let root: Root;
  let calls: { method: string; path: string; body?: unknown; signal?: AbortSignal | null }[];
  let replies: { blockers: Reply[]; get: Reply[]; post: Reply[] };

  /** The last reply of a queue repeats; a function is a promise the test resolves itself. */
  const request: ApiRequest = (<T,>(path: string, init: ApiRequestInit = {}) => {
    const method = init.method ?? 'GET';
    calls.push({ method, path, body: init.body ? JSON.parse(init.body as string) : undefined, signal: init.signal });
    const queue = path.endsWith('/blockers') ? replies.blockers : method === 'POST' ? replies.post : replies.get;
    const next = queue.length > 1 ? queue.shift() : queue[0];
    if (next instanceof Error) return Promise.reject(next);
    if (typeof next === 'function') return (next as () => Promise<T>)();
    return Promise.resolve(next as T);
  }) as ApiRequest;

  beforeEach(() => {
    calls = [];
    replies = { blockers: [blockers()], get: [NONE], post: [summary()] };
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.useRealTimers();
  });

  const render = async ({ taskId = 't1', locale = 'vi' as Locale } = {}) => {
    await act(async () => {
      root.render(
        <I18nProvider key={locale} initialLocale={locale}>
          <MemoryRouter initialEntries={['/boards/b1']}>
            <TaskHelpPanel taskId={taskId} request={request} />
          </MemoryRouter>
        </I18nProvider>,
      );
    });
  };

  const text = () => container.textContent ?? '';
  const buttons = () => Array.from(container.querySelectorAll('button'));
  const hasButton = (label: string) => buttons().some((item) => item.textContent === label);
  const click = async (label: string) => {
    const found = buttons().find((item) => item.textContent === label);
    if (!found) throw new Error(`No button "${label}" in: ${text()}`);
    await act(async () => { found.click(); });
  };
  const pass = async (ms: number) => { await act(async () => { await vi.advanceTimersByTimeAsync(ms); }); };
  const hrefs = () => Array.from(container.querySelectorAll('a')).map((link) => link.getAttribute('href'));
  const posts = () => calls.filter((call) => call.method === 'POST');
  const reads = () => calls.filter((call) => call.method === 'GET' && call.path.includes('/saved-summary'));
  const deferred = () => {
    let resolve!: (value: unknown) => void;
    const promise = new Promise((done) => { resolve = done; });
    return { reply: () => promise, resolve: async (value: unknown) => { await act(async () => { resolve(value); }); } };
  };

  describe('blockers', () => {
    it('names every cause and links the blocking tasks and the pull request', async () => {
      replies.blockers = [blockers({
        blockedBy: [{ id: 't2', key: 'T-002', title: LONG, boardId: 'b2', status: 'IN_REVIEW' }],
        ciFailed: true, openPr: { number: 12, title: 'Add login', url: 'https://github.com/a/b/pull/12' },
        overdue: true, dueAt: '2026-12-30T10:00:00Z', unassigned: true,
      })];
      await render();

      expect(text()).toContain('Đang bị chặn bởi gì?');
      expect(text()).toContain(`T-002${LONG}`);
      expect(text()).toContain('Chờ duyệt');
      expect(text()).toContain('CI đang lỗi');
      expect(text()).toContain('PR #12');
      expect(text()).toContain('quá hạn từ 30/12');
      expect(text()).toContain('Chưa giao cho ai');
      expect(hrefs()).toEqual(['/boards/b2?task=t2', 'https://github.com/a/b/pull/12']);
      expect(calls.map((call) => call.path)).toContain('/api/v1/ai/tasks/t1/blockers');
      expect(posts()).toHaveLength(0);
    });

    it('does not link a pull request address that is not http or https', async () => {
      replies.blockers = [blockers({ openPr: { number: 3, title: 'x', url: 'javascript:alert(1)' } })];
      await render();

      expect(text()).toContain('PR #3');
      expect(hrefs()).toEqual([]);
    });

    it.each([
      [blockers(), 'Không thấy gì đang chặn thẻ này.'],
      [blockers({ done: true }), 'Thẻ này đã xong.'],
      [blockers({ gitKnown: false }), 'Hiện chưa đọc được PR và CI'],
    ])('says what is known', async (answer, expected) => {
      replies.blockers = [answer];
      await render();

      expect(text()).toContain(expected);
    });

    it('offers to try again after a failure and hides the server message', async () => {
      replies.blockers = [problem(500, 'INTERNAL_ERROR'), blockers({ done: true })];
      await render();

      expect(text()).toContain('Chưa kiểm tra được');
      expect(text()).not.toContain('raw server message');
      await click('Thử lại');
      expect(text()).toContain('Thẻ này đã xong.');
    });
  });

  describe('summary', () => {
    it('makes a summary only after a click', async () => {
      await render();

      expect(text()).toContain('lượt AI');
      expect(posts()).toHaveLength(0);
      expect(reads()[0].path).toBe('/api/v1/ai/tasks/t1/saved-summary?language=vi');

      await click('Tóm tắt thẻ');

      expect(posts()).toEqual([expect.objectContaining({ path: '/api/v1/ai/tasks/t1/saved-summary', body: { language: 'vi' } })]);
      expect(text()).toContain('Login is half done.');
      expect(text()).toContain('Use JWT');
      expect(text()).toContain('Add tests');
      expect(text()).not.toContain('Câu hỏi còn mở');
      expect(text()).toContain('20/12');
      expect(hasButton('Tóm tắt thẻ')).toBe(false);
      expect(hasButton('Tóm tắt lại')).toBe(false);
    });

    it('keeps an old text readable when making a new one fails', async () => {
      replies.get = [summary({ stale: true })];
      replies.post = [problem(503, 'AI_PROVIDER_UNAVAILABLE')];
      await render();

      expect(text()).toContain('Bản tóm tắt đã cũ');
      expect(text()).toContain('Login is half done.');
      expect(posts()).toHaveLength(0);

      await click('Tóm tắt lại');

      expect(text()).toContain('Chưa tóm tắt được');
      expect(text()).not.toContain('raw server message');
      expect(text()).toContain('Login is half done.');
      expect(hasButton('Tóm tắt lại')).toBe(true);
    });

    it('shows the wait of a limit answer and never retries by itself', async () => {
      vi.useFakeTimers();
      replies.post = [problem(429, 'AI_RATE_LIMITED', 75), summary()];
      await render();
      await click('Tóm tắt thẻ');

      expect(text()).toContain('1:15');
      await pass(120_000);
      expect(posts()).toHaveLength(1);

      await click('Thử lại');
      expect(posts()).toHaveLength(2);
      expect(text()).toContain('Login is half done.');
    });

    it('says what to add when the task has nothing to summarize', async () => {
      replies.post = [problem(400, 'AI_SUMMARY_NO_INPUT')];
      await render();
      await click('Tóm tắt thẻ');

      expect(text()).toContain('Hãy thêm mô tả hoặc bình luận');
    });

    it('offers to read again when reading fails', async () => {
      replies.get = [problem(500, 'INTERNAL_ERROR'), summary()];
      await render();

      expect(text()).toContain('Chưa đọc được bản tóm tắt');
      await click('Thử lại');
      expect(text()).toContain('Login is half done.');
    });

    it('waits for the person who is making it', async () => {
      vi.useFakeTimers();
      replies.get = [GENERATING, GENERATING, summary()];
      await render();

      expect(text()).toContain('Đang có người tóm tắt');
      expect(hasButton('Tóm tắt thẻ')).toBe(false);
      await pass(2_999);
      expect(reads()).toHaveLength(1);
      await pass(1);
      expect(reads()).toHaveLength(2);
      await pass(3_000);
      expect(text()).toContain('Login is half done.');
      await pass(30_000);
      expect(reads()).toHaveLength(3);
      expect(posts()).toHaveLength(0);
    });

    it('stops asking after 40 times and lets the reader check again', async () => {
      vi.useFakeTimers();
      replies.get = [GENERATING];
      await render();
      await pass(200_000);

      expect(reads()).toHaveLength(41);
      await click('Kiểm tra lại');
      expect(reads()).toHaveLength(42);
      await pass(3_000);
      expect(reads()).toHaveLength(43);
    });

    it('stops asking when it is closed', async () => {
      vi.useFakeTimers();
      replies.get = [GENERATING];
      await render();
      await pass(3_000);
      act(() => root.render(null));
      await pass(30_000);

      expect(reads()).toHaveLength(2);
    });

    it('drops late answers of the task that was open before', async () => {
      const oldBlockers = deferred();
      const oldPost = deferred();
      replies.blockers = [oldBlockers.reply, blockers({ taskId: 't2', unassigned: true })];
      replies.post = [oldPost.reply];
      await render();
      await click('Tóm tắt thẻ');

      await render({ taskId: 't2' });
      await oldBlockers.resolve(blockers({ done: true }));
      await oldPost.resolve(summary({ overview: 'Old task text' }));

      expect(text()).toContain('Chưa giao cho ai');
      expect(text()).not.toContain('Thẻ này đã xong.');
      expect(text()).not.toContain('Old task text');
      expect(hasButton('Tóm tắt thẻ')).toBe(true);
      expect(posts()[0].signal?.aborted).toBe(true);
    });

    it('reads and makes the text of the chosen language', async () => {
      await render({ locale: 'en' });
      await click('Summarize task');

      expect(reads()[0].path).toContain('language=en');
      expect(posts()[0].body).toEqual({ language: 'en' });
      expect(text()).toContain('What is blocking this?');
    });
  });
});
