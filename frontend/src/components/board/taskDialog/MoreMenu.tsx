import { useEffect, useId, useRef, useState, type ReactNode, type Ref } from 'react';
import clsx from 'clsx';
import { MoreIcon } from '../../common/Icons';

export const menuItemClass = 'flex min-h-9 w-full items-center gap-2 rounded-md px-3 text-left text-sm font-medium text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 pointer-coarse:min-h-11';

/** The square "..." button and the rare actions behind it. */
export function MoreMenu({ label, testId, buttonRef, children, align = 'right' }: {
  label: string;
  testId?: string;
  buttonRef?: Ref<HTMLButtonElement>;
  children: (close: () => void) => ReactNode;
  align?: 'left' | 'right';
}) {
  const [open, setOpen] = useState(false);
  const containerRef = useRef<HTMLDivElement>(null);
  const id = useId();

  useEffect(() => {
    if (!open) return undefined;
    const outside = (event: PointerEvent) => {
      if (!containerRef.current?.contains(event.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', outside);
    return () => document.removeEventListener('pointerdown', outside);
  }, [open]);

  return (
    <div ref={containerRef} className="relative"
      onKeyDown={(event) => {
        if (event.key !== 'Escape' || !open) return;
        // Escape closes the menu, not the dialog around it.
        event.preventDefault();
        event.stopPropagation();
        setOpen(false);
        containerRef.current?.querySelector('button')?.focus();
      }}>
      <button ref={buttonRef} type="button" data-testid={testId} aria-label={label} title={label} aria-expanded={open}
        aria-controls={id} onClick={() => setOpen((value) => !value)} className={iconButtonClass}>
        <MoreIcon className="size-4" />
      </button>
      <div id={id} hidden={!open}
        className={clsx('absolute top-full z-20 mt-1 w-60 max-w-[80vw] rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-1 shadow-lg',
          align === 'right' ? 'right-0' : 'left-0')}>
        {children(() => setOpen(false))}
      </div>
    </div>
  );
}

export const iconButtonClass = 'grid size-9 shrink-0 place-items-center rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink-secondary)] transition hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 aria-pressed:bg-[var(--df-tint)] aria-pressed:text-[var(--df-on-tint)] pointer-coarse:size-11';
