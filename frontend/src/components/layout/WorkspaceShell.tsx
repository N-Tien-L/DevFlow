import { useI18n } from '../../i18n/I18nProvider';
import { createPortal } from 'react-dom';
import { BoardProgressSlot } from './boardProgressSlot';
import { useRef, useState, type ReactNode } from 'react';
import { Link, NavLink, useLocation, useParams } from 'react-router-dom';
import { useAuth } from '../../auth/AuthProvider';
import { BrandMark, CheckSquareIcon, GitBranchIcon, KanbanIcon, LayoutGridIcon, SettingsIcon, UserIcon, XIcon } from '../common/Icons';
import { Avatar } from '../common/UiPrimitives';
import { ThemeToggle } from '../common/ThemeToggle';
import { GlobalSearch } from '../search/GlobalSearch';
import { BoardSubNav } from '../board/BoardSubNav';
import './workspace.css';

function Navigation({ close, progressRef }: { close?: () => void; progressRef?: (node: HTMLDivElement | null) => void }) {
  const { t } = useI18n();
  const { boardId, workspaceId } = useParams();
  const { pathname } = useLocation();
  const { user } = useAuth();
  const tab = pathname.split('/')[3]?.toLowerCase();
  const boardTab = tab === 'reports' || tab === 'backlog' || tab === 'automation' ? tab : 'kanban';
  return (
    <div className="df-navigation" onClick={(event) => {
      if (event.target instanceof Element && event.target.closest('a')) close?.();
    }}>
      <div className="flex items-center justify-between">
        <Link to="/workspaces" className="df-wordmark"><BrandMark />DevFlow</Link>
        {close && <button type="button" aria-label={t('shell.closeNav')} className="p-2" onClick={close}><XIcon /></button>}
      </div>
      <nav className="df-links" aria-label={t('shell.mainNav')}>
        <NavLink to="/workspaces" end><LayoutGridIcon />Workspace</NavLink>
        <NavLink to="/my-tasks"><CheckSquareIcon />{t('shell.myTasks')}</NavLink>
        {!boardId && <NavLink to="/boards"><KanbanIcon />{t('shell.boards')}</NavLink>}
        {workspaceId && <>
          <NavLink to={`/workspaces/${workspaceId}/members`}><UserIcon />{t('shell.members')}</NavLink>
          <NavLink to={`/workspaces/${workspaceId}/repositories`}><GitBranchIcon />{t('shell.repositories')}</NavLink>
        </>}
      </nav>
      {boardId && <><p className="df-caption">{t('shell.boards')}</p><BoardSubNav boardId={boardId} activeTab={boardTab} /></>}
      <div className="df-foot">
        <div ref={progressRef} />
        {user && <NavLink className="df-profile" to="/account">
          <Avatar seed={user.id} name={user.fullName || user.email} avatarUrl={user.avatarUrl} size="md" />
          <span className="min-w-0 flex-1"><strong className="block truncate">{user.fullName || user.email}</strong><span className="text-xs">{t('topbar.account')}</span></span>
          <SettingsIcon />
        </NavLink>}
      </div>
    </div>
  );
}

export function WorkspaceShell({ children }: { children: ReactNode }) {
  const { t } = useI18n();
  const [slot, setSlot] = useState<HTMLDivElement | null>(null);
  const menu = useRef<HTMLDialogElement>(null);
  return (
    <div className="df-shell">
      <aside className="df-rail"><Navigation progressRef={setSlot} /></aside>
      <header className="df-utilities">
        <button type="button" className="df-menu" aria-label={t('shell.openNav')} aria-haspopup="dialog" onClick={() => menu.current?.showModal()}>
          <svg width="20" height="20" viewBox="0 0 24 24" stroke="currentColor" strokeWidth="2" aria-hidden="true"><path d="M3 6h18M3 12h18M3 18h18" /></svg>
        </button>
        <Link to="/workspaces" className="df-wordmark"><BrandMark size="sm" />DevFlow</Link>
        <GlobalSearch />
        <ThemeToggle />
      </header>
      {createPortal(<dialog className="df-menu-dialog devflow-dialog" ref={menu} aria-label={t('shell.nav')} onClick={(event) => {
        if (event.target === menu.current) menu.current?.close();
      }}>
        <Navigation close={() => menu.current?.close()} />
      </dialog>, document.body)}
      <div className="df-content"><BoardProgressSlot.Provider value={slot}>{children}</BoardProgressSlot.Provider></div>
    </div>
  );
}
