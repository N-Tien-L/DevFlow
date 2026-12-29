import { useEffect, useMemo, useRef, useState } from 'react';
import clsx from 'clsx';
import { getBoardPresence } from '../../api/boardApi';
import { useAuth } from '../../auth/AuthProvider';
import type { BoardConnectionStatus } from '../../hooks/useBoardSync';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import type { BoardPresenceResponse, WorkspaceMember } from '../../types/board';
import { RadioIcon, RefreshIcon, WifiOffIcon } from '../common/Icons';
import { Avatar } from '../common/UiPrimitives';

const MAX_VISIBLE_AVATARS = 5;

interface BoardPresenceBarProps {
  boardId: string;
  currentUserId?: string;
  membersById: ReadonlyMap<string, WorkspaceMember>;
  connectionStatus: BoardConnectionStatus;
  liveSnapshot: BoardPresenceResponse | null;
  reconnectVersion?: number;
  onActiveUsersChange?(userIds: readonly string[]): void;
  /** Reads the board again and reconnects if needed. */
  onReload?(): void;
  className?: string;
}

const STATUS_KEY_MAP: Record<BoardConnectionStatus, MessageKey> = {
  connected: 'presence.status.connected',
  connecting: 'presence.status.connecting',
  reconnecting: 'presence.status.reconnecting',
  offline: 'presence.status.offline',
  error: 'presence.status.error',
  idle: 'presence.status.idle',
};

export function BoardPresenceBar({
  boardId,
  currentUserId,
  membersById,
  connectionStatus,
  liveSnapshot,
  reconnectVersion = 0,
  onActiveUsersChange,
  onReload,
  className,
}: BoardPresenceBarProps) {
  const { user, ready: authReady, request, sessionGeneration } = useAuth();
  const { t } = useI18n();
  const [hydratedSnapshot, setHydratedSnapshot] = useState<BoardPresenceResponse | null>(null);
  const mountedRef = useRef(true);
  const activeBoardIdRef = useRef(boardId);
  activeBoardIdRef.current = boardId;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
    };
  }, []);

  useEffect(() => {
    setHydratedSnapshot(null);
  }, [boardId]);

  const isOffline = connectionStatus === 'offline';

  useEffect(() => {
    if (!authReady || !user || !boardId || isOffline) {
      return undefined;
    }
    const targetBoardId = boardId;
    const controller = new AbortController();
    getBoardPresence(request, targetBoardId, controller.signal)
      .then((snapshot) => {
        if (controller.signal.aborted || !mountedRef.current || activeBoardIdRef.current !== targetBoardId) {
          return;
        }
        setHydratedSnapshot(snapshot);
      })
      .catch(() => {
        // Non-blocking presence hydration failure degrades gracefully without disrupting board workflows.
      });
    return () => controller.abort();
  }, [authReady, boardId, isOffline, reconnectVersion, request, sessionGeneration, user]);

  const activeUserIds = useMemo(() => {
    const validLive = liveSnapshot && liveSnapshot.boardId === boardId ? liveSnapshot : null;
    const validHydrated = hydratedSnapshot && hydratedSnapshot.boardId === boardId ? hydratedSnapshot : null;

    let chosen: BoardPresenceResponse | null = null;
    if (validLive && validHydrated) {
      const liveTime = Date.parse(validLive.updatedAt);
      const hydratedTime = Date.parse(validHydrated.updatedAt);
      chosen = !Number.isFinite(hydratedTime) || liveTime >= hydratedTime ? validLive : validHydrated;
    } else {
      chosen = validLive ?? validHydrated;
    }

    const ids = chosen ? [...new Set(chosen.activeUserIds)] : [];
    if (!currentUserId || !ids.includes(currentUserId)) {
      return ids;
    }
    return [currentUserId, ...ids.filter((id) => id !== currentUserId)];
  }, [boardId, currentUserId, hydratedSnapshot, liveSnapshot]);

  useEffect(() => { onActiveUsersChange?.(activeUserIds); }, [activeUserIds, onActiveUsersChange]);

  const resolvedUsers = useMemo(
    () => activeUserIds.map((userId) => {
      const member = membersById.get(userId);
      const baseName = member?.fullName || t('presence.unknownMember', { id: userId.slice(0, 8) });
      const displayName = userId === currentUserId ? `${baseName} ${t('presence.youSuffix')}` : baseName;
      return {
        userId,
        displayName,
        avatarUrl: member?.avatarUrl ?? null,
      };
    }),
    [activeUserIds, currentUserId, membersById, t],
  );

  const visibleUsers = resolvedUsers.slice(0, MAX_VISIBLE_AVATARS);
  const overflowUsers = resolvedUsers.slice(MAX_VISIBLE_AVATARS);
  const overflowTitle = overflowUsers.map((entry) => entry.displayName).join(', ');
  const statusLabel = t(STATUS_KEY_MAP[connectionStatus]);

  const summaryText = resolvedUsers.length === 0
    ? t('presence.nobodyOnline')
    : resolvedUsers.length === 1 && resolvedUsers[0]?.userId === currentUserId
      ? t('presence.justYou')
      : t('presence.viewingCount', { count: resolvedUsers.length });

  return (
    <div
      data-testid="board-presence-bar"
      role="group"
      aria-label={t('presence.ariaLabel')}
      className={clsx(
        'flex flex-wrap items-center gap-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1.5 text-xs',
        className,
      )}
    >
      {visibleUsers.length > 0 && (
        <div className="flex items-center -space-x-1.5" data-testid="presence-avatar-stack">
          {visibleUsers.map((entry) => (
            <span
              key={entry.userId}
              title={entry.displayName}
              data-testid={`presence-avatar-${entry.userId}`}
              className="inline-flex rounded-full ring-2 ring-[var(--df-surface)]"
            >
              <Avatar
                seed={entry.userId}
                name={entry.displayName}
                avatarUrl={entry.avatarUrl}
                size="sm"
              />
            </span>
          ))}
          {overflowUsers.length > 0 && (
            <span
              data-testid="presence-overflow"
              title={overflowTitle}
              aria-label={t('presence.moreUsers', { count: overflowUsers.length })}
              className="tabular-nums inline-grid size-6 place-items-center rounded-full bg-[var(--df-surface-subtle)] text-[10px] font-bold text-[var(--df-ink-secondary)] ring-2 ring-[var(--df-surface)]"
            >
              +{overflowUsers.length}
            </span>
          )}
        </div>
      )}

      <span className="tabular-nums text-[var(--df-ink-muted)]" data-testid="presence-count-label">
        {summaryText}
      </span>
      <span
        data-testid="presence-connection-status"
        className={clsx(
          'inline-flex items-center gap-1 rounded-full px-2 py-0.5 text-[10px] font-semibold',
          connectionStatus === 'connected'
            ? 'bg-[var(--df-surface-subtle)]'
            : clsx('border border-[var(--df-border)]', connectionStatus === 'error' ? 'text-[var(--destructive)]' : 'text-[var(--warning)]'),
        )}
        title={statusLabel}
      >
        {connectionStatus === 'offline' || connectionStatus === 'error' ? <WifiOffIcon className="size-3" /> : <RadioIcon className="size-3" />}
        {statusLabel}
      </span>
      {onReload && (
        <button
          type="button"
          onClick={onReload}
          className="ml-auto inline-flex min-h-11 items-center gap-1.5 rounded-md px-2 text-[10px] font-medium hover:bg-[var(--df-surface-subtle)] focus-visible:ring-2 focus-visible:ring-indigo-500 sm:min-h-6"
        >
          <RefreshIcon className="size-3" />
          {t('presence.reload')}
        </button>
      )}
    </div>
  );
}
