import { useEffect, useId, useRef, useState } from 'react';
import { problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { createTaskSummary, fetchSavedTaskSummary } from '../../api/taskHelpApi';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError } from '../../types/board';
import type { SavedTaskSummary } from '../../types/taskHelp';
import { formatWhen } from '../ask/askFormat';
import { BUTTON_CLASS, Countdown, HEADING_CLASS, MUTED_CLASS } from '../ask/askShared';
import type { TaskCardProps } from './TaskBlockersCard';

/** While somebody else makes the summary, it is read again this often and this many times. */
const POLL_MS = 3_000;
const MAX_POLLS = 40;
/** Wait assumed when a limit answer names none. */
const DEFAULT_WAIT_SECONDS = 60;

type Failure = { kind: 'limited'; until: number } | { kind: 'noInput' | 'failed' };

function failure(reason: unknown): Failure {
  if ((reason instanceof ApiError && reason.status === 429) || problemCode(reason) === 'AI_RATE_LIMITED') {
    return { kind: 'limited', until: Date.now() + (retryAfterSeconds(reason) ?? DEFAULT_WAIT_SECONDS) * 1000 };
  }
  return { kind: problemCode(reason) === 'AI_SUMMARY_NO_INPUT' ? 'noInput' : 'failed' };
}

function Items({ title, items }: { title: string; items: string[] }) {
  if (items.length === 0) return null;
  return (
    <>
      <h4 className="mb-1 text-[13px] font-bold tracking-normal">{title}</h4>
      <ul className="mb-2.5 list-disc pl-5 [overflow-wrap:anywhere]">
        {items.map((item, index) => <li key={index}>{item}</li>)}
      </ul>
    </>
  );
}

/** The summary everybody on the task shares. It is made only by a click. Keyed by task and language in `TaskHelpPanel`. */
export function TaskSummaryCard({ taskId, request }: TaskCardProps) {
  const { t, locale } = useI18n();
  const heading = useId();
  const [saved, setSaved] = useState<SavedTaskSummary | null>(null);
  const [readFailed, setReadFailed] = useState(false);
  const [attempt, setAttempt] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<Failure | null>(null);
  const [gaveUp, setGaveUp] = useState(false);
  const posting = useRef<AbortController | null>(null);
  const generating = saved?.state === 'GENERATING';

  useEffect(() => () => posting.current?.abort(), []);

  useEffect(() => {
    const controller = new AbortController();
    setSaved(null);
    setReadFailed(false);
    setGaveUp(false);
    fetchSavedTaskSummary(request, taskId, locale, controller.signal).then(
      (result) => { if (!controller.signal.aborted) setSaved(result); },
      () => { if (!controller.signal.aborted) setReadFailed(true); },
    );
    return () => controller.abort();
  }, [attempt, locale, request, taskId]);

  useEffect(() => {
    if (!generating) return;
    const controller = new AbortController();
    let timer: number | undefined;
    let polls = 0;
    const next = () => {
      if (polls >= MAX_POLLS) { setGaveUp(true); return; }
      timer = window.setTimeout(() => {
        polls += 1;
        fetchSavedTaskSummary(request, taskId, locale, controller.signal).then(
          (result) => {
            if (controller.signal.aborted) return;
            setSaved(result);
            if (result.state === 'GENERATING') next();
          },
          // A failed read is only one lost turn.
          () => { if (!controller.signal.aborted) next(); },
        );
      }, POLL_MS);
    };
    next();
    return () => {
      controller.abort();
      window.clearTimeout(timer);
    };
  }, [generating, locale, request, taskId]);

  const create = () => {
    const controller = new AbortController();
    posting.current = controller;
    setBusy(true);
    setError(null);
    setGaveUp(false);
    createTaskSummary(request, taskId, locale, controller.signal).then(
      (result) => {
        if (controller.signal.aborted) return;
        setSaved(result);
        setBusy(false);
      },
      (reason: unknown) => {
        if (controller.signal.aborted) return;
        setError(failure(reason));
        setBusy(false);
      },
    );
  };

  const when = saved?.createdAt ? formatWhen(t, saved.createdAt, locale) : '';
  const canCreate = saved !== null && !generating && (saved.state === 'NONE' || saved.stale);

  return (
    <section aria-labelledby={heading}>
      <h3 id={heading} className={HEADING_CLASS}>{t('taskHelp.summary.title')}</h3>

      {/* Always present, so that a screen reader hears what appears in it. */}
      <div aria-live="polite">
        {!saved && !readFailed && <p className="mb-2.5">{t('taskHelp.loading')}</p>}
        {readFailed && <p className="mb-2">{t('taskHelp.summary.readFailed')}</p>}
        {generating && <p className="mb-2.5">{t(gaveUp ? 'taskHelp.summary.slow' : 'taskHelp.summary.generating')}</p>}
        {busy && <p className="mb-2.5">{t('taskHelp.summary.busy')}</p>}
        {saved?.stale && <p className="mb-2.5 font-bold">{t('taskHelp.summary.stale')}</p>}
        {error?.kind === 'limited' && (
          <p className="mb-2 font-bold">{t('taskHelp.summary.limit')} <Countdown key={error.until} until={error.until} />.</p>
        )}
        {error && error.kind !== 'limited' && <p className="mb-2.5">{t(`taskHelp.summary.${error.kind}`)}</p>}
      </div>

      {saved?.overview && (
        <>
          <p className="mb-2.5 whitespace-pre-line [overflow-wrap:anywhere]">{saved.overview}</p>
          <Items title={t('taskHelp.summary.decisions')} items={saved.decisions} />
          <Items title={t('taskHelp.summary.openQuestions')} items={saved.openQuestions} />
          <Items title={t('taskHelp.summary.nextActions')} items={saved.nextActions} />
          {when && <p className={MUTED_CLASS}>{t('taskHelp.summary.madeAt', { when })}</p>}
        </>
      )}

      {readFailed && (
        <button type="button" className={BUTTON_CLASS} onClick={() => setAttempt((value) => value + 1)}>{t('ask.retry')}</button>
      )}
      {generating && gaveUp && (
        <button type="button" className={BUTTON_CLASS} onClick={() => setAttempt((value) => value + 1)}>{t('taskHelp.summary.check')}</button>
      )}
      {canCreate && (
        <>
          <button type="button" className={BUTTON_CLASS} disabled={busy} onClick={create}>
            {error?.kind === 'limited' ? t('ask.retry') : t(saved.state === 'NONE' ? 'taskHelp.summary.create' : 'taskHelp.summary.again')}
          </button>
          <p className={`${MUTED_CLASS} mt-1.5`}>{t('taskHelp.summary.cost')}</p>
        </>
      )}
    </section>
  );
}
