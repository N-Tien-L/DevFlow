import type { PropsWithChildren, ReactNode } from 'react';
import clsx from 'clsx';

interface SettingsPageProps {
  title: string;
  description?: ReactNode;
  action?: ReactNode;
  compact?: boolean;
}

export function SettingsPage({
  title,
  description,
  action,
  compact,
  children,
}: PropsWithChildren<SettingsPageProps>) {
  return (
    <main className={clsx('mx-auto w-full min-w-0 px-4 py-6 sm:px-7 sm:py-8', compact ? 'max-w-3xl' : 'max-w-6xl')}>
      <header className="mb-6 flex flex-wrap items-start justify-between gap-3 border-b border-[var(--df-border)] pb-5">
        <div className="min-w-0">
          <h1 className="text-2xl font-extrabold tracking-tight text-[var(--df-ink)] sm:text-3xl">{title}</h1>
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
