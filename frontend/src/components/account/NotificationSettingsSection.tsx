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
  ASSIGNMENT: 'Giao việc',
  COMMENT: 'Bình luận',
  MENTION: 'Nhắc tên',
  CI_FAILURE: 'Lỗi CI',
  DEADLINE_RISK: 'Nguy cơ trễ hạn',
};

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

function formatDigestDate(value: string, timeZone: string) {
  const options = { dateStyle: 'medium', timeStyle: 'short' } as const;
  const instant = new Date(value);
  try {
    return new Intl.DateTimeFormat('vi-VN', { ...options, timeZone }).format(instant);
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
      if (!validPreferences(result)) throw new Error('Invalid notification preferences');
      setDraft(result);
      setSavedZone(result.zoneId);
      setScheduleErrors({});
      setReloadRequired(false);
      setMessage(null);
    } catch {
      if (!controller.signal.aborted) {
        setMessage({ tone: 'error', text: 'Không tải được tùy chọn thông báo. Vui lòng thử lại.' });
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
      errors.zoneId = 'Nhập tên múi giờ, ví dụ UTC hoặc Asia/Ho_Chi_Minh.';
    }
    if (!/^(?:[01]\d|2[0-3]):[0-5]\d$/.test(draft.digestTime)) {
      errors.digestTime = 'Nhập giờ và phút.';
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
        setMessage({ tone: 'error', text: 'Chưa xác nhận được thay đổi. Hãy tải lại để kiểm tra tùy chọn đã lưu.' });
        return;
      }
      setDraft(result);
      setSavedZone(result.zoneId);
      setMessage({ tone: 'success', text: 'Đã lưu tùy chọn thông báo.' });
    } catch (reason) {
      if (controller.signal.aborted) return;
      let text = 'Không lưu được tùy chọn thông báo. Vui lòng thử lại.';
      if (hasProblemCode(reason, AuthErrorCode.RateLimitExceeded) || (reason instanceof ApiError && reason.status === 429)) {
        saveWait.start(retryAfterSeconds(reason) ?? 0);
        text = 'Bạn đã lưu quá nhiều lần trong thời gian ngắn.';
      } else if (reason instanceof ApiError && reason.status === 409) {
        setReloadRequired(true);
        text = 'Tùy chọn đã thay đổi ở phiên khác. Hãy tải lại trước khi lưu.';
      } else if (reason instanceof ApiError && reason.status === 400) {
        const fields = fieldErrors(reason);
        setScheduleErrors({
          zoneId: fields.zoneId ? 'Chọn múi giờ được DevFlow hỗ trợ.' : undefined,
          digestTime: fields.digestTime ? 'Nhập giờ và phút.' : undefined,
        });
        text = 'Kiểm tra lại tùy chọn thông báo rồi thử lại.';
      } else if (reason instanceof ApiError && reason.uncertain) {
        setReloadRequired(true);
        text = 'Chưa xác nhận được thay đổi. Hãy tải lại để kiểm tra tùy chọn đã lưu.';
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
        setPreviewError('Bạn đã xem trước quá nhiều lần trong thời gian ngắn.');
      } else {
        setPreviewError('Không tải được bản xem trước. Vui lòng thử lại.');
      }
    } finally {
      if (previewRequest.current === controller) {
        previewRequest.current = null;
        setPreviewLoading(false);
      }
    }
  }

  return (
    <section aria-labelledby={sectionId} className="space-y-4 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <h2 id={sectionId} className="text-base font-bold text-[var(--df-ink)]">Tùy chọn thông báo</h2>
      {loading && <p role="status" className="text-sm text-slate-600 dark:text-slate-300">Đang tải tùy chọn thông báo…</p>}
      {message && <FormAlert tone={message.tone}>
        {message.text}
        {saveWait.active && <span aria-hidden="true"> Thử lại sau {saveWait.remaining} giây.</span>}
      </FormAlert>}
      {(!draft || reloadRequired) && !loading && (
        <SecondaryButton onClick={() => void load()}>
          {draft ? 'Bỏ thay đổi và tải lại' : 'Thử tải lại'}
        </SecondaryButton>
      )}
      {draft && (
        <>
          <form onSubmit={(event) => void save(event)} noValidate className="space-y-4">
            <fieldset disabled={loading || saving} className="min-w-0 space-y-2">
              <legend className="text-sm font-semibold text-slate-800 dark:text-slate-200">Kênh nhận theo hoạt động</legend>
              <p className="hidden text-right text-xs font-semibold text-slate-700 sm:block dark:text-slate-300" aria-hidden="true">Email</p>
              {notificationCategories.map((category) => (
                <div
                  key={category}
                  className="grid grid-cols-[minmax(0,1fr)_minmax(4rem,auto)] items-center gap-x-3 gap-y-2 border-b border-[var(--df-border)] pb-2 sm:grid-cols-[minmax(0,1fr)_auto_10rem]"
                >
                  <span className="min-w-0 text-sm font-medium text-slate-800 dark:text-slate-100">{labels[category]}</span>
                  <label className="flex min-h-9 items-center gap-2 text-xs font-semibold text-slate-700 dark:text-slate-300">
                    <input
                      type="checkbox"
                      checked={draft.channels[category].inApp}
                      onChange={(event) => updateChannel(category, { inApp: event.target.checked })}
                      className="size-4 shrink-0 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
                    />
                    <span><span className="sr-only">{labels[category]} </span>Trong ứng dụng</span>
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
                      <option value="OFF">Tắt</option>
                      <option value="IMMEDIATE">Gửi ngay</option>
                      <option value="DAILY">Hằng ngày</option>
                    </select>
                  </div>
                </div>
              ))}
            </fieldset>

            <fieldset disabled={loading || saving} className="min-w-0 space-y-2">
              <legend className="text-sm font-semibold text-slate-800 dark:text-slate-200">Lịch gửi bản tin</legend>
              <p className="text-xs leading-5 text-slate-600 dark:text-slate-300">
                Email hằng ngày tổng hợp hoạt động của ngày hôm trước theo múi giờ bạn chọn.
              </p>
              <div className="grid gap-3 sm:grid-cols-[minmax(0,1fr)_minmax(0,0.7fr)]">
                <TextField
                  label="Múi giờ"
                  value={draft.zoneId}
                  error={scheduleErrors.zoneId}
                  hint="Ví dụ UTC hoặc Asia/Ho_Chi_Minh."
                  onChange={(event) => updateSchedule('zoneId', event.target.value)}
                  autoCapitalize="none"
                  autoComplete="off"
                  spellCheck={false}
                />
                <TextField
                  label="Giờ gửi hằng ngày"
                  type="time"
                  value={draft.digestTime}
                  error={scheduleErrors.digestTime}
                  onChange={(event) => updateSchedule('digestTime', event.target.value)}
                />
              </div>
            </fieldset>
            <SubmitButton busy={saving} busyLabel="Đang lưu…" disabled={loading || reloadRequired || saveWait.active}>
              Lưu tùy chọn
            </SubmitButton>
          </form>

          <div className="space-y-2 border-t border-slate-200/90 pt-4 dark:border-slate-800">
            <p className="text-xs leading-5 text-slate-600 dark:text-slate-300">Bản xem trước sử dụng các tùy chọn đã lưu.</p>
            <SecondaryButton disabled={loading || saving || previewLoading || previewWait.active} onClick={() => void loadPreview()}>
              {previewLoading ? 'Đang tải bản xem trước…' : 'Xem trước bản tin'}
            </SecondaryButton>
            {previewError && <FormAlert tone="error">
              {previewError}
              {previewWait.active && <span aria-hidden="true"> Thử lại sau {previewWait.remaining} giây.</span>}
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
        Bản tin tiếp theo vào <time dateTime={preview.scheduledAt}>{formatDigestDate(preview.scheduledAt, preview.zoneId)}</time>
        {' '}({preview.zoneId}).{' '}
        {preview.total === 0
          ? 'Chưa có hoạt động nào cho bản tin này.'
          : `Có ${preview.total} hoạt động trong bản tin.`}
      </p>
      {preview.items.length > 0 && (
        <ul className="divide-y divide-slate-200 dark:divide-slate-800" aria-label="Hoạt động trong bản tin">
          {preview.items.map((item, index) => (
            <li key={`${item.workspaceId}:${item.taskId}:${item.occurredAt}:${index}`} className="flex flex-wrap justify-between gap-x-3 py-1.5">
              <span className="font-medium">{labels[item.category]}</span>
              <time dateTime={item.occurredAt} className="text-xs">{formatDigestDate(item.occurredAt, preview.zoneId)}</time>
            </li>
          ))}
        </ul>
      )}
      {preview.truncated && <p className="text-xs">Đang hiển thị {preview.items.length}/{preview.total} hoạt động.</p>}
    </div>
  );
}
