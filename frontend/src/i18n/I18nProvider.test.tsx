// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { translate } from './translate';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../auth/AuthProvider';
import { SidebarLinks } from '../components/layout/SidebarLinks';
import { BoardViewSwitcher } from '../components/board/BoardViewSwitcher';
import { BoardTopBar } from '../components/layout/BoardTopBar';
import { useNotificationStore } from '../stores/notificationStore';
import { I18nProvider, LOCALE_STORAGE_KEY, useI18n } from './I18nProvider';
import { messagesEn } from './messages.en';
import { messagesVi } from './messages.vi';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function LocaleProbe() {
  const { locale, t, setLocale } = useI18n();
  return (
    <div>
      <span data-testid="probe-locale">{locale}</span>
      <span data-testid="probe-text">{t('board.overdueCount', { count: 3 })}</span>
      <button type="button" data-testid="probe-en" onClick={() => setLocale('en')}>EN</button>
    </div>
  );
}

describe('I18nProvider', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  beforeEach(() => {
    window.localStorage.clear();
    document.documentElement.lang = '';
    useNotificationStore.getState().reset();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'tien@devflow.vn', fullName: 'Tien Lam', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: vi.fn() as unknown as ReturnType<typeof authModule.useAuth>['request'],
    });
  });

  afterEach(() => {
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
    window.localStorage.clear();
  });

  it('has 100% key parity between vi and en catalogs with non-empty values', () => {
    const viKeys = Object.keys(messagesVi).sort();
    const enKeys = Object.keys(messagesEn).sort();
    expect(enKeys).toEqual(viKeys);
    for (const key of viKeys) {
      expect(messagesVi[key as keyof typeof messagesVi].trim().length).toBeGreaterThan(0);
      expect(messagesEn[key as keyof typeof messagesEn].trim().length).toBeGreaterThan(0);
    }
  });

  it('gives text built outside React the locale on screen when storage says otherwise', async () => {
    await act(async () => root?.render(<I18nProvider initialLocale="en"><span /></I18nProvider>));
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'vi');
    expect(translate('common.retry')).toBe('Retry');

    await act(async () => root?.render(null));
    expect(translate('common.retry')).toBe('Thử lại');
  });

  it('defaults to vi, switches BoardTopBar/SubNav/ViewSwitcher to en immediately, syncs html lang, and persists across reloads', async () => {
    const renderTree = () => (
      <StrictMode>
        <I18nProvider>
          <MemoryRouter>
            <BoardTopBar
              user={{ id: 'u-1', email: 'tien@devflow.vn', fullName: 'Tien Lam', avatarUrl: null }}
              workspaces={[{ id: 'ws-1', name: 'Core', slug: 'core', role: 'OWNER', createdAt: '2026-10-01T00:00:00Z' }]}
              workspaceId="ws-1"
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onWorkspaceChange={vi.fn()}
              onBoardChange={vi.fn()}
              onRetrySync={vi.fn()}
              onRetryConnection={vi.fn()}
              onSignOut={vi.fn()}
              onCreateBoard={vi.fn()}
            />
            <SidebarLinks boardId="b-1" workspaceId="ws-1" canManageWorkspace />
            <BoardViewSwitcher value="kanban" onChange={vi.fn()} />
            <LocaleProbe />
          </MemoryRouter>
        </I18nProvider>
      </StrictMode>
    );

    await act(async () => {
      root?.render(renderTree());
    });

    expect(document.documentElement.lang).toBe('vi');
    expect(container?.textContent).toContain('Bảng Kanban');
    expect(container?.textContent).toContain('Báo cáo');
    expect(container?.textContent).toContain('Danh sách');
    expect(container?.textContent).toContain('Tạo board');
    expect(container?.querySelector('[data-testid="probe-text"]')?.textContent).toBe('3 quá hạn');

    const enButton = container?.querySelector('[data-testid="locale-btn-en"]') as HTMLButtonElement;
    expect(enButton).not.toBeNull();
    await act(async () => {
      enButton.click();
    });

    expect(document.documentElement.lang).toBe('en');
    expect(window.localStorage.getItem(LOCALE_STORAGE_KEY)).toBe('en');
    expect(container?.textContent).toContain('Board');
    expect(container?.textContent).toContain('Reports');
    expect(container?.textContent).toContain('List');
    expect(container?.textContent).toContain('New board');
    expect(container?.querySelector('[data-testid="probe-text"]')?.textContent).toBe('3 overdue');

    // Simulate page reload by remounting a fresh provider root.
    await act(async () => {
      root?.unmount();
    });
    root = createRoot(container!);
    await act(async () => {
      root?.render(renderTree());
    });

    expect(document.documentElement.lang).toBe('en');
    expect(container?.querySelector('[data-testid="probe-locale"]')?.textContent).toBe('en');
    expect(container?.textContent).toContain('Board');
  });

  it('falls back cleanly to vi when localStorage has an unrecognized value or throws SecurityError', async () => {
    window.localStorage.setItem(LOCALE_STORAGE_KEY, 'fr-FR');
    await act(async () => {
      root?.render(
        <I18nProvider>
          <LocaleProbe />
        </I18nProvider>,
      );
    });
    expect(container?.querySelector('[data-testid="probe-locale"]')?.textContent).toBe('vi');
    expect(document.documentElement.lang).toBe('vi');

    await act(async () => {
      root?.unmount();
    });

    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('Blocked', 'SecurityError');
    });
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new DOMException('Blocked', 'SecurityError');
    });

    root = createRoot(container!);
    await act(async () => {
      root?.render(
        <I18nProvider>
          <LocaleProbe />
        </I18nProvider>,
      );
    });
    expect(container?.querySelector('[data-testid="probe-locale"]')?.textContent).toBe('vi');

    // Switching in-memory still succeeds without crashing even when setItem throws.
    await act(async () => {
      (container?.querySelector('[data-testid="probe-en"]') as HTMLButtonElement).click();
    });
    expect(container?.querySelector('[data-testid="probe-locale"]')?.textContent).toBe('en');
  });

  it('returns safe vi fallback when useI18n is called outside I18nProvider', async () => {
    await act(async () => {
      root?.render(<LocaleProbe />);
    });
    expect(container?.querySelector('[data-testid="probe-locale"]')?.textContent).toBe('vi');
    expect(container?.querySelector('[data-testid="probe-text"]')?.textContent).toBe('3 quá hạn');
  });
});
