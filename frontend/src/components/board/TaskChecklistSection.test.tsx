// @vitest-environment jsdom
import { act, StrictMode, useState } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskChecklistItem } from '../../types/board';
import { MAX_CHECKLIST_ITEMS, TaskChecklistSection } from './TaskChecklistSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function setNativeValue(element: HTMLInputElement, value: string) {
  Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event('input', { bubbles: true }));
}

function makeItem(id: string, title: string, position: number, completed = false): TaskChecklistItem {
  return {
    id,
    taskId: 'task-1',
    title,
    completed,
    position,
    createdBy: 'user-1',
    createdAt: '2026-12-13T00:00:00Z',
    updatedAt: '2026-12-13T00:00:00Z',
  };
}

describe('TaskChecklistSection', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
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
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return request;
  }

  it('adds, toggles, inline edits, reorders, and deletes checklist items while updating progress', async () => {
    let store: TaskChecklistItem[] = [
      makeItem('item-1', 'Thiết kế schema', 0, false),
      makeItem('item-2', 'Viết API', 1, true),
    ];
    const request = mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/checklist-items' && !init?.method) {
        return store;
      }
      if (path === '/api/v1/tasks/task-1/checklist-items' && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as { title: string };
        const created = makeItem('item-3', body.title, store.length, false);
        store = [...store, created];
        return created;
      }
      if (path.startsWith('/api/v1/tasks/task-1/checklist-items/') && init?.method === 'PATCH') {
        const itemId = path.split('/').pop()!;
        const patch = JSON.parse(String(init.body)) as { title?: string; completed?: boolean; position?: number };
        const current = store.find((item) => item.id === itemId)!;
        const updated: TaskChecklistItem = {
          ...current,
          title: patch.title ?? current.title,
          completed: patch.completed ?? current.completed,
          position: patch.position ?? current.position,
        };
        if (patch.position !== undefined) {
          const rest = store.filter((item) => item.id !== itemId);
          rest.splice(patch.position, 0, updated);
          store = rest.map((item, idx) => ({ ...item, position: idx }));
        } else {
          store = store.map((item) => (item.id === itemId ? updated : item));
        }
        return updated;
      }
      if (path.startsWith('/api/v1/tasks/task-1/checklist-items/') && init?.method === 'DELETE') {
        const itemId = path.split('/').pop()!;
        store = store.filter((item) => item.id !== itemId).map((item, idx) => ({ ...item, position: idx }));
        return undefined;
      }
      throw new Error(`Unexpected ${init?.method ?? 'GET'} ${path}`);
    });
    const onProgressChange = vi.fn();

    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit onProgressChange={onProgressChange} />);
    });
    await settle();

    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('1/2');

    // Add item
    const addInput = container?.querySelector<HTMLInputElement>('input[aria-label="Thêm mục kiểm tra mới"]');
    expect(addInput).not.toBeNull();
    await act(async () => { if (addInput) setNativeValue(addInput, 'Kiểm thử giao diện'); });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.includes('Thêm mục'));
    await act(async () => addBtn?.click());
    await settle();
    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('1/3');
    expect(onProgressChange).toHaveBeenLastCalledWith(1, 3);

    // Toggle first item completed -> 2/3
    const firstCheckbox = container?.querySelector<HTMLInputElement>('input[aria-label="Đánh dấu hoàn thành Thiết kế schema"]');
    await act(async () => firstCheckbox?.click());
    await settle();
    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('2/3');
    expect(onProgressChange).toHaveBeenLastCalledWith(2, 3);

    // Inline edit second item
    const editBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa Viết API"]');
    await act(async () => editBtn?.click());
    const editInput = container?.querySelector<HTMLInputElement>('input[aria-label="Sửa nội dung mục kiểm tra"]');
    await act(async () => { if (editInput) setNativeValue(editInput, 'Viết REST API'); });
    const saveBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.trim() === 'Lưu');
    await act(async () => saveBtn?.click());
    await settle();
    expect(container?.textContent).toContain('Viết REST API');

    // Reorder item-3 up (index 2 -> index 1)
    const moveUpBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Di chuyển lên Kiểm thử giao diện"]');
    await act(async () => moveUpBtn?.click());
    await settle();
    expect(request).toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items/item-3', {
      method: 'PATCH',
      body: JSON.stringify({ position: 1 }),
      signal: expect.any(AbortSignal),
    });
    const listItems = Array.from(container?.querySelectorAll('li[data-testid^="checklist-item-"]') ?? []);
    expect(listItems.map((el) => el.getAttribute('data-testid'))).toEqual([
      'checklist-item-item-1',
      'checklist-item-item-3',
      'checklist-item-item-2',
    ]);

    // Delete item-1 (completed) -> 1/2
    const deleteBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa Thiết kế schema"]');
    await act(async () => deleteBtn?.click());
    await settle();
    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('1/2');
    expect(onProgressChange).toHaveBeenLastCalledWith(1, 2);
  });

  it('shows 50-item capacity notice and surfaces structured server errors cleanly', async () => {
    const fifty = Array.from({ length: MAX_CHECKLIST_ITEMS }, (_, idx) => makeItem(`i-${idx}`, `Mục ${idx + 1}`, idx, false));
    mockAuth(async (_path, init) => {
      if (!init?.method) return fifty;
      throw new ApiError('Rate limited', 429, { code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 7 });
    });

    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit />);
    });
    await settle();

    expect(container?.textContent).toContain(`Đã đạt giới hạn tối đa ${MAX_CHECKLIST_ITEMS} mục kiểm tra.`);
    expect(container?.querySelector('input[aria-label="Thêm mục kiểm tra mới"]')).toBeNull();

    // Toggling when rate-limited displays structured Retry-After message.
    const checkbox = container?.querySelector<HTMLInputElement>('input[type="checkbox"]');
    await act(async () => checkbox?.click());
    await settle();
    expect(container?.textContent).toContain('Thử lại sau 7 giây');
  });

  it('renders read-only view when canEdit is false', async () => {
    mockAuth(async () => [makeItem('item-1', 'Đọc tài liệu', 0, true)]);

    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit={false} />);
    });
    await settle();

    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('1/1');
    expect(container?.querySelector<HTMLInputElement>('input[type="checkbox"]')?.disabled).toBe(true);
    expect(container?.querySelector('input[aria-label="Thêm mục kiểm tra mới"]')).toBeNull();
    expect(container?.querySelector('button[aria-label^="Xóa "]')).toBeNull();
  });

  it('updates parent React state via onProgressChange under StrictMode without render-phase setState warnings', async () => {
    const errorSpy = vi.spyOn(console, 'error').mockImplementation(() => undefined);
    let store: TaskChecklistItem[] = [];
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/checklist-items' && !init?.method) return store;
      if (path === '/api/v1/tasks/task-1/checklist-items' && init?.method === 'POST') {
        const created = makeItem('strict-1', 'Strict item', 0, false);
        store = [created];
        return created;
      }
      if (path.endsWith('/strict-1') && init?.method === 'PATCH') {
        const updated = makeItem('strict-1', 'Strict item', 0, true);
        store = [updated];
        return updated;
      }
      if (path.endsWith('/strict-1') && init?.method === 'DELETE') {
        store = [];
        return undefined;
      }
      throw new Error(`Unexpected ${init?.method ?? 'GET'} ${path}`);
    });

    function ParentHarness() {
      const [progress, setProgress] = useState({ completed: 0, total: 0 });
      return (
        <div>
          <span data-testid="parent-progress">{progress.completed}/{progress.total}</span>
          <TaskChecklistSection
            taskId="task-1"
            canEdit
            onProgressChange={(completed, total) => setProgress({ completed, total })}
          />
        </div>
      );
    }

    await act(async () => {
      root?.render(<StrictMode><ParentHarness /></StrictMode>);
    });
    await settle();

    // Add -> 0/1
    const addInput = container?.querySelector<HTMLInputElement>('input[aria-label="Thêm mục kiểm tra mới"]');
    await act(async () => { if (addInput) setNativeValue(addInput, 'Strict item'); });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.includes('Thêm mục'));
    await act(async () => addBtn?.click());
    await settle();
    expect(container?.querySelector('[data-testid="parent-progress"]')?.textContent).toBe('0/1');

    // Toggle -> 1/1
    const checkbox = container?.querySelector<HTMLInputElement>('input[type="checkbox"]');
    await act(async () => checkbox?.click());
    await settle();
    expect(container?.querySelector('[data-testid="parent-progress"]')?.textContent).toBe('1/1');

    // Delete -> 0/0
    const deleteBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa Strict item"]');
    await act(async () => deleteBtn?.click());
    await settle();
    expect(container?.querySelector('[data-testid="parent-progress"]')?.textContent).toBe('0/0');

    expect(errorSpy).not.toHaveBeenCalled();
  });

  it('deduplicates newly created item when a STOMP refetch arrives before POST resolves', async () => {
    const createdItem = makeItem('echo-1', 'Race item', 0, false);
    let listPayload: TaskChecklistItem[] = [];
    let resolveCreate!: (value: TaskChecklistItem) => void;
    const pendingCreate = new Promise<TaskChecklistItem>((resolve) => {
      resolveCreate = resolve;
    });

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/checklist-items' && !init?.method) return listPayload;
      if (path === '/api/v1/tasks/task-1/checklist-items' && init?.method === 'POST') return pendingCreate;
      throw new Error(`Unexpected ${init?.method ?? 'GET'} ${path}`);
    });
    const onProgressChange = vi.fn();

    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit refreshVersion={0} onProgressChange={onProgressChange} />);
    });
    await settle();

    // Trigger POST while leaving it pending
    const addInput = container?.querySelector<HTMLInputElement>('input[aria-label="Thêm mục kiểm tra mới"]');
    await act(async () => { if (addInput) setNativeValue(addInput, 'Race item'); });
    const addBtn = Array.from(container?.querySelectorAll('button') ?? []).find((b) => b.textContent?.includes('Thêm mục'));
    await act(async () => { addBtn?.click(); });

    // STOMP CARD_CHECKLIST_CHANGED triggers refetch containing echo-1 before POST resolves
    listPayload = [createdItem];
    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit refreshVersion={1} onProgressChange={onProgressChange} />);
    });
    await settle();
    expect(container?.querySelectorAll('li[data-testid^="checklist-item-"]')).toHaveLength(1);

    // Now resolve the in-flight POST -> must deduplicate instead of creating a duplicate row
    await act(async () => { resolveCreate(createdItem); });
    await settle();

    expect(container?.querySelectorAll('li[data-testid^="checklist-item-"]')).toHaveLength(1);
    expect(container?.querySelector('[data-testid="checklist-progress-count"]')?.textContent).toBe('0/1');
    expect(onProgressChange).toHaveBeenLastCalledWith(0, 1);
  });

  it('hides the inline editor while read-only and keeps its draft, respects IME composing on Enter, and stops Escape propagation', async () => {
    const request = mockAuth(async () => [makeItem('item-1', 'Tiếng Việt', 0, false)]);
    const parentKeyDown = vi.fn();

    await act(async () => {
      root?.render(
        <div onKeyDown={parentKeyDown}>
          <TaskChecklistSection taskId="task-1" canEdit />
        </div>,
      );
    });
    await settle();

    // IME composing Enter on add input must not submit
    const addInput = container?.querySelector<HTMLInputElement>('input[aria-label="Thêm mục kiểm tra mới"]');
    await act(async () => { if (addInput) setNativeValue(addInput, 'Đang gõ'); });
    await act(async () => {
      addInput?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing: true, bubbles: true }));
    });
    expect(request).not.toHaveBeenCalledWith('/api/v1/tasks/task-1/checklist-items', expect.objectContaining({ method: 'POST' }));

    // Open inline editor, press Escape -> closes editor and stops propagation to outer dialog
    const editBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa Tiếng Việt"]');
    await act(async () => editBtn?.click());
    const editInput = container?.querySelector<HTMLInputElement>('input[aria-label="Sửa nội dung mục kiểm tra"]');
    expect(editInput).not.toBeNull();
    parentKeyDown.mockClear();
    await act(async () => {
      editInput?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
    });
    expect(container?.querySelector('input[aria-label="Sửa nội dung mục kiểm tra"]')).toBeNull();
    expect(parentKeyDown).not.toHaveBeenCalled();

    // Re-open inline editor, then flip canEdit -> false mid-edit -> editor hides immediately
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa Tiếng Việt"]')?.click();
    });
    const reopened = container?.querySelector<HTMLInputElement>('input[aria-label="Sửa nội dung mục kiểm tra"]');
    expect(reopened).not.toBeNull();
    await act(async () => { if (reopened) setNativeValue(reopened, 'Đang sửa dở'); });

    await act(async () => {
      root?.render(
        <div onKeyDown={parentKeyDown}>
          <TaskChecklistSection taskId="task-1" canEdit={false} />
        </div>,
      );
    });
    await settle();
    expect(container?.querySelector('input[aria-label="Sửa nội dung mục kiểm tra"]')).toBeNull();

    // Write access returns, e.g. after the task save or a reconnect: the typed text is still there.
    await act(async () => {
      root?.render(
        <div onKeyDown={parentKeyDown}>
          <TaskChecklistSection taskId="task-1" canEdit />
        </div>,
      );
    });
    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Sửa nội dung mục kiểm tra"]')?.value)
      .toBe('Đang sửa dở');
  });

  it('aborts in-flight checklist mutation on unmount and does not invoke onProgressChange afterwards', async () => {
    let capturedSignal: AbortSignal | undefined;
    let resolveMutation!: (item: TaskChecklistItem) => void;
    const pendingMutation = new Promise<TaskChecklistItem>((resolve) => {
      resolveMutation = resolve;
    });
    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/checklist-items' && !init?.method) {
        return [makeItem('item-1', 'Unmounted item', 0, false)];
      }
      if (path.endsWith('/item-1') && init?.method === 'PATCH') {
        capturedSignal = init.signal ?? undefined;
        return pendingMutation;
      }
      throw new Error(`Unexpected ${init?.method ?? 'GET'} ${path}`);
    });
    const onProgressChange = vi.fn();

    await act(async () => {
      root?.render(<TaskChecklistSection taskId="task-1" canEdit onProgressChange={onProgressChange} />);
    });
    await settle();

    const checkbox = container?.querySelector<HTMLInputElement>('input[type="checkbox"]');
    await act(async () => { checkbox?.click(); });
    expect(capturedSignal).toBeDefined();
    expect(capturedSignal?.aborted).toBe(false);

    // Unmount while PATCH is still in flight
    await act(async () => {
      root?.unmount();
      root = null;
    });
    expect(capturedSignal?.aborted).toBe(true);

    // Late resolution must not call onProgressChange
    await act(async () => { resolveMutation(makeItem('item-1', 'Unmounted item', 0, true)); });
    await settle();
    expect(onProgressChange).not.toHaveBeenCalled();
  });
});
