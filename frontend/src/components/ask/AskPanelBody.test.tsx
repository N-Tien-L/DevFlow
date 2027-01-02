// @vitest-environment jsdom
import { act, createRef } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest, ApiRequestInit } from '../../api/boardApi';
import { I18nProvider, type Locale } from '../../i18n/I18nProvider';
import { useAskStore } from '../../stores/askStore';
import type { AnswerList, AnswerTask, ProjectAnswer, ProjectHome, ProjectQuestionRequest } from '../../types/ask';
import { ApiError } from '../../types/board';
import { AskPanelBody, type AskPanelHandle } from './AskPanelBody';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD = { id: 'b1', name: 'FreshCart' };

const task = (key: string, over: Partial<AnswerTask> = {}): AnswerTask => ({
  id: `id-${key}`, key, title: `Title ${key}`, boardId: 'b1', boardName: 'FreshCart', status: 'IN_PROGRESS',
  assignees: ['Minh Anh'], formerAssignees: 0, overdue: false, priority: 'HIGH', blockedBy: [], ...over,
});

const choices: AnswerList['choices'] = {
  people: [{ id: 'u1', name: 'Minh Anh', current: true }, { id: 'u2', name: 'Quốc Bảo', current: false }],
  sprints: [{ id: 's4', name: 'Sprint 4', current: true }],
  labels: [],
};

const answer = (over: Partial<ProjectAnswer>): ProjectAnswer => ({ kind: 'LIST', gitKnown: true, ai: { state: 'NOT_USED' }, ...over });

const listAnswer = (over: Partial<AnswerList> = {}) => answer({
  list: {
    filter: { assignee: 'u1', status: 'OPEN' }, changed: [], total: 2, overdue: 1,
    tasks: [task('T-013', { overdue: true, dueAt: '2026-12-30T10:00:00Z' }), task('T-017', { prNumber: 12, blockedBy: ['T-001'] })],
    drops: [], choices, ...over,
  },
});

const home: ProjectHome = {
  gitKnown: true, overdue: 2, ciFailing: 1, blocked: 0, unassigned: 0, atRisk: 0, atRiskTasks: [],
  changes: [{ kind: 'CI_FAILED', taskId: 'id-T-007', boardId: 'b1', key: 'T-007', title: 'x', detail: '#8', at: '2027-01-01T01:00:00Z' }],
};

const judgement = answer({
  kind: 'JUDGEMENT',
  figures: {
    sprintId: 's4', sprintName: 'Sprint 4', unit: 'POINTS', total: 40, done: 10, doneLast7Days: 10, endDate: '2027-01-03', daysLeft: 2,
    atRisk: [task('T-018'), task('T-007')],
  },
});

function Where() {
  const { pathname, search } = useLocation();
  return <output data-testid="where">{pathname + search}</output>;
}

describe('AskPanelBody', () => {
  let container: HTMLDivElement;
  let root: Root;
  let bodies: ProjectQuestionRequest[];
  let answers: unknown[];
  let explain: (init: ApiRequestInit) => Promise<unknown>;
  let homeAnswer: ProjectHome;
  const onChat = vi.fn();
  const onNavigate = vi.fn();

  const request: ApiRequest = (<T,>(path: string, init: ApiRequestInit = {}) => {
    if (path.startsWith('/api/v1/ai/project-home')) return Promise.resolve(homeAnswer as T);
    if (path.endsWith('/explanation')) return explain(init) as Promise<T>;
    bodies.push(JSON.parse(init.body as string) as ProjectQuestionRequest);
    const next = answers.shift() ?? listAnswer();
    if (next instanceof Error) return Promise.reject(next);
    if (next === 'never') return new Promise<T>((_, reject) => init.signal?.addEventListener('abort', () => reject(new DOMException('', 'AbortError'))));
    return Promise.resolve(next as T);
  }) as ApiRequest;

  beforeEach(() => {
    bodies = [];
    answers = [];
    homeAnswer = home;
    explain = () => Promise.resolve({ text: 'T-018 waits for T-007, not T-999.', taskKeys: ['T-018', 'T-007'] });
    window.localStorage.clear();
    useAskStore.getState().clearFilter();
    onChat.mockReset();
    onNavigate.mockReset();
    container = document.createElement('div');
    document.body.append(container);
    root = createRoot(container);
  });

  afterEach(() => {
    act(() => root.unmount());
    container.remove();
    vi.useRealTimers();
  });

  const render = async ({ locale = 'vi' as Locale, board = BOARD as typeof BOARD | null, at = '/boards/b1', handle = createRef<AskPanelHandle>(), onPlan }: { locale?: Locale; board?: typeof BOARD | null; at?: string; handle?: ReturnType<typeof createRef<AskPanelHandle>>; onPlan?: (request?: string) => void } = {}) => {
    await act(async () => {
      root.render(
        <I18nProvider initialLocale={locale}>
          <MemoryRouter initialEntries={[at]}>
            <AskPanelBody ref={handle} workspaceId="w1" userId="u1" board={board} request={request} onChat={onChat} onNavigate={onNavigate} onPlan={onPlan} />
            <Where />
          </MemoryRouter>
        </I18nProvider>,
      );
    });
    return handle;
  };

  const text = () => container.textContent ?? '';
  const all = (selector: string) => Array.from(container.querySelectorAll<HTMLElement>(selector));
  const button = (label: string) => {
    const found = all('button').find((item) => item.textContent === label);
    if (!found) throw new Error(`No button "${label}" in: ${text()}`);
    return found;
  };
  const click = async (element: HTMLElement) => { await act(async () => { element.click(); }); };
  const input = () => container.querySelector('textarea')!;
  const type = async (value: string) => {
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(input(), value);
      input().dispatchEvent(new Event('input', { bubbles: true }));
    });
  };
  const key = async (element: Element, init: KeyboardEventInit) => {
    await act(async () => { element.dispatchEvent(new KeyboardEvent('keydown', { bubbles: true, cancelable: true, ...init })); });
  };
  const ask = async (question: string) => {
    await type(question);
    await key(input(), { key: 'Enter' });
  };

  it('opens with what needs attention, hides zero lines and sends the exact filter', async () => {
    await render();
    expect(text()).toContain('Cần chú ý');
    expect(text()).toContain('CI của T-007 bị lỗi ở PR #8');
    expect(text()).not.toContain('đang bị chặn');
    expect(text()).not.toContain('Nguy cơ trễ hạn');

    await click(all('button').find((item) => item.textContent?.includes('việc quá hạn'))!);
    expect(bodies[0]).toMatchObject({ workspaceId: 'w1', boardId: 'b1', filter: { due: 'OVERDUE' }, language: 'vi' });
    expect(bodies[0]).not.toHaveProperty('question');
    expect(container.querySelector('article')?.textContent).toContain('Việc nào đang quá hạn?');
    expect(document.activeElement).toBe(input());
  });

  it('shows the tasks at risk with their reasons and links to the task', async () => {
    homeAnswer = {
      ...home,
      atRisk: 3,
      atRiskTasks: [{
        id: 'id-T-017', key: 'T-017', title: 'Thanh toán VNPay', boardId: 'b1', severity: 'MEDIUM',
        reasons: [{ code: 'NOT_FINISHED', hours: 55 }, { code: 'LARGE', hours: 55 }],
      }],
    };
    await render();

    expect(text()).toContain('Nguy cơ trễ hạn');
    expect(text()).toContain('3 việc có nguy cơ trễ hạn');
    expect(text()).toContain('Nguy cơ vừa: còn 55 giờ và chưa xong, việc lớn');
    const label = container.querySelector('[data-testid="ask-risk-label"]');
    expect(label?.getAttribute('role')).toBe('img');
    expect(label?.getAttribute('aria-label')).toBe('Nguy cơ vừa: còn 55 giờ và chưa xong, việc lớn');
    const link = all('a').find((item) => item.textContent?.includes('T-017'))!;
    expect(link.getAttribute('href')).toBe('/boards/b1?task=id-T-017');
    await click(link);
    expect(container.querySelector('[data-testid="where"]')?.textContent).toBe('/boards/b1?task=id-T-017');
    expect(onNavigate).toHaveBeenCalled();
  });

  it('shows a list with its chips and task links', async () => {
    await render();
    await ask('Việc của Minh Anh');
    expect(text()).toContain('2 việc, trong đó 1 việc quá hạn.');
    expect(button('Minh Anh')).toBeTruthy();
    expect(button('Chưa xong')).toBeTruthy();
    expect(text()).toContain('Quá hạn 30/12');
    expect(text()).toContain('Chờ T-001');
    const link = all('a').find((item) => item.textContent?.startsWith('T-017'))!;
    expect(link.getAttribute('href')).toBe('/boards/b1?task=id-T-017');
    await click(link);
    expect(container.querySelector('[data-testid="where"]')?.textContent).toBe('/boards/b1?task=id-T-017');
    expect(onNavigate).toHaveBeenCalled();
  });

  it('shows ten rows and then the rest', async () => {
    answers = [listAnswer({ total: 12, overdue: 0, tasks: Array.from({ length: 12 }, (_, i) => task(`T-${100 + i}`)) })];
    await render();
    await ask('tất cả');
    expect(all('li')).toHaveLength(10);
    await click(button('Xem thêm'));
    expect(all('li')).toHaveLength(12);
  });

  it('changes a condition from its chip and replaces the answer in place', async () => {
    await render();
    await ask('Việc của Minh Anh');
    answers = [listAnswer({ filter: { assignee: 'u2', status: 'OPEN' }, total: 0, overdue: 0, tasks: [] })];

    const chip = button('Minh Anh');
    await click(chip);
    expect(document.activeElement?.textContent).toBe('Minh Anh');
    await key(document.activeElement!, { key: 'ArrowDown' });
    expect(document.activeElement?.textContent).toBe('Quốc Bảo');
    await key(document.activeElement!, { key: 'Escape' });
    expect(container.querySelector('[role="menu"]')).toBeNull();
    expect(document.activeElement).toBe(chip);

    await click(chip);
    await click(all('[role="menuitemradio"]').find((item) => item.textContent === 'Quốc Bảo')!);
    expect(bodies[1]).toMatchObject({ filter: { assignee: 'u2', status: 'OPEN' }, boardId: 'b1' });
    expect(bodies[1]).not.toHaveProperty('question');
    expect(all('article')).toHaveLength(1);
    expect(text()).toContain('Không có việc nào khớp.');
    expect(button('Quốc Bảo').dataset.changed).toBe('true');
  });

  it('adds and removes a condition', async () => {
    await render();
    await ask('Việc của Minh Anh');
    await click(button('Thêm điều kiện'));
    await click(all('[role="menuitem"]').find((item) => item.textContent === 'Ưu tiên')!);
    await click(all('[role="menuitemradio"]').find((item) => item.textContent === 'Ưu tiên cao')!);
    expect(bodies[1].filter).toEqual({ assignee: 'u1', status: 'OPEN', priority: 'HIGH_UP' });

    await click(button('Chưa xong'));
    await click(all('[role="menuitem"]').find((item) => item.textContent === 'Bỏ điều kiện này')!);
    expect(bodies[2].filter).toEqual({ assignee: 'u1' });
  });

  it('sends the last list filter of the same scope as previous', async () => {
    await render();
    await ask('Việc của Minh Anh');
    await ask('Thế còn Quốc Bảo?');
    expect(bodies[1]).toMatchObject({ question: 'Thế còn Quốc Bảo?', previous: { assignee: 'u1', status: 'OPEN' } });

    await click(button('Cả workspace'));
    await ask('việc quá hạn');
    expect(bodies[2]).not.toHaveProperty('previous');
    expect(bodies[2]).not.toHaveProperty('boardId');
    expect(all('article')).toHaveLength(3);
  });

  it('offers only the workspace without a board', async () => {
    await render({ board: null, at: '/my-tasks' });
    expect(all('[aria-pressed]').map((item) => item.textContent)).toEqual(['Cả workspace']);
  });

  it('offers to drop a condition when nothing matches', async () => {
    answers = [listAnswer({ total: 0, overdue: 0, tasks: [], drops: [{ field: 'status', total: 3 }] })];
    await render();
    await ask('x');
    await click(button('Bỏ “Chưa xong”: 3 việc'));
    expect(bodies[1].filter).toEqual({ assignee: 'u1' });
  });

  it('says that AI read the question', async () => {
    answers = [{ ...listAnswer(), ai: { state: 'USED' } }];
    await render();
    await ask('x');
    expect(text()).toContain('AI đã đọc câu hỏi này');
  });

  it('filters the board only when its board is on screen', async () => {
    await render();
    await ask('x');
    await click(button('Lọc board theo kết quả này'));
    expect(useAskStore.getState().filter).toEqual({ boardId: 'b1', taskIds: ['id-T-013', 'id-T-017'], label: 'Minh Anh, Chưa xong' });
    act(() => root.unmount());
    root = createRoot(container);
    await render({ at: '/boards/b1/overview' });
    await ask('x');
    expect(text()).not.toContain('Lọc board theo kết quả này');
  });

  it('lists changes', async () => {
    answers = [answer({
      kind: 'CHANGES',
      changes: { completed: 3, ciFailed: 1, more: true, items: [{ kind: 'MOVED', status: 'IN_REVIEW', taskId: 'i', boardId: 'b1', key: 'T-009', title: 'x', at: '2026-12-01T00:00:00Z' }] },
    })];
    await render();
    await ask('Có gì mới?');
    expect(text()).toContain('7 ngày qua có 3 việc hoàn thành và 1 CI bị lỗi.');
    expect(text()).toContain('T-009 chuyển sang chờ duyệt');
    expect(text()).toContain('Chỉ hiện các thay đổi mới nhất.');
  });

  it('asks which person was meant and then lists that person', async () => {
    answers = [answer({
      kind: 'CHOICE',
      options: [{ label: 'Quốc Bảo', filter: { assignee: 'u2', status: 'OPEN' } }, { label: 'Gia Bảo', filter: { assignee: 'u3' } }],
    })];
    await render();
    await ask('Việc của Bảo');
    expect(text()).toContain('Có hai người tên Bảo. Bạn hỏi ai?');
    await click(button('Quốc Bảo'));
    expect(bodies[1].filter).toEqual({ assignee: 'u2', status: 'OPEN' });
    expect(all('article')).toHaveLength(1);
  });

  it('says which data is missing and offers the nearest lookup', async () => {
    answers = [answer({ kind: 'MISSING', missing: 'REVIEWERS' })];
    await render();
    await ask('PR nào đang chờ tôi review?');
    expect(text()).toContain('DevFlow chưa lưu ai được mời review.');
    await click(button('Xem PR đang mở'));
    expect(bodies[1].filter).toEqual({ code: 'PR_OPEN' });
  });

  it('says what was not understood and counts down to the next AI turn', async () => {
    answers = [answer({ kind: 'UNKNOWN', notUnderstood: 'xyz', ai: { state: 'LIMITED', retryAfterSeconds: 252 } })];
    await render();
    await ask('xyz');
    expect(text()).toContain('Phần chưa rõ: “xyz”.');
    expect(text()).toContain('Hết lượt AI, có lại sau 4:12.');
    await click(button('Có gì mới'));
    expect(bodies[1].question).toBe('Tuần này có gì mới?');
  });

  it('hands a chat request to the chat', async () => {
    answers = [answer({ kind: 'CHAT' })];
    await render();
    await ask('chào bạn');
    expect(onChat).toHaveBeenCalledWith('chào bạn');
    expect(all('article')).toHaveLength(0);
  });

  it('answers a greeting itself and keeps asking the project', async () => {
    answers = [answer({ kind: 'GREETING' })];
    await render();
    await ask('xin chào');
    expect(onChat).not.toHaveBeenCalled();
    expect(text()).toContain('Chào bạn!');
    await ask('việc quá hạn');
    expect(bodies).toHaveLength(2);
    expect(bodies[1].question).toBe('việc quá hạn');
    expect(onChat).not.toHaveBeenCalled();
  });

  it('opens the planning table with the typed text and keeps it in the input', async () => {
    answers = [answer({ kind: 'PLAN' })];
    const onPlan = vi.fn();
    await render({ onPlan });
    await ask('Chia task cho tính năng thanh toán');
    expect(onPlan).toHaveBeenCalledWith('Chia task cho tính năng thanh toán');
    expect(all('article')).toHaveLength(0);
    expect(input().value).toBe('Chia task cho tính năng thanh toán');
  });

  it('aborts the waiting question when another one is asked', async () => {
    answers = ['never'];
    await render();
    await ask('first');
    await ask('second');
    expect(all('article')).toHaveLength(1);
    expect(text()).not.toContain('first');
    expect(text()).toContain('2 việc');
  });

  it('keeps a failed question with a retry', async () => {
    answers = [new ApiError('nope', 503)];
    await render();
    await ask('x');
    expect(text()).toContain('Không tải được câu trả lời.');
    await click(button('Thử lại'));
    expect(bodies).toHaveLength(2);
    expect(text()).toContain('2 việc');
  });

  it('shows figures first and links the task keys of the explanation', async () => {
    answers = [judgement];
    await render();
    await ask('Sprint này có kịp không?');
    expect(text()).toContain('Sprint 4 còn 30 trong 40 điểm, và còn 2 ngày.');
    expect(text()).toContain('đến hết 03/01');
    expect(text()).toContain('AI diễn giải từ số liệu trên và 2 việc dưới đây.');
    const inline = all('a').filter((item) => item.textContent === 'T-018' || item.textContent === 'T-007');
    expect(inline.map((item) => item.getAttribute('href'))).toEqual(['/boards/b1?task=id-T-018', '/boards/b1?task=id-T-007']);
    expect(text()).toContain('T-999');
  });

  it('has the sprint of the figures explained', async () => {
    let body: ProjectQuestionRequest | undefined;
    explain = (init) => { body = JSON.parse(init.body as string) as ProjectQuestionRequest; return new Promise(() => {}); };
    answers = [judgement];
    await render();
    await ask('Sprint 4 có kịp không?');
    expect(body?.filter).toEqual({ sprint: 's4' });
  });

  it('does not call a task unassigned when the name is unknown', async () => {
    const former = listAnswer();
    former.list!.tasks = [task('T-001', { assignees: [], formerAssignees: 1 })];
    answers = [former];
    await render();
    await ask('việc quá hạn');
    expect(text()).toContain('Người không rõ tên');
  });

  it('starts the explanation by itself only when reading the question used no AI turn', async () => {
    let calls = 0;
    explain = () => { calls++; return Promise.resolve({ text: 'Explained.', taskKeys: [] }); };
    answers = [judgement, answer({ ...judgement, ai: { state: 'USED' } })];
    await render();
    await ask('Sprint này có kịp không?');
    expect(calls).toBe(1);
    await ask('liệu có về đích không');
    expect(calls).toBe(1);
    expect(text()).toContain('10/40');
    await click(button('Giải thích'));
    expect(calls).toBe(2);
  });

  it('offers the explanation in English too', async () => {
    answers = [answer({ ...judgement, ai: { state: 'USED' } })];
    await render({ locale: 'en' });
    await ask('will we make it');
    expect(button('Explain')).toBeDefined();
  });

  it('keeps the earlier list and says so when the model cannot read a follow-up', async () => {
    answers = [listAnswer(), answer({ kind: 'UNKNOWN', notUnderstood: '', ai: { state: 'UNAVAILABLE' } })];
    await render();
    await ask('việc của tôi');
    await ask('cái nào gắt nhất thì lôi ra');
    expect(all('article')).toHaveLength(2);
    expect(all('article')[0]!.textContent).toContain('T-013');
    expect(bodies.at(-1)?.previous).toEqual({ assignee: 'u1', status: 'OPEN' });
  });

  it('stops the explanation and keeps the figures', async () => {
    let signal: AbortSignal | null | undefined;
    explain = (init) => { signal = init.signal; return new Promise(() => {}); };
    answers = [judgement];
    await render();
    await ask('x');
    expect(text()).toContain('AI đang đọc 2 việc rủi ro nhất…');
    await click(button('Dừng'));
    expect(signal?.aborted).toBe(true);
    expect(text()).toContain('Đã dừng phần diễn giải.');
    expect(text()).toContain('10/40');
  });

  it('counts down when the AI turns are used up and explains again only when asked', async () => {
    vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval', 'Date'] });
    let calls = 0;
    explain = () => (++calls === 1
      ? Promise.reject(new ApiError('limit', 429, { status: 429, code: 'AI_RATE_LIMITED', retryAfterSeconds: 2 }))
      : Promise.resolve({ text: 'Explained.', taskKeys: [] }));
    answers = [judgement];
    await render();
    await ask('x');
    expect(text()).toContain('Hết lượt AI, có lại sau 0:02.');
    expect(text()).toContain('10/40');
    await act(async () => { await vi.advanceTimersByTimeAsync(2500); });
    expect(calls).toBe(1);
    await click(button('Thử lại'));
    expect(calls).toBe(2);
    expect(text()).toContain('Explained.');
  });

  it('remembers three questions per workspace without duplicates, and goes home', async () => {
    const handle = await render();
    for (const question of ['một', 'hai', 'ba', 'bốn', 'ba']) await ask(question);
    expect(JSON.parse(window.localStorage.getItem('devflow.ask.recent.u1.w1')!)).toEqual(['ba', 'bốn', 'hai']);
    await act(async () => { handle.current!.goHome(); });
    expect(all('article')).toHaveLength(0);
    expect(text()).toContain('Hỏi lại câu gần đây');
    await click(button('bốn'));
    expect(bodies.at(-1)?.question).toBe('bốn');
  });

  it('works when storage is blocked', async () => {
    const get = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => { throw new Error('blocked'); });
    const set = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => { throw new Error('blocked'); });
    await render();
    await ask('x');
    expect(text()).toContain('2 việc');
    get.mockRestore();
    set.mockRestore();
  });

  it('does not send on Shift+Enter or while an input method composes', async () => {
    await render();
    await type('abc');
    await key(input(), { key: 'Enter', shiftKey: true });
    await key(input(), { key: 'Enter', isComposing: true });
    expect(bodies).toHaveLength(0);
    expect(input().maxLength).toBe(500);
  });

  it('speaks English', async () => {
    await render({ locale: 'en' });
    expect(text()).toContain('Needs attention');
    expect(text()).toContain('task with failing CI');
    await ask('overdue');
    expect(bodies[0].language).toBe('en');
    expect(text()).toContain('2 tasks, 1 of them overdue.');
    expect(button('Not done')).toBeTruthy();
  });

  it('writes the risk label in English', async () => {
    homeAnswer = {
      ...home,
      atRisk: 1,
      atRiskTasks: [{
        id: 'id-T-017', key: 'T-017', title: 'Checkout', boardId: 'b1', severity: 'HIGH',
        reasons: [{ code: 'OVERDUE', hours: 1 }, { code: 'CI_FAILED', hours: 1 }],
      }],
    };
    await render({ locale: 'en' });

    expect(text()).toContain('Deadline risk');
    expect(text()).toContain('1 task at risk of missing its due date');
    expect(text()).toContain('High risk: overdue by 1 hour, CI is failing');
  });
});
