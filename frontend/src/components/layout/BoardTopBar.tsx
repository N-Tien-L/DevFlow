import { useContext, useLayoutEffect, useRef } from 'react';
import { createPortal } from 'react-dom';
import clsx from 'clsx';
import type { BoardConnectionStatus } from '../../hooks/useBoardSync';
import { useI18n } from '../../i18n/I18nProvider';
import type { BoardSummary, UserSummary, WorkspaceSummary } from '../../types/board';
import {
  ArchiveIcon,
  ChevronDownIcon,
  ChevronRightIcon,
  PlusIcon,
  SparklesIcon,
  WifiOffIcon,
} from '../common/Icons';
import { LocaleToggle } from '../common/LocaleToggle';
import { Badge, LoadingSpinner, RoleBadge } from '../common/UiPrimitives';
import { AccountMenu } from './AccountMenu';
import { ShellSlotsContext } from './shellSlots';

interface BoardTopBarProps {
  user: UserSummary | null;
  workspaces: WorkspaceSummary[];
  workspaceId: string;
  boards: BoardSummary[];
  /** How many pages of boards the workspace has; `boards` holds the first. */
  boardPages?: number;
  boardId?: string;
  currentBoard?: Pick<BoardSummary, 'id' | 'name' | 'archived'>;
  currentBoardArchived?: boolean;
  connectionStatus: BoardConnectionStatus;
  syncBlocked: boolean;
  onWorkspaceChange(nextWorkspaceId: string): void;
  onBoardChange(nextBoardId: string): void;
  onRetrySync(): void;
  onRetryConnection(): void;
  onSignOut(): void;
  onCreateBoard?(): void;
  onCreateBoardWithAi?(): void;
}

export function BoardTopBar({
  user,
  workspaces,
  workspaceId,
  boards,
  boardPages,
  boardId,
  currentBoard,
  currentBoardArchived,
  connectionStatus,
  syncBlocked,
  onWorkspaceChange,
  onBoardChange,
  onRetrySync,
  onRetryConnection,
  onSignOut,
  onCreateBoard,
  onCreateBoardWithAi,
}: BoardTopBarProps) {
  const { t } = useI18n();
  const slots = useContext(ShellSlotsContext);
  const activeWorkspace = workspaces.find((ws) => ws.id === workspaceId) ?? null;

  // The page passes new callbacks on every render; the shell only needs to know whether they exist.
  const actions = useRef({ onCreateBoard, onCreateBoardWithAi, onWorkspaceChange });
  useLayoutEffect(() => { actions.current = { onCreateBoard, onCreateBoardWithAi, onWorkspaceChange }; });
  const setPageAccount = slots?.setPageAccount;
  const canCreate = Boolean(onCreateBoard);
  const canCreateWithAi = Boolean(onCreateBoardWithAi);
  const { id: openId, name: openName, archived: openArchived = false } = currentBoard ?? {};
  useLayoutEffect(() => {
    setPageAccount?.({
      workspaceId,
      activeWorkspace,
      workspaces,
      boards,
      boardPages,
      boardId,
      currentBoard: openId && openName ? { id: openId, name: openName, archived: openArchived } : undefined,
      onWorkspaceChange: (nextWorkspaceId) => actions.current.onWorkspaceChange(nextWorkspaceId),
      onCreateBoard: canCreate ? () => actions.current.onCreateBoard?.() : undefined,
      onCreateBoardWithAi: canCreateWithAi ? () => actions.current.onCreateBoardWithAi?.() : undefined,
    });
  }, [setPageAccount, workspaceId, activeWorkspace, workspaces, boards, boardPages, boardId, openId, openName, openArchived, canCreate, canCreateWithAi]);
  useLayoutEffect(() => () => setPageAccount?.(null), [setPageAccount]);

  const syncMeta = (() => {
    if (!boardId) return null;
    if (connectionStatus === 'connected' && !syncBlocked) {
      return {
        label: t('topbar.sync.realtime'),
        fullLabel: t('topbar.sync.realtimeFull'),
        tone: 'bg-emerald-50 text-emerald-700 ring-emerald-200/90',
        dot: 'bg-emerald-500',
        spin: false,
        offline: false,
        onClick: undefined as (() => void) | undefined,
      };
    }
    if (connectionStatus === 'offline') {
      return {
        label: t('topbar.sync.offline'),
        fullLabel: t('topbar.sync.offlineFull'),
        tone: 'bg-amber-50 text-amber-800 ring-amber-200/90 hover:bg-amber-100/80',
        dot: 'bg-amber-500',
        spin: false,
        offline: true,
        onClick: onRetryConnection,
      };
    }
    if (connectionStatus === 'error') {
      return {
        label: t('topbar.sync.error'),
        fullLabel: t('topbar.sync.errorFull'),
        tone: 'bg-rose-50 text-rose-700 ring-rose-200/90 hover:bg-rose-100/80',
        dot: 'bg-rose-500',
        spin: false,
        offline: true,
        onClick: onRetryConnection,
      };
    }
    return {
      label: connectionStatus === 'reconnecting' ? t('topbar.sync.reconnecting') : t('topbar.sync.syncing'),
      fullLabel: t('topbar.sync.syncingFull'),
      tone: 'bg-amber-50 text-amber-800 ring-amber-200/90 hover:bg-amber-100/70',
      dot: 'bg-amber-500',
      spin: true,
      offline: false,
      onClick: connectionStatus === 'connected' && syncBlocked ? onRetrySync : undefined,
    };
  })();

  const syncBadge = syncMeta && (
    syncMeta.onClick ? (
      <button
        type="button"
        onClick={syncMeta.onClick}
        title={syncMeta.fullLabel}
        aria-label={`${syncMeta.label} · ${syncMeta.fullLabel}`}
        className={clsx(
          'inline-flex min-h-9 shrink-0 items-center gap-1.5 rounded-full px-2.5 py-1 text-[11px] font-semibold ring-1 ring-inset transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
          syncMeta.tone,
        )}
      >
        {syncMeta.spin ? (
          <LoadingSpinner className="size-3" />
        ) : syncMeta.offline ? (
          <WifiOffIcon className="size-3" />
        ) : (
          <span className={clsx('size-1.5 rounded-full', syncMeta.dot)} aria-hidden="true" />
        )}
        <span className="hidden sm:inline lg:hidden xl:inline">{syncMeta.label}</span>
      </button>
    ) : (
      <span
        role="status"
        title={syncMeta.fullLabel}
        aria-label={`${syncMeta.label} · ${syncMeta.fullLabel}`}
        className={clsx(
          'inline-flex min-h-8 shrink-0 items-center gap-1.5 rounded-full px-2.5 py-1 text-[11px] font-semibold ring-1 ring-inset',
          syncMeta.tone,
        )}
      >
        {syncMeta.spin ? (
          <LoadingSpinner className="size-3" />
        ) : (
          <span className="relative flex size-2" aria-hidden="true">
            <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400 opacity-65 motion-reduce:hidden" />
            <span className={clsx('relative inline-flex size-2 rounded-full', syncMeta.dot)} />
          </span>
        )}
        <span className="hidden sm:inline lg:hidden xl:inline">{syncMeta.label}</span>
      </span>
    )
  );

  const pickers = (
    <>
      {workspaces.length > 0 && (
        <div className="hidden min-w-0 items-center gap-1 lg:flex">
          <div className="relative flex min-w-24 items-center">
            <label className="sr-only" htmlFor="workspace-picker-desktop">{t('topbar.workspace')}</label>
            <select
              id="workspace-picker-desktop"
              className="df-crumb-select w-full max-w-36 text-[var(--df-ink-muted)] xl:max-w-48"
              value={workspaceId}
              onChange={(event) => onWorkspaceChange(event.target.value)}
            >
              {workspaces.map((workspace) => (
                <option key={workspace.id} value={workspace.id}>
                  {workspace.name}
                </option>
              ))}
            </select>
            <ChevronDownIcon className="pointer-events-none absolute right-2 size-3.5 text-slate-500" />
          </div>

          {activeWorkspace && (
            <span className="hidden shrink-0 2xl:inline-flex"><RoleBadge role={activeWorkspace.role} /></span>
          )}

          {boards.length > 0 && (
            <>
              <ChevronRightIcon className="size-3 shrink-0 text-[var(--df-ink-muted)]" />
              <div className="relative flex min-w-24 items-center">
                <label className="sr-only" htmlFor="board-picker-desktop">{t('topbar.board')}</label>
                <select
                  id="board-picker-desktop"
                  className="df-crumb-select w-full max-w-36 font-extrabold text-[var(--df-ink)] xl:max-w-56"
                  value={boardId ?? ''}
                  onChange={(event) => onBoardChange(event.target.value)}
                >
                  <option value="" disabled>{t('topbar.selectBoard')}</option>
                  {boards.map((item) => (
                    <option key={item.id} value={item.id}>
                      {item.name}{item.archived ? ` · ${t('common.archived')}` : ''}
                    </option>
                  ))}
                </select>
                <ChevronDownIcon className="pointer-events-none absolute right-2 size-3.5 text-slate-500" />
              </div>
            </>
          )}

          {workspaceId && onCreateBoard && (
            <button
              type="button"
              onClick={onCreateBoard}
              aria-label={t('topbar.createBoardAria')}
              className="min-h-9 shrink-0 rounded-lg border border-indigo-200/90 bg-indigo-50/80 px-2.5 py-1.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-100/80 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 inline-flex items-center gap-1.5"
            >
              <PlusIcon className="size-3.5" />
              <span className="hidden 2xl:inline">{t('topbar.createBoard')}</span>
            </button>
          )}

          {workspaceId && onCreateBoardWithAi && (
            <button
              type="button"
              onClick={onCreateBoardWithAi}
              aria-label={t('topbar.createBoardWithAiAria')}
              data-testid="topbar-create-board-ai"
              className="min-h-9 shrink-0 rounded-lg border border-slate-200/90 bg-white px-2.5 py-1.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-50/60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 inline-flex items-center gap-1.5"
            >
              <SparklesIcon className="size-3.5" />
              <span className="hidden 2xl:inline">{t('topbar.createBoardWithAi')}</span>
            </button>
          )}

          {currentBoardArchived && (
            <span className="hidden shrink-0 xl:inline-flex">
              <Badge tone="warning">
                <ArchiveIcon className="size-3" />
                <span>{t('common.archivedShort')}</span>
              </Badge>
            </span>
          )}
        </div>
      )}
      {/* Compact mobile/tablet context switcher strip (< 1024px) */}
      {workspaces.length > 0 && (
        <div className="df-pickers flex items-center gap-2 py-2 lg:hidden">
          <div className="relative min-w-0 flex-1">
            <label className="sr-only" htmlFor="workspace-picker-mobile">{t('topbar.workspace')}</label>
            <select
              id="workspace-picker-mobile"
              className="df-crumb-select w-full bg-[var(--df-surface-subtle)]"
              value={workspaceId}
              onChange={(event) => onWorkspaceChange(event.target.value)}
            >
              {workspaces.map((workspace) => (
                <option key={workspace.id} value={workspace.id}>
                  {workspace.name}
                </option>
              ))}
            </select>
            <ChevronDownIcon className="pointer-events-none absolute right-2 top-1/2 size-3.5 -translate-y-1/2 text-slate-500" />
          </div>

          {boards.length > 0 && (
            <div className="relative min-w-0 flex-1">
              <label className="sr-only" htmlFor="board-picker-mobile">{t('topbar.board')}</label>
              <select
                id="board-picker-mobile"
                className="df-crumb-select w-full bg-[var(--df-surface-subtle)]"
                value={boardId ?? ''}
                onChange={(event) => onBoardChange(event.target.value)}
              >
                <option value="" disabled>{t('topbar.selectBoard')}</option>
                {boards.map((item) => (
                  <option key={item.id} value={item.id}>
                    {item.name}{item.archived ? ` · ${t('common.archivedShort')}` : ''}
                  </option>
                ))}
              </select>
              <ChevronDownIcon className="pointer-events-none absolute right-2 top-1/2 size-3.5 -translate-y-1/2 text-slate-500" />
            </div>
          )}

          {workspaceId && onCreateBoard && (
            <button
              type="button"
              onClick={onCreateBoard}
              aria-label={t('topbar.createBoardAria')}
              title={t('topbar.createBoardAria')}
              className="min-h-10 shrink-0 rounded-lg border border-indigo-200/90 bg-indigo-50/80 px-2.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-100/80 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 inline-flex items-center gap-1.5"
            >
              <PlusIcon className="size-4" />
              <span className="hidden sm:inline">{boards.length > 0 ? t('topbar.createBoard') : t('topbar.newBoardShort')}</span>
            </button>
          )}

          {workspaceId && onCreateBoardWithAi && (
            <button
              type="button"
              onClick={onCreateBoardWithAi}
              aria-label={t('topbar.createBoardWithAiAria')}
              title={t('topbar.createBoardWithAiAria')}
              className="min-h-10 shrink-0 rounded-lg border border-slate-200/90 bg-white px-2.5 text-xs font-semibold text-indigo-700 transition hover:border-indigo-300 hover:bg-indigo-50/60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 inline-flex items-center gap-1.5"
            >
              <SparklesIcon className="size-4" />
              <span className="hidden sm:inline">{t('topbar.createBoardWithAi')}</span>
            </button>
          )}
        </div>
      )}
      {syncBadge}
    </>
  );

  // The shell shows the workspace and board menus in its sidebar; the header keeps the state of this board.
  if (slots) {
    return slots.crumbs && createPortal(
      <>
        {currentBoardArchived && (
          <Badge tone="warning">
            <ArchiveIcon className="size-3" />
            <span className="max-sm:sr-only">{t('common.archivedShort')}</span>
          </Badge>
        )}
        {(connectionStatus !== 'connected' || syncBlocked) && syncBadge}
      </>,
      slots.crumbs,
    );
  }

  return (
    <header className="sticky top-0 z-30 flex min-h-14 items-center gap-2 border-b border-[var(--df-border)] bg-[var(--df-surface)] px-3">
      <div className="df-crumbs flex-1">{pickers}</div>
      <LocaleToggle />
      <AccountMenu
        user={user}
        workspaceId={workspaceId}
        activeWorkspace={activeWorkspace}
        onSignOut={onSignOut}
        onCreateBoard={onCreateBoard}
        onCreateBoardWithAi={onCreateBoardWithAi}
      />
    </header>
  );
}
