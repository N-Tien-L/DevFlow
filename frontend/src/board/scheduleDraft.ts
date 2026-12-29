import { getTaskDetail, patchTaskSchedule, type ApiRequest } from '../api/boardApi';
import type { TaskDetail } from '../types/board';
import type { Translate } from '../utils/translate';
import { validateScheduleRange } from './boardValidation';
import { toDateTimeLocalInput } from './scheduleDateUtils';

export type ScheduleField = 'startDate' | 'dueDate';
export const SCHEDULE_FIELDS: readonly ScheduleField[] = ['startDate', 'dueDate'];

/** What a date editor needs to know about its task. */
export interface ScheduleTask {
  id: string;
  taskKey?: string | null;
  title: string;
  startDate: string | null;
  dueDate: string | null;
  version: number;
}

/** The dates of one task while a person changes them. */
export interface ScheduleDraft {
  /** The task as the server had it when the draft last agreed with it. */
  task: ScheduleTask;
  /** What the fields hold, as `datetime-local` values. */
  values: Record<ScheduleField, string>;
  /** Fields that the person changed and that somebody else changed as well. They have to be decided before saving. */
  conflicts: readonly ScheduleField[];
}

const localValue = (task: ScheduleTask, field: ScheduleField) => toDateTimeLocalInput(task[field]);
const sameInstant = (left: string | null, right: string | null) => left === right
  || (left !== null && right !== null && Date.parse(left) === Date.parse(right));

export function openScheduleDraft(task: ScheduleTask): ScheduleDraft {
  return { task, values: { startDate: localValue(task, 'startDate'), dueDate: localValue(task, 'dueDate') }, conflicts: [] };
}

export function isScheduleFieldEdited(draft: ScheduleDraft, field: ScheduleField): boolean {
  return draft.values[field] !== localValue(draft.task, field);
}

export function isScheduleDraftDirty(draft: ScheduleDraft): boolean {
  return draft.conflicts.length > 0 || SCHEDULE_FIELDS.some((field) => isScheduleFieldEdited(draft, field));
}

/** Takes over a newer version. An edited field keeps its value, and is a conflict if the server value changed too. */
export function rebaseScheduleDraft(draft: ScheduleDraft, fresh: ScheduleTask): ScheduleDraft {
  if (fresh.id !== draft.task.id || fresh.version < draft.task.version) return draft;
  const values = { ...draft.values };
  const conflicts: ScheduleField[] = [];
  for (const field of SCHEDULE_FIELDS) {
    const undecided = draft.conflicts.includes(field);
    if (!undecided && !isScheduleFieldEdited(draft, field)) values[field] = localValue(fresh, field);
    else if (values[field] !== localValue(fresh, field) && (undecided || !sameInstant(fresh[field], draft.task[field]))) conflicts.push(field);
  }
  return { task: fresh, values, conflicts };
}

export function decideScheduleConflict(draft: ScheduleDraft, field: ScheduleField, keep: 'mine' | 'theirs'): ScheduleDraft {
  return {
    ...draft,
    values: keep === 'theirs' ? { ...draft.values, [field]: localValue(draft.task, field) } : draft.values,
    conflicts: draft.conflicts.filter((item) => item !== field),
  };
}

/** Whether a date field holds a half-typed date. Its value is empty then, which must not be read as "no date". */
export const isHalfTyped = (input: HTMLInputElement | null | undefined) => Boolean(input?.validity?.badInput);

export type ScheduleReading =
  | { ok: true; startDate: string | null; dueDate: string | null }
  | { ok: false; message: string };

/** The dates to save, or why they cannot be saved. An untouched field keeps its exact server value. */
export function readScheduleDraft(
  draft: ScheduleDraft,
  inputs: Record<ScheduleField, HTMLInputElement | null>,
  t: Translate,
): ScheduleReading {
  const result: Record<ScheduleField, string | null> = { startDate: null, dueDate: null };
  for (const field of SCHEDULE_FIELDS) {
    const invalid = t(field === 'startDate' ? 'boardTimeline.theStartDateIsNot' : 'boardTimeline.theDueDateIsNot');
    if (isHalfTyped(inputs[field])) return { ok: false, message: invalid };
    const value = draft.values[field];
    if (!isScheduleFieldEdited(draft, field)) result[field] = draft.task[field];
    else if (value.trim()) {
      const parsed = new Date(value);
      if (!Number.isFinite(parsed.getTime())) return { ok: false, message: invalid };
      // An hour that the clock change skips.
      if (toDateTimeLocalInput(parsed.toISOString()) !== value) {
        return { ok: false, message: t(field === 'startDate' ? 'boardTimeline.theStartTimeDoesNot' : 'boardTimeline.theDueTimeDoesNot') };
      }
      result[field] = parsed.toISOString();
    }
  }
  if (draft.conflicts.length > 0) return { ok: false, message: t('scheduleEditor.decideFirst') };
  const rangeError = validateScheduleRange(result.startDate, result.dueDate, t);
  return rangeError ? { ok: false, message: rangeError } : { ok: true, ...result };
}

export type ScheduleSaveResult =
  | { status: 'saved'; task: TaskDetail }
  /** Somebody else changed a date that this save would replace. */
  | { status: 'changed'; task: TaskDetail }
  /** Archived or moved to another board. */
  | { status: 'gone' }
  | { status: 'invalid'; message: string };

/**
 * Saves dates for a task whose version is not known, such as a row of the board. The version is read first,
 * and the save only goes ahead when the dates it replaces are still the ones that the person saw.
 */
export async function saveScheduleOverSeen(
  request: ApiRequest,
  boardId: string,
  seen: { id: string } & Partial<Record<ScheduleField, string | null>>,
  change: Partial<Record<ScheduleField, string | null>>,
  t: Translate,
  signal?: AbortSignal,
): Promise<ScheduleSaveResult> {
  const current = await getTaskDetail(request, seen.id, signal);
  if (current.archived || current.boardId !== boardId) return { status: 'gone' };
  if (SCHEDULE_FIELDS.some((field) => field in change && !sameInstant(current[field] ?? null, seen[field] ?? null))) {
    return { status: 'changed', task: current };
  }
  const next = { startDate: current.startDate ?? null, dueDate: current.dueDate ?? null, ...change };
  const message = validateScheduleRange(next.startDate, next.dueDate, t);
  if (message) return { status: 'invalid', message };
  signal?.throwIfAborted();
  return { status: 'saved', task: await patchTaskSchedule(request, current, change, signal) };
}
