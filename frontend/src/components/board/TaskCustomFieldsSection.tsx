import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { getTaskCustomFields, updateTaskCustomFields } from '../../api/boardApi';
import { AuthErrorCode, problemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import {
  ApiError,
  type TaskCustomFieldEntry,
  type TaskCustomFieldValueSubmission,
} from '../../types/board';
import { AlertCircleIcon, CheckCircleIcon, ListIcon, RefreshIcon } from '../common/Icons';
import { LoadingSpinner } from '../common/UiPrimitives';
import { useStableT } from '../../utils/useStableT';
import { type Translate } from '../../utils/translate';

const STRICT_ISO_DATE = /^\d{4}-\d{2}-\d{2}$/;
const MAX_TEXT_LENGTH = 500;
const MAX_NUMBER_ABS = 999_999_999_999.9999;

export interface TaskCustomFieldsSectionProps {
  taskId: string;
  canEdit: boolean;
  refreshVersion?: number;
  /** Reports unsaved drafts so the owner can warn before discarding them. */
  onDirtyChange?: (dirty: boolean) => void;
}

function toDraftString(entry: TaskCustomFieldEntry): string {
  if (entry.value === null || entry.value === undefined) return '';
  return String(entry.value);
}

function isValidIsoCalendarDate(raw: string): boolean {
  if (!STRICT_ISO_DATE.test(raw)) return false;
  const [yearStr, monthStr, dayStr] = raw.split('-');
  const year = Number(yearStr);
  const month = Number(monthStr);
  const day = Number(dayStr);
  if (year < 1 || year > 9999 || month < 1 || month > 12 || day < 1 || day > 31) {
    return false;
  }
  const date = new Date(Date.UTC(year, month - 1, day));
  date.setUTCFullYear(year);
  return date.getUTCFullYear() === year
    && date.getUTCMonth() === month - 1
    && date.getUTCDate() === day;
}

function validateAndConvertDraft(
  entry: TaskCustomFieldEntry,
  rawDraft: string,
  t: Translate,
): { ok: true; value: string | number | null } | { ok: false; error: string } {
  if (entry.fieldType === 'TEXT') {
    const trimmed = rawDraft.trim();
    if (!trimmed) {
      if (entry.required) {
        return { ok: false, error: t('taskCustomFields.theFieldIsRequiredAnd', { name: entry.name }) };
      }
      return { ok: true, value: null };
    }
    if ([...trimmed].length > MAX_TEXT_LENGTH) {
      return { ok: false, error: t('taskCustomFields.theFieldAllowsAtMost', { name: entry.name, maxTextLength: MAX_TEXT_LENGTH }) };
    }
    return { ok: true, value: trimmed };
  }

  if (entry.fieldType === 'NUMBER') {
    const trimmed = rawDraft.trim();
    if (!trimmed) {
      if (entry.required) {
        return { ok: false, error: t('taskCustomFields.theFieldIsRequiredAnd', { name: entry.name }) };
      }
      return { ok: true, value: null };
    }
    if (!/^[+-]?(\d+(\.\d+)?|\.\d+)$/.test(trimmed)) {
      return { ok: false, error: t('taskCustomFields.theFieldMustBeA', { name: entry.name }) };
    }
    const dotIndex = trimmed.indexOf('.');
    if (dotIndex >= 0) {
      const fractional = trimmed.slice(dotIndex + 1).replace(/0+$/, '');
      if (fractional.length > 4) {
        return { ok: false, error: t('taskCustomFields.theFieldSupportsAtMost', { name: entry.name }) };
      }
    }
    const parsed = Number(trimmed);
    if (!Number.isFinite(parsed) || Math.abs(parsed) > MAX_NUMBER_ABS) {
      return { ok: false, error: t('taskCustomFields.theValueOfIsOutside', { name: entry.name }) };
    }
    return { ok: true, value: parsed };
  }

  if (entry.fieldType === 'SELECT') {
    if (!rawDraft) {
      if (entry.required) {
        return { ok: false, error: t('taskCustomFields.theFieldIsRequiredSelect', { name: entry.name }) };
      }
      return { ok: true, value: null };
    }
    if (!entry.options.includes(rawDraft)) {
      return { ok: false, error: t('taskCustomFields.theSelectedValueOfIs', { name: entry.name }) };
    }
    return { ok: true, value: rawDraft };
  }

  // DATE
  const trimmed = rawDraft.trim();
  if (!trimmed) {
    if (entry.required) {
      return { ok: false, error: t('taskCustomFields.theFieldIsRequiredSelect2', { name: entry.name }) };
    }
    return { ok: true, value: null };
  }
  if (!isValidIsoCalendarDate(trimmed)) {
    return { ok: false, error: t('taskCustomFields.theFieldMustBeA2', { name: entry.name }) };
  }
  return { ok: true, value: trimmed };
}

function taskCustomFieldsErrorMessage(reason: unknown, t: Translate): string {
  const code = problemCode(reason);
  if (code === 'CUSTOM_FIELD_REQUIRED') {
    return t('taskCustomFields.aRequiredCustomFieldCannot');
  }
  if (code === 'CUSTOM_FIELD_TYPE_MISMATCH') {
    return t('taskCustomFields.theValueDoesNotMatch');
  }
  if (code === 'CUSTOM_FIELD_NUMBER_OUT_OF_RANGE') {
    return t('taskCustomFields.theNumberIsOutOf');
  }
  if (code === 'INVALID_CUSTOM_FIELD_OPTION') {
    return t('taskCustomFields.theSelectedValueIsNot');
  }
  if (code === 'INVALID_CUSTOM_FIELD_DATE') {
    return t('taskCustomFields.theDateIsNotValid');
  }
  if (code === 'CUSTOM_FIELD_VALUE_TOO_LONG') {
    return t('taskCustomFields.theTextIsLongerThan', { maxTextLength: MAX_TEXT_LENGTH });
  }
  if (code === 'INVALID_CUSTOM_FIELD') {
    return t('taskCustomFields.theCustomFieldNoLonger');
  }
  if (code === 'TASK_ARCHIVED' || code === 'BOARD_ARCHIVED') {
    return t('taskCustomFields.theTaskOrBoardIs');
  }
  if (code === AuthErrorCode.RateLimitExceeded || (reason instanceof ApiError && reason.status === 429)) {
    return t('boardBulkErrors.youAreDoingThatToo', { value: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError && reason.status === 401) {
    return t('boardBulkErrors.yourSessionHasExpiredPlease');
  }
  if (reason instanceof ApiError && reason.status === 404) {
    return t('taskCustomFields.theTaskNoLongerExists');
  }
  return t('taskCustomFields.couldNotSaveTheCustom');
}

export function TaskCustomFieldsSection({
  taskId,
  canEdit,
  refreshVersion = 0,
  onDirtyChange,
}: TaskCustomFieldsSectionProps) {
  const t = useStableT();
  const { request } = useAuth();
  const mountedRef = useRef(true);
  const activeTaskIdRef = useRef(taskId);
  const loadedTaskIdRef = useRef<string | null>(null);
  const savingRef = useRef(false);
  const saveControllerRef = useRef<AbortController | null>(null);
  const fieldsRef = useRef<TaskCustomFieldEntry[]>([]);
  const draftsRef = useRef<Record<string, string>>({});

  const [fields, setFields] = useState<TaskCustomFieldEntry[]>([]);
  const [drafts, setDrafts] = useState<Record<string, string>>({});
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const [saveError, setSaveError] = useState<string | null>(null);
  const [saveNotice, setSaveNotice] = useState<string | null>(null);

  activeTaskIdRef.current = taskId;
  fieldsRef.current = fields;
  draftsRef.current = drafts;

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      saveControllerRef.current?.abort();
      saveControllerRef.current = null;
      savingRef.current = false;
    };
  }, []);

  // Reset local editor state and abort in-flight saves whenever taskId switches.
  useEffect(() => {
    saveControllerRef.current?.abort();
    saveControllerRef.current = null;
    savingRef.current = false;
    loadedTaskIdRef.current = null;
    fieldsRef.current = [];
    draftsRef.current = {};
    setFields([]);
    setDrafts({});
    setLoading(true);
    setSaving(false);
    setSaveError(null);
    setSaveNotice(null);
    setLoadError(null);
  }, [taskId]);

  const fetchValues = useCallback(async (signal?: AbortSignal, preserveDirty = false) => {
    const requestedTaskId = taskId;
    if (!preserveDirty) setLoading(true);
    setLoadError(null);
    try {
      const response = await getTaskCustomFields(request, requestedTaskId, signal);
      if (signal?.aborted || !mountedRef.current || activeTaskIdRef.current !== requestedTaskId) {
        return;
      }
      const nextFields = Array.isArray(response?.fields) ? response.fields : [];
      const previousBase = new Map(fieldsRef.current.map((item) => [item.fieldId, toDraftString(item)]));
      const currentDrafts = draftsRef.current;

      const nextDrafts: Record<string, string> = {};
      for (const entry of nextFields) {
        const serverVal = toDraftString(entry);
        if (preserveDirty && previousBase.has(entry.fieldId)) {
          const prevDraft = currentDrafts[entry.fieldId];
          const prevBase = previousBase.get(entry.fieldId) ?? '';
          nextDrafts[entry.fieldId] = prevDraft !== undefined && prevDraft !== prevBase ? prevDraft : serverVal;
        } else {
          nextDrafts[entry.fieldId] = serverVal;
        }
      }
      loadedTaskIdRef.current = requestedTaskId;
      setFields(nextFields);
      setDrafts(nextDrafts);
    } catch {
      if (!signal?.aborted && mountedRef.current && activeTaskIdRef.current === requestedTaskId) {
        if (!preserveDirty) {
          setLoadError(t('taskCustomFields.couldNotLoadTheCustom'));
        }
      }
    } finally {
      if (!signal?.aborted && mountedRef.current && activeTaskIdRef.current === requestedTaskId) {
        setLoading(false);
      }
    }
  }, [request, taskId, t]);

  useEffect(() => {
    const controller = new AbortController();
    void fetchValues(controller.signal, loadedTaskIdRef.current === taskId);
    return () => controller.abort();
  }, [fetchValues, refreshVersion, taskId]);

  const dirtyEntries = useMemo(() => (
    fields.filter((entry) => (drafts[entry.fieldId] ?? '') !== toDraftString(entry))
  ), [drafts, fields]);

  const isDirty = dirtyEntries.length > 0;

  useEffect(() => {
    onDirtyChange?.(isDirty);
  }, [isDirty, onDirtyChange]);

  useEffect(() => () => onDirtyChange?.(false), [onDirtyChange]);

  const handleSave = async () => {
    if (!canEdit || !isDirty || savingRef.current) return;
    const requestedTaskId = taskId;
    const submissions: TaskCustomFieldValueSubmission[] = [];

    for (const entry of dirtyEntries) {
      const rawDraft = drafts[entry.fieldId] ?? '';
      const result = validateAndConvertDraft(entry, rawDraft, t);
      if ('error' in result) {
        setSaveError(result.error);
        setSaveNotice(null);
        return;
      }
      submissions.push({ fieldId: entry.fieldId, value: result.value });
    }

    const controller = new AbortController();
    saveControllerRef.current = controller;
    savingRef.current = true;
    setSaving(true);
    setSaveError(null);
    setSaveNotice(null);

    try {
      const updated = await updateTaskCustomFields(request, requestedTaskId, submissions, controller.signal);
      if (controller.signal.aborted || !mountedRef.current || activeTaskIdRef.current !== requestedTaskId) {
        return;
      }
      const nextFields = Array.isArray(updated?.fields) ? updated.fields : fields;
      const nextDrafts: Record<string, string> = {};
      for (const entry of nextFields) {
        nextDrafts[entry.fieldId] = toDraftString(entry);
      }
      loadedTaskIdRef.current = requestedTaskId;
      setFields(nextFields);
      setDrafts(nextDrafts);
      setSaveNotice(t('taskCustomFields.customFieldsSaved'));
    } catch (reason) {
      if (!controller.signal.aborted && mountedRef.current && activeTaskIdRef.current === requestedTaskId) {
        setSaveError(taskCustomFieldsErrorMessage(reason, t));
      }
    } finally {
      if (saveControllerRef.current === controller) {
        saveControllerRef.current = null;
      }
      savingRef.current = false;
      if (mountedRef.current && activeTaskIdRef.current === requestedTaskId) {
        setSaving(false);
      }
    }
  };

  if (loading && fields.length === 0) {
    return (
      <div className="space-y-2 border-t border-slate-200/80 pt-3.5" aria-label={t('board.customFields')}>
        <div className="flex items-center gap-1.5 text-xs font-semibold text-slate-600" role="status">
          <LoadingSpinner className="size-3 text-indigo-600" />
          <span>{t('boardCustomFields.loadingCustomFields')}</span>
        </div>
      </div>
    );
  }

  if (loadError && fields.length === 0) {
    return (
      <div className="space-y-1.5 border-t border-slate-200/80 pt-3.5" aria-label={t('board.customFields')}>
        <div className="flex items-center justify-between gap-2 text-xs text-amber-800" role="status">
          <span>{loadError}</span>
          <button
            type="button"
            onClick={() => void fetchValues(undefined, false)}
            className="inline-flex items-center gap-1 font-semibold text-indigo-700 hover:underline"
          >
            <RefreshIcon className="size-3" />
            <span>{t('common.retry')}</span>
          </button>
        </div>
      </div>
    );
  }

  if (fields.length === 0) {
    return null;
  }

  return (
    <section className="space-y-2.5 border-t border-slate-200/80 pt-3.5" aria-label={t('board.customFields')}>
      <div className="flex items-center justify-between gap-2">
        <h4 className="flex items-center gap-1.5 text-xs font-bold uppercase tracking-wider text-slate-500">
          <ListIcon className="size-3.5 text-indigo-600" />
          <span>{t('board.customFields')}</span>
        </h4>
        {canEdit && isDirty && (
          <button
            type="button"
            disabled={saving}
            onClick={() => void handleSave()}
            className="inline-flex min-h-7 items-center gap-1 rounded-lg bg-indigo-600 px-2.5 py-1 text-[11px] font-semibold text-white shadow-2xs transition hover:bg-indigo-700 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500 disabled:opacity-60"
          >
            {saving && <LoadingSpinner className="size-3 text-white" />}
            <span>{saving ? t('workspaceSettings.saving') : t('taskCustomFields.saveCustomFields')}</span>
          </button>
        )}
      </div>

      {saveError && (
        <p className="flex items-start gap-1.5 rounded-lg border border-rose-200 bg-rose-50 px-2.5 py-1.5 text-[11px] font-medium text-rose-800" role="alert">
          <AlertCircleIcon className="mt-0.5 size-3.5 shrink-0 text-rose-600" />
          <span>{saveError}</span>
        </p>
      )}
      {saveNotice && !saveError && (
        <p className="flex items-center gap-1.5 text-[11px] font-medium text-emerald-700" role="status">
          <CheckCircleIcon className="size-3.5 shrink-0" />
          <span>{saveNotice}</span>
        </p>
      )}

      <div className="space-y-2.5">
        {fields.map((entry) => {
          const inputId = `task-custom-field-${entry.fieldId}`;
          const draftValue = drafts[entry.fieldId] ?? '';
          const legacySelectValue = entry.fieldType === 'SELECT'
            && draftValue !== ''
            && !entry.options.includes(draftValue);

          const updateDraft = (next: string) => {
            setDrafts((current) => ({ ...current, [entry.fieldId]: next }));
            setSaveError(null);
            setSaveNotice(null);
          };

          return (
            <div key={entry.fieldId} className="space-y-1">
              <label htmlFor={inputId} className="flex items-center justify-between gap-1 text-xs font-semibold text-slate-700">
                <span className="truncate">{entry.name}</span>
                {entry.required && <span className="text-[10px] font-semibold text-amber-700">{t('taskCustomFields.required')}</span>}
              </label>

              {entry.fieldType === 'TEXT' && (
                <input
                  id={inputId}
                  type="text"
                  maxLength={MAX_TEXT_LENGTH}
                  disabled={!canEdit || saving}
                  value={draftValue}
                  placeholder={t('taskCustomFields.typeSomething')}
                  onChange={(event) => updateDraft(event.target.value)}
                  className="min-h-9 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                />
              )}

              {entry.fieldType === 'NUMBER' && (
                <input
                  id={inputId}
                  type="number"
                  step="any"
                  disabled={!canEdit || saving}
                  value={draftValue}
                  placeholder={t('taskCustomFields.enterANumber')}
                  onChange={(event) => updateDraft(event.target.value)}
                  className="min-h-9 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                />
              )}

              {entry.fieldType === 'SELECT' && (
                <select
                  id={inputId}
                  disabled={!canEdit || saving}
                  value={draftValue}
                  onChange={(event) => updateDraft(event.target.value)}
                  className="min-h-9 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs font-medium text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                >
                  <option value="">{t('taskCustomFields.notSelected')}</option>
                  {legacySelectValue && (
                    <option value={draftValue}>{t('taskCustomFields.oldValue', { draftValue })}</option>
                  )}
                  {entry.options.map((option) => (
                    <option key={option} value={option}>{option}</option>
                  ))}
                </select>
              )}

              {entry.fieldType === 'DATE' && (
                <input
                  id={inputId}
                  type="date"
                  min="0001-01-01"
                  max="9999-12-31"
                  disabled={!canEdit || saving}
                  value={draftValue}
                  onChange={(event) => updateDraft(event.target.value)}
                  className="min-h-9 w-full rounded-xl border border-slate-300/90 bg-white px-2.5 py-1.5 text-xs text-slate-900 outline-none transition focus:border-indigo-500 focus:ring-4 focus:ring-indigo-500/15 disabled:cursor-not-allowed disabled:bg-slate-100"
                />
              )}
            </div>
          );
        })}
      </div>
    </section>
  );
}
