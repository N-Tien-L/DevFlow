// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardLabel } from '../../types/board';
import { BoardLabelsModal } from './BoardLabelsModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

interface RecordedCall {
  path: string;
  method: string;
  body: unknown;
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 20)));

async function waitFor(check: () => boolean, timeoutMs = 1500) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (check()) return;
    await settle();
  }
  if (!check()) throw new Error('Timed out waiting for the expected UI state.');
}

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function findButton(root: HTMLElement, label: string) {
  return Array.from(root.querySelectorAll('button')).find((button) =>
    (button.getAttribute('aria-label') ?? button.textContent ?? '').replace(/\s+/g, ' ').trim().includes(label),
  ) as HTMLButtonElement | undefined;
}

describe('BoardLabelsModal', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let calls: RecordedCall[] = [];

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    calls = [];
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
    vi.restoreAllMocks();
  });

  function mockAuth(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'tien@devflow.vn', fullName: 'Tiến Lâm', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn((path: string, init?: RequestInit) => {
        calls.push({ path, method: init?.method ?? 'GET', body: init?.body ? JSON.parse(String(init.body)) : undefined });
        return handler(path, init);
      }) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  function render(canEdit = true, onChanged = vi.fn()) {
    act(() => {
      root?.render(
        <BoardLabelsModal boardId="board-1" canEdit={canEdit} onClose={vi.fn()} onChanged={onChanged} />,
      );
    });
    return onChanged;
  }

  it('lists the catalog and creates a normalized label', async () => {
    const onChanged = vi.fn();
    mockAuth(async (path, init) => {
      if (path.endsWith('/labels') && (init?.method ?? 'GET') === 'GET') {
        return [{ id: 'label-1', boardId: 'board-1', name: 'Backend', color: '#111111' }] as BoardLabel[];
      }
      if (path.endsWith('/labels') && init?.method === 'POST') {
        return { id: 'label-2', boardId: 'board-1', name: 'Frontend', color: '#22AA22' } as BoardLabel;
      }
      throw new Error('unexpected request');
    });
    const changed = render(true, onChanged);
    await waitFor(() => Boolean(container?.textContent?.includes('Backend')));

    const nameInput = container?.querySelector('input[aria-label="Tên nhãn mới"]') as HTMLInputElement;
    act(() => setNativeValue(nameInput, 'Frontend'));
    const submit = findButton(container as HTMLElement, 'Thêm');
    act(() => submit?.click());
    await waitFor(() => changed.mock.calls.length > 0);

    const post = calls.find((call) => call.method === 'POST');
    expect(post?.path).toBe('/api/v1/boards/board-1/labels');
    expect(post?.body).toEqual({ name: 'Frontend', color: '#4F46E5' });
  });

  it('shows a duplicate-name error and keeps the entered text', async () => {
    mockAuth(async (_path, init) => {
      if ((init?.method ?? 'GET') === 'GET') return [] as BoardLabel[];
      if (init?.method === 'POST') throw new ApiError('Conflict', 409, { status: 409, code: 'LABEL_NAME_TAKEN' });
      throw new Error('unexpected request');
    });
    render();
    await waitFor(() => Boolean(container?.querySelector('input[aria-label="Tên nhãn mới"]')));

    const nameInput = container?.querySelector('input[aria-label="Tên nhãn mới"]') as HTMLInputElement;
    act(() => setNativeValue(nameInput, 'Backend'));
    act(() => findButton(container as HTMLElement, 'Thêm')?.click());
    await waitFor(() => Boolean(container?.textContent?.includes('Tên nhãn này đã tồn tại trên bảng.')));
    expect((container?.querySelector('input[aria-label="Tên nhãn mới"]') as HTMLInputElement).value).toBe('Backend');
  });

  it('hides write controls in read-only mode', async () => {
    mockAuth(async () => [{ id: 'label-1', boardId: 'board-1', name: 'Backend', color: '#111111' }] as BoardLabel[]);
    render(false);
    await waitFor(() => Boolean(container?.textContent?.includes('Backend')));
    expect(container?.querySelector('input[aria-label="Tên nhãn mới"]')).toBeNull();
    expect(findButton(container as HTMLElement, 'Xóa nhãn Backend')).toBeUndefined();
  });
});