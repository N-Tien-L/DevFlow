import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { getTaskDetail, patchTaskSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { boardCrudErrorMessage, validateScheduleRange } from '../../board/boardValidation';
import { toDateTimeLocalInput } from '../../board/scheduleDateUtils';
import { instantFromInput } from '../../board/sprintSchedule';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError, type TaskDetail } from '../../types/board';
import { useStableT } from '../../utils/useStableT';
import { LoadingSpinner } from '../common/UiPrimitives';

interface SprintDatesFormProps {
  taskId: string;
  /** `undefined` when the page does not know it. */
  startDate: string | null | undefined;
  dueDate: string | null;
  name: string;
  canEdit: boolean;
  /** Counts the refusals to leave an unsaved change; each one shows the reason and moves the focus here. */
  refusals: number;
  onDirtyChange(dirty: boolean): void;
  /** The task or the board is not what the page shows. */
  onStale(): void;
  onSaved(task: TaskDetail): void;
  onCancel(): void;
}

interface Dates {
  startDate: string | null;
  dueDate: string | null;
}

function sameInstant(left: string | null, right: string | null) {
  return left === right || (left !== null && right !== null && Date.parse(left) === Date.parse(right));
}

/** The dates of one task. The sprint has no task version, so the form reads the task before it can save. */
export function SprintDatesForm({ taskId, startDate: shownStart, dueDate: shownDue, name, canEdit, refusals, onDirtyChange, onStale, onSaved, onCancel }: SprintDatesFormProps) {
  const t = useStableT();
  const { request } = useAuth();
  const id = useId();
  const [saved, setSaved] = useState<Dates>({ startDate: shownStart ?? null, dueDate: shownDue });
  const [version, setVersion] = useState<number | null>(null);
  const [start, setStart] = useState(() => toDateTimeLocalInput(saved.startDate));
  const [due, setDue] = useState(() => toDateTimeLocalInput(saved.dueDate));
  const [error, setError] = useState<string | null>(null);
  const [readFailed, setReadFailed] = useState(false);
  const [saving, setSaving] = useState(false);
  const wait = useCountdown();
  const startWait = wait.start;
  const startRef = useRef<HTMLInputElement>(null);
  const dueRef = useRef<HTMLInputElement>(null);
  const controllerRef = useRef<AbortController | null>(null);
  const savingRef = useRef(false);
  const savedRef = useRef(saved);
  const startKnownRef = useRef(shownStart !== undefined);
  const staleRef = useRef(onStale);
  staleRef.current = onStale;
  // A new session must not read again under the user's hands or cancel a save.
  const requestRef = useRef(request);
  requestRef.current = request;

  // A half-typed date has no value yet, but it is typed all the same.
  const [halfTyped, setHalfTyped] = useState(false);
  const checkHalfTyped = () => setHalfTyped(Boolean(startRef.current?.validity.badInput || dueRef.current?.validity.badInput));
  const dirty = halfTyped || start !== toDateTimeLocalInput(saved.startDate) || due !== toDateTimeLocalInput(saved.dueDate);
  const dirtyRef = useRef(dirty);
  dirtyRef.current = dirty;
  useEffect(() => {
    if (!dirty) return undefined;
    const warn = (event: BeforeUnloadEvent) => { event.preventDefault(); };
    window.addEventListener('beforeunload', warn);
    return () => window.removeEventListener('beforeunload', warn);
  }, [dirty]);
  useEffect(() => onDirtyChange(dirty), [dirty, onDirtyChange]);
  useEffect(() => () => onDirtyChange(false), [onDirtyChange]);

  /**
   * Takes the version and the dates of the server. A field that the user changed stays as typed.
   * Says so when the dates are not those that the user saw, or a save would hide the change of someone else.
   */
  const adopt = useCallback((detail: TaskDetail, conflict: boolean) => {
    const next = { startDate: detail.startDate ?? null, dueDate: detail.dueDate };
    const before = savedRef.current;
    // A start that the page never showed is no surprise, unless the user already typed another one.
    const startSeen = startKnownRef.current || Boolean(startRef.current?.value);
    startKnownRef.current = true;
    if (conflict || (startSeen && !sameInstant(before.startDate, next.startDate)) || !sameInstant(before.dueDate, next.dueDate)) {
      const dates = [next.startDate, next.dueDate].map((value) => (
        value ? new Date(value).toLocaleString(t('board.numberLocale'), { dateStyle: 'short', timeStyle: 'short' }) : '—')).join(' – ');
      setError(t(conflict || dirtyRef.current ? 'sprint.conflict' : 'sprint.changed', { dates }));
      staleRef.current();
    }
    savedRef.current = next;
    setStart((typed) => (typed === toDateTimeLocalInput(before.startDate) && !startRef.current?.validity.badInput ? toDateTimeLocalInput(next.startDate) : typed));
    setDue((typed) => (typed === toDateTimeLocalInput(before.dueDate) && !dueRef.current?.validity.badInput ? toDateTimeLocalInput(next.dueDate) : typed));
    setSaved(next);
    setVersion(detail.version);
  }, [t]);

  const noteFailure = useCallback((reason: unknown, fallback: string) => {
    if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
      startWait(retryAfterSeconds(reason) ?? 5);
    }
    if (reason instanceof ApiError && [403, 404, 409].includes(reason.status)) staleRef.current();
    setError(boardCrudErrorMessage(reason, fallback, t));
  }, [startWait, t]);

  const read = useCallback(async (controller: AbortController, conflict = false) => {
    setReadFailed(false);
    try {
      const detail = await getTaskDetail(requestRef.current, taskId, controller.signal);
      if (!controller.signal.aborted) adopt(detail, conflict);
    } catch (reason) {
      if (!controller.signal.aborted) {
        setReadFailed(true);
        noteFailure(reason, t('sprint.readFailed'));
      }
    }
  }, [adopt, noteFailure, t, taskId]);

  useEffect(() => {
    const controller = new AbortController();
    controllerRef.current = controller;
    void read(controller);
    startRef.current?.focus();
    return () => controllerRef.current?.abort();
  }, [read]);

  // The row got other dates while the form was open: read the task again, so that the form neither shows
  // nor saves over dates that are gone. Each change of the row counts once, or an older row would ask forever.
  const rowRef = useRef({ start: shownStart, due: shownDue });
  useEffect(() => {
    if (version === null || saving) return;
    const row = rowRef.current;
    if (row.start === shownStart && row.due === shownDue) return;
    rowRef.current = { start: shownStart, due: shownDue };
    const current = savedRef.current;
    if ((shownStart === undefined || sameInstant(current.startDate, shownStart)) && sameInstant(current.dueDate, shownDue)) return;
    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    void read(controller);
  }, [read, saving, shownDue, shownStart, version]);

  useEffect(() => {
    if (refusals === 0) return;
    setError(t('sprint.finishFirst'));
    startRef.current?.focus();
  }, [refusals, t]);

  const retryRead = () => {
    setError(null);
    const controller = new AbortController();
    controllerRef.current = controller;
    void read(controller);
  };

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    if (version === null || !dirty || !canEdit || savingRef.current || wait.active) return;
    setError(null);
    // A half-typed date reads as empty, which would delete the date of the task.
    if (startRef.current?.validity.badInput) return setError(t('boardTimeline.theStartDateIsNot'));
    if (dueRef.current?.validity.badInput) return setError(t('boardTimeline.theDueDateIsNot'));
    const startDate = instantFromInput(start, saved.startDate);
    const dueDate = instantFromInput(due, saved.dueDate);
    if (startDate === undefined) return setError(t('boardTimeline.theStartTimeDoesNot'));
    if (dueDate === undefined) return setError(t('boardTimeline.theDueTimeDoesNot'));
    const rangeError = validateScheduleRange(startDate, dueDate, t);
    if (rangeError) return setError(rangeError);

    controllerRef.current?.abort();
    const controller = new AbortController();
    controllerRef.current = controller;
    savingRef.current = true;
    setSaving(true);
    try {
      const updated = await patchTaskSchedule(request, { id: taskId, version }, { startDate, dueDate }, controller.signal);
      if (!controller.signal.aborted) onSaved(updated);
    } catch (reason) {
      if (controller.signal.aborted) return;
      noteFailure(reason, t('sprint.saveFailed'));
      if (reason instanceof ApiError && reason.status === 412) {
        // Until the new version is read, another save could only fail again.
        setVersion(null);
        await read(controller, true);
      }
    } finally {
      savingRef.current = false;
      if (!controller.signal.aborted) setSaving(false);
    }
  };

  const field = (key: 'start' | 'due', value: string, set: (next: string) => void) => (
    <div className="grid gap-1 max-sm:w-full">
      <span className="flex items-center justify-between gap-3">
        <label htmlFor={`${id}-${key}`}>{t(`sprint.${key}`)}</label>
        {value && canEdit && !saving && (
          <button type="button" onClick={() => { set(''); setError(null); }}
            className="rounded-sm text-[var(--df-ink-muted)] underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
            {t(key === 'start' ? 'boardTimeline.clearDate' : 'boardTimeline.clearDueDate')}
          </button>
        )}
      </span>
      <input id={`${id}-${key}`} ref={key === 'start' ? startRef : dueRef} type="datetime-local" value={value}
        disabled={saving || !canEdit} aria-describedby={error ? `${id}-error` : undefined}
        onChange={(event) => { set(event.target.value); setError(null); }}
        className="df-field h-8 w-full bg-[var(--df-surface)] disabled:opacity-50 pointer-coarse:min-h-11" />
    </div>
  );

  return (
    <form noValidate aria-label={t('sprint.editDatesOf', { name })} onSubmit={(event) => void submit(event)}
      onKeyUp={checkHalfTyped} onChange={checkHalfTyped}
      onKeyDown={(event) => { if (event.key === 'Escape' && !saving) onCancel(); }}
      className="flex flex-wrap items-end gap-2 border-t border-[var(--df-border)] bg-[var(--df-surface-subtle)]/40 px-4 py-2 text-xs">
      {field('start', start, setStart)}
      {field('due', due, setDue)}
      <button type="submit" disabled={version === null || !dirty || !canEdit || saving || wait.active} className="df-tool df-tool-primary">
        {saving && <LoadingSpinner className="size-3.5" />}
        {wait.active ? t('sprint.retryIn', { remaining: wait.remaining }) : t(saving ? 'sprint.saving' : 'sprint.save')}
      </button>
      {readFailed && (
        <button type="button" disabled={wait.active || saving} onClick={retryRead} className="df-tool">{t('common.retry')}</button>
      )}
      <button type="button" disabled={saving} onClick={onCancel} className="df-tool border-transparent! bg-transparent!">{t('sprint.cancel')}</button>
      {version === null && !readFailed && !error && <span role="status" className="self-center text-[var(--df-ink-muted)]">{t('sprint.reading')}</span>}
      {!canEdit && dirty && <p role="status" className="w-full">{t('sprint.keptLocked')}</p>}
      {error && <p id={`${id}-error`} role="alert" className="w-full text-[var(--destructive)]">{error}</p>}
    </form>
  );
}
