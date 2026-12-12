// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardLabel, type TaskLabel } from '../../types/board';
import { TaskLabelPicker } from './TaskLabelPicker';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 20)));

async function waitFor(check: () => boolean, timeoutMs = 1500) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    if (check()) return;
    await settle();
  }
  if (!check()) throw new Error('Timed out waiting for the expected UI state.');
}

function findButton(root: HTMLElement, label: string) {
  return Array.from(root.querySelectorAll('button')).find((button) =>
    (button.getAttribute('aria-label') ?? button.textContent ?? '').replace(/\s+/g, ' ').trim().includes(label),
  ) as HTMLButtonElement | undefined;
}

describe('TaskLabelPicker', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let calls: { path: string; method: string }[] = [];

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    calls = [];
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
        calls.push({ path, method: init?.method ?? 'GET' });
        return handler(path, init);
      }) as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  }

  function render(labels: TaskLabel[], canEdit: boolean, onChange = vi.fn(), catalogRefreshVersion = 0) {
    act(() => {
      root?.render(
        <TaskLabelPicker
          boardId="board-1"
          taskId="task-1"
          labels={labels}
          canEdit={canEdit}
          catalogRefreshVersion={catalogRefreshVersion}
          onChange={onChange}
        />,
      );
    });
    return onChange;
  }

  it('attaches an available label and detaches an attached one', async () => {
    const attached: TaskLabel = { id: 'label-1', name: 'Backend', color: '#111111' };
    const available: BoardLabel = { id: 'label-2', boardId: 'board-1', name: 'Frontend', color: '#222222' };
    mockAuth(async (_path, init) => {
      if ((init?.method ?? 'GET') === 'GET') return [attached, available] as BoardLabel[];
      return undefined;
    });
    const onChange = render([attached], true);
    await waitFor(() => Boolean(container?.textContent?.includes('Backend')));

    act(() => findButton(container as HTMLElement, 'Gắn nhãn')?.click());
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn Frontend')));
    act(() => findButton(container as HTMLElement, 'Gắn nhãn Frontend')?.click());
    await waitFor(() => onChange.mock.calls.length > 0);
    expect(calls.find((call) => call.method === 'PUT')?.path).toBe('/api/v1/tasks/task-1/labels/label-2');
    expect(onChange.mock.calls[0][0]).toEqual([attached, { id: 'label-2', name: 'Frontend', color: '#222222' }]);

    const detachOnChange = vi.fn();
    act(() => {
      root?.render(
        <TaskLabelPicker boardId="board-1" taskId="task-1" labels={[attached]} canEdit onChange={detachOnChange} />,
      );
    });
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gỡ nhãn Backend')));
    act(() => findButton(container as HTMLElement, 'Gỡ nhãn Backend')?.click());
    await waitFor(() => detachOnChange.mock.calls.length > 0);
    expect(calls.some((call) => call.method === 'DELETE' && call.path.endsWith('/labels/label-1'))).toBe(true);
    expect(detachOnChange.mock.calls[0][0]).toEqual([]);
  });

  it('reports the task label cap without dropping the current labels', async () => {
    const attached: TaskLabel = { id: 'label-1', name: 'Backend', color: '#111111' };
    mockAuth(async (_path, init) => {
      if ((init?.method ?? 'GET') === 'GET') {
        return [attached, { id: 'label-2', boardId: 'board-1', name: 'Frontend', color: '#222222' }] as BoardLabel[];
      }
      throw new ApiError('Conflict', 409, { status: 409, code: 'TASK_LABEL_LIMIT_REACHED' });
    });
    const onChange = render([attached], true);
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn')));
    act(() => findButton(container as HTMLElement, 'Gắn nhãn')?.click());
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn Frontend')));
    act(() => findButton(container as HTMLElement, 'Gắn nhãn Frontend')?.click());
    await waitFor(() => Boolean(container?.textContent?.includes('tối đa 10 nhãn')));
    expect(onChange).not.toHaveBeenCalled();
  });

  it('renders existing chips read-only without the catalog toggle', async () => {
    mockAuth(async () => [] as BoardLabel[]);
    render([{ id: 'label-1', name: 'Backend', color: '#111111' }], false);
    await waitFor(() => Boolean(container?.textContent?.includes('Backend')));
    expect(findButton(container as HTMLElement, 'Gắn nhãn')).toBeUndefined();
    expect(findButton(container as HTMLElement, 'Gỡ nhãn Backend')).toBeUndefined();
  });

  it('reloads the catalog when a board catalog invalidation arrives', async () => {
    let catalogFetchCount = 0;
    mockAuth(async (_path, init) => {
      if ((init?.method ?? 'GET') === 'GET') {
        catalogFetchCount += 1;
        return catalogFetchCount === 1
          ? [{ id: 'label-1', boardId: 'board-1', name: 'Backend', color: '#111111' }] as BoardLabel[]
          : [
              { id: 'label-1', boardId: 'board-1', name: 'Backend', color: '#111111' },
              { id: 'label-2', boardId: 'board-1', name: 'Created later', color: '#222222' },
            ] as BoardLabel[];
      }
      return undefined;
    });

    render([], true, vi.fn(), 0);
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn')));
    act(() => findButton(container as HTMLElement, 'Gắn nhãn')?.click());
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn Backend')));
    expect(findButton(container as HTMLElement, 'Gắn nhãn Created later')).toBeUndefined();

    act(() => {
      root?.render(
        <TaskLabelPicker
          boardId="board-1"
          taskId="task-1"
          labels={[]}
          canEdit
          catalogRefreshVersion={1}
          onChange={vi.fn()}
        />,
      );
    });
    await waitFor(() => Boolean(findButton(container as HTMLElement, 'Gắn nhãn Created later')));
    expect(catalogFetchCount).toBeGreaterThanOrEqual(2);
  });
});
