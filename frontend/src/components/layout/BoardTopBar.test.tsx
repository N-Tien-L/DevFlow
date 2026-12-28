// @vitest-environment jsdom
import { act } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { MemoryRouter } from 'react-router-dom';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { useNotificationStore } from '../../stores/notificationStore';
import { BoardTopBar } from './BoardTopBar';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

describe('BoardTopBar', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;

  const baseProps = {
    user: { id: 'u-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null } as const,
    workspaces: [{ id: 'ws-1', name: 'DevFlow Core', slug: 'devflow-core', role: 'OWNER' as const, createdAt: '2026-10-01T00:00:00Z' }],
    workspaceId: 'ws-1' as const,
    onWorkspaceChange: vi.fn(),
    onBoardChange: vi.fn(),
    onRetrySync: vi.fn(),
    onRetryConnection: vi.fn(),
    onSignOut: vi.fn(),
  };

  beforeEach(() => {
    useNotificationStore.getState().reset();
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: 'u-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null },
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
    vi.unstubAllEnvs();
    if (root) {
      act(() => root?.unmount());
      root = null;
    }
    container?.remove();
    container = null;
    vi.restoreAllMocks();
  });

  it('shows active workspace role, archived indicator, reconnect trigger, and restores focus when account menu closes on Escape', async () => {
    const onRetryConnection = vi.fn();
    const onSignOut = vi.fn();

    await act(async () => {
      root?.render(
        <MemoryRouter>
          <BoardTopBar
            user={{ id: 'u-1', email: 'xuan@devflow.vn', fullName: 'Lê Viết Xuân', avatarUrl: null }}
            workspaces={[{ id: 'ws-1', name: 'DevFlow Core', slug: 'devflow-core', role: 'OWNER', createdAt: '2026-10-01T00:00:00Z' }]}
            workspaceId="ws-1"
            boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Sprint Archive', description: null, archived: true, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
            boardId="b-1"
            currentBoardArchived
            connectionStatus="error"
            syncBlocked
            onWorkspaceChange={vi.fn()}
            onBoardChange={vi.fn()}
            onRetrySync={vi.fn()}
            onRetryConnection={onRetryConnection}
            onSignOut={onSignOut}
          />
        </MemoryRouter>,
      );
    });

    expect(container?.textContent).toContain('Chủ sở hữu');
    expect(container?.textContent).toContain('Lưu trữ');

    const reconnectButton = container?.querySelector('button[aria-label*="Không kết nối được đồng bộ realtime"]') as HTMLButtonElement;
    expect(reconnectButton).not.toBeNull();
    await act(async () => {
      reconnectButton.click();
    });
    expect(onRetryConnection).toHaveBeenCalledTimes(1);

    const accountTrigger = container?.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
    expect(accountTrigger).not.toBeNull();

    await act(async () => {
      accountTrigger.click();
    });

    const menu = container?.querySelector('[role="menu"]');
    expect(menu).not.toBeNull();
    expect(menu?.textContent).toContain('Tất cả workspace');
    expect(menu?.textContent).toContain('Tạo workspace mới');
    expect(menu?.querySelector('a[href="/account"]')?.textContent).toContain('Tài khoản');

    await act(async () => {
      document.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    });

    expect(container?.querySelector('[role="menu"]')).toBeNull();
    expect(document.activeElement).toBe(accountTrigger);
  });

  it.each([
    ['ws-1', 'OWNER', true, true], ['ws-1', 'ADMIN', true, true], ['ws-1', 'MEMBER', true, false], ['', 'OWNER', false, false],
  ] as const)('offers only the workspace links that work (%s, %s)', async (workspaceId, role, repositories, webhooks) => {
    await act(async () => {
      root?.render(
        <MemoryRouter>
          <BoardTopBar {...baseProps} workspaces={[{ ...baseProps.workspaces[0], role }]} workspaceId={workspaceId} boards={[]} connectionStatus="connected" syncBlocked={false} />
        </MemoryRouter>,
      );
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]')?.click();
    });
    const links = Array.from(container!.querySelectorAll('[role="menu"] a')).map((link) => link.getAttribute('href'));
    expect(links.includes('/workspaces/ws-1/repositories')).toBe(repositories);
    expect(links.includes('/workspaces/ws-1/webhooks')).toBe(webhooks);
    expect(links.filter((href) => href === '/workspaces')).toHaveLength(1);
  });

  it.each([['', true], ['true', false]])('links to the audit log unless the split stack keeps it closed (%s)', async (split, offered) => {
    vi.stubEnv('VITE_SPLIT_STACK', split);
    await act(async () => {
      root?.render(
        <MemoryRouter>
          <BoardTopBar {...baseProps} boards={[]} boardId={null} connectionStatus="connected" syncBlocked={false} />
        </MemoryRouter>,
      );
    });
    await act(async () => {
      container?.querySelector<HTMLButtonElement>('button[aria-haspopup="menu"]')?.click();
    });
    expect(container?.querySelector('[role="menu"] a[href="/workspaces/ws-1/settings"]')).not.toBeNull();
    expect(container?.querySelector('[role="menu"] a[href="/workspaces/ws-1/audit-logs"]') !== null).toBe(offered);
  });

  describe('onCreateBoard trigger', () => {
    it('renders desktop "Tạo board" button when workspaceId and onCreateBoard are provided with boards present', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      // Desktop button should be present (lg:flex section)
      const desktopCreateButton = container?.querySelector('button[aria-label="Tạo board mới"]') as HTMLButtonElement;
      expect(desktopCreateButton).not.toBeNull();
      expect(desktopCreateButton.textContent).toContain('Tạo board');

      await act(async () => {
        desktopCreateButton.click();
      });
      expect(onCreateBoard).toHaveBeenCalledTimes(1);
    });

    it('renders desktop "Tạo board" button when workspaceId and onCreateBoard are provided with empty boards', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[]}
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      // Desktop button should be present after workspace selector/RoleBadge
      const desktopCreateButton = container?.querySelector('button[aria-label="Tạo board mới"]') as HTMLButtonElement;
      expect(desktopCreateButton).not.toBeNull();
      expect(desktopCreateButton.textContent).toContain('Tạo board');

      await act(async () => {
        desktopCreateButton.click();
      });
      expect(onCreateBoard).toHaveBeenCalledTimes(1);
    });

    it('renders mobile "Tạo board" button when workspaceId and onCreateBoard are provided', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      // Mobile strip button should be present (lg:hidden section)
      const mobileCreateButton = container?.querySelector('button[title="Tạo board mới"]') as HTMLButtonElement;
      expect(mobileCreateButton).not.toBeNull();
      expect(mobileCreateButton.textContent).toContain('Tạo board');

      await act(async () => {
        mobileCreateButton.click();
      });
      expect(onCreateBoard).toHaveBeenCalledTimes(1);
    });

    it('renders mobile "Board mới" button when workspaceId and onCreateBoard are provided with empty boards', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[]}
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      // Mobile strip button should show "Board mới" when boards is empty
      const mobileCreateButton = container?.querySelector('button[title="Tạo board mới"]') as HTMLButtonElement;
      expect(mobileCreateButton).not.toBeNull();
      expect(mobileCreateButton.textContent).toContain('Board mới');

      await act(async () => {
        mobileCreateButton.click();
      });
      expect(onCreateBoard).toHaveBeenCalledTimes(1);
    });

    it('renders "Tạo board mới" in account menu when workspaceId and onCreateBoard are provided', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      // Open account menu
      const accountTrigger = container?.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
      expect(accountTrigger).not.toBeNull();
      await act(async () => {
        accountTrigger.click();
      });

      const menu = container?.querySelector('[role="menu"]');
      expect(menu).not.toBeNull();

      // Find the "Tạo board mới" menu item button (should be above "Tạo workspace mới")
      const createBoardMenuItem = Array.from(menu?.querySelectorAll('[role="menuitem"]') || []).find(
        (el) => el.textContent?.includes('Tạo board mới'),
      ) as HTMLButtonElement;
      expect(createBoardMenuItem).not.toBeNull();
      expect(createBoardMenuItem.tagName).toBe('BUTTON');

      await act(async () => {
        createBoardMenuItem.click();
      });

      // Menu should close and onCreateBoard should be called
      expect(onCreateBoard).toHaveBeenCalledTimes(1);
      expect(container?.querySelector('[role="menu"]')).toBeNull();
    });

    it('does not render any create-board triggers when workspaceId is empty', async () => {
      const onCreateBoard = vi.fn();

      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              workspaceId=""
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoard={onCreateBoard}
            />
          </MemoryRouter>,
        );
      });

      const desktopCreateButton = container?.querySelector('button[aria-label="Tạo board mới"]');
      const mobileCreateButton = container?.querySelector('button[title="Tạo board mới"]');
      expect(desktopCreateButton).toBeNull();
      expect(mobileCreateButton).toBeNull();

      // Open account menu and verify no "Tạo board mới" item
      const accountTrigger = container?.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
      await act(async () => {
        accountTrigger.click();
      });
      const menu = container?.querySelector('[role="menu"]');
      const createBoardMenuItem = Array.from(menu?.querySelectorAll('[role="menuitem"]') || []).find(
        (el) => el.textContent?.includes('Tạo board mới'),
      );
      expect(createBoardMenuItem).toBeUndefined();
    });

    it('does not render any create-board triggers when onCreateBoard is omitted', async () => {
      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              // onCreateBoard not provided
            />
          </MemoryRouter>,
        );
      });

      const desktopCreateButton = container?.querySelector('button[aria-label="Tạo board mới"]');
      const mobileCreateButton = container?.querySelector('button[title="Tạo board mới"]');
      expect(desktopCreateButton).toBeNull();
      expect(mobileCreateButton).toBeNull();

      // Open account menu and verify no "Tạo board mới" item
      const accountTrigger = container?.querySelector('button[aria-haspopup="menu"]') as HTMLButtonElement;
      await act(async () => {
        accountTrigger.click();
      });
      const menu = container?.querySelector('[role="menu"]');
      const createBoardMenuItem = Array.from(menu?.querySelectorAll('[role="menuitem"]') || []).find(
        (el) => el.textContent?.includes('Tạo board mới'),
      );
      expect(createBoardMenuItem).toBeUndefined();
    });

    it('renders AI board draft trigger when workspaceId and onCreateBoardWithAi are provided', async () => {
      const onCreateBoardWithAi = vi.fn();
      await act(async () => {
        root?.render(
          <MemoryRouter>
            <BoardTopBar
              {...baseProps}
              boards={[{ id: 'b-1', workspaceId: 'ws-1', name: 'Board 1', description: null, archived: false, createdAt: '2026-10-01T00:00:00Z', updatedAt: '2026-10-01T00:00:00Z' }]}
              boardId="b-1"
              connectionStatus="connected"
              syncBlocked={false}
              onCreateBoardWithAi={onCreateBoardWithAi}
            />
          </MemoryRouter>,
        );
      });

      const aiButton = container?.querySelector<HTMLButtonElement>('[data-testid="topbar-create-board-ai"]');
      expect(aiButton).not.toBeNull();
      await act(async () => {
        aiButton!.click();
      });
      expect(onCreateBoardWithAi).toHaveBeenCalledTimes(1);
    });
  });
});
