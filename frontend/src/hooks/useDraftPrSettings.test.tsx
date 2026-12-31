// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../api/boardApi';
import { ApiError } from '../types/board';
import {
  useDraftPrSettings,
  type DraftPrSettingsController,
} from './useDraftPrSettings';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WORKSPACE = '11111111-1111-4111-8111-111111111111';
const REPOSITORY = '55555555-5555-4555-8555-555555555555';
const OTHER_REPOSITORY = '66666666-6666-4666-8666-666666666666';

type RequestInitStub = {
  method?: string;
  body?: string;
  signal?: AbortSignal;
};

let root: Root | null = null;
let container: HTMLDivElement;
let latest: DraftPrSettingsController | null = null;

function Harness({
  request,
  workspaceId = WORKSPACE,
  repositoryId = REPOSITORY,
  canManage = true,
}: {
  request: ApiRequest;
  workspaceId?: string;
  repositoryId?: string;
  canManage?: boolean;
}) {
  latest = useDraftPrSettings({
    request,
    workspaceId,
    repositoryId,
    canManage,
  });
  return null;
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

async function mount(props: Parameters<typeof Harness>[0]) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () => root?.render(<Harness {...props} />));
  await settle();
}

function rerender(props: Parameters<typeof Harness>[0]) {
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
});

describe('useDraftPrSettings', () => {
  it('starts off, loads settings without patching, and prevents double submission', async () => {
    let resolvePatch!: (value: unknown) => void;
    const patch = new Promise<unknown>((resolve) => {
      resolvePatch = resolve;
    });
    const { mock, request } = requestStub(async (_path, init) => {
      if (init?.method === 'PATCH') return patch;
      return { enabled: false, available: true, optInRevision: 1 };
    });
    await mount({ request });

    expect(latest!.settings).toEqual({
      enabled: false,
      available: true,
      optInRevision: 1,
    });
    expect(mock.mock.calls.filter(([, init]) => init?.method === 'PATCH')).toHaveLength(0);

    await act(async () => {
      void latest!.update(true);
      void latest!.update(true);
      await Promise.resolve();
      resolvePatch({ enabled: true, available: true, optInRevision: 2 });
      await patch;
    });
    await settle();

    const patches = mock.mock.calls.filter(([, init]) => init?.method === 'PATCH');
    expect(patches).toHaveLength(1);
    expect(JSON.parse(patches[0]?.[1]?.body ?? '{}')).toEqual({ enabled: true });
    expect(latest!.settings).toEqual({
      enabled: true,
      available: true,
      optInRevision: 2,
    });
  });

  it('does not load or update for a non-manager', async () => {
    const { mock, request } = requestStub(async () => {
      throw new Error('Should not be called');
    });
    await mount({ request, canManage: false });

    await act(async () => {
      await latest!.update(true);
      latest!.reload();
    });
    await settle();

    expect(mock).not.toHaveBeenCalled();
    expect(latest!.settings.enabled).toBe(false);
  });

  it('maps denied and throttled failures to safe copy and preserves Retry-After guidance', async () => {
    const { request } = requestStub(async () => {
      throw new ApiError('private authorization detail', 403, {
        code: 'DRAFT_PR_ACCESS_DENIED',
        detail: 'raw provider detail',
      });
    });
    await mount({ request });

    expect(latest!.error).toContain('không có quyền');
    expect(latest!.error).not.toContain('raw provider detail');
    expect(latest!.settings.enabled).toBe(false);
    await act(async () => root?.unmount());
    root = null;

    const limited = requestStub(async (_path, init) => {
      if (init?.method === 'PATCH') {
        throw new ApiError('limited', 429, {
          code: 'DRAFT_PR_RATE_LIMITED',
          retryAfterSeconds: 9,
        });
      }
      return { enabled: false, available: true, optInRevision: 1 };
    });
    await mount({ request: limited.request });
    await act(async () => {
      await latest!.update(true);
    });

    expect(latest!.retryAfterSeconds).toBe(9);
    expect(latest!.error).toContain('9');
    expect(latest!.settings.enabled).toBe(false);
  });

  it('ignores a late response for a previous repository scope', async () => {
    let resolveOld!: (value: unknown) => void;
    const oldRequest = new Promise<unknown>((resolve) => {
      resolveOld = resolve;
    });
    const { request } = requestStub(async (path) => {
      if (path.includes(REPOSITORY)) return oldRequest;
      return { enabled: true, available: true, optInRevision: 4 };
    });
    await mount({ request, repositoryId: REPOSITORY });

    await rerender({ request, repositoryId: OTHER_REPOSITORY });
    await settle();

    await act(async () => {
      resolveOld({ enabled: false, available: true, optInRevision: 1 });
      await Promise.resolve();
    });
    await settle();

    expect(latest!.settings).toEqual({
      enabled: true,
      available: true,
      optInRevision: 4,
    });
  });
});
