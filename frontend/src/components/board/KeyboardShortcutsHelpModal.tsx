import { useEffect, useRef } from 'react';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { XIcon } from '../common/Icons';

interface KeyboardShortcutsHelpModalProps {
  onClose(): void;
}

const SHORTCUT_ITEMS: readonly { keycap: string; labelKey: MessageKey }[] = [
  { keycap: 'n', labelKey: 'shortcuts.action.newTask' },
  { keycap: '/', labelKey: 'shortcuts.action.focusSearch' },
  { keycap: '1', labelKey: 'shortcuts.action.viewKanban' },
  { keycap: '2', labelKey: 'shortcuts.action.viewList' },
  { keycap: '3', labelKey: 'shortcuts.action.viewTimeline' },
  { keycap: '4', labelKey: 'shortcuts.action.viewCalendar' },
  { keycap: '?', labelKey: 'shortcuts.action.toggleHelp' },
  { keycap: 'Esc', labelKey: 'shortcuts.action.closeHelp' },
];

export function KeyboardShortcutsHelpModal({ onClose }: KeyboardShortcutsHelpModalProps) {
  const { t } = useI18n();
  const dialogRef = useRef<HTMLDialogElement>(null);

  useEffect(() => {
    const dialog = dialogRef.current;
    if (!dialog) return undefined;
    if (!dialog.open) {
      if (typeof dialog.showModal === 'function') {
        try {
          dialog.showModal();
        } catch {
          dialog.setAttribute('open', '');
        }
      } else {
        dialog.setAttribute('open', '');
      }
    }
    return () => {
      if (dialog.open && typeof dialog.close === 'function') {
        dialog.close();
      } else {
        dialog.removeAttribute('open');
      }
    };
  }, []);

  return (
    <dialog
      ref={dialogRef}
      aria-labelledby="keyboard-shortcuts-title"
      data-testid="keyboard-shortcuts-modal"
      onCancel={(event) => {
        event.preventDefault();
        onClose();
      }}
      onClick={(event) => {
        if (event.target === event.currentTarget) {
          onClose();
        }
      }}
      className="devflow-dialog m-auto w-[calc(100vw-24px)] max-w-md overflow-hidden rounded-2xl border border-slate-200/90 bg-white p-0 text-slate-900 shadow-2xl"
    >
      <div className="flex items-start justify-between gap-3 border-b border-slate-200/85 px-5 py-4">
        <div>
          <h2 id="keyboard-shortcuts-title" className="text-base font-bold text-slate-950">
            {t('shortcuts.title')}
          </h2>
          <p className="mt-1 text-xs leading-5 text-slate-600">
            {t('shortcuts.subtitle')}
          </p>
        </div>
        <button
          type="button"
          onClick={onClose}
          aria-label={t('shortcuts.closeAria')}
          className="grid size-9 shrink-0 place-items-center rounded-xl text-slate-500 transition hover:bg-slate-100 hover:text-slate-900 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          <XIcon className="size-4" />
        </button>
      </div>

      <div className="px-5 py-4">
        <ul className="divide-y divide-slate-100">
          {SHORTCUT_ITEMS.map((item) => (
            <li key={item.keycap} className="flex items-center justify-between gap-3 py-2.5 text-sm">
              <span className="text-slate-700">{t(item.labelKey)}</span>
              <kbd className="font-mono-code inline-flex min-w-7 items-center justify-center rounded-lg border border-slate-200 bg-slate-50 px-2 py-0.5 text-xs font-bold text-slate-800 shadow-2xs">
                {item.keycap}
              </kbd>
            </li>
          ))}
        </ul>
      </div>

      <footer className="flex items-center justify-between gap-3 border-t border-slate-100 bg-slate-50/75 px-5 py-3">
        <p className="text-[11px] text-slate-500">{t('shortcuts.footerHint')}</p>
        <button
          type="button"
          onClick={onClose}
          className="inline-flex min-h-8 items-center rounded-lg border border-slate-200 bg-white px-3 py-1 text-xs font-semibold text-slate-700 transition hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
        >
          {t('common.close')}
        </button>
      </footer>
    </dialog>
  );
}
