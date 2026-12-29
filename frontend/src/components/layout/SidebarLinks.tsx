import { Link, useLocation } from 'react-router-dom';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import {
  BarChartIcon, BellIcon, CalendarIcon, GanttChartIcon, GitBranchIcon, GitPullRequestIcon, HistoryIcon, KanbanIcon,
  LayersIcon, LayoutGridIcon, LinkIcon, ListIcon, SettingsIcon, TimerIcon, UsersIcon, ZapIcon,
} from '../common/Icons';
import { DashboardIcon } from '../overview/OverviewIcons';

interface SidebarLinksProps {
  boardId?: string;
  workspaceId: string | null;
  canManageWorkspace: boolean;
}

interface Entry {
  label: MessageKey;
  icon: typeof KanbanIcon;
  to: string;
  active: boolean;
}

/** The pages of a workspace that the sidebar lists. The account menu offers the others. */
export function workspacePagesInSidebar(boardId: string | undefined, workspaceId: string | null, canManageWorkspace: boolean): string[] {
  if (!workspaceId) return [];
  // A board keeps to one entry, as the prototype does. Without a board the pages behind it are listed.
  if (boardId) return [canManageWorkspace ? 'settings' : 'members'];
  return ['members', 'repositories', ...(canManageWorkspace ? ['webhooks', 'audit-logs', 'settings'] : [])];
}

/** The groups of the prototype, with the pages that exist. */
export function SidebarLinks({ boardId, workspaceId, canManageWorkspace }: SidebarLinksProps) {
  const { t } = useI18n();
  const { pathname, search } = useLocation();
  const [area, , section] = pathname.toLowerCase().split('/').filter(Boolean);
  const onBoard = area === 'boards';
  const view = new URLSearchParams(search).get('view');
  const openView = onBoard && !section ? (view === 'list' || view === 'timeline' || view === 'calendar' ? view : 'kanban') : null;

  // Without an open board the views lead to the board that the workspace opens first.
  const viewHref = (name: 'kanban' | 'list' | 'timeline' | 'calendar') => {
    const params = new URLSearchParams(!boardId && workspaceId ? { workspace: workspaceId } : undefined);
    if (name !== 'kanban') params.set('view', name);
    const query = params.toString();
    return `/boards${boardId ? `/${boardId}` : ''}${query ? `?${query}` : ''}`;
  };
  const boardView = (name: 'kanban' | 'list' | 'timeline' | 'calendar', icon: typeof KanbanIcon): Entry => (
    { label: `subnav.${name}`, icon, to: viewHref(name), active: openView === name });
  const boardPage = (name: 'overview' | 'backlog' | 'sprint' | 'reports' | 'automation' | 'ci-analysis', icon: typeof KanbanIcon): Entry[] => (
    boardId ? [{ label: `subnav.${name}`, icon, to: `/boards/${boardId}/${name}`, active: onBoard && section === name }] : []);
  const workspacePage = (name: string, label: MessageKey, icon: typeof KanbanIcon): Entry => (
    { label, icon, to: `/workspaces/${workspaceId}/${name}`, active: area === 'workspaces' && section === name });

  const listed = workspacePagesInSidebar(boardId, workspaceId, canManageWorkspace);
  const workspacePages: Entry[] = boardId ? [] : [
    workspacePage('members', 'shell.members', UsersIcon),
    workspacePage('repositories', 'shell.repositories', GitBranchIcon),
    workspacePage('webhooks', 'shell.webhooks', LinkIcon),
    workspacePage('audit-logs', 'workspaceSettings.navAudit', HistoryIcon),
    workspacePage('settings', 'workspaceSettings.navSettings', SettingsIcon),
  ].filter((entry) => listed.some((name) => entry.to.endsWith(`/${name}`)));

  const groups: { label: MessageKey; entries: Entry[] }[] = [
    {
      label: 'shell.groupWork',
      entries: [
        ...boardPage('overview', DashboardIcon),
        // With a workspace the menu above holds this link.
        ...(workspaceId ? [] : [{ label: 'topbar.workspace', icon: LayoutGridIcon, to: '/workspaces', active: pathname === '/workspaces' } satisfies Entry]),
        { label: 'shell.myTasks', icon: ListIcon, to: '/my-tasks', active: area === 'my-tasks' },
        boardView('kanban', KanbanIcon),
        boardView('list', ListIcon),
        ...boardPage('backlog', LayersIcon),
      ],
    },
    { label: 'shell.groupPlanning', entries: [boardView('timeline', GanttChartIcon), boardView('calendar', CalendarIcon), ...boardPage('sprint', TimerIcon), ...boardPage('reports', BarChartIcon)] },
    {
      label: 'shell.groupOperations',
      entries: [
        ...boardPage('automation', ZapIcon),
        ...boardPage('ci-analysis', GitPullRequestIcon),
        { label: 'notification.title', icon: BellIcon, to: '/notifications', active: area === 'notifications' },
        ...(boardId ? listed.map((name) => workspacePage(name, 'shell.settings', SettingsIcon)) : []),
      ],
    },
    { label: 'shell.settings', entries: workspacePages },
  ];

  return groups.filter((group) => group.entries.length > 0).map((group) => (
    <div key={group.label} role="group" aria-label={t(group.label)} className="df-group">
      <p className="df-caption" aria-hidden="true">{t(group.label)}</p>
      {group.entries.map(({ label, icon: Icon, to, active }) => (
        <Link key={label} to={to} aria-current={active ? 'page' : undefined}><Icon /><span className="truncate">{t(label)}</span></Link>
      ))}
    </div>
  ));
}
