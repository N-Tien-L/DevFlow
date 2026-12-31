import clsx from 'clsx';
import { useEffect, useId, useState } from 'react';
import { Link } from 'react-router-dom';
import type { ApiRequest } from '../../api/boardApi';
import { fetchTaskBlockers } from '../../api/taskHelpApi';
import { useI18n } from '../../i18n/I18nProvider';
import type { TaskBlockers } from '../../types/taskHelp';
import { formatDay } from '../ask/askFormat';
import { BUTTON_CLASS, GitUnknown, HEADING_CLASS, useTaskHref } from '../ask/askShared';
import { STATUS_CATEGORY_META } from '../common/UiPrimitives';

export interface TaskCardProps {
  taskId: string;
  request: ApiRequest;
}

interface Props extends TaskCardProps {
  onNavigate?: () => void;
}

function Causes({ blockers, onNavigate }: { blockers: TaskBlockers; onNavigate?: () => void }) {
  const { t } = useI18n();
  const href = useTaskHref();
  const { blockedBy, ciFailed, openPr, overdue, unassigned } = blockers;

  if (blockers.done) return <p className="mb-2.5">{t('taskHelp.blockers.done')}</p>;
  const nothing = blockedBy.length === 0 && !ciFailed && !openPr && !overdue && !unassigned;
  const date = blockers.dueAt ? formatDay(blockers.dueAt) : '';

  return (
    <>
      {nothing && <p className="mb-2.5">{t('taskHelp.blockers.none')}</p>}
      {blockedBy.length > 0 && (
        <>
          <p className="mb-1">{t('taskHelp.blockers.waiting')}</p>
          <ul className="mb-2.5 border-t border-[var(--df-border)]">
            {blockedBy.map((task) => (
              <li key={task.id} className="border-b border-[var(--df-border)]">
                <Link
                  to={href(task.boardId, task.id)}
                  onClick={onNavigate}
                  className="grid w-full grid-cols-[minmax(46px,auto)_1fr] gap-x-1.5 gap-y-px rounded px-1.5 py-[9px] hover:bg-[var(--df-surface-subtle)]"
                >
                  <span className="pt-0.5 font-mono text-xs leading-normal text-[var(--df-ink-muted)]">{task.key}</span>
                  <strong className="min-w-0 font-semibold leading-[1.4] [overflow-wrap:anywhere]">{task.title}</strong>
                  {task.status && (
                    <span className="col-start-2 flex items-center gap-x-2 text-xs leading-normal text-[var(--df-ink-muted)]">
                      <span className={clsx('size-2 shrink-0 rounded-full', STATUS_CATEGORY_META[task.status].dot)} aria-hidden="true" />
                      {t(`ask.status.${task.status}`)}
                    </span>
                  )}
                </Link>
              </li>
            ))}
          </ul>
        </>
      )}
      {ciFailed && <p className="mb-2.5 font-bold text-[var(--destructive)]">{t('taskHelp.blockers.ciFailed')}</p>}
      {openPr && (
        <p className="mb-2.5 [overflow-wrap:anywhere]">
          {t('taskHelp.blockers.openPr', { number: openPr.number })}{' '}
          {openPr.url
            ? <a href={openPr.url} target="_blank" rel="noopener noreferrer" className="underline">{openPr.title || openPr.url}</a>
            : openPr.title}
        </p>
      )}
      {overdue && (
        <p className="mb-2.5 font-bold text-[var(--destructive)]">
          {date ? t('taskHelp.blockers.overdue', { date }) : t('taskHelp.blockers.overdueNoDate')}
        </p>
      )}
      {unassigned && <p className="mb-2.5">{t('taskHelp.blockers.unassigned')}</p>}
      <GitUnknown known={blockers.gitKnown} />
    </>
  );
}

/** What stops the task. It costs no AI turn, so it is read at once. Keyed by the task in `TaskHelpPanel`. */
export function TaskBlockersCard({ taskId, request, onNavigate }: Props) {
  const { t } = useI18n();
  const heading = useId();
  /** `null` while loading. */
  const [result, setResult] = useState<{ blockers?: TaskBlockers } | null>(null);
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const controller = new AbortController();
    setResult(null);
    fetchTaskBlockers(request, taskId, controller.signal).then(
      (blockers) => { if (!controller.signal.aborted) setResult({ blockers }); },
      () => { if (!controller.signal.aborted) setResult({}); },
    );
    return () => controller.abort();
  }, [attempt, request, taskId]);

  return (
    <section aria-labelledby={heading}>
      <h3 id={heading} className={HEADING_CLASS}>{t('taskHelp.blockers.title')}</h3>
      <div aria-live="polite">
        {!result && <p className="mb-2.5">{t('taskHelp.loading')}</p>}
        {result && (result.blockers ? <Causes blockers={result.blockers} onNavigate={onNavigate} /> : (
          <>
            <p className="mb-2">{t('taskHelp.blockers.failed')}</p>
            <button type="button" className={BUTTON_CLASS} onClick={() => setAttempt((value) => value + 1)}>{t('ask.retry')}</button>
          </>
        ))}
      </div>
    </section>
  );
}
