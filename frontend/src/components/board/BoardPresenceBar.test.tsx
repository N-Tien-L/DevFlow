// @vitest-environment jsdom
import { act, StrictMode } from 'react';
import { createRoot, type Root } from 'react-dom/client';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import * as authModule from '../../auth/AuthProvider';
import { I18nProvider } from '../../i18n/I18nProvider';
import { parseBoardPresenceMessage } from '../../realtime/boardPresence';
import type { BoardPresenceResponse, WorkspaceMember } from '../../types/board';
import { BoardPresenceBar } from './BoardPresenceBar';

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const BOARD_A = '11111111-1111-4111-8111-111111111111';
const BOARD_B = '22222222-2222-4222-8222-222222222222';
const USER_1 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa1';
const USER_2 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa2';
const USER_3 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa3';
const USER_4 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa4';
const USER_5 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa5';
const USER_6 = 'aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaa6';

const MEMBERS = new Map<string, WorkspaceMember>([
  [USER_1, { userId: USER_1, fullName: 'Alice Nguyen', avatarUrl: null }],
  [USER_2, { userId: USER_2, fullName: 'Bob Tran', avatarUrl: null }],
  [USER_3, { userId: USER_3, fullName: 'Carol Le', avatarUrl: null }],
  [USER_4, { userId: USER_4, fullName: 'Dave Pham', avatarUrl: null }],
  [USER_5, { userId: USER_5, fullName: 'Eve Vo', avatarUrl: null }],
  [USER_6, { userId: USER_6, fullName: 'Frank Bui', avatarUrl: null }],
]);

describe('BoardPresenceBar and parseBoardPresenceMessage', () => {
  let root: Root | null = null;
  let container: HTMLDivElement | null = null;
  let requestMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    root = createRoot(container);
    requestMock = vi.fn();

    vi.spyOn(authModule, 'useAuth').mockReturnValue({
      user: { id: USER_1, email: 'alice@devflow.vn', fullName: 'Alice Nguyen', avatarUrl: null },
      ready: true,
      sessionGeneration: 1,
      sessionEnd: null,
      signIn: vi.fn(),
      signOut: vi.fn(),
      endDeletedAccountSession: vi.fn(),
      completeOAuthLogin: vi.fn(),
      endUnlinkedSession: vi.fn(),
      getValidAccessToken: vi.fn(),
      request: requestMock as unknown as ReturnType<typeof authModule.useAuth>['request'],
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
  });

  it('hydrates from GET /presence, reflects realtime STOMP join/leave + overflow, and resets cleanly on boardId switch', async () => {
    const hydratedA: BoardPresenceResponse = {
      boardId: BOARD_A,
      activeUserIds: [USER_1],
      memberCount: 1,
      updatedAt: '2026-12-14T10:00:00Z',
    };
    const hydratedB: BoardPresenceResponse = {
      boardId: BOARD_B,
      activeUserIds: [USER_1, USER_2],
      memberCount: 2,
      updatedAt: '2026-12-14T10:05:00Z',
    };

    requestMock.mockImplementation((path: string) => {
      if (path.includes(BOARD_A)) return Promise.resolve(hydratedA);
      if (path.includes(BOARD_B)) return Promise.resolve(hydratedB);
      return Promise.reject(new Error('unexpected path'));
    });

    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale="en">
            <BoardPresenceBar
              boardId={BOARD_A}
              currentUserId={USER_1}
              membersById={MEMBERS}
              connectionStatus="connected"
              liveSnapshot={null}
            />
          </I18nProvider>
        </StrictMode>,
      );
    });

    expect(container?.querySelector('[data-testid="presence-count-label"]')?.textContent).toBe('Just you');
    expect(container?.querySelector(`[data-testid="presence-avatar-${USER_1}"]`)).not.toBeNull();

    // Realtime STOMP update with 6 users -> shows 5 avatars + "+1" overflow badge.
    const liveSix: BoardPresenceResponse = {
      boardId: BOARD_A,
      activeUserIds: [USER_1, USER_2, USER_3, USER_4, USER_5, USER_6],
      memberCount: 6,
      updatedAt: '2026-12-14T10:01:00Z',
    };

    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale="en">
            <BoardPresenceBar
              boardId={BOARD_A}
              currentUserId={USER_1}
              membersById={MEMBERS}
              connectionStatus="connected"
              liveSnapshot={liveSix}
            />
          </I18nProvider>
        </StrictMode>,
      );
    });

    expect(container?.querySelector('[data-testid="presence-count-label"]')?.textContent).toBe('6 viewing');
    expect(container?.querySelector('[data-testid="presence-overflow"]')?.textContent).toBe('+1');

    // Switching to BOARD_B ignores BOARD_A's stale liveSnapshot and hydrates BOARD_B cleanly.
    await act(async () => {
      root?.render(
        <StrictMode>
          <I18nProvider initialLocale="en">
            <BoardPresenceBar
              boardId={BOARD_B}
              currentUserId={USER_1}
              membersById={MEMBERS}
              connectionStatus="reconnecting"
              liveSnapshot={liveSix}
            />
          </I18nProvider>
        </StrictMode>,
      );
    });

    expect(container?.querySelector('[data-testid="presence-count-label"]')?.textContent).toBe('2 viewing');
    expect(container?.querySelector('[data-testid="presence-overflow"]')).toBeNull();
    expect(container?.querySelector('[data-testid="presence-connection-status"]')?.textContent).toContain('Reconnecting…');
  });

  it('does not re-fetch GET /presence on non-offline connectionStatus churn, and re-hydrates on reconnectVersion bump or offline recovery', async () => {
    const hydrated: BoardPresenceResponse = {
      boardId: BOARD_A,
      activeUserIds: [USER_1],
      memberCount: 1,
      updatedAt: '2026-12-14T10:00:00Z',
    };
    requestMock.mockResolvedValue(hydrated);

    const renderWith = (
      connectionStatus: 'idle' | 'connecting' | 'connected' | 'reconnecting' | 'error' | 'offline',
      reconnectVersion = 0,
    ) => (
      <I18nProvider initialLocale="en">
        <BoardPresenceBar
          boardId={BOARD_A}
          currentUserId={USER_1}
          membersById={MEMBERS}
          connectionStatus={connectionStatus}
          liveSnapshot={null}
          reconnectVersion={reconnectVersion}
        />
      </I18nProvider>
    );

    await act(async () => {
      root?.render(renderWith('idle', 0));
    });
    expect(requestMock).toHaveBeenCalledTimes(1);

    // Non-offline status churn must not abort or re-fetch GET /presence.
    for (const status of ['connecting', 'connected', 'reconnecting', 'error'] as const) {
      await act(async () => {
        root?.render(renderWith(status, 0));
      });
    }
    expect(requestMock).toHaveBeenCalledTimes(1);

    // Bumping reconnectVersion on STOMP reconnect triggers a fresh hydration.
    await act(async () => {
      root?.render(renderWith('connected', 1));
    });
    expect(requestMock).toHaveBeenCalledTimes(2);

    // Going offline skips fetching; returning online triggers a fresh hydration.
    await act(async () => {
      root?.render(renderWith('offline', 1));
    });
    expect(requestMock).toHaveBeenCalledTimes(2);

    await act(async () => {
      root?.render(renderWith('connected', 1));
    });
    expect(requestMock).toHaveBeenCalledTimes(3);
  });

  it('validates STOMP presence payloads strictly and rejects cross-board or malformed frames', () => {
    const validBody = JSON.stringify({
      boardId: BOARD_A,
      activeUserIds: [USER_1, USER_2, USER_1],
      memberCount: 2,
      updatedAt: '2026-12-14T10:00:00Z',
    });
    const parsed = parseBoardPresenceMessage(validBody, BOARD_A);
    expect(parsed).toEqual({
      boardId: BOARD_A,
      activeUserIds: [USER_1, USER_2],
      memberCount: 2,
      updatedAt: '2026-12-14T10:00:00Z',
    });

    // Wrong boardId rejected.
    expect(parseBoardPresenceMessage(validBody, BOARD_B)).toBeNull();
    // Invalid UUID rejected.
    expect(parseBoardPresenceMessage(JSON.stringify({
      boardId: BOARD_A,
      activeUserIds: ['not-a-uuid'],
      memberCount: 1,
      updatedAt: '2026-12-14T10:00:00Z',
    }), BOARD_A)).toBeNull();
    // Broken JSON rejected.
    expect(parseBoardPresenceMessage('{invalid', BOARD_A)).toBeNull();
  });
});
