// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type TaskCustomFieldsResponse } from '../../types/board';
import { TaskCustomFieldsSection } from './TaskCustomFieldsSection';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

function setNativeValue(element: HTMLInputElement | HTMLSelectElement, value: string) {
  const proto = element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

describe('TaskCustomFieldsSection', () => {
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
      user: { id: 'user-1', email: 'member@devflow.vn', fullName: 'Member', avatarUrl: null },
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

  it('validates required/typed fields client-side and saves typed values via PUT', async () => {
    const initial: TaskCustomFieldsResponse = {
      taskId: 'task-1',
      boardId: 'board-1',
      fields: [
        { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: true, position: 0, value: 'Staging', updatedAt: null },
        { fieldId: 'f-num', name: 'Ngân sách', fieldType: 'NUMBER', options: [], required: false, position: 1, value: null, updatedAt: null },
        { fieldId: 'f-sel', name: 'Mức độ', fieldType: 'SELECT', options: ['P1', 'P2'], required: false, position: 2, value: null, updatedAt: null },
        { fieldId: 'f-date', name: 'Ngày triển khai', fieldType: 'DATE', options: [], required: false, position: 3, value: null, updatedAt: null },
      ],
    };

    const request = mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/custom-fields' && (!init?.method || init.method === 'GET')) {
        return initial;
      }
      if (path === '/api/v1/tasks/task-1/custom-fields' && init?.method === 'PUT') {
        const body = JSON.parse(String(init.body)) as { values: Array<{ fieldId: string; value: string | number | null }> };
        const valueMap = new Map(body.values.map((v) => [v.fieldId, v.value]));
        return {
          ...initial,
          fields: initial.fields.map((entry) => ({
            ...entry,
            value: valueMap.has(entry.fieldId) ? (valueMap.get(entry.fieldId) ?? null) : entry.value,
          })),
        };
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-1" canEdit={true} />);
    });
    await settle();

    const textInput = container?.querySelector<HTMLInputElement>('#task-custom-field-f-text');
    const numInput = container?.querySelector<HTMLInputElement>('#task-custom-field-f-num');
    const selInput = container?.querySelector<HTMLSelectElement>('#task-custom-field-f-sel');
    const dateInput = container?.querySelector<HTMLInputElement>('#task-custom-field-f-date');
    expect(textInput?.value).toBe('Staging');

    // Clearing required TEXT field fails client-side without calling PUT.
    await act(async () => { setNativeValue(textInput!, '   '); });
    const saveBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('Lưu trường tùy chỉnh'));
    await act(async () => { saveBtn?.click(); });
    expect(container?.textContent).toContain('bắt buộc');
    expect(request).toHaveBeenCalledTimes(1);

    // Fill valid typed values and submit.
    await act(async () => {
      setNativeValue(textInput!, 'Production');
      setNativeValue(numInput!, '42.5');
      setNativeValue(selInput!, 'P1');
      setNativeValue(dateInput!, '2026-12-31');
    });
    const saveBtn2 = Array.from(container?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('Lưu trường tùy chỉnh'));
    await act(async () => { saveBtn2?.click(); });
    await settle();

    expect(request).toHaveBeenLastCalledWith(
      '/api/v1/tasks/task-1/custom-fields',
      expect.objectContaining({
        method: 'PUT',
        body: JSON.stringify({
          values: [
            { fieldId: 'f-text', value: 'Production' },
            { fieldId: 'f-num', value: 42.5 },
            { fieldId: 'f-sel', value: 'P1' },
            { fieldId: 'f-date', value: '2026-12-31' },
          ],
        }),
      }),
    );
    expect(container?.textContent).toContain('Đã lưu trường tùy chỉnh.');
  });

  it('discards stale response when taskId changes mid-flight and localizes server errors', async () => {
    let resolveTask1!: (value: TaskCustomFieldsResponse) => void;
    const task1Promise = new Promise<TaskCustomFieldsResponse>((resolve) => {
      resolveTask1 = resolve;
    });

    mockAuth(async (path, init) => {
      if (path === '/api/v1/tasks/task-1/custom-fields') {
        return task1Promise;
      }
      if (path === '/api/v1/tasks/task-2/custom-fields' && (!init?.method || init.method === 'GET')) {
        return {
          taskId: 'task-2',
          boardId: 'board-1',
          fields: [
            { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value: 'Task 2 Value', updatedAt: null },
          ],
        };
      }
      if (path === '/api/v1/tasks/task-2/custom-fields' && init?.method === 'PUT') {
        throw new ApiError('Archived', 409, { status: 409, code: 'TASK_ARCHIVED' });
      }
      throw new Error(`Unexpected ${path}`);
    });

    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-1" canEdit={true} />);
    });
    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-2" canEdit={true} />);
    });
    await settle();

    // Late task-1 response must NOT overwrite task-2 state.
    await act(async () => {
      resolveTask1({
        taskId: 'task-1',
        boardId: 'board-1',
        fields: [
          { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value: 'STALE TASK 1', updatedAt: null },
        ],
      });
    });
    await settle();

    const input = container?.querySelector<HTMLInputElement>('#task-custom-field-f-text');
    expect(input?.value).toBe('Task 2 Value');

    // Trigger 409 TASK_ARCHIVED -> displays localized Vietnamese alert (not raw English 'Archived').
    await act(async () => { setNativeValue(input!, 'Updated'); });
    const saveBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('Lưu trường tùy chỉnh'));
    await act(async () => { saveBtn?.click(); });
    await settle();

    expect(container?.textContent).toContain('Công việc hoặc bảng đã lưu trữ');
    expect(container?.textContent).not.toContain('Archived');
  });

  it('prevents Task A dirty drafts from leaking to Task B when refreshVersion > 0 and surfaces load errors with retry', async () => {
    let failTask3 = true;
    mockAuth(async (path) => {
      if (path === '/api/v1/tasks/task-a/custom-fields') {
        return {
          taskId: 'task-a',
          boardId: 'board-1',
          fields: [
            { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value: 'Alpha Server', updatedAt: null },
          ],
        };
      }
      if (path === '/api/v1/tasks/task-b/custom-fields') {
        return {
          taskId: 'task-b',
          boardId: 'board-1',
          fields: [
            { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value: 'Beta Server', updatedAt: null },
          ],
        };
      }
      if (path === '/api/v1/tasks/task-c/custom-fields') {
        if (failTask3) {
          throw new ApiError('Server Error', 500);
        }
        return {
          taskId: 'task-c',
          boardId: 'board-1',
          fields: [
            { fieldId: 'f-text', name: 'Môi trường', fieldType: 'TEXT', options: [], required: false, position: 0, value: 'Gamma Server', updatedAt: null },
          ],
        };
      }
      throw new Error(`Unexpected ${path}`);
    });

    // Render Task A with refreshVersion > 0, then dirty the draft.
    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-a" canEdit={true} refreshVersion={2} />);
    });
    await settle();
    const inputA = container?.querySelector<HTMLInputElement>('#task-custom-field-f-text');
    expect(inputA?.value).toBe('Alpha Server');

    await act(async () => { setNativeValue(inputA!, 'Dirty Task A Draft'); });
    expect(inputA?.value).toBe('Dirty Task A Draft');

    // Same-task refreshVersion bump (2 -> 3) preserves Task A's dirty draft.
    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-a" canEdit={true} refreshVersion={3} />);
    });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('#task-custom-field-f-text')?.value).toBe('Dirty Task A Draft');

    // Switch to Task B while refreshVersion > 0: Task A's dirty draft MUST NOT leak onto Task B.
    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-b" canEdit={true} refreshVersion={3} />);
    });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('#task-custom-field-f-text')?.value).toBe('Beta Server');

    // Switch to Task C while refreshVersion > 0 and fail GET: Vietnamese error banner + retry button MUST render.
    await act(async () => {
      root?.render(<TaskCustomFieldsSection taskId="task-c" canEdit={true} refreshVersion={3} />);
    });
    await settle();
    expect(container?.textContent).toContain('Không tải được trường tùy chỉnh.');
    const retryBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((b) => b.textContent?.includes('Thử lại'));
    expect(retryBtn).toBeTruthy();

    // Clicking retry reloads Task C cleanly.
    failTask3 = false;
    await act(async () => { retryBtn?.click(); });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('#task-custom-field-f-text')?.value).toBe('Gamma Server');
  });
});
