import { useEffect, useRef, useState, type ComponentProps, type MouseEvent } from 'react';
import { Link } from 'react-router-dom';
import clsx from 'clsx';
import type { ApiRequest } from '../../api/boardApi';
import { planWork, PLAN_UNREADABLE } from '../../api/planningApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useCountdown } from '../../hooks/useCountdown';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import {
  PLAN_MAX_ANSWER_LENGTH,
  PLAN_MAX_QUESTION_LENGTH,
  PLAN_MAX_REQUEST_LENGTH,
  type CreatedPlanTask,
  type ProposedPlanTask,
  type TaskPlan,
  type TaskPlanRequest,
} from '../../types/planning';
import { LeaveGuard } from '../board/LeaveGuard';
import type { Translate } from '../../utils/translate';
import { Countdown, useTaskHref } from '../ask/askShared';
import { linkClass, primaryButtonClass, secondaryButtonClass } from '../auth/FormControls';
import { ToolDialog } from '../board/ToolDialog';
import { InlineConfirm } from '../common/InlineConfirm';
import { StatusCategoryBadge } from '../common/UiPrimitives';
import { isPlainLeftClick } from '../layout/plainClick';
import { PlanReview, type ReviewGuard } from './PlanReview';
import { ALERT_CLASS, FIELD_CLASS } from './planningStyles';

export interface PlanTasksModalProps {
  request: ApiRequest;
  workspaceId: string;
  /** Where the tasks go. Without it the user chooses a board in the review. */
  boardId?: string;
  initialRequest?: string;
  /** Tasks proposed elsewhere, which go straight to the review. */
  initialTasks?: ProposedPlanTask[];
  /** The task being split, when the plan replaces it. */
  taskId?: string;
  onClose(): void;
  onCreated?(tasks: CreatedPlanTask[]): void;
}

function planErrorMessage(reason: unknown, t: Translate, task: boolean): string {
  if (reason instanceof ApiError && reason.status === 0) return t('planning.error.noAnswer');
  switch (problemCode(reason)) {
    case 'AI_FEATURE_DISABLED': return t('planning.error.off');
    case 'BOARD_NOT_FOUND': return t('planning.error.boardGone');
    case 'TASK_NOT_FOUND': return t('planning.error.taskGone');
    case 'TASK_ARCHIVED': return t('planning.error.taskArchived');
    case 'PROJECT_DATA_UNAVAILABLE': return task ? t('planning.error.taskUnreadable') : t('planning.error.failed');
    case 'AI_RATE_LIMITED':
    case AuthErrorCode.RateLimitExceeded: return t('planning.error.limit');
    case 'AI_PROVIDER_UNAVAILABLE': return t('planning.error.provider');
    case PLAN_UNREADABLE: return t('planning.error.badAnswer');
    default:
      return reason instanceof ApiError && reason.status === 502 ? t('planning.error.badModel') : t('planning.error.failed');
  }
}

/** Plans work from a request: similar tasks or questions first, then one table to review. Nothing is sent before a click. */
export function PlanTasksModal({ request, workspaceId, boardId, initialRequest = '', initialTasks, taskId, onClose, onCreated }: PlanTasksModalProps) {
  const { t, locale } = useI18n();
  const taskHref = useTaskHref();
  const [text, setText] = useState(initialRequest);
  const [plan, setPlan] = useState<TaskPlan | null>(initialTasks?.length ? { kind: 'TASKS', tasks: initialTasks, partialSearch: false } : null);
  const [answers, setAnswers] = useState<string[]>([]);
  const [ignoreSimilar, setIgnoreSimilar] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<{ message: string; until?: number } | null>(null);
  const [done, setDone] = useState<{ boardId: string; tasks: CreatedPlanTask[] } | null>(null);
  const [confirming, setConfirming] = useState(false);
  const wait = useCountdown();
  const controller = useRef<AbortController | null>(null);
  const guard = useRef<ReviewGuard>({ dirty: false, busy: false, unknown: false });
  // Read before the dialog takes the focus, so that closing gives it back.
  const [opener] = useState(() => document.activeElement);

  useEffect(() => () => {
    controller.current?.abort();
    if (opener instanceof HTMLElement && opener.isConnected) opener.focus();
  }, [opener]);

  const reviewing = plan?.kind === 'TASKS' && !done;
  type Held = Parameters<ComponentProps<typeof LeaveGuard>['onBlocked']>[0];
  const [held, setHeld] = useState<Held | null>(null);
  /** The person has agreed to leave, or follows a link that closes the planner. */
  const leaving = useRef(false);

  // The button that was pressed is gone or disabled, so the focus goes to what it brought.
  const body = useRef<HTMLDivElement>(null);
  const shown = useRef<unknown>(plan);
  useEffect(() => {
    const now = done ?? plan;
    if (shown.current === now) return;
    shown.current = now;
    if (now) body.current?.querySelector<HTMLElement>('[data-plan-heading]')?.focus();
  }, [plan, done]);

  const run = async (extra: Pick<TaskPlanRequest, 'answers' | 'ignoreSimilar'>) => {
    if (busy || wait.active || !text.trim()) return;
    const current = new AbortController();
    controller.current = current;
    setBusy(true);
    setError(null);
    try {
      const result = await planWork(request, {
        workspaceId, boardId: boardId ?? null, request: text.trim(), language: locale, ...extra,
        ...(taskId ? { taskId } : {}),
      }, current.signal);
      if (current.signal.aborted) return;
      setPlan(result);
      setIgnoreSimilar(extra.ignoreSimilar);
      setAnswers(result.kind === 'QUESTIONS' ? result.questions.map(() => '') : []);
    } catch (reason) {
      if (current.signal.aborted) return;
      const seconds = retryAfterSeconds(reason);
      if (seconds) wait.start(seconds);
      setError({ message: planErrorMessage(reason, t, Boolean(taskId)), until: seconds ? Date.now() + seconds * 1000 : undefined });
    } finally {
      if (controller.current === current) {
        controller.current = null;
        setBusy(false);
      }
    }
  };

  const stop = () => {
    controller.current?.abort();
    controller.current = null;
    setBusy(false);
  };

  const answered = plan?.kind === 'QUESTIONS'
    ? plan.questions
      .map((question, index) => ({ question: question.slice(0, PLAN_MAX_QUESTION_LENGTH), answer: (answers[index] ?? '').trim() }))
      .filter((item) => item.answer)
    : [];

  const planFresh = () => void run({ answers: [], ignoreSimilar: false });
  const planAnyway = () => void run({ answers: [], ignoreSimilar: true });
  const planAnswered = () => void run({ answers: answered, ignoreSimilar });
  const retry = plan?.kind === 'SIMILAR' ? planAnyway : answered.length > 0 ? planAnswered : planFresh;

  const unsaved = () => !leaving.current && !done
    && (reviewing ? guard.current.dirty : answered.length > 0 || text !== initialRequest);

  // Without a dependency list: it reads what the last render knows.
  useEffect(() => {
    const ask = (event: BeforeUnloadEvent) => { if (unsaved()) event.preventDefault(); };
    window.addEventListener('beforeunload', ask);
    return () => window.removeEventListener('beforeunload', ask);
  });

  const requestClose = () => {
    if (guard.current.busy) return;
    if (unsaved()) setConfirming(true);
    else onClose();
  };

  const follow = (event: MouseEvent<HTMLElement>) => {
    if (!isPlainLeftClick(event)) return;
    leaving.current = true;
    onClose();
  };

  return (
    <ToolDialog open title={t('planning.title')} className={reviewing ? 'max-w-6xl' : 'max-w-xl'} onClose={requestClose}>
      <LeaveGuard blocks={unsaved} onBlocked={(blocker) => { setHeld(blocker); setConfirming(true); }} />
      <div ref={body} className="space-y-4">
      {plan?.partialSearch && !done && <p role="status" className="text-xs text-[var(--df-ink-muted)]">{t('planning.partialSearch')}</p>}
      {confirming && (
        // Without `preventDefault`, Escape would also reach the dialog and ask again.
        <div onKeyDownCapture={(event) => { if (event.key === 'Escape') event.preventDefault(); }}>
          <InlineConfirm
            tone="warning"
            title={t('planning.close.title')}
            body={t(guard.current.unknown ? 'planning.close.unknownBody' : 'planning.close.body')}
            confirmLabel={t('planning.close.confirm')}
            onConfirm={() => {
              leaving.current = true;
              onClose();
              held?.proceed();
            }}
            onCancel={() => {
              held?.reset();
              setHeld(null);
              setConfirming(false);
            }}
          />
        </div>
      )}

      {done ? (
        <section className="space-y-3">
          <h3 role="status" tabIndex={-1} data-plan-heading className="text-base font-bold outline-none">{t('planning.done.title', { count: done.tasks.length })}</h3>
          <ul className="space-y-2">
            {done.tasks.map((task) => (
              <li key={task.id} className="min-w-0 [overflow-wrap:anywhere]">
                <Link to={taskHref(done.boardId, task.id)} onClick={follow} className={linkClass}>{`${task.key} ${task.title}`.trim()}</Link>
              </li>
            ))}
          </ul>
          <button type="button" onClick={onClose} className={secondaryButtonClass}>{t('common.close')}</button>
        </section>
      ) : plan?.kind === 'TASKS' ? (
        <>
        {text.trim() && (
          <section className="rounded-xl bg-[var(--df-surface-subtle)] px-3 py-2 text-sm">
            <h3 className="text-xs font-semibold text-[var(--df-ink-muted)]">{t('planning.yourRequest')}</h3>
            <p className="max-h-24 overflow-y-auto whitespace-pre-wrap [overflow-wrap:anywhere]">{text.trim()}</p>
          </section>
        )}
        <PlanReview
          request={request}
          workspaceId={workspaceId}
          boardId={boardId}
          proposed={plan.tasks}
          guard={guard}
          onLink={follow}
          onCreated={(createdBoardId, tasks) => {
            setConfirming(false);
            setDone({ boardId: createdBoardId, tasks });
            onCreated?.(tasks);
          }}
        />
        </>
      ) : (
        <>
          <form
            className="space-y-2"
            onSubmit={(event) => { event.preventDefault(); planFresh(); }}
          >
            <label className="block text-sm font-semibold">
              {t('planning.requestLabel')}
              <textarea
                rows={4}
                value={text}
                maxLength={PLAN_MAX_REQUEST_LENGTH}
                disabled={busy}
                placeholder={t('planning.requestPlaceholder')}
                onChange={(event) => {
                  setText(event.target.value);
                  // Similar tasks belong to the old text; typed answers are kept.
                  if (plan?.kind === 'SIMILAR') setPlan(null);
                }}
                className={clsx(FIELD_CLASS, 'mt-1.5 py-2 font-normal')}
              />
            </label>
            <p className="text-xs text-[var(--df-ink-muted)]">{t('planning.requestHint')}</p>
            <button
              type="submit"
              disabled={busy || wait.active || !text.trim()}
              className={plan ? secondaryButtonClass : primaryButtonClass}
            >
              {t('planning.submit')}
            </button>
          </form>

          {plan?.kind === 'SIMILAR' && (
            <section className="space-y-2">
              <h3 tabIndex={-1} data-plan-heading className="text-sm font-bold outline-none">{t('planning.similar.title')}</h3>
              <ul className="space-y-2">
                {plan.similar.map((task) => (
                  <li key={task.id} className="min-w-0 rounded-xl border border-[var(--df-border)] p-3 text-sm [overflow-wrap:anywhere]">
                    <Link to={taskHref(task.boardId, task.id)} onClick={follow} className={linkClass}>{`${task.key} ${task.title}`.trim()}</Link>
                    <div className="mt-1 flex flex-wrap items-center gap-2 text-xs text-[var(--df-ink-muted)]">
                      {task.status && <StatusCategoryBadge category={task.status} />}
                      <span>{task.boardName}</span>
                    </div>
                  </li>
                ))}
              </ul>
              <button type="button" disabled={busy || wait.active || !text.trim()} onClick={planAnyway} className={primaryButtonClass}>
                {t('planning.similar.anyway')}
              </button>
            </section>
          )}

          {plan?.kind === 'QUESTIONS' && (
            <form className="space-y-3" onSubmit={(event) => { event.preventDefault(); if (answered.length > 0) planAnswered(); }}>
              <h3 tabIndex={-1} data-plan-heading className="text-sm font-bold outline-none">{t('planning.questions.title')}</h3>
              {plan.questions.map((question, index) => (
                <label key={index} className="block text-sm [overflow-wrap:anywhere]">
                  {question}
                  <input
                    value={answers[index] ?? ''}
                    maxLength={PLAN_MAX_ANSWER_LENGTH}
                    disabled={busy}
                    onChange={(event) => setAnswers((all) => all.map((old, at) => (at === index ? event.target.value : old)))}
                    className={clsx(FIELD_CLASS, 'mt-1.5')}
                  />
                </label>
              ))}
              <p className="text-xs text-[var(--df-ink-muted)]">{t('planning.questions.hint')}</p>
              <button type="submit" disabled={busy || wait.active || answered.length === 0 || !text.trim()} className={primaryButtonClass}>
                {t('planning.questions.continue')}
              </button>
            </form>
          )}

          {busy && (
            <div className="flex flex-wrap items-center gap-3">
              <p role="status" className="text-sm text-[var(--df-ink-muted)]">{t('planning.waiting')}</p>
              <button type="button" onClick={stop} className={secondaryButtonClass}>{t('planning.stop')}</button>
            </div>
          )}

          {error && (
            <div className={ALERT_CLASS} role="alert">
              <p>{error.message}</p>
              {error.until && wait.active && <p>{t('planning.error.retryIn')} <Countdown until={error.until} /></p>}
              <button type="button" disabled={busy || wait.active || !text.trim()} onClick={retry} className={secondaryButtonClass}>
                {t('common.retry')}
              </button>
            </div>
          )}
        </>
      )}
      </div>
    </ToolDialog>
  );
}
