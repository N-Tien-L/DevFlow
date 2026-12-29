import type { PropsWithChildren, ReactNode, Ref } from 'react';
import clsx from 'clsx';
import { BrandMark } from '../common/Icons';
import { LocaleToggle } from '../common/LocaleToggle';
import { ThemeToggle } from '../common/ThemeToggle';

interface AuthLayoutProps {
  icon?: ReactNode;
  title: string;
  description?: ReactNode;
  footer?: ReactNode;
  illustrated?: boolean;
  headingRef?: Ref<HTMLHeadingElement>;
}

function BranchIllustration() {
  return (
    <div
      aria-hidden="true"
      className="relative order-first h-28 overflow-hidden bg-[var(--df-canvas)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:15px_15px] text-[var(--df-brand)] @min-[55rem]:order-last @min-[55rem]:m-3.5 @min-[55rem]:h-auto @min-[55rem]:rounded-2xl"
    >
      <svg className="absolute inset-0 size-full" viewBox="0 0 600 840" preserveAspectRatio="xMidYMid slice" focusable="false">
        {Array.from({ length: 25 }, (_, index) => {
          const y = 100 + index * 24;
          const offset = (index % 6) * 36;
          return (
            <g key={y} fill="none" stroke="currentColor" strokeWidth="3">
              <path d={`M-20 ${y}H${60 + offset}c90 0 64 120 162 120h50c120 0 40 -240 210 -240h170`} />
              {index % 3 === 0 && (
                <circle cx={240 + offset} cy={y + 120} r="8" fill="var(--df-canvas)" />
              )}
            </g>
          );
        })}
      </svg>
    </div>
  );
}

export function AuthLayout({
  icon,
  title,
  description,
  footer,
  illustrated = false,
  headingRef,
  children,
}: PropsWithChildren<AuthLayoutProps>) {
  const column = clsx('mx-auto w-full max-w-[26rem]', illustrated && '@min-[55rem]:max-w-none');
  return (
    <div className="flex min-h-dvh flex-col bg-[color-mix(in_srgb,var(--df-surface-subtle)_40%,var(--df-canvas))] text-[var(--df-ink)]">
      <header className="border-b border-[var(--df-border)] bg-[var(--df-canvas)]">
        <div className="mx-auto flex min-h-[61px] max-w-7xl items-center justify-between gap-1 px-3 sm:px-6">
          <span className="inline-flex items-center gap-2.5">
            <BrandMark size="md" />
            <span className="text-[17px] font-extrabold tracking-tight">DevFlow</span>
          </span>
          <span className="flex items-center sm:gap-1">
            <LocaleToggle />
            <ThemeToggle />
          </span>
        </div>
      </header>
      <main className="flex flex-1 items-center px-3 py-5 sm:px-6 sm:py-8">
        <div className={clsx('@container mx-auto w-full max-w-[31rem]', illustrated && 'lg:max-w-6xl')}>
          <section className={clsx(
            'grid grid-cols-1 overflow-hidden rounded-2xl border border-[var(--df-border)] bg-[var(--df-surface)] shadow-sm',
            illustrated && '@min-[55rem]:min-h-[38rem] @min-[55rem]:grid-cols-[minmax(0,1fr)_minmax(0,1.07fr)]',
          )}>
            {illustrated && <BranchIllustration />}
            <div className={clsx(
              'flex min-w-0 flex-col px-5 pt-6 pb-5 sm:px-8 sm:pt-8 sm:pb-7',
              illustrated && '@min-[55rem]:justify-center @min-[55rem]:px-[7%] @min-[55rem]:py-8',
            )}>
              <div className={column}>
                {icon && (
                  <span aria-hidden="true" className="mb-4 grid size-11 place-items-center rounded-xl bg-[var(--df-tint)] text-[var(--df-on-tint)] [&>svg]:size-5">
                    {icon}
                  </span>
                )}
                <h1 ref={headingRef} tabIndex={-1} className="text-2xl leading-tight font-bold tracking-tight outline-none! sm:text-[1.75rem]">
                  {title}
                </h1>
                {description && <div className="mt-2 text-sm leading-6 text-[var(--df-ink-muted)]">{description}</div>}
                <div className="mt-6 min-w-0">{children}</div>
                {footer && (
                  <footer className="mt-6 border-t border-[var(--df-border)] pt-4 text-sm text-[var(--df-ink-muted)]">{footer}</footer>
                )}
              </div>
            </div>
          </section>
        </div>
      </main>
    </div>
  );
}
