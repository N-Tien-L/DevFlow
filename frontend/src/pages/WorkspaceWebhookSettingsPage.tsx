import { useI18n } from '../i18n/I18nProvider';
import { WorkspaceListContext, useWorkspaceDenied } from '../components/layout/workspaceList';
import { useContext, useCallback, useEffect, useMemo, useRef, useState } from 'react';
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
import {
  createChatWebhook,
  deleteChatWebhook,
  listChatWebhooks,
  testChatWebhook,
  updateChatWebhook,
} from '../api/workspaceWebhookApi';
import { fieldErrors, hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, linkClass, primaryButtonClass, secondaryButtonClass } from '../components/auth/FormControls';
import { LinkIcon, PlusIcon } from '../components/common/Icons';
import { Panel } from '../components/common/Panel';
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

const EVENT_LABELS = {
  CI_FAILURE: 'webhooks.ci',
  PR_OPENED: 'webhooks.opened',
  PR_MERGED: 'webhooks.merged',
  DEADLINE_RISK: 'webhooks.deadline',
} as const;

function breakerTone(state: string): BadgeTone {
  if (state === 'OPEN') return 'danger';
  if (state === 'HALF_OPEN') return 'warning';
  return 'success';
}

function isForbidden(error: unknown): boolean {
  return hasProblemCode(error, 'WORKSPACE_NOT_FOUND')
    || hasProblemCode(error, 'WORKSPACE_ADMIN_REQUIRED')
    || (error instanceof ApiError && error.status === 403);
}

function isRateLimited(error: unknown): boolean {
  if (hasProblemCode(error, 'NOTIFICATION_RATE_LIMITED')) return true;
  return error instanceof ApiError && error.status === 429;
}

function messageFor(error: unknown, t: ReturnType<typeof useI18n>['t']): string {
  if (isForbidden(error)) {
    return t('webhooks.denied');
  }
  if (hasProblemCode(error, 'WEBHOOK_TARGET_BLOCKED')) {
    return t('webhooks.blocked');
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_STORAGE_UNAVAILABLE')) {
    return t('webhooks.storage');
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_UNREADABLE')) {
    return t('webhooks.unreadable');
  }
  if (hasProblemCode(error, 'WEBHOOK_NOT_FOUND')) {
    return t('webhooks.missing');
  }
  if (hasProblemCode(error, 'WEBHOOK_DELIVERY_FAILED')) {
    return t('webhooks.deliveryFailed');
  }
  if (hasProblemCode(error, 'WORKSPACE_NOT_FOUND')) {
    return t('webhooks.missingWorkspace');
  }
  if (isRateLimited(error)) {
    const wait = retryAfterSeconds(error);
    return wait
      ? t('webhooks.rate', { wait })
      : t('webhooks.wait');
  }
  return t('repository.requestFailed');
}

function safeTestFailureMessage(error: unknown, destinationLabel: string, t: ReturnType<typeof useI18n>['t']): string {
  if (hasProblemCode(error, 'WEBHOOK_TARGET_BLOCKED')) {
    return t('webhooks.testBlocked', { destinationLabel });
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_STORAGE_UNAVAILABLE')) {
    return t('webhooks.testStorage', { destinationLabel });
  }
  if (hasProblemCode(error, 'WEBHOOK_SECRET_UNREADABLE')) {
    return t('webhooks.testUnreadable', { destinationLabel });
  }
  if (hasProblemCode(error, 'WEBHOOK_NOT_FOUND')) {
    return t('webhooks.testMissing', { destinationLabel });
  }
  if (isRateLimited(error)) {
    const wait = retryAfterSeconds(error);
    return wait
      ? t('webhooks.testRate', { destinationLabel, wait })
      : t('webhooks.testWait', { destinationLabel });
  }
  return t('webhooks.testFailed', { destinationLabel });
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
  const { t } = useI18n();
  return (
    <fieldset className="min-w-0">
      <legend className="text-xs font-semibold text-[var(--df-ink)]">{legend}</legend>
      <div className="mt-1.5 flex flex-wrap gap-x-4 gap-y-1.5">
        {CHAT_WEBHOOK_EVENT_FAMILIES.map((family) => (
          <label key={family} className="flex min-h-9 items-center gap-2 text-xs text-[var(--df-ink-secondary)]">
            <input
              type="checkbox"
              aria-label={t(EVENT_LABELS[family])}
              checked={events.includes(family)}
              disabled={disabled}
              onChange={() => onChange(toggleEvent(events, family))}
              className="size-4 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
            />
            <span>{t(EVENT_LABELS[family])}</span>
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
  const { t } = useI18n();
  return (
    <article
      aria-label={t('webhooks.destination', { label: destination.label })}
      className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 shadow-sm sm:p-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="break-words text-sm font-bold text-[var(--df-ink)]">{destination.label}</h3>
          <p className="mt-1 break-all font-mono text-[11px] text-[var(--df-ink-muted)]" title={t('webhooks.masked')}>
            {destination.maskedUrl}
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-1.5">
          <Badge tone="brand">{PLATFORM_LABELS[destination.platform]}</Badge>
          <Badge tone={destination.enabled ? 'success' : 'neutral'}>
            {destination.enabled ? t('webhooks.active') : t('webhooks.paused')}
          </Badge>
          <Badge tone={breakerTone(destination.circuitBreakerState)}>{t('webhooks.breaker')} {destination.circuitBreakerState}</Badge>
        </div>
      </div>

      <div className="mt-2.5 flex flex-wrap gap-1.5">
        {destination.events.length === 0 ? (
          <span className="text-xs text-[var(--df-ink-muted)]">{t('webhooks.noEvents')}</span>
        ) : (
          destination.events.map((family) => (
            <Badge key={family} tone="info">{t(EVENT_LABELS[family])}</Badge>
          ))
        )}
      </div>

      {testResult && (
        <p
          role="status"
          className={clsx(
            'mt-3 rounded-lg border px-3 py-2 text-xs',
            testResult.success
              ? 'border-emerald-200 bg-emerald-50 text-emerald-900 dark:border-emerald-500/40 dark:bg-emerald-500/10 dark:text-emerald-200'
              : 'border-rose-200 bg-rose-50 text-rose-900 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200',
          )}
        >
          <strong>{testResult.success ? t('webhooks.testSuccess') : t('webhooks.testError')}</strong>
          {' — '}
          {testResult.httpStatus > 0 ? `HTTP ${testResult.httpStatus}` : t('webhooks.noResponse')}
          {t('webhooks.outcome', { outcome: testResult.outcome, circuitBreakerState: testResult.circuitBreakerState })}
        </p>
      )}

      {error && (
        <p
          role="alert"
          className="mt-3 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200"
        >
          {error}
        </p>
      )}

      {editing && draft && (
        <div className="mt-3 grid gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface-subtle)] p-3.5 sm:grid-cols-2">
          <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)]">
            {t('webhooks.label')}
            <input
              aria-label={t('webhooks.label')}
              value={draft.label}
              maxLength={LABEL_MAX}
              autoComplete="off"
              onChange={(event) => onDraftChange({ ...draft, label: event.target.value })}
              className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
            />
          </label>
          <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)]">
            {t('webhooks.platform')}
            <select
              aria-label={t('webhooks.platform')}
              value={draft.platform}
              onChange={(event) => onDraftChange({ ...draft, platform: event.target.value as ChatWebhookPlatform })}
              className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
            >
              {CHAT_WEBHOOK_PLATFORMS.map((platform) => (
                <option key={platform} value={platform}>{PLATFORM_LABELS[platform]}</option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)] sm:col-span-2">
            {t('webhooks.replace')}
            <input
              aria-label={t('webhooks.newUrl')}
              type="password"
              autoComplete="off"
              spellCheck={false}
              value={draft.url}
              placeholder={t('webhooks.urlHint')}
              onChange={(event) => onDraftChange({ ...draft, url: event.target.value })}
              className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 font-mono text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
            />
            <span className="text-[11px] font-normal text-[var(--df-ink-muted)]">
              {t('webhooks.private')}
            </span>
          </label>
          <div className="sm:col-span-2">
            <EventCheckboxes
              legend={t('webhooks.events')}
              events={draft.events}
              disabled={busy}
              onChange={(events) => onDraftChange({ ...draft, events })}
            />
          </div>
          <label className="flex min-h-9 items-center gap-2 text-xs font-semibold text-[var(--df-ink)] sm:col-span-2">
            <input
              type="checkbox"
              aria-label={t('webhooks.enable')}
              checked={draft.enabled}
              disabled={busy}
              onChange={() => onDraftChange({ ...draft, enabled: !draft.enabled })}
              className="size-4 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
            />
            <span>{t('webhooks.enable')}</span>
          </label>
          <div className="flex flex-wrap gap-2 sm:col-span-2">
            <button
              type="button"
              disabled={busy}
              onClick={onSave}
              className="min-h-9 rounded-lg bg-indigo-600 px-3 py-1.5 text-xs font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
            >
              {t('webhooks.save')}
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={onCancelEdit}
              className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1.5 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-indigo-500"
            >
              {t('webhooks.cancel')}
            </button>
          </div>
        </div>
      )}

      {confirmDelete && (
        <p className="mt-3 rounded-lg border border-amber-200 bg-amber-50 px-3 py-2 text-xs text-amber-900 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-200">
          {t('webhooks.confirm')}
        </p>
      )}

      {canManage && (
        <div className="mt-3 flex flex-wrap items-center gap-2 border-t border-[var(--df-border)] pt-3">
          {!editing && (
            <button
              type="button"
              disabled={busy}
              onClick={onEdit}
              className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-indigo-500"
            >
              {t('webhooks.edit')}
            </button>
          )}
          <button
            type="button"
            disabled={busy || testing}
            onClick={onTest}
            className="min-h-9 rounded-lg border border-indigo-200 bg-indigo-50 px-3 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 disabled:opacity-60 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 focus-visible:outline-2 focus-visible:outline-indigo-500"
          >
            {testing ? t('webhooks.testing') : t('webhooks.test')}
          </button>
          <button
            type="button"
            disabled={busy}
            onClick={onToggle}
            className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-indigo-500"
          >
            {destination.enabled ? t('webhooks.pause') : t('webhooks.resume')}
          </button>
          {confirmDelete ? (
            <>
              <button
                type="button"
                disabled={busy}
                onClick={onDelete}
                className="min-h-9 rounded-lg bg-rose-600 px-3 py-1 text-xs font-semibold text-white hover:bg-rose-700 disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-rose-500"
              >
                {t('webhooks.deleteConfirm')}
              </button>
              <button
                type="button"
                disabled={busy}
                onClick={onCancelDelete}
                className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus-visible:outline-2 focus-visible:outline-indigo-500"
              >
                {t('webhooks.keep')}
              </button>
            </>
          ) : (
            <button
              type="button"
              disabled={busy}
              onClick={onRequestDelete}
              className="min-h-9 rounded-lg border border-rose-200 px-3 py-1 text-xs font-semibold text-rose-700 hover:bg-rose-50 disabled:opacity-60 dark:border-rose-500/40 dark:text-rose-300 dark:hover:bg-rose-500/10 focus-visible:outline-2 focus-visible:outline-rose-500"
            >
              {t('webhooks.delete')}
            </button>
          )}
        </div>
      )}
    </article>
  );
}

export default function WorkspaceWebhookSettingsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { sessionGeneration } = useAuth();
  // Destinations, drafts, and one-time test results belong strictly to this session and workspace.
  return <WorkspaceWebhooks key={JSON.stringify([sessionGeneration, workspaceId])} workspaceId={workspaceId} />;
}

function WorkspaceWebhooks({ workspaceId }: { workspaceId: string }) {
  const { t } = useI18n();
  const { ready, request } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [destinations, setDestinations] = useState<ChatWebhookDestination[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [accessDenied, setAccessDenied] = useState(false);
  useWorkspaceDenied(accessDenied);
  const [reloadKey, setReloadKey] = useState(0);
  const [formOpen, setFormOpen] = useState<boolean | null>(null);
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

  const createInFlight = useRef<AbortController | null>(null);
  const testInFlight = useRef<Map<string, AbortController>>(new Map());
  const mutationInFlight = useRef<Map<string, AbortController>>(new Map());

  const abortAllInFlight = useCallback(() => {
    createInFlight.current?.abort();
    createInFlight.current = null;
    testInFlight.current.forEach((controller) => controller.abort());
    testInFlight.current.clear();
    mutationInFlight.current.forEach((controller) => controller.abort());
    mutationInFlight.current.clear();
  }, []);

  useEffect(() => () => abortAllInFlight(), [abortAllInFlight]);

  const clearProtectedState = useCallback((message: string) => {
    setWorkspaces([]);
    abortAllInFlight();
    setDestinations([]);
    setCreate(EMPTY_CREATE);
    setCreating(false);
    setFormError(null);
    setFormFields({});
    setEditingId(null);
    setEditDraft(null);
    setCardError(null);
    setTestResults({});
    setConfirmDeleteId(null);
    setBusyId(null);
    setTestingId(null);
    setAccessDenied(true);
    setLoadError(message);
  }, [abortAllInFlight]);

  const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId) ?? null;
  const canManage = Boolean(activeWorkspace && MANAGER_ROLES.has(activeWorkspace.role));
  const atCapacity = destinations.length >= MAX_DESTINATIONS;

  const load = useCallback(async (signal: AbortSignal) => {
    if (!workspaceId) return;
    const list = await listChatWebhooks(request, workspaceId, signal);
    if (signal.aborted) return;
    setDestinations(list);
  }, [request, workspaceId]);

  const translate = useRef(t);
  translate.current = t;
  const listWorkspaces = useContext(WorkspaceListContext);
  useEffect(() => {
    if (!ready) return;
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    setAccessDenied(false);
    (async () => {
      try {
        const list = await listWorkspaces(request, controller.signal);
        if (controller.signal.aborted) return;
        if (!list.some((item) => item.id === workspaceId && MANAGER_ROLES.has(item.role))) {
          clearProtectedState(translate.current('webhooks.denied'));
          return;
        }
        setWorkspaces(list);
        await load(controller.signal);
      } catch (error) {
        if (!controller.signal.aborted) {
          if (isForbidden(error)) {
            clearProtectedState(messageFor(error, translate.current));
          } else {
            setAccessDenied(false);
            setLoadError(messageFor(error, translate.current));
          }
        }
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    })();
    return () => controller.abort();
  }, [listWorkspaces, ready, request, load, reloadKey, clearProtectedState, workspaceId]);

  const submitCreate = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (createInFlight.current || wait.active || atCapacity) return;
    setFormOpen(true);
    setFormError(null);
    setFormFields({});
    if (create.label.trim().length === 0) {
      setFormFields({ label: t('webhooks.labelRequired') });
      return;
    }
    if (create.url.trim().length === 0) {
      setFormFields({ url: t('webhooks.urlRequired') });
      return;
    }
    if (create.events.length === 0) {
      setFormFields({ events: t('webhooks.eventRequired') });
      return;
    }
    const controller = new AbortController();
    createInFlight.current = controller;
    setCreating(true);
    try {
      const created = await createChatWebhook(request, workspaceId, {
        label: create.label,
        platform: create.platform,
        url: create.url,
        events: create.events,
        enabled: create.enabled,
      }, controller.signal);
      if (controller.signal.aborted) return;
      setDestinations((current) => [...current, created]);
      // Never keep the pasted credential in component state after a successful admission.
      setCreate({ ...EMPTY_CREATE, platform: create.platform });
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setFormError(messageFor(error, t));
      setFormFields(fieldMessages(error));
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      if (createInFlight.current === controller) {
        createInFlight.current = null;
        setCreating(false);
      }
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

  function invalidateTest(id: string) {
    testInFlight.current.get(id)?.abort();
    testInFlight.current.delete(id);
    setTestingId((current) => current === id ? null : current);
    setTestResults((current) => {
      if (!(id in current)) return current;
      const next = { ...current };
      delete next[id];
      return next;
    });
  }

  const saveEdit = async (destination: ChatWebhookDestination) => {
    if (!editDraft || mutationInFlight.current.has(destination.id)) return;
    if (editDraft.label.trim().length === 0) {
      setCardError({ id: destination.id, message: t('webhooks.labelRequired') });
      return;
    }
    if (editDraft.events.length === 0) {
      setCardError({ id: destination.id, message: t('webhooks.eventRequired') });
      return;
    }
    if (editDraft.url.trim()) invalidateTest(destination.id);
    const controller = new AbortController();
    mutationInFlight.current.set(destination.id, controller);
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
      }, controller.signal);
      if (controller.signal.aborted) return;
      setDestinations((current) => current.map((item) => (item.id === updated.id ? updated : item)));
      setEditingId(null);
      setEditDraft(null);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setCardError({ id: destination.id, message: messageFor(error, t) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      if (mutationInFlight.current.get(destination.id) === controller) {
        mutationInFlight.current.delete(destination.id);
        setBusyId((current) => (current === destination.id ? null : current));
      }
    }
  };

  const toggleDestination = async (destination: ChatWebhookDestination) => {
    if (mutationInFlight.current.has(destination.id)) return;
    const controller = new AbortController();
    mutationInFlight.current.set(destination.id, controller);
    setBusyId(destination.id);
    setCardError(null);
    try {
      const updated = await updateChatWebhook(request, workspaceId, destination.id, {
        label: destination.label,
        platform: destination.platform,
        events: destination.events,
        enabled: !destination.enabled,
      }, controller.signal);
      if (controller.signal.aborted) return;
      setDestinations((current) => current.map((item) => (item.id === updated.id ? updated : item)));
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setCardError({ id: destination.id, message: messageFor(error, t) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      if (mutationInFlight.current.get(destination.id) === controller) {
        mutationInFlight.current.delete(destination.id);
        setBusyId((current) => (current === destination.id ? null : current));
      }
    }
  };

  const sendTest = async (destination: ChatWebhookDestination) => {
    if (testInFlight.current.has(destination.id) || mutationInFlight.current.has(destination.id)) return;
    const controller = new AbortController();
    testInFlight.current.set(destination.id, controller);
    setTestingId(destination.id);
    setCardError((current) => (current?.id === destination.id ? null : current));
    try {
      const result = await testChatWebhook(request, workspaceId, destination.id, controller.signal);
      if (controller.signal.aborted) return;
      setTestResults((current) => ({ ...current, [destination.id]: result }));
      setDestinations((current) => current.map((item) => (
        item.id === destination.id ? { ...item, circuitBreakerState: result.circuitBreakerState } : item
      )));
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setTestResults((current) => {
        if (!(destination.id in current)) return current;
        const next = { ...current };
        delete next[destination.id];
        return next;
      });
      setCardError({ id: destination.id, message: safeTestFailureMessage(error, destination.label, t) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      if (testInFlight.current.get(destination.id) === controller) {
        testInFlight.current.delete(destination.id);
        setTestingId((current) => (current === destination.id ? null : current));
      }
    }
  };

  const removeDestination = async (destination: ChatWebhookDestination) => {
    if (mutationInFlight.current.has(destination.id)) return;
    const controller = new AbortController();
    mutationInFlight.current.set(destination.id, controller);
    setBusyId(destination.id);
    setCardError(null);
    try {
      await deleteChatWebhook(request, workspaceId, destination.id, controller.signal);
      if (controller.signal.aborted) return;
      setDestinations((current) => current.filter((item) => item.id !== destination.id));
      setConfirmDeleteId(null);
      invalidateTest(destination.id);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setCardError({ id: destination.id, message: messageFor(error, t) });
      if (isRateLimited(error)) wait.start(retryAfterSeconds(error) ?? 30);
    } finally {
      if (mutationInFlight.current.get(destination.id) === controller) {
        mutationInFlight.current.delete(destination.id);
        setBusyId((current) => (current === destination.id ? null : current));
      }
    }
  };

  // Without a destination the form is the only thing to do here. It stays open after a submit so its messages are seen.
  const showForm = formOpen ?? destinations.length === 0;
  const errorCount = useMemo(() => Object.keys(formFields).length, [formFields]);

  return (
    <SettingsPage
      section="webhooks"
      title={t('webhooks.title')}
      description={t('webhooks.description')}
      action={accessDenied ? <Link className={linkClass} to="/workspaces">{t('workspaceSettings.back')}</Link> : <Link to={workspaceId ? `/boards?workspace=${encodeURIComponent(workspaceId)}` : '/boards'} className={linkClass}>{t('repository.back')}</Link>}
    >
      <div className="space-y-5">
        <div className="flex min-w-0 flex-wrap items-center justify-between gap-2 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] px-4 py-3 text-sm">
          <div className="flex min-w-0 flex-wrap items-center gap-2">
            <span className="text-xs font-semibold text-[var(--df-ink-muted)]">Workspace</span>
            <span className="min-w-0 break-all font-bold text-[var(--df-ink)]">{activeWorkspace?.name ?? workspaceId}</span>
            {activeWorkspace && <RoleBadge role={activeWorkspace.role} />}
          </div>
          <div className="flex flex-wrap items-center gap-3">
            {!loading && !loadError && (
              <span className="inline-flex items-center rounded-md bg-[var(--df-surface-subtle)] px-2.5 py-1 text-xs font-medium text-[var(--df-ink-muted)]">
                {destinations.length}/{MAX_DESTINATIONS} {t('webhooks.count')}
              </span>
            )}
            <Link
              to={workspaceId ? `/workspaces/${workspaceId}/repositories` : '/workspaces'}
              className="text-xs font-semibold text-indigo-700 hover:underline dark:text-indigo-300"
            >
              {t('webhooks.github')}
            </Link>
          </div>
        </div>

        {loading && (
          <div role="status" className="flex items-center gap-2 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
            <LoadingSpinner className="size-4 text-indigo-600" />
            {t('webhooks.loading')}
          </div>
        )}

        {!loading && loadError && (
          <div className="space-y-3">
            <FormAlert tone="error">{loadError}</FormAlert>
            {!accessDenied && (
              <button
                type="button"
                onClick={() => setReloadKey((current) => current + 1)}
                className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-1.5 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
              >
                {t('repository.retry')}
              </button>
            )}
          </div>
        )}

        {!loading && !loadError && !canManage && (
          <FormAlert tone="warning">
            {t('webhooks.denied')}
          </FormAlert>
        )}

        {!loading && !loadError && canManage && (
          <Panel
            id="webhook-add-heading"
            icon={<LinkIcon />}
            title={t('webhooks.addTitle')}
            description={t('webhooks.warning')}
            aside={destinations.length > 0 && (
              <button
                type="button"
                aria-expanded={showForm}
                aria-controls="webhook-form"
                onClick={() => setFormOpen(!showForm)}
                className={clsx(showForm ? secondaryButtonClass : primaryButtonClass, 'max-sm:w-full')}
              >
                {!showForm && <PlusIcon className="size-4" />}
                {showForm ? t('repository.hideForm') : t('webhooks.new')}
              </button>
            )}
          >
            <div id="webhook-form" hidden={!showForm}>
            <form className="grid gap-3 sm:grid-cols-2" onSubmit={(event) => void submitCreate(event)}>
              <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)]">
                {t('webhooks.label')}
                <input
                  aria-label={t('webhooks.label')}
                  value={create.label}
                  maxLength={LABEL_MAX}
                  autoComplete="off"
                  spellCheck={false}
                  onChange={(event) => setCreate({ ...create, label: event.target.value })}
                  className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                />
              </label>
              <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)]">
                {t('webhooks.platform')}
                <select
                  aria-label={t('webhooks.platform')}
                  value={create.platform}
                  onChange={(event) => setCreate({ ...create, platform: event.target.value as ChatWebhookPlatform })}
                  className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                >
                  {CHAT_WEBHOOK_PLATFORMS.map((platform) => (
                    <option key={platform} value={platform}>{PLATFORM_LABELS[platform]}</option>
                  ))}
                </select>
              </label>
              <label className="grid gap-1 text-xs font-semibold text-[var(--df-ink)] sm:col-span-2">
                Webhook URL
                <input
                  aria-label="Webhook URL"
                  type="password"
                  autoComplete="off"
                  spellCheck={false}
                  value={create.url}
                  placeholder="https://…"
                  onChange={(event) => setCreate({ ...create, url: event.target.value })}
                  className="min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 font-mono text-sm font-normal text-[var(--df-ink)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                />
                <span className="text-[11px] font-normal text-[var(--df-ink-muted)]">
                  {t('webhooks.inputHint')}
                </span>
              </label>
              <div className="sm:col-span-2">
                <EventCheckboxes
                  legend={t('webhooks.events')}
                  events={create.events}
                  disabled={creating}
                  onChange={(events) => setCreate({ ...create, events })}
                />
              </div>
              <label className="flex min-h-9 items-center gap-2 text-xs font-semibold text-[var(--df-ink)] sm:col-span-2">
                <input
                  type="checkbox"
                  aria-label={t('webhooks.enable')}
                  checked={create.enabled}
                  disabled={creating}
                  onChange={() => setCreate({ ...create, enabled: !create.enabled })}
                  className="size-4 accent-indigo-600 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500"
                />
                <span>{t('webhooks.enable')}</span>
              </label>
              <div className="flex flex-wrap items-center gap-3 sm:col-span-2">
                <button
                  type="submit"
                  disabled={creating || wait.active || atCapacity}
                  className={primaryButtonClass}
                >
                  {creating ? t('webhooks.adding') : t('webhooks.add')}
                </button>
                {wait.active && (
                  <span className="text-xs font-semibold text-rose-700 dark:text-rose-300">{t('webhooks.retryIn')} {wait.remaining} {t('webhooks.seconds')}</span>
                )}
                {atCapacity && (
                  <span className="text-xs font-semibold text-amber-800 dark:text-amber-300">
                    {t('webhooks.limit')} {MAX_DESTINATIONS} {t('webhooks.limitUnit')}
                  </span>
                )}
              </div>
            </form>
            {errorCount > 0 && (
              <ul className="mt-3 space-y-1 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200">
                {Object.entries(formFields).map(([field, message]) => (
                  <li key={field}>{message}</li>
                ))}
              </ul>
            )}
            {formError && (
              <FormAlert tone="error" className="mt-3">{formError}</FormAlert>
            )}
            </div>
          </Panel>
        )}

        {!loading && !loadError && (
          <section aria-label={t('webhooks.list')} className="space-y-3">
            {destinations.length === 0 ? (
              <p className="rounded-xl border border-dashed border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
                {t('webhooks.empty')}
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
    </SettingsPage>
  );
}
