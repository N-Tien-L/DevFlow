import { useEffect, useRef, useState, type FormEvent } from 'react';
import { patchTaskSchedule } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { boardCrudErrorMessage } from '../../board/boardValidation';
import {
  decideScheduleConflict,
  isScheduleDraftDirty,
  openScheduleDraft,
  readScheduleDraft,
  rebaseScheduleDraft,
  type ScheduleField,
  type ScheduleTask,
} from '../../board/scheduleDraft';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError, type TaskDetail } from '../../types/board';
import { useStableT } from '../../utils/useStableT';
import { LoadingSpinner } from '../common/UiPrimitives';

export interface ScheduleEditorProps {
  /**
   * The task as it is known now. Render the editor with `key={task.id}`, so that it belongs to one task.
   * A newer version may be passed at any time: what the person typed stays, and a date that both changed has to be decided.
   */
  task: ScheduleTask;
  editable: boolean;
  /** The field that gets the focus when the editor opens. Null leaves the focus where it is. */
  focusField?: ScheduleField | null;
  /** Why the editor cannot be left yet. */
  warning?: string | null;
  onDirtyChange?(dirty: boolean): void;
  onSavingChange?(saving: boolean): void;
  /** The version is out of date. Load the task again and pass it in. */
  onStale?(): void;
  onSaved(task: TaskDetail): void;
  onCancel(): void;
}

const FIELDS = [
  { field: 'startDate', id: 'timeline-edit-start', label: 'boardTimeline.start', clear: 'boardTimeline.clearDate' },
  { field: 'dueDate', id: 'timeline-edit-due', label: 'boardTimeline.due', clear: 'boardTimeline.clearDueDate' },
] as const;

/** Changes the start and due date of one task. */
export function ScheduleEditor({
  task, editable, focusField = 'startDate', warning = null, onDirtyChange, onSavingChange, onStale, onSaved, onCancel,
}: ScheduleEditorProps) {
  const t = useStableT();
  const { request } = useAuth();
  const [draft, setDraft] = useState(() => openScheduleDraft(task));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const wait = useCountdown();
  const inputs = useRef<Record<ScheduleField, HTMLInputElement | null>>({ startDate: null, dueDate: null });
  const controllerRef = useRef<AbortController | null>(null);
  useEffect(() => () => { controllerRef.current?.abort(); controllerRef.current = null; }, []);

  const { id, startDate, dueDate, version } = task;
  useEffect(() => {
    if (!saving) setDraft((current) => rebaseScheduleDraft(current, { ...current.task, id, startDate, dueDate, version }));
  }, [dueDate, id, saving, startDate, version]);

  const dirty = isScheduleDraftDirty(draft);
  const dirtyChanged = useRef(onDirtyChange);
  dirtyChanged.current = onDirtyChange;
  useEffect(() => { dirtyChanged.current?.(dirty); }, [dirty]);
  const savingChanged = useRef(onSavingChange);
  savingChanged.current = onSavingChange;
  useEffect(() => { savingChanged.current?.(saving); }, [saving]);
  useEffect(() => () => { dirtyChanged.current?.(false); savingChanged.current?.(false); }, []);

  const firstFocus = useRef(focusField);
  useEffect(() => { if (firstFocus.current) inputs.current[firstFocus.current]?.focus(); }, []);

  const change = (field: ScheduleField, value: string) => {
    setDraft((current) => ({ ...current, values: { ...current.values, [field]: value } }));
    setError(null);
  };

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (controllerRef.current || wait.active || !editable) return;
    const reading = readScheduleDraft(draft, inputs.current, t);
    if (reading.ok === false) {
      setError(reading.message);
      return;
    }
    const controller = new AbortController();
    controllerRef.current = controller;
    setError(null);
    setSaving(true);
    try {
      const saved = await patchTaskSchedule(request, draft.task, { startDate: reading.startDate, dueDate: reading.dueDate }, controller.signal);
      if (!controller.signal.aborted) onSaved(saved);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (problemCode(reason) === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
        wait.start(retryAfterSeconds(reason) ?? 5);
      }
      if (reason instanceof ApiError && (reason.status === 412 || reason.status === 409)) onStale?.();
      setError(boardCrudErrorMessage(reason, t('boardTimeline.couldNotUpdateTheTask'), t));
    } finally {
      if (controllerRef.current === controller) controllerRef.current = null;
      if (!controller.signal.aborted) setSaving(false);
    }
  };

  const formatTime = (iso: string) => new Intl.DateTimeFormat(t('board.numberLocale'), { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(iso));
  const message = error ?? warning;

  return (
    <form
      onSubmit={(event) => void submit(event)}
      onKeyDown={(event) => {
        if (event.key !== 'Escape' || event.defaultPrevented) return;
        event.preventDefault();
        if (!saving) onCancel();
      }}
      noValidate
      data-testid="timeline-schedule-editor"
      aria-label={t('boardTimeline.editScheduleOfTask', { value: task.taskKey ?? task.title })}
      className="flex flex-wrap items-end gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4"
    >
      <p className="w-full text-sm font-semibold wrap-anywhere">
        {t('boardTimeline.editDates')} · {task.taskKey ? `${task.taskKey} · ` : ''}{task.title}
      </p>
      {FIELDS.map(({ field, id: inputId, label, clear }) => (
        <div key={field} className="grid gap-1.5 max-sm:w-full">
          <span className="flex items-center justify-between gap-2 text-sm">
            <label htmlFor={inputId}>{t(label)}</label>
            {draft.values[field] && !saving && editable && (
              <button type="button" onClick={() => change(field, '')}
                className="rounded-sm text-xs text-[var(--df-ink-secondary)] underline-offset-4 hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                {t(clear)}
              </button>
            )}
          </span>
          <input
            id={inputId}
            ref={(element) => { inputs.current[field] = element; }}
            type="datetime-local"
            disabled={saving || !editable}
            value={draft.values[field]}
            onChange={(event) => change(field, event.target.value)}
            className="df-field min-h-8 w-full pointer-coarse:min-h-11 disabled:opacity-50"
          />
        </div>
      ))}
      <button type="submit" disabled={saving || wait.active || !editable || !dirty} className="df-tool df-tool-primary">
        {saving && <LoadingSpinner className="size-3.5" />}
        {wait.active ? t('boardTimeline.retryInS', { remaining: wait.remaining }) : t(saving ? 'boardTimeline.saving' : 'boardTimeline.save')}
      </button>
      <button type="button" onClick={onCancel} disabled={saving} className="df-tool">{t('common.cancel')}</button>
      {draft.conflicts.map((field) => {
        const theirs = draft.task[field];
        return (
          <div key={field} role="alert" data-testid={`schedule-conflict-${field}`}
            className="flex w-full flex-wrap items-center gap-2 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-950">
            <span className="min-w-0 flex-1">
              {t(field === 'startDate' ? 'scheduleEditor.startChanged' : 'scheduleEditor.dueChanged', { value: theirs ? formatTime(theirs) : t('scheduleEditor.noDate') })}
            </span>
            <button type="button" className="df-tool" onClick={() => { setDraft((current) => decideScheduleConflict(current, field, 'mine')); setError(null); }}>{t('scheduleEditor.keepMine')}</button>
            <button type="button" className="df-tool" onClick={() => { setDraft((current) => decideScheduleConflict(current, field, 'theirs')); setError(null); }}>{t('scheduleEditor.useTheirs')}</button>
          </div>
        );
      })}
      {message && <p role="alert" className="w-full text-sm text-rose-700">{message}</p>}
    </form>
  );
}
