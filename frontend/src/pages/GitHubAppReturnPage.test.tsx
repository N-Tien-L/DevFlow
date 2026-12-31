// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import GitHubAppReturnPage from './GitHubAppReturnPage';
import {
  clearGitHubAppReturnContext,
  readGitHubAppReturnContext,
  storeGitHubAppReturnContext,
} from '../api/githubAppApi';

const ACTOR = '11111111-1111-4111-8111-111111111111';
const WS = '22222222-2222-4222-8222-222222222222';
const OTHER_WS = '33333333-3333-4333-8333-333333333333';
const BOARD = '44444444-4444-4444-8444-444444444444';
const TASK = '55555555-5555-4555-8555-555555555555';

const auth = vi.hoisted(() => ({
  request: vi.fn(),
  actorId: '',
  generation: 1,
}));

vi.mock('../auth/AuthProvider', () => ({
  useAuth: () => ({
    user: { id: auth.actorId },
    ready: true,
    sessionGeneration: auth.generation,
    request: auth.request,
  }),
}));

function TaskRouteProbe() {
  const location = useLocation();
  return <div>Task route {location.pathname}{location.search}</div>;
}

function renderRoute(initialEntry: string) {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const root = createRoot(container);
  const tree = () => (
    <StrictMode>
      <MemoryRouter initialEntries={[initialEntry]}>
        <Routes>
          <Route path="/github-app/return" element={<GitHubAppReturnPage />} />
          <Route
            path="/workspaces/:workspaceId/repositories"
            element={<div>Repositories route</div>}
          />
          <Route path="/boards/:boardId" element={<TaskRouteProbe />} />
          <Route path="/workspaces" element={<div>Workspaces route</div>} />
        </Routes>
      </MemoryRouter>
    </StrictMode>
  );

  const render = async () => {
    await act(async () => {
      root.render(tree());
    });
    await flush();
  };

  const rerender = async () => {
    await act(async () => {
      root.render(tree());
    });
  };

  return { container, root, render, rerender };
}

async function flush() {
  await act(async () => {
    await new Promise((resolve) => setTimeout(resolve, 0));
  });
}

async function cleanupView(view: { container: HTMLDivElement; root: ReturnType<typeof createRoot> }) {
  await act(async () => {
    view.root.unmount();
  });
  view.container.remove();
}

describe('GitHubAppReturnPage', () => {
  beforeAll(() => {
    Object.assign(globalThis, { IS_REACT_ACT_ENVIRONMENT: true });
  });

  beforeEach(() => {
    window.sessionStorage.clear();
    auth.actorId = ACTOR;
    auth.generation = 1;
    auth.request.mockReset();
  });

  afterEach(() => {
    window.sessionStorage.clear();
    document.body.innerHTML = '';
  });

  it('performs exactly one continuation under StrictMode and routes installations safely', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 300_000,
    });
    auth.request.mockResolvedValue({ workspaceId: WS, url: null });
    const view = renderRoute('/github-app/return');

    await view.render();

    expect(auth.request).toHaveBeenCalledTimes(1);
    expect(auth.request).toHaveBeenCalledWith(
      '/api/v1/gitci/github-app/continue',
      expect.objectContaining({ method: 'POST' }),
    );
    expect(view.container.textContent).toContain('Repositories route');
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    await cleanupView(view);
  });

  it('routes a completed task grant back to the board task route', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'DRAFT',
      actor: ACTOR,
      boardId: BOARD,
      taskId: TASK,
      expiresAt: Date.now() + 300_000,
    });
    auth.request.mockResolvedValue({ workspaceId: WS, url: null });
    const view = renderRoute('/github-app/return');

    await view.render();

    expect(auth.request).toHaveBeenCalledTimes(1);
    expect(view.container.textContent).toContain(`/boards/${BOARD}?task=${TASK}`);
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    await cleanupView(view);
  });

  it('shows safe cancelled copy without calling continue and keeps a safe back link', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 300_000,
    });
    const view = renderRoute('/github-app/return?error=CANCELLED');

    await view.render();

    expect(auth.request).not.toHaveBeenCalled();
    expect(view.container.textContent).toMatch(/cancelled/i);
    expect(view.container.textContent).not.toContain('CANCELLED');
    const link = view.container.querySelector('a');
    expect(link?.getAttribute('href')).toBe(`/workspaces/${WS}/repositories`);
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    await cleanupView(view);
  });

  it('fails closed when return context is missing', async () => {
    const view = renderRoute('/github-app/return');

    await view.render();

    expect(auth.request).not.toHaveBeenCalled();
    expect(view.container.textContent).toMatch(/could not be verified/i);
    expect(view.container.querySelector('a')?.getAttribute('href')).toBe('/workspaces');
    await cleanupView(view);
  });

  it('rejects a mismatched continuation workspace without navigation or retry', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 300_000,
    });
    auth.request.mockResolvedValue({ workspaceId: OTHER_WS, url: null });
    const view = renderRoute('/github-app/return');

    await view.render();

    expect(auth.request).toHaveBeenCalledTimes(1);
    expect(view.container.textContent).not.toContain('Repositories route');
    expect(view.container.textContent).toMatch(/could not be completed/i);
    expect(view.container.querySelector('a')?.getAttribute('href')).toBe(
      `/workspaces/${WS}/repositories`,
    );
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    await cleanupView(view);
  });

  it('ignores a late continuation response after the session generation changes', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 300_000,
    });
    let resolveRequest: (value: unknown) => void = () => undefined;
    const pending = new Promise<unknown>((resolve) => {
      resolveRequest = resolve;
    });
    auth.request.mockReturnValueOnce(pending);
    const view = renderRoute('/github-app/return');

    await view.render();

    auth.generation = 2;
    await view.rerender();
    await act(async () => {
      resolveRequest({ workspaceId: WS, url: null });
      await Promise.resolve();
    });
    await flush();

    expect(view.container.textContent).not.toContain('Repositories route');
    expect(view.container.querySelector('[role="alert"]')).not.toBeNull();
    expect(view.container.textContent).toMatch(/session changed/i);
    expect(view.container.textContent).not.toContain('Completing GitHub App authorization');
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    await cleanupView(view);
  });

  it('clears only invalid storage during an error return without exposing raw query codes', async () => {
    clearGitHubAppReturnContext();
    const view = renderRoute('/github-app/return?error=DISABLED');

    await view.render();

    expect(auth.request).not.toHaveBeenCalled();
    expect(view.container.textContent).toMatch(/unavailable/i);
    expect(view.container.textContent).not.toContain('DISABLED');
    await cleanupView(view);
  });
});
