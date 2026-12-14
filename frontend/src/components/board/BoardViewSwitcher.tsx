import { useMemo, type ReactNode } from 'react';
import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { BoardViewMode } from '../../types/board';
import { CalendarIcon, GanttChartIcon, KanbanIcon, ListIcon } from '../common/Icons';

export interface BoardViewOption<TView extends string = BoardViewMode> {
  id: TView;
  label: string;
  icon: ReactNode;
}

interface BoardViewSwitcherProps<TView extends string = BoardViewMode> {
  value: TView;
  onChange: (nextView: NoInfer<TView>) => void;
  views?: readonly BoardViewOption<NoInfer<TView>>[];
  className?: string;
}

/**
 * Extensible view-mode toggle for BoardPage (Kanban | List | Timeline | Calendar).
 */
export function BoardViewSwitcher<TView extends string = BoardViewMode>({
  value,
  onChange,
  views,
  className,
}: BoardViewSwitcherProps<TView>) {
  const { t } = useI18n();
  const defaultViews = useMemo<readonly BoardViewOption<BoardViewMode>[]>(
    () => [
      { id: 'kanban', label: t('viewSwitcher.kanban'), icon: <KanbanIcon className="size-3.5" /> },
      { id: 'list', label: t('viewSwitcher.list'), icon: <ListIcon className="size-3.5" /> },
      { id: 'timeline', label: t('viewSwitcher.timeline'), icon: <GanttChartIcon className="size-3.5" /> },
      { id: 'calendar', label: t('viewSwitcher.calendar'), icon: <CalendarIcon className="size-3.5" /> },
    ],
    [t],
  );
  const resolvedViews = (views ?? defaultViews) as readonly BoardViewOption<TView>[];

  return (
    <div
      role="tablist"
      aria-label={t('viewSwitcher.ariaLabel')}
      data-testid="board-view-switcher"
      className={clsx(
        'inline-flex items-center rounded-xl border border-slate-200/90 bg-white p-0.5 shadow-2xs',
        className,
      )}
    >
      {resolvedViews.map((view) => {
        const active = view.id === value;
        return (
          <button
            key={view.id}
            type="button"
            role="tab"
            aria-selected={active}
            data-testid={`board-view-tab-${view.id}`}
            onClick={() => {
              if (!active) onChange(view.id);
            }}
            className={clsx(
              'inline-flex min-h-8 items-center gap-1.5 rounded-lg px-2.5 py-1 text-xs font-semibold transition focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500',
              active
                ? 'bg-indigo-600 text-white shadow-2xs'
                : 'text-slate-600 hover:bg-slate-100/80 hover:text-slate-900',
            )}
          >
            {view.icon}
            <span>{view.label}</span>
          </button>
        );
      })}
    </div>
  );
}
