import { useEffect, useRef, type ReactNode } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import { XIcon } from '../common/Icons';

/**
 * The editor for everything about a task except its title and description. It stays mounted while it is closed, so
 * values that somebody typed are still there when it opens again.
 */
export function TaskConfigPanel({ open, taskKey, onClose, children }: {
  open: boolean;
  taskKey: string;
  onClose(): void;
  children: ReactNode;
}) {
  const { t } = useI18n();
  const closeRef = useRef<HTMLButtonElement>(null);
  const openerRef = useRef<HTMLElement | null>(null);

  useEffect(() => {
    if (!open) return undefined;
    openerRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    closeRef.current?.focus();
    return () => {
      const opener = openerRef.current;
      // The rest of the dialog is inert until this render is on screen.
      requestAnimationFrame(() => { if (opener?.isConnected) opener.focus({ preventScroll: true }); });
    };
  }, [open]);

  return (
    <div
      hidden={!open}
      className="fixed inset-0 z-[1000] grid place-items-center bg-slate-950/20 p-2 backdrop-blur-xs [&[hidden]]:hidden"
      onClick={(event) => { if (event.target === event.currentTarget) onClose(); }}
    >
      <section
        role="dialog"
        aria-modal="true"
        aria-labelledby="task-config-title"
        data-testid="task-config-panel"
        className="devflow-scroll relative max-h-[90dvh] w-full max-w-xl space-y-4 overflow-y-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-canvas)] p-4 shadow-xl sm:p-6"
      >
        <header className="space-y-1 pr-10">
          <h2 id="task-config-title" className="text-lg font-semibold leading-6 text-[var(--df-ink)]">
            {t('taskDetail.configureTask', { key: taskKey })}
          </h2>
          <p className="text-xs text-[var(--df-ink-secondary)]">{t('taskDetail.configureHint')}</p>
        </header>
        <button
          ref={closeRef}
          type="button"
          onClick={onClose}
          aria-label={t('taskDetail.closeConfiguration')}
          className="absolute right-3 top-2 !mt-0 grid size-9 place-items-center rounded-lg text-[var(--df-ink)] transition hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:size-11"
        >
          <XIcon className="size-4" />
        </button>
        {children}
      </section>
    </div>
  );
}
