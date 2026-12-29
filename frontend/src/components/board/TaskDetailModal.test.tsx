// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import * as boardApiModule from '../../api/boardApi';
import { ApiError, type TaskDetail } from '../../types/board';
import { clearTaskPullRequests } from '../../stores/taskPullRequestCache';
import { TaskDetailModal } from './TaskDetailModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const baseTask: TaskDetail = {
  id: 'task-1',
  taskKey: 'T-048',
  boardId: 'board-1',
  workspaceId: 'ws-1',
  columnId: 'col-1',
  title: 'Cải thiện giao diện DevFlow',
  description: 'Chi tiết công việc',
  priority: 'HIGH',
  assigneeId: 'user-2',
  dueDate: null,
  position: 0,
  statusCategory: 'IN_PROGRESS',
  labels: [],
  createdAt: '2026-11-20T08:00:00Z',
  updatedAt: '2026-11-25T08:00:00Z',
  version: 2,
  archived: false,
  archivedAt: null,
  archivedBy: null,
};

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

describe('TaskDetailModal', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    if (!HTMLDialogElement.prototype.showModal) {
      HTMLDialogElement.prototype.showModal = function showModal() {
        this.setAttribute('open', '');
      };
    }
    if (!HTMLDialogElement.prototype.close) {
      HTMLDialogElement.prototype.close = function close() {
        this.removeAttribute('open');
      };
    }
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    clearTaskPullRequests();
    vi.restoreAllMocks();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    return vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn(handler) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  it('loads an unlinked task only after activating Pull Request and caches the empty response across reopens', async () => {
    const consoleError = vi.spyOn(console, 'error');
    const reads: string[] = [];
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/pull-request')) {
        reads.push(path);
        return { workspaceId: 'ws-1', taskId: 'task-1', page: 0, hasMore: false, pullRequests: [] };
      }
      if (path.includes('/api/v1/gitci/')) return null;
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    });
    const modal = <TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />;
    const openPullRequest = () => {
      const tab = container!.querySelector<HTMLButtonElement>('[data-testid="task-pull-request-toggle"]');
      expect(tab).not.toBeNull();
      return act(async () => tab!.click());
    };
    await act(async () => root?.render(modal));
    expect(reads).toEqual([]);
    await openPullRequest();
    expect(container!.textContent).toContain('Chưa có Pull Request liên kết.');
    await act(async () => root?.render(null));
    await act(async () => root?.render(modal));
    await openPullRequest();
    expect(reads).toEqual(['/api/v1/gitci/workspaces/ws-1/tasks/task-1/pull-request?page=0']);
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('reauthorizes the Pull Request tab after access returns in the same login', async () => {
    let denied = true;
    let listCalls = 0;
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.endsWith('/pull-request?page=0')) {
        listCalls += 1;
        if (denied) throw new ApiError('Not found', 404, { status: 404, code: 'WORKSPACE_NOT_FOUND' });
        return { workspaceId: 'ws-1', taskId: 'task-1', page: 0, hasMore: false, pullRequests: [] };
      }
      if (path.includes('/api/v1/gitci/')) return null;
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    });
    const modal = <TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />;
    const click = (label: string) => act(async () => {
      const button = Array.from(container!.querySelectorAll<HTMLButtonElement>('button'))
        .find((item) => item.textContent?.trim() === label);
      expect(button).toBeDefined();
      button!.click();
    });
    await act(async () => root?.render(modal));
    await click('Review và check của Pull Request');
    expect(listCalls).toBe(1);
    expect(container!.textContent).toContain('Pull Request không còn khả dụng.');
    await click('Thử tải lại Pull Request');
    expect(listCalls).toBe(2);
    expect(container!.textContent).toContain('Pull Request không còn khả dụng.');
    denied = false;
    await act(async () => root?.render(null));
    await act(async () => root?.render(modal));
    await click('Review và check của Pull Request');
    expect(listCalls).toBe(3);
    expect(container!.textContent).toContain('Chưa có Pull Request liên kết.');
  });

  it('refreshes an expired PR page before selecting details when a reopened task has become unlinked', async () => {
    const consoleError = vi.spyOn(console, 'error');
    const now = vi.spyOn(Date, 'now');
    const openedAt = Date.now();
    now.mockReturnValue(openedAt);
    const reads: string[] = [];
    const pr = { id: 'pr-1', prNumber: 1, title: 'Old PR', status: 'OPEN', repositoryName: 'acme/dev',
      url: 'https://github.com/acme/dev/pull/1' };
    let finishList!: (value: unknown) => void;
    const relinkedPage = new Promise((resolve) => { finishList = resolve; });
    const scope = '/api/v1/gitci/workspaces/ws-1/tasks/task-1';
    const listPath = `${scope}/pull-request?page=0`;
    const detailPath = `${scope}/pull-requests/pr-1/checks`;
    const empty = { workspaceId: 'ws-1', taskId: 'task-1', page: 0, hasMore: false, pullRequests: [] };
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path === listPath) {
        reads.push(path);
        return reads.length === 1 ? { ...empty, pullRequests: [pr] } : relinkedPage;
      }
      if (path === detailPath) {
        reads.push(path);
        return { workspaceId: 'ws-1', taskId: 'task-1', prId: pr.id, headSha: null,
          reviewAvailability: 'UNAVAILABLE', checksAvailability: 'UNAVAILABLE', reviewers: [], checks: [] };
      }
      if (path.includes('/api/v1/gitci/')) return null;
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    });
    const modal = <TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />;
    const open = () => act(async () => {
      const tab = container!.querySelector<HTMLButtonElement>('[data-testid="task-pull-request-toggle"]');
      expect(tab).not.toBeNull();
      tab!.click();
    });
    await act(async () => root?.render(modal));
    await open();
    expect(reads).toEqual([listPath, detailPath]);
    await act(async () => root?.render(null));
    now.mockReturnValue(openedAt + 60_000);
    await act(async () => root?.render(modal));
    await open();
    expect(reads).toEqual([listPath, detailPath, listPath]);
    await act(async () => finishList(empty));
    expect(reads).toEqual([listPath, detailPath, listPath]);
    expect(container!.textContent).toContain('Chưa có Pull Request liên kết.');
    expect(consoleError).not.toHaveBeenCalled();
  });

  it('shows supplied reviewer and check results, retries a partial response, and fetches each selected PR and page once', async () => {
    const reads: string[] = [];
    const repo = 'https://github.com/acme/dev';
    const pr = (id: string, prNumber: number) => ({
      id, prNumber, status: 'OPEN', title: `Review ${id}`, url: `${repo}/pull/${prNumber}`, repositoryName: 'acme/dev',
    });
    let first = true;
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/pull-request')) {
        reads.push(path);
        const isPageOne = path.endsWith('?page=1');
        if (path.includes('?page=')) return {
          workspaceId: 'ws-1', taskId: 'task-1', page: isPageOne ? 1 : 0, hasMore: !isPageOne,
          pullRequests: isPageOne ? [pr('pr-3', 3)] : [pr('pr-1', 1), pr('pr-2', 2)],
        };
        const prId = path.split('/').at(-2);
        const partial = prId === 'pr-1' && first;
        first = false;
        return {
          workspaceId: 'ws-1', taskId: 'task-1', prId, headSha: 'a'.repeat(40),
          reviewAvailability: 'AVAILABLE', checksAvailability: partial ? 'UNAVAILABLE' : 'AVAILABLE',
          reviewers: [{ login: 'ana', state: 'APPROVED' }, { login: 'ben', state: 'CHANGES_REQUESTED' },
            { login: 'cy', state: 'PENDING' }],
          checks: partial ? [] : [
            { id: '12', name: 'Run tests', status: 'completed', conclusion: 'success', durationMillis: 2000,
              logUrl: `${repo}/actions/runs/54/job/12`, checkUrl: `${repo}/runs/12` },
            { id: '13', name: 'Lint', status: 'completed', conclusion: 'failure', durationMillis: null,
              logUrl: `${repo}/actions/runs/54/job/999`, checkUrl: `${repo}/runs/13` },
            { id: '14', name: 'Build', status: 'in_progress', conclusion: null, durationMillis: null,
              logUrl: 'https://github.com:443/acme/dev/actions/runs/54/job/14', checkUrl: 'https://github.com/other/dev/runs/14' },
          ],
        };
      }
      if (path.includes('/api/v1/gitci/')) return null;
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    });
    const modal = <TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />;
    const click = (label: string) => act(async () => {
      const button = Array.from(container!.querySelectorAll<HTMLButtonElement>('button'))
        .find((item) => item.textContent?.trim() === label);
      expect(button).toBeDefined();
      button!.click();
    });
    const panel = () => container!.querySelector('[id$="-pull-request-panel"]:not([hidden])')!;
    await act(async () => root?.render(modal));
    expect(reads).toHaveLength(0);
    await click('Review và check của Pull Request');
    expect(panel().textContent).toContain('Approved');
    expect(panel().textContent).toContain('Changes requested');
    expect(panel().textContent).toContain('Pending');
    expect(panel().textContent).toContain('Hiện không thể tải check runs');
    await click('Thử tải lại đánh giá và checks');
    expect(panel().textContent).toContain('Run tests');
    expect(panel().textContent).toContain('success');
    expect(panel().textContent).toContain('failure');
    expect(panel().textContent).toContain('in_progress');
    expect(panel().textContent).toContain('2 giây');
    expect(Array.from(panel().querySelectorAll('a')).map((link) => [link.textContent?.trim(), link.href, link.rel]))
      .toEqual([
        ['Nhật ký job', `${repo}/actions/runs/54/job/12`, 'noopener noreferrer'],
        ['Trang check trên GitHub', `${repo}/runs/12`, 'noopener noreferrer'],
        ['Trang check trên GitHub', `${repo}/runs/13`, 'noopener noreferrer'],
      ]);
    await act(async () => {
      const select = panel().querySelector('select')!;
      select.value = 'pr-2';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await click('Trang sau');
    await click('Trang trước');
    await act(async () => root?.render(null));
    await act(async () => root?.render(modal));
    await click('Review và check của Pull Request');
    const scope = '/api/v1/gitci/workspaces/ws-1/tasks/task-1';
    expect(reads).toEqual([
      `${scope}/pull-request?page=0`, `${scope}/pull-requests/pr-1/checks`, `${scope}/pull-requests/pr-1/checks`,
      `${scope}/pull-requests/pr-2/checks`, `${scope}/pull-request?page=1`, `${scope}/pull-requests/pr-3/checks`,
    ]);
  });

  it.each([
    ['no failed run', 'SUCCESS', 0],
    ['a failed run', 'FAILED', 1],
  ])('offers an AI fix only for a failed run and asks only after a click: %s', async (_label, status, expected) => {
    const posts: string[] = [];
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/gitci/') && path.includes('/activity')) {
        return {
          workspaceId: baseTask.workspaceId, taskId: baseTask.id, summary: null,
          totalCommits: 0, commits: [], totalPullRequests: 0, pullRequests: [], totalCiRuns: 1,
          ciRuns: [{
            status, providerConclusion: null, runId: '987', runAttempt: 1, commitSha: 'a'.repeat(40),
            repositoryId: null, repositoryName: 'devflow', failureId: null, url: null, startedAt: null, finishedAt: null,
          }],
        };
      }
      if (init?.method === 'POST' && path.includes('suggested-fix')) posts.push(path);
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();
    await settle();

    // Every request counts against the AI quota, so opening the task must not send one.
    expect(posts).toHaveLength(0);
    const ask = Array.from(container!.querySelectorAll('button')).filter((button) => button.textContent?.trim() === 'Phân tích bằng AI');
    expect(ask).toHaveLength(expected);
    await act(async () => { ask[0]?.click(); });
    await settle();
    expect(posts).toHaveLength(expected);
  });

  it('keeps the task open when the comments response is missing its page envelope', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) return [];
      return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    expect(container?.querySelector('#task-detail-title')?.textContent).toContain(baseTask.title);
    expect(container?.textContent).toContain('Không thể tải bình luận');
  });

  it('shows read-only state and resolves comment author names when canEdit is false', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) {
        return {
          items: [{ id: 'c-1', taskId: 'task-1', authorId: 'user-2', content: 'Đã review giao diện', createdAt: '2026-11-25T08:10:00Z', updatedAt: '2026-11-25T08:10:00Z' }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return {
          items: [{ userId: 'user-2', fullName: 'Tiến Lâm', avatarUrl: null }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    expect(container?.textContent).toContain('Chỉ xem');
    expect(container?.textContent).toContain('Tiến Lâm');
    expect(container?.querySelector('button[type="submit"]')).toBeNull();
    expect(container?.querySelector('[data-testid^="task-edit-"]')).toBeNull();
  });

  it('keeps an edit draft on conflict and removes remotely deleted comments on refresh', async () => {
    const comment = {
      id: 'c-1', taskId: baseTask.id, authorId: 'user-1', content: 'Nội dung cũ',
      createdAt: baseTask.createdAt, updatedAt: baseTask.updatedAt, editedAt: baseTask.updatedAt, version: 1,
    };
    let items = [comment];
    const patch = vi.fn(async () => { throw new ApiError('Conflict', 412); });
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (init?.method === 'PATCH') return patch();
      return { items: path.includes('/comments') ? items : [], page: 0, size: 20, totalPages: 1 };
    });
    const props = { taskId: 'task-1', canEdit: true, onClose: vi.fn(), onSaved: vi.fn() };
    await act(async () => root?.render(<TaskDetailModal {...props} />));
    await settle();
    expect(container?.textContent).toContain('Đã chỉnh sửa');
    const click = async (name: string) => {
      const button = Array.from(container?.querySelectorAll('button') ?? []).find((el) => (el.getAttribute('aria-label') ?? el.textContent?.trim()) === name);
      expect(button).toBeDefined();
      await act(async () => button?.click());
    };
    await click('Sửa bình luận');
    const input = container?.querySelector<HTMLTextAreaElement>('textarea[aria-label="Nội dung chỉnh sửa"]');
    expect(input).toBeDefined();
    await act(async () => { if (input) setNativeValue(input, 'Bản nháp của tôi'); });
    items = [{ ...comment, version: 2, content: 'Nội dung mới trên máy chủ' }];
    await click('Lưu bình luận');
    await settle();
    expect(patch).toHaveBeenCalledOnce();
    expect(input?.value).toBe('Bản nháp của tôi');
    expect(container?.textContent).toContain('Nội dung mới trên máy chủ');
    items = [];
    await act(async () => root?.render(<TaskDetailModal {...props} commentsRefreshVersion={1} />));
    await settle();
    expect(container?.textContent).not.toContain('Nội dung mới trên máy chủ');
    expect(input?.value).toBe('Bản nháp của tôi');
  });

  it('reconciles a confirmed send beyond the loaded pages without preserving deleted comments', async () => {
    const makeComment = (position: number, content: string) => ({
      id: `comment-${String(position).padStart(3, '0')}`, taskId: baseTask.id, authorId: 'user-1', content,
      createdAt: new Date(Date.UTC(2026, 11, 12, 8, position)).toISOString(),
      updatedAt: baseTask.updatedAt, editedAt: null, version: 0,
    });
    let thread = Array.from({ length: 60 }, (_, index) => makeComment(index, `Old comment ${index + 1}`));
    const confirmed = makeComment(60, 'Confirmed send on a later page');
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (init?.method === 'POST' && path.endsWith('/comments')) {
        thread.push(confirmed);
        return confirmed;
      }
      const page = Number(new URL(path, 'https://devflow.test').searchParams.get('page'));
      const items = path.includes('/comments') ? thread.slice(page * 20, (page + 1) * 20) : [];
      return { items, page, size: 20, totalElements: thread.length, totalPages: Math.ceil(thread.length / 20) };
    });
    const props = { taskId: baseTask.id, canEdit: true, onClose: vi.fn(), onSaved: vi.fn() };
    const render = async (commentsRefreshVersion: number) => {
      await act(async () => root?.render(<TaskDetailModal {...props} commentsRefreshVersion={commentsRefreshVersion} />));
      await settle();
    };
    await render(0);
    const input = container?.querySelector<HTMLTextAreaElement>('textarea[placeholder^="Nhập bình luận"]');
    expect(input).toBeDefined();
    await act(async () => { if (input) setNativeValue(input, confirmed.content); });
    const send = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.trim() === 'Gửi bình luận');
    expect(send).toBeDefined();
    await act(async () => send?.click());
    expect(container?.textContent).toContain(confirmed.content);

    // The first page loses a row and newer replies push the confirmed comment off the last page.
    thread = thread.slice(1).concat(Array.from({ length: 40 }, (_, index) => makeComment(index + 61, 'New reply')));
    await render(1);
    expect(container?.textContent).toContain(confirmed.content);
    expect(Array.from(container?.querySelectorAll('p') ?? []).some((node) => node.textContent === 'Old comment 1')).toBe(false);
    expect(container?.textContent).not.toContain('Old comment 45');

    thread = thread.filter((comment) => comment.id !== confirmed.id);
    await render(2);
    expect(container?.textContent).not.toContain(confirmed.content);
  });

  it('recovers a confirmed send that shifts into the loaded prefix during refresh', async () => {
    const existing = Array.from({ length: 20 }, (_, index) => ({
      id: `page-boundary-${index}`, taskId: baseTask.id, authorId: 'user-1', content: `Boundary ${index}`,
      createdAt: baseTask.createdAt, updatedAt: baseTask.updatedAt, editedAt: null, version: 0,
    }));
    const confirmed = { ...existing[0], id: 'new-boundary', content: 'Retained across page shift',
      createdAt: baseTask.updatedAt };
    let thread = [...existing];
    let shiftOnOffPageRead = false;
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      // Scope the send to comment routes: the modal also POSTs to the AI suggested-fix endpoint (T-060).
      if (init?.method === 'POST' && path.includes('/comments')) {
        thread.push(confirmed);
        return confirmed;
      }
      if (!path.includes('/comments')) return { items: [], page: 0, totalPages: 0 };
      const page = Number(new URL(path, 'https://devflow.test').searchParams.get('page'));
      if (page === 1 && shiftOnOffPageRead) {
        thread = thread.slice(1);
        shiftOnOffPageRead = false;
      }
      return { items: thread.slice(page * 20, (page + 1) * 20), page, size: 20,
        totalPages: Math.ceil(thread.length / 20), totalElements: thread.length };
    });
    const props = { taskId: baseTask.id, canEdit: true, onClose: vi.fn(), onSaved: vi.fn() };
    const render = async (commentsRefreshVersion: number) => {
      await act(async () => root?.render(<TaskDetailModal {...props} commentsRefreshVersion={commentsRefreshVersion} />));
      await settle();
    };
    await render(0);
    const input = container?.querySelector<HTMLTextAreaElement>('textarea[placeholder^="Nhập bình luận"]');
    expect(input).toBeDefined();
    await act(async () => { if (input) setNativeValue(input, confirmed.content); });
    const send = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.trim() === 'Gửi bình luận');
    expect(send).toBeDefined();
    await act(async () => send?.click());
    await settle();

    shiftOnOffPageRead = true;
    await render(1);
    expect(shiftOnOffPageRead).toBe(false);
    expect(container?.textContent).toContain(confirmed.content);
    expect(container?.textContent).not.toContain('Boundary 0');

    thread = thread.filter((comment) => comment.id !== confirmed.id);
    await render(2);
    expect(container?.textContent).not.toContain(confirmed.content);
  });

  it('gives a moderator only the delete control on another author’s comment', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      return {
        items: path.includes('/comments') ? [{
          id: 'another', taskId: baseTask.id, authorId: 'user-2', content: 'Bình luận của thành viên',
          createdAt: baseTask.createdAt, updatedAt: baseTask.updatedAt, editedAt: null, version: 0,
        }] : [],
        page: 0, size: 20, totalPages: 1,
      };
    });
    const props = { taskId: baseTask.id, canEdit: true, onClose: vi.fn(), onSaved: vi.fn() };
    await act(async () => root?.render(<TaskDetailModal {...props} workspaceRole="MEMBER" />));
    await settle();
    const control = (name: string) => container?.querySelector(`button[aria-label="${name}"]`) ?? null;
    expect(control('Xóa bình luận')).toBeNull();
    await act(async () => root?.render(<TaskDetailModal {...props} workspaceRole="ADMIN" />));
    expect(control('Xóa bình luận')).not.toBeNull();
    expect(control('Sửa bình luận')).toBeNull();
  });

  it('shows archived task detail and hides write controls after a remote archive', async () => {
    let archived = false;
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return { ...baseTask, archived, version: archived ? 3 : 2 };
      return { items: [], page: 0, size: 20, totalPages: 0 };
    });
    const props = { taskId: 'task-1', canEdit: true, onClose: vi.fn(), onSaved: vi.fn(), onArchiveChanged: vi.fn() };
    await act(async () => root?.render(<TaskDetailModal {...props} />));
    await settle();
    expect(container?.textContent).toContain('Lưu trữ thẻ');
    archived = true;
    await act(async () => root?.render(<TaskDetailModal {...props} detailRefreshVersion={1} />));
    await settle();
    expect(container?.textContent).toContain('Chỉ xem');
    expect(container?.textContent).not.toContain('Lưu trữ thẻ');
    expect(container?.querySelector('button[aria-label="Xóa công việc"]')).toBeNull();
  });

  it('brings each message about an invalid save into view and sends nothing', async () => {
    const requests: string[] = [];
    mockAuth(async (path, init) => {
      if (init?.method && init.method !== 'GET') requests.push(`${init.method} ${path}`);
      if (path === '/api/v1/tasks/task-1') return baseTask;
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });
    const scrolledTo: Element[] = [];
    Element.prototype.scrollIntoView = function scrollIntoView() { scrolledTo.push(this); };
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    await act(async () => setNativeValue(container!.querySelector<HTMLInputElement>('input[required]')!, '   '));
    scrolledTo.length = 0;
    for (const attempt of [1, 2]) {
      await act(async () => container!.querySelector<HTMLButtonElement>('button[type="submit"]')!.click());
      expect(scrolledTo).toHaveLength(attempt);
      expect(scrolledTo.at(-1)?.querySelector('[role="alert"]')?.textContent).toContain('Tiêu đề');
    }
    expect(requests).toEqual([]);
    Reflect.deleteProperty(Element.prototype, 'scrollIntoView');
  });

  it('does not send a comment while an input method is composing', async () => {
    const requests: string[] = [];
    mockAuth(async (path, init) => {
      if (init?.method === 'POST') requests.push(path);
      if (init?.method === 'POST') return {
        id: 'comment-1', taskId: 'task-1', authorId: 'user-1', content: 'Chào bạn', mentions: [],
        createdAt: baseTask.createdAt, updatedAt: baseTask.updatedAt, editedAt: null, version: 0,
      };
      if (path === '/api/v1/tasks/task-1') return baseTask;
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    const input = container!.querySelector<HTMLTextAreaElement>('textarea[placeholder^="Nhập bình luận"]')!;
    await act(async () => setNativeValue(input, 'Chào bạn'));
    const press = (isComposing: boolean) => act(async () => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', ctrlKey: true, isComposing, bubbles: true, cancelable: true }));
    });
    await press(true);
    expect(requests).toEqual([]);
    expect(input.value).toBe('Chào bạn');
    await press(false);
    expect(requests).toEqual(['/api/v1/tasks/task-1/comments']);
  });

  it('guards unsaved changes before closing and surfaces 412 save conflict merge', async () => {
    let detailFetchCount = 0;
    const onClose = vi.fn();

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && (!init?.method || init.method === 'GET')) {
        detailFetchCount += 1;
        return detailFetchCount === 1
          ? baseTask
          : { ...baseTask, version: 3, priority: 'URGENT', description: 'Bản cập nhật từ đồng đội' };
      }
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PUT') {
        throw new ApiError('Conflict', 412);
      }
      if (path.includes('/comments')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return { items: [{ userId: 'user-2', fullName: 'Tiến Lâm', avatarUrl: null }], page: 0, size: 20, totalElements: 1, totalPages: 1 };
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} />);
    });
    await settle();

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Tiêu đề bản nháp mới');
    });

    expect(container?.textContent).toContain('Chưa lưu');

    // Submit triggers 412 conflict and shows merge CTA
    const scrolledTo: Element[] = [];
    Element.prototype.scrollIntoView = function scrollIntoView() { scrolledTo.push(this); };
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Nạp bản mới và giữ phần đang sửa');
    expect(scrolledTo.some((element) => element.textContent?.includes('Nạp bản mới và giữ phần đang sửa'))).toBe(true);
    Reflect.deleteProperty(Element.prototype, 'scrollIntoView');

    // Trying to close with unsaved draft opens discard alertdialog instead of closing directly
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Đóng cửa sổ chi tiết"]')?.click();
    });

    expect(onClose).not.toHaveBeenCalled();
    const discardDialog = container?.querySelector('[role="alertdialog"]');
    expect(discardDialog).not.toBeNull();

    const discardBtn = Array.from(discardDialog?.querySelectorAll('button') ?? []).find((btn) => btn.textContent?.includes('Bỏ thay đổi'));
    await act(async () => {
      discardBtn?.click();
    });
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('guards unsaved custom field values before closing and clears the guard once they are saved', async () => {
    const onClose = vi.fn();
    const fieldsWith = (value: string | null) => ({
      taskId: 'task-1',
      boardId: 'board-1',
      fields: [{ fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value, updatedAt: null }],
    });
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path === '/api/v1/tasks/task-1/custom-fields') return fieldsWith(init?.method === 'PUT' ? 'Production' : null);
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });
    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} />);
    });
    await settle();
    const closeModal = () => act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Đóng cửa sổ chi tiết"]')?.click();
    });

    const field = container?.querySelector<HTMLInputElement>('#task-custom-field-f-text');
    await act(async () => { if (field) setNativeValue(field, 'Production'); });
    expect(container?.textContent).toContain('Chưa lưu');
    await closeModal();
    expect(onClose).not.toHaveBeenCalled();
    const dialog = container?.querySelector('[role="alertdialog"]');
    expect(dialog).not.toBeNull();
    // A second close request only dismisses the warning, the typed value stays.
    await closeModal();
    expect(field?.value).toBe('Production');

    await act(async () => {
      Array.from(container?.querySelectorAll('button') ?? [])
        .find((button) => button.textContent?.includes('Lưu trường tùy chỉnh'))?.click();
    });
    await settle();
    expect(container?.textContent).not.toContain('Chưa lưu');
    await closeModal();
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  function mockTaskDetailAuth() {
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected path ${path}`);
    });
  }

  function findDeleteConfirmButtons(dialog: Element | null) {
    return Array.from(dialog?.querySelectorAll('button') ?? []);
  }

  function clickButtonWithText(buttons: HTMLButtonElement[], text: string) {
    return buttons.find((btn) => btn.textContent?.includes(text));
  }

  it('deletes task on confirm and calls onDeleted + onClose', async () => {
    const onDeleted = vi.fn();
    const onClose = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockResolvedValue(undefined);
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    expect(container?.querySelector('button[aria-label="Xóa công việc"]')).not.toBeNull();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();

    const alertDialog = container?.querySelector('[role="alertdialog"]');
    expect(alertDialog).not.toBeNull();
    expect(alertDialog?.textContent).toContain('Xóa công việc này?');
    expect(alertDialog?.textContent).toContain('T-048');
    expect(alertDialog?.textContent).toContain('Cải thiện giao diện DevFlow');

    const deleteBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Xóa công việc');
    await act(async () => {
      deleteBtn?.click();
    });
    await settle();

    expect(boardApiModule.deleteTask).toHaveBeenCalledWith(expect.anything(), 'task-1');
    expect(onDeleted).toHaveBeenCalledWith('task-1');
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(false);
  });

  it('cancel keeps modal open and does not delete', async () => {
    const onDeleted = vi.fn();
    const onClose = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockResolvedValue(undefined);
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();

    const alertDialog = container?.querySelector('[role="alertdialog"]');
    expect(alertDialog).not.toBeNull();

    const cancelBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Hủy');
    await act(async () => {
      cancelBtn?.click();
    });
    await settle();

    expect(container?.querySelector('[role="alertdialog"]')).toBeNull();
    expect(boardApiModule.deleteTask).not.toHaveBeenCalled();
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
  });

  it('hides delete button when canEdit is false', async () => {
    const onDeleted = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockResolvedValue(undefined);
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    expect(container?.querySelector('button[aria-label="Xóa công việc"]')).toBeNull();
    expect(onDeleted).not.toHaveBeenCalled();
  });

  it.each([
    ['ROUTE_CLOSED', false],
    ['RESOURCE_NOT_FOUND', true],
  ])('takes a 404 %s for a deleted task: %s', async (code, gone) => {
    const onDeleted = vi.fn();
    const onClose = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockRejectedValue(
      new ApiError('Not found', 404, { title: 'Not Found', status: 404, code }),
    );
    mockTaskDetailAuth();
    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();
    await act(async () => {
      clickButtonWithText(findDeleteConfirmButtons(container?.querySelector('[role="alertdialog"]')), 'Xóa công việc')?.click();
    });
    await settle();

    expect(onDeleted).toHaveBeenCalledTimes(gone ? 1 : 0);
    expect(onClose).toHaveBeenCalledTimes(gone ? 1 : 0);
    expect(container?.textContent?.includes('Bản triển khai này không hỗ trợ thao tác vừa chọn.')).toBe(!gone);
  });

  it('shows error alert on 409 delete failure and keeps modal open', async () => {
    const onDeleted = vi.fn();
    const onClose = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockRejectedValue(
      new ApiError('Board archived', 409, {
        type: 'about:blank',
        title: 'Board archived',
        status: 409,
        code: 'BOARD_ARCHIVED',
        detail: 'Board is archived',
        instance: '/api/v1/tasks/task-1',
        correlationId: 'c-1',
      }),
    );
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();

    const alertDialog = container?.querySelector('[role="alertdialog"]');
    expect(alertDialog).not.toBeNull();

    const deleteBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Xóa công việc');
    await act(async () => {
      deleteBtn?.click();
    });
    await settle();

    expect(boardApiModule.deleteTask).toHaveBeenCalledWith(expect.anything(), 'task-1');
    expect(container?.querySelector('[role="alertdialog"]')).toBeNull();
    expect(container?.textContent).toContain('Board đang ở trạng thái lưu trữ nên không thể thay đổi. Hãy khôi phục board trước.');
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
  });

  it('shows countdown on 429 delete failure', async () => {
    const onDeleted = vi.fn();
    vi.spyOn(boardApiModule, 'deleteTask').mockRejectedValue(
      new ApiError('Too many requests', 429, {
        type: 'about:blank',
        title: 'Too Many Requests',
        status: 429,
        code: 'RATE_LIMIT_EXCEEDED',
        detail: 'Bạn thao tác quá nhanh.',
        instance: '/api/v1/tasks/task-1',
        correlationId: 'c-1',
        retryAfterSeconds: 3,
      }),
    );
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();

    const alertDialog = container?.querySelector('[role="alertdialog"]');
    const deleteBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Xóa công việc');
    await act(async () => {
      deleteBtn?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Bạn thao tác quá nhanh. Vui lòng thử lại sau 3 giây.');
    expect(container?.textContent).toContain('Thử lại sau 3 giây');
    expect(onDeleted).not.toHaveBeenCalled();
  });

  it('closes only confirmDelete on dialog cancel (Escape) and locks Cancel while DELETE is in flight', async () => {
    const onClose = vi.fn();
    const onDeleted = vi.fn();
    let resolveDelete!: () => void;
    vi.spyOn(boardApiModule, 'deleteTask').mockImplementation(
      () => new Promise<void>((resolve) => { resolveDelete = resolve; }),
    );
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} onDeleted={onDeleted} />);
    });
    await settle();

    // Open delete confirm overlay
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();
    expect(container?.querySelector('[role="alertdialog"]')).not.toBeNull();

    // Dispatch native dialog cancel event (Escape): closes only confirmDelete, never the whole modal
    const dialog = container?.querySelector('dialog');
    await act(async () => {
      dialog?.dispatchEvent(new Event('cancel', { cancelable: true }));
    });
    await settle();
    expect(container?.querySelector('[role="alertdialog"]')).toBeNull();
    expect(onClose).not.toHaveBeenCalled();

    // Re-open confirmDelete and start DELETE request
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa công việc"]')?.click();
    });
    await settle();

    const alertDialog = container?.querySelector('[role="alertdialog"]');
    const confirmDeleteBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Xóa công việc');
    await act(async () => {
      confirmDeleteBtn?.click();
    });

    // While deleting is in flight, Hủy button inside confirmDelete must be disabled and cancel event ignored
    const cancelBtn = clickButtonWithText(findDeleteConfirmButtons(alertDialog), 'Hủy');
    expect(cancelBtn?.disabled).toBe(true);
    await act(async () => {
      dialog?.dispatchEvent(new Event('cancel', { cancelable: true }));
    });
    expect(container?.querySelector('[role="alertdialog"]')).not.toBeNull();
    expect(onClose).not.toHaveBeenCalled();

    await act(async () => {
      resolveDelete();
      await Promise.resolve();
    });
    await settle();
    expect(onDeleted).toHaveBeenCalledWith('task-1');
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('selects a workspace member with the keyboard and sends validated mention ranges', async () => {
    const createComment = vi.spyOn(boardApiModule, 'createTaskComment').mockResolvedValue({
      id: 'c-new',
      taskId: 'task-1',
      authorId: 'user-1',
      content: '@AliceNguyen',
      mentions: [{ userId: 'user-2', start: 0, end: 12 }],
      createdAt: '2026-11-25T08:20:00Z',
      updatedAt: '2026-11-25T08:20:00Z',
      editedAt: null,
      version: 0,
    });
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return {
          items: [{ userId: 'user-2', fullName: 'Alice Nguyen', avatarUrl: null }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const commentInput = container?.querySelector<HTMLTextAreaElement>('textarea[rows="3"]');
    expect(commentInput).not.toBeNull();
    await act(async () => {
      setNativeValue(commentInput as HTMLTextAreaElement, '@Ali');
    });
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));

    const listbox = container?.querySelector('[role="listbox"][aria-label="Gợi ý thành viên để nhắc tên"]');
    expect(listbox).not.toBeNull();
    expect(listbox?.textContent).toContain('Alice Nguyen');

    await act(async () => {
      commentInput?.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown', bubbles: true }));
      commentInput?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', bubbles: true }));
    });
    await settle();

    expect((commentInput as HTMLTextAreaElement).value).toContain('@AliceNguyen');

    const sendButton = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.includes('Gửi bình luận'));
    await act(async () => {
      sendButton?.click();
    });
    await settle();

    expect(createComment).toHaveBeenCalledWith(
      expect.anything(),
      'task-1',
      '@AliceNguyen',
      [{ userId: 'user-2', start: 0, end: 12 }],
    );
  });

  it('highlights only valid saved mention ranges and leaves invalid ranges as text', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) {
        return {
          items: [
            {
              id: 'c-1', taskId: 'task-1', authorId: 'user-2', content: '@Alice please review',
              mentions: [{ userId: 'user-2', start: 0, end: 6 }],
              createdAt: '2026-11-25T08:10:00Z', updatedAt: '2026-11-25T08:10:00Z',
            },
            {
              id: 'c-2', taskId: 'task-1', authorId: 'user-2', content: '@Alice',
              mentions: [{ userId: 'user-2', start: 0, end: 99 }],
              createdAt: '2026-11-25T08:11:00Z', updatedAt: '2026-11-25T08:11:00Z',
            },
          ],
          page: 0, size: 20, totalElements: 2, totalPages: 1,
        };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return {
          items: [{ userId: 'user-2', fullName: 'Alice Nguyen', avatarUrl: null }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit={false} onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const highlights = container?.querySelectorAll('[data-mention="true"]') ?? [];
    expect(highlights).toHaveLength(1);
    expect(highlights[0].textContent).toBe('@Alice');
    expect(container?.textContent).toContain('@Alice please review');
  });

  it('shows mention search failure and still sends a content-only comment', async () => {
    const createComment = vi.spyOn(boardApiModule, 'createTaskComment').mockResolvedValue({
      id: 'c-plain',
      taskId: 'task-1',
      authorId: 'user-1',
      content: 'plain note',
      mentions: [],
      createdAt: '2026-11-25T08:30:00Z',
      updatedAt: '2026-11-25T08:30:00Z',
      editedAt: null,
      version: 0,
    });
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path.includes('/comments')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) throw new Error('network unavailable');
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const commentInput = container?.querySelector<HTMLTextAreaElement>('textarea[rows="3"]');
    await act(async () => {
      setNativeValue(commentInput as HTMLTextAreaElement, '@Al');
    });
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));

    expect(container?.querySelector('#comment-mention-error')?.textContent)
      .toContain('Không tải được danh sách thành viên');

    await act(async () => {
      setNativeValue(commentInput as HTMLTextAreaElement, 'plain note');
    });
    const sendButton = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.includes('Gửi bình luận'));
    await act(async () => {
      sendButton?.click();
    });
    await settle();

    expect(createComment).toHaveBeenCalledWith(expect.anything(), 'task-1', 'plain note', []);
  });

  it('merges refreshed label metadata while a dirty draft keeps an unchanged task version', async () => {
    let detailFetchCount = 0;
    const renamedLabel = { id: 'label-1', name: 'Backend mới', color: '#111111' };
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') {
        detailFetchCount += 1;
        return detailFetchCount === 1 ? baseTask : { ...baseTask, labels: [renamedLabel] };
      }
      if (path === '/api/v1/boards/board-1/labels') return [renamedLabel];
      if (path.includes('/comments')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/activity')) {
        return { items: [], page: 0, size: 10, totalElements: 0, totalPages: 0 };
      }
      if (path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} detailRefreshVersion={0} />,
      );
    });
    await settle();
    expect(container?.textContent).not.toContain('Backend mới');

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector<HTMLInputElement>('input[required]') as HTMLInputElement;
    await act(async () => {
      setNativeValue(titleInput, 'Bản nháp đang sửa');
    });

    await act(async () => {
      root?.render(
        <TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} detailRefreshVersion={1} />,
      );
    });
    await settle();
    await settle();

    expect(container?.textContent).toContain('Backend mới');
    expect((container?.querySelector<HTMLInputElement>('input[required]') as HTMLInputElement).value)
      .toBe('Bản nháp đang sửa');
    expect(container?.textContent).not.toContain('Công việc đã được cập nhật ở nơi khác');
  });

  it('toggles task watcher subscription state and displays watcher count and cap errors (T-065)', async () => {
    let watching = false;
    let watcherIds = ['user-2'];
    let rejectWithCap = false;

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path === '/api/v1/tasks/task-1/checklist-items') return [];
      if (path === '/api/v1/tasks/task-1/watchers' && !init?.method) {
        return { taskId: 'task-1', watcherCount: watcherIds.length, watching, watcherIds };
      }
      if (path === '/api/v1/tasks/task-1/watchers' && init?.method === 'POST') {
        if (rejectWithCap) {
          throw new ApiError('Limit reached', 409, { code: 'WATCHER_LIMIT_REACHED' });
        }
        watching = true;
        watcherIds = ['user-2', 'user-1'];
        return { taskId: 'task-1', watcherCount: watcherIds.length, watching, watcherIds };
      }
      if (path === '/api/v1/tasks/task-1/watchers' && init?.method === 'DELETE') {
        watching = false;
        watcherIds = ['user-2'];
        return undefined;
      }
      if (path.includes('/labels')) return [];
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const toggle = container?.querySelector<HTMLButtonElement>('[data-testid="task-watcher-toggle"]');
    expect(toggle).not.toBeNull();
    expect(toggle?.getAttribute('aria-pressed')).toBe('false');
    expect(toggle?.textContent).toContain('Theo dõi');
    expect(container?.querySelector('[data-testid="task-watcher-count"]')?.textContent).toBe('1');

    // Subscribe -> watching=true, count=2
    await act(async () => toggle?.click());
    await settle();
    expect(toggle?.getAttribute('aria-pressed')).toBe('true');
    expect(toggle?.textContent).toContain('Đang theo dõi');
    expect(container?.querySelector('[data-testid="task-watcher-count"]')?.textContent).toBe('2');

    // Unsubscribe -> watching=false, count=1
    await act(async () => toggle?.click());
    await settle();
    expect(toggle?.getAttribute('aria-pressed')).toBe('false');
    expect(container?.querySelector('[data-testid="task-watcher-count"]')?.textContent).toBe('1');

    // Cap conflict displays safe localized error without flipping state
    rejectWithCap = true;
    await act(async () => toggle?.click());
    await settle();
    expect(toggle?.getAttribute('aria-pressed')).toBe('false');
    expect(container?.textContent).toContain('tối đa 100 người theo dõi');
  });

  it('shows retry fallback instead of zero when initial watcher load fails and retries cleanly (T-065)', async () => {
    let watcherAttempts = 0;
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path === '/api/v1/tasks/task-1/checklist-items') return [];
      if (path === '/api/v1/tasks/task-1/watchers' && !init?.method) {
        watcherAttempts += 1;
        if (watcherAttempts === 1) {
          throw new ApiError('Service unavailable', 503);
        }
        return { taskId: 'task-1', watcherCount: 3, watching: true, watcherIds: ['user-1', 'user-2', 'user-3'] };
      }
      if (path.includes('/labels')) return [];
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const toggle = container?.querySelector<HTMLButtonElement>('[data-testid="task-watcher-toggle"]');
    expect(toggle?.textContent).toContain('Thử tải theo dõi');
    expect(toggle?.getAttribute('aria-pressed')).toBeNull();
    expect(container?.querySelector('[data-testid="task-watcher-count"]')?.textContent).toBe('–');

    // Clicking retries GET /watchers instead of blindly firing POST
    await act(async () => toggle?.click());
    await settle();
    expect(watcherAttempts).toBe(2);
    expect(toggle?.getAttribute('aria-pressed')).toBe('true');
    expect(toggle?.textContent).toContain('Đang theo dõi');
    expect(container?.querySelector('[data-testid="task-watcher-count"]')?.textContent).toBe('3');
  });

  it('aborts in-flight watcher toggle mutation cleanly on unmount without updating unmounted state (T-065)', async () => {
    let capturedSignal: AbortSignal | undefined;
    let resolveToggle!: () => void;
    const pendingToggle = new Promise<void>((resolve) => {
      resolveToggle = resolve;
    });
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1') return baseTask;
      if (path === '/api/v1/tasks/task-1/checklist-items') return [];
      if (path === '/api/v1/tasks/task-1/watchers' && !init?.method) {
        return { taskId: 'task-1', watcherCount: 1, watching: true, watcherIds: ['user-1'] };
      }
      if (path === '/api/v1/tasks/task-1/watchers' && init?.method === 'DELETE') {
        capturedSignal = init.signal ?? undefined;
        return pendingToggle;
      }
      if (path.includes('/labels')) return [];
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const toggle = container?.querySelector<HTMLButtonElement>('[data-testid="task-watcher-toggle"]');
    await act(async () => { toggle?.click(); });
    expect(capturedSignal).toBeDefined();
    expect(capturedSignal?.aborted).toBe(false);

    await act(async () => {
      root?.unmount();
      root = null;
    });
    expect(capturedSignal?.aborted).toBe(true);

    await act(async () => { resolveToggle(); });
    await settle();
  });

  it('validates startDate <= dueDate inline and saves startDate on PUT update (T-074)', async () => {
    const putPayloads: Array<Record<string, unknown>> = [];
    const onSaved = vi.fn();
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && !init?.method) {
        return {
          ...baseTask,
          blockedByCount: 0,
          blocked: false,
          startDate: '2026-12-05T09:00:00.000Z',
          dueDate: '2026-12-10T17:00:00.000Z',
        };
      }
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PUT') {
        const body = JSON.parse(String(init.body)) as Record<string, unknown>;
        putPayloads.push(body);
        return {
          ...baseTask,
          blockedByCount: 0,
          blocked: false,
          version: 3,
          startDate: body.startDate as string | null,
          dueDate: body.dueDate as string | null,
        };
      }
      if (path.includes('/checklist-items') || path.includes('/labels') || path.includes('/attachments')) return [];
      if (path.includes('/links')) return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      if (path.includes('/watchers')) return { taskId: 'task-1', watcherCount: 0, watching: false, watcherIds: [] };
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      return {};
    });

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={onSaved} />);
    });
    await settle();

    const startInput = container?.querySelector<HTMLInputElement>('#task-start-input');
    const dueInput = container?.querySelector<HTMLInputElement>('#task-due-input');
    expect(startInput).not.toBeNull();
    expect(dueInput).not.toBeNull();

    // Inverted range rejected client-side without PUT request.
    await act(async () => {
      setNativeValue(startInput as HTMLInputElement, '2026-12-18T10:00');
      setNativeValue(dueInput as HTMLInputElement, '2026-12-12T10:00');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Ngày bắt đầu phải trước hoặc bằng hạn hoàn thành.');
    expect(putPayloads).toHaveLength(0);

    // Valid range persists via PUT.
    await act(async () => {
      setNativeValue(startInput as HTMLInputElement, '2026-12-06T09:00');
      setNativeValue(dueInput as HTMLInputElement, '2026-12-12T10:00');
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[type="submit"]')?.click();
    });
    await settle();

    expect(putPayloads).toHaveLength(1);
    expect(putPayloads[0].startDate).toBe(new Date('2026-12-06T09:00').toISOString());
    expect(putPayloads[0].dueDate).toBe(new Date('2026-12-12T10:00').toISOString());
    expect(onSaved).toHaveBeenCalledTimes(1);
  });

  it('steps through the tasks of the list and asks before it drops a draft', async () => {
    mockTaskDetailAuth();
    const onSelectTask = vi.fn();
    const render = (taskOrder?: string[]) => act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} onSelectTask={onSelectTask} taskOrder={taskOrder} />);
    });
    const step = (label: string) => container!.querySelector<HTMLButtonElement>(`header button[aria-label="${label}"]`);
    await render();
    await settle();
    expect(step('Công việc sau')).toBeNull();

    await render(['task-1', 'task-2']);
    expect(step('Công việc trước')!.disabled).toBe(true);
    await act(async () => step('Công việc sau')!.click());
    expect(onSelectTask).toHaveBeenCalledExactlyOnceWith('task-2');

    await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')!.click());
    await act(async () => setNativeValue(container!.querySelector<HTMLInputElement>('#task-title-input')!, 'Bản nháp'));
    await act(async () => step('Công việc sau')!.click());
    expect(onSelectTask).toHaveBeenCalledTimes(1);
    expect(container!.querySelector('#discard-title')).not.toBeNull();
  });

  it('shows the acceptance criteria under the description, outside the tabs', async () => {
    mockTaskDetailAuth();
    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />);
    });
    await settle();

    const description = container!.querySelector('[data-testid="task-description-text"]')!;
    const checklist = container!.querySelector('[data-testid="task-checklist-section"]')!;
    const discussion = container!.querySelector('#task-discussion-title')!;
    expect(description.compareDocumentPosition(checklist) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(checklist.compareDocumentPosition(discussion) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(checklist.closest('[role="tabpanel"]')).toBeNull();
    expect(Array.from(container!.querySelectorAll('[role="tab"]')).map((tab) => tab.textContent)).toEqual(['Tệp', 'Lịch sử']);
  });

  it('preserves unsaved edits and restores keyboard focus when cancelling the discard safeguard via button or Escape', async () => {
    const onClose = vi.fn();
    mockTaskDetailAuth();

    await act(async () => {
      root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} />);
    });
    await settle();

    await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
    const titleInput = container?.querySelector<HTMLInputElement>('input[required]') as HTMLInputElement;
    await act(async () => {
      titleInput.focus();
      setNativeValue(titleInput, 'Bản nháp giữ focus');
    });

    const dialog = container?.querySelector('dialog') as HTMLDialogElement;
    await act(async () => {
      dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
    });
    await act(async () => {
      await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    });

    expect(onClose).not.toHaveBeenCalled();
    const discardDialog = container?.querySelector('[role="alertdialog"]');
    expect(discardDialog).not.toBeNull();
    const continueBtn = Array.from(discardDialog?.querySelectorAll('button') ?? [])
      .find((btn) => btn.textContent?.includes('Tiếp tục sửa'));
    expect(continueBtn).toBeDefined();
    expect(document.activeElement).toBe(continueBtn);

    expect(titleInput.closest('[inert]')).not.toBeNull();
    const discardBtn = discardDialog?.querySelector('button:last-child');
    continueBtn?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true, cancelable: true }));
    expect(document.activeElement).toBe(discardBtn);
    discardBtn?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true }));
    expect(document.activeElement).toBe(continueBtn);

    // Cancel via "Tiếp tục sửa" button keeps edits and restores focus to the edited field.
    await act(async () => {
      continueBtn?.click();
    });
    await act(async () => {
      await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    });

    expect(container?.querySelector('[role="alertdialog"]')).toBeNull();
    expect(onClose).not.toHaveBeenCalled();
    expect(titleInput.value).toBe('Bản nháp giữ focus');
    expect(document.activeElement).toBe(titleInput);

    // Cancel again via Escape inside the discard overlay keeps edits and restores focus.
    await act(async () => {
      dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
    });
    await act(async () => {
      await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    });
    const reopenDiscard = container?.querySelector('[role="alertdialog"]');
    expect(reopenDiscard).not.toBeNull();
    await act(async () => {
      reopenDiscard?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true }));
    });
    await act(async () => {
      await new Promise<void>((resolve) => requestAnimationFrame(() => requestAnimationFrame(() => resolve())));
    });

    expect(container?.querySelector('[role="alertdialog"]')).toBeNull();
    expect(onClose).not.toHaveBeenCalled();
    expect(titleInput.value).toBe('Bản nháp giữ focus');
    expect(document.activeElement).toBe(titleInput);
  });

  it('opens for reading and edits the title and the description behind their buttons', async () => {
    const saves: Array<Record<string, unknown>> = [];
    let fail = true;
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1' && init?.method === 'PUT') {
        saves.push(JSON.parse(String(init.body)));
        if (fail) throw new ApiError('Down', 503, { status: 503 });
        return { ...baseTask, ...saves.at(-1), version: baseTask.version + 1 };
      }
      if (path === '/api/v1/tasks/task-1') return { ...baseTask, description: 'Đọc **trước**' };
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    const testId = (id: string) => container!.querySelector<HTMLButtonElement>(`[data-testid="${id}"]`);
    const button = (text: string) => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent?.trim() === text)!;

    expect(container!.querySelector('#task-title-input')).toBeNull();
    expect(container!.querySelector('#task-description')).toBeNull();
    expect(testId('task-description-text')?.querySelector('strong')?.textContent).toBe('trước');

    await act(async () => testId('task-edit-title')!.click());
    await act(async () => testId('task-edit-description')!.click());
    await act(async () => setNativeValue(container!.querySelector<HTMLInputElement>('#task-title-input')!, 'Tên mới'));
    const description = container!.querySelector<HTMLTextAreaElement>('#task-description')!;
    await act(async () => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')!.set!.call(description, 'Mô tả mới');
      description.dispatchEvent(new Event('input', { bubbles: true }));
    });

    // A failed save keeps both editors open with everything that was typed.
    await act(async () => button('Lưu tiêu đề').click());
    await settle();
    expect(container!.querySelector('[role="alert"]')).not.toBeNull();
    expect(container!.querySelector<HTMLInputElement>('#task-title-input')!.value).toBe('Tên mới');
    expect(container!.querySelector<HTMLTextAreaElement>('#task-description')!.value).toBe('Mô tả mới');

    // Cancel gives up one of them only.
    await act(async () => button('Hủy').click());
    expect(container!.querySelector('#task-title-input')).toBeNull();
    fail = false;
    await act(async () => button('Lưu mô tả').click());
    await settle();
    expect(saves.at(-1)).toMatchObject({ title: baseTask.title, description: 'Mô tả mới' });
    expect(container!.querySelector('#task-description')).toBeNull();
    expect(testId('task-description-text')?.textContent).toContain('Mô tả mới');
  });

  it('keeps unsaved configuration when its panel closes, and closes the panel before the task', async () => {
    const onClose = vi.fn();
    mockTaskDetailAuth();
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} />));
    await settle();
    const panel = () => container!.querySelector('[data-testid="task-config-panel"]')!.parentElement!;
    const escape = () => act(async () => { container!.querySelector('dialog')!.dispatchEvent(new Event('cancel', { cancelable: true })); });
    expect(panel().hidden).toBe(true);
    await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="task-configure"]')!.click());
    expect(panel().hidden).toBe(false);
    const priority = container!.querySelector<HTMLSelectElement>('#task-priority-select')!;
    await act(async () => {
      priority.value = 'URGENT';
      priority.dispatchEvent(new Event('change', { bubbles: true }));
    });
    await escape();
    expect(panel().hidden).toBe(true);
    expect(onClose).not.toHaveBeenCalled();
    expect(container!.querySelector('[role="alertdialog"]')).toBeNull();
    expect(container!.querySelector('footer')?.textContent).toContain('Cấu hình có thay đổi chưa lưu');
    expect(priority.value).toBe('URGENT');
    // The task itself still says what is saved, and closing it warns.
    expect(container!.querySelector('[data-testid="task-meta-summary"]')?.textContent).not.toContain('Khẩn cấp');
    await escape();
    expect(container!.querySelector('[role="alertdialog"]')).not.toBeNull();
    expect(onClose).not.toHaveBeenCalled();

    // The Escape key itself takes the same way, because a browser may close a dialog without a cancelable event.
    await act(async () => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent?.trim() === 'Tiếp tục sửa')!.click());
    const key = new KeyboardEvent('keydown', { key: 'Escape', bubbles: true, cancelable: true });
    await act(async () => { priority.dispatchEvent(key); });
    expect(key.defaultPrevented).toBe(true);
    expect(container!.querySelector('[role="alertdialog"]')).not.toBeNull();
  });

  it('does not clear a date that is only half typed', async () => {
    const saves: string[] = [];
    mockAuth(async (path, init) => {
      if (init?.method === 'PUT') saves.push(path);
      if (path === '/api/v1/tasks/task-1') return { ...baseTask, dueDate: '2026-12-30T10:00:00Z' };
      return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
    });
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="task-configure"]')!.click());
    const due = container!.querySelector<HTMLInputElement>('#task-due-input')!;
    await act(async () => setNativeValue(due, ''));
    Object.defineProperty(due, 'validity', { value: { badInput: true } });
    await act(async () => Array.from(container!.querySelectorAll('button')).find((item) => item.textContent?.trim() === 'Lưu thuộc tính')!.click());
    expect(saves).toEqual([]);
    expect(container!.querySelector('[data-testid="task-config-panel"] [role="alert"]')).not.toBeNull();
  });

  it('moves the task to another column from its configuration', async () => {
    mockTaskDetailAuth();
    const onMoveTask = vi.fn(async () => undefined);
    const columns = [{ id: baseTask.columnId, name: 'Chờ làm' }, { id: 'col-9', name: 'Hoàn tất' }];
    await act(async () => root?.render(<TaskDetailModal taskId="task-1" canEdit columns={columns} onMoveTask={onMoveTask} onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    expect(container!.querySelector('[data-testid="task-detail-status"]')?.textContent).toBe('Chờ làm');
    const select = container!.querySelector<HTMLSelectElement>('#task-column-select')!;
    await act(async () => {
      select.value = 'col-9';
      select.dispatchEvent(new Event('change', { bubbles: true }));
    });
    expect(onMoveTask).toHaveBeenCalledWith('task-1', 'col-9');
  });

  it('restores focus to the opener button on Escape, shows header label chips, and preserves DEC-023 255/5000 limits (PR-3)', async () => {
    const opener = document.createElement('button');
    opener.textContent = 'Mở công việc';
    document.body.appendChild(opener);
    opener.focus();
    expect(document.activeElement).toBe(opener);

    const onClose = vi.fn();
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-1') {
        return {
          ...baseTask,
          labels: [
            { id: 'lbl-1', name: 'Backend', color: '#0f766e' },
            { id: 'lbl-2', name: 'Urgent', color: '#b42318' },
          ],
        };
      }
      if (path.includes('/checklist-items') || path.includes('/labels') || path.includes('/attachments')) return [];
      if (path.includes('/links')) return { taskId: 'task-1', blockedByCount: 0, blocked: false, blocks: [], blockedBy: [] };
      if (path.includes('/watchers')) return { taskId: 'task-1', watcherCount: 0, watching: false, watcherIds: [] };
      if (path.includes('/comments') || path.includes('/activity') || path.includes('/members')) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      return {};
    });

    try {
      await act(async () => {
        root?.render(<TaskDetailModal taskId="task-1" canEdit onClose={onClose} onSaved={vi.fn()} />);
      });
      await settle();

      const headerLabels = container?.querySelector('[data-testid="task-detail-header-labels"]');
      expect(headerLabels?.textContent).toContain('Backend');
      expect(headerLabels?.textContent).toContain('Urgent');

      await act(async () => container?.querySelector<HTMLButtonElement>('[data-testid="task-edit-title"]')?.click());
      const titleInput = container?.querySelector<HTMLInputElement>('input[maxlength="255"]');
      const commentBox = container?.querySelector<HTMLTextAreaElement>('textarea[maxlength="5000"]');
      expect(titleInput).not.toBeNull();
      expect(commentBox).not.toBeNull();

      const dialog = container?.querySelector('dialog') as HTMLDialogElement;
      await act(async () => {
        dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
      });
      expect(onClose).toHaveBeenCalledTimes(1);
      expect(document.activeElement).toBe(opener);
    } finally {
      opener.remove();
    }
  });

  describe('with a written fix of a CI failure', () => {
    const [ws, id, failureId, repositoryId, nextId] = [1, 2, 3, 4, 5].map((n) => `0000000${n}-0000-4000-8000-000000000000`);
    const onClose = vi.fn();
    const onSelectTask = vi.fn();
    const field = () => container!.querySelector<HTMLTextAreaElement>('[data-testid="ci-resolution-card"] textarea')!;
    const question = () => container!.querySelector('#discard-title');
    const press = async (label: string) => {
      await act(async () => Array.from(container!.querySelectorAll('button')).find((item) => (item.getAttribute('aria-label') ?? item.textContent?.trim()) === label)!.click());
      await settle();
    };
    const unload = () => { const event = new Event('beforeunload', { cancelable: true }); window.dispatchEvent(event); return event.defaultPrevented; };
    const open = async (value: string) => {
      onClose.mockClear();
      onSelectTask.mockClear();
      mockAuth(async (path) => {
        if (path === `/api/v1/tasks/${id}`) return { ...baseTask, id, workspaceId: ws };
        if (path.endsWith('/resolution')) return { enabled: true, grouped: true, canApprove: false, own: null, similar: [] };
        if (path.includes(`/tasks/${id}/activity?commitsLimit`)) {
          return {
            workspaceId: ws, taskId: id, summary: null, totalCommits: 0, commits: [], totalPullRequests: 0, pullRequests: [], totalCiRuns: 1,
            ciRuns: [{ status: 'FAILED', providerConclusion: null, runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), repositoryId, repositoryName: 'org/api', failureId, url: null, startedAt: null, finishedAt: null }],
          };
        }
        return { items: [], page: 0, totalPages: 0, totalElements: 0 };
      });
      await act(async () => root?.render(<TaskDetailModal taskId={id} canEdit onClose={onClose} onSaved={vi.fn()} onSelectTask={onSelectTask} taskOrder={[id, nextId]} />));
      await settle();
      act(() => {
        Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(field(), value);
        field().dispatchEvent(new Event('input', { bubbles: true }));
      });
    };
    const ways: [string, () => Promise<void>, () => void][] = [
      ['Escape', async () => {
        await act(async () => { container!.querySelector('dialog')!.dispatchEvent(new Event('cancel', { cancelable: true })); });
      }, () => expect(onClose).toHaveBeenCalledTimes(1)],
      ['the close button', () => press('Đóng cửa sổ chi tiết'), () => expect(onClose).toHaveBeenCalledTimes(1)],
      ['the next task', () => press('Công việc sau'), () => expect(onSelectTask).toHaveBeenCalledWith(nextId)],
    ];

    it.each(ways)('asks before %s drops it', async (_way, leave, left) => {
      await open('Set Java 21');
      await leave();
      expect(question()).not.toBeNull();
      await press('Tiếp tục sửa');
      expect(question()).toBeNull();
      expect(field().value).toBe('Set Java 21');
      expect(onClose).not.toHaveBeenCalled();
      expect(onSelectTask).not.toHaveBeenCalled();
      await leave();
      await press('Bỏ thay đổi');
      left();
      // Given up: nothing is left to ask about.
      expect(field().value).toBe('');
      expect(unload()).toBe(false);
    });

    it('asks before the browser leaves, and not without a text', async () => {
      await open('Set Java 21');
      expect(unload()).toBe(true);
      await open('');
      expect(unload()).toBe(false);
      await press('Đóng cửa sổ chi tiết');
      expect(question()).toBeNull();
      expect(onClose).toHaveBeenCalledTimes(1);
    });
  });

  it('saves how a CI failure was solved without saving the task or nesting a form', async () => {
    const consoleError = vi.spyOn(console, 'error');
    const [ws, id, failureId, repositoryId] = [1, 2, 3, 4].map((n) => `0000000${n}-0000-4000-8000-000000000000`);
    const writes: string[] = [];
    mockAuth(async (path, init) => {
      if (init?.method && init.method !== 'GET' && !path.endsWith('/suggested-fix')) writes.push(`${init.method} ${path}`);
      if (path === `/api/v1/tasks/${id}`) return { ...baseTask, id, workspaceId: ws };
      if (path.endsWith('/resolution')) {
        if (init?.method !== 'PUT') return { enabled: true, grouped: true, canApprove: false, own: null, similar: [] };
        return {
          failureId, ...(JSON.parse(String(init.body)) as object), status: 'PENDING', version: 0, confirmedBy: null,
          confirmedAt: '2026-12-27T08:00:00Z', approvedBy: null, approvedAt: null,
          source: { repositoryName: 'org/api', runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), url: null, occurredAt: '2026-12-27T08:00:00Z', taskId: null },
        };
      }
      if (path.includes(`/tasks/${id}/activity?commitsLimit`)) {
        return {
          workspaceId: ws, taskId: id, summary: null, totalCommits: 0, commits: [], totalPullRequests: 0, pullRequests: [], totalCiRuns: 1,
          ciRuns: [{ status: 'FAILED', providerConclusion: null, runId: '7', runAttempt: 1, commitSha: 'a'.repeat(40), repositoryId, repositoryName: 'org/api', failureId, url: null, startedAt: null, finishedAt: null }],
        };
      }
      return { items: [], page: 0, totalPages: 0, totalElements: 0 };
    });
    await act(async () => root?.render(<TaskDetailModal taskId={id} canEdit onClose={vi.fn()} onSaved={vi.fn()} />));
    await settle();
    const card = container!.querySelector('[data-testid="ci-resolution-card"]')!;
    const field = card.querySelector('textarea')!;
    act(() => {
      Object.getOwnPropertyDescriptor(HTMLTextAreaElement.prototype, 'value')?.set?.call(field, 'Set Java 21 in the workflow.');
      field.dispatchEvent(new Event('input', { bubbles: true }));
    });
    await act(async () => Array.from(card.querySelectorAll('button')).find((item) => item.textContent === 'Lưu cách sửa')?.click());
    await settle();
    expect(writes).toEqual([`PUT /api/v1/gitci/workspaces/${ws}/failures/${failureId}/resolution`]);
    expect(card.textContent).toContain('Chờ duyệt');
    expect(consoleError.mock.calls.filter(([message]) => String(message).includes('descendant') || String(message).includes('nested'))).toEqual([]);
  });

});
