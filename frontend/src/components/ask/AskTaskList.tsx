import clsx from 'clsx';
import { useState } from 'react';
import { Link } from 'react-router-dom';
import { useI18n } from '../../i18n/I18nProvider';
import type { AnswerTask } from '../../types/ask';
import { STATUS_CATEGORY_META } from '../common/UiPrimitives';
import { formatDay } from './askFormat';
import { BUTTON_CLASS, useTaskHref } from './askShared';

/** Rows shown before "Show more". */
const PAGE = 10;
const LATE = 'font-bold text-[var(--destructive)]';

interface Props {
  tasks: readonly AnswerTask[];
  showBoard: boolean;
  onNavigate?: () => void;
}

export function AskTaskList({ tasks, showBoard, onNavigate }: Props) {
  const { t } = useI18n();
  const href = useTaskHref();
  const [expanded, setExpanded] = useState(false);
  if (tasks.length === 0) return null;

  return (
    <>
      <ul className="mb-2.5 border-t border-[var(--df-border)]">
        {(expanded ? tasks : tasks.slice(0, PAGE)).map((task) => {
          const due = task.dueAt ? formatDay(task.dueAt) : '';
          return (
            <li key={task.id} className="border-b border-[var(--df-border)]">
              <Link
                to={href(task.boardId, task.id)}
                onClick={onNavigate}
                className="grid w-full grid-cols-[minmax(46px,auto)_1fr] gap-x-1.5 gap-y-px rounded px-1.5 py-[9px] hover:bg-[var(--df-surface-subtle)]"
              >
                <span className="pt-0.5 font-mono text-xs leading-normal text-[var(--df-ink-muted)]">{task.key}</span>
                <strong className="min-w-0 font-semibold leading-[1.4] [overflow-wrap:anywhere]">{task.title}</strong>
                <span className="col-start-2 flex flex-wrap items-center gap-x-2.5 gap-y-0.5 text-xs leading-normal text-[var(--df-ink-muted)]">
                  <span className={clsx('size-2 shrink-0 rounded-full', STATUS_CATEGORY_META[task.status]?.dot)} aria-hidden="true" />
                  {t(`ask.status.${task.status}`)}
                  <span>{[...task.assignees, ...(task.formerAssignees > 0 ? [t('ask.task.former')] : [])].join(', ') || t('ask.task.unassigned')}</span>
                  {due && (task.overdue
                    ? <span className={LATE}>{t('ask.task.overdue', { date: due })}</span>
                    : <span>{t('ask.task.due', { date: due })}</span>)}
                  {task.ciStatus === 'FAILED' && <span className={LATE}>{t('ask.task.ciFailed')}</span>}
                  {task.prNumber !== undefined && task.status !== 'DONE' && <span>PR #{task.prNumber}</span>}
                  {task.blockedBy.length > 0 && <span>{t('ask.task.waiting', { keys: task.blockedBy.join(', ') })}</span>}
                  {showBoard && task.boardName && <span>{task.boardName}</span>}
                </span>
              </Link>
            </li>
          );
        })}
      </ul>
      {!expanded && tasks.length > PAGE && (
        <button type="button" className={clsx(BUTTON_CLASS, 'mb-2.5')} onClick={() => setExpanded(true)}>{t('ask.list.more')}</button>
      )}
    </>
  );
}
