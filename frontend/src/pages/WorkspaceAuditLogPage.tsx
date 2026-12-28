import { useWorkspaceDenied } from '../components/layout/workspaceList';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useLocation, useNavigationType, useParams, useSearchParams } from 'react-router-dom';
import {
  downloadAuditLogExport,
  listAuditLogs,
  triggerAuditExportDownload,
} from '../api/workspaceSettingsApi';
import { hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { useAuth } from '../auth/AuthProvider';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, SecondaryButton, linkClass } from '../components/auth/FormControls';
import { Badge, LoadingSpinner } from '../components/common/UiPrimitives';
import { useMemberDirectory } from '../hooks/useMemberDirectory';
import { useI18n } from '../i18n/I18nProvider';
import {
  AUDIT_AUTH_ACTIONS,
  AUDIT_BOARD_ACTIONS,
  type AuditEventSource,
  type AuditLogExportOptions,
  type AuditLogPageResponse,
} from '../types/audit';
import { ApiError } from '../types/board';
import { DELETED_USER_ID, formatChangedFields } from '../utils/activityFormat';
import { compareInstants, fieldsToInstant, instantToFields, type DateTimeFields } from '../utils/localDateRange';
import { auditActionLabel, auditActorLabel, auditResourceLabel, auditSourceLabel, memberChoices } from '../utils/auditFormat';

const MAX_PAGE = 199;
/** The choice that opens the ID field; never sent to the server. */
const ACTOR_BY_ID = 'by-id';
const EMPTY_FIELDS: DateTimeFields = { date: '', time: '' };

const ALL_ACTIONS = [...AUDIT_AUTH_ACTIONS, ...AUDIT_BOARD_ACTIONS] as const;
const ACTION_SET = new Set<string>(ALL_ACTIONS);

function actionBelongsToSource(action: string, source: AuditEventSource | ''): boolean {
  if (!action) return true;
  if (source === 'AUTH') return (AUDIT_AUTH_ACTIONS as readonly string[]).includes(action);
  if (source === 'BOARD') return (AUDIT_BOARD_ACTIONS as readonly string[]).includes(action);
  return ACTION_SET.has(action);
}

function isValidPage(raw: string | null): boolean {
  if (raw === null || raw === '') return true;
  if (!/^\d+$/.test(raw)) return false;
  const value = Number(raw);
  return Number.isInteger(value) && value >= 0 && value <= MAX_PAGE;
}

function parsePage(raw: string | null): number {
  if (!raw || !isValidPage(raw)) return 0;
  return Number(raw);
}

function parseSource(raw: string | null): AuditEventSource | '' {
  return raw === 'AUTH' || raw === 'BOARD' ? raw : '';
}

function parseAction(raw: string | null, source: AuditEventSource | ''): string {
  if (!raw || !ACTION_SET.has(raw)) return '';
  return actionBelongsToSource(raw, source) ? raw : '';
}

/** Unknown enum values or malformed page numbers must surface a validation error, never an unfiltered feed. */
function hasInvalidFilterParams(params: URLSearchParams): boolean {
  const rawSource = params.get('source');
  if (rawSource !== null && rawSource !== '' && rawSource !== 'AUTH' && rawSource !== 'BOARD') return true;
  const source = parseSource(rawSource);
  const rawAction = params.get('action');
  if (rawAction !== null && rawAction !== '' && (!ACTION_SET.has(rawAction) || !actionBelongsToSource(rawAction, source))) {
    return true;
  }
  return !isValidPage(params.get('page'));
}

function formatLocalDateTime(iso: string, locale: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return new Intl.DateTimeFormat(locale, {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  }).format(date);
}

function formatEventTime(iso: string, locale: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleString(locale);
}

function utcTitle(iso: string): string {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toISOString().replace('T', ' ').replace('Z', ' UTC');
}

/** Only Board's part of the merged log failed, so the workspace administration events can still be read. */
function isBoardUnavailable(reason: unknown): boolean {
  return hasProblemCode(reason, 'AUDIT_SOURCE_UNAVAILABLE');
}

function exportErrorMessage(reason: unknown, t: ReturnType<typeof useI18n>['t']): string {
  const wait = retryAfterSeconds(reason) ?? 5;
  if (reason instanceof ApiError && reason.status === 403) {
    return t('audit.exportErrorPermission');
  }
  if (hasProblemCode(reason, 'AUDIT_EXPORT_LIMIT_EXCEEDED') || (reason instanceof ApiError && reason.status === 422)) {
    return t('audit.exportErrorLimit');
  }
  if (hasProblemCode(reason, 'AUDIT_EXPORT_BUSY') && reason instanceof ApiError && reason.status === 503) {
    return t('audit.exportErrorUnavailable', { seconds: wait });
  }
  if (isBoardUnavailable(reason)) {
    return t('audit.boardUnavailable');
  }
  if (hasProblemCode(reason, 'RATE_LIMIT_EXCEEDED')) {
    return t('audit.exportErrorRateLimited', { seconds: wait });
  }
  if (hasProblemCode(reason, 'AUDIT_EXPORT_BUSY') || (reason instanceof ApiError && reason.status === 429)) {
    return t('audit.exportErrorBusy', { seconds: wait });
  }
  if (
    hasProblemCode(reason, 'INVALID_EXPORT_PARAMETER')
    || hasProblemCode(reason, 'INVALID_EXPORT_FORMAT')
    || hasProblemCode(reason, 'INVALID_AUDIT_FILTER')
    || (reason instanceof ApiError && reason.status === 400)
  ) {
    return t('audit.exportErrorInvalid');
  }
  if (reason instanceof ApiError && reason.status === 503) {
    return t('audit.exportErrorUnavailable', { seconds: wait });
  }
  if (reason instanceof ApiError && reason.problem?.detail) {
    return reason.problem.detail;
  }
  return t('audit.exportErrorGeneric');
}

/** Fields nobody touched keep the exact bound of a shared link, which may have seconds the fields cannot show. */
function boundToApply(fields: DateTimeFields, applied: string, bound: 'from' | 'to'): string {
  if (!fields.date) return '';
  const shown = instantToFields(applied, bound);
  return shown.date === fields.date && shown.time === fields.time ? applied : fieldsToInstant(fields, bound) ?? '';
}

function isInverted(from: string, to: string): boolean {
  return compareInstants(from, to) > 0;
}

function listErrorMessage(reason: unknown, t: ReturnType<typeof useI18n>['t']): string {
  if (
    hasProblemCode(reason, 'INVALID_AUDIT_FILTER')
    || (reason instanceof ApiError && reason.status === 400)
  ) {
    return t('audit.invalidFilter');
  }
  if (isBoardUnavailable(reason)) {
    return t('audit.boardUnavailable');
  }
  if (reason instanceof ApiError && reason.status === 429) {
    return t('workspaceSettings.deleteErrorRateLimited', { seconds: retryAfterSeconds(reason) ?? 5 });
  }
  if (reason instanceof ApiError && reason.problem?.detail) {
    return reason.problem.detail;
  }
  return t('audit.loadError');
}

export default function WorkspaceAuditLogPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { request, user, sessionGeneration, getValidAccessToken } = useAuth();
  const { t, locale } = useI18n();
  const [searchParams, setSearchParams] = useSearchParams();
  const { key: locationKey } = useLocation();
  const navigationType = useNavigationType();
  const scope = `${user?.id ?? ''}:${workspaceId}:${sessionGeneration}`;

  const source = parseSource(searchParams.get('source'));
  const actor = searchParams.get('actor') ?? '';
  const action = parseAction(searchParams.get('action'), source);
  const from = searchParams.get('from') ?? '';
  const to = searchParams.get('to') ?? '';
  const cutoff = searchParams.get('cutoff') ?? '';
  const page = parsePage(searchParams.get('page'));
  const invalidFilterParams = hasInvalidFilterParams(searchParams);

  const [state, setState] = useState<
    | { kind: 'loading' }
    | { kind: 'forbidden'; message?: string }
    | { kind: 'error'; message: string; boardUnavailable?: boolean }
    | { kind: 'ready'; data: AuditLogPageResponse; filterKey: string }
  >({ kind: 'loading' });
  const [refreshing, setRefreshing] = useState(false);
  const [refreshEpoch, setRefreshEpoch] = useState(0);
  const [exporting, setExporting] = useState<'csv' | 'json' | null>(null);
  const [exportError, setExportError] = useState<string | null>(null);
  const [exportCooldownSeconds, setExportCooldownSeconds] = useState(0);

  // Local draft values for the text, date and time inputs; applied to the URL on submit so shared links carry them.
  const [actorDraft, setActorDraft] = useState(actor);
  const [fromDraft, setFromDraft] = useState(() => instantToFields(from, 'from'));
  const [toDraft, setToDraft] = useState(() => instantToFields(to, 'to'));
  const [rangeError, setRangeError] = useState<'audit.rangeInverted' | 'audit.timeNeedsDate' | null>(null);
  const [actorByIdOpen, setActorByIdOpen] = useState(false);

  // Names are read only after the log itself could be read, and again for every new snapshot of it: an older list
  // would call somebody who has just joined a former member.
  const [names, setNames] = useState({ scope: '', version: 0 });
  const members = useMemberDirectory(request, workspaceId, scope, names.scope === scope ? names.version : 0);
  const memberOptions = useMemo(() => memberChoices(members), [members]);
  const actorIsListed = actor === '' || actor === DELETED_USER_ID || members.names.has(actor);
  const actorChoice = actorByIdOpen || !actorIsListed ? ACTOR_BY_ID : actor;

  const listControllerRef = useRef<AbortController | null>(null);
  const listRequestSeqRef = useRef(0);
  const exportController = useRef<AbortController | null>(null);
  const exportBusyRef = useRef(false);
  const exportCooldownUntilRef = useRef(0);
  const exportCooldownTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  const mountedRef = useRef(true);
  const currentScope = useRef(scope);
  currentScope.current = scope;
  const lastAppliedRef = useRef<string | null>(null);

  const clearExportCooldown = useCallback(() => {
    if (exportCooldownTimerRef.current !== null) {
      clearTimeout(exportCooldownTimerRef.current);
      exportCooldownTimerRef.current = null;
    }
    exportCooldownUntilRef.current = 0;
    setExportCooldownSeconds(0);
  }, []);

  useWorkspaceDenied(state.kind === 'forbidden');
  const revokeAccess = useCallback((message?: string) => {
    exportController.current?.abort();
    exportController.current = null;
    exportBusyRef.current = false;
    setExporting(null);
    listRequestSeqRef.current += 1;
    listControllerRef.current?.abort();
    listControllerRef.current = null;
    lastAppliedRef.current = null;
    clearExportCooldown();
    setRefreshing(false);
    setExportError(null);
    setActorDraft('');
    setFromDraft(EMPTY_FIELDS);
    setToDraft(EMPTY_FIELDS);
    setState({ kind: 'forbidden', message });
  }, [clearExportCooldown]);

  const startExportCooldown = useCallback((seconds: number) => {
    if (exportCooldownTimerRef.current !== null) {
      clearTimeout(exportCooldownTimerRef.current);
      exportCooldownTimerRef.current = null;
    }
    const durationMs = Math.max(1, seconds) * 1000;
    exportCooldownUntilRef.current = Date.now() + durationMs;
    setExportCooldownSeconds(Math.ceil(durationMs / 1000));
    const tick = () => {
      const remainingMs = exportCooldownUntilRef.current - Date.now();
      if (remainingMs <= 0) {
        exportCooldownTimerRef.current = null;
        exportCooldownUntilRef.current = 0;
        if (mountedRef.current) setExportCooldownSeconds(0);
        return;
      }
      if (mountedRef.current) {
        setExportCooldownSeconds(Math.ceil(remainingMs / 1000));
      }
      exportCooldownTimerRef.current = setTimeout(tick, Math.min(1000, remainingMs));
    };
    exportCooldownTimerRef.current = setTimeout(tick, Math.min(1000, durationMs));
  }, []);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      listRequestSeqRef.current += 1;
      listControllerRef.current?.abort();
      listControllerRef.current = null;
      exportController.current?.abort();
      exportController.current = null;
      exportBusyRef.current = false;
      if (exportCooldownTimerRef.current !== null) {
        clearTimeout(exportCooldownTimerRef.current);
        exportCooldownTimerRef.current = null;
      }
      exportCooldownUntilRef.current = 0;
    };
  }, []);

  // Switching workspace or session aborts any running list or export request and discards its result.
  useEffect(() => {
    listRequestSeqRef.current += 1;
    listControllerRef.current?.abort();
    listControllerRef.current = null;
    setExportError(null);
    setExporting(null);
    clearExportCooldown();
    exportController.current?.abort();
    exportController.current = null;
    exportBusyRef.current = false;
    setState({ kind: 'loading' });
    lastAppliedRef.current = null;
  }, [scope, clearExportCooldown]);

  useEffect(() => {
    setActorDraft(actor);
    setActorByIdOpen(false);
  }, [actor]);

  // Back and Forward show the filters of that entry, also when an edit was never applied.
  useEffect(() => {
    if (navigationType !== 'POP') return;
    setActorDraft(actor);
    setActorByIdOpen(false);
    setFromDraft(instantToFields(from, 'from'));
    setToDraft(instantToFields(to, 'to'));
    setRangeError(null);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [locationKey]);

  useEffect(() => {
    setFromDraft(instantToFields(from, 'from'));
    setToDraft(instantToFields(to, 'to'));
    setRangeError(null);
  }, [from, to]);

  const updateParams = useCallback((mutate: (next: URLSearchParams) => void, replace = false) => {
    setSearchParams((current) => {
      const next = new URLSearchParams(current);
      mutate(next);
      return next;
    }, { replace });
  }, [setSearchParams]);

  const keyWithoutCutoff = JSON.stringify({ scope, source, actor, action, from, to, page, refreshEpoch });
  const requestKey = useMemo(() => JSON.stringify({
    workspaceId, source, actor, action, from, to, cutoff, page, invalidFilterParams, refreshEpoch,
  }), [workspaceId, source, actor, action, from, to, cutoff, page, invalidFilterParams, refreshEpoch]);

  useEffect(() => {
    if (!workspaceId) return undefined;
    if (invalidFilterParams) {
      listRequestSeqRef.current += 1;
      listControllerRef.current?.abort();
      listControllerRef.current = null;
      lastAppliedRef.current = null;
      setRefreshing(false);
      setState({ kind: 'error', message: t('audit.invalidFilter') });
      return undefined;
    }
    if (lastAppliedRef.current === `${keyWithoutCutoff}|${cutoff}`) return undefined;

    let active = true;
    const requestScope = scope;
    const seq = ++listRequestSeqRef.current;
    const controller = new AbortController();
    listControllerRef.current?.abort();
    listControllerRef.current = controller;
    if (!cutoff) setRefreshing(true);
    setState((current) => (current.kind === 'ready' && cutoff ? current : { kind: 'loading' }));
    listAuditLogs(request, {
      workspaceId,
      source: source || undefined,
      actor: actor || undefined,
      action: action || undefined,
      from: from || undefined,
      to: to || undefined,
      cutoff: cutoff || undefined,
      page: page > 0 ? page : undefined,
    }, controller.signal).then((data) => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope || listRequestSeqRef.current !== seq) return;
      lastAppliedRef.current = `${keyWithoutCutoff}|${data.cutoff}`;
      setRefreshing(false);
      setState({ kind: 'ready', data, filterKey: keyWithoutCutoff });
      setNames((current) => (current.scope === requestScope && cutoff
        ? current
        : { scope: requestScope, version: current.version + 1 }));
      if (!cutoff && data.cutoff) {
        // Persisting the server-minted cutoff updates the current history entry without adding a duplicate.
        updateParams((next) => {
          if (!next.get('cutoff')) next.set('cutoff', data.cutoff);
        }, true);
      }
    }).catch((reason: unknown) => {
      if (!active || controller.signal.aborted || currentScope.current !== requestScope || listRequestSeqRef.current !== seq) return;
      lastAppliedRef.current = null;
      if (reason instanceof ApiError && reason.status === 403) {
        revokeAccess();
        return;
      }
      setState({ kind: 'error', message: isInverted(from, to) ? t('audit.rangeInverted') : listErrorMessage(reason, t), boardUnavailable: isBoardUnavailable(reason) });
    }).finally(() => {
      if (listControllerRef.current === controller) listControllerRef.current = null;
      if (active && !controller.signal.aborted && currentScope.current === requestScope && listRequestSeqRef.current === seq) {
        setRefreshing(false);
      }
    });

    return () => {
      active = false;
      controller.abort();
      if (listControllerRef.current === controller) listControllerRef.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requestKey, request, scope, revokeAccess]);

  function changeFilter(mutate: (next: URLSearchParams) => void) {
    updateParams((next) => {
      mutate(next);
      next.delete('page');
      next.delete('cutoff');
    });
  }

  function selectSource(nextSource: AuditEventSource | '') {
    changeFilter((next) => {
      if (nextSource) next.set('source', nextSource);
      else next.delete('source');
      const currentAction = next.get('action');
      if (currentAction && !actionBelongsToSource(currentAction, nextSource)) next.delete('action');
    });
  }

  function selectActor(choice: string) {
    setActorByIdOpen(choice === ACTOR_BY_ID);
    setActorDraft(actor);
    // The field opens with the applied ID; the filter changes when a new one is applied.
    if (choice === ACTOR_BY_ID || choice === actor) return;
    changeFilter((next) => {
      if (choice) next.set('actor', choice);
      else next.delete('actor');
    });
  }

  function submitTextFilters() {
    if ([fromDraft, toDraft].some(({ date, time }) => time && !date)) {
      setRangeError('audit.timeNeedsDate');
      return;
    }
    const nextFrom = boundToApply(fromDraft, from, 'from');
    const nextTo = boundToApply(toDraft, to, 'to');
    if (isInverted(nextFrom, nextTo)) {
      setRangeError('audit.rangeInverted');
      return;
    }
    setRangeError(null);
    setActorByIdOpen(false);
    changeFilter((next) => {
      // The draft counts only while its field is on the screen; a listed person is already in the URL.
      if (actorChoice === ACTOR_BY_ID) {
        if (actorDraft.trim()) next.set('actor', actorDraft.trim());
        else next.delete('actor');
      }
      if (nextFrom) next.set('from', nextFrom);
      else next.delete('from');
      if (nextTo) next.set('to', nextTo);
      else next.delete('to');
    });
  }

  function clearFilters() {
    setRangeError(null);
    setActorByIdOpen(false);
    setActorDraft('');
    setFromDraft(EMPTY_FIELDS);
    setToDraft(EMPTY_FIELDS);
    updateParams((next) => {
      ['source', 'actor', 'action', 'from', 'to', 'cutoff', 'page'].forEach((name) => next.delete(name));
    });
  }

  function refreshLatest() {
    lastAppliedRef.current = null;
    const hadCutoffOrPage = searchParams.has('cutoff') || searchParams.has('page');
    if (hadCutoffOrPage) {
      updateParams((next) => {
        next.delete('cutoff');
        next.delete('page');
      });
    } else {
      setRefreshEpoch((value) => value + 1);
    }
  }

  function retryListLoad() {
    lastAppliedRef.current = null;
    setRefreshEpoch((value) => value + 1);
  }

  function gotoPage(nextPage: number) {
    if (nextPage < 0 || nextPage > MAX_PAGE) return;
    updateParams((next) => {
      if (nextPage === 0) next.delete('page');
      else next.set('page', String(nextPage));
    });
  }

  const data = state.kind === 'ready' ? state.data : null;
  const activeCutoff = data?.cutoff ?? cutoff;
  const matchingSnapshot = state.kind === 'ready' && state.filterKey === keyWithoutCutoff
    && !invalidFilterParams && !!cutoff && cutoff === state.data.cutoff;
  const exportDisabled = !matchingSnapshot || refreshing || exporting !== null || exportCooldownSeconds > 0;

  async function exportLogs(format: 'csv' | 'json') {
    if (exportDisabled || exportBusyRef.current || exportCooldownUntilRef.current > Date.now()) return;
    exportBusyRef.current = true;
    setExporting(format);
    setExportError(null);
    const controller = new AbortController();
    exportController.current = controller;
    const exportScope = scope;
    try {
      const options: AuditLogExportOptions = {
        workspaceId,
        format,
        source: source || undefined,
        actor: actor || undefined,
        action: action || undefined,
        from: from || undefined,
        to: to || undefined,
        cutoff: activeCutoff || undefined,
        signal: controller.signal,
      };
      const downloaded = await downloadAuditLogExport(getValidAccessToken, options);
      if (controller.signal.aborted || !mountedRef.current || currentScope.current !== exportScope) return;
      triggerAuditExportDownload(downloaded.blob, downloaded.filename);
    } catch (reason) {
      if (controller.signal.aborted || !mountedRef.current || currentScope.current !== exportScope) return;
      if (reason instanceof ApiError && reason.status === 403) {
        revokeAccess(exportErrorMessage(reason, t));
        return;
      }
      if (reason instanceof ApiError && (reason.status === 429 || reason.status === 503)) {
        startExportCooldown(Math.max(1, retryAfterSeconds(reason) ?? 5));
      }
      setExportError(exportErrorMessage(reason, t));
    } finally {
      if (exportController.current === controller) {
        exportController.current = null;
        exportBusyRef.current = false;
        if (mountedRef.current && currentScope.current === exportScope) setExporting(null);
      }
    }
  }

  return (
    <SettingsPage
      section="audit"
      title={t('audit.title')}
      description={t('audit.description')}
      action={state.kind !== 'forbidden' && (
        <div className="flex flex-wrap items-center gap-3">
          <Link className={linkClass} to={`/workspaces/${workspaceId}/settings`}>
            {t('workspaceSettings.navSettings')}
          </Link>
          <Link className={linkClass} to="/workspaces">{t('audit.back')}</Link>
        </div>
      )}
    >
      {state.kind === 'forbidden' && (
        <section aria-labelledby="audit-forbidden-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-5">
          <h2 id="audit-forbidden-heading" className="text-base font-bold text-rose-700 dark:text-rose-300">
            {t('audit.forbiddenTitle')}
          </h2>
          <p className="mt-2 text-sm text-[var(--df-ink-secondary)]">
            {state.message ?? t('audit.forbiddenDescription')}
          </p>
          <div className="mt-4">
            <Link className={linkClass} to="/workspaces">{t('audit.back')}</Link>
          </div>
        </section>
      )}

      {state.kind !== 'forbidden' && (
      <div className="min-w-0 space-y-4">
        <section aria-labelledby="audit-filters-heading" className="rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <h2 id="audit-filters-heading" className="text-base font-bold">{t('audit.filtersTitle')}</h2>
            <div className="flex flex-wrap items-center gap-2">
              <span
                className="rounded-md bg-slate-100 px-2 py-1 text-xs font-semibold text-slate-700 dark:bg-slate-800 dark:text-slate-200"
                title={activeCutoff ? utcTitle(activeCutoff) : undefined}
                data-testid="audit-cutoff"
              >
                {activeCutoff ? t('audit.dataUntil', { time: formatLocalDateTime(activeCutoff, locale) }) : t('audit.dataUntilUnavailable')}
              </span>
              <button
                type="button"
                onClick={refreshLatest}
                disabled={refreshing || state.kind === 'loading'}
                className="min-h-9 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-xs font-semibold hover:bg-[var(--df-surface-subtle)] disabled:opacity-60"
              >
                {t('audit.refreshLatest')}
              </button>
            </div>
          </div>

          <div className="mt-3 flex flex-wrap gap-2" role="group" aria-label={t('audit.sourceLabel')}>
            {([
              { value: '' as const, label: t('audit.sourceAll') },
              { value: 'AUTH' as const, label: t('audit.sourceAuth') },
              { value: 'BOARD' as const, label: t('audit.sourceBoard') },
            ]).map((option) => (
              <button
                key={option.value || 'all'}
                type="button"
                aria-pressed={source === option.value}
                onClick={() => selectSource(option.value)}
                className={
                  source === option.value
                    ? 'min-h-9 rounded-lg bg-[var(--df-tint)] px-3 text-xs font-semibold text-[var(--df-on-tint)]'
                    : 'min-h-9 rounded-lg px-3 text-xs font-semibold text-[var(--df-ink-secondary)] hover:bg-[var(--df-surface-subtle)]'
                }
              >
                {option.label}
              </button>
            ))}
          </div>

          <form
            className="mt-3 grid gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_minmax(0,1.35fr)_minmax(0,1.35fr)]"
            onSubmit={(event) => { event.preventDefault(); submitTextFilters(); }}
          >
            <label className="block min-w-0 text-xs font-semibold">
              {t('audit.actorLabel')}
              <select
                value={actorChoice}
                onChange={(event) => selectActor(event.target.value)}
                aria-label={t('audit.actorLabel')}
                className="mt-1 min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-sm"
              >
                <option value="">{t('audit.actorAll')}</option>
                {memberOptions.length > 0 && (
                  <optgroup label={t('audit.actorMembers')}>
                    {memberOptions.map(({ id, label }) => <option key={id} value={id}>{label}</option>)}
                  </optgroup>
                )}
                <optgroup label={t('audit.actorOthers')}>
                  <option value={DELETED_USER_ID}>{t('audit.actorDeleted')}</option>
                  <option value={ACTOR_BY_ID}>{t('audit.actorById')}</option>
                </optgroup>
              </select>
            </label>
            <label className="block min-w-0 text-xs font-semibold">
              {t('audit.actionLabel')}
              <select
                value={action}
                onChange={(event) => changeFilter((next) => {
                  if (event.target.value) next.set('action', event.target.value);
                  else next.delete('action');
                })}
                aria-label={t('audit.actionLabel')}
                className="mt-1 min-h-10 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-sm"
              >
                <option value="">{t('audit.allActions')}</option>
                {source !== 'BOARD' && (
                  <optgroup label={t('audit.authActionsGroup')}>
                    {AUDIT_AUTH_ACTIONS.map((item) => <option key={item} value={item}>{auditActionLabel(item, t)}</option>)}
                  </optgroup>
                )}
                {source !== 'AUTH' && (
                  <optgroup label={t('audit.boardActionsGroup')}>
                    {AUDIT_BOARD_ACTIONS.map((item) => <option key={item} value={item}>{auditActionLabel(item, t)}</option>)}
                  </optgroup>
                )}
              </select>
            </label>
            {([
              { bound: 'from' as const, label: t('audit.fromLabel'), fields: fromDraft, setFields: setFromDraft, applied: from },
              { bound: 'to' as const, label: t('audit.toLabel'), fields: toDraft, setFields: setToDraft, applied: to },
            ]).map(({ bound, label, fields, setFields, applied }) => (
              <fieldset key={bound} className="min-w-0 text-xs" title={applied ? utcTitle(applied) : undefined}>
                <legend className="font-semibold">{label}</legend>
                <div className="mt-1 grid grid-cols-[minmax(0,1.3fr)_minmax(0,1fr)] gap-1.5">
                  {(['date', 'time'] as const).map((part) => (
                    <input
                      key={part}
                      type={part}
                      value={fields[part]}
                      min={part === 'date' ? '2000-01-01' : undefined}
                      max={part === 'date' ? '9999-12-30' : undefined}
                      onChange={(event) => {
                        const value = event.target.value;
                        setRangeError(null);
                        setFields((current) => ({ ...current, [part]: value }));
                      }}
                      aria-label={t(part === 'date' ? 'audit.dateOf' : 'audit.timeOf', { bound: label })}
                      aria-invalid={rangeError ? true : undefined}
                      aria-describedby={rangeError ? 'audit-range-error audit-range-hint' : 'audit-range-hint'}
                      className="min-h-10 w-full min-w-0 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2 text-sm aria-invalid:border-[var(--destructive)]"
                    />
                  ))}
                </div>
              </fieldset>
            ))}
            <div className="text-xs sm:col-span-2 lg:col-span-4">
              {rangeError && <p id="audit-range-error" role="alert" className="mb-1 font-semibold text-[var(--destructive)]">{t(rangeError)}</p>}
              <p id="audit-range-hint" className="text-[var(--df-ink-muted)]">
                {t('audit.rangeHint', { zone: Intl.DateTimeFormat().resolvedOptions().timeZone })}
              </p>
            </div>
            {actorChoice === ACTOR_BY_ID && (
              <label className="block min-w-0 text-xs font-semibold sm:col-span-2 lg:col-span-4">
                {t('audit.actorIdLabel')}
                <input
                  value={actorDraft}
                  onChange={(event) => {
                    // From now on the field stays, even if the names arrive and the applied person turns out to be listed.
                    setActorByIdOpen(true);
                    setActorDraft(event.target.value);
                  }}
                  placeholder="00000000-0000-0000-0000-000000000000"
                  aria-label={t('audit.actorIdLabel')}
                  aria-describedby="audit-actor-id-hint"
                  className="mt-1 block min-h-10 w-full max-w-md rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-2.5 text-sm"
                />
                <span id="audit-actor-id-hint" className="mt-1 block font-normal text-[var(--df-ink-muted)]">{t('audit.actorIdHint')}</span>
              </label>
            )}
            <div className="flex flex-wrap gap-2 sm:col-span-2 lg:col-span-4">
              <button
                type="submit"
                className="min-h-10 rounded-lg bg-indigo-600 px-3.5 text-xs font-semibold text-white hover:bg-indigo-700"
              >
                {t('audit.applyFilters')}
              </button>
              <SecondaryButton onClick={clearFilters} className="min-h-10 px-3.5 text-xs">
                {t('audit.clearFilters')}
              </SecondaryButton>
            </div>
          </form>
        </section>

        <div className="flex flex-wrap items-center justify-between gap-2">
          <div className="flex flex-wrap items-center gap-2">
            <button
              type="button"
              disabled={exportDisabled}
              aria-busy={exporting === 'csv' || undefined}
              onClick={() => void exportLogs('csv')}
              className="min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3.5 text-xs font-semibold hover:bg-[var(--df-surface-subtle)] disabled:cursor-not-allowed disabled:opacity-60"
            >
              {exporting === 'csv' ? t('audit.exporting') : t('audit.exportCsv')}
            </button>
            <button
              type="button"
              disabled={exportDisabled}
              aria-busy={exporting === 'json' || undefined}
              onClick={() => void exportLogs('json')}
              className="min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3.5 text-xs font-semibold hover:bg-[var(--df-surface-subtle)] disabled:cursor-not-allowed disabled:opacity-60"
            >
              {exporting === 'json' ? t('audit.exporting') : t('audit.exportJson')}
            </button>
            {exportCooldownSeconds > 0 && (
              <span aria-hidden="true" className="text-xs font-medium text-[var(--df-ink-muted)]">
                {`(${exportCooldownSeconds}s)`}
              </span>
            )}
          </div>
          {data && (
            <span className="text-xs font-medium text-[var(--df-ink-muted)]" data-testid="audit-page-info">
              {t('audit.pageInfo', { page: data.page + 1 })}
            </span>
          )}
        </div>

        {exportError && <FormAlert tone="error">{exportError}</FormAlert>}

        {state.kind === 'loading' && (
          <div role="status" className="flex items-center gap-2 text-sm text-[var(--df-ink-muted)]">
            <LoadingSpinner className="size-4" />
            <span>{t('audit.loading')}</span>
          </div>
        )}

        {state.kind === 'error' && (
          <div className="space-y-3">
            <FormAlert tone="error">{state.message}</FormAlert>
            <div className="flex flex-wrap gap-2">
              {!invalidFilterParams && (
                <button
                  type="button"
                  onClick={retryListLoad}
                  className="min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-4 text-sm font-semibold hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                >
                  {t('common.retry')}
                </button>
              )}
              {state.boardUnavailable && (
                <button
                  type="button"
                  onClick={() => selectSource('AUTH')}
                  className="min-h-10 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-4 text-sm font-semibold hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
                >
                  {t('audit.showAuthOnly')}
                </button>
              )}
            </div>
          </div>
        )}

        {data?.pageLimitReached && (
          <div
            role="status"
            data-testid="audit-page-limit-banner"
            className="rounded-xl border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-900 dark:border-amber-500/40 dark:bg-amber-500/10 dark:text-amber-200"
          >
            <p className="font-semibold">{t('audit.limitReachedTitle')}</p>
            <p className="mt-1">{t('audit.limitReachedDescription')}</p>
          </div>
        )}

        {state.kind === 'ready' && data && (
          <section tabIndex={data.items.length ? 0 : undefined} aria-label={t('audit.tableCaption')} className="overflow-x-auto rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)]">
            {data.items.length === 0 ? (
              <p className="p-4 text-sm text-[var(--df-ink-muted)]">{t('audit.empty')}</p>
            ) : (
              <table className="w-full min-w-[900px] border-collapse text-left text-xs">
                <caption className="sr-only">{t('audit.tableCaption')}</caption>
                <thead className="border-b border-[var(--df-border)] bg-[var(--df-surface-subtle)] text-[var(--df-ink-secondary)]">
                  <tr>
                    <th scope="col" className="px-3 py-2.5 font-semibold">{t('audit.colTime')}</th>
                    <th scope="col" className="px-3 py-2.5 font-semibold">{t('audit.colSource')}</th>
                    <th scope="col" className="px-3 py-2.5 font-semibold">{t('audit.colAction')}</th>
                    <th scope="col" className="px-3 py-2.5 font-semibold">{t('audit.colResourceType')}</th>
                    <th scope="col" className="min-w-32 px-3 py-2.5 font-semibold">{t('audit.actorLabel')}</th>
                    <th scope="col" className="min-w-44 px-3 py-2.5 font-semibold">{t('audit.colChangedFields')}</th>
                    <th scope="col" className="w-64 min-w-64 px-3 py-2.5 font-semibold">{t('audit.colDetails')}</th>
                  </tr>
                </thead>
                <tbody className="divide-y divide-[var(--df-border)]">
                  {data.items.map((item) => (
                    <tr key={item.id} className="align-top">
                      <td className="whitespace-nowrap px-3 py-2.5" title={utcTitle(item.occurredAt)}>{formatEventTime(item.occurredAt, locale)}</td>
                      <td className="px-3 py-2.5"><Badge tone={item.source === 'AUTH' ? 'info' : 'neutral'}>{auditSourceLabel(item.source, t)}</Badge></td>
                      <td className="px-3 py-2.5 font-semibold" title={item.action}>{auditActionLabel(item.action, t)}</td>
                      <td className="px-3 py-2.5" title={item.resourceId ?? undefined}>{auditResourceLabel(item, members, t)}</td>
                      <td className="px-3 py-2.5" title={item.actorKind === 'USER' ? item.actorId ?? undefined : undefined}>{auditActorLabel(item, members, t)}</td>
                      <td className="break-words px-3 py-2.5">{formatChangedFields(item.changedFields, t) || '—'}</td>
                      <td className="px-3 py-2.5">
                        <details>
                          <summary className="cursor-pointer font-semibold text-[var(--df-brand)]">{t('audit.colDetails')}</summary>
                          <dl className="mt-2 space-y-1.5 [&_dd]:break-all [&_dt]:text-[var(--df-ink-muted)]">
                            <div><dt>{t('audit.detailCode')}</dt><dd className="font-mono-code">{item.action}</dd></div>
                            {item.resourceId && <div><dt>{t('audit.colResourceId')}</dt><dd className="font-mono-code">{item.resourceId}</dd></div>}
                            {item.actorKind === 'USER' && item.actorId && <div><dt>{t('audit.actorIdLabel')}</dt><dd className="font-mono-code">{item.actorId}</dd></div>}
                          </dl>
                          {item.actorKind === 'USER' && item.actorId && item.actorId !== actor && (
                            <button
                              type="button"
                              onClick={() => selectActor(item.actorId ?? '')}
                              className="mt-2 min-h-9 rounded-lg border border-[var(--df-border)] px-2.5 font-semibold hover:bg-[var(--df-surface-subtle)]"
                            >
                              {t('audit.filterByActor')}
                            </button>
                          )}
                        </details>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
            <div className="flex flex-wrap items-center justify-between gap-2 border-t border-[var(--df-border)] p-3">
              <SecondaryButton disabled={page <= 0} onClick={() => gotoPage(page - 1)} className="min-h-9 px-3 text-xs">
                {t('audit.prev')}
              </SecondaryButton>
              <SecondaryButton disabled={!data.hasNext || page >= MAX_PAGE} onClick={() => gotoPage(page + 1)} className="min-h-9 px-3 text-xs">
                {t('audit.next')}
              </SecondaryButton>
            </div>
          </section>
        )}
      </div>
      )}
    </SettingsPage>
  );
}
