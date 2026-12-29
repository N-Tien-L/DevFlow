// @vitest-environment jsdom
import { StrictMode, act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { I18nProvider } from '../i18n/I18nProvider';
import { afterEach, beforeAll, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { useTaskPullRequestCache } from '../stores/taskPullRequestCache';
import { ApiError } from '../types/board';
import { AccountMenu } from '../components/layout/AccountMenu';
import WorkspaceSettingsPage from './WorkspaceSettingsPage';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const WS_1 = '11111111-1111-4111-8111-111111111111';
const WS_2 = '11111111-1111-4111-8111-222222222222';
const BOARD_1 = '22222222-2222-4222-8222-222222222222';
const BOARD_2 = '22222222-2222-4222-8222-333333333333';
const BOARD_ARCHIVED = '22222222-2222-4222-8222-444444444444';

const WORKSPACE_PREFERENCE_KEY = 'devflow.workspace.v1';
const SETTINGS = {
  id: WS_1,
  name: 'Công ty DevFlow',
  slug: 'cong-ty-devflow',
  defaultBoardId: null as string | null,
};

const BOARDS = [
  {
    id: BOARD_ARCHIVED,
    workspaceId: WS_1,
    name: 'Board lưu trữ',
    description: null,
    archived: true,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
  {
    id: BOARD_1,
    workspaceId: WS_1,
    name: 'Sprint 1',
    description: null,
    archived: false,
    createdAt: '2026-12-01T00:00:00Z',
    updatedAt: '2026-12-01T00:00:00Z',
  },
  {
    id: BOARD_2,
    workspaceId: WS_1,
    name: 'Sprint 2',
    description: null,
    archived: false,
    createdAt: '2026-12-02T00:00:00Z',
    updatedAt: '2026-12-02T00:00:00Z',
  },
];

let root: Root | null = null;
let container: HTMLDivElement | null = null;
let currentUrl = '';

const settle = () => act(() => new Promise<void>((resolve) => setTimeout(resolve, 20)));

function LocationProbe({ onChange }: { onChange(url: string): void }) {
  const location = useLocation();
  onChange(`${location.pathname}${location.search}`);
  return null;
}

interface NavigateHandle {
  navigate(path: string): void;
}

function NavigateProbe({ onReady }: { onReady(handle: NavigateHandle): void }) {
  const navigate = useNavigate();
  onReady({ navigate });
  return null;
}

function mockAuthRequest(handler: (path: string, init?: RequestInit) => Promise<unknown>) {
  const request = vi.fn(async (path: string, init?: RequestInit) => handler(path, init));
  vi.spyOn(authModule, 'useAuth').mockReturnValue({
    user: { id: 'u-1', email: 'owner@devflow.test', fullName: 'Owner', avatarUrl: null },
    ready: true,
    sessionGeneration: 1,
    sessionEnd: null,
    signIn: vi.fn(),
    signOut: vi.fn(),
    endDeletedAccountSession: vi.fn(),
    completeOAuthLogin: vi.fn(),
    endUnlinkedSession: vi.fn(),
    getValidAccessToken: vi.fn().mockResolvedValue('token'),
    request: request as unknown as ReturnType<typeof authModule.useAuth>['request'],
  });
  return request;
}

async function renderAt(initialEntry: string, locale: 'vi' | 'en' = 'vi') {
  await act(async () => {
    root?.render(
      <StrictMode>
        <MemoryRouter initialEntries={[initialEntry]}>
          <LocationProbe onChange={(url) => { currentUrl = url; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/settings" element={<I18nProvider initialLocale={locale}><WorkspaceSettingsPage /></I18nProvider>} />
            <Route path="*" element={null} />
          </Routes>
        </MemoryRouter>
      </StrictMode>,
    );
  });
  await settle();
  await settle();
}

function buttonWithText(label: string, scope: ParentNode = container as HTMLElement) {
  return Array.from(scope.querySelectorAll('button')).find((button) =>
    button.textContent?.replace(/\s+/g, ' ').trim().includes(label)) as HTMLButtonElement | undefined;
}

function setInputValue(input: HTMLInputElement | HTMLSelectElement, value: string) {
  const prototype = input instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  Object.getOwnPropertyDescriptor(prototype, 'value')?.set?.call(input, value);
  input.dispatchEvent(new Event(input instanceof HTMLSelectElement ? 'change' : 'input', { bubbles: true }));
}

function callsTo(request: ReturnType<typeof mockAuthRequest>, method: string, match: string) {
  return (request.mock.calls as Array<[string, RequestInit | undefined]>).filter(([path, init]) =>
    path.includes(match) && (init?.method ?? 'GET').toUpperCase() === method);
}

beforeAll(() => {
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
  currentUrl = '';
  window.localStorage.clear();
  useTaskPullRequestCache.setState({ tasks: new Map() });
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function mountContainer() {
  container = document.createElement('div');
  document.body.appendChild(container);
  root = createRoot(container);
}

describe('WorkspaceSettingsPage', () => {
  it('renders the owner badge and settings in English together', async () => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [{ id: WS_1, role: 'OWNER' }];
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`, 'en');
    expect(container?.textContent).toContain('Workspace settings');
    expect(container?.textContent).toContain('Owner');
    expect(container?.textContent).not.toContain('Chủ sở hữu');
  });

  it.each([['', false], ['true', true]])('offers the audit log and deletion, and names the later cleanup of the split stack (%s)', async (split, later) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [{ id: WS_1, role: 'OWNER' }];
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);
    expect(container?.textContent).toContain('Chủ sở hữu');
    expect(container?.textContent).toContain('Xoá workspace vĩnh viễn');
    expect(container?.textContent).toContain('quản lý vùng nguy hiểm');
    expect(container?.textContent?.includes('Dữ liệu ở các dịch vụ khác sẽ được xoá sau đó vài phút')).toBe(later);
    expect(container?.querySelector('a[href$="/audit-logs"]')).not.toBeNull();
  });

  it('lets an OWNER rename the workspace and save a default board with only changed fields', async () => {
    let settings = { ...SETTINGS };
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: settings.name, slug: settings.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z', defaultBoardId: settings.defaultBoardId }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return settings;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        const patch = JSON.parse(String(init?.body)) as { name?: string; defaultBoardId?: string | null };
        settings = {
          ...settings,
          ...(patch.name !== undefined ? { name: patch.name } : {}),
          ...(patch.defaultBoardId !== undefined ? { defaultBoardId: patch.defaultBoardId } : {}),
        };
        return settings;
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    expect(container?.textContent).toContain('Cài đặt workspace');
    expect(container?.textContent).toContain('Chủ sở hữu');
    expect(container?.textContent).toContain('Vùng nguy hiểm');
    expect(container?.textContent).toContain('Xoá workspace vĩnh viễn');

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    const boardSelect = container!.querySelector<HTMLSelectElement>('select[aria-label="Board mặc định"]')!;
    expect(nameInput.value).toBe('Công ty DevFlow');
    expect(boardSelect.value).toBe('');
    const boardOptions = Array.from(boardSelect.options).map((option) => option.textContent);
    expect(boardOptions).toContain('Sprint 1');
    expect(boardOptions).toContain('Sprint 2');
    expect(boardOptions).not.toContain('Board lưu trữ');

    const saveButton = buttonWithText('Lưu thay đổi')!;
    expect(saveButton.disabled).toBe(true);

    await act(async () => {
      setInputValue(nameInput, 'Công ty DevFlow Mới');
      setInputValue(boardSelect, BOARD_2);
    });
    expect(saveButton.disabled).toBe(false);
    await act(async () => {
      saveButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    const patches = callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`);
    expect(patches).toHaveLength(1);
    const body = JSON.parse(String(patches[0][1]?.body)) as Record<string, unknown>;
    expect(body).toEqual({ name: 'Công ty DevFlow Mới', defaultBoardId: BOARD_2 });
    expect(Object.keys(body).sort()).toEqual(['defaultBoardId', 'name']);
    expect(container?.textContent).toContain('Đã lưu cài đặt workspace.');
    expect(nameInput.value).toBe('Công ty DevFlow Mới');
    expect(boardSelect.value).toBe(BOARD_2);
  });

  it('opens with a deleted default board and lets another board be chosen and saved', async () => {
    const BOARD_GONE = '22222222-2222-4222-8222-999999999999';
    let settings = { ...SETTINGS, defaultBoardId: BOARD_GONE as string | null };
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') return [{ id: WS_1, role: 'OWNER' }];
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return settings;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        settings = { ...settings, ...(JSON.parse(String(init?.body)) as Partial<typeof settings>) };
        return settings;
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    const boardSelect = container!.querySelector<HTMLSelectElement>('select[aria-label="Board mặc định"]')!;
    expect(boardSelect.value).toBe('');
    expect(Array.from(boardSelect.options).map((option) => option.value)).toEqual(['', BOARD_1, BOARD_2]);
    const saveButton = buttonWithText('Lưu thay đổi')!;
    expect(saveButton.disabled).toBe(true);

    // A rename must not send the dead board ID back.
    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    await act(async () => {
      setInputValue(nameInput, 'Tên mới');
    });
    await act(async () => {
      saveButton.click();
    });
    await settle();

    await act(async () => {
      setInputValue(boardSelect, BOARD_2);
    });
    await act(async () => {
      saveButton.click();
    });
    await settle();

    const bodies = callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)
      .map(([, init]) => JSON.parse(String(init?.body)) as Record<string, unknown>);
    expect(bodies).toEqual([{ name: 'Tên mới' }, { defaultBoardId: BOARD_2 }]);
    expect(boardSelect.value).toBe(BOARD_2);
  });

  it('sends explicit null when clearing the default board and only name for a rename', async () => {
    let settings = { ...SETTINGS, defaultBoardId: BOARD_1 as string | null };
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: settings.name, slug: settings.slug, role: 'ADMIN', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return settings;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        const patch = JSON.parse(String(init?.body)) as { name?: string; defaultBoardId?: string | null };
        settings = {
          ...settings,
          ...(patch.name !== undefined ? { name: patch.name } : {}),
          ...(patch.defaultBoardId !== undefined ? { defaultBoardId: patch.defaultBoardId } : {}),
        };
        return settings;
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    // ADMIN never sees the owner-only danger zone.
    expect(container?.textContent).not.toContain('Vùng nguy hiểm');

    const boardSelect = container!.querySelector<HTMLSelectElement>('select[aria-label="Board mặc định"]')!;
    expect(boardSelect.value).toBe(BOARD_1);
    await act(async () => {
      setInputValue(boardSelect, '');
    });
    const saveButton = buttonWithText('Lưu thay đổi')!;
    await act(async () => {
      saveButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    let patches = callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`);
    expect(patches).toHaveLength(1);
    let body = JSON.parse(String(patches[0][1]?.body)) as Record<string, unknown>;
    expect(body).toEqual({ defaultBoardId: null });
    expect(Object.prototype.hasOwnProperty.call(body, 'name')).toBe(false);
    expect(boardSelect.value).toBe('');

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    await act(async () => {
      setInputValue(nameInput, 'Chỉ đổi tên');
      saveButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    patches = callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`);
    expect(patches).toHaveLength(2);
    body = JSON.parse(String(patches[1][1]?.body)) as Record<string, unknown>;
    expect(body).toEqual({ name: 'Chỉ đổi tên' });
    expect(Object.prototype.hasOwnProperty.call(body, 'defaultBoardId')).toBe(false);
  });

  it('renders an access denied state for a non-admin 403 without showing forms', async () => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'MEMBER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {
        throw new ApiError('Forbidden', 403, { status: 403, code: 'WORKSPACE_PERMISSION_DENIED' });
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    expect(container?.textContent).toContain('Không có quyền truy cập');
    expect(container?.querySelector('form')).toBeNull();
  });

  it('maps validation field errors on both name and defaultBoardId from PATCH', async () => {
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        throw new ApiError('Validation failed', 400, {
          status: 400,
          code: 'VALIDATION_FAILED',
          errors: { name: 'Tên không hợp lệ', defaultBoardId: 'Board không hợp lệ' },
        });
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    const boardSelect = container!.querySelector<HTMLSelectElement>('select[aria-label="Board mặc định"]')!;
    await act(async () => {
      setInputValue(nameInput, 'Tên mới');
      setInputValue(boardSelect, BOARD_2);
    });
    await act(async () => {
      buttonWithText('Lưu thay đổi')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)).toHaveLength(1);
    expect(container?.textContent).toContain('Tên không hợp lệ');
    expect(container?.textContent).toContain('Board không hợp lệ');
  });

  it('asks before signing out from the shell header with unsaved changes', async () => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') return [{ id: WS_1, role: 'OWNER' }];
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);
    const header = document.createElement('div');
    header.className = 'df-utilities';
    document.body.appendChild(header);
    const headerRoot = createRoot(header);
    const onSignOut = vi.fn();
    const confirm = vi.spyOn(window, 'confirm').mockReturnValue(false);
    try {
      await act(async () => headerRoot.render(
        <MemoryRouter><AccountMenu user={null} workspaceId="" activeWorkspace={null} onSignOut={onSignOut} /></MemoryRouter>,
      ));
      await act(async () => setInputValue(container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!, 'Tên khác'));
      await act(async () => header.querySelector<HTMLButtonElement>('button')!.click());
      const signOut = () => header.querySelector<HTMLButtonElement>('[data-leaves-page]')!;
      await act(async () => signOut().click());
      expect(confirm).toHaveBeenCalledTimes(1);
      expect(onSignOut).not.toHaveBeenCalled();

      // A modifier only matters on a link; the button signs out either way.
      for (const modifier of ['ctrlKey', 'shiftKey', 'metaKey', 'altKey']) {
        await act(async () => signOut().dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true, [modifier]: true })));
      }
      expect(confirm).toHaveBeenCalledTimes(5);
      expect(onSignOut).not.toHaveBeenCalled();
      const newTab = new MouseEvent('click', { bubbles: true, cancelable: true, ctrlKey: true });
      header.addEventListener('click', (event) => event.preventDefault(), { once: true });
      await act(async () => header.querySelector('a[href="/account"]')!.dispatchEvent(newTab));
      expect(confirm).toHaveBeenCalledTimes(5);

      confirm.mockReturnValue(true);
      if (!header.querySelector('[data-leaves-page]')) await act(async () => header.querySelector<HTMLButtonElement>('button')!.click());
      await act(async () => signOut().click());
      expect(onSignOut).toHaveBeenCalledTimes(1);
    } finally {
      act(() => headerRoot.unmount());
      header.remove();
    }
  });

  it('requires exact NFC workspace name confirmation in an accessible dialog and guards duplicate deletes', async () => {
    const nfcName = 'Đội\u0302 ngũ';
    const normalized = nfcName.normalize('NFC');
    const nfdName = normalized.normalize('NFD');
    expect(nfdName).not.toBe(normalized);

    let resolveDelete: (() => void) | null = null;
    let deleteSignal: AbortSignal | undefined;
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: normalized, slug: 'doi-ngu', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {
        return { ...SETTINGS, name: normalized };
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'DELETE') {
        deleteSignal = init?.signal ?? undefined;
        await new Promise<void>((resolve) => { resolveDelete = resolve; });
        return undefined;
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    window.localStorage.setItem(WORKSPACE_PREFERENCE_KEY, WS_1);
    window.localStorage.setItem(`${WORKSPACE_PREFERENCE_KEY}:u-1`, WS_1);
    useTaskPullRequestCache.setState({
      tasks: new Map([
        [JSON.stringify([1, 'u-1', WS_1, 'task-1']), {
          key: { id: JSON.stringify([1, 'u-1', WS_1, 'task-1']), workspaceId: WS_1, taskId: 'task-1', boardId: BOARD_1 },
          revision: 0,
          pages: new Map(),
          details: new Map(),
        }],
        [JSON.stringify([1, 'u-1', WS_2, 'task-2']), {
          key: { id: JSON.stringify([1, 'u-1', WS_2, 'task-2']), workspaceId: WS_2, taskId: 'task-2', boardId: BOARD_1 },
          revision: 0,
          pages: new Map(),
          details: new Map(),
        }],
      ]),
    });

    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    const openDelete = buttonWithText('Xoá workspace vĩnh viễn')!;
    await act(async () => {
      openDelete.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    const dialog = container!.querySelector<HTMLDialogElement>('dialog')!;
    expect(dialog).not.toBeNull();
    expect(dialog.hasAttribute('open')).toBe(true);
    expect(dialog.getAttribute('aria-labelledby')).toBe('delete-workspace-heading');
    const heading = container?.querySelector<HTMLElement>('#delete-workspace-heading');
    expect(heading?.textContent).toContain('Xoá workspace vĩnh viễn?');
    const confirmInput = dialog.querySelector<HTMLInputElement>('input[aria-label="Tên workspace để xác nhận"]')!;
    expect(document.activeElement).toBe(confirmInput);

    const confirmButton = buttonWithText('Xoá workspace', dialog)!;
    expect(confirmButton.disabled).toBe(true);

    // Wrong case and padded whitespace stay disabled.
    await act(async () => {
      setInputValue(confirmInput, normalized.toLowerCase());
    });
    expect(confirmButton.disabled).toBe(true);
    expect(dialog.textContent).toContain('chưa khớp chính xác');
    await act(async () => {
      setInputValue(confirmInput, ` ${normalized} `);
    });
    expect(confirmButton.disabled).toBe(true);

    // NFC-normalized input (typed in NFD) is accepted and sent verbatim.
    await act(async () => {
      setInputValue(confirmInput, nfdName);
    });
    expect(confirmButton.disabled).toBe(false);
    await act(async () => {
      confirmButton.click();
      confirmButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    const deletes = callsTo(request, 'DELETE', `/api/v1/workspaces/${WS_1}`);
    expect(deletes).toHaveLength(1);
    expect(JSON.parse(String(deletes[0][1]?.body))).toEqual({ confirmationName: nfdName });
    expect(confirmButton.disabled).toBe(true);
    expect(deleteSignal?.aborted).toBe(false);

    await act(async () => {
      resolveDelete?.();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    // Local workspace cache is cleared while other workspaces remain cached; deleted preference removed.
    expect(window.localStorage.getItem(WORKSPACE_PREFERENCE_KEY)).toBeNull();
    expect(window.localStorage.getItem(`${WORKSPACE_PREFERENCE_KEY}:u-1`)).toBeNull();
    const remaining = useTaskPullRequestCache.getState().tasks;
    expect(remaining.size).toBe(1);
    expect(Array.from(remaining.values())[0].key.workspaceId).toBe(WS_2);
    expect(currentUrl).toBe('/workspaces');
  });

  it('allows retry after recoverable delete failures and clears the workspace on 403', async () => {
    const errors = [
      {
        status: 409,
        body: { code: 'WORKSPACE_NAME_MISMATCH', title: 'Mismatch' },
        expected: 'Tên xác nhận không khớp với tên workspace hiện tại.',
      },
      {
        status: 503,
        body: { code: 'WORKSPACE_ERASURE_UNAVAILABLE', title: 'Unavailable', retryAfterSeconds: 5 },
        expected: 'Vui lòng thử lại sau 5 giây.',
      },
      {
        status: 429,
        body: { code: 'RATE_LIMIT_EXCEEDED', title: 'Slow down', retryAfterSeconds: 9 },
        expected: 'thử lại sau 9 giây',
      },
      {
        status: 403,
        body: { code: 'WORKSPACE_PERMISSION_DENIED', title: 'Forbidden' },
        expected: 'Bạn không còn quyền xoá workspace này.',
      },
    ];
    let index = 0;
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'DELETE') {
        const current = errors[index++];
        throw new ApiError('Delete failed', current.status, { status: current.status, ...current.body } as never);
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    await act(async () => {
      buttonWithText('Xoá workspace vĩnh viễn')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    const dialog = container!.querySelector<HTMLDialogElement>('dialog')!;
    const confirmInput = dialog.querySelector<HTMLInputElement>('input[aria-label="Tên workspace để xác nhận"]')!;
    const confirmButton = buttonWithText('Xoá workspace', dialog)!;
    await act(async () => {
      setInputValue(confirmInput, SETTINGS.name);
    });

    for (const testCase of errors) {
      await act(async () => {
        confirmButton.click();
        await new Promise<void>((resolve) => setTimeout(resolve, 0));
      });
      await settle();
      if (testCase.status === 403) {
        expect(container?.querySelector('dialog, form')).toBeNull();
        expect(container?.textContent).toContain(testCase.expected);
        expect(container?.textContent).not.toContain(SETTINGS.name);
        expect(container?.querySelector('a[href="/workspaces"]')).not.toBeNull();
        continue;
      }
      expect(dialog.hasAttribute('open')).toBe(true);
      expect(dialog.textContent).toContain(testCase.expected);
      expect(confirmButton.disabled).toBe(false);
    }
    expect(callsTo(request, 'DELETE', `/api/v1/workspaces/${WS_1}`)).toHaveLength(errors.length);
  });

  it('aborts the in-flight settings load when switching workspace', async () => {
    let navigateHandle: NavigateHandle | null = null;
    let firstSignal: AbortSignal | undefined;
    let releaseFirst: (() => void) | null = null;
    mockAuthRequest(async (path, init) => {
      if (path === '/api/v1/auth/workspaces') {
        return [
          { id: WS_1, name: 'One', slug: 'one', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
          { id: WS_2, name: 'Two', slug: 'two', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
        ];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {
        firstSignal = init?.signal ?? undefined;
        await new Promise<void>((resolve) => { releaseFirst = resolve; });
        return { id: WS_1, name: 'One', slug: 'one', defaultBoardId: null };
      }
      if (path === `/api/v1/workspaces/${WS_2}/settings`) {
        return { id: WS_2, name: 'Two', slug: 'two', defaultBoardId: null };
      }
      if (path.startsWith('/api/v1/workspaces/') && path.includes('/boards?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected request ${path}`);
    });

    mountContainer();
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_1}/settings`]}>
          <NavigateProbe onReady={(handle) => { navigateHandle = handle; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/settings" element={<WorkspaceSettingsPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    expect(firstSignal?.aborted).toBe(false);
    await act(async () => {
      navigateHandle?.navigate(`/workspaces/${WS_2}/settings`);
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(firstSignal?.aborted).toBe(true);
    releaseFirst?.();
    // Stale WS_1 response must be discarded; WS_2 settings render instead.
    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')?.value).toBe('Two');
  });

  it('aborts a pending delete when the page unmounts', async () => {
    let deleteSignal: AbortSignal | undefined;
    mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'DELETE') {
        deleteSignal = init?.signal ?? undefined;
        return await new Promise<never>(() => undefined);
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);
    await act(async () => {
      buttonWithText('Xoá workspace vĩnh viễn')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    const dialog = container!.querySelector<HTMLDialogElement>('dialog')!;
    const confirmInput = dialog.querySelector<HTMLInputElement>('input[aria-label="Tên workspace để xác nhận"]')!;
    await act(async () => {
      setInputValue(confirmInput, SETTINGS.name);
    });
    await act(async () => {
      buttonWithText('Xoá workspace', dialog)?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(deleteSignal?.aborted).toBe(false);
    await act(async () => {
      root?.unmount();
      root = null;
    });
    expect(deleteSignal?.aborted).toBe(true);
  });

  it('clears stale settings, draft, and danger zone when PATCH returns 403 and offers a link back to workspaces', async () => {
    mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        throw new ApiError('Forbidden', 403, { status: 403, code: 'WORKSPACE_PERMISSION_DENIED' });
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    await act(async () => {
      setInputValue(nameInput, 'Renamed before revoke');
    });
    await act(async () => {
      buttonWithText('Lưu thay đổi')?.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();

    expect(container?.textContent).toContain('Không có quyền truy cập');
    expect(container?.querySelector('form')).toBeNull();
    expect(container?.textContent).not.toContain('Vùng nguy hiểm');
    expect(container?.textContent).not.toContain('Renamed before revoke');
    expect(container?.querySelector('a[href="/workspaces"]')).not.toBeNull();
  });

  it('shows a retry button when initial load fails and recovers on retry', async () => {
    let unavailable = true;
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {

        if (unavailable) {
          throw new ApiError('Service unavailable', 503, { status: 503, title: 'Temporarily unavailable' });
        }
        return SETTINGS;
      }
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    expect(container?.querySelector('[role="alert"]')?.textContent).toContain('Temporarily unavailable');
    unavailable = false;
    const retryButton = buttonWithText('Thử lại')!;
    expect(retryButton).toBeDefined();
    await act(async () => {
      retryButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')?.value).toBe(SETTINGS.name);
  });

  it('protects unsaved edits on navigation and beforeunload, and disables delete while dirty', async () => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    // Clean state allows beforeunload without preventing default.
    const cleanUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(cleanUnload);
    expect(cleanUnload.defaultPrevented).toBe(false);

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    await act(async () => {
      setInputValue(nameInput, 'Bản nháp chưa lưu');
    });

    // Delete trigger is disabled while there are unsaved changes.
    expect(buttonWithText('Xoá workspace vĩnh viễn')?.disabled).toBe(true);

    const dirtyUnload = new Event('beforeunload', { cancelable: true });
    window.dispatchEvent(dirtyUnload);
    expect(dirtyUnload.defaultPrevented).toBe(true);

    // Intercepting in-page navigation link opens the unsaved-changes confirmation group.
    const auditLink = container!.querySelector<HTMLAnchorElement>(`a[href="/workspaces/${WS_1}/audit-logs"]`)!;
    await act(async () => {
      auditLink.click();
    });
    expect(currentUrl).toBe(`/workspaces/${WS_1}/settings`);
    const group = container!.querySelector<HTMLElement>('[role="group"][aria-label*="chưa lưu"]');
    expect(group).not.toBeNull();

    // Staying keeps the draft and current URL intact.
    await act(async () => {
      buttonWithText('Ở lại', group!)?.click();
    });
    expect(container!.querySelector<HTMLElement>('[role="group"][aria-label*="chưa lưu"]')).toBeNull();
    expect(nameInput.value).toBe('Bản nháp chưa lưu');
    expect(currentUrl).toBe(`/workspaces/${WS_1}/settings`);

    // Confirming leave navigates away to the target link.
    await act(async () => {
      auditLink.click();
    });
    await act(async () => {
      buttonWithText('Rời trang', container!.querySelector<HTMLElement>('[role="group"][aria-label*="chưa lưu"]')!)?.click();
    });
    expect(currentUrl).toBe(`/workspaces/${WS_1}/audit-logs`);
  });

  it('rejects blank or overly long names client-side and preserves draft on PATCH 429', async () => {
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'ADMIN', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        throw new ApiError('Rate limited', 429, { status: 429, code: 'RATE_LIMIT_EXCEEDED', retryAfterSeconds: 7 });
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    const saveButton = buttonWithText('Lưu thay đổi')!;

    await act(async () => {
      setInputValue(nameInput, '   ');
    });
    await act(async () => {
      saveButton.click();
    });
    expect(callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)).toHaveLength(0);
    expect(nameInput.getAttribute('aria-invalid')).toBe('true');

    await act(async () => {
      setInputValue(nameInput, 'a'.repeat(101));
    });
    await act(async () => {
      saveButton.click();
    });
    expect(callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)).toHaveLength(0);

    await act(async () => {
      setInputValue(nameInput, 'Tên hợp lệ');
    });
    await act(async () => {
      saveButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)).toHaveLength(1);
    expect(container?.textContent).toContain('7 giây');
    expect(nameInput.value).toBe('Tên hợp lệ');
    expect(container?.textContent).not.toContain('Vùng nguy hiểm');
  });

  it('discards a late settings response that ignores AbortSignal after switching workspaces', async () => {
    let navigateHandle: NavigateHandle | null = null;
    let resolveFirst: ((value: unknown) => void) | null = null;
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [
          { id: WS_1, name: 'One', slug: 'one', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
          { id: WS_2, name: 'Two', slug: 'two', role: 'ADMIN', createdAt: '2026-12-01T00:00:00Z' },
        ];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {
        return await new Promise((resolve) => { resolveFirst = resolve; });
      }
      if (path === `/api/v1/workspaces/${WS_2}/settings`) {
        return { id: WS_2, name: 'Two', slug: 'two', defaultBoardId: null };
      }
      if (path.startsWith('/api/v1/workspaces/') && path.includes('/boards?')) {
        return { items: [], page: 0, size: 100, totalElements: 0, totalPages: 0 };
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_1}/settings`]}>
          <NavigateProbe onReady={(handle) => { navigateHandle = handle; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/settings" element={<WorkspaceSettingsPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await act(async () => {
      navigateHandle?.navigate(`/workspaces/${WS_2}/settings`);
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')?.value).toBe('Two');

    // Late WS_1 response ignoring abort must NOT overwrite WS_2 content or role.
    await act(async () => {
      resolveFirst?.({ id: WS_1, name: 'LEAKED_ONE', slug: 'one', defaultBoardId: null });
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')?.value).toBe('Two');
    expect(container?.textContent).not.toContain('LEAKED_ONE');
  });

  it('prevents duplicate saves and resets saving state when switching workspaces mid-save', async () => {
    let navigateHandle: NavigateHandle | null = null;
    let resolvePatch: ((value: unknown) => void) | null = null;
    const request = mockAuthRequest(async (path, init) => {
      const method = (init?.method ?? 'GET').toUpperCase();
      if (path === '/api/v1/auth/workspaces') {
        return [
          { id: WS_1, name: 'One', slug: 'one', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
          { id: WS_2, name: 'Two', slug: 'two', role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' },
        ];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) {
        return { id: WS_1, name: 'One', slug: 'one', defaultBoardId: null };
      }
      if (path === `/api/v1/workspaces/${WS_2}/settings`) {
        return { id: WS_2, name: 'Two', slug: 'two', defaultBoardId: null };
      }
      if (path.startsWith('/api/v1/workspaces/') && path.includes('/boards?')) {
        return { items: BOARDS, page: 0, size: 100, totalElements: BOARDS.length, totalPages: 1 };
      }
      if (path === `/api/v1/workspaces/${WS_1}` && method === 'PATCH') {
        return await new Promise((resolve) => { resolvePatch = resolve; });
      }
      throw new Error(`Unexpected request ${method} ${path}`);
    });
    mountContainer();
    await act(async () => {
      root?.render(
        <MemoryRouter initialEntries={[`/workspaces/${WS_1}/settings`]}>
          <NavigateProbe onReady={(handle) => { navigateHandle = handle; }} />
          <Routes>
            <Route path="/workspaces/:workspaceId/settings" element={<WorkspaceSettingsPage />} />
          </Routes>
        </MemoryRouter>,
      );
    });
    await settle();
    await settle();

    const nameInput = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    await act(async () => {
      setInputValue(nameInput, 'One Updated');
    });
    const saveButton = buttonWithText('Lưu thay đổi')!;
    await act(async () => {
      saveButton.click();
      saveButton.click();
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    expect(callsTo(request, 'PATCH', `/api/v1/workspaces/${WS_1}`)).toHaveLength(1);
    expect(nameInput.disabled).toBe(true);

    await act(async () => {
      navigateHandle?.navigate(`/workspaces/${WS_2}/settings`);
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    await settle();

    const ws2Input = container!.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')!;
    expect(ws2Input.value).toBe('Two');
    expect(ws2Input.disabled).toBe(false);

    // Resolving the old WS_1 save must not overwrite WS_2.
    await act(async () => {
      resolvePatch?.({ id: WS_1, name: 'One Updated', slug: 'one', defaultBoardId: null });
      await new Promise<void>((resolve) => setTimeout(resolve, 0));
    });
    await settle();
    expect(ws2Input.value).toBe('Two');
  });

  it('does not falsely report no active boards when the boards list fails to load', async () => {
    mockAuthRequest(async (path) => {
      if (path === '/api/v1/auth/workspaces') {
        return [{ id: WS_1, name: SETTINGS.name, slug: SETTINGS.slug, role: 'OWNER', createdAt: '2026-12-01T00:00:00Z' }];
      }
      if (path === `/api/v1/workspaces/${WS_1}/settings`) return SETTINGS;
      if (path.startsWith(`/api/v1/workspaces/${WS_1}/boards?`)) {
        throw new ApiError('Boards unavailable', 503);
      }
      throw new Error(`Unexpected request ${path}`);
    });
    mountContainer();
    await renderAt(`/workspaces/${WS_1}/settings`);

    expect(container?.querySelector<HTMLInputElement>('input[aria-label="Tên workspace"]')?.value).toBe(SETTINGS.name);
    expect(container?.textContent).not.toContain('Workspace chưa có board nào đang hoạt động.');
    expect(container?.textContent).toContain('Không tải được');
  });
});
