import type { PropsWithChildren, ReactNode } from 'react';
import clsx from 'clsx';
import { GitBranchIcon, HistoryIcon, SettingsIcon, UserIcon } from '../common/Icons';

const sectionIcons = {
  settings: SettingsIcon,
  audit: HistoryIcon,
  repositories: GitBranchIcon,
  webhooks: GitBranchIcon,
  account: UserIcon,
};

interface SettingsPageProps {
  section?: keyof typeof sectionIcons;
  title: string;
  description?: ReactNode;
  action?: ReactNode;
  compact?: boolean;
}

export function SettingsPage({
  section,
  title,
  description,
  action,
  compact,
  children,
}: PropsWithChildren<SettingsPageProps>) {
  const Icon = section && sectionIcons[section];
  return (
    <main className={clsx('mx-auto w-full min-w-0 px-4 py-6 sm:px-7 sm:py-8', compact ? 'max-w-3xl' : section === 'settings' ? 'max-w-4xl' : 'max-w-6xl')}>
      <header className="mb-6 flex flex-wrap items-start justify-between gap-3 border-b border-[var(--df-border)] pb-5">
        <div className="min-w-0 flex-1 basis-60 [overflow-wrap:anywhere]">
          <div className="flex items-center gap-3">
            {Icon && (
              <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-[var(--df-brand)]/10 text-[var(--df-brand)]">
                <Icon className="size-5" aria-hidden="true" />
              </span>
            )}
            <h1 className="text-2xl font-extrabold tracking-tight text-[var(--df-ink)] sm:text-3xl">{title}</h1>
          </div>
          {description && (
            <div className="mt-2 max-w-2xl text-sm leading-6 text-[var(--df-ink-secondary)]">{description}</div>
          )}
        </div>
        {action && <div className="max-w-full">{action}</div>}
      </header>
      {children}
    </main>
  );
}
