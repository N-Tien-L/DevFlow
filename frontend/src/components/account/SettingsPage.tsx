import type { PropsWithChildren, ReactNode } from 'react';
import clsx from 'clsx';
import { BellIcon, BuildingIcon, GitBranchIcon, HistoryIcon, LinkIcon, SettingsIcon, UserIcon, UsersIcon } from '../common/Icons';

const sectionIcons = {
  settings: SettingsIcon,
  audit: HistoryIcon,
  repositories: GitBranchIcon,
  webhooks: LinkIcon,
  members: UsersIcon,
  account: UserIcon,
  workspaces: BuildingIcon,
  notifications: BellIcon,
};

interface SettingsPageProps {
  section?: keyof typeof sectionIcons;
  title: string;
  description?: ReactNode;
  action?: ReactNode;
  /** Shown next to the title, e.g. a count. */
  badge?: ReactNode;
  /** A back link above the heading. */
  back?: ReactNode;
  compact?: boolean;
}

export function SettingsPage({
  section,
  title,
  description,
  action,
  badge,
  back,
  compact,
  children,
}: PropsWithChildren<SettingsPageProps>) {
  const Icon = section && sectionIcons[section];
  return (
    <main className={clsx('mx-auto w-full min-w-0 px-3 py-5 sm:px-6 sm:py-7 lg:pb-20', compact ? 'max-w-3xl' : section === 'settings' ? 'max-w-4xl' : 'max-w-6xl')}>
      {back && <div className="mb-4">{back}</div>}
      <header className="mb-6 flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
        <div className="flex min-w-0 items-start gap-3.5 [overflow-wrap:anywhere]">
          {Icon && (
            <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-[var(--df-tint)] text-[var(--df-on-tint)] ring-1 ring-inset ring-[color-mix(in_srgb,var(--df-brand)_15%,transparent)]">
              <Icon className="size-5" aria-hidden="true" />
            </span>
          )}
          <div className="min-w-0 space-y-1">
            <div className="flex flex-wrap items-center gap-2.5">
              <h1 className="text-2xl leading-tight font-bold tracking-tight text-[var(--df-ink)] sm:text-[1.75rem]">{title}</h1>
              {badge}
            </div>
            {description && (
              <div className="max-w-[58ch] text-sm leading-relaxed text-[var(--df-ink-muted)]">{description}</div>
            )}
          </div>
        </div>
        {action && <div className="max-w-full shrink-0">{action}</div>}
      </header>
      {children}
    </main>
  );
}
