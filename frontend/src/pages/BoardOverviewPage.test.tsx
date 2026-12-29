// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { SidebarLinks } from '../components/layout/SidebarLinks';
import { I18nProvider } from '../i18n/I18nProvider';
import { ApiError, type BacklogTaskItem } from '../types/board';
import BoardOverviewPage from './BoardOverviewPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

// The Git summaries accept only real ids.
const uuid = (n: number) => `00000000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const [BOARD, WS, ME, OTHER] = [uuid(901), uuid(902), uuid(903), uuid(904)];
const daysFromNow = (days: number) => { const now = new Date(); return new Date(now.getFullYear(), now.getMonth(), now.getDate() + days, 12).toISOString(); };

const task = (n: number, extra: Partial<BacklogTaskItem> = {}): BacklogTaskItem => ({
  id: uuid(n), taskKey: `T-${n}`, columnId: 'c', columnName: 'Todo', statusCategory: 'TODO', title: `Task ${n}`, priority: 'MEDIUM',
  issueType: 'TASK', storyPoints: null, assigneeId: ME, assigneeIds: [ME], dueDate: null, sprintId: null, backlogRank: null, labels: [],
  blockedByCount: 0, blocked: false, checklistCompleted: 0, checklistTotal: 0, attachmentCount: 0, createdAt: '', updatedAt: '', ...extra,
});
const sprint = (tasks: BacklogTaskItem[], status = 'ACTIVE') => ({
  id: 's1', boardId: BOARD, name: 'Sprint 14', goal: null, status, startDate: '2026-12-16', endDate: '2026-12-30',
  totalTaskCount: tasks.length, doneTaskCount: 0, tasks,
});
const gitSummary = (n: number, status: string, finishedAt: string, stale = false) => ({
  taskId: uuid(n), commitCount: 0, latestCommit: null, prCount: 0, openPrCount: 0, primaryPr: null,
  ci: {
    status, providerConclusion: null, failedRunCount: 1, runId: String(n), runAttempt: 1, commitSha: 'a'.repeat(40),
    repositoryName: 'acme/app', url: null, finishedAt, staleForLatestCommit: stale,
  },
});

type Reply = unknown | (() => unknown);
let replies: Record<string, Reply>;
let calls: { path: string; signal?: AbortSignal | null }[];
let container: HTMLDivElement;
let root: Root;

const defaults = (): Record<string, Reply> => ({
  board: { id: BOARD, workspaceId: WS, name: 'Platform', description: null, archived: false, createdAt: '', updatedAt: '', columns: [] },
  backlog: { boardId: BOARD, workspaceId: WS, totalCount: 1, totalStoryPoints: 0, items: [task(9, { dueDate: daysFromNow(-1) })] },
  sprints: [sprint([
    task(1, { dueDate: daysFromNow(0) }), task(2, { statusCategory: 'IN_PROGRESS', assigneeId: OTHER, assigneeIds: [OTHER] }),
    task(3, { statusCategory: 'DONE' }), task(4, { statusCategory: 'IN_REVIEW', assigneeId: null, assigneeIds: [] }),
  ])],
  activity: {
    items: [{
      id: 'a1', action: 'MOVE', resourceType: 'TASK', resourceId: uuid(2), resourceLabel: 'T-2 Task 2', actorId: OTHER, cause: 'MANUAL', changedFields: [],
      sourceColumnId: 'c1', sourceColumnName: 'Todo', destinationColumnId: 'c2', destinationColumnName: 'Doing', createdAt: daysFromNow(0),
      commentId: null, commentOperation: null,
    }],
    page: 0, size: 5, totalElements: 1, totalPages: 1,
  },
  members: { items: [{ userId: ME, fullName: 'Tien Lam', avatarUrl: null }, { userId: OTHER, fullName: 'Xuan Le', avatarUrl: null }], page: 0, size: 20, totalElements: 2, totalPages: 1 },
  git: { workspaceId: WS, items: [] },
});

function part(path: string): string {
  if (path.includes('/gitci/')) return 'git';
  if (path.includes('/members')) return 'members';
  if (path.endsWith('/backlog')) return 'backlog';
  if (path.endsWith('/sprints')) return 'sprints';
  if (path.includes('/activity')) return 'activity';
  return 'board';
}

async function render(path = `/boards/${BOARD}/overview`, locale: 'vi' | 'en' = 'vi') {
  await act(async () => {
    root.render(
      <I18nProvider initialLocale={locale}>
        <MemoryRouter initialEntries={[path]}>
          <SidebarLinks boardId={BOARD} workspaceId={WS} canManageWorkspace />
          <Routes>
            <Route path="/boards/:boardId/overview" element={<BoardOverviewPage />} />
            <Route path="*" element={<p>elsewhere</p>} />
          </Routes>
        </MemoryRouter>
      </I18nProvider>,
    );
  });
  await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
}

const card = (title: string) => {
  const found = Array.from(container.querySelectorAll('section')).find((section) => section.querySelector('h2')?.textContent === title);
  if (!found) throw new Error(`No card ${title} in ${container.textContent}`);
  return found;
};
const hasCard = (title: string) => Array.from(container.querySelectorAll('h2')).some((heading) => heading.textContent === title);
const click = async (element: Element | undefined | null) => {
  if (!element) throw new Error('Nothing to click');
  await act(async () => { (element as HTMLElement).click(); });
  await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
};
const button = (scope: Element, text: string) => Array.from(scope.querySelectorAll('button')).find((item) => item.textContent?.includes(text));

beforeEach(() => {
  replies = defaults();
  calls = [];
  const request = vi.fn(async (path: string, init?: RequestInit) => {
    calls.push({ path, signal: init?.signal });
    const reply = replies[part(path)];
    return typeof reply === 'function' ? reply() : structuredClone(reply);
  });
  vi.spyOn(authModule, 'useAuth').mockReturnValue({
    user: { id: ME, email: 'me@example.org', fullName: 'Tien Lam' }, ready: true, request, sessionGeneration: 1,
  } as unknown as ReturnType<typeof authModule.useAuth>);
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
});

afterEach(() => {
  act(() => root.unmount());
  container.remove();
  vi.restoreAllMocks();
});

describe('BoardOverviewPage', () => {
  it('is the first entry of the group "Công việc"', async () => {
    await render();
    const link = container.querySelector('[role=group][aria-label="Công việc"] a');
    expect(link?.textContent).toBe('Tổng quan');
    expect(link?.getAttribute('href')).toBe(`/boards/${BOARD}/overview`);
    expect(link?.getAttribute('aria-current')).toBe('page');
  });

  it('lists my open tasks of the whole board by due date and filters them', async () => {
    await render();
    const mine = card('Việc của tôi');
    const links = () => Array.from(mine.querySelectorAll('a'));
    expect(links().map((link) => link.querySelector('.font-mono')?.textContent)).toEqual(['T-9', 'T-1']);
    expect(mine.textContent).toContain('2 · trên board này');
    expect(links()[1].textContent).toContain('Hôm nay');
    expect(links()[0].getAttribute('href')).toBe(`/boards/${BOARD}?task=${uuid(9)}`);
    expect(container.querySelector('main > a')?.getAttribute('href')).toBe('/my-tasks');
  });

  it('counts the sprint, its people and its lists from the same tasks', async () => {
    await render();
    const progress = card('Sprint 14');
    expect(progress.textContent).toContain('25%');
    expect(progress.textContent).toContain('1/4 việc hoàn tất · 16–30/12');
    expect(progress.querySelector('a')?.getAttribute('href')).toBe(`/boards/${BOARD}?view=calendar`);
    const people = card('Phân công trong sprint');
    expect(Array.from(people.querySelectorAll('button')).map((item) => item.querySelector('.truncate')?.textContent + ' ' + item.lastElementChild?.textContent))
      .toEqual(['Tien Lam 1/2 đang mở', 'Xuan Le 1/1 đang mở', 'Chưa giao 1/1 đang mở']);

    await click(button(people, 'Tien Lam'));
    expect(card('Tien Lam').querySelectorAll('li')).toHaveLength(2);
    expect(card('Tien Lam').textContent).toContain('2 · Việc trong sprint');
    await click(button(card('Tien Lam'), 'Xoá lọc'));
    expect(hasCard('Việc của tôi')).toBe(true);
    await click(button(progress, 'Chờ duyệt'));
    expect(card('Chờ duyệt').querySelectorAll('li')).toHaveLength(1);
  });

  it('shows the progress of the board and says so when no sprint runs', async () => {
    replies.sprints = [sprint([task(1), task(3, { statusCategory: 'DONE' })], 'PLANNED')];
    await render();
    expect(card('Tiến độ board').textContent).toContain('Chưa có sprint đang chạy');
    // The backlog task counts as well.
    expect(card('Tiến độ board').textContent).toContain('1/3 việc hoàn tất');
    expect(card('Phân công trên board').textContent).toContain('2/3 đang mở');
  });

  it('writes the activity in the words of the board history', async () => {
    await render();
    const entry = card('Hoạt động nhóm').querySelector('li');
    expect(entry?.textContent).toMatch(/^\d\d:\d\dXuan Le đã chuyển công việc "T-2 Task 2" từ Todo -> Doing$/i);
  });

  it('shows the red bar only for failed CI of the newest commit', async () => {
    replies.git = { workspaceId: WS, items: [gitSummary(1, 'SUCCESS', '2026-12-16T08:00:00Z'), gitSummary(2, 'FAILED', '2026-12-16T08:00:00Z', true)] };
    await render();
    expect(container.textContent).not.toContain('CI thất bại');

    act(() => root.unmount());
    root = createRoot(container);
    replies.git = { workspaceId: WS, items: [gitSummary(1, 'FAILED', '2026-12-16T08:00:00Z'), gitSummary(2, 'FAILED', '2026-12-16T09:00:00Z')] };
    await render();
    const bar = card('2 việc có CI thất bại');
    expect(bar.textContent).toContain('Mới nhất: Task 2');
    expect(bar.querySelector('a')?.getAttribute('href')).toBe(`/boards/${BOARD}?task=${uuid(2)}`);
  });

  it('names the failed run by its own repository and commit, apart from the pull request of the task', async () => {
    const primaryPr = { prNumber: 77, title: 'Fix', status: 'OPEN', url: null, sourceBranch: 'fix/b', updatedAt: '2026-12-16T08:00:00Z', repositoryName: 'acme/other' };
    replies.git = { workspaceId: WS, items: [{ ...gitSummary(1, 'FAILED', '2026-12-16T08:00:00Z'), prCount: 1, primaryPr }] };
    await render();
    const lines = Array.from(card('CI thất bại').querySelectorAll('p')).map((line) => line.textContent ?? '');
    expect(lines.find((line) => line.includes('acme/app'))).toMatch(/^Run #1 · acme\/app · aaaaaaa/);
    expect(lines.find((line) => line.includes('acme/app'))).not.toContain('77');
    expect(lines).toContain('PR của công việc: acme/other#77');
  });

  it('leads to the CI analysis of the one task or to its list, and explains a different count there', async () => {
    const analyse = () => Array.from(container.querySelectorAll('main a')).find((link) => link.textContent === 'Phân tích bằng AI')?.getAttribute('href');
    replies.git = { workspaceId: WS, items: [gitSummary(1, 'FAILED', '2026-12-16T08:00:00Z'), gitSummary(3, 'TIMED_OUT', '2026-12-16T09:00:00Z')] };
    await render();
    expect(analyse()).toBe(`/boards/${BOARD}/ci-analysis?task=${uuid(1)}`);
    expect(card('CI thất bại').textContent).not.toContain('commit cũ');

    act(() => root.unmount());
    root = createRoot(container);
    replies.git = { workspaceId: WS, items: [
      gitSummary(1, 'FAILED', '2026-12-16T08:00:00Z'), gitSummary(2, 'FAILED', '2026-12-16T09:00:00Z'), gitSummary(4, 'FAILED', '2026-12-16T07:00:00Z', true),
    ] };
    await render();
    expect(analyse()).toBe(`/boards/${BOARD}/ci-analysis?tab=failed`);
    expect(card('2 việc có CI thất bại').textContent).toContain('Không tính 1 việc có CI thất bại ở commit cũ');
  });

  it('says that the CI status is unknown instead of hiding a failed request', async () => {
    replies.git = () => { throw new ApiError('down', 503); };
    await render();
    expect(container.textContent).toContain('chưa biết có việc nào lỗi CI');
    replies.git = defaults().git;
    await click(container.querySelector('button[aria-label="Thử lại: CI"]'));
    expect(container.textContent).not.toContain('chưa biết có việc nào lỗi CI');
  });

  it('keeps the other cards when one request fails and retries only that one', async () => {
    replies.activity = () => { throw new ApiError('down', 503); };
    await render();
    expect(card('Sprint 14').textContent).toContain('25%');
    expect(card('Hoạt động nhóm').textContent).toContain('Không tải được hoạt động của nhóm.');
    replies.activity = defaults().activity;
    calls = [];
    await click(button(card('Hoạt động nhóm'), 'Thử lại'));
    expect(card('Hoạt động nhóm').textContent).toContain('Xuan Le');
    expect(calls.map((call) => part(call.path))).toEqual(['activity']);
  });

  it('keeps the sprint when only the backlog fails', async () => {
    replies.backlog = () => { throw new ApiError('down', 503); };
    await render();
    expect(card('Sprint 14').textContent).toContain('25%');
    expect(card('Việc của tôi').textContent).toContain('Không tải được công việc của board.');
    expect(container.textContent).toContain('chưa biết có việc nào lỗi CI');
  });

  it('switches to the view of a team lead, which survives a reload', async () => {
    await render();
    await click(button(container, 'Trưởng nhóm'));
    expect(card('Việc trong sprint').querySelectorAll('li')).toHaveLength(4);
    expect(container.querySelector('details summary')?.textContent).toBe('Việc của tôi');
    act(() => root.unmount());
    root = createRoot(container);
    await render(`/boards/${BOARD}/overview?view=lead`);
    expect(hasCard('Việc trong sprint')).toBe(true);
  });

  it('opens nothing without access and marks an archived board', async () => {
    replies.board = () => { throw new ApiError('gone', 404); };
    await render();
    expect(container.textContent).toContain('Không mở được board này');
    expect(hasCard('Sprint 14')).toBe(false);

    act(() => root.unmount());
    root = createRoot(container);
    replies.board = { ...(defaults().board as object), archived: true };
    await render();
    expect(container.textContent).toContain('Đã lưu trữ · Chỉ xem');
  });

  it('has an empty state for every card', async () => {
    replies.backlog = { ...(defaults().backlog as object), items: [] };
    replies.sprints = [];
    replies.activity = { items: [], page: 0, size: 5, totalElements: 0, totalPages: 0 };
    await render();
    expect(card('Việc của tôi').textContent).toContain('Bạn không có việc đang mở trên board này.');
    expect(card('Tiến độ board').textContent).toContain('0/0');
    expect(card('Phân công trên board').textContent).toContain('Chưa có việc nào.');
    expect(card('Hoạt động nhóm').textContent).toContain('Chưa có hoạt động nào.');
  });

  it('tells when the network is gone and reloads when it is back', async () => {
    await render();
    await act(async () => { window.dispatchEvent(new Event('offline')); });
    expect(container.textContent).toContain('Mất kết nối mạng');
    calls = [];
    await act(async () => { window.dispatchEvent(new Event('online')); });
    await act(async () => { await new Promise((resolve) => setTimeout(resolve, 0)); });
    expect(container.textContent).not.toContain('Mất kết nối mạng');
    expect(new Set(calls.map((call) => part(call.path)))).toEqual(new Set(['board', 'backlog', 'sprints', 'activity', 'members', 'git']));
  });

  it('asks for each part once and cancels on leaving', async () => {
    replies.activity = () => new Promise(() => {});
    await render();
    expect(calls.map((call) => part(call.path)).sort()).toEqual(['activity', 'backlog', 'board', 'git', 'members', 'sprints']);
    const pending = calls.find((call) => part(call.path) === 'activity');
    expect(pending?.signal?.aborted).toBe(false);
    act(() => root.unmount());
    expect(pending?.signal?.aborted).toBe(true);
    root = createRoot(container);
  });

  it('speaks English', async () => {
    await render(undefined, 'en');
    expect(hasCard('My work')).toBe(true);
    expect(hasCard('Sprint assignments')).toBe(true);
    expect(container.textContent).toContain('Xuan Le moved');
  });
});
