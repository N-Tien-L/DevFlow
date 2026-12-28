import { useI18n } from '../../i18n/I18nProvider';
import { createPortal } from 'react-dom';
import { BoardProgressSlot } from './boardProgressSlot';
import { useCallback, useMemo, useEffect, useId, useRef, useState, type ReactNode } from 'react';
import { Link, NavLink, useLocation, useParams } from 'react-router-dom';
import { useAuth } from '../../auth/AuthProvider';
import { createWorkspaceLoader, WorkspaceDeniedContext, WorkspaceListContext } from './workspaceList';
import type { WorkspaceSummary } from '../../types/board';
import {
  BellIcon,
  BrandMark,
  CheckSquareIcon,
  GitBranchIcon,
  HistoryIcon,
  KanbanIcon,
  LayoutGridIcon,
  LinkIcon,
  MenuIcon,
  SettingsIcon,
  UserIcon,
  UsersIcon,
  XIcon,
} from '../common/Icons';
import { LocaleToggle } from '../common/LocaleToggle';
import { ThemeToggle } from '../common/ThemeToggle';
import { NotificationBell } from '../notification/NotificationBell';
import { GlobalSearch } from '../search/GlobalSearch';
import { useNotificationSync } from '../../hooks/useNotificationSync';
import { BoardSubNav } from '../board/BoardSubNav';
import { AccountMenu } from './AccountMenu';
import { BoardMenu } from './BoardMenu';
import { Breadcrumbs } from './Breadcrumbs';
import { isPlainLeftClick } from './plainClick';
import { openBoardOf, ShellSlotsContext, type PageAccount, type ShellSlots } from './shellSlots';
import { WorkspaceMenu } from './WorkspaceMenu';
import './workspace.css';
import { isFeatureAvailable } from '../../config/features';

const FOCUS_TIMEOUT_MS = 4000;

interface PendingHeadingFocus {
  pathname: string;
  search: string;
  requestedAt: number;
}

interface WorkspaceContextState {
  workspaceId: string;
  sessionKey: string;
  workspace: WorkspaceSummary;
  workspaces: WorkspaceSummary[];
}

let pendingHeadingFocus: PendingHeadingFocus | null = null;

function normalizeRole(role: string | null | undefined): 'OWNER' | 'ADMIN' | 'MEMBER' | null {
  const normalized = role?.trim().toUpperCase();
  if (normalized === 'OWNER' || normalized === 'ADMIN' || normalized === 'MEMBER') {
    return normalized;
  }
  return null;
}

function isManagerRole(role: string | null | undefined): boolean {
  const normalized = normalizeRole(role);
  return normalized === 'OWNER' || normalized === 'ADMIN';
}

function focusHeadingElement(heading: HTMLHeadingElement): void {
  if (!heading.hasAttribute('tabindex')) {
    heading.setAttribute('tabindex', '-1');
  }
  heading.focus();
}

function Navigation({
  navLabel,
  activeWorkspaceId,
  activeWorkspace,
  workspaces,
  page,
  onAction,
  onNavigate,
  onCancel,
  onRequestHeadingFocus,
  progressRef,
}: {
  navLabel: string;
  activeWorkspaceId: string | null;
  activeWorkspace: WorkspaceSummary | null;
  workspaces: WorkspaceSummary[];
  page: PageAccount | null;
  onAction?: (run: () => void) => void;
  onNavigate?: () => void;
  onCancel?: () => void;
  onRequestHeadingFocus: (target: { pathname: string; search: string }) => void;
  progressRef?: (node: HTMLDivElement | null) => void;
}) {
  const { t } = useI18n();
  const { boardId } = useParams();
  const { pathname } = useLocation();
  const tab = pathname.split('/')[3]?.toLowerCase();
  const boardTab = tab === 'reports' || tab === 'backlog' || tab === 'automation' ? tab : 'kanban';
  const canManageWorkspace = isManagerRole(activeWorkspace?.role);
  const boardsHref = activeWorkspaceId ? `/boards?workspace=${encodeURIComponent(activeWorkspaceId)}` : '/boards';

  return (
    <div
      className="df-navigation"
      onClickCapture={(event) => {
        if (event.defaultPrevented || !isPlainLeftClick(event)) return;
        if (!(event.target instanceof Element)) return;
        const anchor = event.target.closest('a');
        if (!anchor || !event.currentTarget.contains(anchor)) return;
        if (anchor.hasAttribute('download')) return;
        if (anchor.target && anchor.target !== '_self') return;
        const rawHref = anchor.getAttribute('href');
        if (!rawHref) return;
        try {
          const url = new URL(rawHref, window.location.origin);
          if (url.origin !== window.location.origin) return;
          onNavigate?.();
          onRequestHeadingFocus({ pathname: url.pathname, search: url.search });
        } catch {
          onNavigate?.();
          // Ignore malformed URLs and skip focus handoff.
        }
      }}
    >
      <div className="df-brand">
        <Link to="/workspaces" className="df-wordmark"><BrandMark size="sm" />DevFlow</Link>
        {onCancel && <button type="button" aria-label={t('shell.closeNav')} className="df-icon-button" onClick={onCancel}><XIcon /></button>}
      </div>
      <nav className="df-links" aria-label={navLabel}>
        {activeWorkspaceId && activeWorkspace && <WorkspaceMenu workspaces={workspaces} active={activeWorkspace} onChange={page?.onWorkspaceChange} />}
        {page?.activeWorkspace && <BoardMenu key={page.workspaceId} page={page} onAction={onAction} />}
        <p className="df-caption">{t('shell.groupWork')}</p>
        <NavLink to="/workspaces" end><LayoutGridIcon /><span className="truncate">{t('topbar.workspace')}</span></NavLink>
        <NavLink to="/my-tasks"><CheckSquareIcon /><span className="truncate">{t('shell.myTasks')}</span></NavLink>
        <NavLink to="/notifications"><BellIcon /><span className="truncate">{t('notification.title')}</span></NavLink>
        {!boardId && <NavLink to={boardsHref}><KanbanIcon /><span className="truncate">{t('shell.boards')}</span></NavLink>}
        {activeWorkspaceId && (
          <>
            <p className="df-caption">{t('shell.groupWorkspace')}</p>
            <NavLink to={`/workspaces/${activeWorkspaceId}/members`}><UsersIcon /><span className="truncate">{t('shell.members')}</span></NavLink>
            <NavLink to={`/workspaces/${activeWorkspaceId}/repositories`}><GitBranchIcon /><span className="truncate">{t('shell.repositories')}</span></NavLink>
            {canManageWorkspace && (
              <>
                <NavLink to={`/workspaces/${activeWorkspaceId}/webhooks`}><LinkIcon /><span className="truncate">{t('shell.webhooks')}</span></NavLink>
                {isFeatureAvailable('auditLog') && <NavLink to={`/workspaces/${activeWorkspaceId}/audit-logs`}><HistoryIcon /><span className="truncate">{t('workspaceSettings.navAudit')}</span></NavLink>}
                <NavLink to={`/workspaces/${activeWorkspaceId}/settings`}><SettingsIcon /><span className="truncate">{t('workspaceSettings.navSettings')}</span></NavLink>
              </>
            )}
          </>
        )}
      </nav>
      {boardId && <><p className="df-caption">{t('shell.boards')}</p><BoardSubNav boardId={boardId} activeTab={boardTab} /></>}
      <div className="df-foot">
        <div ref={progressRef} />
        <NavLink className="df-profile" to="/account"><UserIcon /><span className="truncate">{t('topbar.account')}</span></NavLink>
      </div>
    </div>
  );
}

export function WorkspaceShell({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const { workspaceId } = useParams();
  const { pathname, search } = useLocation();
  const { user, sessionGeneration, request, signOut } = useAuth();
  useNotificationSync();
  const [slot, setSlot] = useState<HTMLDivElement | null>(null);
  const [crumbs, setCrumbs] = useState<HTMLDivElement | null>(null);
  const [pageAccount, setPageAccount] = useState<PageAccount | null>(null);
  const slots = useMemo<ShellSlots>(() => ({ crumbs, setPageAccount }), [crumbs]);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const [workspaceState, setWorkspaceState] = useState<WorkspaceContextState | null>(null);
  const menu = useRef<HTMLDialogElement>(null);
  const menuTriggerRef = useRef<HTMLButtonElement>(null);
  const contentRef = useRef<HTMLDivElement>(null);
  const closeModeRef = useRef<'cancel' | 'navigate' | null>(null);
  const drawerId = useId();

  const queryWorkspaceId = new URLSearchParams(search).get('workspace')?.trim() || null;
  const candidate = workspaceId ?? (pathname === '/boards' ? queryWorkspaceId : null);
  const activeWorkspaceId = candidate && /^[a-z0-9_-]+$/i.test(candidate) ? candidate : null;
  const userId = user?.id ?? null;
  const sessionKey = `${userId ?? ''}:${sessionGeneration}`;

  const listWorkspaces = useMemo(createWorkspaceLoader, [sessionKey, pathname, activeWorkspaceId, request]);

  const denied = useRef<typeof listWorkspaces | null>(null);
  const revoke = useCallback(() => {
    denied.current = listWorkspaces;
    setWorkspaceState(null);
  }, [listWorkspaces]);

  const currentState =
    activeWorkspaceId &&
    userId &&
    workspaceState &&
    workspaceState.workspaceId === activeWorkspaceId &&
    workspaceState.sessionKey === sessionKey
      ? workspaceState
      : null;
  const currentWorkspace = currentState?.workspace ?? null;
  // A board route does not name its workspace; the page tells which one it is.
  const navigation = pageAccount?.activeWorkspace
    ? { activeWorkspaceId: pageAccount.workspaceId, activeWorkspace: pageAccount.activeWorkspace, workspaces: pageAccount.workspaces, page: pageAccount }
    : { activeWorkspaceId, activeWorkspace: currentWorkspace, workspaces: currentState?.workspaces ?? [], page: pageAccount };

  const scheduleDestinationHeadingFocus = useCallback(() => {
    const target = pendingHeadingFocus;
    if (!target) return undefined;

    if (Date.now() - target.requestedAt > FOCUS_TIMEOUT_MS) {
      pendingHeadingFocus = null;
      return undefined;
    }

    if (target.pathname !== pathname || target.search !== search) {
      return undefined;
    }

    const content = contentRef.current;
    if (!content) return undefined;

    const tryFocus = () => {
      if (!pendingHeadingFocus || pendingHeadingFocus.pathname !== pathname || pendingHeadingFocus.search !== search) {
        return true;
      }
      const heading = content.querySelector<HTMLHeadingElement>('h1');
      if (!heading) return false;
      pendingHeadingFocus = null;
      focusHeadingElement(heading);
      return true;
    };

    if (tryFocus()) return undefined;

    const observer = new MutationObserver(() => {
      if (tryFocus()) {
        observer.disconnect();
        window.clearTimeout(timer);
      }
    });
    observer.observe(content, { childList: true, subtree: true });
    const timer = window.setTimeout(() => {
      observer.disconnect();
      if (pendingHeadingFocus && pendingHeadingFocus.requestedAt === target.requestedAt) {
        pendingHeadingFocus = null;
      }
    }, FOCUS_TIMEOUT_MS);

    return () => {
      observer.disconnect();
      window.clearTimeout(timer);
    };
  }, [pathname, search]);

  useEffect(() => scheduleDestinationHeadingFocus(), [scheduleDestinationHeadingFocus]);

  useEffect(() => {
    if (!activeWorkspaceId || !userId) {
      return undefined;
    }

    let active = true;
    const controller = new AbortController();

    listWorkspaces(request, controller.signal)
      .then((workspaces) => {
        if (!active || controller.signal.aborted || denied.current === listWorkspaces) return;
        const matched = Array.isArray(workspaces)
          ? workspaces.find((item) => item.id === activeWorkspaceId) ?? null
          : null;
        setWorkspaceState(
          matched
            ? { workspaceId: activeWorkspaceId, sessionKey, workspace: matched, workspaces }
            : null,
        );
      })
      .catch(() => {
        if (!active || controller.signal.aborted || denied.current === listWorkspaces) return;
        setWorkspaceState(null);
      });

    return () => {
      active = false;
      controller.abort();
    };
  }, [activeWorkspaceId, listWorkspaces, request, sessionKey, userId]);

  const handleRequestHeadingFocus = useCallback((target: { pathname: string; search: string }) => {
    pendingHeadingFocus = {
      pathname: target.pathname,
      search: target.search,
      requestedAt: Date.now(),
    };
    if (target.pathname === pathname && target.search === search) {
      scheduleDestinationHeadingFocus();
    }
  }, [pathname, scheduleDestinationHeadingFocus, search]);

  const openDrawer = useCallback(() => {
    const dialog = menu.current;
    if (!dialog) return;
    closeModeRef.current = null;
    if (!dialog.open) {
      dialog.showModal();
    }
    setDrawerOpen(true);
  }, []);

  const closeDrawer = useCallback((mode: 'cancel' | 'navigate') => {
    const dialog = menu.current;
    closeModeRef.current = mode;
    setDrawerOpen(false);
    if (dialog?.open) {
      dialog.close();
    } else if (mode === 'cancel') {
      closeModeRef.current = null;
      menuTriggerRef.current?.focus();
    }
  }, []);

  const runAfterDrawer = useCallback((run: () => void) => {
    closeDrawer('navigate');
    menuTriggerRef.current?.focus();
    run();
  }, [closeDrawer]);

  const drawerNavLabel = t('shell.mobileNav');

  return (
    <div className="df-shell">
      <button type="button" className="df-skip" onClick={() => contentRef.current?.focus()}>{t('shell.skipToContent')}</button>
      <aside className="df-rail">
        <Navigation
          navLabel={t('shell.mainNav')}
          {...navigation}
          onRequestHeadingFocus={handleRequestHeadingFocus}
          progressRef={setSlot}
        />
      </aside>
      <header className="df-utilities">
        <button
          ref={menuTriggerRef}
          type="button"
          className="df-menu df-icon-button"
          aria-label={t('shell.openNav')}
          aria-haspopup="dialog"
          aria-controls={drawerId}
          aria-expanded={drawerOpen}
          onClick={openDrawer}
        >
          <MenuIcon className="size-5" />
        </button>
        <Link to="/workspaces" className="df-wordmark"><BrandMark size="sm" /><span className="max-[359px]:sr-only">DevFlow</span></Link>
        <div className="df-crumbs" ref={setCrumbs}>
          <Breadcrumbs
            workspace={pageAccount?.activeWorkspace ?? currentWorkspace}
            boardName={pageAccount ? openBoardOf(pageAccount)?.name : undefined}
          />
        </div>
        <div className="df-actions">
          <GlobalSearch />
          <NotificationBell />
          <AccountMenu
            user={user}
            onSignOut={signOut}
            {...(pageAccount ?? { workspaceId: activeWorkspaceId ?? '', activeWorkspace: currentWorkspace })}
          />
        </div>
        <div className="df-prefs">
          <LocaleToggle />
          <ThemeToggle />
        </div>
      </header>
      {createPortal(
        <dialog
          id={drawerId}
          className="df-menu-dialog devflow-dialog"
          ref={menu}
          aria-label={t('shell.nav')}
          onClick={(event) => {
            if (event.target === menu.current) {
              closeDrawer('cancel');
            }
          }}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              event.preventDefault();
              closeDrawer('cancel');
            }
          }}
          onCancel={(event) => {
            event.preventDefault();
            closeDrawer('cancel');
          }}
          onClose={() => {
            const mode = closeModeRef.current ?? 'cancel';
            closeModeRef.current = null;
            setDrawerOpen(false);
            if (mode === 'cancel') {
              menuTriggerRef.current?.focus();
            }
          }}
        >
          <Navigation
            navLabel={drawerNavLabel}
            {...navigation}
            onAction={runAfterDrawer}
            onNavigate={() => closeDrawer('navigate')}
            onCancel={() => closeDrawer('cancel')}
            onRequestHeadingFocus={handleRequestHeadingFocus}
          />
        </dialog>,
        document.body,
      )}
      <div className="df-content" ref={contentRef} tabIndex={-1}>
        <WorkspaceListContext.Provider value={listWorkspaces}>
          <WorkspaceDeniedContext.Provider value={revoke}>
            <BoardProgressSlot.Provider value={slot}>
              <ShellSlotsContext.Provider value={slots}>{children}</ShellSlotsContext.Provider>
            </BoardProgressSlot.Provider>
          </WorkspaceDeniedContext.Provider>
        </WorkspaceListContext.Provider>
      </div>
    </div>
  );
}
