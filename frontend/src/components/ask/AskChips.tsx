import clsx from 'clsx';
import { useEffect, useRef, useState, type KeyboardEvent } from 'react';
import { useI18n } from '../../i18n/I18nProvider';
import type { FilterField, ProjectFilter } from '../../types/ask';
import { FIELD_ORDER, fieldOptions, filterEntries, valueLabel, type Choices } from './askFormat';

const CHIP = 'inline-flex min-h-8 max-[700px]:min-h-11 max-w-full items-center gap-1.5 rounded-lg border px-[9px] py-1 text-left text-[13px] [overflow-wrap:anywhere] '
  + 'after:size-[5px] after:shrink-0 after:-translate-x-px after:-translate-y-px after:rotate-45 after:border-b-[1.5px] after:border-r-[1.5px] after:border-[var(--df-ink-muted)]';
const ITEM = 'block min-h-9 max-[700px]:min-h-11 w-full rounded-[7px] px-2.5 py-[7px] text-left hover:bg-[var(--df-surface-subtle)] focus-visible:bg-[var(--df-surface-subtle)]';
const ADD = '+';

interface Props {
  filter: ProjectFilter;
  changed: readonly FilterField[];
  choices: Choices;
  onChange: (filter: ProjectFilter, changed: FilterField[]) => void;
}

/** The conditions of an answer. Each chip opens a menu to change or remove it; the last one adds a condition. */
export function AskChips({ filter, changed, choices, onChange }: Props) {
  const { t } = useI18n();
  // `chip` opened the menu; `field` is the condition whose values it lists, null for the list of conditions to add.
  const [menu, setMenu] = useState<{ chip: FilterField | typeof ADD; field: FilterField | null } | null>(null);
  const rootRef = useRef<HTMLDivElement>(null);
  const menuRef = useRef<HTMLDivElement>(null);
  const triggers = useRef(new Map<string, HTMLButtonElement>());
  const entries = filterEntries(filter);
  const addable = FIELD_ORDER.filter((field) => filter[field] === undefined && fieldOptions(t, field, choices).length > 0);

  const items = () => Array.from(menuRef.current?.querySelectorAll('button') ?? []);

  useEffect(() => {
    if (!menu) return undefined;
    const list = items();
    (list.find((item) => item.getAttribute('aria-checked') === 'true') ?? list[0])?.focus();
    menuRef.current?.scrollIntoView?.({ block: 'nearest' });
    const closeOutside = (event: MouseEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setMenu(null);
    };
    document.addEventListener('mousedown', closeOutside);
    return () => document.removeEventListener('mousedown', closeOutside);
  }, [menu]);

  const close = (focus: string) => {
    setMenu(null);
    (triggers.current.get(focus) ?? triggers.current.get(ADD))?.focus();
  };

  const apply = (field: FilterField, value: string | undefined) => {
    const next: Record<string, string> = { ...filter } as Record<string, string>;
    if (value === undefined) delete next[field];
    else next[field] = value;
    close(menu?.chip ?? ADD);
    onChange(next as ProjectFilter, value === undefined ? [] : [field]);
  };

  const onKeyDown = (event: KeyboardEvent) => {
    if (!menu) return;
    if (event.key === 'Escape') {
      // Only the menu closes, not the panel around it.
      event.preventDefault();
      event.stopPropagation();
      close(menu.chip);
      return;
    }
    if (event.key === 'Tab') {
      setMenu(null);
      return;
    }
    const list = items();
    const at = list.indexOf(document.activeElement as HTMLButtonElement);
    const to = event.key === 'ArrowDown' ? (at + 1) % list.length
      : event.key === 'ArrowUp' ? (at - 1 + list.length) % list.length
        : event.key === 'Home' ? 0 : event.key === 'End' ? list.length - 1 : null;
    if (to === null) return;
    event.preventDefault();
    list[to]?.focus();
  };

  const trigger = (chip: FilterField | typeof ADD) => ({
    type: 'button' as const,
    'aria-haspopup': 'menu' as const,
    'aria-expanded': menu?.chip === chip,
    ref: (element: HTMLButtonElement | null) => {
      if (element) triggers.current.set(chip, element);
      else triggers.current.delete(chip);
    },
    onClick: () => setMenu(menu?.chip === chip ? null : { chip, field: chip === ADD ? null : chip }),
  });

  const options = menu?.field ? fieldOptions(t, menu.field, choices) : [];
  const removable = menu && menu.chip !== ADD && (entries.length > 1 || options.length === 0);

  return (
    <div ref={rootRef} role="group" aria-label={t('ask.chips.label')} className="relative mb-2 flex flex-wrap gap-1.5" onKeyDown={onKeyDown}>
      {entries.map(([field, value]) => (
        <button
          key={field}
          {...trigger(field)}
          data-changed={changed.includes(field) || undefined}
          className={clsx(CHIP, changed.includes(field)
            ? 'border-[var(--df-brand)] bg-[var(--df-tint)] font-bold text-[var(--df-on-tint)]'
            : 'border-[var(--df-border)] bg-[var(--df-surface)] hover:border-[var(--df-ink-muted)]')}
        >
          {valueLabel(t, field, value, choices)}
        </button>
      ))}
      {addable.length > 0 && (
        <button {...trigger(ADD)} className={clsx(CHIP, 'border-dashed border-[var(--df-border)] bg-[var(--df-surface)] text-[var(--df-ink-secondary)] hover:border-[var(--df-ink-muted)]')}>
          {t('ask.chips.add')}
        </button>
      )}
      {menu && (
        <div
          ref={menuRef}
          role="menu"
          aria-label={menu.field ? t(`ask.field.${menu.field}`) : t('ask.chips.add')}
          className="absolute left-0 top-full z-[5] mt-1 max-h-[250px] min-w-[210px] max-w-full overflow-auto rounded-[10px] border border-[var(--df-border)] bg-[var(--df-surface)] p-[5px] shadow-[0_10px_26px_#0003]"
        >
          {!menu.field && addable.map((field) => (
            <button key={field} type="button" role="menuitem" className={ITEM} onClick={() => setMenu({ chip: ADD, field })}>
              {t(`ask.field.${field}`)}
            </button>
          ))}
          {menu.field && options.map((option) => (
            <button
              key={option.value}
              type="button"
              role="menuitemradio"
              aria-checked={filter[menu.field!] === option.value}
              className={clsx(ITEM, filter[menu.field!] === option.value && 'font-bold text-[var(--df-brand)]')}
              onClick={() => apply(menu.field!, option.value)}
            >
              {option.label}
            </button>
          ))}
          {removable && (
            <>
              {options.length > 0 && <hr className="my-[5px] border-[var(--df-border)]" />}
              <button type="button" role="menuitem" className={ITEM} onClick={() => apply(menu.field!, undefined)}>
                {t('ask.chips.remove')}
              </button>
            </>
          )}
        </div>
      )}
    </div>
  );
}
