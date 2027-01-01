import type { ApiRequest } from '../../api/boardApi';
import { useI18n } from '../../i18n/I18nProvider';
import { TaskBlockersCard } from './TaskBlockersCard';
import { TaskSummaryCard } from './TaskSummaryCard';

interface Props {
  taskId: string;
  request: ApiRequest;
  onNavigate?: () => void;
}

/** Help for the open task. The keys start a card afresh, so late answers of the previous task or language are dropped. */
export function TaskHelpPanel({ taskId, request, onNavigate }: Props) {
  const { locale } = useI18n();
  return (
    <div className="flex min-w-0 flex-col gap-5">
      <TaskBlockersCard key={`blockers-${taskId}`} taskId={taskId} request={request} onNavigate={onNavigate} />
      <TaskSummaryCard key={`summary-${taskId}-${locale}`} taskId={taskId} request={request} />
    </div>
  );
}
