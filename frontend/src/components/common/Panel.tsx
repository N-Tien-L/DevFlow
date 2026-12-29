import type { PropsWithChildren, ReactNode } from 'react';
import clsx from 'clsx';

interface PanelProps {
  /** Id of the heading, which names the section. */
  id: string;
  title: ReactNode;
  description?: ReactNode;
  icon?: ReactNode;
  /** Right side of the heading row, e.g. a badge or an action. */
  aside?: ReactNode;
  tone?: 'default' | 'danger';
  className?: string;
}

/** A titled card, the building block of the account and administration pages. */
export function Panel({ id, title, description, icon, aside, tone = 'default', className, children }: PropsWithChildren<PanelProps>) {
  const danger = tone === 'danger';
  return (
    <section
      aria-labelledby={id}
      className={clsx(
        'min-w-0 rounded-2xl border bg-[var(--df-surface)] text-[var(--df-ink)] shadow-xs',
        danger ? 'border-[color-mix(in_srgb,var(--destructive)_30%,transparent)]' : 'border-[var(--df-border)]',
        className,
      )}
    >
      <div className="flex flex-wrap items-start justify-between gap-3 px-4 pt-4 pb-3 last:pb-4 has-[+:last-child>[hidden]]:pb-4 sm:px-5 sm:pt-5 sm:last:pb-5">
        <div className={clsx('flex min-w-0 flex-1 basis-60 gap-3', !description && 'items-center')}>
          {icon && (
            <span
              aria-hidden="true"
              className={clsx(
                'grid size-9 shrink-0 place-items-center rounded-lg border [&_svg]:size-4',
                danger
                  ? 'border-[color-mix(in_srgb,var(--destructive)_25%,transparent)] text-[var(--destructive)]'
                  : 'border-[var(--df-border)] bg-[var(--df-surface-subtle)] text-[var(--df-ink-muted)]',
              )}
            >
              {icon}
            </span>
          )}
          <div className="min-w-0">
            {/* The section links of the account page land here, below the sticky header. */}
            <h2 id={id} tabIndex={-1} className="scroll-mt-32 text-base font-bold text-[var(--df-ink)] outline-none sm:scroll-mt-24">{title}</h2>
            {description && <p className="mt-0.5 text-sm leading-relaxed text-[var(--df-ink-muted)]">{description}</p>}
          </div>
        </div>
        {aside}
      </div>
      {children && <div className="px-4 pb-4 has-[>[hidden]]:hidden sm:px-5 sm:pb-5">{children}</div>}
    </section>
  );
}
