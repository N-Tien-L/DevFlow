// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardState } from '../../types/board';
import { BoardSettingsModal } from './BoardSettingsModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

interface RecordedCall {
  path: string;
  method: string;
  body: unknown;
}

const activeBoard: BoardState = {
  id: 'board-1',
  workspaceId: 'ws-1',
  name: 'Sprint 12',
  description: 'Mô tả cũ',
  archived: false,
  createdAt: '2026-12-01T08:00:00Z',
  updatedAt: '2026-12-01T08:00:00Z',
  columns: [],
};

const archivedBoard: BoardState = { ...activeBoard, archived: true };

function jsonBody(init?: RequestInit): unknown {
  return init?.body ? (JSON.parse(String(init.body)) as unknown) : undefined;
}

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement, value: string) {
  const proto = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function apiError(status: number, problem?: { code?: string; retryAfterSeconds?: number; errors?: Record<string, string> }, uncertain = false) {
  return new ApiError(`HTTP ${status}`, status, { status, ...problem }, uncertain);
}

describe('BoardSettingsModal', () => {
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
    vi.unstubAllEnvs();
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
      request: vi.fn(handler) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  function input(id: string) {
    const element = container?.querySelector<HTMLInputElement | HTMLTextAreaElement>(`#${id}`);
    if (!element) throw new Error(`${id} not found`);
    return element;
  }

  function buttonByText(label: string) {
    const button = Array.from(container?.querySelectorAll('button') ?? []).find((entry) =>
      entry.textContent?.includes(label),
    );
    if (!button) throw new Error(`button "${label}" not found`);
    return button;
  }

  function saveButton() {
    const button = container?.querySelector<HTMLButtonElement>('form button[type="submit"]');
    if (!button) throw new Error('save button not found');
    return button;
  }

  it('keeps save disabled until a field changes, then PATCHes only the changed name', async () => {
    const calls: RecordedCall[] = [];
    const onUpdated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      return { ...activeBoard, name: 'Sprint 12 - Mới' };
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={onUpdated} onDeleted={vi.fn()} />,
      );
    });

    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
    expect(container?.textContent).toContain('Thông tin board');
    expect(container?.textContent).toContain('Lưu trữ / Khôi phục board');
    expect(container?.textContent).toContain('Vùng nguy hiểm — Xóa board');
    expect(saveButton().disabled).toBe(true);
    expect(input('board-settings-name')).toHaveProperty('value', 'Sprint 12');

    await act(async () => {
      setNativeValue(input('board-settings-name') as HTMLInputElement, 'Sprint 12 - Mới');
    });
    expect(container?.textContent).toContain('Có thay đổi chưa lưu');
    expect(saveButton().disabled).toBe(false);

    await act(async () => {
      saveButton().click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ path: '/api/v1/boards/board-1', method: 'PATCH' });
    expect(calls[0].body).toEqual({ name: 'Sprint 12 - Mới' });
    expect(onUpdated).toHaveBeenCalledTimes(1);
    expect(onUpdated.mock.calls[0][0]).toMatchObject({ id: 'board-1', name: 'Sprint 12 - Mới' });
    expect(container?.textContent).toContain('Đã lưu thông tin board.');
  });

  it('sends only the description field and clears it to null when emptied', async () => {
    const calls: RecordedCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      return { ...activeBoard, description: null };
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={vi.fn()} />,
      );
    });

    await act(async () => {
      setNativeValue(input('board-settings-description') as HTMLTextAreaElement, '   ');
    });
    expect(saveButton().disabled).toBe(false);

    await act(async () => {
      saveButton().click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0].body).toEqual({ description: null });
  });

  it('locks edits on an archived board and restores it with only the archived flag', async () => {
    const calls: RecordedCall[] = [];
    const onUpdated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      return { ...archivedBoard, archived: false };
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={archivedBoard} onClose={vi.fn()} onUpdated={onUpdated} onDeleted={vi.fn()} />,
      );
    });

    expect(container?.textContent).toContain('Đang lưu trữ');
    expect(container?.textContent).toContain(
      'Board đang lưu trữ — hãy khôi phục trước khi chỉnh sửa thông tin.',
    );
    expect(input('board-settings-name')).toHaveProperty('disabled', true);
    expect(input('board-settings-description')).toHaveProperty('disabled', true);
    expect(saveButton().disabled).toBe(true);

    await act(async () => {
      buttonByText('Khôi phục board').click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0]).toMatchObject({ path: '/api/v1/boards/board-1', method: 'PATCH' });
    expect(calls[0].body).toEqual({ archived: false });
    expect(Object.keys(calls[0].body as Record<string, unknown>)).toEqual(['archived']);
    expect(onUpdated).toHaveBeenCalledWith(expect.objectContaining({ id: 'board-1', archived: false }));
  });

  it('archives an active board with only the archived flag', async () => {
    const calls: RecordedCall[] = [];
    const onUpdated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      return { ...activeBoard, archived: true };
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={onUpdated} onDeleted={vi.fn()} />,
      );
    });

    await act(async () => {
      buttonByText('Lưu trữ board').click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0].body).toEqual({ archived: true });
    expect(Object.keys(calls[0].body as Record<string, unknown>)).toEqual(['archived']);
    expect(onUpdated).toHaveBeenCalledWith(expect.objectContaining({ archived: true }));
  });

  it.each([['', true], ['true', false]])('offers deletion unless the split stack keeps it closed (%s)', async (split, offered) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    mockAuth(async () => undefined);
    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={vi.fn()} />,
      );
    });
    expect(saveButton()).toBeTruthy();
    expect(container?.textContent?.includes('Xóa board')).toBe(offered);
  });

  it('requires typing the exact board name before deleting and closes after success', async () => {
    const calls: RecordedCall[] = [];
    const onDeleted = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      if (init?.method === 'DELETE') return undefined;
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={onDeleted} />,
      );
    });

    expect(container?.textContent).toContain(
      'Xóa board sẽ xóa vĩnh viễn toàn bộ cột, công việc và bình luận bên trong.',
    );
    expect(buttonByText('Xóa board vĩnh viễn').disabled).toBe(true);

    await act(async () => {
      setNativeValue(input('board-settings-confirm-name') as HTMLInputElement, 'Sprint 1');
    });
    expect(container?.textContent).toContain('Tên chưa khớp với tên board hiện tại.');
    expect(buttonByText('Xóa board vĩnh viễn').disabled).toBe(true);

    await act(async () => {
      setNativeValue(input('board-settings-confirm-name') as HTMLInputElement, '  Sprint 12  ');
    });
    expect(buttonByText('Xóa board vĩnh viễn').disabled).toBe(false);

    await act(async () => {
      buttonByText('Xóa board vĩnh viễn').click();
    });
    await settle();

    expect(calls).toEqual([
      { path: '/api/v1/boards/board-1', method: 'DELETE', body: undefined },
    ]);
    expect(onDeleted).toHaveBeenCalledTimes(1);
    expect(onDeleted).toHaveBeenCalledWith('board-1');
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(false);
  });

  it('keeps the board and shows a localized error when deletion fails', async () => {
    const onDeleted = vi.fn();
    mockAuth(async () => {
      throw apiError(409, { code: 'BOARD_BUSY' });
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={onDeleted} />,
      );
    });

    await act(async () => {
      setNativeValue(input('board-settings-confirm-name') as HTMLInputElement, 'Sprint 12');
    });
    await act(async () => {
      buttonByText('Xóa board vĩnh viễn').click();
    });
    await settle();

    expect(container?.textContent).toContain(
      'Board đang được cập nhật bởi thao tác khác. Vui lòng thử lại sau giây lát.',
    );
    expect(onDeleted).not.toHaveBeenCalled();
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(true);
  });

  it('maps server field errors onto the name input and rejects an oversized name locally', async () => {
    const calls: RecordedCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      throw apiError(400, { code: 'FIELD_REQUIRED', errors: { name: 'must not be blank' } });
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={vi.fn()} />,
      );
    });

    await act(async () => {
      setNativeValue(input('board-settings-name') as HTMLInputElement, 'Tên mới');
    });
    await act(async () => {
      saveButton().click();
    });
    await settle();

    expect(container?.querySelector('#board-settings-name-error')?.textContent).toContain(
      'Tên board cần có ký tự hiển thị',
    );

    await act(async () => {
      setNativeValue(input('board-settings-name') as HTMLInputElement, 'a'.repeat(256));
    });
    await act(async () => {
      saveButton().click();
    });
    await settle();

    expect(container?.querySelector('#board-settings-name-error')?.textContent).toContain(
      'Tên board không được dài quá 255 ký tự.',
    );
    // The second submit was blocked locally: only the first (server-rejected) request was sent.
    expect(calls).toHaveLength(1);
  });

  it('starts a retry countdown and disables saving on a 429 rate limit', async () => {
    mockAuth(async () => {
      throw apiError(429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 6 });
    });

    await act(async () => {
      root?.render(
        <BoardSettingsModal board={activeBoard} onClose={vi.fn()} onUpdated={vi.fn()} onDeleted={vi.fn()} />,
      );
    });

    await act(async () => {
      setNativeValue(input('board-settings-description') as HTMLTextAreaElement, 'Mô tả mới');
    });
    await act(async () => {
      saveButton().click();
    });
    await settle();

    expect(container?.textContent).toContain('Bạn thao tác quá nhanh. Vui lòng thử lại sau 6 giây.');
    expect(saveButton().disabled).toBe(true);
    expect(saveButton().textContent).toContain('Thử lại sau 6 giây');
  });
});