// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ApiRequest } from '../../api/boardApi';
import { ApiError } from '../../types/board';
import { DraftPrSettings } from './DraftPrSettings';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WORKSPACE = '11111111-1111-4111-8111-111111111111';
const REPOSITORY = '55555555-5555-4555-8555-555555555555';

let root: Root | null = null;
let container: HTMLDivElement;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 0)));

function requestStub(handler: (path: string, init?: { method?: string; body?: string }) => Promise<unknown>) {
  const mock = vi.fn(handler);
  return { mock, request: mock as unknown as ApiRequest };
}

async function mount(request: ApiRequest, canManage = true) {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
  await act(async () =>
    root?.render(
      <DraftPrSettings
        request={request}
        workspaceId={WORKSPACE}
        repositoryId={REPOSITORY}
        canManage={canManage}
      />,
    ));
  await settle();
}

afterEach(async () => {
  await act(async () => root?.unmount());
  root = null;
  container?.remove();
});

describe('DraftPrSettings component', () => {
  it('shows a default-off checkbox and patches only after an explicit change', async () => {
    const { mock, request } = requestStub(async (_path, init) => {
      if (init?.method === 'PATCH') {
        return { enabled: true, available: true, optInRevision: 2 };
      }
      return { enabled: false, available: true, optInRevision: 1 };
    });
    await mount(request);

    const checkbox = container.querySelector<HTMLInputElement>('input[type="checkbox"]');
    expect(checkbox?.checked).toBe(false);
    expect(mock.mock.calls.filter(([, init]) => init?.method === 'PATCH')).toHaveLength(0);

    await act(async () => checkbox?.click());
    await settle();

    expect(container.querySelector<HTMLInputElement>('input[type="checkbox"]')?.checked).toBe(true);
    expect(mock.mock.calls.filter(([, init]) => init?.method === 'PATCH')).toHaveLength(1);
  });

  it('hides controls from members and still reads only for managers', async () => {
    const { mock, request } = requestStub(async () => {
      throw new Error('Should not be called');
    });
    await mount(request, false);

    expect(mock).not.toHaveBeenCalled();
    expect(container.querySelector('input[type="checkbox"]')).toBeNull();
    expect(container.textContent).toContain('Chỉ OWNER hoặc ADMIN');
  });

  it('disables opt-in when unavailable and displays safe authorization errors', async () => {
    const unavailable = requestStub(async () => ({
      enabled: false,
      available: false,
      optInRevision: 1,
    }));
    await mount(unavailable.request);

    const checkbox = container.querySelector<HTMLInputElement>('input[type="checkbox"]');
    expect(checkbox?.disabled).toBe(true);
    expect(container.textContent).toContain('chưa khả dụng');
    await act(async () => root?.unmount());
    root = null;

    const denied = requestStub(async () => {
      throw new ApiError('provider raw text', 403, {
        code: 'DRAFT_PR_ACCESS_DENIED',
        detail: 'private output',
      });
    });
    await mount(denied.request);

    expect(container.querySelector('[role="alert"]')?.textContent).toContain('không có quyền');
    expect(container.textContent).not.toContain('private output');
  });
});
