import { useState } from 'react';
import type { TaskListItem } from '../../types/board';
import { useI18n } from '../../i18n/I18nProvider';

const FIRST_TASKS = 10;

interface UndatedTasksSectionProps {
  /** Tasks of the board without a due date, after the filters. */
  tasks: readonly TaskListItem[];
  filtersActive: boolean;
  /** Some columns still have tasks that the page did not load. */
  incomplete: boolean;
  busy?: boolean;
  onOpenTask(taskId: string, trigger?: HTMLElement | null): void;
  /** Missing when the dates cannot be changed. */
  onSetDue?(task: TaskListItem, trigger: HTMLButtonElement): void;
}

/** The tasks that no chart or calendar can show, because nobody set a due date. */
export function UndatedTasksSection({ tasks, filtersActive, incomplete, busy = false, onOpenTask, onSetDue }: UndatedTasksSectionProps) {
  const { t } = useI18n();
  const [showAll, setShowAll] = useState(false);
  const formatDate = (iso: string) => new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium' }).format(new Date(iso));

  return (
    <section data-testid="undated-tasks" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm">
      <h2 className="font-semibold">{t('undatedTasks.title', { count: tasks.length })}</h2>
      {incomplete && <p className="mt-1 text-xs text-amber-800">{t('undatedTasks.incomplete')}</p>}
      {tasks.length === 0 && !incomplete && (
        <p className="mt-1 text-[var(--df-ink-secondary)]">{t(filtersActive ? 'undatedTasks.noMatch' : 'undatedTasks.none')}</p>
      )}
      {tasks.length > 0 && (
        <ul className="mt-2 divide-y divide-[var(--df-border)]">
          {(showAll ? tasks : tasks.slice(0, FIRST_TASKS)).map((task) => (
            <li key={task.id} className="flex flex-wrap items-center justify-between gap-2 py-2">
              <button type="button" onClick={(event) => onOpenTask(task.id, event.currentTarget)}
                className="min-w-0 rounded-sm text-left underline-offset-4 wrap-anywhere hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                <span className="font-mono-code mr-2 text-xs text-[var(--df-ink-secondary)]">{task.taskKey}</span>{task.title}
              </button>
              <span className="flex items-center gap-2 text-xs text-[var(--df-ink-secondary)]">
                {task.startDate && t('undatedTasks.starts', { date: formatDate(task.startDate) })}
                {onSetDue && (
                  <button type="button" className="df-tool" disabled={busy} data-testid={`undated-set-due-${task.id}`}
                    aria-label={t('undatedTasks.setDueFor', { value: task.taskKey })} onClick={(event) => onSetDue(task, event.currentTarget)}>
                    {t('undatedTasks.setDue')}
                  </button>
                )}
              </span>
            </li>
          ))}
        </ul>
      )}
      {!showAll && tasks.length > FIRST_TASKS && (
        <button type="button" className="df-tool mt-2" onClick={() => setShowAll(true)}>{t('undatedTasks.showAll', { count: tasks.length })}</button>
      )}
    </section>
  );
}
