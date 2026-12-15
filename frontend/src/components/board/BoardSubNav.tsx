import { Link } from 'react-router-dom';
import clsx from 'clsx';
import { BarChartIcon, KanbanIcon, LayoutGridIcon, SparklesIcon } from '../common/Icons';

export type BoardSubNavTab = 'kanban' | 'backlog' | 'reports' | 'automation';

interface BoardSubNavProps {
  boardId: string;
  activeTab: BoardSubNavTab;
  className?: string;
}

export function BoardSubNav({ boardId, activeTab, className }: BoardSubNavProps) {
  const tabs: { id: BoardSubNavTab; label: string; to: string; icon: typeof KanbanIcon }[] = [
    { id: 'kanban', label: 'Công việc', to: `/boards/${boardId}`, icon: KanbanIcon },
    { id: 'backlog', label: 'Backlog & Sprint', to: `/boards/${boardId}/backlog`, icon: LayoutGridIcon },
    { id: 'reports', label: 'Báo cáo', to: `/boards/${boardId}/reports`, icon: BarChartIcon },
    { id: 'automation', label: 'Tự động hóa', to: `/boards/${boardId}/automation`, icon: SparklesIcon },
  ];

  return (
    <nav
      aria-label="Chuyển đổi góc nhìn board"
      className={clsx('df-subnav', className)}
    >
      {tabs.map((tab) => {
        const Icon = tab.icon;
        const active = tab.id === activeTab;
        return (
          <Link
            key={tab.id}
            to={tab.to}
            aria-current={active ? 'page' : undefined}
          >
            <Icon className="size-3.5 shrink-0" />
            <span>{tab.label}</span>
          </Link>
        );
      })}
    </nav>
  );
}
