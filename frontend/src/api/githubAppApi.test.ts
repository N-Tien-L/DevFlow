// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from './boardApi';
import {
  beginDraftPrAuthorization,
  beginGitHubAppInstallation,
  cancelGitHubAppAuthorization,
  clearGitHubAppReturnContext,
  continueGitHubAppAuthorization,
  fetchGitHubAppInstallations,
  fetchGitHubAppRepositories,
  GITHUB_APP_RETURN_STORAGE_KEY,
  readGitHubAppReturnContext,
  recoverGitHubAppReturn,
  requestDraftPrGrant,
  rollbackGitHubAppConnectionToManual,
  saveGitHubAppConnection,
  startGitHubAppInstallation,
  storeGitHubAppReturnContext,
} from './githubAppApi';
import {
  isSafeGitHubAppAuthorizationUrl,
  parseGitHubAppManualConnection,
  parseGitHubAppStep,
} from '../types/githubApp';

const ACTOR = '11111111-1111-4111-8111-111111111111';
const WS = '22222222-2222-4222-8222-222222222222';
const OTHER_WS = '33333333-3333-4333-8333-333333333333';
const BOARD = '44444444-4444-4444-8444-444444444444';
const TASK = '55555555-5555-4555-8555-555555555555';
const PIPELINE = '66666666-6666-4666-8666-666666666666';
const REPO = '77777777-7777-4777-8777-777777777777';
const STATE = 's'.repeat(43);
const CHALLENGE = 'c'.repeat(43);

function installUrl(state = STATE): string {
  return `https://github.com/apps/devflow/installations/new?state=${state}`;
}

function oauthUrl(
  state = STATE,
  redirectUri = `${window.location.origin}/api/v1/gitci/github-app/callback`,
): string {
  return 'https://github.com/login/oauth/authorize'
    + '?client_id=Iv1.abcdef'
    + `&redirect_uri=${encodeURIComponent(redirectUri)}`
    + '&code_challenge_method=S256'
    + `&code_challenge=${CHALLENGE}`
    + `&state=${state}`;
}

function makeRequest() {
  const mock = vi.fn();
  return { mock, request: mock as unknown as ApiRequest };
}

describe('githubAppApi', () => {
  beforeEach(() => {
    window.sessionStorage.clear();
  });

  afterEach(() => {
    window.sessionStorage.clear();
    vi.restoreAllMocks();
  });

  it('accepts only exact GitHub authorization hosts and paths', () => {
    const origin = window.location.origin;
    expect(isSafeGitHubAppAuthorizationUrl(installUrl(), origin)).toBe(true);
    expect(isSafeGitHubAppAuthorizationUrl(oauthUrl(), origin)).toBe(true);

    const rejected = [
      'https://github.com.evil.test/apps/devflow/installations/new?state=' + STATE,
      'https://evil.test/login/oauth/authorize?client_id=x',
      'http://github.com/apps/devflow/installations/new?state=' + STATE,
      'https://github.com/apps/devflow/installations/new?state=' + STATE + '&next=https://evil.test',
      'https://github.com/apps/devflow/installations/new/?state=' + STATE,
      oauthUrl(STATE, 'https://evil.test/api/v1/gitci/github-app/callback'),
      oauthUrl(STATE, `${origin}/api/v1/auth/oauth/github/callback`),
      oauthUrl(STATE).replace('code_challenge_method=S256', 'code_challenge_method=plain'),
      oauthUrl(STATE) + '&extra=1',
      oauthUrl(STATE).replace(`state=${STATE}`, `state=${STATE}&state=${STATE}`),
      installUrl(STATE).replace(STATE, 'short'),
    ];
    for (const url of rejected) {
      expect(isSafeGitHubAppAuthorizationUrl(url, origin)).toBe(false);
    }
  });

  it('parses Step with a nullable url while rejecting invalid workspace and urls', () => {
    expect(parseGitHubAppStep({ workspaceId: WS, url: null }, { allowNullUrl: true })).toEqual({
      workspaceId: WS,
      url: null,
    });
    expect(parseGitHubAppStep({ workspaceId: WS, url: null })).toBeNull();
    expect(parseGitHubAppStep({
      workspaceId: WS,
      url: installUrl(),
    }, { expectedWorkspaceId: WS, expectedOrigin: window.location.origin })).not.toBeNull();
    expect(parseGitHubAppStep({
      workspaceId: OTHER_WS,
      url: installUrl(),
    }, { expectedWorkspaceId: WS, expectedOrigin: window.location.origin })).toBeNull();
  });

  it('starts installation redirect, stores only whitelisted context, and never stores urls or tokens', async () => {
    const { mock, request } = makeRequest();
    mock.mockResolvedValue({ workspaceId: WS, url: installUrl() });
    const navigate = vi.fn();
    const signal = new AbortController().signal;

    await beginGitHubAppInstallation(request, {
      actorId: ACTOR,
      workspaceId: WS,
      boardId: BOARD,
    }, signal, navigate);

    expect(mock).toHaveBeenCalledTimes(1);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/start`,
      { method: 'POST', signal },
    ]);
    expect(navigate).toHaveBeenCalledWith(new URL(installUrl()).toString());

    const raw = window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY);
    expect(raw).not.toBeNull();
    expect(raw).not.toContain('github.com');
    expect(raw).not.toContain(STATE);
    expect(raw).not.toContain('token');
    const stored = JSON.parse(raw ?? '{}') as Record<string, unknown>;
    expect(Object.keys(stored).sort()).toEqual([
      'actor',
      'boardId',
      'expiresAt',
      'intent',
      'workspaceId',
    ]);
    expect(stored).toMatchObject({
      actor: ACTOR,
      boardId: BOARD,
      intent: 'INSTALL',
      workspaceId: WS,
    });

    const context = readGitHubAppReturnContext(ACTOR);
    expect(context).not.toBeNull();
    expect(context?.expiresAt).toBeGreaterThan(Date.now());
    expect(context?.expiresAt).toBeLessThanOrEqual(Date.now() + 600_000 + 1000);

    mock.mockClear();
    navigate.mockClear();
    mock.mockResolvedValue({ workspaceId: WS, url: oauthUrl() });
    await beginGitHubAppInstallation(request, {
      actorId: ACTOR,
      workspaceId: WS,
      existing: true,
    }, undefined, navigate);
    expect(mock.mock.calls[0]?.[0]).toBe(
      `/api/v1/gitci/workspaces/${WS}/github-app/start?existing=true`,
    );
  });

  it('starts a task grant redirect without storing pipeline or authorization data', async () => {
    const { mock, request } = makeRequest();
    mock.mockResolvedValue({ workspaceId: WS, url: oauthUrl() });
    const navigate = vi.fn();
    const signal = new AbortController().signal;

    await beginDraftPrAuthorization(request, {
      actorId: ACTOR,
      boardId: BOARD,
      taskId: TASK,
      pipelineId: PIPELINE,
    }, signal, navigate);

    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/tasks/${TASK}/draft-pr-grant`,
      { method: 'POST', body: JSON.stringify({ pipelineId: PIPELINE }), signal },
    ]);
    expect(navigate).toHaveBeenCalledWith(new URL(oauthUrl()).toString());

    const raw = window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY);
    expect(raw).not.toBeNull();
    expect(raw).not.toContain(PIPELINE);
    expect(raw).not.toContain('github.com');
    const stored = JSON.parse(raw ?? '{}') as Record<string, unknown>;
    expect(Object.keys(stored).sort()).toEqual([
      'actor',
      'boardId',
      'expiresAt',
      'intent',
      'taskId',
      'workspaceId',
    ]);
    expect(stored).toMatchObject({
      actor: ACTOR,
      boardId: BOARD,
      intent: 'DRAFT',
      taskId: TASK,
      workspaceId: WS,
    });
  });

  it('rejects mismatched workspace or invalid provider url before storing context', async () => {
    const { mock, request } = makeRequest();
    const navigate = vi.fn();
    mock.mockResolvedValueOnce({ workspaceId: OTHER_WS, url: installUrl() });
    await expect(beginGitHubAppInstallation(request, {
      actorId: ACTOR,
      workspaceId: WS,
    }, undefined, navigate)).rejects.toThrow();
    expect(navigate).not.toHaveBeenCalled();
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();

    mock.mockResolvedValueOnce({ workspaceId: WS, url: 'https://evil.test/apps/x/installations/new?state=' + STATE });
    await expect(beginGitHubAppInstallation(request, {
      actorId: ACTOR,
      workspaceId: WS,
    }, undefined, navigate)).rejects.toThrow();
    expect(navigate).not.toHaveBeenCalled();
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).toBeNull();
  });

  it('validates stored context strictly for actor, expiry, intent fields, and extra keys', () => {
    const context = {
      workspaceId: WS,
      intent: 'INSTALL' as const,
      actor: ACTOR,
      expiresAt: Date.now() + 60_000,
      boardId: BOARD,
    };
    storeGitHubAppReturnContext(context);
    expect(readGitHubAppReturnContext(OTHER_WS)).toBeNull();
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).toBeNull();

    storeGitHubAppReturnContext(context);
    const raw = JSON.parse(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY) ?? '{}') as Record<string, unknown>;
    window.sessionStorage.setItem(GITHUB_APP_RETURN_STORAGE_KEY, JSON.stringify({
      ...raw,
      url: 'https://evil.test',
    }));
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).toBeNull();

    storeGitHubAppReturnContext(context);
    window.sessionStorage.setItem(GITHUB_APP_RETURN_STORAGE_KEY, JSON.stringify({
      ...context,
      expiresAt: Date.now() - 1,
    }));
    expect(readGitHubAppReturnContext(ACTOR)).toBeNull();

    expect(() => storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 10_000_000,
    })).toThrow();
  });

  it('continues safely, redirects only for the install intent, and returns exact safe destinations', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const installContext = {
      workspaceId: WS,
      intent: 'INSTALL' as const,
      actor: ACTOR,
      expiresAt: Date.now() + 60_000,
    };
    mock.mockResolvedValueOnce({ workspaceId: WS, url: null });
    await expect(recoverGitHubAppReturn(request, installContext, signal)).resolves.toEqual({
      workspaceId: WS,
      redirectUrl: null,
      destination: `/workspaces/${WS}/repositories`,
    });
    expect(mock.mock.calls[0]).toEqual([
      '/api/v1/gitci/github-app/continue',
      { method: 'POST', signal },
    ]);

    mock.mockResolvedValueOnce({ workspaceId: WS, url: oauthUrl() });
    await expect(recoverGitHubAppReturn(request, installContext, signal)).resolves.toEqual({
      workspaceId: WS,
      redirectUrl: new URL(oauthUrl()).toString(),
      destination: null,
    });

    const draftContext = {
      workspaceId: WS,
      intent: 'DRAFT' as const,
      actor: ACTOR,
      boardId: BOARD,
      taskId: TASK,
      expiresAt: Date.now() + 60_000,
    };
    mock.mockResolvedValueOnce({ workspaceId: WS, url: null });
    await expect(recoverGitHubAppReturn(request, draftContext, signal)).resolves.toEqual({
      workspaceId: WS,
      redirectUrl: null,
      destination: `/boards/${BOARD}?task=${TASK}`,
    });

    mock.mockResolvedValueOnce({ workspaceId: OTHER_WS, url: null });
    await expect(recoverGitHubAppReturn(request, draftContext, signal)).rejects.toThrow();

    mock.mockResolvedValueOnce({ workspaceId: WS, url: oauthUrl() });
    await expect(recoverGitHubAppReturn(request, draftContext, signal)).rejects.toThrow();
  });

  it('fetches installations and repositories, cancels, and saves only mapped fields', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    mock.mockResolvedValueOnce([{ id: 123, account: 'devflow-org' }]);
    await expect(fetchGitHubAppInstallations(request, WS, signal)).resolves.toEqual([
      { id: 123, account: 'devflow-org' },
    ]);
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/installations`,
      { signal },
    ]);

    mock.mockResolvedValueOnce([{ id: 456, name: 'devflow-org/widget' }]);
    await expect(fetchGitHubAppRepositories(request, WS, 123, signal)).resolves.toEqual([
      { id: 456, name: 'devflow-org/widget' },
    ]);
    expect(mock.mock.calls[1]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/repositories?installationId=123`,
      { signal },
    ]);

    mock.mockResolvedValueOnce(undefined);
    await cancelGitHubAppAuthorization(request, WS, signal);
    expect(mock.mock.calls[2]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/cancel`,
      { method: 'POST', signal },
    ]);

    const dirtySelection = {
      installationId: 123,
      repositoryId: 456,
      boardId: BOARD,
      upgradeRepositoryId: REPO,
      token: 'must-not-be-sent',
    };
    mock.mockResolvedValueOnce({ id: REPO });
    await expect(saveGitHubAppConnection(request, WS, dirtySelection, signal)).resolves.toEqual({
      id: REPO,
    });
    expect(mock.mock.calls[3]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/connections`,
      {
        method: 'POST',
        body: JSON.stringify({
          installationId: 123,
          repositoryId: 456,
          boardId: BOARD,
          upgradeRepositoryId: REPO,
        }),
        signal,
      },
    ]);
  });

  it('rejects invalid list payloads and invalid selection before network', async () => {
    const { mock, request } = makeRequest();
    mock.mockResolvedValueOnce([{ id: '123', account: 'devflow-org' }]);
    await expect(fetchGitHubAppInstallations(request, WS)).rejects.toThrow();

    mock.mockClear();
    await expect(saveGitHubAppConnection(request, WS, {
      installationId: 123,
      repositoryId: 456,
      boardId: 'not-a-uuid',
    })).rejects.toThrow();
    expect(mock).not.toHaveBeenCalled();
  });

  it('issues manual rollback and validates the exact mapped callback and secret', async () => {
    const { mock, request } = makeRequest();
    const signal = new AbortController().signal;
    const callbackUrl = `https://hooks.example.test/api/v1/gitci/webhook/github?repositoryId=${REPO}`;
    const manual = {
      id: REPO,
      callbackUrl,
      webhookSecret: 'a'.repeat(43),
    };
    mock.mockResolvedValueOnce(manual);
    await expect(rollbackGitHubAppConnectionToManual(request, WS, REPO, signal)).resolves.toEqual(
      manual,
    );
    expect(mock.mock.calls[0]).toEqual([
      `/api/v1/gitci/workspaces/${WS}/github-app/connections/${REPO}/manual`,
      { method: 'POST', signal },
    ]);

    expect(parseGitHubAppManualConnection({
      ...manual,
      callbackUrl: callbackUrl.replace(REPO, OTHER_WS),
    })).toBeNull();
    expect(parseGitHubAppManualConnection({
      ...manual,
      webhookSecret: 'short',
    })).toBeNull();
  });

  it('propagates typed request failures without blind retries', async () => {
    const { mock, request } = makeRequest();
    const failure = new Error('rate limited');
    mock.mockRejectedValueOnce(failure);
    await expect(continueGitHubAppAuthorization(request)).rejects.toBe(failure);
    expect(mock).toHaveBeenCalledTimes(1);
    expect(mock.mock.calls[0]).toEqual([
      '/api/v1/gitci/github-app/continue',
      { method: 'POST', signal: undefined },
    ]);

    mock.mockClear();
    await expect(startGitHubAppInstallation(request, 'bad')).rejects.toThrow();
    await expect(requestDraftPrGrant(request, TASK, 'bad')).rejects.toThrow();
    expect(mock).not.toHaveBeenCalled();
  });

  it('clears only the return context helper', () => {
    storeGitHubAppReturnContext({
      workspaceId: WS,
      intent: 'INSTALL',
      actor: ACTOR,
      expiresAt: Date.now() + 60_000,
    });
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).not.toBeNull();
    clearGitHubAppReturnContext();
    expect(window.sessionStorage.getItem(GITHUB_APP_RETURN_STORAGE_KEY)).toBeNull();
  });
});
