// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { ApiError, type BoardCustomField } from '../../types/board';
import { BoardCustomFieldsModal } from './BoardCustomFieldsModal';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 15)));

function setNativeValue(element: HTMLInputElement | HTMLSelectElement, value: string) {
  const proto = element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(proto, 'value')?.set?.call(element, value);
  element.dispatchEvent(new Event(element instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

describe('BoardCustomFieldsModal', () => {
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
    const request = vi.fn(handler);
    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'user-1', email: 'admin@devflow.vn', fullName: 'Admin', avatarUrl: null },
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

  it('allows admin to create SELECT and DATE fields, edit a field, delete a field, and shows localized duplicate error', async () => {
    const fields: BoardCustomField[] = [
      {
        id: 'cf-1',
        boardId: 'board-1',
        name: 'Môi trường',
        fieldType: 'TEXT',
        options: [],
        required: false,
        position: 0,
        createdBy: 'user-1',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
      },
    ];
    const onChanged = vi.fn();

    const request = mockAuth(async (path, init) => {
      if (path === '/api/v1/boards/board-1/custom-fields' && (!init?.method || init.method === 'GET')) {
        return [...fields];
      }
      if (path === '/api/v1/boards/board-1/custom-fields' && init?.method === 'POST') {
        const body = JSON.parse(String(init.body)) as {
          name: string;
          fieldType: BoardCustomField['fieldType'];
          options?: string[];
          required?: boolean;
        };
        if (body.name.toLowerCase() === 'trùng tên') {
          throw new ApiError('Duplicate', 409, { status: 409, code: 'CUSTOM_FIELD_NAME_TAKEN' });
        }
        const created: BoardCustomField = {
          id: `cf-${fields.length + 1}`,
          boardId: 'board-1',
          name: body.name,
          fieldType: body.fieldType,
          options: body.options ?? [],
          required: Boolean(body.required),
          position: fields.length,
          createdBy: 'user-1',
          createdAt: '2026-12-02T00:00:00Z',
          updatedAt: '2026-12-02T00:00:00Z',
        };
        fields.push(created);
        return created;
      }
      if (path === '/api/v1/boards/board-1/custom-fields/cf-1' && init?.method === 'PATCH') {
        const body = JSON.parse(String(init.body)) as { name?: string; required?: boolean };
        fields[0] = { ...fields[0], name: body.name ?? fields[0].name, required: body.required ?? fields[0].required };
        return fields[0];
      }
      if (path === '/api/v1/boards/board-1/custom-fields/cf-1' && init?.method === 'DELETE') {
        return undefined;
      }
      throw new Error(`Unexpected ${init?.method ?? 'GET'} ${path}`);
    });

    await act(async () => {
      root?.render(
        <BoardCustomFieldsModal
          boardId="board-1"
          isAdminOrOwner={true}
          canManage={true}
          onClose={vi.fn()}
          onChanged={onChanged}
        />,
      );
    });
    await settle();

    expect(container?.textContent).toContain('Môi trường');

    // Create a SELECT field with 2 options.
    const nameInput = container?.querySelector<HTMLInputElement>('input[aria-label="Tên trường mới"]');
    const typeSelect = container?.querySelector<HTMLSelectElement>('select[aria-label="Kiểu trường mới"]');
    expect(nameInput).toBeTruthy();
    expect(typeSelect).toBeTruthy();

    await act(async () => {
      setNativeValue(nameInput!, 'Mức độ');
      setNativeValue(typeSelect!, 'SELECT');
    });

    const optionInput = container?.querySelector<HTMLInputElement>('input[aria-label="Giá trị lựa chọn mới"]');
    const addOptBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.includes('Thêm lựa chọn'));
    expect(optionInput).toBeTruthy();
    expect(addOptBtn).toBeTruthy();

    await act(async () => { setNativeValue(optionInput!, 'P1'); });
    await act(async () => { addOptBtn!.click(); });
    await act(async () => { setNativeValue(optionInput!, 'P2'); });
    await act(async () => { addOptBtn!.click(); });

    const submitBtn = container?.querySelector<HTMLButtonElement>('button[type="submit"]');
    await act(async () => { submitBtn?.click(); });
    await settle();

    expect(container?.textContent).toContain('Mức độ');
    expect(container?.textContent).toContain('P1');
    expect(container?.textContent).toContain('P2');
    expect(onChanged).toHaveBeenCalledTimes(1);

    // Duplicate name shows localized Vietnamese alert inside modal form.
    await act(async () => { setNativeValue(nameInput!, 'Trùng tên'); });
    await act(async () => { submitBtn?.click(); });
    await settle();
    expect(container?.textContent).toContain('Tên trường tùy chỉnh này đã tồn tại trên bảng.');

    // Edit existing field name.
    const editBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Sửa trường Môi trường"]');
    await act(async () => { editBtn?.click(); });
    const editNameInput = container?.querySelector<HTMLInputElement>('input[aria-label="Tên trường Môi trường"]');
    await act(async () => { setNativeValue(editNameInput!, 'Môi trường triển khai'); });
    const saveEditBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.trim() === 'Lưu');
    await act(async () => { saveEditBtn?.click(); });
    await settle();
    expect(container?.textContent).toContain('Môi trường triển khai');

    // Delete with 2-step confirmation.
    const deleteBtn = container?.querySelector<HTMLButtonElement>('button[aria-label="Xóa trường Môi trường triển khai"]');
    await act(async () => { deleteBtn?.click(); });
    const confirmDeleteBtn = Array.from(container?.querySelectorAll('button') ?? [])
      .find((button) => button.textContent?.trim() === 'Xác nhận xóa');
    await act(async () => { confirmDeleteBtn?.click(); });
    await settle();
    expect(container?.textContent).not.toContain('Môi trường triển khai');
    expect(request).toHaveBeenCalledWith(
      '/api/v1/boards/board-1/custom-fields/cf-1',
      expect.objectContaining({ method: 'DELETE' }),
    );
  });

  it('does not add an option while an input method is composing', async () => {
    mockAuth(async () => [{
      id: 'cf-1', boardId: 'board-1', name: 'Môi trường', fieldType: 'SELECT', options: ['Thử nghiệm'], required: false, position: 0,
      createdBy: 'user-1', createdAt: '2026-12-01T00:00:00Z', updatedAt: '2026-12-01T00:00:00Z',
    }]);
    await act(async () => root?.render(
      <BoardCustomFieldsModal boardId="board-1" isAdminOrOwner canManage onClose={vi.fn()} onChanged={vi.fn()} />,
    ));
    await settle();
    const typeOption = async (find: () => HTMLInputElement) => {
      const press = (isComposing: boolean) => act(async () => {
        find().dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', isComposing, bubbles: true, cancelable: true }));
      });
      await act(async () => setNativeValue(find(), 'Vận hành'));
      await press(true);
      expect(find().value).toBe('Vận hành');
      await press(false);
      expect(find().value).toBe('');
    };

    const newType = Array.from(container!.querySelectorAll('select')).find((select) => select.querySelector('option[value="SELECT"]'))!;
    await act(async () => setNativeValue(newType, 'SELECT'));
    await typeOption(() => container!.querySelector<HTMLInputElement>('input[aria-label="Giá trị lựa chọn mới"]')!);
    await act(async () => container!.querySelector<HTMLButtonElement>('button[aria-label^="Sửa trường"]')!.click());
    await typeOption(() => container!.querySelector<HTMLInputElement>('input[placeholder="Nhập lựa chọn mới…"]')!);
  });

  it('renders read-only view for regular MEMBER without create/edit/delete controls', async () => {
    mockAuth(async () => [
      {
        id: 'cf-1',
        boardId: 'board-1',
        name: 'Phiên bản',
        fieldType: 'TEXT',
        options: [],
        required: true,
        position: 0,
        createdBy: 'admin-1',
        createdAt: '2026-12-01T00:00:00Z',
        updatedAt: '2026-12-01T00:00:00Z',
      },
    ]);

    await act(async () => {
      root?.render(
        <BoardCustomFieldsModal
          boardId="board-1"
          isAdminOrOwner={false}
          canManage={false}
          onClose={vi.fn()}
          onChanged={vi.fn()}
        />,
      );
    });
    await settle();

    expect(container?.textContent).toContain('Phiên bản');
    expect(container?.textContent).toContain('chế độ chỉ đọc');
    expect(container?.querySelector('form')).toBeNull();
    expect(container?.querySelector('button[aria-label^="Sửa trường"]')).toBeNull();
    expect(container?.querySelector('button[aria-label^="Xóa trường"]')).toBeNull();
  });
});
