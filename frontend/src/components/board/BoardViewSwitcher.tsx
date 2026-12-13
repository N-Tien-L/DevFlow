import type { ReactNode } from 'react';
import clsx from 'clsx';
import type { BoardViewMode } from '../../types/board';
import { CalendarIcon, GanttChartIcon, KanbanIcon, ListIcon } from '../common/Icons';

export interface BoardViewOption<TView extends string = BoardViewMode> {
  id: TView;
  label: string;
  icon: ReactNode;
}

const DEFAULT_BOARD_VIEWS: readonly BoardViewOption<BoardViewMode>[] = [
  { id: 'kanban', label: 'Kanban', icon: <KanbanIcon className="size-3.5" /> },
  { id: 'list', label: 'Danh sách', icon: <ListIcon className="size-3.5" /> },
  { id: 'timeline', label: 'Timeline', icon: <GanttChartIcon className="size-3.5" /> },
  { id: 'calendar', label: 'Lịch', icon: <CalendarIcon className="size-3.5" /> },
];

interface BoardViewSwitcherProps<TView extends string = BoardViewMode> {
  value: TView;
  onChange: (nextView: NoInfer<TView>) => void;
  views?: readonly BoardViewOption<NoInfer<TView>>[];
  className?: string;
}

/**
 * Extensible view-mode toggle for BoardPage (T-068 Kanban | List; ready for T-074 Timeline | Calendar).
 */
export function BoardViewSwitcher<TView extends string = BoardViewMode>({
  value,
  onChange,
  views = DEFAULT_BOARD_VIEWS as readonly BoardViewOption<TView>[],
  className,
}: BoardViewSwitcherProps<TView>) {
  return (
    <div
      role="tablist"
      aria-label="Chế độ xem bảng"
      data-testid="board-view-switcher"
      className={clsx(
        'inline-flex items-center rounded-xl border border-slate-200/90 bg-white p-0.5 shadow-2xs',
        className,
      )}
    >
      {views.map((view) => {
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
