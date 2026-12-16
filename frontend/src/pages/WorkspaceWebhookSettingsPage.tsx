import { useCallback, useEffect, useMemo, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { ApiError, type WorkspaceSummary } from '../types/board';
import {
  CHAT_WEBHOOK_EVENT_FAMILIES,
  CHAT_WEBHOOK_PLATFORMS,
  type ChatWebhookDestination,
  type ChatWebhookEventFamily,
  type ChatWebhookPlatform,
  type ChatWebhookTestResult,
} from '../types/webhook';
import { listWorkspaces } from '../api/boardApi';
import {
  createChatWebhook,
  deleteChatWebhook,
  listChatWebhooks,
  testChatWebhook,
  updateChatWebhook,
} from '../api/workspaceWebhookApi';
import { fieldErrors, hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { Badge, LoadingSpinner, RoleBadge, type BadgeTone } from '../components/common/UiPrimitives';
import { useCountdown } from '../hooks/useCountdown';

const MANAGER_ROLES = new Set(['OWNER', 'ADMIN']);
/** Verified against the backend CHECK constraints: label 1..80, URL admitted as HTTPS on port 443. */
const LABEL_MAX = 80;
/** Mirrors `ChatWebhookStore.MAX_DESTINATIONS`; the server also enforces it. */
const MAX_DESTINATIONS = 10;

const PLATFORM_LABELS: Record<ChatWebhookPlatform, string> = {
  SLACK: 'Slack',
  DISCORD: 'Discord',
  TEAMS: 'Microsoft Teams',
};

const EVENT_LABELS: Record<ChatWebhookEventFamily, string> = {
  CI_FAILURE: 'CI thất bại',
  PR_OPENED: 'PR mở',
  PR_MERGED: 'PR đã merge',
  DEADLINE_RISK: 'Rủi ro deadline',
};

function breakerTone(state: string): BadgeTone {
  if (state === 'OPEN') return 'danger';
  if (state === 'HALF_OPEN') return 'warning';
  return 'success';
}

function isRateLimited(error: unknown): boolean {
  if (hasProblemCode(error, 'NOTIFICATION_RATE_LIMITED')) return true;
  return error instanceof ApiError && error.status === 429;
}

function messageFor(error: unknown): string {
  if (hasProblemCode(error, 'WORKSPACE_ADMIN_REQUIRED')) {
    return 'Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý webhook thông báo chat.';
  }
  if (hasProblemCode(error, 'WEBHOOK_TARGET_BLOCKED')) {
    return 'URL webhook bị chặn: chỉ chấp nhận HTTPS cổng 443 trỏ tới host công khai thuộc nền tảng đã chọn.';
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_STORAGE_UNAVAILABLE')) {
    return 'Máy chủ chưa cấu hình khoá mã hoá webhook nên không thể lưu URL. Liên hệ quản trị viên triển khai.';
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_UNREADABLE')) {
    return 'Không giải mã được URL webhook đã lưu. Hãy thay thế bằng một URL mới.';
  }
  if (hasProblemCode(error, 'WEBHOOK_NOT_FOUND')) {
    return 'Đích webhook không còn tồn tại. Tải lại danh sách rồi thử lại.';
  }
  if (hasProblemCode(error, 'WORKSPACE_NOT_FOUND')) {
    return 'Không tìm thấy workspace hoặc bạn không còn là thành viên.';
  }
  if (isRateLimited(error)) {
    const wait = retryAfterSeconds(error);
    return wait
      ? `Bạn thao tác quá nhanh. Vui lòng thử lại sau ${wait} giây.`
      : 'Bạn thao tác quá nhanh. Vui lòng thử lại sau ít giây.';
  }
  if (error instanceof ApiError) {
    return error.problem?.detail || error.problem?.title || error.message;
  }
  return error instanceof Error ? error.message : 'Yêu cầu không thành công.';
}

function fieldMessages(error: unknown): Record<string, string> {
  const errors = fieldErrors(error);
  // Unknown fields are already rejected by the API; render only the messages it sent.
  return Object.fromEntries(Object.entries(errors).map(([field, message]) => [field, String(message)]));
}

interface CreateDraft {
  label: string;
  platform: ChatWebhookPlatform;
  url: string;
  events: ChatWebhookEventFamily[];
  enabled: boolean;
}

interface EditDraft {
  label: string;
  platform: ChatWebhookPlatform;
  url: string;
  events: ChatWebhookEventFamily[];
  enabled: boolean;
}

const EMPTY_CREATE: CreateDraft = { label: '', platform: 'SLACK', url: '', events: ['CI_FAILURE'], enabled: true };

function toggleEvent<T extends ChatWebhookEventFamily>(events: T[], family: T): T[] {
  return events.includes(family) ? events.filter((item) => item !== family) : [...events, family];
}

function EventCheckboxes({ legend, events, disabled, onChange }: {
  legend: string;
  events: ChatWebhookEventFamily[];
  disabled?: boolean;
  onChange(next: ChatWebhookEventFamily[]): void;
}) {
  return (
    <fieldset className="min-w-0">
      <legend className="text-xs font-semibold text-slate-700">{legend}</legend>
      <div className="mt-1 grid grid-cols-1 gap-1.5 sm:grid-cols-2">
        {CHAT_WEBHOOK_EVENT_FAMILIES.map((family) => (
          <label key={family} className="flex items-center gap-2 text-xs text-slate-700">
            <input
              type="checkbox"
              aria-label={EVENT_LABELS[family]}
              checked={events.includes(family)}
              disabled={disabled}
              onChange={() => onChange(toggleEvent(events, family))}
              className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500"
            />
            <span>{EVENT_LABELS[family]}</span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}

function DestinationCard({ destination, canManage, editing, draft, busy, testResult, testing, error, onEdit, onCancelEdit, onDraftChange, onSave, onToggle, onTest, onDelete, confirmDelete, onRequestDelete, onCancelDelete }: {
  destination: ChatWebhookDestination;
  canManage: boolean;
  editing: boolean;
  draft: EditDraft | null;
  busy: boolean;
  testResult: ChatWebhookTestResult | null;
  testing: boolean;
  error: string | null;
  onEdit(): void;
  onCancelEdit(): void;
  onDraftChange(next: EditDraft): void;
  onSave(): void;
  onToggle(): void;
  onTest(): void;
  onDelete(): void;
  confirmDelete: boolean;
  onRequestDelete(): void;
  onCancelDelete(): void;
}) {
  return (
    <article
      aria-label={`Đích ${destination.label}`}
      className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="truncate text-sm font-bold text-slate-950">{destination.label}</h3>
          <p className="mt-1 break-all font-mono text-[11px] text-slate-600" title="URL đã được che, không thể khôi phục">
            {destination.maskedUrl}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <Badge tone="brand">{PLATFORM_LABELS[destination.platform]}</Badge>
          <Badge tone={destination.enabled ? 'success' : 'neutral'}>
            {destination.enabled ? 'Đang bật' : 'Đang tạm dừng'}
          </Badge>
          <Badge tone={breakerTone(destination.circuitBreakerState)}>Cầu dao: {destination.circuitBreakerState}</Badge>
        </div>
      </div>

      <div className="mt-2 flex flex-wrap gap-1.5">
        {destination.events.length === 0 ? (
          <span className="text-xs text-slate-500">Chưa đăng ký sự kiện nào.</span>
        ) : (
          destination.events.map((family) => (
            <Badge key={family} tone="info">{EVENT_LABELS[family]}</Badge>
          ))
        )}
      </div>

      {testResult && (
        <p
          role="status"
          className={clsx(
            'mt-3 rounded-xl border px-3 py-2 text-xs',
            testResult.success
              ? 'border-emerald-200 bg-emerald-50 text-emerald-900'
              : 'border-rose-200 bg-rose-50 text-rose-900',
          )}
        >
          <strong>{testResult.success ? 'Gửi thử thành công' : 'Gửi thử thất bại'}</strong>
          {' — '}
          {testResult.httpStatus > 0 ? `HTTP ${testResult.httpStatus}` : 'Không nhận được phản hồi'}
          {` · ${testResult.outcome} · cầu dao ${testResult.circuitBreakerState}`}
        </p>
      )}

      {error && (
        <p role="alert" className="mt-3 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800">
          {error}
        </p>
      )}

      {editing && draft && (
        <div className="mt-3 grid gap-3 rounded-xl border border-slate-200 bg-slate-50/60 p-3 sm:grid-cols-2">
          <label className="block text-xs font-semibold text-slate-700">
            Tên gợi nhớ
            <input
              aria-label="Tên gợi nhớ"
              value={draft.label}
              maxLength={LABEL_MAX}
              autoComplete="off"
              onChange={(event) => onDraftChange({ ...draft, label: event.target.value })}
              className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
            />
          </label>
          <label className="block text-xs font-semibold text-slate-700">
            Nền tảng
            <select
              aria-label="Nền tảng"
              value={draft.platform}
              onChange={(event) => onDraftChange({ ...draft, platform: event.target.value as ChatWebhookPlatform })}
              className="mt-1 w-full rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
            >
              {CHAT_WEBHOOK_PLATFORMS.map((platform) => (
                <option key={platform} value={platform}>{PLATFORM_LABELS[platform]}</option>
              ))}
            </select>
          </label>
          <label className="block text-xs font-semibold text-slate-700 sm:col-span-2">
            URL thay thế (bỏ trống để giữ nguyên URL đã lưu)
            <input
              aria-label="URL thay thế"
              type="password"
              autoComplete="off"
              spellCheck={false}
              value={draft.url}
              placeholder="Chỉ dán khi muốn thay URL đã lưu"
              onChange={(event) => onDraftChange({ ...draft, url: event.target.value })}
              className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 font-mono text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
            />
            <span className="mt-1 block text-[11px] text-slate-500">
              URL là bí mật. Hệ thống chỉ hiển thị bản che và không bao giờ gửi lại URL đã lưu.
            </span>
          </label>
          <div className="sm:col-span-2">
            <EventCheckboxes
              legend="Sự kiện nhận thông báo"
              events={draft.events}
              disabled={busy}
              onChange={(events) => onDraftChange({ ...draft, events })}
            />
          </div>
          <label className="flex items-center gap-2 text-xs font-semibold text-slate-700 sm:col-span-2">
            <input
              type="checkbox"
              aria-label="Bật đích này"
              checked={draft.enabled}
              disabled={busy}
              onChange={() => onDraftChange({ ...draft, enabled: !draft.enabled })}
              className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500"
            />
            <span>Bật đích này</span>
          </label>
          <div className="flex flex-wrap gap-2 sm:col-span-2">
            <button
              type="button"
              disabled={busy}
              onClick={onSave}
              className="rounded-lg bg-indigo-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              Lưu thay đổi
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={onCancelEdit}
              className="rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-semibold text-slate-700 hover:bg-white disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              Huỷ sửa
            </button>
          </div>
        </div>
      )}

      {confirmDelete && (
        <p className="mt-3 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900">
          Xoá đích này sẽ huỷ các thông báo đang chờ. Hành động không thể hoàn tác.
        </p>
      )}

      {canManage && (
        <div className="mt-3 flex flex-wrap items-center gap-2">
          {!editing && (
            <button
              type="button"
              disabled={busy}
              onClick={onEdit}
              className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              Sửa
            </button>
          )}
          <button
            type="button"
            disabled={busy || testing}
            onClick={onTest}
            className="rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {testing ? 'Đang gửi thử…' : 'Gửi thử'}
          </button>
          <button
            type="button"
            disabled={busy}
            onClick={onToggle}
            className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {destination.enabled ? 'Tạm dừng' : 'Bật lại'}
          </button>
          {confirmDelete ? (
            <>
              <button
                type="button"
                disabled={busy}
                onClick={onDelete}
                className="rounded-lg bg-rose-600 px-2.5 py-1 text-xs font-semibold text-white hover:bg-rose-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
              >
                Xác nhận xoá
              </button>
              <button
                type="button"
                disabled={busy}
                onClick={onCancelDelete}
                className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                Giữ lại
              </button>
            </>
          ) : (
            <button
              type="button"
              disabled={busy}
              onClick={onRequestDelete}
              className="rounded-lg border border-rose-200 px-2.5 py-1 text-xs font-semibold text-rose-700 hover:bg-rose-50 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
            >
              Xoá
            </button>
          )}
        </div>
      )}
    </article>
  );
}

export default function WorkspaceWebhookSettingsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { ready, request } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [destinations, setDestinations] = useState<ChatWebhookDestination[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [create, setCreate] = useState<CreateDraft>(EMPTY_CREATE);
  const [creating, setCreating] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [formFields, setFormFields] = useState<Record<string, string>>({});
  const [editingId, setEditingId] = useState<string | null>(null);
  const [editDraft, setEditDraft] = useState<EditDraft | null>(null);
  const [busyId, setBusyId] = useState<string | null>(null);
  const [cardError, setCardError] = useState<{ id: string; message: string } | null>(null);
  const [testResults, setTestResults] = useState<Record<string, ChatWebhookTestResult>>({});
  const [testingId, setTestingId] = useState<string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const wait = useCountdown();

  const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId) ?? null;
  const canManage = Boolean(activeWorkspace && MANAGER_ROLES.has(activeWorkspace.role));
  const atCapacity = destinations.length >= MAX_DESTINATIONS;

  // The route reuses this component when switching workspaces; never carry a half-filled form, an
  // unsaved edit or a one-time test result into another workspace's page.
  useEffect(() => {
    setDestinations([]);
    setCreate(EMPTY_CREATE);
    setFormError(null);
    setFormFields({});
    setEditingId(null);
    setEditDraft(null);
    setCardError(null);
    setTestResults({});
    setConfirmDeleteId(null);
    setBusyId(null);
    setTestingId(null);
    return () => setEditingId(null);
  }, [workspaceId]);

  const load = useCallback(async (signal: AbortSignal) => {
    if (!workspaceId) return;
    const list = await listChatWebhooks(request, workspaceId, signal);
    if (signal.aborted) return;
    setDestinations(list);
  }, [request, workspaceId]);

  useEffect(() => {
    if (!ready) return;
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    (async () => {
      try {
        const list = await listWorkspaces(request, controller.signal);
        if (controller.signal.aborted) return;
        setWorkspaces(list);
        await load(controller.signal);
      } catch (error) {
        if (!controller.signal.aborted) setLoadError(messageFor(error));
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    })();
    return () => controller.abort();
  }, [ready, request, load]);

  const submitCreate = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    setFormError(null);
    setFormFields({});
    if (create.label.trim().length === 0) {
      setFormFields({ label: 'Nhập tên gợi nhớ cho đích thông báo.' });
      return;
    }
    if (create.url.trim().length === 0) {
      setFormFields({ url: 'Dán URL webhook của nền tảng đã chọn.' });
      return;
    }
    if (create.events.length === 0) {
      setFormFields({ events: 'Chọn ít nhất một nhóm sự kiện.' });
      return;
    }
    setCreating(true);
    try {
      const created = await createChatWebhook(request, workspaceId, {
        label: create.label,
        platform: create.platform,
        url: create.url,
        events: create.events,
        enabled: create.enabled,
      });
      setDestinations((current) => [...current, created]);
      // Never keep the pasted credential in component state after a successful admission.
      setCreate({ ...EMPTY_CREATE, platform: create.platform });
    } catch (error) {
      setFormError(messageFor(error));
      setFormFields(fieldMessages(error));
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      setCreating(false);
    }
  };

  const beginEdit = (destination: ChatWebhookDestination) => {
    setEditingId(destination.id);
    setEditDraft({
      label: destination.label,
      platform: destination.platform,
      url: '',
      events: [...destination.events],
      enabled: destination.enabled,
    });
    setCardError(null);
  };

  const saveEdit = async (destination: ChatWebhookDestination) => {
    if (!editDraft) return;
    if (editDraft.label.trim().length === 0) {
      setCardError({ id: destination.id, message: 'Nhập tên gợi nhớ cho đích thông báo.' });
      return;
    }
    if (editDraft.events.length === 0) {
      setCardError({ id: destination.id, message: 'Chọn ít nhất một nhóm sự kiện.' });
      return;
    }
    setBusyId(destination.id);
    setCardError(null);
    try {
      const updated = await updateChatWebhook(request, workspaceId, destination.id, {
        label: editDraft.label,
        platform: editDraft.platform,
        // Deliberately untouched unless the admin typed a replacement: the body omits `url` entirely.
        url: editDraft.url,
        events: editDraft.events,
        enabled: editDraft.enabled,
      });
      setDestinations((current) => current.map((item) => (item.id === updated.id ? updated : item)));
      setEditingId(null);
      setEditDraft(null);
    } catch (error) {
      setCardError({ id: destination.id, message: messageFor(error) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      setBusyId(null);
    }
  };

  const toggleDestination = async (destination: ChatWebhookDestination) => {
    setBusyId(destination.id);
    setCardError(null);
    try {
      const updated = await updateChatWebhook(request, workspaceId, destination.id, {
        label: destination.label,
        platform: destination.platform,
        events: destination.events,
        enabled: !destination.enabled,
      });
      setDestinations((current) => current.map((item) => (item.id === updated.id ? updated : item)));
    } catch (error) {
      setCardError({ id: destination.id, message: messageFor(error) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      setBusyId(null);
    }
  };

  const sendTest = async (destination: ChatWebhookDestination) => {
    setTestingId(destination.id);
    setCardError(null);
    try {
      const result = await testChatWebhook(request, workspaceId, destination.id);
      setTestResults((current) => ({ ...current, [destination.id]: result }));
      setDestinations((current) => current.map((item) => (
        item.id === destination.id ? { ...item, circuitBreakerState: result.circuitBreakerState } : item
      )));
    } catch (error) {
      setCardError({ id: destination.id, message: messageFor(error) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      setTestingId(null);
    }
  };

  const removeDestination = async (destination: ChatWebhookDestination) => {
    setBusyId(destination.id);
    setCardError(null);
    try {
      await deleteChatWebhook(request, workspaceId, destination.id);
      setDestinations((current) => current.filter((item) => item.id !== destination.id));
      setConfirmDeleteId(null);
      setTestResults((current) => {
        const next = { ...current };
        delete next[destination.id];
        return next;
      });
    } catch (error) {
      setCardError({ id: destination.id, message: messageFor(error) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      setBusyId(null);
    }
  };

  const errorCount = useMemo(() => Object.keys(formFields).length, [formFields]);

  return (
    <div className="min-h-screen bg-[#f4f6fa] px-3 py-6 dark:bg-slate-950 sm:px-6 lg:px-8">
      <div className="mx-auto max-w-5xl space-y-5">
        <header className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <p className="text-xs font-semibold uppercase tracking-wide text-indigo-600">Thông báo</p>
            <h1 className="mt-1 font-display text-2xl font-extrabold tracking-tight text-slate-950 dark:text-slate-100">
              Webhook thông báo chat
            </h1>
            <p className="mt-1 max-w-2xl text-sm text-slate-600 dark:text-slate-300">
              Gửi cảnh báo CI thất bại, pull request và rủi ro deadline vào Slack, Discord hoặc Microsoft Teams
              của workspace. URL webhook là bí mật: hệ thống chỉ hiển thị bản che.
            </p>
          </div>
          <Link
            to="/boards"
            className="rounded-xl border border-slate-300 bg-white px-3 py-2 text-xs font-semibold text-slate-700 hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            Về board
          </Link>
        </header>

        <div className="flex flex-wrap items-center gap-2 rounded-2xl border border-slate-200 bg-white px-4 py-3">
          <span className="text-xs font-semibold text-slate-500">Workspace</span>
          <span className="text-sm font-bold text-slate-900">{activeWorkspace?.name ?? workspaceId}</span>
          {activeWorkspace && <RoleBadge role={activeWorkspace.role} />}
          <Link
            to={workspaceId ? `/workspaces/${workspaceId}/repositories` : '/workspaces'}
            className="ml-auto text-xs font-semibold text-indigo-700 hover:underline"
          >
            Kết nối GitHub
          </Link>
        </div>

        {loading && (
          <div role="status" className="flex items-center gap-2 rounded-2xl border border-slate-200 bg-white p-4 text-sm text-slate-600">
            <LoadingSpinner className="size-4 text-indigo-600" />
            Đang tải đích thông báo…
          </div>
        )}

        {!loading && loadError && (
          <div role="alert" className="rounded-2xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
            {loadError}
          </div>
        )}

        {!loading && !loadError && !canManage && (
          <div role="alert" className="rounded-2xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">
            Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý webhook thông báo chat.
          </div>
        )}

        {!loading && !loadError && canManage && (
          <section
            aria-label="Thêm đích thông báo"
            className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5"
          >
            <h2 className="text-sm font-bold text-slate-950">Thêm đích thông báo</h2>
            <p className="mt-1 text-xs text-slate-600">
              URL là thông tin xác thực của Slack/Discord/Teams. Hệ thống mã hoá khi lưu và không bao giờ hiển thị lại.
            </p>
            <form className="mt-3 grid gap-3 sm:grid-cols-2" onSubmit={(event) => void submitCreate(event)}>
              <label className="block text-xs font-semibold text-slate-700">
                Tên gợi nhớ
                <input
                  aria-label="Tên gợi nhớ"
                  value={create.label}
                  maxLength={LABEL_MAX}
                  autoComplete="off"
                  spellCheck={false}
                  onChange={(event) => setCreate({ ...create, label: event.target.value })}
                  className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
              </label>
              <label className="block text-xs font-semibold text-slate-700">
                Nền tảng
                <select
                  aria-label="Nền tảng"
                  value={create.platform}
                  onChange={(event) => setCreate({ ...create, platform: event.target.value as ChatWebhookPlatform })}
                  className="mt-1 w-full rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                >
                  {CHAT_WEBHOOK_PLATFORMS.map((platform) => (
                    <option key={platform} value={platform}>{PLATFORM_LABELS[platform]}</option>
                  ))}
                </select>
              </label>
              <label className="block text-xs font-semibold text-slate-700 sm:col-span-2">
                Webhook URL
                <input
                  aria-label="Webhook URL"
                  type="password"
                  autoComplete="off"
                  spellCheck={false}
                  value={create.url}
                  placeholder="https://…"
                  onChange={(event) => setCreate({ ...create, url: event.target.value })}
                  className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 font-mono text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
                <span className="mt-1 block text-[11px] text-slate-500">
                  Ô nhập kiểu mật khẩu, không lưu vào trình duyệt và luôn trống sau khi lưu.
                </span>
              </label>
              <div className="sm:col-span-2">
                <EventCheckboxes
                  legend="Sự kiện nhận thông báo"
                  events={create.events}
                  disabled={creating}
                  onChange={(events) => setCreate({ ...create, events })}
                />
              </div>
              <label className="flex items-center gap-2 text-xs font-semibold text-slate-700 sm:col-span-2">
                <input
                  type="checkbox"
                  aria-label="Bật đích này"
                  checked={create.enabled}
                  disabled={creating}
                  onChange={() => setCreate({ ...create, enabled: !create.enabled })}
                  className="size-4 rounded border-slate-300 text-indigo-600 focus:ring-indigo-500"
                />
                <span>Bật đích này</span>
              </label>
              <div className="flex flex-wrap items-center gap-3 sm:col-span-2">
                <button
                  type="submit"
                  disabled={creating || wait.active || atCapacity}
                  className="h-10 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
                >
                  {creating ? 'Đang thêm…' : 'Thêm đích'}
                </button>
                {wait.active && (
                  <span className="text-xs font-semibold text-rose-700">Thử lại sau {wait.remaining} giây.</span>
                )}
                {atCapacity && (
                  <span className="text-xs font-semibold text-amber-800">
                    Workspace đã đạt giới hạn {MAX_DESTINATIONS} đích.
                  </span>
                )}
              </div>
            </form>
            {errorCount > 0 && (
              <ul className="mt-3 space-y-1 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800">
                {Object.entries(formFields).map(([field, message]) => (
                  <li key={field}>{message}</li>
                ))}
              </ul>
            )}
            {formError && (
              <p role="alert" className="mt-3 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800">
                {formError}
              </p>
            )}
          </section>
        )}

        {!loading && !loadError && (
          <section aria-label="Danh sách đích thông báo" className="space-y-3">
            {destinations.length === 0 ? (
              <p className="rounded-2xl border border-dashed border-slate-300 bg-white p-4 text-sm text-slate-600">
                Chưa có đích thông báo chat nào trong workspace này.
              </p>
            ) : (
              destinations.map((destination) => (
                <DestinationCard
                  key={destination.id}
                  destination={destination}
                  canManage={canManage}
                  editing={editingId === destination.id}
                  draft={editingId === destination.id ? editDraft : null}
                  busy={busyId === destination.id}
                  testResult={testResults[destination.id] ?? null}
                  testing={testingId === destination.id}
                  error={cardError?.id === destination.id ? cardError.message : null}
                  onEdit={() => beginEdit(destination)}
                  onCancelEdit={() => {
                    setEditingId(null);
                    setEditDraft(null);
                  }}
                  onDraftChange={setEditDraft}
                  onSave={() => void saveEdit(destination)}
                  onToggle={() => void toggleDestination(destination)}
                  onTest={() => void sendTest(destination)}
                  onDelete={() => void removeDestination(destination)}
                  confirmDelete={confirmDeleteId === destination.id}
                  onRequestDelete={() => setConfirmDeleteId(destination.id)}
                  onCancelDelete={() => setConfirmDeleteId(null)}
                />
              ))
            )}
          </section>
        )}
      </div>
    </div>
  );
}
