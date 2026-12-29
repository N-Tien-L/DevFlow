import { useI18n } from '../i18n/I18nProvider';
import { WorkspaceListContext, useWorkspaceDenied } from '../components/layout/workspaceList';
import { useContext, useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { ApiError, type BoardSummary, type WorkspaceSummary } from '../types/board';
import type { GitHubRepositoryCheck, GitHubRepositoryConnection } from '../types/gitci';
import { listBoards } from '../api/boardApi';
import {
  disconnectGitHubRepository,
  fetchGitHubRepositories,
  registerGitHubRepository,
  rotateGitHubRepositorySecret,
  testGitHubRepository,
} from '../api/gitciApi';
import { hasProblemCode, retryAfterSeconds } from '../api/problemDetail';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, linkClass, primaryButtonClass, secondaryButtonClass } from '../components/auth/FormControls';
import { GitBranchIcon, KeyIcon, PlusIcon } from '../components/common/Icons';
import { InlineConfirm } from '../components/common/InlineConfirm';
import { Panel } from '../components/common/Panel';
import { Badge, LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
import { useCountdown } from '../hooks/useCountdown';
import { formatRelativeTime } from '../utils/formatRelativeTime';

const MANAGER_ROLES = new Set(['OWNER', 'ADMIN']);
const REPOSITORY_PATTERN = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

interface SecretView {
  repository: GitHubRepositoryConnection;
  secret: string;
  previousValidUntil: string | null;
  rotated: boolean;
}

const STATUS_META = {
  PENDING: { label: 'repository.pending', tone: 'warning' },
  VERIFIED: { label: 'repository.verified', tone: 'success' },
  DEGRADED: { label: 'repository.failed', tone: 'danger' },
  VERIFIED_LEGACY: { label: 'repository.legacy', tone: 'info' },
} as const;

function isForbidden(error: unknown): boolean {
  return hasProblemCode(error, 'WORKSPACE_NOT_FOUND')
    || hasProblemCode(error, 'WORKSPACE_ADMIN_REQUIRED')
    || (error instanceof ApiError && error.status === 403);
}

function messageFor(error: unknown, t: ReturnType<typeof useI18n>['t']): string {
  if (isForbidden(error)) {
    return t('repository.repoDenied');
  }
  if (error instanceof ApiError) {
    return error.problem?.detail || error.problem?.title || error.message;
  }
  return error instanceof Error ? error.message : t('repository.requestFailed');
}

/** The server counts all repository actions of a user together. */
const isRateLimited = (error: unknown) => error instanceof ApiError && error.status === 429;

type RowAction = 'rotate' | 'test' | 'disconnect' | 'reload';

/** Shown where the limited action was started, for as long as the server asks to wait. */
function RateLimitNotice({ remaining }: { remaining: number }) {
  const { t } = useI18n();
  return (
    <div className="mt-3">
      <FormAlert tone="warning">{t('repository.limited')}</FormAlert>
      <p className="mt-1.5 text-xs text-[var(--df-ink-muted)]">{t('repository.limitedFor', { remaining })}</p>
    </div>
  );
}

/** Buttons inside a connection card. */
const cardButtonClass =
  'inline-flex min-h-10 items-center gap-1.5 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 text-xs font-semibold text-[var(--df-ink)] hover:not-disabled:bg-[var(--df-surface-subtle)] disabled:cursor-not-allowed disabled:opacity-60';

function fieldErrorFor(error: unknown): string | null {
  if (!(error instanceof ApiError)) return null;
  return error.problem?.errors?.repository ?? null;
}

function CopyButton({ value, label }: { value: string; label: string }) {
  const { t } = useI18n();
  const [status, setStatus] = useState<'copied' | 'failed' | null>(null);

  useEffect(() => {
    if (status !== 'copied') return;
    const timer = setTimeout(() => setStatus(null), 2500);
    return () => clearTimeout(timer);
  }, [status]);

  async function copy() {
    try {
      await navigator.clipboard.writeText(value);
      setStatus('copied');
    } catch {
      setStatus('failed');
    }
  }

  return (
    <div>
      <button
        type="button"
        onClick={() => void copy()}
        aria-live="polite"
        className={cardButtonClass}
      >
        {status === 'copied' ? t('repository.copied') : label}
      </button>
      {status === 'failed' && (
        <p role="alert" className="mt-1 text-xs text-rose-700 dark:text-rose-300">
          {t('repository.copyFailed')}
        </p>
      )}
    </div>
  );
}

function SecretPanel({ view, onDismiss }: { view: SecretView; onDismiss(): void }) {
  const { t, locale } = useI18n();
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);

  return (
    <section
      aria-label={t('repository.secretLabel')}
      className="rounded-xl border border-amber-200 bg-amber-50/80 p-4 sm:p-5 dark:border-amber-500/30 dark:bg-amber-500/10"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 tabIndex={-1} ref={heading} className="text-base font-bold text-amber-950 dark:text-amber-100">
            {view.rotated ? t('repository.rotated') : t('repository.secretTitle')}
          </h2>
          <p className="mt-1 text-sm text-amber-900 dark:text-amber-200">
            {t('repository.secretIntro')} <strong className="break-all">{view.repository.repository}</strong>{t('repository.secretEnd')}
          </p>
        </div>
        <button
          type="button"
          onClick={onDismiss}
          className="rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-1.5 text-xs font-semibold text-amber-900 hover:bg-[var(--df-surface-subtle)] dark:border-amber-500/40 dark:text-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
        >
          {t('repository.dismiss')}
        </button>
      </div>

      <div className="mt-3 grid gap-3 lg:grid-cols-2">
        <div className="rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-[var(--df-ink-muted)]">Secret</p>
          <code className="mt-1 mb-2 block select-all break-all font-mono text-xs text-[var(--df-ink)]">{view.secret}</code>
          <CopyButton value={view.secret} label={t('repository.copySecret')} />
        </div>
        <div className="rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-[var(--df-ink-muted)]">Payload URL</p>
          <code className="mt-1 mb-2 block select-all break-all font-mono text-xs text-[var(--df-ink)]">
            {view.repository.callbackUrl ?? t('repository.missingCallback')}
          </code>
          {view.repository.callbackUrl && (
            <CopyButton value={view.repository.callbackUrl} label={t('repository.copyUrl')} />
          )}
        </div>
      </div>

      {view.rotated && view.previousValidUntil && (
        <p className="mt-3 rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-2 text-xs text-amber-900 dark:border-amber-500/40 dark:text-amber-100">
          {t('repository.previous')} <strong>{new Date(view.previousValidUntil).toLocaleString(locale)}</strong>{t('repository.previousEnd')}
        </p>
      )}

      <div className="mt-3 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3 text-sm leading-6 text-[var(--df-ink-secondary)]">
        <p className="font-semibold text-[var(--df-ink)]">{t('repository.setup')}</p>
        <ol className="mt-1 list-decimal space-y-0.5 pl-4">
          <li>{t('repository.openSettings')}</li>
          <li>{t('repository.pasteUrl')} <code className="font-mono">application/json</code>.</li>
          <li>{t('repository.pasteSecret')} <em>Just the push event</em> {t('repository.events')}</li>
          <li>{t('repository.ping')} <code className="font-mono">ping</code> {t('repository.verify')}</li>
        </ol>
      </div>
    </section>
  );
}

function CheckResult({ check }: { check: GitHubRepositoryCheck }) {
  const { t, locale } = useI18n();
  const time = (value: string) => new Date(value).toLocaleString(locale);
  return (
    <FormAlert tone={check.result === 'READY' ? 'success' : 'warning'} className="mt-3">
      <p className="font-semibold">{t(`repository.check.${check.result}`)}</p>
      <p className="text-xs leading-5">
        {check.lastDeliveryEvent && check.lastDeliveryAt
          && <>{t('repository.latestEvent', { event: check.lastDeliveryEvent, time: time(check.lastDeliveryAt) })}{' '}</>}
        {t('repository.checkedAt', { time: time(check.checkedAt) })}
      </p>
    </FormAlert>
  );
}

function ConnectionCard({ connection, boardName, canManage, isOwner, busy, locked, confirming, check, error, waitRemaining, onAsk, onCancel, onRotate, onTest, onDisconnect }: {
  connection: GitHubRepositoryConnection;
  boardName?: string;
  locked: boolean;
  canManage: boolean;
  /** Testing and disconnecting are reserved for the owner by the API. */
  isOwner: boolean;
  busy: RowAction | null;
  confirming: 'rotate' | 'disconnect' | null;
  check: GitHubRepositoryCheck | null;
  error: string | null;
  /** Seconds left when this card's action was rate limited. */
  waitRemaining: number;
  onAsk(action: 'rotate' | 'disconnect'): void;
  onCancel(): void;
  onRotate(trigger: HTMLButtonElement | null): void;
  onTest(): void;
  onDisconnect(): void;
}) {
  const { locale, t } = useI18n();
  const meta = Object.hasOwn(STATUS_META, connection.status) ? STATUS_META[connection.status as keyof typeof STATUS_META] : STATUS_META.PENDING;
  const rotateButton = useRef<HTMLButtonElement>(null);
  const disconnectButton = useRef<HTMLButtonElement>(null);
  const name = connection.repository;
  return (
    <article aria-busy={busy !== null || undefined} className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 flex-1 basis-60 space-y-1">
          <div className="flex flex-wrap items-center gap-2">
            <h3 className="min-w-0 break-all text-sm font-bold text-[var(--df-ink)]">{name}</h3>
            <Badge tone={meta.tone}>{t(meta.label)}</Badge>
          </div>
          <p className="[overflow-wrap:anywhere] text-xs leading-5 text-[var(--df-ink-muted)]">
            Board {boardName ?? connection.boardId ?? '—'} · {connection.managedSecret ? t('repository.managed') : t('repository.external')}
          </p>
          <p className="text-xs leading-5 text-[var(--df-ink-muted)]">
            {t('repository.lastDelivery')}: {connection.lastDeliveryAt ? formatRelativeTime(connection.lastDeliveryAt, undefined, locale) : t('repository.none')}
            {' · '}
            <span className={clsx(connection.recentFailureCount > 0 && 'font-semibold text-[var(--destructive)]')}>
              {t('repository.authFailures')}: {connection.recentFailureCount}
            </span>
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {isOwner && (
            <button type="button" data-testid="repository-test" onClick={onTest} disabled={locked} className={cardButtonClass}>
              {busy === 'test' ? t('repository.testing') : t('repository.test')}
            </button>
          )}
          {canManage && connection.managedSecret && (
            <button ref={rotateButton} type="button" onClick={() => onAsk('rotate')} disabled={locked} className={cardButtonClass}>
              <KeyIcon className="size-3.5" />
              {busy === 'rotate' ? t('repository.rotating') : t('repository.rotate')}
            </button>
          )}
          {isOwner && (
            <button
              ref={disconnectButton}
              type="button"
              data-testid="repository-disconnect"
              onClick={() => onAsk('disconnect')}
              disabled={locked}
              className={clsx(cardButtonClass, 'text-[var(--destructive)]!')}
            >
              {busy === 'disconnect' ? t('repository.disconnecting') : t('repository.disconnect')}
            </button>
          )}
        </div>
      </div>

      {confirming === 'rotate' && (
        <InlineConfirm
          tone="warning"
          title={t('repository.rotateTitle', { name })}
          body={t('repository.rotateBody')}
          confirmLabel={t('repository.rotateConfirm')}
          disabled={locked}
          onConfirm={() => onRotate(rotateButton.current)}
          onCancel={() => { onCancel(); rotateButton.current?.focus(); }}
        />
      )}
      {confirming === 'disconnect' && (
        <InlineConfirm
          tone="danger"
          title={t('repository.disconnectTitle', { name })}
          body={t('repository.disconnectBody')}
          confirmLabel={t('repository.disconnectConfirm')}
          disabled={locked}
          onConfirm={onDisconnect}
          onCancel={() => { onCancel(); disconnectButton.current?.focus(); }}
        />
      )}
      {error && <FormAlert tone="error" className="mt-3">{error}</FormAlert>}
      {waitRemaining > 0 && <RateLimitNotice remaining={waitRemaining} />}
      {check && <CheckResult check={check} />}

      <div className="mt-3 flex flex-wrap items-center gap-x-3 gap-y-2 border-t border-[var(--df-border)] pt-3">
        <div className="min-w-0 flex-1 basis-60 text-xs">
          <p className="text-[var(--df-ink-muted)]">Callback URL</p>
          <p className="select-all break-all font-mono text-[var(--df-ink-secondary)]">{connection.callbackUrl ?? t('repository.noBase')}</p>
        </div>
        {connection.callbackUrl && <CopyButton value={connection.callbackUrl} label={t('repository.copyUrl')} />}
        <a href={connection.repositoryUrl} target="_blank" rel="noreferrer noopener" className={`${linkClass} inline-flex min-h-10 items-center text-xs`}>
          {t('repository.openRepo')}
        </a>
      </div>
    </article>
  );
}

export default function RepositoryConnectionsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { sessionGeneration } = useAuth();
  // Secrets and pending writes belong exclusively to the current session and workspace.
  return <WorkspaceRepositories key={JSON.stringify([sessionGeneration, workspaceId])} workspaceId={workspaceId} />;
}

function WorkspaceRepositories({ workspaceId }: { workspaceId: string }) {
  const { t } = useI18n();
  const { ready, request } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [connections, setConnections] = useState<GitHubRepositoryConnection[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [accessDenied, setAccessDenied] = useState(false);
  useWorkspaceDenied(accessDenied);
  const [reloadKey, setReloadKey] = useState(0);
  const [repository, setRepository] = useState('');
  const [boardId, setBoardId] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [secretView, setSecretView] = useState<SecretView | null>(null);
  const [formOpen, setFormOpen] = useState(false);
  const [running, setRunning] = useState<{ id: string; action: RowAction } | null>(null);
  const [confirming, setConfirming] = useState<{ id: string; action: 'rotate' | 'disconnect' } | null>(null);
  const [check, setCheck] = useState<GitHubRepositoryCheck | null>(null);
  const [cardError, setCardError] = useState<{ id: string; message: string } | null>(null);
  const [notice, setNotice] = useState<{ tone: 'success' | 'warning'; text: string } | null>(null);
  /** A disconnect may have been applied and the list was not read since. Stays until it has been. */
  const [unverified, setUnverified] = useState(false);
  const wait = useCountdown();
  const [limitedAt, setLimitedAt] = useState<string | null>(null);
  const listHeading = useRef<HTMLHeadingElement>(null);

  const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId) ?? null;
  const canManage = Boolean(activeWorkspace && MANAGER_ROLES.has(activeWorkspace.role));
  const isOwner = activeWorkspace?.role === 'OWNER';

  const mutation = useRef<AbortController | null>(null);
  const secretTrigger = useRef<HTMLButtonElement | null>(null);
  const connectButton = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!secretView && secretTrigger.current) {
      secretTrigger.current.focus();
      secretTrigger.current = null;
    }
  }, [secretView]);
  const locked = submitting || running !== null || secretView !== null || wait.active;
  // Without a connection the form is the only thing to do here.
  const showForm = formOpen || connections.length === 0;
  useEffect(() => () => mutation.current?.abort(), []);

  const clearProtectedState = useCallback((message: string) => {
    setWorkspaces([]);
    mutation.current?.abort();
    mutation.current = null;
    secretTrigger.current = null;
    setConnections([]);
    setBoards([]);
    setSecretView(null);
    setRepository('');
    setBoardId('');
    setFieldError(null);
    setFormError(null);
    setRunning(null);
    setConfirming(null);
    setCheck(null);
    setCardError(null);
    setNotice(null);
    setUnverified(false);
    setSubmitting(false);
    setAccessDenied(true);
    setLoadError(message);
  }, []);

  const load = useCallback(async (signal: AbortSignal) => {
    if (!workspaceId) return;
    const [boardList, connectionList] = await Promise.all([
      listBoards(request, workspaceId, 0, signal),
      fetchGitHubRepositories(request, workspaceId, signal),
    ]);
    if (signal.aborted) return;
    setBoards(boardList.items.filter((board) => !board.archived));
    setConnections(connectionList);
    setUnverified(false);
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
          clearProtectedState(translate.current('repository.repoDenied'));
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

  const startWait = (error: unknown, place: string) => {
    wait.start(retryAfterSeconds(error) ?? 30);
    setLimitedAt(place);
  };

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (locked || mutation.current) return;
    setFormError(null);
    setFieldError(null);
    if (!REPOSITORY_PATTERN.test(repository.trim())) {
      setFieldError(t('repository.repoFormat'));
      return;
    }
    if (!boardId) {
      setFormError(t('repository.selectBoard'));
      return;
    }
    const controller = new AbortController();
    mutation.current = controller;
    setFormOpen(true);
    setNotice(null);
    setSubmitting(true);
    try {
      const created = await registerGitHubRepository(request, workspaceId, { repository: repository.trim(), boardId }, controller.signal);
      if (controller.signal.aborted) return;
      secretTrigger.current = connectButton.current;
      setSecretView({
        repository: created.repository,
        secret: created.webhookSecret,
        previousValidUntil: null,
        rotated: false,
      });
      setRepository('');
      setBoardId('');
      setConnections((current) => [...current, created.repository]);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      if (isRateLimited(error)) {
        startWait(error, 'form');
        return;
      }
      setFormError(messageFor(error, t));
      setFieldError(fieldErrorFor(error));
    } finally {
      if (mutation.current === controller) {
        mutation.current = null;
        setSubmitting(false);
      }
    }
  };

  /** One change at a time per page; a result that arrives after leaving the workspace is dropped. */
  const runOn = async (id: string, action: RowAction, work: (signal: AbortSignal) => Promise<void>) => {
    if (locked || mutation.current) return;
    const controller = new AbortController();
    mutation.current = controller;
    setRunning({ id, action });
    setCheck(null);
    setCardError(null);
    setNotice(null);
    try {
      await work(controller.signal);
    } catch (error) {
      if (controller.signal.aborted) return;
      if (hasProblemCode(error, 'WORKSPACE_OWNER_REQUIRED')) {
        setCardError({ id, message: t('repository.ownerOnly') });
      } else if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
      } else if (isRateLimited(error)) {
        startWait(error, id);
      } else {
        setCardError({ id, message: messageFor(error, t) });
      }
    } finally {
      if (mutation.current === controller) {
        mutation.current = null;
        setRunning(null);
        setConfirming(null);
      }
    }
  };

  const rotate = (connection: GitHubRepositoryConnection, trigger: HTMLButtonElement | null) =>
    runOn(connection.id, 'rotate', async (signal) => {
      const rotated = await rotateGitHubRepositorySecret(request, workspaceId, connection.id, signal);
      if (signal.aborted) return;
      secretTrigger.current = trigger;
      setSecretView({
        repository: rotated.repository,
        secret: rotated.webhookSecret,
        previousValidUntil: rotated.previousSecretValidUntil,
        rotated: true,
      });
      setConnections((current) => current.map((item) =>
        item.id === rotated.repository.id ? rotated.repository : item));
    });

  const test = (connection: GitHubRepositoryConnection) =>
    runOn(connection.id, 'test', async (signal) => {
      const result = await testGitHubRepository(request, workspaceId, connection.id, signal);
      if (!signal.aborted) setCheck(result);
    });

  /** The disconnect may have been applied: show what the server has now, or say that it could not be read. */
  const reloadUncertain = async (signal: AbortSignal) => {
    let reloaded = false;
    try {
      const list = await fetchGitHubRepositories(request, workspaceId, signal);
      if (signal.aborted) return;
      setConnections(list);
      reloaded = true;
    } catch (error) {
      if (signal.aborted) return;
      if (isForbidden(error)) throw error;
      if (isRateLimited(error)) startWait(error, 'list');
    }
    setUnverified(!reloaded);
    setNotice(reloaded ? { tone: 'warning', text: t('repository.disconnectUnknown') } : null);
    listHeading.current?.focus();
  };

  const disconnect = (connection: GitHubRepositoryConnection) =>
    runOn(connection.id, 'disconnect', async (signal) => {
      let outcome: 'repository.disconnected' | 'repository.alreadyGone' = 'repository.disconnected';
      try {
        await disconnectGitHubRepository(request, workspaceId, connection.id, signal);
      } catch (error) {
        if (signal.aborted) return;
        if (hasProblemCode(error, 'REPOSITORY_NOT_FOUND')) {
          outcome = 'repository.alreadyGone';
        } else if (error instanceof ApiError && error.uncertain) {
          await reloadUncertain(signal);
          return;
        } else {
          throw error;
        }
      }
      if (signal.aborted) return;
      setConnections((current) => current.filter((item) => item.id !== connection.id));
      setNotice({ tone: 'success', text: t(outcome, { name: connection.repository }) });
      listHeading.current?.focus();
    });

  return (
    <SettingsPage
      section="repositories"
      title={t('repository.repoTitle')}
      description={t('repository.repoDesc')}
      action={accessDenied ? <Link className={linkClass} to="/workspaces">{t('workspaceSettings.back')}</Link> : <Link className={linkClass} to={`/boards?workspace=${encodeURIComponent(workspaceId)}`}>{t('repository.back')}</Link>}
    >
      <div className="space-y-5">
        <div className="flex min-w-0 flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm">
          <div className="flex min-w-0 flex-wrap items-center gap-2">
            <span className="font-semibold text-[var(--df-ink-muted)]">Workspace</span>
            <span className="min-w-0 break-all font-bold text-[var(--df-ink)]">{activeWorkspace?.name ?? workspaceId}</span>
            {activeWorkspace && <RoleBadge role={activeWorkspace.role} />}
          </div>
          {!loading && !loadError && (
            <span className="inline-flex items-center rounded-md bg-[var(--df-surface-subtle)] px-2.5 py-1 text-xs font-medium text-[var(--df-ink-muted)]">
              {connections.length} {t('repository.connections')}
            </span>
          )}
        </div>

        {loading && (
          <div role="status" className="flex items-center gap-2 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
            <LoadingSpinner className="size-4 text-indigo-600" />
            {t('repository.loading')}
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

        {!loading && !loadError && activeWorkspace && !canManage && (
          <FormAlert tone="warning">{t('repository.repoManager')}</FormAlert>
        )}

        {!loading && !loadError && canManage && (
          <Panel
            id="repository-register-heading"
            icon={<GitBranchIcon />}
            title={t('repository.register')}
            description={t('repository.listHint')}
            aside={connections.length > 0 && (
              <button
                type="button"
                aria-expanded={showForm}
                aria-controls="repository-form"
                onClick={() => setFormOpen(!showForm)}
                className={clsx(showForm ? secondaryButtonClass : primaryButtonClass, 'max-sm:w-full')}
              >
                {!showForm && <PlusIcon className="size-4" />}
                {showForm ? t('repository.hideForm') : t('repository.add')}
              </button>
            )}
          >
            <div id="repository-form" hidden={!showForm}>
            <form className="grid items-start gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto]" onSubmit={(event) => void submit(event)}>
              <label className="block min-w-0 text-sm font-semibold text-[var(--df-ink)]">
                Repository (owner/name)
                <input
                  value={repository}
                  onChange={(event) => setRepository(event.target.value)}
                  placeholder="devflow/app"
                  autoComplete="off"
                  aria-invalid={fieldError ? true : undefined}
                  aria-describedby={fieldError ? 'repository-field-error' : undefined}
                  spellCheck={false}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 font-mono text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm"
                />
                {fieldError && <span id="repository-field-error" className="mt-1 block text-xs font-medium text-rose-700 dark:text-rose-300">{fieldError}</span>}
              </label>
              <label className="block min-w-0 text-sm font-semibold text-[var(--df-ink)]">
                Board
                <select
                  value={boardId}
                  onChange={(event) => setBoardId(event.target.value)}
                  className="mt-1 min-h-11 w-full rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] px-3 py-2 text-base focus-visible:outline-2 focus-visible:outline-indigo-500 sm:text-sm"
                >
                  <option value="">{t('repository.board')}</option>
                  {boards.map((board) => (
                    <option key={board.id} value={board.id}>{board.name}</option>
                  ))}
                </select>
              </label>
              <button
                ref={connectButton}
                type="submit"
                disabled={locked || boards.length === 0}
                className={clsx(primaryButtonClass, 'lg:mt-6')}
              >
                {submitting ? t('repository.creating') : t('repository.connect')}
              </button>
            </form>
            {boards.length === 0 && (
              <p className="mt-2 text-xs text-amber-800 dark:text-amber-300">{t('repository.noBoard')}</p>
            )}
            {formError && (
              <FormAlert tone="error" className="mt-3">{formError}</FormAlert>
            )}
            {wait.active && limitedAt === 'form' && <RateLimitNotice remaining={wait.remaining} />}
            </div>
          </Panel>
        )}

        {canManage && !loading && !loadError && secretView && (
          <SecretPanel
            view={secretView}
            onDismiss={() => setSecretView(null)}
          />
        )}

        {!loading && !loadError && (
          <section aria-labelledby="repository-list-heading" className="space-y-3">
            <h2 id="repository-list-heading" ref={listHeading} tabIndex={-1} className="scroll-mt-32 text-base font-bold outline-none sm:scroll-mt-24">{t('repository.list')}</h2>
            {notice && <FormAlert tone={notice.tone}>{notice.text}</FormAlert>}
            {unverified && (
              <>
                <FormAlert tone="warning">{t('repository.disconnectUnverified')}</FormAlert>
                <button type="button" disabled={locked} onClick={() => void runOn('list', 'reload', reloadUncertain)} className={cardButtonClass}>
                  {t('repository.retry')}
                </button>
              </>
            )}
            {wait.active && limitedAt === 'list' && <RateLimitNotice remaining={wait.remaining} />}
            {connections.length === 0 ? (
              <p className="rounded-xl border border-dashed border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
                {t('repository.empty')}
              </p>
            ) : (
              connections.map((connection) => (
                <ConnectionCard
                  key={connection.id}
                  connection={connection}
                  boardName={boards.find((board) => board.id === connection.boardId)?.name}
                  locked={locked}
                  canManage={canManage}
                  isOwner={isOwner}
                  busy={running?.id === connection.id ? running.action : null}
                  confirming={confirming?.id === connection.id ? confirming.action : null}
                  check={check?.repositoryId === connection.id ? check : null}
                  error={cardError?.id === connection.id ? cardError.message : null}
                  waitRemaining={wait.active && limitedAt === connection.id ? wait.remaining : 0}
                  onAsk={(action) => { setCardError(null); setConfirming({ id: connection.id, action }); }}
                  onCancel={() => setConfirming(null)}
                  onRotate={(trigger) => void rotate(connection, trigger)}
                  onTest={() => { setConfirming(null); void test(connection); }}
                  onDisconnect={() => void disconnect(connection)}
                />
              ))
            )}
          </section>
        )}

        {formError && !canManage && (
          <FormAlert tone="error">{formError}</FormAlert>
        )}
      </div>
    </SettingsPage>
  );
}
