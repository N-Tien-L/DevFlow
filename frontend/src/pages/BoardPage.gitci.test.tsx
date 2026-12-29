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
import { I18nProvider } from '../i18n/I18nProvider';
import { ApiError } from '../types/board';
import BoardPage from './BoardPage';

const drag = vi.hoisted(() => ({ current: null as Partial<Record<'onDragStart' | 'onDragOver' | 'onDragEnd', (event: never, manager: never) => void>> | null }));

/** Only used by tests that restore the real useBoardSync. */
const stomp = vi.hoisted(() => ({ clients: [] as import('@stomp/stompjs').StompConfig[] }));
vi.mock('@stomp/stompjs', async (original) => ({
  ...await original<typeof import('@stomp/stompjs')>(),
  Client: class {
    connected = false;
    constructor(config: import('@stomp/stompjs').StompConfig) { stomp.clients.push(config); }
    activate() { /* The test plays the server. */ }
    async deactivate() { /* Nothing to close. */ }
    subscribe() { /* Nothing arrives by itself. */ }
  },
}));

vi.mock('@dnd-kit/react', () => ({
  DragDropProvider: ({ children, ...handlers }: { children: React.ReactNode }) => {
    drag.current = handlers;
    return <div>{children}</div>;
  },
  useDraggable: () => ({ ref: () => undefined, handleRef: () => undefined, isDragging: false }),
}));
vi.mock('@dnd-kit/react/sortable', () => ({
  isSortable: (item: { initialIndex?: number } | null) => item?.initialIndex !== undefined,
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
    localStorage.clear();
    vi.restoreAllMocks();
  });

  function setupAuthMock(options?: { failGitSummaries?: boolean; ciStatusRef?: { current: 'FAILED' | 'SUCCESS' }; denied?: { current: boolean }; secondColumn?: string; lost?: { status: 403 | 404; workspaces?: 'none'; hold?: Promise<void> }; deletion?: Promise<void> }) {
    const columnFetchCalls: string[] = [];
    const summaryFetchCalls: string[] = [];

    const request = vi.fn(async (path: string, init?: RequestInit) => {
      const lost = options?.denied?.current ? options.lost : undefined;
      if (init?.method === 'DELETE' && path === `/api/v1/boards/${BOARD_ID}` && options?.deletion) return options.deletion;
      if (path === '/api/v1/auth/workspaces') {
        if (lost?.workspaces === 'none') return [];
        return [WS_ID, OTHER_WS].map((id) => ({ id, name: 'DevFlow', slug: 'devflow', role: 'OWNER', createdAt: '2026-11-27T08:00:00Z' }));
      }
      if (path.startsWith(`/api/v1/auth/workspaces/${WS_ID}/members`)) {
        return { items: [], page: 0, size: 20, totalElements: 0, totalPages: 0 };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_ID}/boards`)) {
        return {
          items: [{ id: lost ? OTHER_BOARD : BOARD_ID, workspaceId: WS_ID, name: lost ? 'Other board' : 'Sprint 4', description: null, archived: false, updatedAt: '2026-11-27T08:00:00Z' }],
          page: 0, size: 20, totalElements: 1, totalPages: 1,
        };
      }
      if (path === `/api/v1/boards/${BOARD_ID}`) {
        if (options?.denied?.current) {
          await lost?.hold;
          const status = lost?.status ?? 404;
          throw new ApiError('Resource not found', status, { status, code: 'RESOURCE_NOT_FOUND' });
        }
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
      <button type="button" onClick={() => void navigate(`/boards/${BOARD_ID}`)}>Open first board</button>
      <button type="button" onClick={() => void navigate(-1)}>Go back</button>
      <output data-testid="history-state">{JSON.stringify(state)}</output>
      {remount ? <BoardPage key={pathname} /> : <BoardPage />}
    </>;
  }

  /** `remount` mounts a new page for each address, as the app does. */
  function renderBoard(remount = false, locale: 'vi' | 'en' = 'vi') {
    return act(async () => {
      root?.render(
        <I18nProvider initialLocale={locale}><MemoryRouter initialEntries={[`/boards/${BOARD_ID}`]}>
          <Routes>
            <Route path="/boards/:boardId?" element={<TestBoardRoute remount={remount} />} />
          </Routes>
        </MemoryRouter></I18nProvider>,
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

  describe('losing the open board on the split stack', () => {
    const wait = (ms: number) => act(() => new Promise<void>((resolve) => setTimeout(resolve, ms)));
    const unavailable = () => container?.querySelector('[data-testid="board-unavailable-notice"]');
    const named = () => container?.querySelector('[data-testid="board-deleted-notice"]');
    const press = async (label: string) => {
      await act(async () => Array.from(container!.querySelectorAll('button')).find((button) => button.textContent?.trim() === label)!.click());
      await settle();
    };
    const server = () => stomp.clients.at(-1)!;
    const connect = () => act(async () => { await server().beforeConnect?.({} as never); server().onConnect?.({} as never); });
    /** The gateway closes the socket, accepts the next one, refuses the subscription, and Board answers 403 or 404. */
    const lose = async (denied: { current: boolean }) => {
      denied.current = true;
      await act(async () => server().onWebSocketClose?.({} as never));
      await connect();
      await act(async () => server().onStompError?.({ headers: { message: 'STOMP_SUBSCRIPTION_DENIED', status: '403' } } as never));
      await wait(700);
      await settle();
    };

    beforeEach(() => {
      stomp.clients.length = 0;
      vi.mocked(boardSyncModule.useBoardSync).mockRestore();
    });

    it.each([404, 403] as const)('says that the board is not available after %i, without its name, until dismissed', async (status) => {
      const denied = { current: false };
      setupAuthMock({ denied, lost: { status } });
      await renderBoard(true);
      await settle();
      await connect();
      await wait(700);
      expect(unavailable()).toBeNull();
      await lose(denied);
      expect(container?.textContent).toContain('Other board');
      expect(unavailable()?.textContent).toBe('Board không còn tồn tại hoặc bạn không có quyền truy cập.');
      expect(named()).toBeNull();
      expect(Object.values(sessionStorage).join()).not.toContain('Sprint 4');
      await act(async () => unavailable()!.querySelector('button')!.click());
      expect(unavailable()).toBeNull();
    });

    it('tells a user who was removed from their only workspace', async () => {
      const denied = { current: false };
      setupAuthMock({ denied, lost: { status: 403, workspaces: 'none' } });
      await renderBoard(true);
      await settle();
      await connect();
      await lose(denied);
      expect(unavailable()).not.toBeNull();
    });

    it('ends with the choice of another board and does not come back', async () => {
      const denied = { current: false };
      setupAuthMock({ denied, lost: { status: 404 } });
      await renderBoard(true);
      await settle();
      await connect();
      await lose(denied);
      denied.current = false;
      await press('Open first board');
      expect(unavailable()).toBeNull();
      await press('Go back');
      expect(container?.textContent).toContain('Other board');
      expect(unavailable()).toBeNull();
    });

    it('stays silent for a wrong link and for a manual switch', async () => {
      const denied = { current: true };
      setupAuthMock({ denied, lost: { status: 404 } });
      await renderBoard(true);
      await settle();
      await lose(denied);
      expect(container?.textContent).toContain('Other board');
      expect(unavailable()).toBeNull();

      denied.current = false;
      await press('Open first board');
      await connect();
      denied.current = true;
      await act(async () => server().onWebSocketClose?.({} as never));
      await connect();
      await press('Open other board');
      await wait(700);
      expect(unavailable()).toBeNull();
    });

    it('keeps only the name when the deletion event came first', async () => {
      const denied = { current: false };
      let answer!: () => void;
      setupAuthMock({ denied, lost: { status: 404, hold: new Promise<void>((resolve) => { answer = resolve; }) } });
      await renderBoard();
      await settle();
      let deliver!: (body: string) => void;
      await act(async () => {
        await server().beforeConnect?.({} as never);
        const { Client } = await import('@stomp/stompjs');
        const subscribe = vi.spyOn(Client.prototype, 'subscribe').mockImplementation((topic, callback) => {
          if (!topic.endsWith('/presence')) deliver = (body) => callback({ body } as never);
          return {} as never;
        });
        server().onConnect?.({} as never);
        subscribe.mockRestore();
      });
      denied.current = true;
      await wait(500);
      // The 404 of a running reload arrives in the same moment as the event.
      await act(async () => { deliver(JSON.stringify({
        schemaVersion: 1, eventId: '77777777-7777-4777-8777-777777777777', type: 'BOARD_DELETED', boardId: BOARD_ID,
        occurredAt: '2026-11-27T09:10:00Z', correlationId: '77777777-7777-4777-8777-777777777778', actorId: null,
        data: { taskId: null, columnId: null, sourceColumnId: null, destinationColumnId: null, fromPosition: null,
          toPosition: null, affectedColumnIds: [], changedFields: [], refresh: ['BOARD'] },
      })); answer(); });
      await wait(700);
      expect(named()?.textContent).toBe('Board “Sprint 4” đã bị xóa.');
      expect(unavailable()).toBeNull();
    });

    it('does not tell the person who deletes the board that it is unavailable', async () => {
      const denied = { current: false };
      let finish!: () => void;
      setupAuthMock({ denied, lost: { status: 404 }, deletion: new Promise<void>((resolve) => { finish = resolve; }) });
      await renderBoard(true);
      await settle();
      await connect();
      await wait(700);
      await press('Cài đặt board');
      await wait(100);
      const confirm = container!.querySelector<HTMLInputElement>('#board-settings-confirm-name')!;
      await act(async () => setNativeValue(confirm, 'Sprint 4'));
      await press('Xóa board vĩnh viễn');
      await lose(denied);
      expect(unavailable()).toBeNull();
      await act(async () => finish());
      await settle();
      expect(container?.textContent).toContain('Other board');
      expect(unavailable()).toBeNull();
    });
  });

  describe('releasing a drag', () => {
    const SECOND = '66666666-6666-4666-8666-666666666666';
    const stop = vi.fn();

    /** Drags the first card over the end of its column, then lets go at a point with these elements under it. */
    async function release(under: (board: HTMLElement) => Element[], options: { kind?: 'task' | 'column'; refuse?: ApiError } = {}) {
      setupAuthMock({ secondColumn: SECOND });
      const move = vi.spyOn(boardApi, 'moveTask');
      let answer = () => undefined as void;
      move.mockReturnValue(new Promise<never>((resolve, reject) => {
        answer = () => options.refuse ? reject(options.refuse) : resolve(undefined as never);
      }));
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
      };
      const event = new MouseEvent('pointerup', { bubbles: true, clientX: 420, clientY: 310 });
      const end = (canceled: boolean) => drag.current!.onDragEnd!({ canceled, operation, nativeEvent: event } as never, {} as never);
      let ended = false;
      stop.mockReset().mockImplementation(({ canceled }: { canceled: boolean }) => { ended = true; end(canceled); });
      await act(async () => drag.current!.onDragStart!({ operation } as never, { actions: { stop } } as never));
      document.elementsFromPoint = () => [board.querySelector('section')!, board];
      await act(async () => { window.dispatchEvent(new MouseEvent('pointermove', { clientX: 400, clientY: 300 })); });
      const block = board.querySelector('[data-drop-slot]');
      if (options.kind !== 'column') expect(block?.parentElement?.lastElementChild).toBe(block);
      document.elementsFromPoint = vi.fn(() => under(board));
      await act(async () => {
        document.body.dispatchEvent(event);
        if (!ended) end(false);
      });
      expect(document.elementsFromPoint).toHaveBeenCalledWith(event.clientX, event.clientY);
      expect(board.querySelector('[data-drop-slot]')).toBeNull();
      const beforeAnswer = titles();
      // Read out, but without the bar that would push the board down while the card is being saved.
      expect(container!.querySelector('[role="status"][aria-live="polite"].border')).toBeNull();
      if (move.mock.calls.length) expect(container!.querySelector('[aria-live="assertive"]')?.textContent).toBe('Đang lưu vị trí…');
      await act(async () => answer());
      await settle();
      Reflect.deleteProperty(document, 'elementsFromPoint');
      return { move, titles, before, beforeAnswer };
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

    it('shows the card at its new place before the server has answered', async () => {
      const { move, before, beforeAnswer } = await release((board) => [board.querySelector('section')!, board]);
      expect(move).toHaveBeenCalledWith(expect.anything(), TASK_1, COL_ID, 1);
      expect(beforeAnswer).toEqual([...before].reverse());
    });

    it('puts the card back when the server refuses the move', async () => {
      const { titles, before, beforeAnswer } = await release((board) => [board.querySelector('section')!, board], {
        refuse: new ApiError('WIP limit reached', 409),
      });
      expect(beforeAnswer).toEqual([...before].reverse());
      expect(titles()).toEqual(before);
    });

    /** The board after the first sync, when cards can be dragged. */
    async function ready(locale: 'vi' | 'en' = 'vi') {
      setupAuthMock({ secondColumn: SECOND });
      await renderBoard(false, locale);
      await settle();
      await act(async () => { capturedOnStatus?.('connected'); capturedOnConnected?.(false); });
      const locked = () => container!.querySelector<HTMLButtonElement>('article .df-grip')?.disabled ?? true;
      for (let tries = 0; tries < 60 && locked(); tries += 1) await settle();
      expect(locked()).toBe(false);
      return container!.querySelector<HTMLElement>('[aria-label="Kanban board"]')!;
    }
    const card = (activatorEvent: Event) => ({ activatorEvent, source: { id: `task:${TASK_1}`, data: { kind: 'task', taskId: TASK_1, columnId: COL_ID } } });
    const start = (operation: object) => act(async () => drag.current!.onDragStart!({ operation } as never, { actions: { stop }, dragOperation: {} } as never));
    const end = (operation: object, canceled = false) => act(async () => drag.current!.onDragEnd!({ canceled, operation } as never, {} as never));
    const speech = () => container!.querySelector('[data-testid="board-drag-speech"]')?.textContent?.trim();
    const refusal = () => container!.querySelector('[data-testid="board-move-refusal"]')?.textContent;

    it('listens only to the finger that lifted the card', async () => {
      const move = vi.spyOn(boardApi, 'moveTask').mockResolvedValue(undefined as never);
      const board = await ready();
      stop.mockReset();
      const under = vi.fn(() => [board.querySelectorAll('section')[1], board]);
      document.elementsFromPoint = under;
      const finger = (type: string, pointerId: number) => new PointerEvent(type, { pointerId, bubbles: true, clientX: 400, clientY: 300 });
      const operation = card(finger('pointerdown', 7));
      const library = vi.fn();
      document.addEventListener('pointerup', library, true);
      await start(operation);
      await act(async () => { document.body.dispatchEvent(finger('pointermove', 8)); document.body.dispatchEvent(finger('pointerup', 8)); });
      const lane = () => board.querySelector('[data-drop-slot]')?.closest<HTMLElement>('[data-column-id]')?.dataset.columnId;
      expect(lane()).toBe(COL_ID);
      under.mockReturnValue([]);
      await act(async () => { document.body.dispatchEvent(finger('pointerup', 8)); });
      expect(stop).not.toHaveBeenCalled();
      expect(library).not.toHaveBeenCalled();
      under.mockReturnValue([board.querySelectorAll('section')[1], board]);
      await act(async () => { document.body.dispatchEvent(finger('pointerup', 7)); });
      expect(library).toHaveBeenCalledTimes(1);
      await end(operation);
      document.removeEventListener('pointerup', library, true);
      Reflect.deleteProperty(document, 'elementsFromPoint');
      expect(move).toHaveBeenCalledWith(expect.anything(), TASK_1, SECOND, 0);
    });

    it.each([
      ['vi', ['Đã nhấc T-026. Cột In Progress, vị trí 1 trên 2', 'Cột In Progress, vị trí 2 trên 2', 'Cột Review, vị trí 1 trên 1', 'Đã thả T-026. Cột Review, vị trí 1 trên 1', 'T-026 về lại chỗ cũ. Cột In Progress, vị trí 1 trên 2']],
      ['en', ['Picked up T-026. In Progress, position 1 of 2', 'In Progress, position 2 of 2', 'Review, position 1 of 1', 'Dropped T-026. Review, position 1 of 1', 'T-026 is back in its place. In Progress, position 1 of 2']],
    ] as const)('says where the card is at every step with the keyboard (%s)', async (locale, [lifted, down, right, dropped, returned]) => {
      vi.spyOn(boardApi, 'moveTask').mockReturnValue(new Promise<never>(() => undefined));
      Element.prototype.scrollIntoView ??= vi.fn();
      await ready(locale);
      const press = (key: string) => act(async () => { window.dispatchEvent(new KeyboardEvent('keydown', { key, cancelable: true })); });
      const operation = card(new KeyboardEvent('keydown', { code: 'Space' }));
      await start(operation);
      expect(speech()).toBe(lifted);
      await press('ArrowDown');
      expect(speech()).toBe(down);
      const raw = () => container!.querySelector('[data-testid="board-drag-speech"]')!.textContent;
      const before = raw();
      await press('ArrowDown');
      // At the edge the words stay, but a changed text is read again.
      expect(speech()).toBe(down);
      expect(raw()).not.toBe(before);
      await end(operation, true);
      expect(speech()).toBe(returned);
      await start(operation);
      await press('ArrowRight');
      expect(speech()).toBe(right);
      await end(operation);
      expect(speech()).toBe(dropped);
      expect(container!.textContent).not.toContain(TASK_1);
    });

    it('keeps the reason of a refused card until the next move', async () => {
      const { titles, before } = await release((board) => [board.querySelector('section')!, board], { refuse: new ApiError('Forbidden', 403) });
      for (let round = 0; round < 40; round += 1) await settle();
      expect(titles()).toEqual(before);
      expect(refusal()).toContain('Bạn không có quyền thực hiện thay đổi này');
      await start(card(new KeyboardEvent('keydown', { code: 'Space' })));
      expect(refusal()).toBeUndefined();
    });

    it('keeps the reason of a refused column, and says where a column is', async () => {
      vi.spyOn(boardApi, 'reorderColumn').mockRejectedValue(new ApiError('Forbidden', 403));
      await ready();
      const source = { id: COL_ID, initialIndex: 0, index: 1, data: { kind: 'column', columnId: COL_ID } };
      const operation = { activatorEvent: new KeyboardEvent('keydown', { code: 'Space' }), source, target: { id: SECOND, initialIndex: 1, index: 1 } };
      await start(operation);
      expect(speech()).toBe('Đã nhấc In Progress. Vị trí 1 trên 2');
      await act(async () => drag.current!.onDragOver!({ operation } as never, {} as never));
      expect(speech()).toBe('Vị trí 2 trên 2');
      await end(operation);
      expect(speech()).toBe('Đã thả In Progress. Vị trí 2 trên 2');
      for (let round = 0; round < 40; round += 1) await settle();
      expect(refusal()).toContain('Bạn không có quyền thực hiện thay đổi này');
      await act(async () => container!.querySelector<HTMLButtonElement>('[data-testid="board-move-refusal"] button')!.click());
      expect(refusal()).toBeUndefined();
    });

    it('drops nothing when the board changed during the drag', async () => {
      setupAuthMock({ secondColumn: SECOND });
      const move = vi.spyOn(boardApi, 'moveTask').mockResolvedValue(undefined as never);
      await renderBoard();
      await settle();
      await act(async () => { capturedOnStatus?.('connected'); capturedOnConnected?.(false); });
      const locked = () => container!.querySelector<HTMLButtonElement>('article button[aria-label^="Kéo"]')?.disabled ?? true;
      for (let tries = 0; tries < 60 && locked(); tries += 1) await settle();
      const board = container!.querySelector<HTMLElement>('[aria-label="Kanban board"]')!;
      const operation = { source: { data: { kind: 'task', taskId: TASK_1, columnId: COL_ID } } };
      document.elementsFromPoint = () => [board.querySelectorAll('section')[1], board];
      await act(async () => drag.current!.onDragStart!({ operation } as never, { actions: { stop } } as never));
      await act(async () => { window.dispatchEvent(new MouseEvent('pointermove', { clientX: 400, clientY: 300 })); });
      const lane = () => board.querySelector('[data-drop-slot]')?.closest<HTMLElement>('[data-column-id]')?.dataset.columnId;
      expect(lane()).toBe(SECOND);
      await act(async () => { capturedOnConnected?.(true); });
      await act(async () => { window.dispatchEvent(new MouseEvent('pointermove', { clientX: 401, clientY: 300 })); });
      expect(lane()).toBe(COL_ID);
      await act(async () => drag.current!.onDragEnd!({ canceled: false, operation } as never, {} as never));
      Reflect.deleteProperty(document, 'elementsFromPoint');
      expect(move).not.toHaveBeenCalled();
      expect(board.querySelector('[data-drop-slot]')).toBeNull();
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
