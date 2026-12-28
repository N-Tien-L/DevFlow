import { useI18n } from '../../i18n/I18nProvider';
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
import { Badge } from '../common/UiPrimitives';

const labels = {
  ASSIGNMENT: 'preferences.assignment',
  COMMENT: 'preferences.comment',
  MENTION: 'preferences.mention',
  CI_FAILURE: 'preferences.ci',
  DEADLINE_RISK: 'preferences.risk',
} as const;

interface ScheduleErrors {
  zoneId?: string;
  digestTime?: string;
}

type SettingsMessage = {
  tone: 'error' | 'success';
  text: string;
};

// A successful status can still carry a partial payload. Never replace a draft
// with missing channels or invent delivery defaults on the user's behalf.
function validPreferences(value: NotificationPreferences): boolean {
  return Number.isSafeInteger(value?.version) && value.version >= 0
    && typeof value.zoneId === 'string' && value.zoneId.trim().length > 0
    && typeof value.digestTime === 'string' && /^(?:[01]\d|2[0-3]):[0-5]\d$/.test(value.digestTime)
    && notificationCategories.every((category) => {
      const channel = value.channels?.[category];
      return typeof channel?.inApp === 'boolean' && ['OFF', 'IMMEDIATE', 'DAILY'].includes(channel.email);
    });
}

function validPreview(value: NotificationDigestPreview): boolean {
  return typeof value?.zoneId === 'string' && Number.isFinite(Date.parse(value.scheduledAt))
    && Number.isSafeInteger(value.total) && value.total >= 0 && Array.isArray(value.items)
    && value.items.every((item) => notificationCategories.includes(item?.category)
      && Number.isFinite(Date.parse(item.occurredAt)));
}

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

function formatDigestDate(value: string, timeZone: string, locale: string) {
  const options = { dateStyle: 'medium', timeStyle: 'short' } as const;
  const instant = new Date(value);
  try {
    return new Intl.DateTimeFormat(locale, { ...options, timeZone }).format(instant);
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
  const { t } = useI18n();
  const { request } = useAuth();
  const sectionId = useId();
  const [draft, setDraft] = useState<NotificationPreferences | null>(null);
  const [savedSnapshot, setSavedSnapshot] = useState<NotificationPreferences | null>(null);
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

  const translate = useRef(t);
  translate.current = t;
  const load = useCallback(async () => {
    if (settingsRequest.current) return;
    const controller = new AbortController();
    settingsRequest.current = controller;
    setLoading(true);
    try {
      const result = await getNotificationPreferences(request, controller.signal);
      if (controller.signal.aborted) return;
      if (!validPreferences(result)) throw new Error('Invalid notification preferences');
      setDraft(result);
      setSavedSnapshot(result);
      setSavedZone(result.zoneId);
      setScheduleErrors({});
      setReloadRequired(false);
      setMessage(null);
    } catch {
      if (!controller.signal.aborted) {
        setMessage({ tone: 'error', text: translate.current('preferences.loadError') });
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
      errors.zoneId = t('preferences.zoneHint');
    }
    if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(draft.digestTime)) {
      errors.digestTime = t('preferences.timeHint');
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
      if (!validPreferences(result)) {
        setReloadRequired(true);
        setMessage({ tone: 'error', text: t('preferences.uncertain') });
        return;
      }
      setDraft(result);
      setSavedSnapshot(result);
      setSavedZone(result.zoneId);
      setMessage({ tone: 'success', text: t('preferences.saved') });
    } catch (reason) {
      if (controller.signal.aborted) return;
      let text = t('preferences.saveFailed');
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        saveWait.start(retryAfterSeconds(reason) ?? 0);
        text = t('preferences.throttle');
      } else if (reason instanceof ApiError && reason.status === 409) {
        setReloadRequired(true);
        text = t('preferences.conflict');
      } else if (reason instanceof ApiError && reason.status === 400) {
        const fields = fieldErrors(reason);
        setScheduleErrors({
          zoneId: fields.zoneId ? t('preferences.invalidZone') : undefined,
          digestTime: fields.digestTime ? t('preferences.timeHint') : undefined,
        });
        text = t('preferences.invalid');
      } else if (reason instanceof ApiError && reason.uncertain) {
        setReloadRequired(true);
        text = t('preferences.uncertain');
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
      if (controller.signal.aborted) return;
      if (!validPreview(result)) throw new Error('Invalid notification digest');
      setPreview(result);
    } catch (reason) {
      if (controller.signal.aborted) return;
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        previewWait.start(retryAfterSeconds(reason) ?? 0);
        setPreviewError(t('preferences.previewRate'));
      } else {
        setPreviewError(t('preferences.previewError'));
      }
    } finally {
      if (previewRequest.current === controller) {
        previewRequest.current = null;
        setPreviewLoading(false);
      }
    }
  }

  const hasUnsavedChanges = Boolean(
    draft && savedSnapshot && (
      draft.zoneId !== savedSnapshot.zoneId
      || draft.digestTime !== savedSnapshot.digestTime
      || draft.emailLanguage !== savedSnapshot.emailLanguage
      || notificationCategories.some((category) => (
        draft.channels[category].inApp !== savedSnapshot.channels[category].inApp
        || draft.channels[category].email !== savedSnapshot.channels[category].email
      ))
    ),
  );

  return (
    <section aria-labelledby={sectionId} className="space-y-4 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5">
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="min-w-0 space-y-1">
          <h2 id={sectionId} className="text-base font-bold text-[var(--df-ink)]">{t('preferences.title')}</h2>
          <p className="text-xs leading-5 text-[var(--df-ink-muted)]">
            {t('preferences.scope')}
          </p>
        </div>
        <Badge tone="neutral">{t('preferences.personal')}</Badge>
      </div>
      {loading && <p role="status" className="text-sm text-[var(--df-ink-secondary)]">{t('preferences.loading')}</p>}
      {message && <FormAlert tone={message.tone}>
        {message.text}
        {saveWait.active && <span aria-hidden="true"> {t('webhooks.retryIn')} {saveWait.remaining} {t('webhooks.seconds')}</span>}
      </FormAlert>}
      {(!draft || reloadRequired) && !loading && (
        <SecondaryButton onClick={() => void load()}>
          {draft ? t('preferences.reload') : t('repository.retry')}
        </SecondaryButton>
      )}
      {draft && (
        <>
          <form onSubmit={(event) => void save(event)} noValidate className="space-y-4">
            <fieldset disabled={loading || saving} className="min-w-0 overflow-hidden rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
              <legend className="sr-only">{t('preferences.channels')}</legend>
              <div className="hidden items-center gap-x-3 bg-[var(--df-surface-subtle)] px-4 py-2.5 text-xs font-semibold text-[var(--df-ink-secondary)] sm:grid sm:grid-cols-[minmax(0,1fr)_9.5rem_10rem]" aria-hidden="true">
                <span>{t('preferences.channels')}</span>
                <span>{t('preferences.inApp')}</span>
                <span className="text-right">Email</span>
              </div>
              <div className="divide-y divide-[var(--df-border)]">
                {notificationCategories.map((category) => (
                  <div
                    key={category}
                    className="grid grid-cols-[minmax(0,1fr)_minmax(4rem,auto)] items-center gap-x-3 gap-y-2 px-4 py-3 sm:grid-cols-[minmax(0,1fr)_9.5rem_10rem]"
                  >
                    <span className="min-w-0 text-sm font-medium text-[var(--df-ink)]">{t(labels[category])}</span>
                    <label className="flex min-h-9 items-center gap-2 text-xs font-semibold text-[var(--df-ink-secondary)]">
                      <input
                        type="checkbox"
                        checked={draft.channels[category].inApp}
                        onChange={(event) => updateChannel(category, { inApp: event.target.checked })}
                        className="size-4 shrink-0 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
                      />
                      <span><span className="sr-only">{t(labels[category])} </span>{t('preferences.inApp')}</span>
                    </label>
                    <div className="col-span-2 flex items-center justify-between gap-2 sm:col-span-1">
                      <label htmlFor={`${sectionId}-${category}`} className="text-xs font-semibold text-[var(--df-ink-secondary)] sm:sr-only">
                        <span className="sr-only">{t(labels[category])} </span>Email
                      </label>
                      <select
                        id={`${sectionId}-${category}`}
                        value={draft.channels[category].email}
                        onChange={(event) => updateChannel(category, { email: event.target.value as NotificationEmailMode })}
                        className="min-h-9 min-w-28 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2 text-sm text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500 sm:w-full"
                      >
                        <option value="OFF">{t('preferences.off')}</option>
                        <option value="IMMEDIATE">{t('preferences.instant')}</option>
                        <option value="DAILY">{t('preferences.daily')}</option>
                      </select>
                    </div>
                  </div>
                ))}
              </div>
            </fieldset>

            <fieldset disabled={loading || saving} className="min-w-0 space-y-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
              <legend className="text-sm font-semibold text-[var(--df-ink)]">{t('preferences.schedule')}</legend>
              <p className="text-xs leading-5 text-[var(--df-ink-muted)]">
                {t('preferences.scheduleHint')}
              </p>
              <div className="grid gap-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,0.7fr)]">
                <TextField
                  label={t('preferences.zone')}
                  value={draft.zoneId}
                  error={scheduleErrors.zoneId}
                  hint={t('preferences.example')}
                  onChange={(event) => updateSchedule('zoneId', event.target.value)}
                  autoCapitalize="none"
                  autoComplete="off"
                  spellCheck={false}
                />
                <TextField
                  label={t('preferences.time')}
                  type="time"
                  value={draft.digestTime}
                  error={scheduleErrors.digestTime}
                  onChange={(event) => updateSchedule('digestTime', event.target.value)}
                />
              </div>
              <label className="flex flex-wrap items-center gap-2 text-sm font-medium text-[var(--df-ink)]">
                <span>{t('preferences.emailLanguage')}</span>
                <select
                  value={draft.emailLanguage ?? 'vi'}
                  onChange={(event) => {
                    const emailLanguage = event.target.value as NotificationPreferences['emailLanguage'];
                    setDraft((current) => current && { ...current, emailLanguage });
                    setMessage((current) => current?.tone === 'success' ? null : current);
                  }}
                  className="min-h-9 min-w-28 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2 text-sm text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                >
                  <option value="vi" lang="vi">Tiếng Việt</option>
                  <option value="en" lang="en">English</option>
                </select>
              </label>
            </fieldset>
            <div className="flex flex-wrap items-center gap-3">
              <SubmitButton busy={saving} busyLabel={t('preferences.saving')} disabled={loading || reloadRequired || saveWait.active}>
                {t('preferences.save')}
              </SubmitButton>
              {hasUnsavedChanges && (
                <Badge tone="warning">{t('preferences.dirty')}</Badge>
              )}
            </div>
          </form>

          <div className="space-y-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-4">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <p className="text-xs leading-5 text-[var(--df-ink-secondary)]">
                {t('preferences.previewHint')}
              </p>
              <Badge tone="neutral">{t('preferences.persisted')}</Badge>
            </div>
            <SecondaryButton disabled={loading || saving || previewLoading || previewWait.active} onClick={() => void loadPreview()}>
              {previewLoading ? t('preferences.previewLoading') : t('preferences.preview')}
            </SecondaryButton>
            {previewError && <FormAlert tone="error">
              {previewError}
              {previewWait.active && <span aria-hidden="true"> {t('webhooks.retryIn')} {previewWait.remaining} {t('webhooks.seconds')}</span>}
            </FormAlert>}
            {preview && <DigestPreview preview={preview} />}
          </div>
        </>
      )}
    </section>
  );
}

function DigestPreview({ preview }: { preview: NotificationDigestPreview }) {
  const { t, locale } = useI18n();
  return (
    <div className="space-y-2 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3 text-sm text-[var(--df-ink-secondary)]">
      <p className="text-[11px] font-semibold uppercase tracking-wide text-[var(--df-ink-muted)]">
        {t('preferences.previewTitle')}
      </p>
      <p role="status">
        {t('preferences.next')} <time dateTime={preview.scheduledAt}>{formatDigestDate(preview.scheduledAt, preview.zoneId, locale)}</time>
        {' '}({preview.zoneId}).{' '}
        {preview.total === 0
          ? t('preferences.empty')
          : t('preferences.total', { total: preview.total })}
      </p>
      {preview.items.length > 0 && (
        <ul className="divide-y divide-[var(--df-border)]" aria-label={t('preferences.activity')}>
          {preview.items.map((item, index) => (
            <li key={`${item.workspaceId}:${item.taskId}:${item.occurredAt}:${index}`} className="flex flex-wrap justify-between gap-x-3 py-1.5">
              <span className="font-medium text-[var(--df-ink)]">{t(labels[item.category])}</span>
              <time dateTime={item.occurredAt} className="text-xs text-[var(--df-ink-muted)]">{formatDigestDate(item.occurredAt, preview.zoneId, locale)}</time>
            </li>
          ))}
        </ul>
      )}
      {preview.truncated && <p className="text-xs text-[var(--df-ink-muted)]">{t('preferences.showing')} {preview.items.length}/{preview.total} {t('preferences.items')}</p>}
    </div>
  );
}
