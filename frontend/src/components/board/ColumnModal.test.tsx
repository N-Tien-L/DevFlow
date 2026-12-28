// @vitest-environment jsdom
import { act } from 'react';
import type { ReactElement } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { COLUMN_NAME_MAX_LENGTH } from '../../board/boardValidation';
import { ApiError, type BoardColumn, type ColumnResponse, type TaskListItem } from '../../types/board';
import { ColumnModal } from './ColumnModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const baseColumn: BoardColumn = {
  id: 'col-1',
  boardId: 'board-1',
  name: 'Đang làm',
  position: 1,
  statusCategory: 'IN_PROGRESS',
  createdAt: '2026-12-01T08:00:00Z',
  updatedAt: '2026-12-01T08:00:00Z',
  tasks: [],
  totalElements: 0,
  totalPages: 0,
  loadedPages: 0,
  complete: true,
  loading: false,
  error: null,
};

const emptyTask: TaskListItem = {
  id: 'task-1',
  taskKey: 'T-101',
  columnId: 'col-1',
  title: 'Công việc đang làm',
  priority: 'MEDIUM',
  assigneeId: null,
  dueDate: null,
  position: 0,
  statusCategory: 'IN_PROGRESS',
  labels: [],
  updatedAt: '2026-12-01T08:00:00Z',
};

const savedColumn: ColumnResponse = {
  id: 'col-1',
  boardId: 'board-1',
  name: 'Đang làm',
  position: 1,
  statusCategory: 'IN_PROGRESS',
  createdAt: '2026-12-01T08:00:00Z',
  updatedAt: '2026-12-01T08:05:00Z',
};

function columnWith(overrides: Partial<BoardColumn>): BoardColumn {
  return { ...baseColumn, ...overrides };
}

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function deferred<T>() {
  let resolve: ((value: T) => void) | undefined;
  const promise = new Promise<T>((res) => {
    resolve = res;
  });
  return {
    promise,
    resolve: (value: T) => resolve?.(value),
  };
}

type RequestCall = { path: string; init?: RequestInit };

function findButton(root: HTMLElement | null, text: string) {
  return Array.from(root?.querySelectorAll<HTMLButtonElement>('button') ?? []).find((button) =>
    button.textContent?.includes(text),
  );
}

describe('ColumnModal', () => {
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

  async function renderModal(node: ReactElement) {
    await act(async () => {
      root?.render(node);
    });
    await settle();
  }

  function nameInput() {
    return container?.querySelector<HTMLInputElement>('#column-name') ?? null;
  }

  function submitButton() {
    return container?.querySelector<HTMLButtonElement>('button[type="submit"]') ?? null;
  }

  it('creates a column with a trimmed name and the chosen status category', async () => {
    const onClose = vi.fn();
    const onSaved = vi.fn();
    const calls: RequestCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, init });
      return {
        ...savedColumn,
        id: 'col-9',
        name: 'Chờ duyệt',
        statusCategory: 'IN_REVIEW',
        position: 3,
      } satisfies ColumnResponse;
    });

    await renderModal(
      <ColumnModal mode="create" boardId="board-1" onClose={onClose} onSaved={onSaved} />,
    );

    expect(container?.querySelector('dialog')).not.toBeNull();
    expect(container?.textContent).toContain('Thêm cột mới');
    expect(container?.textContent).toContain(`0/${COLUMN_NAME_MAX_LENGTH}`);
    expect(nameInput()?.getAttribute('maxLength')).toBe(String(COLUMN_NAME_MAX_LENGTH));

    // Submitting an empty name is blocked by inline validation, never by the network.
    await act(async () => {
      submitButton()?.click();
    });
    await settle();
    expect(container?.textContent).toContain('Vui lòng nhập tên cột.');
    expect(calls).toHaveLength(0);

    await act(async () => {
      setNativeValue(nameInput() as HTMLInputElement, '  Chờ duyệt  ');
    });
    const reviewRadio = container?.querySelector<HTMLInputElement>(
      'input[type="radio"][value="IN_REVIEW"]',
    );
    await act(async () => {
      reviewRadio?.click();
    });
    expect(reviewRadio?.checked).toBe(true);
    expect(container?.textContent).toContain(`13/${COLUMN_NAME_MAX_LENGTH}`);

    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0].path).toBe('/api/v1/boards/board-1/columns');
    expect(calls[0].init?.method).toBe('POST');
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({
      name: 'Chờ duyệt',
      statusCategory: 'IN_REVIEW',
    });
    expect(onSaved).toHaveBeenCalledWith(expect.objectContaining({ id: 'col-9' }));
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('locks statusCategory changes and column deletion for a non-empty column, sending only the renamed field', async () => {
    const onClose = vi.fn();
    const onSaved = vi.fn();
    const onDeleted = vi.fn();
    const calls: RequestCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, init });
      return { ...savedColumn, name: 'Việc đang làm' } satisfies ColumnResponse;
    });

    const column = columnWith({ totalElements: 3, tasks: [emptyTask] });
    await renderModal(
      <ColumnModal mode="edit" column={column} onClose={onClose} onSaved={onSaved} onDeleted={onDeleted} />,
    );

    expect(container?.textContent).toContain('Không thể đổi nhóm trạng thái khi cột đang có công việc.');
    expect(container?.textContent).toContain('Chuyển hoặc xóa toàn bộ công việc trước khi xóa cột này.');

    const radios = Array.from(
      container?.querySelectorAll<HTMLInputElement>('input[type="radio"]') ?? [],
    );
    expect(radios).toHaveLength(4);
    expect(radios.every((radio) => radio.disabled)).toBe(true);

    const deleteButton = findButton(container, 'Xóa cột');
    expect(deleteButton?.disabled).toBe(true);

    // Nothing changed yet: saving stays disabled.
    expect(submitButton()?.disabled).toBe(true);

    await act(async () => {
      setNativeValue(nameInput() as HTMLInputElement, 'Việc đang làm');
    });
    expect(submitButton()?.disabled).toBe(false);

    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0].path).toBe('/api/v1/columns/col-1');
    expect(calls[0].init?.method).toBe('PATCH');
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ name: 'Việc đang làm' });
    expect(onSaved).toHaveBeenCalledTimes(1);
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it.each([['', true], ['true', false]])('offers deletion unless the split stack keeps it closed (%s)', async (split, offered) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    mockAuth(async () => undefined);
    await renderModal(
      <ColumnModal mode="edit" column={baseColumn} onClose={vi.fn()} onSaved={vi.fn()} onDeleted={vi.fn()} />,
    );
    expect(nameInput()?.value).toBe(baseColumn.name);
    expect(container?.textContent?.includes('Xóa cột')).toBe(offered);
  });

  it('deletes an empty column only after the inline two-step confirmation', async () => {
    const onClose = vi.fn();
    const onSaved = vi.fn();
    const onDeleted = vi.fn();
    const calls: RequestCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, init });
      return undefined;
    });

    await renderModal(
      <ColumnModal
        mode="edit"
        column={columnWith({ totalElements: 0, tasks: [] })}
        onClose={onClose}
        onSaved={onSaved}
        onDeleted={onDeleted}
      />,
    );

    expect(submitButton()?.disabled).toBe(true);
    expect(findButton(container, 'Xác nhận xóa cột')).toBeUndefined();

    await act(async () => {
      findButton(container, 'Xóa cột')?.click();
    });
    expect(calls).toHaveLength(0);
    expect(container?.textContent).toContain('Hành động này không thể hoàn tác.');

    // Cancelling the confirmation keeps the column untouched.
    await act(async () => {
      findButton(container, 'Hủy')?.click();
    });
    expect(findButton(container, 'Xác nhận xóa cột')).toBeUndefined();
    expect(calls).toHaveLength(0);

    await act(async () => {
      findButton(container, 'Xóa cột')?.click();
    });
    await act(async () => {
      findButton(container, 'Xác nhận xóa cột')?.click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(calls[0].path).toBe('/api/v1/columns/col-1');
    expect(calls[0].init?.method).toBe('DELETE');
    expect(onDeleted).toHaveBeenCalledWith('col-1');
    expect(onSaved).not.toHaveBeenCalled();
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('surfaces a localized error when the server rejects deletion with 409 COLUMN_NOT_EMPTY', async () => {
    const onClose = vi.fn();
    const onDeleted = vi.fn();
    mockAuth(async () => {
      throw new ApiError('Conflict', 409, { status: 409, code: 'COLUMN_NOT_EMPTY' });
    });

    await renderModal(
      <ColumnModal
        mode="edit"
        column={columnWith({ totalElements: 0, tasks: [] })}
        onClose={onClose}
        onSaved={vi.fn()}
        onDeleted={onDeleted}
      />,
    );

    await act(async () => {
      findButton(container, 'Xóa cột')?.click();
    });
    await act(async () => {
      findButton(container, 'Xác nhận xóa cột')?.click();
    });
    await settle();

    const alert = container?.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('Cột vẫn còn công việc nên chưa thể xóa hoặc đổi nhóm trạng thái.');
    expect(onDeleted).not.toHaveBeenCalled();
    expect(onClose).not.toHaveBeenCalled();
    // The confirmation step resets so the destructive intent expires.
    expect(findButton(container, 'Xác nhận xóa cột')).toBeUndefined();
    expect(findButton(container, 'Xóa cột')?.disabled).toBe(false);
  });

  it('disables submission while keeping Cancel enabled during 429 countdown, and clears banner when countdown finishes', async () => {
    const onSaved = vi.fn();
    const onClose = vi.fn();
    mockAuth(async () => {
      throw new ApiError('Too many requests', 429, {
        status: 429,
        code: 'RATE_LIMIT_EXCEEDED',
        retryAfterSeconds: 2,
      });
    });

    await renderModal(
      <ColumnModal mode="create" boardId="board-1" onClose={onClose} onSaved={onSaved} />,
    );
    vi.useFakeTimers();
    try {
      await act(async () => {
        setNativeValue(nameInput() as HTMLInputElement, 'Cột mới');
      });
      await act(async () => {
        submitButton()?.click();
        await Promise.resolve();
      });

      expect(container?.textContent).toContain('Bạn thao tác quá nhanh. Vui lòng thử lại sau 2 giây.');
      expect(submitButton()?.disabled).toBe(true);
      expect(findButton(container, 'Hủy')?.disabled).toBe(false);
      expect(onSaved).not.toHaveBeenCalled();

      await act(async () => {
        vi.advanceTimersByTime(3_000);
      });

      expect(container?.textContent).not.toContain('Bạn thao tác quá nhanh');
      expect(submitButton()?.disabled).toBe(false);
    } finally {
      vi.useRealTimers();
    }
  });

  it('localizes raw English server fieldErrors instead of leaking Hibernate messages', async () => {
    mockAuth(async () => {
      throw new ApiError('Bad request', 400, {
        status: 400,
        code: 'VALIDATION_FAILED',
        errors: { name: 'size must be between 0 and 100' },
      });
    });

    await renderModal(
      <ColumnModal mode="create" boardId="board-1" onClose={vi.fn()} onSaved={vi.fn()} />,
    );
    await act(async () => {
      setNativeValue(nameInput() as HTMLInputElement, 'Đang làm');
    });
    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(container?.textContent).toContain('Tên cột không hợp lệ');
    expect(container?.textContent).not.toContain('size must be between');
    expect(nameInput()?.getAttribute('aria-invalid')).toBe('true');
  });

  it('blocks closing (Escape and close button) while a save is in flight', async () => {
    const onClose = vi.fn();
    const onSaved = vi.fn();
    const pending = deferred<ColumnResponse>();
    mockAuth(() => pending.promise);

    await renderModal(
      <ColumnModal mode="create" boardId="board-1" onClose={onClose} onSaved={onSaved} />,
    );
    await act(async () => {
      setNativeValue(nameInput() as HTMLInputElement, 'Cột đang tạo');
    });
    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(submitButton()?.disabled).toBe(true);
    const dialog = container?.querySelector('dialog');
    let cancelEvent: Event | null = null;
    await act(async () => {
      cancelEvent = new Event('cancel', { cancelable: true });
      dialog?.dispatchEvent(cancelEvent);
    });
    expect(cancelEvent?.defaultPrevented).toBe(true);
    await act(async () => {
      container
        ?.querySelector<HTMLButtonElement>('button[aria-label="Đóng cửa sổ cột"]')
        ?.click();
    });
    expect(onClose).not.toHaveBeenCalled();

    await act(async () => {
      pending.resolve(savedColumn);
      await Promise.resolve();
    });
    await settle();

    expect(onSaved).toHaveBeenCalledTimes(1);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('validates, saves, and clears optional per-column WIP limits (1..500) cleanly (T-074)', async () => {
    const onClose = vi.fn();
    const onSaved = vi.fn();
    const calls: RequestCall[] = [];
    mockAuth(async (path, init) => {
      calls.push({ path, init });
      const body = JSON.parse(String(init?.body ?? '{}'));
      return {
        ...savedColumn,
        wipLimit: body.wipLimit ?? null,
      } satisfies ColumnResponse;
    });

    const column = columnWith({ wipLimit: 3, totalElements: 2, tasks: [emptyTask] });
    await renderModal(
      <ColumnModal mode="edit" column={column} onClose={onClose} onSaved={onSaved} onDeleted={vi.fn()} />,
    );

    const wipInput = container?.querySelector<HTMLInputElement>('#column-wip-limit');
    expect(wipInput?.value).toBe('3');
    expect(submitButton()?.disabled).toBe(true);

    // Invalid WIP limit (0, 501, 2.5) is caught inline without calling the API.
    for (const invalid of ['0', '501', '2.5']) {
      await act(async () => {
        setNativeValue(wipInput as HTMLInputElement, invalid);
      });
      await act(async () => {
        submitButton()?.click();
      });
      await settle();
      expect(container?.textContent).toContain('Giới hạn WIP phải là số nguyên từ 1 đến 500');
      expect(wipInput?.getAttribute('aria-invalid')).toBe('true');
      expect(calls).toHaveLength(0);
    }

    // Valid edit sends only wipLimit.
    await act(async () => {
      setNativeValue(wipInput as HTMLInputElement, '5');
    });
    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ wipLimit: 5 });
    expect(onSaved).toHaveBeenCalledWith(expect.objectContaining({ wipLimit: 5 }));

    // Clearing WIP limit sends explicit wipLimit: null.
    calls.length = 0;
    onSaved.mockClear();
    onClose.mockClear();
    await renderModal(
      <ColumnModal mode="edit" column={columnWith({ wipLimit: 5 })} onClose={onClose} onSaved={onSaved} onDeleted={vi.fn()} />,
    );
    const clearBtn = findButton(container, 'Xóa giới hạn');
    expect(clearBtn).toBeDefined();
    await act(async () => {
      clearBtn?.click();
    });
    await act(async () => {
      submitButton()?.click();
    });
    await settle();

    expect(calls).toHaveLength(1);
    expect(JSON.parse(String(calls[0].init?.body))).toEqual({ wipLimit: null });
  });
});