import { useId, useState } from 'react';
import type { ButtonHTMLAttributes, InputHTMLAttributes, PropsWithChildren, ReactNode, Ref } from 'react';
import clsx from 'clsx';
import {
  AlertCircleIcon,
  AlertTriangleIcon,
  CheckCircleIcon,
  EyeIcon,
  EyeOffIcon,
  InfoIcon,
} from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useI18n } from '../../i18n/I18nProvider';

const inputClass =
  'min-h-11 w-full rounded-lg border bg-[var(--df-canvas)] px-3 py-2 text-base text-[var(--df-ink)] placeholder:text-[var(--df-ink-muted)] disabled:cursor-not-allowed disabled:bg-[var(--df-surface-subtle)] disabled:opacity-65 sm:text-sm';
const validInputClass = 'border-[var(--df-input)] hover:border-[var(--df-ink-muted)]';
const invalidInputClass = 'border-[var(--destructive)]';

export const linkClass =
  'rounded-sm font-semibold text-[var(--df-brand)] underline-offset-4 hover:underline';

const buttonClass =
  'inline-flex min-h-11 items-center justify-center gap-2 rounded-lg px-4 py-2 text-center text-sm font-semibold disabled:cursor-not-allowed disabled:opacity-60';

export const primaryButtonClass =
  `${buttonClass} bg-[var(--df-brand)] text-[var(--df-on-brand)] hover:not-disabled:bg-[var(--df-brand-hover)]`;

export const primaryLinkClass = `${primaryButtonClass} w-full`;

export const secondaryButtonClass =
  `${buttonClass} border border-[var(--df-input)] bg-[var(--df-surface)] text-[var(--df-ink)] hover:not-disabled:bg-[var(--df-surface-subtle)]`;

/** Opens a destructive step; the final confirmation uses a solid red button. */
export const dangerButtonClass =
  `${buttonClass} border border-[color-mix(in_srgb,var(--destructive)_35%,transparent)] bg-[color-mix(in_srgb,var(--destructive)_7%,var(--df-surface))] text-[var(--destructive)] hover:not-disabled:bg-[color-mix(in_srgb,var(--destructive)_13%,var(--df-surface))]`;

export const secondaryLinkClass = `${secondaryButtonClass} w-full`;

interface TextFieldProps extends Omit<InputHTMLAttributes<HTMLInputElement>, 'id'> {
  label: string;
  error?: string;
  hint?: ReactNode;
  inputRef?: Ref<HTMLInputElement>;
  /** Rendered on the label row, e.g. a character count or a link. */
  aside?: ReactNode;
  /** Rendered inside the input row, e.g. a show-password toggle. */
  trailing?: ReactNode;
}

export function TextField({ label, error, hint, inputRef, aside, trailing, className, ...inputProps }: TextFieldProps) {
  const id = useId();
  const hintId = `${id}-hint`;
  const errorId = `${id}-error`;
  const describedBy = [hint ? hintId : null, error ? errorId : null].filter(Boolean).join(' ') || undefined;
  return (
    <div className={clsx('min-w-0', className)}>
      <div className="mb-1 flex min-h-6 flex-wrap items-center justify-between gap-x-2">
        <label htmlFor={id} className="text-sm font-semibold text-[var(--df-ink)]">{label}</label>
        {aside}
      </div>
      <div className="relative">
        <input
          {...inputProps}
          id={id}
          ref={inputRef}
          aria-invalid={error ? true : undefined}
          aria-describedby={describedBy}
          className={clsx(inputClass, error ? invalidInputClass : validInputClass, trailing && 'pr-12')}
        />
        {trailing && <div className="absolute inset-y-0 right-0 flex items-center">{trailing}</div>}
      </div>
      {error && (
        <p id={errorId} className="mt-1.5 flex items-start gap-1.5 text-xs font-medium leading-5 text-[var(--destructive)]">
          <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0" />
          <span>{error}</span>
        </p>
      )}
      {hint && (
        <div id={hintId} className="mt-2 text-xs leading-5 text-[var(--df-ink-muted)]">
          {hint}
        </div>
      )}
    </div>
  );
}

export function PasswordField(props: Omit<TextFieldProps, 'type' | 'trailing'>) {
  const { t } = useI18n();
  const [visible, setVisible] = useState(false);
  return (
    <TextField
      {...props}
      type={visible ? 'text' : 'password'}
      autoCapitalize="none"
      spellCheck={false}
      trailing={(
        <button
          type="button"
          className="grid size-11 place-items-center rounded-lg text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]"
          title={visible ? t('password.hide') : t('password.show')}
          onClick={() => setVisible((value) => !value)}
        >
          {visible ? <EyeOffIcon className="size-4" /> : <EyeIcon className="size-4" />}
          <span className="sr-only">{visible ? t('password.hide') : t('password.show')}{' '}{t('password.word')}</span>
        </button>
      )}
    />
  );
}

type AlertTone = 'error' | 'warning' | 'success' | 'info';

const toneClass: Record<AlertTone, string> = {
  error: 'border-[color-mix(in_srgb,var(--destructive)_35%,transparent)] bg-[color-mix(in_srgb,var(--destructive)_5%,transparent)] text-[var(--destructive)]',
  warning: 'border-[color-mix(in_srgb,var(--warning)_35%,transparent)] bg-[color-mix(in_srgb,var(--warning)_7%,transparent)] text-[var(--warning)]',
  success: 'border-[color-mix(in_srgb,var(--success)_35%,transparent)] bg-[color-mix(in_srgb,var(--success)_5%,transparent)] text-[var(--success)]',
  info: 'border-[var(--df-border)] bg-[color-mix(in_srgb,var(--df-surface-subtle)_60%,transparent)] text-[var(--df-ink)]',
};

function AlertIcon({ tone }: { tone: AlertTone }) {
  const cls = 'mt-1 size-4 shrink-0';
  if (tone === 'error') return <AlertCircleIcon className={cls} />;
  if (tone === 'warning') return <AlertTriangleIcon className={cls} />;
  if (tone === 'success') return <CheckCircleIcon className={cls} />;
  return <InfoIcon className={cls} />;
}

export function FormAlert({ tone, children, className }: PropsWithChildren<{ tone: AlertTone; className?: string }>) {
  return (
    <div
      className={clsx('flex items-start gap-2.5 rounded-lg border px-3 py-2.5 text-sm leading-6', toneClass[tone], className)}
      role={tone === 'error' ? 'alert' : 'status'}
    >
      <AlertIcon tone={tone} />
      <div className="min-w-0 flex-1">{children}</div>
    </div>
  );
}

interface SubmitButtonProps {
  busy: boolean;
  busyLabel: string;
  disabled?: boolean;
  /** As wide as its label from the sm breakpoint, for forms inside a wide panel. */
  fit?: boolean;
  children: ReactNode;
}

export function SubmitButton({ busy, busyLabel, disabled, fit, children }: SubmitButtonProps) {
  return (
    <button
      className={clsx(primaryLinkClass, fit && 'sm:w-auto')}
      type="submit"
      disabled={busy || disabled}
      aria-busy={busy || undefined}
    >
      {busy && <LoadingSpinner className="size-4" />}
      <span className="inline-flex items-center gap-2">{busy ? busyLabel : children}</span>
    </button>
  );
}

export function SecondaryButton({ children, className, ...props }: PropsWithChildren<ButtonHTMLAttributes<HTMLButtonElement>>) {
  return (
    <button
      type="button"
      {...props}
      className={clsx(
        secondaryButtonClass,
        className,
      )}
    >
      {children}
    </button>
  );
}
