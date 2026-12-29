import clsx from 'clsx';
import { Link } from 'react-router-dom';
import { useMenu } from '../../hooks/useMenu';
import { useI18n } from '../../i18n/I18nProvider';
import type { UserSummary, WorkspaceSummary } from '../../types/board';
import {
  CalendarIcon,
  ClockIcon,
  LayoutGridIcon,
  LogOutIcon,
  MessageSquareIcon,
  PlusIcon,
  SettingsIcon,
  SparklesIcon,
  UserIcon,
} from '../common/Icons';
import { Avatar, RoleBadge } from '../common/UiPrimitives';

interface AccountMenuProps {
  user: UserSummary | null;
  workspaceId: string;
  /** Workspace pages that the sidebar lists, so this menu does not repeat them beside it. */
  sidebarPages?: string[];
  activeWorkspace: WorkspaceSummary | null;
  onSignOut(): void;
  onCreateBoard?(): void;
  onCreateBoardWithAi?(): void;
}

export function AccountMenu({
  user,
  workspaceId,
  sidebarPages = [],
  activeWorkspace,
  onSignOut,
  onCreateBoard,
  onCreateBoardWithAi,
}: AccountMenuProps) {
  const { t } = useI18n();
  const menu = useMenu();
  const canManage = Boolean(workspaceId) && (activeWorkspace?.role === 'OWNER' || activeWorkspace?.role === 'ADMIN');
  // Below 1024 px the sidebar is closed, so everything stays here.
  const repeated = (page: string) => sidebarPages.includes(page) && 'lg:hidden';
  return (
    <div className="relative" onKeyDown={menu.onKeyDown}>
      <button
        ref={menu.triggerRef}
        type="button"
        onClick={menu.toggle}
        aria-expanded={menu.open}
        aria-haspopup="menu"
        title={t('topbar.accountMenuAria')}
        className="df-icon-button"
      >
        <span className="sr-only">{t('topbar.accountMenuAria')} · </span>
        <Avatar
          seed={user?.id ?? 'user'}
          name={user?.fullName || user?.email || 'U'}
          avatarUrl={user?.avatarUrl}
          size="md"
        />
        <span className="sr-only">
          {user?.fullName || user?.email}
        </span>
      </button>

      {menu.open && (
        <div
          ref={menu.menuRef}
          role="menu"
          aria-label={t('topbar.accountMenuOptions')}
          className="fixed inset-x-3 top-16 z-50 max-h-[calc(100dvh-5rem)] overflow-y-auto overscroll-contain rounded-xl border border-slate-200/90 bg-white shadow-xl shadow-slate-900/12 sm:absolute sm:inset-x-auto sm:right-0 sm:top-full sm:mt-2 sm:w-72"
        >
          <div className="border-b border-slate-100 bg-slate-50/75 px-4 py-3">
            <div className="flex items-center gap-3">
              <Avatar
                seed={user?.id ?? 'user'}
                name={user?.fullName || user?.email || 'U'}
                avatarUrl={user?.avatarUrl}
                size="md"
              />
              <div className="min-w-0 flex-1">
                <p className="truncate text-sm font-bold text-slate-950">
                  {user?.fullName || t('topbar.defaultAccountName')}
                </p>
                <p className="truncate text-xs text-slate-600">{user?.email}</p>
              </div>
            </div>
            {activeWorkspace && (
              <div className="mt-2.5 flex items-center justify-between gap-2 rounded-xl border border-slate-200/80 bg-white px-2.5 py-2 text-xs">
                <span className="min-w-0 truncate font-semibold text-slate-800">
                  {activeWorkspace.name}
                </span>
                <RoleBadge role={activeWorkspace.role} className="shrink-0" />
              </div>
            )}
          </div>

          <div className="p-1.5">
            <Link
              to="/workspaces"
              role="menuitem"
              onClick={menu.close}
              className="flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
            >
              <LayoutGridIcon className="size-4 text-slate-500" />
              <span>{t('topbar.allWorkspaces')}</span>
            </Link>
            <Link
              to="/my-tasks"
              role="menuitem"
              onClick={menu.close}
              className="flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
            >
              <CalendarIcon className="size-4 text-slate-500" />
              <span>{t('topbar.myTasks')}</span>
            </Link>
            {workspaceId && onCreateBoard && (
              <button
                type="button"
                role="menuitem"
                onClick={() => {
                  menu.close();
                  onCreateBoard();
                }}
                className="flex min-h-11 w-full lg:min-h-10 items-center gap-2.5 rounded-lg px-3 py-2 text-left text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
              >
                <PlusIcon className="size-4 text-slate-500" />
                <span>{t('topbar.createBoardMenu')}</span>
              </button>
            )}
            {workspaceId && onCreateBoardWithAi && (
              <button
                type="button"
                role="menuitem"
                onClick={() => {
                  menu.close();
                  onCreateBoardWithAi();
                }}
                className="flex min-h-11 w-full lg:min-h-10 items-center gap-2.5 rounded-lg px-3 py-2 text-left text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
              >
                <SparklesIcon className="size-4 text-slate-500" />
                <span>{t('topbar.createBoardWithAiMenu')}</span>
              </button>
            )}
            <Link
              to="/workspaces/new"
              role="menuitem"
              onClick={menu.close}
              className="flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
            >
              <PlusIcon className="size-4 text-slate-500" />
              <span>{t('topbar.createWorkspaceMenu')}</span>
            </Link>
            {workspaceId && (
              <Link
                to={`/workspaces/${workspaceId}/repositories`}
                role="menuitem"
                onClick={menu.close}
                className={clsx('flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2', repeated('repositories'))}
              >
                <LayoutGridIcon className="size-4 text-slate-500" />
                <span>{t('topbar.githubConnections')}</span>
              </Link>
            )}
            {canManage && (
              <Link
                to={`/workspaces/${workspaceId}/webhooks`}
                role="menuitem"
                onClick={menu.close}
                className={clsx('flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2', repeated('webhooks'))}
              >
                <MessageSquareIcon className="size-4 text-slate-500" />
                <span>{t('topBar.chatWebhooks')}</span>
              </Link>
            )}
            {canManage && (
              <Link
                to={`/workspaces/${workspaceId}/settings`}
                role="menuitem"
                onClick={menu.close}
                className={clsx('flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2', repeated('settings'))}
              >
                <SettingsIcon className="size-4 text-slate-500" />
                <span>{t('topBar.settings')}</span>
              </Link>
            )}
            {canManage && (
              <Link
                to={`/workspaces/${workspaceId}/audit-logs`}
                role="menuitem"
                onClick={menu.close}
                className={clsx('flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2', repeated('audit-logs'))}
              >
                <ClockIcon className="size-4 text-slate-500" />
                <span>{t('topBar.auditLog')}</span>
              </Link>
            )}
            <Link
              to="/account"
              role="menuitem"
              onClick={menu.close}
              className="flex min-h-11 items-center gap-2.5 lg:min-h-10 rounded-lg px-3 py-2 text-sm font-medium text-slate-700 transition hover:bg-slate-100 hover:text-slate-950 focus:bg-slate-100 focus-visible:-outline-offset-2"
            >
              <UserIcon className="size-4 text-slate-500" />
              <span>{t('topbar.account')}</span>
            </Link>
          </div>

          <div className="border-t border-slate-100 p-1.5">
            <button
              type="button"
              role="menuitem"
              data-leaves-page
              onClick={() => {
                menu.close();
                onSignOut();
              }}
              className="flex min-h-11 w-full lg:min-h-10 items-center gap-2.5 rounded-lg px-3 py-2 text-left text-sm font-medium text-rose-700 transition hover:bg-rose-50 focus:bg-rose-50 focus-visible:-outline-offset-2"
            >
              <LogOutIcon className="size-4 text-rose-600" />
              <span>{t('topbar.signOut')}</span>
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
