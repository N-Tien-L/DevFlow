// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as boardApi from '../api/boardApi';
import * as authModule from '../auth/AuthProvider';
import * as boardSyncModule from '../hooks/useBoardSync';
import * as notificationSyncModule from '../hooks/useNotificationSync';
import type { BoardMutationMessage } from '../realtime/boardMutation';
import { clearTaskPullRequests, getTaskPullRequestKey, loadPullRequestPage, useTaskPullRequestCache } from '../stores/taskPullRequestCache';
import { ApiError } from '../types/board';
import BoardPage from './BoardPage';

const drag = vi.hoisted(() => ({ current: null as Partial<Record<'onDragStart' | 'onDragOver' | 'onDragEnd', (event: never, manager: never) => void>> | null }));

vi.mock('@dnd-kit/react', () => ({
  DragDropProvider: ({ children, ...handlers }: { children: React.ReactNode }) => {
    drag.current = handlers;
    return <div>{children}</div>;
  },
  useDroppable: () => ({ ref: () => undefined, isDropTarget: false }),
}));
vi.mock('@dnd-kit/react/sortable', () => ({
  isSortable: () => false,
  useSortable: () => ({
    ref: () => undefined,
    handleRef: () => undefined,
    isDragging: false,
    isDropTarget: false,
  }),
}));

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_ID = '11111111-1111-4111-8111-111111111111';
const BOARD_ID = '22222222-2222-4222-8222-222222222222';
const OTHER_WS = '88888888-8888-4888-8888-888888888888';
const OTHER_BOARD = '99999999-9999-4999-8999-999999999999';
const COL_ID = '33333333-3333-4333-8333-333333333333';
const TASK_1 = '44444444-4444-4444-8444-444444444444';
const TASK_2 = '55555555-5555-4555-8555-555555555555';
const SHA = 'd'.repeat(40);

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 25)));

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

describe('BoardPage Git & CI integration', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let capturedOnMessage: ((msg: BoardMutationMessage) => void) | null = null;
  let capturedOnStatus: ((status: boardSyncModule.BoardConnectionStatus) => void) | null = null;
  let capturedOnConnected: ((reconnected: boolean) => void) | undefined;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    capturedOnMessage = null;
    capturedOnStatus = null;

    vi.spyOn(notificationSyncModule, 'useNotificationSync').mockImplementation(() => undefined);
    vi.spyOn(boardSyncModule, 'useBoardSync').mockImplementation((options) => {
      capturedOnMessage = options.onMessage;
      capturedOnStatus = options.onStatus;
      capturedOnConnected = options.onConnected;
      return { status: 'connected', retry: vi.fn() };
    });
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    clearTaskPullRequests();
    sessionStorage.clear();
    vi.restoreAllMocks();
  });

  function setupAuthMock(options?: { failGitSummaries?: boolean; ciStatusRef?: { current: 'FAILED' | 'SUCCESS' }; denied?: { current: boolean }; secondColumn?: string }) {
    const columnFetchCalls: string[] = [];
    const summaryFetchCalls: string[] = [];

    const request = vi.fn(async (path: string) => {
      if (path === '/api/v1/auth/workspaces') {
        return [WS_ID, OTHER_WS].map((id) => ({ id, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-11-27T08:00:00Z' }));
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: BOARD_ID, workspaceId: WS_ID, name: 'Sprint 4', description: null, archived: false, updatedAt: '2026-11-27T08:00:00Z' }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        if (options?.denied?.current) throw new ApiError('Resource not found', 404, { status: 404, code: 'RESOURCE_NOT_FOUND' });
        return {
          id: BOARD_ID,
          workspaceId: WS_ID,
          name: 'Sprint 4',
          description: null,
          archived: false,
          createdAt: '2026-11-27T08:00:00Z',
          updatedAt: '2026-11-27T08:00:00Z',
          columns: [
            { id: COL_ID, boardId: BOARD_ID, name: 'In Progress', position: 0, statusCategory: 'IN_PROGRESS' },
            ...(options?.secondColumn ? [{ id: options.secondColumn, boardId: BOARD_ID, name: 'Review', position: 1, statusCategory: 'IN_REVIEW' }] : []),
          ],
        };
      }
      if (path === `/api/v1/boards/${OTHER_BOARD}`) {
        return { id: OTHER_BOARD, workspaceId: OTHER_WS, name: 'Other board', archived: false, columns: [] };
      }
      if (options?.secondColumn && path.startsWith(`/api/v1/columns/${options.secondColumn}/tasks`)) {
        return { items: [], page: 0, size: 50, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/columns/${COL_ID}/tasks`)) {
        columnFetchCalls.push(path);
        return {
          items: [
            { id: TASK_1, taskKey: 'T-026', columnId: COL_ID, title: 'Render Git badges', priority: 'HIGH', assigneeId: null, dueDate: null, position: 0, statusCategory: 'IN_PROGRESS', labels: [], version: 1 },
            { id: TASK_2, taskKey: 'T-027', columnId: COL_ID, title: 'Clean task without git', priority: 'LOW', assigneeId: null, dueDate: null, position: 1, statusCategory: 'IN_PROGRESS', labels: [], version: 1 },
          ],
          page: 0, size: 50, totalElements: 2, totalPages: 1,
        };
      }
      if (path.startsWith(`/api/v1/gitci/workspaces/${WS_ID}/task-summaries`)) {
        summaryFetchCalls.push(path);
        if (options?.failGitSummaries) {
          throw new ApiError('GitCI unavailable', 503);
        }
        const status = options?.ciStatusRef?.current ?? 'FAILED';
        return {
          workspaceId: WS_ID,
          items: [
            {
              taskId: TASK_1,
              commitCount: 2,
              latestCommit: {
                sha: SHA,
                shortSha: 'ddddddd',
                messagePreview: 'feat: badges',
                url: `https://github.com/devflow/web/commit/${SHA}`,
                committedAt: '2026-11-27T09:00:00Z',
                repositoryName: 'devflow/web',
              },
              prCount: 1,
              openPrCount: 1,
              primaryPr: {
                prNumber: 26,
                title: 'T-026 PR',
                status: 'OPEN',
                url: 'https://github.com/devflow/web/pull/26',
                sourceBranch: 'feat/t-026',
                updatedAt: '2026-11-27T09:05:00Z',
                repositoryName: 'devflow/web',
              },
              ci: {
                status,
                providerConclusion: status === 'FAILED' ? 'failure' : 'success',
                failedRunCount: status === 'FAILED' ? 1 : 0,
                runId: '501',
                runAttempt: 1,
                commitSha: SHA,
                repositoryName: 'devflow/web',
                url: 'https://github.com/devflow/web/actions/runs/501/attempts/1',
                finishedAt: '2026-11-27T09:06:00Z',
                staleForLatestCommit: false,
              },
            },
          ],
        };
      }
      throw new Error(`Unexpected request ${path}`);
    });

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      completeOAuthLogin: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(async () => 'token'),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });

    return { columnFetchCalls, summaryFetchCalls };
  }

  function TestBoardRoute({ remount }: { remount: boolean }) {
    const navigate = useNavigate();
    const { pathname, state } = useLocation();
    return <>
      <button type="button" onClick={() => void navigate(`/boards/${OTHER_BOARD}`)}>Open other board</button>
      <button type="button" onClick={() => void navigate(-1)}>Go back</button>
      <output data-testid="history-state">{JSON.stringify(state)}</output>
      {remount ? <BoardPage key={pathname} /> : <BoardPage />}
    </>;
  }

  /** `remount` mounts a new page for each address, as the app does. */
  function renderBoard(remount = false) {
    return act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes>
            <Route path="/boards/:boardId?" element={<TestBoardRoute remount={remount} />} />
          </Routes>
        </MemoryRouter>,
      );
    });
  }

  it.each(['BOARD_UPDATED', 'BOARD_DELETED'] as const)('evicts affected listed and unlisted tasks on %s', async (type) => {
    const denied = { current: false };
    setupAuthMock({ denied });
    await renderBoard();
    await settle();
    await act(async () => capturedOnStatus?.('connected'));
    const listed = getTaskPullRequestKey(1, 'user-1', WS_ID, TASK_1, BOARD_ID);
    const archived = getTaskPullRequestKey(1, 'user-1', WS_ID, 'unlisted-archived', BOARD_ID);
    const sibling = getTaskPullRequestKey(1, 'user-1', WS_ID, TASK_2, 'sibling-board');
    const separate = getTaskPullRequestKey(1, 'user-1', OTHER_WS, 'other-task', OTHER_BOARD);
    const payload = (key: typeof listed) => ({
      workspaceId: key.workspaceId, taskId: key.taskId, page: 0, hasMore: false, pullRequests: [],
    });
    for (const scope of [listed, sibling, separate]) {
      await loadPullRequestPage(scope, 0, vi.fn().mockResolvedValue(payload(scope)));
    }
    let finish!: (value: ReturnType<typeof payload>) => void;
    const old = loadPullRequestPage(archived, 0, vi.fn().mockReturnValue(new Promise(resolve => { finish = resolve; })));
    denied.current = type === 'BOARD_UPDATED';
    const receive = capturedOnMessage;
    if (!denied.current) {
      await act(async () => Array.from(container!.querySelectorAll('button'))
        .find((button) => button.textContent === 'Open other board')!.click());
      await settle();
      expect(container?.textContent).toContain('Other board');
    }
    await act(async () => receive?.({
      schemaVersion: 1, eventId: 'board-terminal', type, boardId: BOARD_ID,
      occurredAt: '2026-11-27T09:10:00Z', correlationId: 'corr', actorId: null,
      data: { taskId: null, columnId: null, sourceColumnId: null, destinationColumnId: null, fromPosition: null,
        toPosition: null, affectedColumnIds: [], changedFields: [], refresh: ['BOARD'] },
    }));
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));
    finish(payload(archived));
    await old;
    const tasks = useTaskPullRequestCache.getState().tasks;
    expect(tasks.has(listed.id)).toBe(false);
    expect(tasks.has(archived.id)).toBe(false);
    expect(tasks.has(sibling.id)).toBe(type === 'BOARD_DELETED');
    expect(tasks.has(separate.id)).toBe(true);
    if (type === 'BOARD_DELETED') expect(container?.textContent).toContain('Other board');
  });

  it.each(['dismissing', 'choosing another board'] as const)('names the deleted board after the next one has loaded, until %s', async (leaving) => {
    setupAuthMock({});
    await renderBoard(true);
    await settle();
    await act(async () => capturedOnStatus?.('connected'));
    const notice = () => container?.querySelector('[data-testid="board-deleted-notice"]');
    await act(async () => capturedOnMessage?.({
      schemaVersion: 1, eventId: 'board-gone', type: 'BOARD_DELETED', boardId: BOARD_ID,
      occurredAt: '2026-11-27T09:10:00Z', correlationId: 'corr', actorId: null,
      data: { taskId: null, columnId: null, sourceColumnId: null, destinationColumnId: null, fromPosition: null,
        toPosition: null, affectedColumnIds: [], changedFields: [], refresh: ['BOARD'] },
    }));
    await settle();
    // The notice survives both redirects.
    expect(container?.textContent).toContain('Render Git badges');
    expect(notice()?.textContent).toMatch(/^Board “.+” đã bị xóa\.$/);
    if (leaving === 'dismissing') await act(async () => notice()!.querySelector('button')!.click());
    else {
      await act(async () => Array.from(container!.querySelectorAll('button'))
        .find((button) => button.textContent === 'Open other board')!.click());
      await settle();
      expect(container?.textContent).toContain('Other board');
    }
    expect(notice()).toBeNull();
  });

  it('does not bring the name of a deleted board back through the browser history', async () => {
    setupAuthMock({});
    await renderBoard(true);
    await settle();
    await act(async () => capturedOnStatus?.('connected'));
    const pressed = async (label: string) => {
      await act(async () => Array.from(container!.querySelectorAll('button')).find((button) => button.textContent === label)!.click());
      await settle();
    };
    await act(async () => capturedOnMessage?.({
      schemaVersion: 1, eventId: 'board-gone', type: 'BOARD_DELETED', boardId: BOARD_ID,
      occurredAt: '2026-11-27T09:10:00Z', correlationId: 'corr', actorId: null,
      data: { taskId: null, columnId: null, sourceColumnId: null, destinationColumnId: null, fromPosition: null,
        toPosition: null, affectedColumnIds: [], changedFields: [], refresh: ['BOARD'] },
    }));
    await settle();
    expect(container?.querySelector('[data-testid="board-deleted-notice"]')).not.toBeNull();
    expect(container?.querySelector('[data-testid="history-state"]')?.textContent).toBe('null');
    await pressed('Open other board');
    await pressed('Go back');
    expect(container?.textContent).toContain('Render Git badges');
    expect(container?.querySelector('[data-testid="board-deleted-notice"]')).toBeNull();
  });

  describe('releasing a drag', () => {
    const SECOND = '66666666-6666-4666-8666-666666666666';
    const stop = vi.fn();

    /** Drags the first card over the end of its column, then lets go at a point with these elements under it. */
    async function release(under: (board: HTMLElement) => Element[], options: { kind?: 'task' | 'column'; init?: MouseEventInit } = {}) {
      setupAuthMock({ secondColumn: SECOND });
      const move = vi.spyOn(boardApi, 'moveTask').mockResolvedValue(undefined as never);
      await renderBoard();
      await settle();
      await act(async () => { capturedOnStatus?.('connected'); capturedOnConnected?.(false); });
      // Dragging starts once the first sync after connecting is done.
      const locked = () => container!.querySelector<HTMLButtonElement>('article button[aria-label^="Kéo"]')?.disabled ?? true;
      for (let tries = 0; tries < 60 && locked(); tries += 1) await settle();
      expect(locked()).toBe(false);
      const board = container!.querySelector<HTMLElement>('[aria-label="Kanban board"]')!;
      const titles = () => Array.from(board.querySelectorAll('article h3')).map((item) => item.textContent);
      const before = titles();
      const operation = {
        source: { data: options.kind === 'column' ? { kind: 'column', columnId: COL_ID } : { kind: 'task', taskId: TASK_1, columnId: COL_ID } },
        // The library keeps the last position and target that it has processed.
        position: { current: { x: 400, y: 300 } },
        target: { data: { kind: 'column', columnId: COL_ID } },
      };
      const event = new MouseEvent('pointerup', { bubbles: true, clientX: 420, clientY: 310, ...options.init });
      const end = (canceled: boolean) => drag.current!.onDragEnd!({ canceled, operation, nativeEvent: event } as never, {} as never);
      let ended = false;
      stop.mockReset().mockImplementation(({ canceled }: { canceled: boolean }) => { ended = true; end(canceled); });
      await act(async () => drag.current!.onDragStart!({ operation } as never, { actions: { stop } } as never));
      await act(async () => drag.current!.onDragOver!({ operation, preventDefault: vi.fn() } as never, {} as never));
      if (options.kind !== 'column') expect(titles()).toEqual([...before].reverse());
      document.elementsFromPoint = vi.fn(() => under(board));
      await act(async () => {
        document.body.dispatchEvent(event);
        if (!ended) end(false);
      });
      expect(document.elementsFromPoint).toHaveBeenCalledWith(event.clientX, event.clientY);
      await settle();
      Reflect.deleteProperty(document, 'elementsFromPoint');
      return { move, titles, before };
    }
    const layer = (className: string) => Object.assign(document.createElement('div'), { className });

    it.each([
      ['outside the board', () => []],
      ['over something that covers the board', (board: HTMLElement) => [layer('df-utilities'), board.querySelector('section')!, board]],
    ])('puts the card back when it is released %s', async (_, under) => {
      const { move, titles, before } = await release(under);
      expect(stop).toHaveBeenCalledWith(expect.objectContaining({ canceled: true }));
      expect(move).not.toHaveBeenCalled();
      expect(titles()).toEqual(before);
    });

    it('cancels a column that is released outside the board', async () => {
      await release(() => [], { kind: 'column' });
      expect(stop).toHaveBeenCalledWith(expect.objectContaining({ canceled: true }));
    });

    it('moves the card to the column under the pointer, not to the last one that was processed', async () => {
      const dragged = document.createElement('div');
      dragged.setAttribute('data-dnd-dragging', 'true');
      const { move } = await release((board) => [dragged, board.querySelectorAll('section')[1], board]);
      expect(stop).not.toHaveBeenCalled();
      expect(move).toHaveBeenCalledTimes(1);
      expect(move).toHaveBeenCalledWith(expect.anything(), TASK_1, SECOND, 0);
    });

    it('keeps the processed target when the card is released in its column', async () => {
      const { move } = await release((board) => [board.querySelector('section')!, board]);
      expect(move).toHaveBeenCalledWith(expect.anything(), TASK_1, COL_ID, 1);
    });
  });

  it('refreshes badges on CARD_UPDATED(gitActivity) without refetching columns and preserves badges across filters (RT-07, UI-09)', async () => {
    const ciStatusRef = { current: 'FAILED' as 'FAILED' | 'SUCCESS' };
    const { columnFetchCalls, summaryFetchCalls } = setupAuthMock({ ciStatusRef });

    await renderBoard();
    await settle();
    await settle();

    expect(container?.textContent).toContain('CI lỗi');
    expect(container?.textContent).toContain('#26');
    expect(columnFetchCalls).toHaveLength(1);
    expect(summaryFetchCalls).toHaveLength(1);

    const pullRequestPage = (taskId: string) => vi.fn().mockResolvedValue({
      workspaceId: WS_ID, taskId, page: 0, hasMore: false, pullRequests: [],
    });
    const pageOne = pullRequestPage(TASK_1);
    const pageTwo = pullRequestPage(TASK_2);
    const taskOne = getTaskPullRequestKey(1, 'user-1', WS_ID, TASK_1, BOARD_ID);
    const taskTwo = getTaskPullRequestKey(1, 'user-1', WS_ID, TASK_2, BOARD_ID);
    await loadPullRequestPage(taskOne, 0, pageOne);
    await loadPullRequestPage(taskTwo, 0, pageTwo);

    // Emit STOMP CARD_UPDATED with changedFields=['gitActivity'] -> updates badge to CI đạt WITHOUT refetching column tasks
    ciStatusRef.current = 'SUCCESS';
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-git-1',
        type: 'CARD_UPDATED',
        boardId: BOARD_ID,
        occurredAt: '2026-11-27T09:10:00Z',
        correlationId: 'corr-1',
        actorId: null,
        data: {
          taskId: TASK_1,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID],
          changedFields: ['gitActivity'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
    });
    // Wait past 150ms debounce
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 210)));

    expect(container?.textContent).toContain('CI đạt');
    expect(columnFetchCalls).toHaveLength(1); // Zero structural column refetch!
    expect(summaryFetchCalls).toHaveLength(2);
    expect(summaryFetchCalls[1]).toContain(TASK_1);
    await loadPullRequestPage(taskOne, 0, pageOne);
    await loadPullRequestPage(taskTwo, 0, pageTwo);
    expect(pageOne).toHaveBeenCalledTimes(2);
    expect(pageTwo).toHaveBeenCalledTimes(1);

    // Filter board by keyword -> matching card retains its badges without triggering extra GitCI fetch
    const searchInput = container?.querySelector<HTMLInputElement>('#board-task-search');
    await act(async () => {
      if (searchInput) setNativeValue(searchInput, 'T-026');
    });
    expect(container?.textContent).toContain('CI đạt');
    expect(container?.textContent).not.toContain('Clean task without git');
    expect(summaryFetchCalls).toHaveLength(2);
  });

  it('keeps Kanban board interactive with non-blocking degraded banner when GitCI returns 503 (OPS-01, OPS-02)', async () => {
    setupAuthMock({ failGitSummaries: true });

    await renderBoard();
    await settle();
    await settle();

    // Kanban cards still render cleanly
    expect(container?.textContent).toContain('Render Git badges');
    expect(container?.textContent).toContain('Clean task without git');

    // Non-blocking degraded banner appears with retry button
    const banner = container?.querySelector('[data-testid="gitci-degraded-banner"]');
    expect(banner).not.toBeNull();
    expect(banner?.textContent).toContain('Bảng Kanban vẫn hoạt động bình thường');
    expect(banner?.querySelector('button')?.textContent).toContain('Thử tải lại');
  });

  it('avoids full board GitCI refetch on routine CARD_UPDATED and refreshes only affected task subset on CARD_MOVED', async () => {
    const { summaryFetchCalls } = setupAuthMock();

    await renderBoard();
    await settle();
    await settle();
    expect(summaryFetchCalls).toHaveLength(1);

    // Routine title edit (CARD_UPDATED without gitActivity) -> ZERO extra GitCI summary fetch
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-title-edit-1',
        type: 'CARD_UPDATED',
        boardId: BOARD_ID,
        occurredAt: '2026-11-27T09:11:00Z',
        correlationId: 'corr-2',
        actorId: 'user-2',
        data: {
          taskId: TASK_1,
          columnId: COL_ID,
          sourceColumnId: null,
          destinationColumnId: null,
          fromPosition: null,
          toPosition: null,
          affectedColumnIds: [COL_ID],
          changedFields: ['title'],
          refresh: ['TASK_LISTS', 'TASK_DETAIL'],
        },
      });
    });
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));
    expect(summaryFetchCalls).toHaveLength(1);

    // CARD_MOVED -> refreshes ONLY the moved task subset (not both TASK_1 and TASK_2)
    await act(async () => {
      capturedOnMessage?.({
        schemaVersion: 1,
        eventId: 'evt-move-1',
        type: 'CARD_MOVED',
        boardId: BOARD_ID,
        occurredAt: '2026-11-27T09:12:00Z',
        correlationId: 'corr-3',
        actorId: null,
        data: {
          taskId: TASK_1,
          columnId: COL_ID,
          sourceColumnId: COL_ID,
          destinationColumnId: COL_ID,
          fromPosition: 0,
          toPosition: 1,
          affectedColumnIds: [COL_ID],
          changedFields: ['columnId'],
          refresh: ['TASK_LISTS'],
        },
      });
    });
    await act(() => new Promise<void>((resolve) => setTimeout(resolve, 350)));
    expect(summaryFetchCalls).toHaveLength(2);
    expect(summaryFetchCalls[1]).toContain(TASK_1);
    expect(summaryFetchCalls[1]).not.toContain(TASK_2);
  });
});
