// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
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
}

let container: HTMLDivElement;
let root: Root;
let world: World;
let paths: string[];
let signals: AbortSignal[];

async function respond(path: string): Promise<unknown> {
  const failure = world.fail(path);
  if (failure) throw failure;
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
  if (url.pathname.endsWith('/failures/cluster')) return { failureId: FAILURE, status: 'PENDING' };
  if (url.pathname.endsWith('/suggested-fix')) throw new ApiError('none', 404, { code: 'CI_SUMMARY_NOT_FOUND', detail: 'still being processed' } as never);
  if (url.pathname === '/api/v1/auth/workspaces' || url.pathname === '/api/v1/workspaces') return [{ id: WS, name: 'Alpha', slug: 'a', role: world.role, createdAt: '' }];
  const detail = find(url.pathname.split('/').at(-1) ?? '');
  if (detail) return { ...task(detail), boardId: detail.title.startsWith('Foreign') ? OTHER_BOARD : BOARD, workspaceId: WS, archived: false, version: 1 };
  return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
}

beforeEach(() => {
  world = { role: 'OWNER', archived: false, samples: SAMPLES, repositories: [], totalPages: 1, fail: () => null };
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
    expect(text()).toContain('Danh sách chỉ gồm kho mã có lần chạy CI');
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

  it('opens a failed task with its runs and the analysis, and goes back without reading the list again', async () => {
    await open();
    const before = count('/tasks?page=');
    await click(container.querySelector<HTMLElement>('main a h2') as HTMLElement);
    expect(container.querySelector('h1')?.textContent).toBe('Restore the board');
    expect(container.querySelector('[data-testid="task-git-activity-section"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="task-ai-fix-section"]')).not.toBeNull();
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
});
