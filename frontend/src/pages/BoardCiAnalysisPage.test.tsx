// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { createMemoryRouter, MemoryRouter, Route, RouterProvider, Routes } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { clearSuggestedFixCache } from '../components/board/TaskAiFixSection';
import { ApiError } from '../types/board';
import type { CiStatus } from '../types/gitci';
import BoardCiAnalysisPage from './BoardCiAnalysisPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const id = (n: number) => `${String(n).padStart(8, '0')}-0000-4000-8000-000000000000`;
const [WS, BOARD, OTHER_BOARD, TODO, DOING, REPO, FAILURE] = [1, 2, 3, 4, 5, 6, 7].map(id);
const SHA = 'c'.repeat(40);

interface Sample { n: number; column: string; title: string; ci: CiStatus | null; pr?: boolean }
const SAMPLES: Sample[] = [
  { n: 201, column: DOING, title: 'Restore the board', ci: 'FAILED', pr: true },
  { n: 202, column: DOING, title: 'Export the report', ci: 'SUCCESS' },
  { n: 203, column: TODO, title: 'Mail digest', ci: 'RUNNING' },
  { n: 204, column: TODO, title: 'No runs here', ci: null },
];

const task = (sample: Sample) => ({
  id: id(sample.n), taskKey: `T-${sample.n}`, columnId: sample.column, title: sample.title, priority: 'MEDIUM', assigneeId: null,
  dueDate: null, position: sample.n, statusCategory: 'TODO', updatedAt: '2026-12-20T00:00:00Z', labels: [],
});
const run = (sample: Sample) => ({
  status: sample.ci, providerConclusion: null, runId: String(sample.n * 10), runAttempt: 1, commitSha: SHA, repositoryName: 'devflow/web', url: null,
});
const summary = (sample: Sample) => ({
  taskId: id(sample.n), commitCount: 1, latestCommit: null, prCount: sample.pr ? 1 : 0, openPrCount: sample.pr ? 1 : 0,
  primaryPr: sample.pr ? {
    prNumber: 142, title: 'Fix', status: 'OPEN', url: null, sourceBranch: 'fix/board', updatedAt: '2026-12-20T00:00:00Z', repositoryName: 'devflow/web',
  } : null,
  ci: sample.ci ? { ...run(sample), failedRunCount: sample.ci === 'FAILED' ? 1 : 0, finishedAt: '2026-12-20T10:00:00Z', staleForLatestCommit: false } : null,
});
const activity = (sample: Sample) => ({
  workspaceId: WS, taskId: id(sample.n), summary: null, totalCommits: 0, commits: [], totalPullRequests: 0, pullRequests: [], totalCiRuns: 1,
  ciRuns: [{ ...run(sample), repositoryId: REPO, failureId: sample.ci === 'FAILED' ? FAILURE : null, startedAt: null, finishedAt: '2026-12-20T10:00:00Z' }],
});

interface World {
  role: string;
  archived: boolean;
  samples: Sample[];
  repositories: unknown[];
  totalPages: number;
  fail: (path: string) => unknown;
  /** An answer that takes the place of the default one. */
  answer: (path: string) => unknown;
}

let container: HTMLDivElement;
let root: Root;
let world: World;
let paths: string[];
let signals: AbortSignal[];

async function respond(path: string): Promise<unknown> {
  const failure = await world.fail(path);
  if (failure) throw failure;
  const answer = await world.answer(path);
  if (answer !== undefined) return answer;
  const url = new URL(path, 'https://x.test');
  const find = (taskId: string) => world.samples.find((sample) => id(sample.n) === taskId);
  if (url.pathname === `/api/v1/boards/${BOARD}`) {
    const column = (columnId: string, name: string, position: number) => ({
      id: columnId, boardId: BOARD, name, position, statusCategory: 'TODO', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
    });
    return {
      id: BOARD, workspaceId: WS, name: 'Web', description: null, archived: world.archived, createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
      columns: [column(DOING, 'Doing', 1), column(TODO, 'To do', 0)],
    };
  }
  const columnId = url.pathname.match(/columns\/([^/]+)\/tasks$/)?.[1];
  if (columnId) {
    const page = Number(url.searchParams.get('page'));
    const items = world.samples.filter((sample) => sample.column === columnId).map(task);
    const perPage = Math.ceil(items.length / world.totalPages);
    return { items: items.slice(page * perPage, (page + 1) * perPage), page, size: 100, totalElements: items.length, totalPages: world.totalPages };
  }
  if (url.pathname.endsWith('/task-summaries')) {
    return { workspaceId: WS, items: (url.searchParams.get('taskIds') ?? '').split(',').flatMap((taskId) => find(taskId) ?? []).map(summary) };
  }
  const activityOf = url.pathname.match(/tasks\/([^/]+)\/activity$/)?.[1];
  if (activityOf) return activity(find(activityOf) as Sample);
  if (url.pathname.endsWith('/repositories')) return { repositories: world.repositories };
  if (url.pathname.endsWith('/failures/clusters')) {
    return {
      items: [{
        clusterId: id(9), label: 'AssertionError', count: 3, latestAt: '2026-12-20T10:00:00Z', method: 'VECTOR', similarity: 0.93,
        attempts: [{ failureId: FAILURE, runId: '2010', runAttempt: 1, occurredAt: '2026-12-20T10:00:00Z', method: 'VECTOR', similarity: 0.93 }],
      }],
      hasNext: false,
    };
  }
  // As a server without the feature answers; a test can turn it on.
  if (/\/(resolution|failure-resolutions)$/.test(url.pathname)) throw new ApiError('no route', 404, { code: 'ROUTE_NOT_FOUND' } as never);
  if (url.pathname.endsWith('/failures/cluster')) return { failureId: FAILURE, status: 'PENDING' };
  if (url.pathname.endsWith('/suggested-fix')) throw new ApiError('none', 404, { code: 'CI_SUMMARY_NOT_FOUND', detail: 'still being processed' } as never);
  if (url.pathname === '/api/v1/auth/workspaces' || url.pathname === '/api/v1/workspaces') return [{ id: WS, name: 'Alpha', slug: 'a', role: world.role, createdAt: '' }];
  const detail = find(url.pathname.split('/').at(-1) ?? '');
  if (detail) return { ...task(detail), boardId: detail.title.startsWith('Foreign') ? OTHER_BOARD : BOARD, workspaceId: WS, archived: false, version: 1 };
  return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
}

beforeEach(() => {
  world = { role: 'OWNER', archived: false, samples: SAMPLES, repositories: [], totalPages: 1, fail: () => null, answer: () => undefined };
  paths = [];
  signals = [];
  container = document.createElement('div');
  document.body.append(container);
  root = createRoot(container);
  const request = vi.fn((path: string, init?: RequestInit) => {
    paths.push(path);
    if (init?.signal) signals.push(init.signal);
    return respond(path);
  });
  const auth = { user: { id: 'u-1', email: 'a@example.org', fullName: 'An', avatarUrl: null }, ready: true, sessionGeneration: 1, request };
  vi.spyOn(authModule, 'useAuth').mockReturnValue(auth as unknown as ReturnType<typeof authModule.useAuth>);
});

afterEach(async () => {
  await act(async () => root.unmount());
  container.remove();
  clearSuggestedFixCache();
  vi.restoreAllMocks();
});

const settle = () => act(() => new Promise<void>((resolve) => { setTimeout(resolve, 20); }));
async function open(search = '') {
  await act(async () => root.render(
    <MemoryRouter initialEntries={[`/boards/${BOARD}/ci-analysis${search}`]}>
      <Routes><Route path="/boards/:boardId/ci-analysis" element={<BoardCiAnalysisPage />} /></Routes>
    </MemoryRouter>,
  ));
  await settle();
}
const text = () => container.textContent ?? '';
const rows = () => Array.from(container.querySelectorAll('main a h2')).map((heading) => heading.textContent);
const button = (name: string) => {
  const match = Array.from(container.querySelectorAll('button')).find((item) => (item.getAttribute('aria-label') ?? item.textContent ?? '').startsWith(name));
  if (!match) throw new Error(`Missing button ${name}`);
  return match;
};
const click = async (element: HTMLElement) => {
  await act(async () => element.click());
  await settle();
};
const count = (part: string) => paths.filter((path) => path.includes(part)).length;

describe('BoardCiAnalysisPage', () => {
  it('opens on the failed tasks and counts the tasks with CI in each tab', async () => {
    await open();
    expect(Array.from(container.querySelectorAll('[aria-pressed]')).map((tab) => tab.textContent)).toEqual(['Thất bại1', 'Đạt1', 'Tất cả3']);
    expect(rows()).toEqual(['PR #142Restore the board']);
    expect(text()).toContain('Run #2010 thất bại');
    expect(text()).toContain('fix/board');
    await click(button('Tất cả'));
    expect(rows()).toHaveLength(3);
    expect(text()).not.toContain('No runs here');
    expect(text()).toContain('Chưa có pull request');
    expect(text()).toContain('Đã đọc CI của 4 công việc');
  });

  it('says what is not loaded and reads the next page of the columns on demand', async () => {
    world.totalPages = 2;
    await open();
    expect(text()).toContain('Mới đọc CI của 2/4 công việc');
    await click(button('Đọc thêm công việc'));
    expect(text()).toContain('Đã đọc CI của 4 công việc');
    expect(paths.filter((path) => path.includes('/tasks?page=')).sort()).toEqual([DOING, TODO].flatMap((column) => [0, 1].map((page) => `/api/v1/columns/${column}/tasks?page=${page}&size=100`)).sort());
  });

  it('keeps the other columns when one fails, and does not claim that everything was read', async () => {
    let broken = true;
    world.fail = (path) => (broken && path.includes(TODO) ? new ApiError('busy', 503) : null);
    await open();
    expect(rows()).toHaveLength(1);
    expect(text()).toContain('Không đọc được CI của cột: To do.');
    expect(text()).not.toContain('Đã đọc CI của');
    broken = false;
    await click(button('Thử lại'));
    expect(text()).not.toContain('Không đọc được CI của cột');
    expect(text()).toContain('Đã đọc CI của 4 công việc');
  });

  it('shows an empty list for a board without CI and offers an owner the repository page', async () => {
    world.samples = [SAMPLES[3]];
    await open();
    expect(text()).toContain('Không có công việc nào có CI thất bại.');
    expect(text()).toContain('Bảng này chưa kết nối kho mã nào.');
    expect(container.querySelector(`a[href="/workspaces/${WS}/repositories"]`)).not.toBeNull();
  });

  it('never asks for the connections as a member and finds the repository through a task', async () => {
    world.role = 'MEMBER';
    await open();
    expect(count(`/workspaces/${WS}/repositories`)).toBe(0);
    expect(Array.from(container.querySelectorAll('option')).map((option) => option.textContent)).toEqual(['devflow/web']);
    expect(text()).toContain('lịch sử của 1 công việc');
    expect(text()).toContain('AssertionError');
    // One request serves both the repository and its failed runs.
    expect(count('/activity')).toBe(1);
  });

  it('sends a failed run to grouping', async () => {
    await open();
    await click(button('Gửi phân nhóm'));
    expect(count('/failures/cluster')).toBeGreaterThan(1);
    expect(text()).toContain('Đang chờ phân nhóm');
  });

  it('is read-only on an archived board', async () => {
    world.archived = true;
    await open();
    expect(text()).toContain('Bảng đã lưu trữ.');
    expect(text()).toContain('AssertionError');
    expect(text()).not.toContain('Gửi phân nhóm');
  });

  it('keeps the list when the repositories cannot be read', async () => {
    let broken = true;
    world.fail = (path) => (broken && path.endsWith('/repositories') ? new ApiError('busy', 503) : null);
    await open();
    expect(rows()).toHaveLength(1);
    expect(text()).toContain('Không tải được danh sách kho mã.');
    broken = false;
    await click(button('Thử lại'));
    expect(text()).not.toContain('Không tải được danh sách kho mã.');
  });

  it('opens a failed task with its runs, and goes back without reading the list again', async () => {
    await open();
    const before = count('/tasks?page=');
    await click(container.querySelector<HTMLElement>('main a h2') as HTMLElement);
    expect(container.querySelector('h1')?.textContent).toBe('Restore the board');
    expect(container.querySelector('[data-testid="task-git-activity-section"]')).not.toBeNull();
    expect(container.querySelector(`a[href="/boards/${BOARD}?task=${id(201)}"]`)?.textContent).toBe('Xem công việc');
    await click(Array.from(container.querySelectorAll('a')).find((link) => link.textContent === 'Danh sách PR và CI') as HTMLElement);
    expect(rows()).toHaveLength(1);
    expect(count('/tasks?page=')).toBe(before);
  });

  it('opens a detail by its address without the list, and spends no AI request on a passed run', async () => {
    await open(`?task=${id(202)}`);
    expect(container.querySelector('h1')?.textContent).toBe('Export the report');
    expect(container.querySelector('[data-testid="task-ai-fix-section"]')).toBeNull();
    expect(count('suggested-fix')).toBe(0);
    expect(count('/tasks?page=')).toBe(0);
  });

  it('does not show a task of another board', async () => {
    world.samples = [{ n: 300, column: TODO, title: 'Foreign task', ci: 'FAILED' }];
    await open(`?task=${id(300)}`);
    expect(text()).toContain('Không tìm thấy công việc này trên bảng.');
    expect(text()).not.toContain('Foreign');
  });

  it('tells a missing board from a failed request', async () => {
    world.fail = () => new ApiError('gone', 404);
    await open();
    expect(text()).toContain('Không mở được bảng này');
    await act(async () => root.unmount());
    root = createRoot(container);
    world.fail = () => new ApiError('busy', 503);
    await open();
    expect(text()).toContain('Không tải được bảng');
    world.fail = () => null;
    await click(button('Thử lại'));
    expect(rows()).toHaveLength(1);
  });

  it('says that the browser is offline', async () => {
    await open();
    vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(false);
    await act(async () => { window.dispatchEvent(new Event('offline')); });
    expect(text()).toContain('Bạn đang ngoại tuyến.');
    expect(rows()).toHaveLength(1);
    expect(button('Làm mới').disabled).toBe(true);
  });

  it('cancels its requests on leaving', async () => {
    world.fail = (path) => (path.includes('/tasks?page=') ? new Promise(() => {}) : null);
    await open();
    await act(async () => root.unmount());
    root = createRoot(container);
    expect(signals.every((signal) => signal.aborted)).toBe(true);
  });

  // The review of the page: P01 to P09.
  const OTHER_REPO = id(16);
  const taskIdOf = (path: string) => path.match(/tasks\/([^/?]+)\/activity/)?.[1];
  const link = (name: string) => Array.from(container.querySelectorAll('a')).find((item) => item.textContent === name) as HTMLElement;

  it('names the repository and commit of the run and labels a pull request of another repository on its own (P01)', async () => {
    const failed = SAMPLES[0];
    world.answer = (path) => (path.includes('/task-summaries') ? {
      workspaceId: WS,
      items: path.includes(id(201)) ? [{ ...summary(failed), primaryPr: { ...summary(failed).primaryPr, prNumber: 77, repositoryName: 'devflow/api', sourceBranch: 'fix/api' } }] : [],
    } : undefined);
    await open();
    const row = container.querySelector('main a:has(h2)') as HTMLElement;
    expect(row.querySelector('[data-part="run"]')?.textContent).toMatch(/Run #2010 thất bại.*devflow\/web · ccccccc/);
    expect(row.querySelector('[data-part="run"]')?.textContent).not.toMatch(/api|77/);
    expect(row.querySelector('[data-part="task"]')?.textContent).toContain('PR của công việc: devflow/api · fix/api');
    expect(row.querySelector('[data-part="task"]')?.textContent).not.toContain('devflow/web');
    await click(row);
    expect(text()).toContain('Run #2010: devflow/web · ccccccc');
    expect(text()).toContain('PR của công việc: devflow/api · fix/api');
  });

  it('does not claim full coverage when tasks moved between two pages, and reads anew (P02)', async () => {
    const many = Array.from({ length: 4 }, (_, index): Sample => ({ n: 400 + index, column: TODO, title: `Many ${index}`, ci: 'FAILED' }));
    let order = [0, 1, 2, 3];
    world.samples = many;
    world.answer = (path) => {
      if (!path.includes(`${TODO}/tasks?page=`)) return undefined;
      const page = Number(path.match(/page=(\d+)/)?.[1]);
      return { items: order.slice(page * 2, page * 2 + 2).map((index) => task(many[index])), page, size: 100, totalElements: 4, totalPages: 2 };
    };
    await open();
    order = [3, 0, 1, 2];
    await click(button('Đọc thêm công việc'));
    expect(rows()).toHaveLength(3);
    expect(text()).not.toContain('Đã đọc CI của');
    expect(text()).toContain('Mới đọc CI của 3/4 công việc');
    await click(button('Đọc lại từ đầu'));
    expect(rows()).toHaveLength(4);
    expect(text()).toContain('Đã đọc CI của 4 công việc');
  });

  it('still offers more of the other columns when one column failed (P02)', async () => {
    world.totalPages = 2;
    world.fail = (path) => (path.includes(TODO) ? new ApiError('busy', 503) : null);
    await open();
    expect(text()).toContain('Mới đọc CI của 1/2 công việc ở các cột tải được.');
    await click(button('Đọc thêm công việc'));
    expect(paths).toContain(`/api/v1/columns/${DOING}/tasks?page=1&size=100`);
    expect(text()).toContain('Mới đọc CI của 2/2 công việc ở các cột tải được.');
  });

  it('checks the access again before it shows the kept results (P03)', async () => {
    await open();
    await click(container.querySelector('main a h2') as HTMLElement);
    let answerBoard: (reason: unknown) => void = () => {};
    world.fail = (path) => (path === `/api/v1/boards/${BOARD}` ? new Promise((resolve) => { answerBoard = resolve; }) : null);
    await click(link('Danh sách PR và CI'));
    expect(text()).not.toContain('Restore the board');
    await act(async () => answerBoard(new ApiError('gone', 404)));
    await settle();
    expect(text()).toContain('Không mở được bảng này');
    expect(text()).not.toContain('Restore the board');
  });

  it('checks the board when a task is missing, and stays on it when only the task is gone (P03)', async () => {
    let gone = false;
    world.fail = (path) => (path.endsWith(`/tasks/${id(201)}`) || (gone && path === `/api/v1/boards/${BOARD}`) ? new ApiError('gone', 404) : null);
    await open();
    await click(container.querySelector('main a h2') as HTMLElement);
    expect(text()).toContain('Không tìm thấy công việc này trên bảng.');
    await click(link('Danh sách PR và CI'));
    expect(rows()).toHaveLength(1);
    gone = true;
    await click(container.querySelector('main a h2') as HTMLElement);
    expect(text()).toContain('Không mở được bảng này');
  });

  it('sends nothing to grouping from the detail of an archived board (P04)', async () => {
    world.archived = true;
    await open(`?task=${id(201)}`);
    await click(button('Xem nhóm lỗi'));
    expect(text()).toContain('AssertionError');
    expect(text()).not.toContain('Gửi phân nhóm');
  });

  const crowd = () => Array.from({ length: 200 }, (_, index): Sample => ({ n: 1000 + index, column: index % 2 ? TODO : DOING, title: `T ${index}`, ci: 'FAILED' }));
  const repoOf = (n: number) => ({ repositoryName: `devflow/r${String(n % 50).padStart(2, '0')}`, repositoryId: id(5000 + (n % 50)) });

  it('looks for the repositories of a member in bounded, stable batches (P05)', async () => {
    world.role = 'MEMBER';
    world.samples = crowd();
    const byId = new Map(world.samples.map((sample) => [id(sample.n), sample]));
    world.answer = (path) => {
      if (path.includes('/task-summaries')) {
        return { workspaceId: WS, items: decodeURIComponent(path.split('taskIds=')[1]).split(',').map((taskId) => {
          const sample = byId.get(taskId) as Sample;
          return { ...summary(sample), ci: { ...summary(sample).ci, repositoryName: repoOf(sample.n).repositoryName } };
        }) };
      }
      const sample = byId.get(taskIdOf(path) ?? '');
      if (!sample) return undefined;
      const full = activity(sample);
      return new Promise((resolve) => {
        setTimeout(() => resolve({ ...full, ciRuns: full.ciRuns.map((item) => ({ ...item, ...repoOf(sample.n) })) }), 5 + (sample.n % 4) * 10);
      });
    };
    await open();
    await act(() => new Promise<void>((resolve) => { setTimeout(resolve, 400); }));
    const started = count('/activity');
    expect(started).toBeLessThanOrEqual(20);
    expect(new Set(paths.filter((path) => path.includes('/activity'))).size).toBe(started);
    expect(container.querySelectorAll('option')).toHaveLength(10);
    expect(text()).toContain('Mới tìm trong 10/50 kho mã');
    await click(button('Tìm thêm kho mã'));
    await act(() => new Promise<void>((resolve) => { setTimeout(resolve, 200); }));
    expect(container.querySelectorAll('option')).toHaveLength(20);
    expect(paths.length).toBeLessThan(60);
  });

  it('offers a repository found in the history of a task and says when a history is cut (P06)', async () => {
    world.role = 'MEMBER';
    world.answer = (path) => {
      if (taskIdOf(path) !== id(201)) return undefined;
      const full = activity(SAMPLES[0]);
      return { ...full, totalCiRuns: 12, ciRuns: [...full.ciRuns, { ...full.ciRuns[0], runId: '77', repositoryName: 'devflow/api', repositoryId: OTHER_REPO, failureId: id(17) }] };
    };
    await open();
    const picker = container.querySelector('select') as HTMLSelectElement;
    expect(Array.from(picker.options).map((option) => option.textContent)).toEqual(['devflow/web', 'devflow/api']);
    expect(text()).toContain('lịch sử của 1 công việc');
    expect(link('T-201 (2/12)').getAttribute('href')).toContain(`task=${id(201)}`);
    await act(async () => {
      picker.value = OTHER_REPO;
      picker.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await settle();
    expect(text()).toContain('Run #77 (lần 1)');
    expect(count('/activity')).toBe(1);
  });

  it('asks the AI only after a click, and once even in strict mode (P07)', async () => {
    await act(async () => root.render(
      <StrictMode>
        <MemoryRouter initialEntries={[`/boards/${BOARD}/ci-analysis?task=${id(201)}`]}>
          <Routes><Route path="/boards/:boardId/ci-analysis" element={<BoardCiAnalysisPage />} /></Routes>
        </MemoryRouter>
      </StrictMode>,
    ));
    await settle();
    expect(count('suggested-fix')).toBe(0);
    await click(button('Phân tích bằng AI'));
    expect(count('suggested-fix')).toBe(1);
    expect(container.querySelector('[data-testid="task-ai-fix-section"]')).not.toBeNull();
    await click(button('Tải lại hoạt động Git và CI'));
    expect(count('suggested-fix')).toBe(1);
  });

  it('keeps the tab and moves the focus into the detail and back to the row (P08)', async () => {
    await open();
    await click(button('Đạt'));
    await click(container.querySelector('main a h2') as HTMLElement);
    expect(document.activeElement).toBe(container.querySelector('h1'));
    await click(link('Danh sách PR và CI'));
    expect(button('Đạt').getAttribute('aria-pressed')).toBe('true');
    expect(document.activeElement?.textContent).toContain('Export the report');
  });

  it('shows a failed role lookup and repeats it on refresh (P09)', async () => {
    let broken = true;
    world.fail = (path) => (broken && path.endsWith('/workspaces') ? new ApiError('busy', 503) : null);
    await open();
    expect(text()).toContain('Không xác định được vai trò của bạn');
    expect(count(`/workspaces/${WS}/repositories`)).toBe(0);
    broken = false;
    await click(button('Làm mới'));
    expect(text()).not.toContain('Không xác định được vai trò của bạn');
    expect(count(`/workspaces/${WS}/repositories`)).toBe(1);
  });

  it('lists the waiting texts for an owner and never asks for them as a member', async () => {
    const source = { repositoryName: 'devflow/web', runId: '2010', runAttempt: 1, commitSha: SHA, url: null, occurredAt: '2026-12-20T10:00:00Z', taskId: null };
    const waiting = {
      failureId: FAILURE, summary: 'Set Java 21 in the workflow.', status: 'PENDING', version: 0, source,
      confirmedBy: null, confirmedAt: '2026-12-27T08:00:00Z', approvedBy: null, approvedAt: null,
    };
    world.answer = (path) => (path.endsWith('/failure-resolutions') ? { enabled: true, hasMore: false, items: [waiting] } : undefined);
    await open();
    expect(text()).toContain('Cách sửa chờ duyệt');
    expect(text()).toContain('Set Java 21 in the workflow.');
    await act(async () => root.unmount());
    root = createRoot(container);
    paths.length = 0;
    world.role = 'MEMBER';
    await open();
    expect(text()).not.toContain('Cách sửa chờ duyệt');
    expect(count('/failure-resolutions')).toBe(0);
  });

  it('asks in the detail how the failed run was solved, and changes nothing on an archived board', async () => {
    world.archived = true;
    world.answer = (path) => (path.endsWith('/resolution') ? { enabled: true, grouped: true, canApprove: true, own: null, similar: [] } : undefined);
    await open(`?task=${id(201)}`);
    expect(count(`/failures/${FAILURE}/resolution`)).toBe(1);
    expect(text()).toContain('Lỗi cùng nhóm đã được sửa thế nào');
    expect(container.querySelector('textarea')).toBeNull();
  });

  it.each([
    ['the link back to the list', '', async () => click(Array.from(container.querySelectorAll('a')).find((link) => link.textContent === 'Danh sách PR và CI')!)],
    ['Back to the list', '', async (router: ReturnType<typeof createMemoryRouter>) => { await act(async () => { await router.navigate(-1); }); await settle(); }],
    ['the link to the card', `?task=${id(201)}`, async () => click(Array.from(container.querySelectorAll('a')).find((link) => link.textContent === 'Xem công việc')!)],
  ])('asks before %s drops a written fix', async (_way, target, leave) => {
    HTMLDialogElement.prototype.showModal = function showModal() { this.open = true; };
    HTMLDialogElement.prototype.close = function close() { this.open = false; };
    world.answer = (path) => (path.endsWith('/resolution') ? { enabled: true, grouped: true, canApprove: false, own: null, similar: [] } : undefined);
    const page = `/boards/${BOARD}/ci-analysis`;
    const router = createMemoryRouter([
      { path: '/boards/:boardId/ci-analysis', element: <BoardCiAnalysisPage /> }, { path: '/boards/:boardId', element: <p>board</p> },
    ], { initialEntries: [page, `${page}?task=${id(201)}`], initialIndex: 1 });
    await act(async () => root.render(<RouterProvider router={router} />));
    await settle();
    const unload = () => { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented; };
    const question = () => container.querySelector('[role="alertdialog"]');
    expect(unload()).toBe(false);
    const field = container.querySelector('textarea')!;
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(field, 'Set Java 21');
      field.dispatchEvent(new Event('input', { bubbles: true }));
    });
    expect(unload()).toBe(true);
    await leave(router);
    expect(question()).not.toBeNull();
    await click(button('Tiếp tục sửa'));
    expect(question()).toBeNull();
    expect(container.querySelector('textarea')!.value).toBe('Set Java 21');
    expect(router.state.location.search).toBe(`?task=${id(201)}`);
    await leave(router);
    await click(button('Bỏ thay đổi'));
    expect(container.querySelector('textarea')).toBeNull();
    expect(router.state.location.search).toBe(target);
    expect(unload()).toBe(false);
  });

});
