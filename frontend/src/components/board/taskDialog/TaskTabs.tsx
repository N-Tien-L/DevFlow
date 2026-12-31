import clsx from 'clsx';
import type { ReactNode } from 'react';

export const TASK_TABS = ['ai', 'comments', 'git', 'activity'] as const;
export type TaskTab = (typeof TASK_TABS)[number];

export const isTaskTab = (value: unknown): value is TaskTab => TASK_TABS.includes(value as TaskTab);

export const tabId = (prefix: string, tab: TaskTab) => `${prefix}-tab-${tab}`;
export const panelId = (prefix: string, tab: TaskTab) => `${prefix}-tab-${tab}-panel`;

export interface TaskTabItem {
  tab: TaskTab;
  label: string;
  badge?: ReactNode;
}

/** The tablist of the task dialog, with a roving tab stop. */
export function TaskTabs({ prefix, label, items, selected, onSelect }: {
  prefix: string;
  label: string;
  items: TaskTabItem[];
  selected: TaskTab;
  onSelect(tab: TaskTab): void;
}) {
  return (
    <div role="tablist" aria-label={label} className="flex flex-wrap gap-x-5 gap-y-1 border-b border-[var(--df-border)]">
      {items.map(({ tab, label: name, badge }) => (
        <button key={tab} id={tabId(prefix, tab)} type="button" role="tab" data-testid={`task-tab-${tab}`}
          aria-selected={selected === tab} aria-controls={panelId(prefix, tab)} tabIndex={selected === tab ? 0 : -1}
          className={clsx('-mb-px inline-flex min-h-10 items-center gap-1.5 border-b-2 text-sm font-semibold focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11',
            selected === tab ? 'border-[var(--df-brand)] text-[var(--df-ink)]' : 'border-transparent text-[var(--df-ink-muted)] hover:text-[var(--df-ink)]')}
          onClick={() => onSelect(tab)}
          onKeyDown={(event) => {
            const step = event.key === 'ArrowRight' ? 1 : event.key === 'ArrowLeft' ? -1 : 0;
            if (!step && event.key !== 'Home' && event.key !== 'End') return;
            event.preventDefault();
            const next = event.key === 'Home' ? TASK_TABS[0] : event.key === 'End' ? TASK_TABS[TASK_TABS.length - 1]
              : TASK_TABS[(TASK_TABS.indexOf(tab) + step + TASK_TABS.length) % TASK_TABS.length];
            onSelect(next);
            document.getElementById(tabId(prefix, next))?.focus();
          }}>
          {name}
          {badge}
        </button>
      ))}
    </div>
  );
}
