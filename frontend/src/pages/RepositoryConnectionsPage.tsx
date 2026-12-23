import { useI18n } from '../i18n/I18nProvider';
import { WorkspaceListContext, useWorkspaceDenied } from '../components/layout/workspaceList';
import { useContext, useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { ApiError, type BoardSummary, type WorkspaceSummary } from '../types/board';
import type { GitHubRepositoryConnection } from '../types/gitci';
import { listBoards } from '../api/boardApi';
import {
  fetchGitHubRepositories,
  registerGitHubRepository,
  rotateGitHubRepositorySecret,
} from '../api/gitciApi';
import { hasProblemCode } from '../api/problemDetail';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, linkClass } from '../components/auth/FormControls';
import { Badge, LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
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
        className="min-h-9 rounded-lg border border-[var(--df-border)] px-2.5 py-1 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] focus-visible:outline-2 focus-visible:outline-indigo-500"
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

function ConnectionCard({ connection, boardName, canManage, busy, locked, onRotate }: {
  connection: GitHubRepositoryConnection;
  boardName?: string;
  locked: boolean;
  canManage: boolean;
  busy: boolean;
  onRotate(trigger: HTMLButtonElement): void;
}) {
  const { locale, t } = useI18n();
  const meta = Object.hasOwn(STATUS_META, connection.status) ? STATUS_META[connection.status as keyof typeof STATUS_META] : STATUS_META.PENDING;
  return (
    <article className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="break-all font-mono text-sm font-bold text-[var(--df-ink)]">{connection.repository}</h3>
          <p className="mt-1 [overflow-wrap:anywhere] text-xs text-[var(--df-ink-muted)]">
            Board {boardName ?? connection.boardId ?? '—'} · {connection.managedSecret ? t('repository.managed') : t('repository.external')}
          </p>
        </div>
        <Badge tone={meta.tone}>{t(meta.label)}</Badge>
      </div>

      <dl className="mt-3 grid grid-cols-2 gap-3 border-y border-[var(--df-border)] py-3 text-xs lg:grid-cols-[1fr_1fr_2fr]">
        <div>
          <dt className="text-[var(--df-ink-muted)]">{t('repository.lastDelivery')}</dt>
          <dd className="font-semibold text-[var(--df-ink)]">
            {connection.lastDeliveryAt ? formatRelativeTime(connection.lastDeliveryAt, undefined, locale) : t('repository.none')}
          </dd>
        </div>
        <div>
          <dt className="text-[var(--df-ink-muted)]">{t('repository.authFailures')}</dt>
          <dd className={clsx('font-semibold', connection.recentFailureCount > 0 ? 'text-rose-700 dark:text-rose-300' : 'text-[var(--df-ink)]')}>
            {connection.recentFailureCount}
          </dd>
        </div>
        <div className="col-span-2 lg:col-span-1">
          <dt className="text-[var(--df-ink-muted)]">Callback URL</dt>
          <dd className="select-all break-all font-mono text-xs text-[var(--df-ink-secondary)]" title={connection.callbackUrl ?? undefined}>
            {connection.callbackUrl ?? t('repository.noBase')}
          </dd>
        </div>
      </dl>

      <div className="mt-3 flex flex-wrap items-center gap-2">
        {connection.callbackUrl && (
          <CopyButton value={connection.callbackUrl} label={t('repository.copyUrl')} />
        )}
        {canManage && connection.managedSecret && (
          <button
            type="button"
            onClick={(event) => onRotate(event.currentTarget)}
            disabled={locked}
            className="min-h-9 rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {busy ? t('repository.rotating') : t('repository.rotate')}
          </button>
        )}
        <a
          href={connection.repositoryUrl}
          target="_blank"
          rel="noreferrer noopener"
          className={`${linkClass} inline-flex min-h-9 items-center text-xs`}
        >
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
  const [rotatingId, setRotatingId] = useState<string | null>(null);

  const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId) ?? null;
  const canManage = Boolean(activeWorkspace && MANAGER_ROLES.has(activeWorkspace.role));

  const mutation = useRef<AbortController | null>(null);
  const secretTrigger = useRef<HTMLButtonElement | null>(null);
  const connectButton = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!secretView && secretTrigger.current) {
      secretTrigger.current.focus();
      secretTrigger.current = null;
    }
  }, [secretView]);
  const locked = submitting || rotatingId !== null || secretView !== null;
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
    setRotatingId(null);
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
      setFormError(messageFor(error, t));
      setFieldError(fieldErrorFor(error));
    } finally {
      if (mutation.current === controller) {
        mutation.current = null;
        setSubmitting(false);
      }
    }
  };

  const rotate = async (connection: GitHubRepositoryConnection, trigger: HTMLButtonElement) => {
    if (locked || mutation.current) return;
    const controller = new AbortController();
    mutation.current = controller;
    setRotatingId(connection.id);
    setFormError(null);
    try {
      const rotated = await rotateGitHubRepositorySecret(request, workspaceId, connection.id, controller.signal);
      if (controller.signal.aborted) return;
      secretTrigger.current = trigger;
      setSecretView({
        repository: rotated.repository,
        secret: rotated.webhookSecret,
        previousValidUntil: rotated.previousSecretValidUntil,
        rotated: true,
      });
      setConnections((current) => current.map((item) =>
        item.id === rotated.repository.id ? rotated.repository : item));
    } catch (error) {
      if (controller.signal.aborted) return;
      if (isForbidden(error)) {
        clearProtectedState(messageFor(error, t));
        return;
      }
      setFormError(messageFor(error, t));
    } finally {
      if (mutation.current === controller) {
        mutation.current = null;
        setRotatingId(null);
      }
    }
  };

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
          <section className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5">
            <h2 className="text-base font-bold text-[var(--df-ink)]">{t('repository.register')}</h2>
            <form className="mt-3 grid items-start gap-3 sm:grid-cols-2 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto]" onSubmit={(event) => void submit(event)}>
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
                className="min-h-11 rounded-lg lg:mt-6 bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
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
          </section>
        )}

        {canManage && !loading && !loadError && secretView && (
          <SecretPanel
            view={secretView}
            onDismiss={() => setSecretView(null)}
          />
        )}

        {!loading && !loadError && (
          <section aria-labelledby="repository-list-heading" className="space-y-3">
            <h2 id="repository-list-heading" className="text-base font-bold">{t('repository.list')}</h2>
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
                  busy={rotatingId === connection.id}
                  onRotate={(trigger) => void rotate(connection, trigger)}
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
