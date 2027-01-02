import clsx from 'clsx';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import { Link } from 'react-router-dom';
import type { AnswerTask, SprintFigures } from '../../types/ask';
import { formatDay } from './askFormat';
import { AskTaskList } from './AskTaskList';
import { BUTTON_CLASS, CONCLUSION_CLASS, Countdown, GitUnknown, useTaskHref } from './askShared';
import type { Explanation } from './askTurn';

interface Props {
  figures: SprintFigures;
  gitKnown: boolean;
  explanation?: Explanation;
  showBoard: boolean;
  onStop: () => void;
  onExplain: () => void;
  onNavigate?: () => void;
}

const count = (key: 'ask.judgement.daysLeft' | 'ask.judgement.days', days: number): MessageKey => (days === 1 ? `${key}One` : key);

/** The model's text, with the keys of the tasks below turned into links to them. */
function ExplanationText({ text, tasks, onNavigate }: { text: string; tasks: readonly AnswerTask[]; onNavigate?: () => void }) {
  const href = useTaskHref();
  const byKey = new Map(tasks.flatMap((task) => (task.key ? [[task.key, task] as const] : [])));
  const escaped = [...byKey.keys()].map((key) => key.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'));
  const parts = escaped.length ? text.split(new RegExp(`(?<![\\w-])(${escaped.join('|')})(?![\\w-])`)) : [text];
  return (
    <p className="mb-1 whitespace-pre-line [overflow-wrap:anywhere]">
      {parts.map((part, index) => {
        const task = byKey.get(part);
        return task ? (
          <Link key={index} to={href(task.boardId, task.id)} onClick={onNavigate} className="whitespace-nowrap font-bold text-[var(--df-brand)] underline underline-offset-2">
            {part}
          </Link>
        ) : part;
      })}
    </p>
  );
}

function ExplanationBox({ explanation, tasks, onStop, onExplain, onNavigate }: {
  explanation: Explanation;
  tasks: readonly AnswerTask[];
  onStop: () => void;
  onExplain: () => void;
  onNavigate?: () => void;
}) {
  const { t } = useI18n();
  const retry = <button type="button" className={clsx(BUTTON_CLASS, 'mt-1')} onClick={onExplain}>{t('ask.retry')}</button>;

  switch (explanation.state) {
    case 'loading':
      return (
        <>
          <p className="mb-1 text-[var(--df-ink-muted)]">
            {tasks.length === 0 ? t('ask.judgement.waitingNone')
              : t(tasks.length === 1 ? 'ask.judgement.waitingOne' : 'ask.judgement.waiting', { count: tasks.length })}
          </p>
          <button type="button" className={BUTTON_CLASS} onClick={onStop}>{t('ask.judgement.stop')}</button>
        </>
      );
    case 'stopped':
      return <p className="mb-1">{t('ask.judgement.stopped')}</p>;
    case 'limited':
      return (
        <>
          <p className="mb-1 font-bold">{t('ask.limit.title')} <Countdown until={explanation.until} />.</p>
          <p className="mb-1">{t('ask.judgement.limitedNote')}</p>
          {retry}
        </>
      );
    case 'failed':
      return (
        <>
          <p className="mb-1">{t('ask.judgement.failed')}</p>
          {retry}
        </>
      );
    case 'done': {
      const used = explanation.taskKeys.length;
      return (
        <>
          <ExplanationText text={explanation.text} tasks={tasks} onNavigate={onNavigate} />
          <p className="text-xs leading-normal text-[var(--df-ink-muted)]">
            {used === 0 ? t('ask.judgement.sourceNone') : t(used === 1 ? 'ask.judgement.sourceOne' : 'ask.judgement.source', { count: used })}
          </p>
        </>
      );
    }
  }
}

/** Figures and tasks come from code and stay; only the box in between waits for the model. */
export function AskJudgement({ figures, gitKnown, explanation, showBoard, onStop, onExplain, onNavigate }: Props) {
  const { t } = useI18n();
  const points = figures.unit === 'POINTS';
  const days = figures.daysLeft;
  const end = figures.endDate ? formatDay(figures.endDate) : '';
  const cells = [
    [`${figures.done}/${figures.total}`, t(points ? 'ask.judgement.donePoints' : 'ask.judgement.doneTasks')],
    [String(figures.doneLast7Days), t(points ? 'ask.judgement.recentPoints' : 'ask.judgement.recentTasks')],
    end && days !== undefined
      ? [t(count('ask.judgement.days', days), { days }), t('ask.judgement.until', { date: end })]
      : ['—', t('ask.judgement.noEnd')],
  ];

  return (
    <>
      <p className={CONCLUSION_CLASS}>
        {t(points ? 'ask.judgement.points' : 'ask.judgement.tasks', {
          sprint: figures.sprintName, left: figures.total - figures.done, total: figures.total,
        })}
        {days === undefined ? '.' : days === 0 ? t('ask.judgement.over') : t(count('ask.judgement.daysLeft', days), { days })}
      </p>
      <div className="mb-3 grid grid-cols-3 gap-2.5 border-y border-[var(--df-border)] py-2.5">
        {cells.map(([value, label]) => (
          <div key={label} className="text-xs leading-normal text-[var(--df-ink-muted)]">
            <b className="block text-[19px] font-bold leading-[1.25] tabular-nums text-[var(--df-ink)]">{value}</b>
            {label}
          </div>
        ))}
      </div>
      <GitUnknown known={gitKnown} />
      {!explanation && (
        <button type="button" className={clsx(BUTTON_CLASS, 'mb-3')} onClick={onExplain}>{t('ask.judgement.explain')}</button>
      )}
      {explanation && (
        <div className="mb-3 rounded-[10px] bg-[var(--df-surface-subtle)] px-[13px] py-[11px]">
          <ExplanationBox explanation={explanation} tasks={figures.atRisk} onStop={onStop} onExplain={onExplain} onNavigate={onNavigate} />
        </div>
      )}
      <AskTaskList tasks={figures.atRisk} showBoard={showBoard} onNavigate={onNavigate} />
    </>
  );
}
