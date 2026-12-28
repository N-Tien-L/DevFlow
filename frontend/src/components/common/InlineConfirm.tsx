import { useEffect, useRef, type ReactNode } from 'react';
import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import { secondaryButtonClass } from '../auth/FormControls';

interface InlineConfirmProps {
  title: string;
  body: ReactNode;
  confirmLabel: string;
  tone: 'warning' | 'danger';
  disabled?: boolean;
  onConfirm(): void;
  onCancel(): void;
}

/** Asks for confirmation next to the control that needs it. Focus starts on the safe choice. */
export function InlineConfirm({ title, body, confirmLabel, tone, disabled, onConfirm, onCancel }: InlineConfirmProps) {
  const { t } = useI18n();
  const cancel = useRef<HTMLButtonElement>(null);
  useEffect(() => { cancel.current?.focus(); }, []);
  return (
    <div
      role="group"
      aria-label={title}
      onKeyDown={(event) => {
        if (event.key !== 'Escape' || disabled) return;
        event.stopPropagation();
        onCancel();
      }}
      className={clsx(
        'mt-3 space-y-3 rounded-xl border bg-[var(--df-surface-subtle)] p-3 text-sm',
        tone === 'danger'
          ? 'border-[color-mix(in_srgb,var(--destructive)_45%,transparent)]'
          : 'border-[color-mix(in_srgb,var(--warning)_45%,transparent)]',
      )}
    >
      <div>
        <p className="font-semibold text-[var(--df-ink)]">{title}</p>
        <p className="mt-0.5 leading-6 text-[var(--df-ink-secondary)] [overflow-wrap:anywhere]">{body}</p>
      </div>
      <div className="flex flex-wrap gap-2">
        <button
          type="button"
          disabled={disabled}
          onClick={onConfirm}
          className={clsx(
            'min-h-10 rounded-lg px-4 text-sm font-semibold disabled:cursor-not-allowed disabled:opacity-60',
            tone === 'danger'
              ? 'bg-rose-700 text-white hover:bg-rose-800'
              : 'bg-[var(--df-brand)] text-[var(--df-on-brand)] hover:not-disabled:bg-[var(--df-brand-hover)]',
          )}
        >
          {confirmLabel}
        </button>
        <button ref={cancel} type="button" disabled={disabled} onClick={onCancel} className={clsx(secondaryButtonClass, 'min-h-10!')}>
          {t('common.cancel')}
        </button>
      </div>
    </div>
  );
}
