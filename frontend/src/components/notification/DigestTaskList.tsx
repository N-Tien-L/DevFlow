import clsx from 'clsx';
import { useI18n } from '../../i18n/I18nProvider';
import type { NotificationResponse } from '../../types/notification';
import { riskReasonsText } from '../risk/riskText';
import { digestTasks } from './notificationText';

interface DigestTaskListProps {
  notification: NotificationResponse;
  /** Gets the alert as if it were about the chosen task only. */
  onOpen: (notification: NotificationResponse) => void;
  className?: string;
}

/** The tasks of a collected deadline alert, each with its reasons and a way to open it. */
export function DigestTaskList({ notification, onOpen, className }: DigestTaskListProps) {
  const { t } = useI18n();
  const tasks = digestTasks(notification);
  if (tasks.length === 0) return null;
  return (
    <ul aria-label={t('notification.type.deadlineDigest.tasks')} className={clsx('space-y-1', className)}>
      {tasks.map((task) => (
        <li key={task.id}>
          <button
            type="button"
            onClick={() => onOpen({ ...notification, referenceId: task.id })}
            className="w-full rounded-lg px-2 py-1.5 text-left text-xs leading-5 hover:bg-[var(--df-surface-subtle)] focus-visible:-outline-offset-2"
          >
            <span className="font-semibold text-[var(--df-brand)] [overflow-wrap:anywhere]">{task.key} {task.title}</span>
            <span className="block text-[var(--df-ink-secondary)]">{riskReasonsText(t, task.reasons)}</span>
          </button>
        </li>
      ))}
    </ul>
  );
}
