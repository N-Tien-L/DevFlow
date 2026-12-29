import clsx from 'clsx';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { getBoardSchedule } from '../../api/boardApi';
import { retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { barPlacement, daysFrom, defaultRangeStart, parseSprintDay, shortDay, SPANS, type SpanDays } from '../../board/sprintSchedule';
import { addLocalDays } from '../../board/boardFilters';
import { formatIsoDate, getTimelineMonths, isSameLocalDay } from '../../board/scheduleDateUtils';
import { useCountdown } from '../../hooks/useCountdown';
import { useLoaded } from '../../hooks/useLoaded';
import { useI18n } from '../../i18n/I18nProvider';
import { ApiError, type BacklogTaskItem, type ColumnStatusCategory, type SprintResponse, type TaskDetail } from '../../types/board';
import { Badge, STATUS_CATEGORY_META } from '../common/UiPrimitives';
import { SprintDatesForm } from './SprintDatesForm';

const STATUSES: ColumnStatusCategory[] = ['TODO', 'IN_PROGRESS', 'IN_REVIEW', 'DONE'];
const STATUS_COLOR: Record<ColumnStatusCategory, string> = {
  TODO: 'bg-[var(--df-ink-muted)]',
  IN_PROGRESS: 'bg-[var(--df-brand)]',
  IN_REVIEW: 'bg-[var(--warning)]',
  DONE: 'bg-[var(--success)]',
};
const STATE_LABEL = { ACTIVE: 'sprint.active', PLANNED: 'sprint.planned', COMPLETED: 'sprint.completed' } as const;
const select = 'h-10 max-w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-sm focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11';

export function SprintPicker({ sprints, value, onChange }: { sprints: readonly SprintResponse[]; value: string; onChange(id: string): void }) {
  const { t } = useI18n();
  return (
    <select aria-label={t('sprint.choose')} className={clsx(select, 'w-44 min-w-0 @max-[38rem]:flex-1')} value={value} onChange={(event) => onChange(event.target.value)}>
      {!value && <option value="" disabled>{t('sprint.chooseHint')}</option>}
      {sprints.map((sprint) => <option key={sprint.id} value={sprint.id}>{sprint.name}{sprint.status !== 'ACTIVE' && ` · ${t(STATE_LABEL[sprint.status])}`}</option>)}
    </select>
  );
}

interface SprintScheduleCardProps {
  sprint: SprintResponse;
  sprints: readonly SprintResponse[];
  today: Date;
  /** Grows when something on the board changed. */
  refreshVersion: number;
  canEdit: boolean;
  /** Archived board or a board that did not load: the action is not offered at all. */
  readOnly: boolean;
  /** The open form holds dates that are not saved. It then stays, whatever happens to the task, the sprint or the board. */
  draft: boolean;
  onDraftChange(draft: boolean): void;
  onChooseSprint(id: string): void;
  onOpenTask(taskId: string, trigger: HTMLElement): void;
  onStale(): void;
  onSaved(task: TaskDetail): void;
}

/** One sprint by day: a row per task with a bar from its start to its deadline. */
export function SprintScheduleCard({ sprint, sprints, today, refreshVersion, canEdit, readOnly, draft, onDraftChange, onChooseSprint, onOpenTask, onStale, onSaved }: SprintScheduleCardProps) {
  const { t, locale } = useI18n();
  const numberLocale = t('board.numberLocale');
  const [filter, setFilter] = useState<'all' | ColumnStatusCategory>('all');
  const [span, setSpan] = useState<SpanDays>(15);
  const [movedStart, setMovedStart] = useState<Date | null>(null);
  const [editing, setEditing] = useState<{ id: string; name: string; task: BacklogTaskItem; index: number } | null>(null);
  const [refusals, setRefusals] = useState(0);
  const [saved, setSaved] = useState<string | null>(null);
  const editButtons = useRef(new Map<string, HTMLButtonElement>());

  const rangeStart = movedStart ?? defaultRangeStart(sprint, today, span);
  const days = daysFrom(rangeStart, span);

  // The sprint gives the deadline of a task but not its start, so the start comes from the schedule of the board.
  // One request covers the months around the range; moving by a few days does not ask again.
  const { request } = useAuth();
  const month = new Date(rangeStart.getFullYear(), rangeStart.getMonth(), 1).getTime();
  const loadStarts = useCallback(async (signal: AbortSignal) => {
    const months = getTimelineMonths(new Date(month));
    const from = formatIsoDate(addLocalDays(months.start, -1));
    const to = formatIsoDate(addLocalDays(months.end, 1));
    const schedule = await getBoardSchedule(request, sprint.boardId, { from, to }, signal);
    return { byTask: new Map(schedule.tasks.map((task) => [task.id, task.startDate])), truncated: schedule.truncated };
  }, [month, request, sprint.boardId]);
  const starts = useLoaded(loadStarts, true);
  const { reload: reloadStarts, setState: setStarts } = starts;
  const wait = useCountdown();
  const { start: startWait } = wait;
  useEffect(() => {
    if (starts.error instanceof ApiError && starts.error.status === 429) startWait(retryAfterSeconds(starts.error) ?? 5);
  }, [starts.error, startWait]);
  const seenVersion = useRef(refreshVersion);
  useEffect(() => {
    if (seenVersion.current === refreshVersion) return;
    seenVersion.current = refreshVersion;
    reloadStarts();
  }, [refreshVersion, reloadStarts]);
  const startOf = (task: BacklogTaskItem) => starts.data?.byTask.get(task.id);
  const columns = { gridTemplateColumns: `repeat(${span}, minmax(0, 1fr))` };
  const short = (day: Date) => shortDay(day, today);
  const counts = useMemo(() => {
    const result: Record<ColumnStatusCategory, number> = { TODO: 0, IN_PROGRESS: 0, IN_REVIEW: 0, DONE: 0 };
    for (const task of sprint.tasks) result[task.statusCategory] += 1;
    return result;
  }, [sprint.tasks]);
  // A task that is being edited stays, or the typed dates would go with it.
  const visible = sprint.tasks.filter((task) => filter === 'all' || task.statusCategory === filter || task.id === editing?.id);
  const editingGone = editing !== null && !sprint.tasks.some((task) => task.id === editing.id);
  if (editing && editingGone && draft) {
    // Another sprint may have the task now; otherwise the row shows what was known when the form opened.
    const elsewhere = sprints.flatMap((item) => item.tasks).find((task) => task.id === editing.id);
    visible.splice(editing.index, 0, elsewhere ?? editing.task);
  }

  const start = parseSprintDay(sprint.startDate);
  const end = parseSprintDay(sprint.endDate);
  const sprintDates = start && end ? `${short(start)} – ${short(end)}`
    : start ? t('sprint.fromDay', { day: short(start) }) : end ? t('sprint.toDay', { day: short(end) }) : t('sprint.noDates');

  const taskDates = (task: BacklogTaskItem) => {
    const start = startOf(task);
    const from = start ? short(new Date(start)) : null;
    if (!task.dueDate) return from ? t('sprint.startOnly', { day: from }) : t('sprint.noDeadline');
    const to = short(new Date(task.dueDate));
    if (!from) return t('sprint.dueOnly', { day: to });
    return from !== to ? `${from} – ${to}` : to;
  };

  const leaveEditor = () => {
    const button = editing && editButtons.current.get(editing.id);
    setEditing(null);
    button?.focus();
  };
  const edit = (task: BacklogTaskItem, name: string) => {
    if (draft) {
      setRefusals((count) => count + 1);
      return;
    }
    setSaved(null);
    setRefusals(0);
    if (editing?.id === task.id) leaveEditor();
    else setEditing({ id: task.id, name, task, index: visible.indexOf(task) });
  };
  const chooseSprint = (id: string) => {
    if (draft) setRefusals((count) => count + 1);
    else onChooseSprint(id);
  };

  return (
    <section aria-label={sprint.name} className="@container rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
      <header className="flex flex-wrap items-center justify-between gap-x-3 gap-y-2 p-4">
        <div className="min-w-0">
          <h2 className="text-lg font-bold wrap-anywhere">
            {sprint.name} <span className="ml-1 text-sm font-medium text-[var(--df-ink-muted)]">{sprintDates}</span>
            {sprint.status !== 'ACTIVE' && <Badge className="ml-2 align-middle">{t(STATE_LABEL[sprint.status])}</Badge>}
          </h2>
          <p className="mt-1 text-sm text-[var(--df-ink-muted)]">
            {t('sprint.progress', { done: sprint.doneTaskCount, total: sprint.totalTaskCount })}
            <span className="hidden @min-[38rem]:inline"> · {t('sprint.barHint')}</span>
          </p>
        </div>
        <div className="flex max-w-full items-center gap-2 @max-[38rem]:w-full @min-[38rem]:flex-wrap">
          {/* The days are only drawn when the card is wide enough, so their controls come and go with them. */}
          <div className="hidden flex-wrap items-center gap-2 @min-[38rem]:flex">
            <div role="group" aria-label={t('sprint.zoom')} className="flex gap-1 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-0.5">
              {SPANS.map((count) => (
                <button key={count} type="button" aria-pressed={span === count} onClick={() => setSpan(count)}
                  className={clsx('df-tool', span !== count && 'border-transparent! bg-transparent! hover:bg-[var(--df-surface)]!')}>
                  {t('sprint.days', { count })}
                </button>
              ))}
            </div>
            <button type="button" aria-label={t('sprint.back')} title={t('sprint.back')} className="df-tool" onClick={() => setMovedStart(addLocalDays(rangeStart, -7))}><span aria-hidden="true">←</span></button>
            <button type="button" className="df-tool" onClick={() => setMovedStart(today)}>{t('sprint.today')}</button>
            <button type="button" aria-label={t('sprint.forward')} title={t('sprint.forward')} className="df-tool" onClick={() => setMovedStart(addLocalDays(rangeStart, 7))}><span aria-hidden="true">→</span></button>
          </div>
          {sprints.length > 1 && <SprintPicker sprints={sprints} value={sprint.id} onChange={chooseSprint} />}
          <select aria-label={t('sprint.filter')} className={clsx(select, 'min-w-0')} value={filter} onChange={(event) => setFilter(event.target.value as typeof filter)}>
            <option value="all">{t('sprint.allStatuses')}</option>
            {STATUSES.map((status) => <option key={status} value={status}>{t(STATUS_CATEGORY_META[status].key)} ({counts[status]})</option>)}
          </select>
        </div>
        {sprint.goal && <p className="w-full text-sm wrap-anywhere"><span className="font-semibold">{t('sprint.goal')}</span> {sprint.goal}</p>}
      </header>

      {(Boolean(starts.error) || starts.data?.truncated) && (
        <div role="alert" className="mx-4 mb-2 flex flex-wrap items-center justify-between gap-2 rounded border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3 py-1.5 text-xs">
          <span>{t(!starts.error ? 'sprint.startsPartial' : starts.data ? 'sprint.stale' : 'sprint.startsFailed')}</span>
          {Boolean(starts.error) && (
            <button type="button" className="df-tool" disabled={wait.active || starts.loading} onClick={reloadStarts}>
              {wait.active ? t('sprint.retryIn', { remaining: wait.remaining }) : t('common.retry')}
            </button>
          )}
        </div>
      )}

      <p role="status" className={clsx('mx-4 text-xs', saved || editingGone ? 'mb-2 rounded border border-[var(--df-border)] bg-[var(--df-surface-subtle)] px-3 py-1.5' : 'sr-only')}>
        {editingGone ? t(draft ? 'sprint.goneKept' : 'sprint.gone') : saved ? t('sprint.saved', { name: saved }) : ''}
      </p>

      {/* The rows say the dates in text; the drawing is for the eye only. */}
      <div aria-hidden="true" className="sticky top-0 z-10 hidden grid-cols-[35%_1fr] items-center border-y border-[var(--df-border)] bg-[var(--df-surface-subtle)] text-xs @min-[38rem]:grid">
        <span className="flex items-center justify-between gap-2 px-4">
          <span className="font-semibold">{t('sprint.taskHead')}</span>
          <span data-range className="text-[var(--df-ink-muted)] tabular-nums">{short(days[0])} – {short(days[days.length - 1])}</span>
        </span>
        <div className="grid text-center" style={columns}>
          {days.map((day) => (
            <div key={day.getTime()} data-today={isSameLocalDay(day, today) || undefined}
              className={clsx('py-2', isSameLocalDay(day, today) && 'bg-[var(--df-brand)] font-bold text-[var(--df-on-brand)]')}>
              {span <= 15 && <div>{day.toLocaleDateString(numberLocale, { weekday: locale === 'vi' ? 'narrow' : 'short' })}</div>}
              <div className={clsx('font-bold', span > 15 && 'text-[10px] @min-[60rem]:text-xs')}>{day.getDate()}</div>
            </div>
          ))}
        </div>
      </div>

      <ul aria-label={t('sprint.tasks')} className="border-t border-[var(--df-border)] empty:hidden @min-[38rem]:border-t-0">
        {visible.map((task) => {
          const name = task.taskKey ?? task.title;
          const start = startOf(task);
          const deadline = barPlacement({ startDate: start ?? null, dueDate: task.dueDate }, rangeStart, span);
          // Without its start a task would look as if it took one day.
          const unknown = start === undefined && deadline !== null;
          const bar = unknown ? null : deadline;
          return (
            <li key={task.id} data-schedule={task.id} className="border-b border-[var(--df-border)] last:border-0">
              <div className="grid grid-cols-1 text-left text-sm hover:bg-[var(--df-tint)]/40 @min-[38rem]:grid-cols-[35%_1fr]">
                <div className="grid min-w-0 gap-1 px-4 py-2 pointer-coarse:gap-0 pointer-coarse:py-0">
                  <button type="button" aria-haspopup="dialog" onClick={(event) => {
                    // The dialog guards its own changes, and the router asks only one guard.
                    if (draft) setRefusals((count) => count + 1);
                    else onOpenTask(task.id, event.currentTarget);
                  }}
                    className="min-h-6 min-w-0 rounded-sm text-left font-semibold wrap-anywhere hover:underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] pointer-coarse:min-h-11">
                    {task.title}
                  </button>
                  <span className="flex flex-wrap items-center gap-x-2 text-xs text-[var(--df-ink-muted)]">
                    {task.taskKey && <span className="font-mono">{task.taskKey}</span>}
                    <span aria-hidden="true" className={clsx('size-2 rounded-full', STATUS_COLOR[task.statusCategory])} />
                    <span>{t(STATUS_CATEGORY_META[task.statusCategory].key)} · {taskDates(task)}</span>
                    {!readOnly && (
                      <button type="button" aria-label={t('sprint.editDatesOf', { name })} aria-expanded={editing?.id === task.id}
                        disabled={!canEdit && editing?.id !== task.id}
                        ref={(node) => { if (node) editButtons.current.set(task.id, node); else editButtons.current.delete(task.id); }}
                        onClick={() => edit(task, name)}
                        className="min-h-6 rounded-sm text-[var(--df-brand)] underline focus-visible:outline-2 focus-visible:outline-[var(--df-brand)] disabled:opacity-50 pointer-coarse:min-h-11 pointer-coarse:px-1">
                        {t('sprint.editDates')}
                      </button>
                    )}
                  </span>
                </div>
                <span aria-hidden="true" className="relative hidden items-center @min-[38rem]:grid" style={columns}>
                  {days.map((day, index) => (
                    <span key={day.getTime()} style={{ gridColumn: index + 1 }} data-weekend={[0, 6].includes(day.getDay()) || undefined}
                      className={clsx('row-start-1 h-full border-l border-[var(--df-border)]/60',
                        isSameLocalDay(day, today) ? 'bg-[var(--df-brand)]/5' : [0, 6].includes(day.getDay()) && 'bg-[var(--df-surface-subtle)]/70')} />
                  ))}
                  {bar ? (
                    <span data-duration={bar.to - bar.from + 1} className={clsx('z-[1] mx-1 h-4 rounded-md', STATUS_COLOR[task.statusCategory])}
                      style={{ gridRow: 1, gridColumn: `${bar.from + 1} / ${bar.to + 2}` }} />
                  ) : (
                    <span className="absolute left-3 text-xs text-[var(--df-ink-muted)]">{unknown ? !starts.loading && t('sprint.startUnknown') : t(task.dueDate ? 'sprint.outside' : 'sprint.noDeadline')}</span>
                  )}
                </span>
              </div>
              {editing?.id === task.id && (!readOnly || draft) && (
                <SprintDatesForm taskId={task.id} startDate={start} dueDate={task.dueDate} name={name} canEdit={canEdit} refusals={refusals} onDirtyChange={onDraftChange} onStale={onStale} onCancel={leaveEditor}
                  onSaved={(updated) => {
                    leaveEditor();
                    setSaved(name);
                    setStarts((current) => (current.data
                      ? { ...current, data: { ...current.data, byTask: new Map(current.data.byTask).set(updated.id, updated.startDate ?? null) } } : current));
                    onSaved(updated);
                  }} />
              )}
            </li>
          );
        })}
      </ul>
      {!visible.length && (
        <p role="status" className="border-t border-[var(--df-border)] p-4 text-sm @min-[38rem]:border-t-0">
          {t(sprint.tasks.length ? 'sprint.noMatch' : 'sprint.noTasks')}
        </p>
      )}
    </section>
  );
}
