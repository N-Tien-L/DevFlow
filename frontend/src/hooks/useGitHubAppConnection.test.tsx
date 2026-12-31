// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import {
  GITHUB_APP_RETURN_STORAGE_KEY,
  readGitHubAppReturnContext,
  storeGitHubAppReturnContext,
  type GitHubAppNavigate,
} from '../api/githubAppApi';
import { ApiError } from '../types/board';
import {
  useGitHubAppConnection,
  type GitHubAppConnectionController,
} from './useGitHubAppConnection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WORKSPACE = '11111111-1111-4111-8111-111111111111';
const OTHER_WORKSPACE = '44444444-4444-4444-8444-444444444444';
const ACTOR = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa';
const BOARD = '22222222-2222-4222-8222-222222222222';
const MANUAL_ID = '33333333-3333-4333-8333-333333333333';
const APP_ID = '55555555-5555-4555-8555-555555555555';

const MANUAL_RAW = {
  id: MANUAL_ID,
  workspaceId: WORKSPACE,
  boardId: BOARD,
  repository: 'devflow/manual',
  repositoryUrl: 'https://github.com/devflow/manual',
  callbackUrl: `https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=${MANUAL_ID}`,
  status: 'VERIFIED',
  verified: true,
  managedSecret: true,
  lastDeliveryAt: null,
  recentFailureCount: 0,
  previousSecretValidUntil: null,
};

const APP_RAW = {
  id: APP_ID,
  workspaceId: WORKSPACE,
  boardId: BOARD,
  repository: 'devflow/app',
  repositoryUrl: 'https://github.com/devflow/app',
  callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github-app',
  status: 'ACTIVE',
  verified: true,
  managedSecret: false,
  lastDeliveryAt: '2026-12-12T10:00:00Z',
  recentFailureCount: 2,
  previousSecretValidUntil: null,
  connectionMode: 'APP',
  appAccess: 'ACTIVE',
  removalPending: false,
  draftEnabled: true,
};

type RequestInitStub = {
  method?: string;
  body?: string;
  signal?: AbortSignal;
};

let root: Root | null = null;
let container: HTMLDivElement;
let latest: GitHubAppConnectionController | null = null;

function Harness({
  request,
  workspaceId = WORKSPACE,
  actorId = ACTOR,
  canManage = true,
  navigate,
}: {
  request: ApiRequest;
  workspaceId?: string;
  actorId?: string;
  canManage?: boolean;
  navigate?: GitHubAppNavigate;
}) {
  latest = useGitHubAppConnection({ request, workspaceId, actorId, canManage, navigate });
  return null;
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mount(props: {
  request: ApiRequest;
  workspaceId?: string;
  actorId?: string;
  canManage?: boolean;
  navigate?: GitHubAppNavigate;
}) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(<Harness {...props} />));
  await settle();
}

function rerender(props: Parameters<typeof mount>[0]) {
  return act(async () => root?.render(<Harness {...props} />));
}

function requestStub(handler: (path: string, init?: RequestInitStub) => Promise<unknown>) {
  const mock = vi.fn(handler);
  return { mock, request: mock as unknown as ApiRequest };
}

beforeEach(() => {
  latest = null;
});

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
  sessionStorage.clear();
});

describe('useGitHubAppConnection', () => {
  it('preserves manual and GitHub App fields from the single repository list request', async () => {
    const { mock, request } = requestStub(async () => ({
      repositories: [MANUAL_RAW, APP_RAW],
    }));
    await mount({ request });

    await act(async () => {
      await latest!.loadConnections();
    });

    expect(mock).toHaveBeenCalledTimes(1);
    expect(mock.mock.calls[0]?.[0]).toBe(
      `/api/v1/gitci/workspaces/${WORKSPACE}/repositories`,
    );
    expect(latest!.connections).toHaveLength(2);
    expect(latest!.connections[0]).toMatchObject({
      id: MANUAL_ID,
      connectionMode: 'MANUAL',
      appAccess: null,
      removalPending: false,
      draftEnabled: false,
    });
    expect(latest!.connections[1]).toMatchObject({
      id: APP_ID,
      status: 'ACTIVE',
      callbackUrl: 'https://devflow.example.com/api/v1/gitci/webhook/github-app',
      connectionMode: 'APP',
      appAccess: 'ACTIVE',
      draftEnabled: true,
    });
  });

  it('starts installation through the GitHub authorization flow and stores the return context', async () => {
    const state = 'a'.repeat(43);
    const url = `https://github.com/apps/devflow/installations/new?state=${state}`;
    const { mock, request } = requestStub(async () => ({ workspaceId: WORKSPACE, url }));
    const navigate = vi.fn<GitHubAppNavigate>();
    await mount({ request, navigate });

    await act(async () => {
      await latest!.startInstallation(false);
    });

    expect(mock).toHaveBeenCalledWith(
      `/api/v1/gitci/workspaces/${WORKSPACE}/github-app/start`,
      expect.objectContaining({ method: 'POST' }),
    );
    expect(navigate).toHaveBeenCalledWith(url);
    expect(readGitHubAppReturnContext(ACTOR)).toMatchObject({
      workspaceId: WORKSPACE,
      intent: 'INSTALL',
      actor: ACTOR,
    });
  });

  it('recovers an installation return only from the explicit load action, then lists authorized installations', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WORKSPACE,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 60_000,
    });
    const { mock, request } = requestStub(async (path, init) => {
      if (path === '/api/v1/gitci/github-app/continue' && init?.method === 'POST') {
        return { workspaceId: WORKSPACE, url: null };
      }
      if (path === `/api/v1/gitci/workspaces/${WORKSPACE}/github-app/installations`) {
        return [{ id: 123, account: 'acme' }];
      }
      throw new Error(`Unexpected request ${path}`);
    });
    await mount({ request });
    expect(mock).not.toHaveBeenCalled();

    await act(async () => {
      await latest!.loadAuthorizedInstallations();
    });

    expect(mock.mock.calls.map(([path]) => path)).toEqual([
      '/api/v1/gitci/github-app/continue',
      `/api/v1/gitci/workspaces/${WORKSPACE}/github-app/installations`,
    ]);
    expect(latest!.installations).toEqual([{ id: 123, account: 'acme' }]);
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
  });

  it('rejects an expired local callback context without fetching installations', async () => {
    sessionStorage.setItem(
      GITHUB_APP_RETURN_STORAGE_KEY,
      JSON.stringify({
        workspaceId: WORKSPACE,
        intent: 'INSTALL',
        actor: ACTOR,
        expiresAt: Date.now() - 1_000,
      }),
    );
    const { mock, request } = requestStub(async () => []);
    await mount({ request });

    await act(async () => {
      await latest!.loadAuthorizedInstallations();
    });

    expect(mock).not.toHaveBeenCalled();
    expect(latest!.error).toContain('hết hạn');
  });

  it('rejects a replayed or stale server callback and clears its stored context', async () => {
    storeGitHubAppReturnContext({
      workspaceId: WORKSPACE,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 60_000,
    });
    const { mock, request } = requestStub(async () => {
      throw new ApiError('provider private failure', 409, {
        code: 'GITHUB_APP_INVALID',
        detail: 'raw provider text',
      });
    });
    await mount({ request });

    await act(async () => {
      await latest!.loadAuthorizedInstallations();
    });

    expect(mock).toHaveBeenCalledTimes(1);
    expect(latest!.error).toContain('hết hạn');
    expect(latest!.error).not.toContain('raw provider text');
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
  });

  it('guards all manager mutations when the caller is not a current manager', async () => {
    const { mock, request } = requestStub(async () => []);
    await mount({ request, canManage: false });

    await act(async () => {
      await latest!.startInstallation(false);
      await latest!.loadAuthorizedInstallations();
      await latest!.saveConnection({
        installationId: 123,
        repositoryId: 456,
        boardId: BOARD,
      });
    });

    expect(mock).not.toHaveBeenCalled();
    expect(latest!.error).toContain('Chỉ OWNER hoặc ADMIN');
  });

  it('maps denied, unavailable and throttled responses to safe localized copy', async () => {
    const denied = requestStub(async () => {
      throw new ApiError('provider secret text', 403, {
        code: 'GITHUB_APP_DENIED',
        detail: 'private provider detail',
      });
    });
    await mount({ request: denied.request });
    await act(async () => {
      await latest!.startInstallation(false);
    });
    expect(latest!.error).toContain('từ chối');
    expect(latest!.error).not.toContain('private provider detail');
    await act(async () => root?.unmount());
    root = null;

    const disabled = requestStub(async () => {
      throw new ApiError('disabled', 404, { code: 'GITHUB_APP_DISABLED' });
    });
    await mount({ request: disabled.request });
    await act(async () => {
      await latest!.startInstallation(false);
    });
    expect(latest!.appUnavailable).toBe(true);
    expect(latest!.error).toContain('HTTPS');
    await act(async () => root?.unmount());
    root = null;

    const limited = requestStub(async () => {
      throw new ApiError('limited', 429, {
        code: 'GITHUB_APP_RATE_LIMITED',
        retryAfterSeconds: 7,
      });
    });
    await mount({ request: limited.request });
    await act(async () => {
      await latest!.startInstallation(false);
    });
    expect(latest!.retryAfterSeconds).toBe(7);
    expect(latest!.error).toContain('7');
  });

  it('ignores a late installation response after switching workspaces', async () => {
    let resolveRequest!: (value: unknown) => void;
    const pending = new Promise<unknown>((resolve) => {
      resolveRequest = resolve;
    });
    const { request } = requestStub(async () => pending);
    await mount({ request, workspaceId: WORKSPACE });

    let loading: Promise<void> | undefined;
    await act(async () => {
      loading = latest!.loadAuthorizedInstallations();
    });

    await rerender({ request, workspaceId: OTHER_WORKSPACE });

    await act(async () => {
      resolveRequest([{ id: 999, account: 'other-workspace' }]);
      await loading;
    });
    await settle();

    expect(latest!.installations).toEqual([]);
  });

  it('saves an explicit upgrade selection and sends only the contract fields', async () => {
    const { mock, request } = requestStub(async (path, init) => {
      if (path.endsWith('/github-app/connections') && init?.method === 'POST') {
        return { id: APP_ID };
      }
      if (path === `/api/v1/gitci/workspaces/${WORKSPACE}/repositories`) {
        return { repositories: [APP_RAW] };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    await mount({ request });

    let saved = false;
    await act(async () => {
      saved = await latest!.saveConnection({
        installationId: 123,
        repositoryId: 456,
        boardId: BOARD,
        upgradeRepositoryId: MANUAL_ID,
      });
    });

    expect(saved).toBe(true);
    const post = mock.mock.calls.find(([path, init]) =>
      path.endsWith('/github-app/connections') && init?.method === 'POST');
    expect(post).toBeTruthy();
    expect(JSON.parse(post?.[1]?.body ?? '{}')).toEqual({
      installationId: 123,
      repositoryId: 456,
      boardId: BOARD,
      upgradeRepositoryId: MANUAL_ID,
    });
    expect(latest!.connections).toHaveLength(1);
  });

  it('rolls back to manual with an authoritative removal warning, clears App health and never retains the secret', async () => {
    const secret = 'C'.repeat(43);
    const callbackUrl = `https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=${APP_ID}`;
    let rolledBack = false;
    const manualConnection = {
      ...APP_RAW,
      callbackUrl,
      status: 'PENDING',
      verified: false,
      managedSecret: true,
      connectionMode: 'MANUAL',
      appAccess: null,
      removalPending: true,
      draftEnabled: false,
    };
    const { request } = requestStub(async (path, init) => {
      if (path === `/api/v1/gitci/workspaces/${WORKSPACE}/repositories`) {
        return { repositories: [rolledBack ? manualConnection : APP_RAW] };
      }
      if (path.endsWith(`/github-app/connections/${APP_ID}/manual`) && init?.method === 'POST') {
        rolledBack = true;
        return { id: APP_ID, callbackUrl, webhookSecret: secret };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    await mount({ request });
    await act(async () => {
      await latest!.loadConnections();
    });

    let manual: Awaited<ReturnType<GitHubAppConnectionController['rollbackToManual']>> = null;
    await act(async () => {
      manual = await latest!.rollbackToManual(APP_ID);
    });

    expect(manual).toMatchObject({ id: APP_ID, callbackUrl, webhookSecret: secret });
    expect(latest!.connections[0]).toMatchObject({
      connectionMode: 'MANUAL',
      appAccess: null,
      removalPending: true,
      draftEnabled: false,
      managedSecret: true,
      callbackUrl,
      lastDeliveryAt: null,
      recentFailureCount: 0,
    });
    expect(JSON.stringify(latest!.connections)).not.toContain(secret);
  });

  it('does not fabricate a residual-access warning after rollback when GitHub removal is verified', async () => {
    const secret = 'D'.repeat(43);
    const callbackUrl = `https://devflow.example.com/api/v1/gitci/webhook/github?repositoryId=${APP_ID}`;
    let rolledBack = false;
    const manualConnection = {
      ...APP_RAW,
      callbackUrl,
      status: 'PENDING',
      verified: false,
      managedSecret: true,
      connectionMode: 'MANUAL',
      appAccess: null,
      removalPending: false,
      draftEnabled: false,
    };
    const { request } = requestStub(async (path, init) => {
      if (path === `/api/v1/gitci/workspaces/${WORKSPACE}/repositories`) {
        return { repositories: [rolledBack ? manualConnection : APP_RAW] };
      }
      if (path.endsWith(`/github-app/connections/${APP_ID}/manual`) && init?.method === 'POST') {
        rolledBack = true;
        return { id: APP_ID, callbackUrl, webhookSecret: secret };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    await mount({ request });
    await act(async () => {
      await latest!.loadConnections();
    });
    await act(async () => {
      await latest!.rollbackToManual(APP_ID);
    });

    expect(latest!.connections[0]).toMatchObject({
      connectionMode: 'MANUAL',
      removalPending: false,
      lastDeliveryAt: null,
      recentFailureCount: 0,
    });
  });
});
