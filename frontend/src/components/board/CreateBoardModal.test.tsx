// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardResponse, type ColumnResponse, type ColumnStatusCategory } from '../../types/board';
import { CreateBoardModal } from './CreateBoardModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

interface RecordedCall {
  path: string;
  method: string;
  body: unknown;
}

const board: BoardResponse = {
  id: 'board-1',
  workspaceId: 'ws-1',
  name: 'Board mới',
  description: null,
  archived: false,
  createdAt: '2026-12-01T08:00:00Z',
  updatedAt: '2026-12-01T08:00:00Z',
  columns: [],
};

function columnResponse(boardId: string, index: number, input: { name: string; statusCategory: ColumnStatusCategory }): ColumnResponse {
  return {
    id: `col-${index}`,
    boardId,
    name: input.name,
    position: index,
    statusCategory: input.statusCategory,
    createdAt: '2026-12-01T08:00:00Z',
    updatedAt: '2026-12-01T08:00:00Z',
  };
}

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

describe('CreateBoardModal', () => {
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

  function typeName(value: string) {
    const input = container?.querySelector<HTMLInputElement>('#create-board-name');
    if (!input) throw new Error('name input not found');
    setNativeValue(input, value);
  }

  function submitForm() {
    const button = container?.querySelector<HTMLButtonElement>('form button[type="submit"]');
    if (!button) throw new Error('submit button not found');
    button.click();
  }

  it('opens with the standard template selected and creates the board plus four sequential columns', async () => {
    const calls: RecordedCall[] = [];
    const onCreated = vi.fn();

    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      if (path === '/api/v1/boards') return board;
      if (path === '/api/v1/boards/board-1/columns') {
        const input = jsonBody(init) as { name: string; statusCategory: ColumnStatusCategory };
        return columnResponse('board-1', calls.length, input);
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    const dialog = container?.querySelector('dialog');
    expect(dialog?.hasAttribute('open')).toBe(true);
    expect(container?.textContent).toContain('Tạo board mới');
    expect(container?.textContent).toContain('Kanban tiêu chuẩn (4 cột)');
    for (const label of ['Cần làm', 'Đang làm', 'Chờ duyệt', 'Hoàn thành']) {
      expect(container?.textContent).toContain(label);
    }
    expect(container?.querySelector<HTMLInputElement>('input[value="standard"]')?.checked).toBe(true);
    expect(container?.textContent).toContain('0/255');

    await act(async () => {
      typeName('  Sprint 12  ');
    });
    expect(container?.textContent).toContain('13/255');

    await act(async () => {
      submitForm();
    });
    await settle();

    expect(calls[0]).toMatchObject({
      path: '/api/v1/boards',
      method: 'POST',
      body: { workspaceId: 'ws-1', name: 'Sprint 12', description: null },
    });
    const columnCalls = calls.filter((call) => call.path === '/api/v1/boards/board-1/columns');
    expect(columnCalls.map((call) => (call.body as { statusCategory: string }).statusCategory)).toEqual([
      'TODO',
      'IN_PROGRESS',
      'IN_REVIEW',
      'DONE',
    ]);
    expect(onCreated).toHaveBeenCalledTimes(1);
    const [created, warning] = onCreated.mock.calls[0] as [BoardResponse, string | undefined];
    expect(created.id).toBe('board-1');
    expect(created.columns).toHaveLength(4);
    expect(created.columns.map((entry) => entry.name)).toEqual(['Cần làm', 'Đang làm', 'Chờ duyệt', 'Hoàn thành']);
    expect(warning).toBeUndefined();
    expect(dialog?.hasAttribute('open')).toBe(false);
  });

  it('shows the inline name error and never calls the API when the name is blank', async () => {
    const calls: RecordedCall[] = [];
    const onCreated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      return board;
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    await act(async () => {
      typeName('   ');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(container?.textContent).toContain('Vui lòng nhập tên board.');
    expect(calls).toHaveLength(0);
    expect(onCreated).not.toHaveBeenCalled();
  });

  it('creates an empty board when the empty template is selected', async () => {
    const calls: RecordedCall[] = [];
    const onCreated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      if (path === '/api/v1/boards') return board;
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    const emptyRadio = container?.querySelector<HTMLInputElement>('input[value="empty"]');
    await act(async () => {
      emptyRadio?.click();
    });
    expect(emptyRadio?.checked).toBe(true);

    await act(async () => {
      typeName('Board trống');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(calls.map((call) => call.path)).toEqual(['/api/v1/boards']);
    const [created, warning] = onCreated.mock.calls[0] as [BoardResponse, string | undefined];
    expect(created.columns).toEqual([]);
    expect(warning).toBeUndefined();
  });

  it('closes with a partial warning when a default column fails so the board is never duplicated', async () => {
    const calls: RecordedCall[] = [];
    const onCreated = vi.fn();
    mockAuth(async (path, init) => {
      calls.push({ path, method: init?.method ?? 'GET', body: jsonBody(init) });
      if (path === '/api/v1/boards') return board;
      if (path === '/api/v1/boards/board-1/columns') {
        const input = jsonBody(init) as { name: string; statusCategory: ColumnStatusCategory };
        if (input.statusCategory === 'IN_PROGRESS') throw apiError(500);
        return columnResponse('board-1', calls.length, input);
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    await act(async () => {
      typeName('Board lỗi cột');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(calls.filter((call) => call.path === '/api/v1/boards')).toHaveLength(1);
    expect(onCreated).toHaveBeenCalledTimes(1);
    const [created, warning] = onCreated.mock.calls[0] as [BoardResponse, string | undefined];
    expect(created.columns.map((entry) => entry.name)).toEqual(['Cần làm']);
    expect(warning).toBe(
      'Đã tạo board nhưng chưa tạo đủ 4 cột mặc định. Bạn có thể thêm cột trực tiếp trên board.',
    );
    expect(container?.querySelector('dialog')?.hasAttribute('open')).toBe(false);
    // The form must not remain in a retryable state that could create a second board.
    expect(container?.textContent).not.toContain('Đang tạo board');
  });

  it('maps server field errors onto the matching input', async () => {
    const onCreated = vi.fn();
    mockAuth(async (path) => {
      if (path === '/api/v1/boards') {
        throw apiError(400, { code: 'FIELD_REQUIRED', errors: { name: 'must not be blank' } });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    await act(async () => {
      typeName('Tên hợp lệ');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(container?.querySelector('#create-board-name-error')?.textContent).toContain(
      'Tên board cần có ký tự hiển thị',
    );
    expect(onCreated).not.toHaveBeenCalled();
  });

  it('starts a retry countdown and disables submit on a 429 rate limit', async () => {
    const onCreated = vi.fn();
    mockAuth(async (path) => {
      if (path === '/api/v1/boards') {
        throw apiError(429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 7 });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    await act(async () => {
      typeName('Board bị giới hạn');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(container?.textContent).toContain('Bạn thao tác quá nhanh. Vui lòng thử lại sau 7 giây.');
    const submit = container?.querySelector<HTMLButtonElement>('form button[type="submit"]');
    expect(submit?.disabled).toBe(true);
    expect(submit?.textContent).toContain('Thử lại sau 7 giây');
    expect(onCreated).not.toHaveBeenCalled();
  });

  it('reports an uncertain create failure without inviting a blind retry', async () => {
    mockAuth(async (path) => {
      if (path === '/api/v1/boards') throw apiError(0, undefined, true);
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <CreateBoardModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });

    await act(async () => {
      typeName('Board mất kết nối');
    });
    await act(async () => {
      submitForm();
    });
    await settle();

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain(
      'Chưa xác định được máy chủ đã lưu thay đổi hay chưa',
    );
  });
});