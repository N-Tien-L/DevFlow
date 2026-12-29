// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import type { BoardPageResponse, BoardResponse, WorkspaceSummary } from '../types/board';
import { useChatBoardContext, type ChatBoardContext } from './useChatBoardContext';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const workspaces: WorkspaceSummary[] = [
  { id: 'personal', name: 'Personal', slug: 'personal', role: 'OWNER', createdAt: '' },
  { id: 'team', name: 'Team', slug: 'team', role: 'MEMBER', createdAt: '' },
];
const boardSummary = {
  id: 'sprint', workspaceId: 'team', name: 'Sprint', description: null,
  archived: false, createdAt: '', updatedAt: '',
};
const teamBoardsPath = '/api/v1/workspaces/team/boards?page=0&size=100&includeArchived=true';
const teamBoards: BoardPageResponse = {
  items: [{ ...boardSummary, id: 'archived', archived: true }, boardSummary],
  page: 0, size: 100, totalElements: 2, totalPages: 1,
};
const board: BoardResponse = {
  ...boardSummary,
  columns: [
    { id: 'done', boardId: 'sprint', name: 'Done', position: 1, statusCategory: 'DONE', createdAt: '', updatedAt: '' },
    { id: 'todo', boardId: 'sprint', name: 'To do', position: 0, statusCategory: 'TODO', createdAt: '', updatedAt: '' },
  ],
};

describe('useChatBoardContext', () => {
  let root: Root;
  let context: ChatBoardContext;
  const mockRequest = vi.fn<(path: string, options?: RequestInit) => Promise<unknown>>();
  const request: ApiRequest = <T,>(path: string, options?: RequestInit) =>
    mockRequest(path, options) as Promise<T>;

  function ContextProbe({ path, search, active }: { path: string; search: string; active: boolean }) {
    context = useChatBoardContext(request, active, path, search);
    return null;
  }

  async function render(path: string, search = '', active = true) {
    await act(async () => root.render(<ContextProbe path={path} search={search} active={active} />));
  }

  beforeEach(() => {
    root = createRoot(document.createElement('div'));
    mockRequest.mockReset();
    mockRequest.mockImplementation(async (path) => {
      if (path === '/api/v1/auth/workspaces') return workspaces;
      if (path === '/api/v1/boards/sprint') return board;
      if (path === teamBoardsPath) return teamBoards;
      throw new Error(`Unexpected request: ${path}`);
    });
  });

  afterEach(() => act(() => root.unmount()));

  it('uses the parent board and its ordered columns on a nested board route', async () => {
    await render('/boards/sprint/reports', '?workspace=personal');

    expect(context).toMatchObject({ workspaceId: 'team', workspaceName: 'Team', boardId: 'sprint', boardName: 'Sprint', failed: false });
    expect(context.columns.map(({ id }) => id)).toEqual(['todo', 'done']);
  });

  it('uses the first active board in the nested workspace route, ahead of the workspace query', async () => {
    await render('/workspaces/team/repositories', '?workspace=personal');

    expect(context).toMatchObject({ workspaceId: 'team', workspaceName: 'Team', boardId: 'sprint', boardName: 'Sprint', failed: false });
  });

  it('clears the previous workspace, board and columns when the new context fails to load', async () => {
    await render('/boards/sprint/reports');
    expect(context.boardId).toBe('sprint');

    await render('/boards/unavailable/backlog');

    expect(context).toEqual({
      workspaceId: null, workspaceName: null, boardId: null, boardName: null,
      columns: [], loading: false, failed: true,
    });
  });

  it('cancels the pending workspace board list when chat closes', async () => {
    let finishBoardList!: (value: BoardPageResponse) => void;
    mockRequest.mockResolvedValueOnce(workspaces).mockImplementationOnce(
      () => new Promise((resolve) => { finishBoardList = resolve; }),
    );
    await render('/workspaces/team/members');
    const [path, options] = mockRequest.mock.calls[1];
    expect(path).toBe(teamBoardsPath);
    expect(options?.signal?.aborted).toBe(false);

    await render('/workspaces/team/members', '', false);
    expect(options?.signal?.aborted).toBe(true);
    await act(async () => finishBoardList(teamBoards));
    expect(mockRequest.mock.calls.map(([url]) => url)).not.toContain('/api/v1/boards/sprint');
  });
});
