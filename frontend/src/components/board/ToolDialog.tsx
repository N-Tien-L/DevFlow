import { useEffect, useId, useRef, type ReactNode } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import { XIcon } from '../common/Icons';

interface ToolDialogProps {
  open: boolean;
  title: string;
  className?: string;
  onClose: () => void;
  children: ReactNode;
}

/** The dialog behind a button of the board's tool row. Its content stays mounted, so a half-typed value survives closing. */
export function ToolDialog({ open, title, className = 'max-w-xl', onClose, children }: ToolDialogProps) {
  const { t } = useI18n();
  const titleId = useId();
  const dialogRef = useRef<HTMLDialogElement>(null);
  const headingRef = useRef<HTMLHeadingElement>(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog || dialog.open === open) return;
    if (open) {
      if (typeof dialog.showModal === 'function') dialog.showModal();
      else dialog.setAttribute('open', '');
      headingRef.current?.focus();
    } else if (typeof dialog.close === 'function') dialog.close();
    else dialog.removeAttribute('open');
  }, [open]);

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby={titleId}
      onCancel={(event) => {
        if (event.target !== event.currentTarget) return;
        event.preventDefault();
        onClose();
      }}
      onClose={(event) => {
        // A browser may close a dialog on the second Escape without asking.
        if (event.target !== event.currentTarget || !open) return;
        event.currentTarget.showModal();
        onClose();
      }}
      onClick={(event) => { if (event.target === event.currentTarget) onClose(); }}
      className={`devflow-dialog m-auto max-h-[90dvh] w-[calc(100vw-24px)] overflow-y-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-0 text-[var(--df-ink)] shadow-2xl ${className}`}
    >
      <div className="space-y-4 p-4 sm:p-6">
        <div className="flex items-center justify-between gap-3">
          <h2 id={titleId} ref={headingRef} tabIndex={-1} className="text-lg font-semibold outline-none">{title}</h2>
          <button type="button" onClick={onClose} aria-label={t('common.close')} className="df-tool size-8 justify-center border-0! p-0! pointer-coarse:size-11">
            <XIcon className="size-4" />
          </button>
        </div>
        {children}
      </div>
    </dialog>
  );
}
