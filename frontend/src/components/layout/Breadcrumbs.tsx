import clsx from 'clsx';
import { Link, useLocation } from 'react-router-dom';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import type { WorkspaceSummary } from '../../types/board';
import { ChevronRightIcon } from '../common/Icons';

const workspacePages: Record<string, MessageKey> = {
  members: 'shell.members',
  repositories: 'shell.repositories',
  settings: 'workspaceSettings.navSettings',
  'audit-logs': 'workspaceSettings.navAudit',
  webhooks: 'shell.webhooks',
  new: 'wsCreate.submit',
};
const boardPages: Record<string, MessageKey> = {
  overview: 'subnav.overview',
  backlog: 'subnav.backlog',
  sprint: 'subnav.sprint',
  reports: 'subnav.reports',
  automation: 'subnav.automation',
  'ci-analysis': 'subnav.ci-analysis',
};
const boardViews: Record<string, MessageKey> = {
  kanban: 'subnav.kanban',
  list: 'subnav.list',
  timeline: 'subnav.timeline',
  calendar: 'subnav.calendar',
};

interface Crumb {
  label: string;
  to?: string;
}

/** Where the current page sits. An open board shows its workspace and its own name. */
export function Breadcrumbs({ workspace, boardName }: { workspace: WorkspaceSummary | null; boardName?: string }) {
  const { t } = useI18n();
  const { pathname, search } = useLocation();
  const [area, first, second] = pathname.toLowerCase().split('/').filter(Boolean);

  const crumbs: Crumb[] = [];
  if (area === 'my-tasks') crumbs.push({ label: t('shell.myTasks') });
  else if (area === 'notifications') crumbs.push({ label: t('notification.title') });
  else if (area === 'account') crumbs.push({ label: t('topbar.account') });
  else if (area === 'boards') {
    const page = second ? boardPages[second] : boardName ? boardViews[new URLSearchParams(search).get('view') ?? 'kanban'] ?? 'subnav.kanban' : undefined;
    if (boardName && workspace) crumbs.push({ label: workspace.name });
    crumbs.push({ label: boardName ?? t('shell.boards'), to: page ? `/boards/${pathname.split('/')[2]}` : undefined });
    if (page) crumbs.push({ label: t(page) });
  } else if (area === 'workspaces') {
    const page = workspacePages[second ?? first ?? ''];
    crumbs.push({ label: t('topbar.workspace'), to: page ? '/workspaces' : undefined });
    if (workspace) crumbs.push({ label: workspace.name, to: `/boards?workspace=${encodeURIComponent(workspace.id)}` });
    if (page) crumbs.push({ label: t(page) });
  }
  if (crumbs.length === 0) return null;

  return (
    <nav aria-label={t('shell.breadcrumb')} className="min-w-0 flex-1">
      <ol className="flex min-w-0 items-center gap-1.5 text-xs sm:gap-2 sm:text-sm">
        {crumbs.map((crumb, index) => {
          const last = index === crumbs.length - 1;
          // Up to small desktops only the last two levels fit beside the search.
          const early = index < crumbs.length - 2;
          return (
            <li key={index} className={clsx('min-w-0 items-center gap-1.5 sm:gap-2', early ? 'hidden xl:flex' : 'flex', !last && 'max-w-[45%]')}>
              {index > 0 && <ChevronRightIcon className={clsx('size-3 shrink-0 text-[var(--df-ink-muted)]', index === crumbs.length - 2 && 'max-xl:hidden')} />}
              {crumb.to && !last
                ? <Link to={crumb.to} className="truncate rounded-sm py-1 font-semibold text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]">{crumb.label}</Link>
                : <span aria-current={last ? 'page' : undefined} className={clsx('truncate', last ? 'font-extrabold' : 'font-semibold text-[var(--df-ink-muted)]')}>{crumb.label}</span>}
            </li>
          );
        })}
      </ol>
    </nav>
  );
}
