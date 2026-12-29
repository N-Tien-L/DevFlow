import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { workspaceRoleLabel } from '../../auth/workspaceRole';
import { useMenu } from '../../hooks/useMenu';
import { useI18n } from '../../i18n/I18nProvider';
import { isPlainLeftClick } from './plainClick';
import type { WorkspaceSummary } from '../../types/board';
import { BuildingIcon, CheckIcon, ChevronDownIcon, LayoutGridIcon } from '../common/Icons';

/** The current workspace at the top of the sidebar, with a menu to move to another one. */
export function WorkspaceMenu({ workspaces, active, onChange }: {
  workspaces: WorkspaceSummary[];
  active: WorkspaceSummary;
  /** Set while a board page is open: it clears the old board before it moves. */
  onChange?(workspaceId: string): void;
}) {
  const { t } = useI18n();
  const menu = useMenu();
  const itemClass = 'flex min-h-11 items-center gap-2.5 rounded-lg px-2.5 text-sm font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2 lg:min-h-10';
  return (
    <div className="relative" onKeyDown={menu.onKeyDown}>
      <button
        ref={menu.triggerRef}
        type="button"
        onClick={menu.toggle}
        aria-haspopup="menu"
        aria-expanded={menu.open}
        className="flex min-h-12 w-full items-center gap-2.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2 py-1.5 text-left shadow-sm hover:bg-[var(--df-surface-subtle)]"
      >
        <span className="grid size-8 shrink-0 place-items-center rounded-md bg-[var(--df-tint)] text-[var(--df-on-tint)]">
          <BuildingIcon />
        </span>
        <span className="min-w-0 flex-1 leading-tight">
          <span className="block truncate text-[11px] font-medium text-[var(--df-ink-muted)]">
            {t('topbar.workspace')} · {workspaceRoleLabel(active.role, t)}
          </span>
          <strong className="block truncate text-sm font-bold text-[var(--df-ink)]">{active.name}</strong>
        </span>
        <ChevronDownIcon className={clsx('size-3.5 shrink-0 text-[var(--df-ink-muted)]', menu.open && 'rotate-180')} />
      </button>
      {menu.open && (
        <div
          ref={menu.menuRef}
          role="menu"
          aria-label={t('shell.switchWorkspace')}
          className="devflow-scroll absolute inset-x-0 top-full z-10 mt-1.5 max-h-72 overflow-y-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-1 shadow-xl shadow-slate-900/12"
        >
          {workspaces.map((workspace) => (
            <Link
              key={workspace.id}
              role="menuitem"
              to={`/boards?workspace=${encodeURIComponent(workspace.id)}`}
              onClick={(event) => {
                menu.close();
                if (!onChange || !isPlainLeftClick(event)) return;
                event.preventDefault();
                if (workspace.id !== active.id) onChange(workspace.id);
              }}
              className={itemClass}
            >
              <span className="min-w-0 flex-1 truncate">{workspace.name}</span>
              {workspace.id === active.id && (
                <>
                  <CheckIcon className="shrink-0 text-[var(--df-brand)]" />
                  <span className="sr-only">{t('shell.currentWorkspace')}</span>
                </>
              )}
            </Link>
          ))}
          <Link
            role="menuitem"
            to="/workspaces"
            onClick={menu.close}
            className={clsx(itemClass, 'mt-1 border-t border-[var(--df-border)]')}
          >
            <LayoutGridIcon className="shrink-0" />
            <span className="min-w-0 flex-1 truncate">{t('topbar.allWorkspaces')}</span>
          </Link>
        </div>
      )}
    </div>
  );
}
