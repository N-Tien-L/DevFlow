// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardResponse } from '../../types/board';
import { AiBoardDraftModal } from './AiBoardDraftModal';
import { formatIsoDate } from '../../board/scheduleDateUtils';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 10)));

function setNativeValue(element: HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement, value: string) {
  const proto =
    element instanceof HTMLTextAreaElement
      ? HTMLTextAreaElement.prototype
      : element instanceof HTMLSelectElement
        ? HTMLSelectElement.prototype
        : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

function draftProposal(overrides: Record<string, unknown> = {}) {
  return {
    workspaceId: 'ws-1',
    sourceDescriptionSummary: 'Ứng dụng theo dõi đơn hàng cho nhóm bán lẻ',
    boardName: 'Order Tracker',
    columns: [
      { name: 'Backlog', statusCategory: 'TODO' },
      { name: 'In Progress', statusCategory: 'IN_PROGRESS' },
      { name: 'Done', statusCategory: 'DONE' },
    ],
    tasks: [
      { columnIndex: 0, title: 'Thiết kế schema DB', description: 'Tạo bảng orders và items' },
      { columnIndex: 1, title: 'Xây dựng API đơn hàng', description: 'CRUD đơn hàng' },
    ],
    ...overrides,
  };
}

const createdBoard: BoardResponse = {
  id: 'board-ai-1',
  workspaceId: 'ws-1',
  name: 'Order Tracker v2',
  description: null,
  archived: false,
  createdAt: '2026-12-16T10:00:00Z',
  updatedAt: '2026-12-16T10:00:00Z',
  columns: [],
};

interface RecordedCall {
  path: string;
  init?: RequestInit & { timeoutMs?: number };
}

function headerValue(init: RequestInit | undefined, name: string): string | undefined {
  if (!init?.headers) return undefined;
  if (init.headers instanceof Headers) return init.headers.get(name) ?? undefined;
  if (Array.isArray(init.headers)) {
    const pair = init.headers.find(([k]) => k.toLowerCase() === name.toLowerCase());
    return pair?.[1];
  }
  const entry = Object.entries(init.headers).find(([k]) => k.toLowerCase() === name.toLowerCase());
  return entry?.[1];
}

describe('AiBoardDraftModal', () => {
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

  function mockAuth(handler: (path: string, init?: RequestInit & { timeoutMs?: number }) => Promise<unknown>) {
    const calls: RecordedCall[] = [];
    const request = vi.fn(async (path: string, init?: RequestInit & { timeoutMs?: number }) => {
      calls.push({ path, init });
      return handler(path, init);
    });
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
      request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
    return { request, calls };
  }

  function typePrompt(value: string) {
    const textarea = container!.querySelector<HTMLTextAreaElement>('#ai-board-draft-prompt');
    if (!textarea) throw new Error('prompt textarea not found');
    setNativeValue(textarea, value);
  }

  it('generates a draft, renders hostile strings as inert plain text, lets user edit columns/categories/tasks, and saves with Idempotency-Key', async () => {
    const hostile = '<img src=x onerror="alert(1)"><script>pwn()</script>';
    const onCreated = vi.fn();
    const { calls } = mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') {
        return draftProposal({
          sourceDescriptionSummary: hostile,
          boardName: 'Initial Board',
        });
      }
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') {
        return createdBoard;
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });

    // Blank prompt fails client-side validation without calling API
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    expect(calls).toHaveLength(0);

    await act(async () => {
      typePrompt('Xây dựng ứng dụng theo dõi đơn hàng nội bộ');
    });
    expect(container!.querySelector('[data-testid="ai-board-draft-char-count"]')?.textContent).toBe('42/4000');

    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    // Hostile summary renders strictly as text
    expect(container!.querySelector('[data-testid="ai-board-draft-source-summary"]')?.textContent).toBe(hostile);
    expect(container!.querySelectorAll('img, script, iframe')).toHaveLength(0);

    // Edit board name
    const boardNameInput = container!.querySelector<HTMLInputElement>('#ai-board-draft-name')!;
    await act(async () => {
      setNativeValue(boardNameInput, 'Order Tracker v2');
    });

    // Edit second column name and statusCategory to IN_REVIEW
    const col2Name = container!.querySelector<HTMLInputElement>('input[aria-label="Tên cột 2"]')!;
    const col2Cat = container!.querySelector<HTMLSelectElement>('select[aria-label="Nhóm trạng thái cột 2"]')!;
    await act(async () => {
      setNativeValue(col2Name, 'Code Review');
      setNativeValue(col2Cat, 'IN_REVIEW');
    });

    // Edit first task title, description, and move it to column index 2 (Done)
    const task1Title = container!.querySelector<HTMLInputElement>('input[aria-label="Tiêu đề công việc 1"]')!;
    const task1Desc = container!.querySelector<HTMLTextAreaElement>('textarea[aria-label="Mô tả ngắn (không bắt buộc) 1"]')!;
    const task1Col = container!.querySelector<HTMLSelectElement>('select[aria-label="Cột của công việc 1"]')!;
    await act(async () => {
      setNativeValue(task1Title, 'Thiết kế DB v2');
      setNativeValue(task1Desc, 'Bổ sung index');
      setNativeValue(task1Col, '2');
    });

    // Submit save
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    const saveCall = calls.find((c) => c.path === '/api/v1/workspaces/ws-1/boards/from-draft');
    expect(saveCall).toBeDefined();
    const idempotencyKey = headerValue(saveCall?.init, 'Idempotency-Key');
    expect(idempotencyKey).toMatch(/^[0-9a-f-]{36}$/i);
    expect(JSON.parse(String(saveCall?.init?.body))).toEqual({
      name: 'Order Tracker v2',
      columns: [
        { name: 'Backlog', statusCategory: 'TODO' },
        { name: 'Code Review', statusCategory: 'IN_REVIEW' },
        { name: 'Done', statusCategory: 'DONE' },
      ],
      tasks: [
        { columnIndex: 2, title: 'Thiết kế DB v2', description: 'Bổ sung index' },
        { columnIndex: 1, title: 'Xây dựng API đơn hàng', description: 'CRUD đơn hàng' },
      ],
    });

    expect(onCreated).toHaveBeenCalledWith(createdBoard);
    expect(container!.querySelector('[data-testid="ai-board-draft-review"]')).toBeNull();
  });

  it('reuses the SAME Idempotency-Key on Retry after save failure on an unchanged draft, and regenerates a NEW key after an edit', async () => {
    const onCreated = vi.fn();
    let saveAttempt = 0;
    const { calls } = mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') return draftProposal();
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') {
        saveAttempt += 1;
        if (saveAttempt <= 2) {
          throw new ApiError('Timeout', 0, undefined, true);
        }
        return createdBoard;
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });
    await act(async () => {
      typePrompt('Tạo board theo dõi đơn hàng');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    // First save fails
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    expect(container!.querySelector('[data-testid="ai-board-draft-save-error"]')).not.toBeNull();
    // User edits are preserved
    expect(container!.querySelector<HTMLInputElement>('#ai-board-draft-name')?.value).toBe('Order Tracker');

    // Retry on unchanged draft MUST reuse the exact same Idempotency-Key
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-retry-save-btn"]')!.click();
    });
    await settle();

    // Now user edits the board name -> MUST regenerate a fresh Idempotency-Key
    const boardNameInput = container!.querySelector<HTMLInputElement>('#ai-board-draft-name')!;
    await act(async () => {
      setNativeValue(boardNameInput, 'Order Tracker Edited');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    const saveCalls = calls.filter((c) => c.path === '/api/v1/workspaces/ws-1/boards/from-draft');
    expect(saveCalls).toHaveLength(3);
    const key1 = headerValue(saveCalls[0].init, 'Idempotency-Key');
    const key2 = headerValue(saveCalls[1].init, 'Idempotency-Key');
    const key3 = headerValue(saveCalls[2].init, 'Idempotency-Key');

    expect(key1).toBeDefined();
    expect(key2).toBe(key1);
    expect(key3).toBeDefined();
    expect(key3).not.toBe(key1);
    expect(onCreated).toHaveBeenCalledWith(createdBoard);
  });

  it('disables submit while save is in flight to prevent duplicate submissions', async () => {
    let resolveSave!: (value: BoardResponse) => void;
    const { calls } = mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') return draftProposal();
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') {
        return new Promise<BoardResponse>((resolve) => {
          resolveSave = resolve;
        });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng CRM nhỏ');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    const saveBtn = container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!;
    await act(async () => {
      saveBtn.click();
    });
    expect(saveBtn.disabled).toBe(true);

    // Second click while in flight does nothing
    await act(async () => {
      saveBtn.click();
    });
    expect(calls.filter((c) => c.path.endsWith('/from-draft'))).toHaveLength(1);

    await act(async () => {
      resolveSave(createdBoard);
    });
    await settle();
  });

  it('preserves user edits when Regenerate fails with AI_DESCRIPTION_UNPLANNABLE and supports Discard', async () => {
    let genAttempt = 0;
    mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') {
        genAttempt += 1;
        if (genAttempt === 1) return draftProposal();
        throw new ApiError('Mô tả chưa có phạm vi dự án cụ thể.', 400, {
          status: 400,
          code: 'AI_DESCRIPTION_UNPLANNABLE',
          detail: 'Mô tả chưa có phạm vi dự án cụ thể.',
        });
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Todo app cho sinh viên');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    await act(async () => {
      setNativeValue(container!.querySelector<HTMLInputElement>('#ai-board-draft-name')!, 'Edited Board Name');
    });

    // Click Regenerate -> fails with AI_DESCRIPTION_UNPLANNABLE
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    expect(container!.querySelector('[data-testid="ai-board-draft-generate-error"]')?.textContent).toContain(
      'Mô tả chưa có phạm vi dự án cụ thể.',
    );
    // Edits remain intact!
    expect(container!.querySelector<HTMLInputElement>('#ai-board-draft-name')?.value).toBe('Edited Board Name');
    expect(container!.querySelector<HTMLTextAreaElement>('#ai-board-draft-prompt')?.value).toBe(
      'Todo app cho sinh viên',
    );
    expect(container!.querySelector('[data-testid="ai-board-draft-generate-error"] button')).not.toBeNull();

    // Discard clears draft
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-discard-btn"]')!.click();
    });
    expect(container!.querySelector('[data-testid="ai-board-draft-review"]')).toBeNull();
  });

  it('aborts in-flight generation and discards stale draft when workspaceId changes', async () => {
    let capturedSignal: AbortSignal | undefined;
    let resolvePending!: (value: unknown) => void;
    mockAuth(async (_path, init) => {
      capturedSignal = init?.signal ?? undefined;
      return new Promise((resolve) => {
        resolvePending = resolve;
      });
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="Workspace A" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng hệ thống blog nội bộ');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });

    expect(capturedSignal?.aborted).toBe(false);

    // Switch workspace while generation is in flight
    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-2" workspaceName="Workspace B" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    expect(capturedSignal?.aborted).toBe(true);

    // Late resolution for ws-1 must not appear in ws-2
    await act(async () => {
      resolvePending(draftProposal({ workspaceId: 'ws-1', boardName: 'Stale WS1 Board' }));
    });
    await settle();

    expect(container!.querySelector('[data-testid="ai-board-draft-review"]')).toBeNull();
    expect(container!.textContent).not.toContain('Stale WS1 Board');
  });

  it('reorders columns (remapping task columnIndex) and tasks before saving', async () => {
    const savedPayloads: Array<{ body: Record<string, unknown>; key: string | null }> = [];
    mockAuth(async (path, init) => {
      if (path === '/api/v1/ai/board-drafts') return draftProposal();
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') {
        savedPayloads.push({
          body: JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>,
          key: new Headers(init?.headers).get('Idempotency-Key'),
        });
        return {
          id: 'board-reordered',
          workspaceId: 'ws-1',
          name: 'Release Sprint',
          archived: false,
          columns: [],
          createdAt: '2026-12-16T00:00:00Z',
          updatedAt: '2026-12-16T00:00:00Z',
        };
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng hệ thống đặt lịch');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    // Move column 0 ("To Do") down -> swaps with column 1 ("In Progress")
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-move-column-down-0"]')!.click();
    });
    // Move task 0 down -> swaps task 0 and task 1
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-move-task-down-0"]')!.click();
    });

    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    expect(savedPayloads).toHaveLength(1);
    expect(savedPayloads[0].key).toBeTruthy();
    const cols = savedPayloads[0].body.columns as Array<{ name: string }>;
    const tasks = savedPayloads[0].body.tasks as Array<{ title: string; columnIndex: number }>;
    expect(cols.map((c) => c.name)).toEqual(['In Progress', 'Backlog', 'Done']);
    // Original task 1 (was col 1 "In Progress") is now first and points to new col 0 ("In Progress");
    // Original task 0 (was col 0 "To Do") is now second and points to new col 1 ("To Do").
    expect(tasks[0].columnIndex).toBe(0);
    expect(tasks[1].columnIndex).toBe(1);
  });

  it('remaps task columnIndex cleanly when removing a column and enforces column/task caps', async () => {
    const onCreated = vi.fn();
    const { calls } = mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') {
        return draftProposal({
          columns: [
            { name: 'Todo', statusCategory: 'TODO' },
            { name: 'Doing', statusCategory: 'IN_PROGRESS' },
            { name: 'Done', statusCategory: 'DONE' },
          ],
          tasks: [
            { columnIndex: 0, title: 'Task 1', description: null },
            { columnIndex: 2, title: 'Task 2', description: null },
          ],
        });
      }
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') return createdBoard;
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={onCreated} />,
      );
    });
    await act(async () => {
      typePrompt('Board thử nghiệm');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    // Remove column 2 (index 1, 'Doing'): Task 2 at index 2 should shift to index 1 ('Done')
    const removeCol2 = container!.querySelector<HTMLButtonElement>('button[aria-label="Xóa cột 2"]')!;
    await act(async () => {
      removeCol2.click();
    });

    // Now at min 2 columns -> remove buttons disabled
    expect(container!.querySelector<HTMLButtonElement>('button[aria-label="Xóa cột 1"]')?.disabled).toBe(true);
    expect(container!.querySelector<HTMLButtonElement>('button[aria-label="Xóa cột 2"]')?.disabled).toBe(true);

    // Save and verify remapped columnIndex
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    const saveCall = calls.find((c) => c.path.endsWith('/from-draft'));
    expect(JSON.parse(String(saveCall?.init?.body))).toEqual({
      name: 'Order Tracker',
      columns: [
        { name: 'Todo', statusCategory: 'TODO' },
        { name: 'Done', statusCategory: 'DONE' },
      ],
      tasks: [
        { columnIndex: 0, title: 'Task 1', description: null },
        { columnIndex: 1, title: 'Task 2', description: null },
      ],
    });
  });

  it('edits task priority and checklist and sends them on save', async () => {
    const saved: Array<Record<string, unknown>> = [];
    mockAuth(async (path, init) => {
      if (path === '/api/v1/ai/board-drafts') {
        return draftProposal({
          tasks: [
            {
              columnIndex: 0,
              title: 'Thiết kế schema DB',
              description: 'Tạo bảng orders',
              priority: 'MEDIUM',
              checklist: ['Một', 'Hai'],
            },
            {
              columnIndex: 1,
              title: 'Xây dựng API đơn hàng',
              description: 'CRUD đơn hàng',
              priority: null,
              checklist: [],
            },
          ],
        });
      }
      if (path === '/api/v1/workspaces/ws-1/boards/from-draft') {
        saved.push(JSON.parse(String(init?.body ?? '{}')) as Record<string, unknown>);
        return createdBoard;
      }
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng ứng dụng theo dõi đơn hàng nội bộ');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    const priority0 = container!.querySelector<HTMLSelectElement>('[data-testid="ai-board-draft-priority-0"]')!;
    const checklist0 = container!.querySelector<HTMLTextAreaElement>('[data-testid="ai-board-draft-checklist-0"]')!;
    expect(priority0.value).toBe('MEDIUM');
    expect(checklist0.value).toBe('Một\nHai');

    await act(async () => {
      setNativeValue(priority0, 'URGENT');
      setNativeValue(checklist0, 'Một\nBa');
      setNativeValue(
        container!.querySelector<HTMLSelectElement>('[data-testid="ai-board-draft-priority-1"]')!,
        'HIGH',
      );
      setNativeValue(
        container!.querySelector<HTMLTextAreaElement>('[data-testid="ai-board-draft-checklist-1"]')!,
        'Bước một',
      );
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    await settle();

    expect(saved).toHaveLength(1);
    expect(saved[0].tasks).toEqual([
      {
        columnIndex: 0,
        title: 'Thiết kế schema DB',
        description: 'Tạo bảng orders',
        priority: 'URGENT',
        checklist: ['Một', 'Ba'],
      },
      {
        columnIndex: 1,
        title: 'Xây dựng API đơn hàng',
        description: 'CRUD đơn hàng',
        priority: 'HIGH',
        checklist: ['Bước một'],
      },
    ]);
  });

  it('refuses more than five checklist items or an item over 200 characters', async () => {
    const { calls } = mockAuth(async (path) => {
      if (path === '/api/v1/ai/board-drafts') return draftProposal();
      throw new Error(`Unexpected path ${path}`);
    });

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng hệ thống đặt lịch');
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    await settle();

    const checklist0 = container!.querySelector<HTMLTextAreaElement>('[data-testid="ai-board-draft-checklist-0"]')!;
    await act(async () => {
      setNativeValue(
        checklist0,
        Array.from({ length: 6 }, (_, index) => `Mục ${index + 1}`).join('\n'),
      );
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    const error = container!.querySelector('[data-testid="ai-board-draft-validation-error"]')?.textContent ?? '';
    expect(error).toContain('5');
    expect(calls.filter((call) => call.path.endsWith('/from-draft'))).toHaveLength(0);

    await act(async () => {
      setNativeValue(checklist0, 'x'.repeat(201));
    });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-save-btn"]')!.click();
    });
    const lengthError =
      container!.querySelector('[data-testid="ai-board-draft-validation-error"]')?.textContent ?? '';
    expect(lengthError).toContain('200');
    expect(calls.filter((call) => call.path.endsWith('/from-draft'))).toHaveLength(0);
  });

  it('shows elapsed seconds, keeps the description on cancel, and ignores a late answer', async () => {
    let resolveDraft!: (value: unknown) => void;
    const { calls } = mockAuth(
      async () =>
        new Promise((resolve) => {
          resolveDraft = resolve;
        }),
    );

    await act(async () => {
      root?.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} />,
      );
    });
    await act(async () => {
      typePrompt('Xây dựng hệ thống quản lý kho');
    });

    vi.useFakeTimers();
    try {
      await act(async () => {
        container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
      });
      const waiting = container!.querySelector('[data-testid="ai-board-draft-waiting"]');
      expect(waiting).not.toBeNull();
      expect(waiting?.textContent).toContain('0');

      await act(async () => {
        await vi.advanceTimersByTimeAsync(5000);
      });
      expect(container!.querySelector('[data-testid="ai-board-draft-waiting"]')?.textContent).toContain('5');

      await act(async () => {
        container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-cancel-generate-btn"]')!.click();
      });
      expect(container!.querySelector('[data-testid="ai-board-draft-waiting"]')).toBeNull();
      expect(container!.querySelector('[data-testid="ai-board-draft-review"]')).toBeNull();
      expect(container!.querySelector<HTMLTextAreaElement>('#ai-board-draft-prompt')?.value).toBe(
        'Xây dựng hệ thống quản lý kho',
      );

      await act(async () => {
        resolveDraft(draftProposal({ boardName: 'Late Board' }));
        await Promise.resolve();
        await Promise.resolve();
      });
      await act(async () => {
        await vi.advanceTimersByTimeAsync(10);
      });
      expect(container!.querySelector('[data-testid="ai-board-draft-review"]')).toBeNull();
      expect(container!.textContent).not.toContain('Late Board');
      expect(calls.filter((call) => call.path === '/api/v1/ai/board-drafts')).toHaveLength(1);
    } finally {
      vi.useRealTimers();
    }
  });

  it('restores keyboard focus to the opener button when closed via Escape (PR-5)', async () => {
    const opener = document.createElement('button');
    opener.textContent = 'Tạo board với AI';
    document.body.appendChild(opener);
    opener.focus();
    expect(document.activeElement).toBe(opener);

    const onClose = vi.fn();
    mockAuth(async () => ({}));

    try {
      await act(async () => {
        root!.render(
          <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={onClose} onCreated={vi.fn()} />,
        );
      });

      const dialog = container!.querySelector('dialog') as HTMLDialogElement;
      await act(async () => {
        dialog.dispatchEvent(new Event('cancel', { cancelable: true }));
      });

      expect(onClose).toHaveBeenCalledTimes(1);
      expect(document.activeElement).toBe(opener);
    } finally {
      opener.remove();
    }
  });

  const generateWith = async (planning: boolean, handler: () => Promise<unknown>, fill?: () => void) => {
    const { calls } = mockAuth(handler);
    await act(async () => {
      root!.render(
        <AiBoardDraftModal workspaceId="ws-1" workspaceName="DevFlow Core" onClose={vi.fn()} onCreated={vi.fn()} planning={planning} />,
      );
    });
    await act(async () => { typePrompt('Ứng dụng theo dõi đơn hàng'); });
    if (fill) await act(async () => { fill(); });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    return calls;
  };
  const inDays = (days: number) => {
    const date = new Date();
    date.setDate(date.getDate() + days);
    return formatIsoDate(date);
  };
  const field = (type: string) => container!.querySelector<HTMLInputElement>(`input[type="${type}"]`)!;

  it('sends team size, deadline and language with planning, and only compares the numbers', async () => {
    const deadline = inDays(9);
    const calls = await generateWith(true, async () => draftProposal(), () => {
      setNativeValue(field('number'), '3');
      setNativeValue(field('date'), deadline);
    });
    await settle();

    const timeZone = Intl.DateTimeFormat().resolvedOptions().timeZone;
    expect(JSON.parse(calls[0].init!.body as string)).toEqual({
      workspaceId: 'ws-1',
      description: 'Ứng dụng theo dõi đơn hàng',
      teamSize: 3,
      deadline,
      language: 'vi',
      ...(timeZone && timeZone !== 'Etc/Unknown' ? { timeZone } : {}),
    });
    const comparison = container!.querySelector('[data-testid="ai-board-draft-comparison"]')!.textContent;
    expect(comparison).toContain('2 việc, 3 người, 10 ngày (tính cả hôm nay)');
    expect(comparison).toContain('chưa kết luận được');
  });

  it('refuses a past deadline without a request, and shows progress while waiting', async () => {
    const calls = await generateWith(true, () => new Promise(() => {}), () => setNativeValue(field('date'), inDays(-1)));
    expect(calls).toHaveLength(0);
    expect(container!.textContent).toContain('Hạn hoàn thành không được ở trong quá khứ.');

    await act(async () => { setNativeValue(field('date'), ''); });
    await act(async () => {
      container!.querySelector<HTMLButtonElement>('[data-testid="ai-board-draft-generate-btn"]')!.click();
    });
    expect(container!.querySelector('[role="status"]')?.textContent).toContain('AI đang soạn bản nháp');
  });

  it('keeps the server reason in English out of the dialog with planning', async () => {
    await generateWith(true, async () => {
      throw new ApiError('The description is unclear.', 400, {
        status: 400, code: 'AI_DESCRIPTION_UNPLANNABLE', detail: 'The description is unclear.',
      });
    });
    await settle();
    expect(container!.textContent).not.toContain('The description is unclear.');
    expect(container!.textContent).toContain('chưa đủ rõ ràng');
  });

  it('is unchanged without planning', async () => {
    const calls = await generateWith(false, async () => draftProposal());
    await settle();
    expect(JSON.parse(calls[0].init!.body as string)).toEqual({ workspaceId: 'ws-1', description: 'Ứng dụng theo dõi đơn hàng' });
    expect(field('number')).toBeNull();
    expect(field('date')).toBeNull();
    expect(container!.querySelector('[data-testid="ai-board-draft-comparison"]')).toBeNull();
  });
});
