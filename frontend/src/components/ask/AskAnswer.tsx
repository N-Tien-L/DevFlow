import clsx from 'clsx';
import { useI18n, type MessageKey } from '../../i18n/I18nProvider';
import type { AnswerList, FilterField, ProjectAnswer, ProjectFilter } from '../../types/ask';
import { AskChanges } from './AskChanges';
import { AskChips } from './AskChips';
import { valueLabel } from './askFormat';
import { AskJudgement } from './AskJudgement';
import { AskTaskList } from './AskTaskList';
import { BUTTON_CLASS, CONCLUSION_CLASS, Countdown, GitUnknown, MUTED_CLASS } from './askShared';
import type { Turn } from './askTurn';

export interface AnswerActions {
  /** A question asked by a button: the text is shown, the filter is what gets sent when there is one. */
  onAsk: (question: string, filter?: ProjectFilter) => void;
  /** Changes a condition of this answer, in place. */
  onReplace: (filter: ProjectFilter, changed: FilterField[]) => void;
  /** Sends the last request of this turn again. */
  onRetry: () => void;
  onStop: () => void;
  onExplain: () => void;
  onNavigate?: () => void;
}

interface Props extends AnswerActions {
  turn: Turn;
  answer: ProjectAnswer;
  /** Set when the board of this answer is on screen. */
  onFilterBoard?: () => void;
}

function conclusionKey(list: AnswerList): MessageKey {
  if (list.total === 0) return 'ask.list.none';
  const one = list.total === 1;
  if (list.overdue === 0) return one ? 'ask.list.totalOne' : 'ask.list.total';
  if (list.overdue >= list.total) return one ? 'ask.list.allOverdueOne' : 'ask.list.allOverdue';
  return 'ask.list.someOverdue';
}

function ListAnswer({ turn, answer, onReplace, onFilterBoard, onNavigate }: Props) {
  const { t } = useI18n();
  const list = answer.list!;
  // While a change is on its way the chips show what was asked for, so that a second change builds on the first.
  const filter = turn.busy && turn.request.filter ? turn.request.filter : list.filter;

  return (
    <>
      <p className={CONCLUSION_CLASS}>{t(conclusionKey(list), { total: list.total, overdue: list.overdue })}</p>
      <AskChips filter={filter} changed={turn.changed} choices={list.choices} onChange={onReplace} />
      {answer.ai.state === 'USED' && <p className={MUTED_CLASS}>{t('ask.list.readByAi')}</p>}
      {(list.total > 0 || list.filter.code !== undefined) && <GitUnknown known={answer.gitKnown} />}
      <AskTaskList tasks={list.tasks} showBoard={turn.request.boardId === undefined} onNavigate={onNavigate} />
      {list.total > list.tasks.length && <p className={MUTED_CLASS}>{t('ask.list.capped', { shown: list.tasks.length })}</p>}
      {list.total === 0 && list.drops.length > 0 && (
        <>
          <p className="mb-2.5">{t('ask.list.drops')}</p>
          <div className="flex flex-wrap gap-2">
            {list.drops.map((drop) => (
              <button
                key={drop.field}
                type="button"
                className={BUTTON_CLASS}
                onClick={() => {
                  const next = { ...list.filter };
                  delete next[drop.field];
                  onReplace(next, []);
                }}
              >
                {t(drop.total === 1 ? 'ask.list.dropOne' : 'ask.list.drop', {
                  label: valueLabel(t, drop.field, list.filter[drop.field] ?? '', list.choices), total: drop.total,
                })}
              </button>
            ))}
          </div>
        </>
      )}
      {onFilterBoard && <button type="button" className={BUTTON_CLASS} onClick={onFilterBoard}>{t('ask.list.filterBoard')}</button>}
    </>
  );
}

/** "Two people are called Bảo" when every option is a person with that last name, otherwise a neutral question. */
function ChoiceAnswer({ answer, onReplace }: Props) {
  const { t } = useI18n();
  const options = answer.options ?? [];
  const names = options.map((option) => option.label.trim().split(/\s+/).at(-1) ?? '');
  const samePeople = options.length > 1 && options.every((option) => option.filter.assignee !== undefined)
    && names.every((name) => name === names[0]);

  return (
    <>
      <p className={CONCLUSION_CLASS}>
        {samePeople
          ? t('ask.choice.samePeople', { count: options.length === 2 ? t('ask.choice.two') : options.length, name: names[0] })
          : t('ask.choice.other')}
      </p>
      <div className="flex flex-wrap gap-2">
        {options.map((option) => (
          <button
            key={`${option.label}-${JSON.stringify(option.filter)}`}
            type="button"
            className={BUTTON_CLASS}
            onClick={() => onReplace(option.filter, option.filter.assignee !== undefined ? ['assignee'] : [])}
          >
            {option.label}
          </button>
        ))}
      </div>
    </>
  );
}

function Suggestions({ items, onAsk }: { items: [MessageKey, MessageKey, ProjectFilter?][]; onAsk: Props['onAsk'] }) {
  const { t } = useI18n();
  return (
    <div className="flex flex-wrap gap-2">
      {items.map(([label, question, filter]) => (
        <button key={label} type="button" className={BUTTON_CLASS} onClick={() => onAsk(t(question), filter)}>{t(label)}</button>
      ))}
    </div>
  );
}

const OVERDUE: [MessageKey, MessageKey, ProjectFilter] = ['ask.unknown.overdue', 'ask.home.overdueQuestion', { due: 'OVERDUE' }];
const CHANGES: [MessageKey, MessageKey] = ['ask.unknown.changes', 'ask.unknown.changesQuestion'];
const SPRINT: [MessageKey, MessageKey] = ['ask.unknown.sprint', 'ask.unknown.sprintQuestion'];

const MISSING = {
  REVIEWERS: {
    title: 'ask.missing.reviewers',
    detail: 'ask.missing.reviewersDetail',
    items: [
      ['ask.missing.openPrs', 'ask.missing.openPrsQuestion', { code: 'PR_OPEN' }],
      ['ask.missing.inReview', 'ask.missing.inReviewQuestion', { status: 'IN_REVIEW' }],
    ],
  },
  SPRINT: { title: 'ask.missing.sprint', detail: 'ask.missing.sprintDetail', items: [OVERDUE, CHANGES] },
  PERSON: {
    title: 'ask.missing.person',
    detail: 'ask.missing.personDetail',
    items: [['ask.home.unassigned', 'ask.home.unassignedQuestion', { assignee: 'none', status: 'OPEN' }]],
  },
} satisfies Record<string, { title: MessageKey; detail: MessageKey; items: [MessageKey, MessageKey, ProjectFilter?][] }>;

function Kind(props: Props) {
  const { t } = useI18n();
  const { turn, answer, onAsk, onRetry, onStop, onExplain, onNavigate } = props;

  switch (answer.kind) {
    case 'LIST':
      return <ListAnswer {...props} />;
    case 'CHANGES': {
      const changes = answer.changes!;
      return (
        <>
          <p className={CONCLUSION_CLASS}>
            {changes.items.length === 0 && !changes.more && changes.completed + changes.ciFailed === 0 ? t('ask.changes.none')
              : t(answer.gitKnown ? 'ask.changes.summary' : 'ask.changes.summaryNoCi', { completed: changes.completed, ciFailed: changes.ciFailed })}
          </p>
          <GitUnknown known={answer.gitKnown} />
          <AskChanges items={changes.items} onNavigate={onNavigate} />
          {changes.more && <p className={MUTED_CLASS}>{t('ask.changes.more')}</p>}
        </>
      );
    }
    case 'JUDGEMENT':
      return (
        <AskJudgement
          figures={answer.figures!}
          gitKnown={answer.gitKnown}
          explanation={turn.explanation}
          showBoard={turn.request.boardId === undefined}
          onStop={onStop}
          onExplain={onExplain}
          onNavigate={onNavigate}
        />
      );
    case 'CHOICE':
      return <ChoiceAnswer {...props} />;
    case 'MISSING': {
      const missing = MISSING[answer.missing ?? 'REVIEWERS'];
      return (
        <>
          <p className={CONCLUSION_CLASS}>{t(missing.title)}</p>
          <p className="mb-2.5">{t(missing.detail)}</p>
          <Suggestions items={missing.items as [MessageKey, MessageKey, ProjectFilter?][]} onAsk={onAsk} />
        </>
      );
    }
    case 'GREETING':
      return <p className={CONCLUSION_CLASS}>{t('ask.greeting')}</p>;
    case 'UNKNOWN':
    case 'PLAN':
      return (
        <>
          <p className={CONCLUSION_CLASS}>{t('ask.unknown.title')}</p>
          {answer.notUnderstood && <p className="mb-2.5 [overflow-wrap:anywhere]">{t('ask.unknown.rest', { rest: answer.notUnderstood })}</p>}
          {answer.ai.state === 'UNAVAILABLE' && <p className="mb-2.5">{t('ask.unknown.unavailable')}</p>}
          {turn.aiBackAt !== undefined && <AiLimit until={turn.aiBackAt} onRetry={onRetry} />}
          <p className="mb-2.5">{t('ask.unknown.hint')}</p>
          <Suggestions items={[OVERDUE, CHANGES, SPRINT]} onAsk={onAsk} />
        </>
      );
    default:
      return null;
  }
}

/** The wait for the next AI turn; afterwards the same question can be sent again. */
function AiLimit({ until, onRetry }: { until: number; onRetry: () => void }) {
  const { t } = useI18n();
  return (
    <div className="mb-2.5">
      <p className="mb-1 font-bold">{t('ask.limit.title')} <Countdown until={until} />.</p>
      <button type="button" className={BUTTON_CLASS} onClick={onRetry}>{t('ask.unknown.again')}</button>
    </div>
  );
}

export function AskAnswer(props: Props) {
  return (
    <div className={clsx(props.turn.busy && 'opacity-60')} aria-busy={props.turn.busy || undefined}>
      <Kind {...props} />
    </div>
  );
}
