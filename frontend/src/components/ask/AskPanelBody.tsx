import clsx from 'clsx';
import { useEffect, useImperativeHandle, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent, type Ref } from 'react';
import { useLocation } from 'react-router-dom';
import { askProject, explainProject } from '../../api/askApi';
import type { ApiRequest } from '../../api/boardApi';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useI18n } from '../../i18n/I18nProvider';
import { useAskStore } from '../../stores/askStore';
import type { FilterField, ProjectFilter, ProjectQuestionRequest } from '../../types/ask';
import { ApiError } from '../../types/board';
import { AskAnswer } from './AskAnswer';
import { filterSummary } from './askFormat';
import { AskHome } from './AskHome';
import { ASK_FIELD_CLASS, ASK_SEND_CLASS, BUTTON_CLASS, Countdown, SCOPE_CLASS } from './askShared';
import type { AskError, Explanation, Turn } from './askTurn';
import { rememberQuestion } from './recentQuestions';

const MAX_QUESTION_LENGTH = 500;
/** Wait assumed when a limit answer names none. */
const DEFAULT_WAIT_SECONDS = 60;

export interface AskPanelHandle {
  /** Clears the answers and shows the first screen; the drawer's home button calls it through `ref`. */
  goHome(): void;
}

interface Props {
  workspaceId: string;
  /** Owner of the recent questions, because a browser can be shared. */
  userId: string;
  board: { id: string; name: string } | null;
  request: ApiRequest;
  /** The open task, offered as a third scope. */
  task?: { key: string; onSelect(): void };
  /** Where the panel starts. A new object with a question asks it. */
  start?: { scope: 'board' | 'all'; question?: string };
  /** The start was used and must not come again when the panel is mounted anew. */
  onStarted?(): void;
  onChat(question: string): void;
  onPlan?(request?: string): void;
  onNavigate?(): void;
  inputRef?: Ref<HTMLTextAreaElement>;
  ref?: Ref<AskPanelHandle>;
}

// At least a second, so that a limit answer with no wait cannot make the automatic retry spin.
const waitUntil = (seconds: number | undefined) => Date.now() + Math.max(1, seconds ?? DEFAULT_WAIT_SECONDS) * 1000;

const isLimit = (reason: unknown) => (reason instanceof ApiError && reason.status === 429) || problemCode(reason) === 'AI_RATE_LIMITED';

function askError(reason: unknown): AskError {
  if (isLimit(reason)) return { key: 'ask.error.tooFast', until: waitUntil(retryAfterSeconds(reason)) };
  if (problemCode(reason) === 'AI_PROVIDER_UNAVAILABLE') return { key: 'ask.error.unavailable' };
  const status = reason instanceof ApiError ? reason.status : undefined;
  return { key: status === 404 ? 'ask.error.notFound' : status === 403 ? 'ask.error.forbidden' : 'ask.error.failed' };
}

function browserTimeZone(): string | undefined {
  const zone = Intl.DateTimeFormat().resolvedOptions().timeZone;
  // A browser that does not know its zone says so with this name, which the server would refuse.
  return !zone || zone === 'Etc/Unknown' ? undefined : zone;
}

/** Content of the "Ask the project" panel: scope switch, log and input. The drawer around it is the caller's. */
export function AskPanelBody({ workspaceId, userId, board, request, task, start, onStarted, onChat, onPlan, onNavigate, inputRef, ref }: Props) {
  const { t, locale } = useI18n();
  const { pathname } = useLocation();
  const [scope, setScope] = useState<'board' | 'all'>(start?.scope ?? 'board');
  const [turns, setTurns] = useState<Turn[]>([]);
  /** Changes with every "go home", so that the first screen is read again. */
  const [homeVisit, setHomeVisit] = useState(0);
  const [text, setText] = useState('');
  const logRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement | null>(null);
  const lastIdRef = useRef(0);
  /** Requests in flight: `q<id>` for an answer, `x<id>` for an explanation. */
  const controllers = useRef(new Map<string, AbortController>());
  const boardId = scope === 'board' ? board?.id : undefined;
  const timeZone = browserTimeZone();

  const abort = (key: string) => {
    controllers.current.get(key)?.abort();
    controllers.current.delete(key);
  };
  const begin = (key: string) => {
    abort(key);
    const controller = new AbortController();
    controllers.current.set(key, controller);
    return controller.signal;
  };

  useEffect(() => {
    const running = controllers.current;
    return () => running.forEach((controller) => controller.abort());
  }, []);

  const patch = (id: number, change: Partial<Turn>) =>
    setTurns((current) => current.map((turn) => (turn.id === id ? { ...turn, ...change } : turn)));

  const explain = (id: number, body: ProjectQuestionRequest) => {
    const signal = begin(`x${id}`);
    const set = (explanation: Explanation) => patch(id, { explanation });
    set({ state: 'loading' });
    explainProject(request, body, signal).then(
      (result) => { if (!signal.aborted) set({ state: 'done', ...result }); },
      (reason: unknown) => {
        if (signal.aborted) return;
        set(isLimit(reason) ? { state: 'limited', until: waitUntil(retryAfterSeconds(reason)) } : { state: 'failed' });
      },
    );
  };

  /** Sends `body` for a turn. `changed` marks conditions the reader changed; otherwise the server says which. */
  const run = (id: number, question: string, body: ProjectQuestionRequest, changed?: FilterField[]) => {
    const signal = begin(`q${id}`);
    abort(`x${id}`);
    patch(id, { request: body, busy: true, error: undefined });
    askProject(request, body, signal).then(
      (answer) => {
        if (signal.aborted) return;
        if (answer.kind === 'CHAT') {
          setTurns((current) => current.filter((turn) => turn.id !== id));
          onChat(question);
          return;
        }
        if (answer.kind === 'PLAN' && onPlan) {
          setTurns((current) => current.filter((turn) => turn.id !== id));
          setText(question);
          onPlan(question);
          return;
        }
        patch(id, {
          answer,
          busy: false,
          changed: changed ?? answer.list?.changed ?? [],
          aiBackAt: answer.ai.state === 'LIMITED' ? waitUntil(answer.ai.retryAfterSeconds) : undefined,
          explanation: undefined,
        });
        // One question uses one AI turn: after a turn was used to read it, the reader asks for the explanation.
        // The sprint whose figures are shown is the one to explain.
        if (answer.figures && answer.ai.state === 'NOT_USED') explain(id, { ...body, filter: { sprint: answer.figures.sprintId } });
      },
      (reason: unknown) => { if (!signal.aborted) patch(id, { busy: false, error: askError(reason) }); },
    );
  };

  const ask = (question: string, filter?: ProjectFilter, within = scope) => {
    const boardId = within === 'board' ? board?.id : undefined;
    const asked = question.trim();
    if (!asked) return;
    // A new question replaces one that still waits for its first answer.
    const waiting = turns.filter((turn) => turn.busy && !turn.answer);
    waiting.forEach((turn) => abort(`q${turn.id}`));
    const previous = [...turns].reverse().find((turn) => turn.answer?.kind === 'LIST'
      && turn.request.workspaceId === workspaceId && turn.request.boardId === boardId)?.answer?.list?.filter;
    const body: ProjectQuestionRequest = {
      workspaceId,
      ...(boardId ? { boardId } : {}),
      ...(filter ? { filter } : { question: asked, ...(previous ? { previous } : {}) }),
      ...(timeZone ? { timeZone } : {}),
      language: locale,
    };
    const id = ++lastIdRef.current;
    setTurns((current) => [
      ...current.filter((turn) => !waiting.some((old) => old.id === turn.id)),
      { id, question: asked, request: body, busy: true, changed: [] },
    ]);
    rememberQuestion(`${userId}.${workspaceId}`, asked);
    run(id, asked, body);
    textareaRef.current?.focus();
  };

  useEffect(() => {
    if (!start) return undefined;
    let gone = false;
    // After this effect, because StrictMode ends the first one at once and with it the question.
    queueMicrotask(() => {
      if (gone) return;
      onStarted?.();
      setScope(start.scope);
      if (start.question) ask(start.question, undefined, start.scope);
    });
    return () => { gone = true; };
    // Only a new start asks.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [start]);

  /** The same answer with other conditions: a filter runs as it is, without any interpretation. */
  const replace = (turn: Turn, filter: ProjectFilter, changed: FilterField[]) => {
    const body = { ...turn.request, filter };
    delete body.question;
    delete body.previous;
    run(turn.id, turn.question, body, changed);
  };

  useImperativeHandle(ref, () => ({
    goHome: () => {
      controllers.current.forEach((controller) => controller.abort());
      controllers.current.clear();
      setTurns([]);
      setHomeVisit((visit) => visit + 1);
    },
  }), []);

  const last = turns.at(-1);
  const lastId = last?.id;
  const lastAnswered = Boolean(last?.answer);
  // The newest question goes to the top of the log, the first screen starts at its own top.
  useLayoutEffect(() => {
    const log = logRef.current;
    if (!log) return;
    const turn = log.querySelector<HTMLElement>(`[data-turn="${lastId}"]`);
    log.scrollTop = turn ? turn.offsetTop - 12 : 0;
  }, [lastId, lastAnswered]);

  useLayoutEffect(() => {
    const input = textareaRef.current;
    if (!input) return;
    input.style.height = 'auto';
    if (text) input.style.height = `${Math.min(input.scrollHeight + 2, 110)}px`;
  }, [text]);

  const submit = (event?: FormEvent) => {
    event?.preventDefault();
    if (!text.trim()) return;
    ask(text);
    setText('');
  };

  const onKeyDown = (event: KeyboardEvent<HTMLTextAreaElement>) => {
    // Enter also confirms a word of an input method; that one must not send.
    if (event.key !== 'Enter' || event.shiftKey || event.nativeEvent.isComposing || event.keyCode === 229) return;
    event.preventDefault();
    submit();
  };

  const filterBoard = (turn: Turn) => {
    const list = turn.answer?.list;
    // Only for the board on screen, and only when the answer holds every match.
    if (!list || !turn.request.boardId || pathname !== `/boards/${turn.request.boardId}`
      || list.tasks.length === 0 || list.total > list.tasks.length) return undefined;
    return () => {
      useAskStore.getState().setFilter({
        boardId: turn.request.boardId!,
        taskIds: list.tasks.map((task) => task.id),
        label: filterSummary(t, list.filter, list.choices),
      });
      // On a phone the panel covers the board.
      if (window.matchMedia?.('(max-width: 700px)').matches) onNavigate?.();
    };
  };

  const scopes = [...(board ? [['board', board.name] as const] : []), ['all', t('ask.scopeAll')] as const];

  return (
    <div className="flex min-h-0 flex-1 flex-col text-sm font-normal normal-nums leading-normal">
      <div role="group" aria-label={t('ask.scopeLabel')} className="flex items-center gap-1 border-b border-[var(--df-border)] px-[18px] py-2 text-[13px] text-[var(--df-ink-muted)]">
        <span>{t('ask.scopeIn')}</span>
        {task && (
          <button type="button" aria-pressed={false} onClick={task.onSelect} className={clsx(SCOPE_CLASS, 'text-[var(--df-ink-secondary)]')}>
            {task.key}
          </button>
        )}
        {scopes.map(([key, label]) => {
          const pressed = key === (board ? scope : 'all');
          return (
            <button
              key={key}
              type="button"
              aria-pressed={pressed}
              onClick={() => setScope(key)}
              className={clsx(SCOPE_CLASS, pressed ? 'bg-[var(--df-tint)] font-bold text-[var(--df-on-tint)]' : 'text-[var(--df-ink-secondary)]')}
            >
              {label}
            </button>
          );
        })}
      </div>

      <div ref={logRef} aria-live="polite" className="relative min-h-0 flex-1 overflow-y-auto overscroll-contain px-[18px] pb-5 pt-4">
        {turns.length === 0 ? (
          <>
            <AskHome key={homeVisit} request={request} workspaceId={workspaceId} userId={userId} boardId={boardId} timeZone={timeZone} onAsk={ask} onNavigate={onNavigate} />
            {onPlan && <button type="button" onClick={() => onPlan()} className={BUTTON_CLASS}>{t('planning.open')}</button>}
          </>
        ) : turns.map((turn) => (
          <article key={turn.id} data-turn={turn.id} className="mb-[26px]">
            <p className="mb-3 ml-auto w-fit max-w-[85%] rounded-[12px_12px_3px_12px] bg-[var(--df-tint)] px-[13px] py-2 font-semibold text-[var(--df-on-tint)] [overflow-wrap:anywhere]">
              {turn.question}
            </p>
            {turn.answer && (
              <AskAnswer
                turn={turn}
                answer={turn.answer}
                onAsk={ask}
                onReplace={(filter, changed) => replace(turn, filter, changed)}
                onRetry={() => run(turn.id, turn.question, turn.request)}
                onStop={() => { abort(`x${turn.id}`); patch(turn.id, { explanation: { state: 'stopped' } }); }}
                onExplain={() => explain(turn.id, { ...turn.request, filter: { sprint: turn.answer?.figures?.sprintId } })}
                onFilterBoard={filterBoard(turn)}
                onNavigate={onNavigate}
              />
            )}
            {turn.busy && !turn.answer && <p className="text-[var(--df-ink-muted)]">{t('ask.loading')}</p>}
            {turn.error && (
              <div role="alert" className="mt-2">
                <p className="mb-2">
                  {t(turn.error.key)}
                  {turn.error.until !== undefined && <> {t('ask.error.retryIn')} <Countdown until={turn.error.until} />.</>}
                </p>
                <button
                  type="button"
                  className={BUTTON_CLASS}
                  // A changed condition that failed is sent again with its mark.
                  onClick={() => run(turn.id, turn.question, turn.request, turn.answer ? turn.changed : undefined)}
                >
                  {t('ask.retry')}
                </button>
              </div>
            )}
          </article>
        ))}
      </div>

      <form onSubmit={submit} className="border-t border-[var(--df-border)] px-3.5 pb-[max(0.875rem,env(safe-area-inset-bottom))] pt-3">
        <div className="flex items-end gap-2">
          <textarea
            ref={(element) => {
              textareaRef.current = element;
              if (typeof inputRef === 'function') inputRef(element);
              else if (inputRef) inputRef.current = element;
            }}
            value={text}
            rows={1}
            maxLength={MAX_QUESTION_LENGTH}
            aria-label={t('ask.inputLabel')}
            placeholder={t('ask.placeholder')}
            onChange={(event) => setText(event.target.value)}
            onKeyDown={onKeyDown}
            className={ASK_FIELD_CLASS}
          />
          <button type="submit" className={ASK_SEND_CLASS}>
            {t('ask.send')}
          </button>
        </div>
      </form>
    </div>
  );
}
