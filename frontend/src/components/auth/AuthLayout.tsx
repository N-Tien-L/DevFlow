import type { PropsWithChildren, ReactNode, Ref } from 'react';
import clsx from 'clsx';
import { BrandMark } from '../common/Icons';
import { ThemeToggle } from '../common/ThemeToggle';

interface AuthLayoutProps {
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
      className="relative order-first h-28 overflow-hidden bg-[var(--df-canvas)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:15px_15px] text-[var(--df-brand)] md:order-last md:m-3.5 md:h-auto md:rounded-2xl"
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
  title,
  description,
  footer,
  illustrated = false,
  headingRef,
  children,
}: PropsWithChildren<AuthLayoutProps>) {
  return (
    <main className={clsx(
      'grid min-h-dvh w-full grid-cols-1 bg-[var(--df-surface)]',
      illustrated && 'grid-rows-[auto_1fr] md:grid-cols-[minmax(0,1fr)_minmax(0,1.07fr)] md:grid-rows-1',
    )}>
      {illustrated && <BranchIllustration />}
      <div className="flex min-w-0 flex-col gap-7 px-4 py-5 sm:px-8 md:gap-10 md:px-[7%] md:py-8">
        <header className="flex items-center justify-between gap-3">
          <div className="inline-flex items-center gap-2.5">
            <BrandMark size="md" />
            <span className="font-display text-lg font-extrabold tracking-tight text-[var(--df-ink)]">DevFlow</span>
          </div>
          <ThemeToggle />
        </header>
        <section className="mx-auto my-auto w-full min-w-0 max-w-[26rem] py-3">
          <h1
            ref={headingRef}
            tabIndex={-1}
            className="text-3xl leading-tight font-extrabold tracking-tight text-[var(--df-ink)] outline-none"
          >
            {title}
          </h1>
          {description && (
            <div className="mt-2 text-sm leading-6 text-[var(--df-ink-secondary)]">
              {description}
            </div>
          )}
          <div className="mt-6 min-w-0">{children}</div>
          {footer && (
            <footer className="mt-6 border-t border-[var(--df-border)] pt-4 text-sm text-[var(--df-ink-secondary)]">
              {footer}
            </footer>
          )}
        </section>
      </div>
    </main>
  );
}
