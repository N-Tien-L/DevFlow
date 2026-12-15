import { useCallback, useEffect, useId, useRef, useState, type FormEvent } from 'react';
import { getNotificationDigestPreview, getNotificationPreferences, saveNotificationPreferences } from '../../api/notificationApi';
import { AuthErrorCode, fieldErrors, hasProblemCode, retryAfterSeconds } from '../../api/problemDetail';
import { useAuth } from '../../auth/AuthProvider';
import { useCountdown } from '../../hooks/useCountdown';
import { ApiError } from '../../types/board';
import {
  notificationCategories,
  type NotificationCategory,
  type NotificationChannelPreference,
  type NotificationDigestPreview,
  type NotificationEmailMode,
  type NotificationPreferences,
} from '../../types/notification';
import { FormAlert, SecondaryButton, SubmitButton, TextField } from '../auth/FormControls';

const labels: Record<NotificationCategory, string> = {
  ASSIGNMENT: 'Assignments',
  COMMENT: 'Comments',
  MENTION: 'Mentions',
  CI_FAILURE: 'CI failures',
  DEADLINE_RISK: 'Deadline risks',
};

interface ScheduleErrors {
  zoneId?: string;
  digestTime?: string;
}

type SettingsMessage = {
  tone: 'error' | 'success';
  text: string;
};

function isKnownTimeZone(zoneId: string): boolean {
  // Intl also accepts fixed offsets in some browsers. The API takes named zones.
  if (!/^[A-Za-z]/.test(zoneId)) return false;
  try {
    new Intl.DateTimeFormat('en', { timeZone: zoneId });
    return true;
  } catch {
    return false;
  }
}

function formatDigestDate(value: string, timeZone: string) {
  const options = { dateStyle: 'medium', timeStyle: 'short' } as const;
  const instant = new Date(value);
  try {
    return new Intl.DateTimeFormat('en', { ...options, timeZone }).format(instant);
  } catch {
    // Browser and server timezone databases can be different versions.
    return instant.toISOString();
  }
}

export function NotificationSettingsSection() {
  const { user, sessionGeneration } = useAuth();
  if (!user) return null;
  return <NotificationSettingsForm key={JSON.stringify([user.id, sessionGeneration])} />;
}

function NotificationSettingsForm() {
  const { request } = useAuth();
  const sectionId = useId();
  const [draft, setDraft] = useState<NotificationPreferences | null>(null);
  const [savedZone, setSavedZone] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);
  const [reloadRequired, setReloadRequired] = useState(false);
  const [scheduleErrors, setScheduleErrors] = useState<ScheduleErrors>({});
  const [message, setMessage] = useState<SettingsMessage | null>(null);
  const [preview, setPreview] = useState<NotificationDigestPreview | null>(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [previewError, setPreviewError] = useState('');
  const settingsRequest = useRef<AbortController | null>(null);
  const previewRequest = useRef<AbortController | null>(null);
  const saveWait = useCountdown();
  const previewWait = useCountdown();

  const load = useCallback(async () => {
    if (settingsRequest.current) return;
    const controller = new AbortController();
    settingsRequest.current = controller;
    setLoading(true);
    try {
      const result = await getNotificationPreferences(request, controller.signal);
      if (controller.signal.aborted) return;
      setDraft(result);
      setSavedZone(result.zoneId);
      setScheduleErrors({});
      setReloadRequired(false);
      setMessage(null);
    } catch {
      if (!controller.signal.aborted) {
        setMessage({ tone: 'error', text: 'Could not load saved notification preferences. Try again.' });
      }
    } finally {
      if (settingsRequest.current === controller) {
        settingsRequest.current = null;
        setLoading(false);
      }
    }
  }, [request]);

  useEffect(() => {
    void load();
    return () => {
      settingsRequest.current?.abort();
      settingsRequest.current = null;
      previewRequest.current?.abort();
      previewRequest.current = null;
    };
  }, [load]);

  function updateChannel(category: NotificationCategory, change: Partial<NotificationChannelPreference>) {
    setDraft((current) => current && ({
      ...current,
      channels: { ...current.channels, [category]: { ...current.channels[category], ...change } },
    }));
    setMessage((current) => current?.tone === 'success' ? null : current);
  }

  function updateSchedule(field: keyof ScheduleErrors, value: string) {
    setDraft((current) => current && { ...current, [field]: value });
    setScheduleErrors((current) => ({ ...current, [field]: undefined }));
    setMessage((current) => current?.tone === 'success' ? null : current);
  }

  async function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!draft || settingsRequest.current || reloadRequired || saveWait.active) return;
    const zoneId = draft.zoneId.trim();
    const errors: ScheduleErrors = {};
    if (zoneId !== savedZone && !isKnownTimeZone(zoneId)) {
      errors.zoneId = 'Enter a named time zone such as UTC or America/New_York.';
    }
    if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(draft.digestTime)) {
      errors.digestTime = 'Enter a time in hours and minutes.';
    }
    setScheduleErrors(errors);
    setMessage(null);
    if (errors.zoneId || errors.digestTime) return;

    const controller = new AbortController();
    settingsRequest.current = controller;
    previewRequest.current?.abort();
    previewRequest.current = null;
    setPreviewLoading(false);
    setPreview(null);
    setPreviewError('');
    setSaving(true);
    try {
      const result = await saveNotificationPreferences(request, { ...draft, zoneId }, controller.signal);
      if (controller.signal.aborted) return;
      setDraft(result);
      setSavedZone(result.zoneId);
      setMessage({ tone: 'success', text: 'Notification preferences saved.' });
    } catch (reason) {
      if (controller.signal.aborted) return;
      let text = 'Could not save notification preferences. Try again.';
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        saveWait.start(retryAfterSeconds(reason) ?? 0);
        text = 'Too many attempts to save preferences.';
      } else if (reason instanceof ApiError && reason.status === 409) {
        setReloadRequired(true);
        text = 'Notification preferences changed in another session. Reload saved preferences before saving again.';
      } else if (reason instanceof ApiError && reason.status === 400) {
        const fields = fieldErrors(reason);
        setScheduleErrors({
          zoneId: fields.zoneId ? 'Choose a time zone supported by DevFlow.' : undefined,
          digestTime: fields.digestTime ? 'Enter a time in hours and minutes.' : undefined,
        });
        text = 'Check the notification preferences and try again.';
      } else if (reason instanceof ApiError && reason.uncertain) {
        setReloadRequired(true);
        text = 'Could not confirm the save. Reload saved preferences to see whether it was applied.';
      }
      setMessage({ tone: 'error', text });
    } finally {
      if (settingsRequest.current === controller) {
        settingsRequest.current = null;
        setSaving(false);
      }
    }
  }

  async function loadPreview() {
    if (settingsRequest.current || previewRequest.current || previewWait.active) return;
    const controller = new AbortController();
    previewRequest.current = controller;
    setPreviewLoading(true);
    setPreview(null);
    setPreviewError('');
    try {
      const result = await getNotificationDigestPreview(request, controller.signal);
      if (!controller.signal.aborted) setPreview(result);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        previewWait.start(retryAfterSeconds(reason) ?? 0);
        setPreviewError('Too many digest preview requests.');
      } else {
        setPreviewError('Could not load the digest preview. Try again.');
      }
    } finally {
      if (previewRequest.current === controller) {
        previewRequest.current = null;
        setPreviewLoading(false);
      }
    }
  }

  return (
    <section aria-labelledby={sectionId} className="space-y-4 rounded-2xl border border-slate-200/90 p-4 dark:border-slate-800">
      <h2 id={sectionId} className="text-sm font-bold text-slate-950 dark:text-white">Notification preferences</h2>
      {loading && <p role="status" className="text-sm text-slate-600 dark:text-slate-300">Loading notification preferences…</p>}
      {message && <FormAlert tone={message.tone}>
        {message.text}
        {saveWait.active && <span aria-hidden="true"> Try again in {saveWait.remaining}s.</span>}
      </FormAlert>}
      {(!draft || reloadRequired) && !loading && (
        <SecondaryButton onClick={() => void load()}>
          {draft ? 'Discard edits and reload' : 'Retry loading preferences'}
        </SecondaryButton>
      )}
      {draft && (
        <>
          <form onSubmit={(event) => void save(event)} noValidate className="space-y-4">
            <fieldset disabled={loading || saving} className="min-w-0 space-y-2">
              <legend className="text-sm font-semibold text-slate-800 dark:text-slate-200">Delivery by activity</legend>
              <p className="hidden px-3 text-right text-xs font-semibold text-slate-700 sm:block dark:text-slate-300" aria-hidden="true">Email</p>
              {notificationCategories.map((category) => (
                <div
                  key={category}
                  className="grid grid-cols-[minmax(0,1fr)_minmax(4rem,auto)] items-center gap-x-3 gap-y-2 rounded-xl border border-slate-200/90 px-3 py-2 sm:grid-cols-[minmax(0,1fr)_auto_minmax(7rem,auto)] dark:border-slate-800"
                >
                  <span className="min-w-0 text-sm font-medium text-slate-800 dark:text-slate-100">{labels[category]}</span>
                  <label className="flex min-h-9 items-center gap-2 text-xs font-semibold text-slate-700 dark:text-slate-300">
                    <input
                      type="checkbox"
                      checked={draft.channels[category].inApp}
                      onChange={(event) => updateChannel(category, { inApp: event.target.checked })}
                      className="size-4 shrink-0 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
                    />
                    <span><span className="sr-only">{labels[category]} </span>In-app</span>
                  </label>
                  <div className="col-span-2 flex items-center justify-between gap-2 sm:col-span-1">
                    <label htmlFor={`${sectionId}-${category}`} className="text-xs font-semibold text-slate-700 sm:sr-only dark:text-slate-300">
                      <span className="sr-only">{labels[category]} </span>Email
                    </label>
                    <select
                      id={`${sectionId}-${category}`}
                      value={draft.channels[category].email}
                      onChange={(event) => updateChannel(category, { email: event.target.value as NotificationEmailMode })}
                      className="min-h-9 min-w-28 rounded-lg border border-slate-300 bg-white px-2 text-sm text-slate-800 focus-visible:outline-2 focus-visible:outline-indigo-500 sm:w-full dark:border-slate-700 dark:bg-slate-950 dark:text-slate-100"
                    >
                      <option value="OFF">Off</option>
                      <option value="IMMEDIATE">Immediate</option>
                      <option value="DAILY">Daily</option>
                    </select>
                  </div>
                </div>
              ))}
            </fieldset>

            <fieldset disabled={loading || saving} className="min-w-0 space-y-2">
              <legend className="text-sm font-semibold text-slate-800 dark:text-slate-200">Daily digest schedule</legend>
              <p className="text-xs leading-5 text-slate-600 dark:text-slate-300">
                Daily email summarizes eligible activity from the previous local day.
              </p>
              <div className="grid gap-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,0.7fr)]">
                <TextField
                  label="Time zone"
                  value={draft.zoneId}
                  error={scheduleErrors.zoneId}
                  hint="Use a name such as UTC or America/New_York."
                  onChange={(event) => updateSchedule('zoneId', event.target.value)}
                  autoCapitalize="none"
                  autoComplete="off"
                  spellCheck={false}
                />
                <TextField
                  label="Daily send time"
                  type="time"
                  value={draft.digestTime}
                  error={scheduleErrors.digestTime}
                  onChange={(event) => updateSchedule('digestTime', event.target.value)}
                />
              </div>
            </fieldset>
            <SubmitButton busy={saving} busyLabel="Saving preferences…" disabled={loading || reloadRequired || saveWait.active}>
              Save preferences
            </SubmitButton>
          </form>

          <div className="space-y-2 border-t border-slate-200/90 pt-4 dark:border-slate-800">
            <p className="text-xs leading-5 text-slate-600 dark:text-slate-300">Preview uses your saved preferences.</p>
            <SecondaryButton disabled={loading || saving || previewLoading || previewWait.active} onClick={() => void loadPreview()}>
              {previewLoading ? 'Loading digest preview…' : 'Preview daily digest'}
            </SecondaryButton>
            {previewError && <FormAlert tone="error">
              {previewError}
              {previewWait.active && <span aria-hidden="true"> Try again in {previewWait.remaining}s.</span>}
            </FormAlert>}
            {preview && <DigestPreview preview={preview} />}
          </div>
        </>
      )}
    </section>
  );
}

function DigestPreview({ preview }: { preview: NotificationDigestPreview }) {
  return (
    <div className="space-y-2 rounded-xl bg-slate-50 p-3 text-sm text-slate-700 dark:bg-slate-950/70 dark:text-slate-200">
      <p role="status">
        Next digest on <time dateTime={preview.scheduledAt}>{formatDigestDate(preview.scheduledAt, preview.zoneId)}</time>
        {' '}({preview.zoneId}).{' '}
        {preview.total === 0
          ? 'No activity is eligible for this digest.'
          : `${preview.total} eligible ${preview.total === 1 ? 'item' : 'items'}.`}
      </p>
      {preview.items.length > 0 && (
        <ul className="divide-y divide-slate-200 dark:divide-slate-800" aria-label="Digest activity">
          {preview.items.map((item, index) => (
            <li key={`${item.workspaceId}:${item.taskId}:${item.occurredAt}:${index}`} className="flex flex-wrap justify-between gap-x-3 py-1.5">
              <span className="font-medium">{labels[item.category]}</span>
              <time dateTime={item.occurredAt} className="text-xs">{formatDigestDate(item.occurredAt, preview.zoneId)}</time>
            </li>
          ))}
        </ul>
      )}
      {preview.truncated && <p className="text-xs">Showing {preview.items.length} of {preview.total} items.</p>}
    </div>
  );
}
