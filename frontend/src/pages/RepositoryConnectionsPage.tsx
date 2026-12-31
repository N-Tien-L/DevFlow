import { useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import { useAuth } from '../auth/AuthProvider';
import type { ApiRequest } from '../api/boardApi';
import { ApiError, type BoardSummary, type WorkspaceSummary } from '../types/board';
import { listBoards, listWorkspaces } from '../api/boardApi';
import {
  registerGitHubRepository,
  rotateGitHubRepositorySecret,
} from '../api/gitciApi';
import { hasProblemCode } from '../api/problemDetail';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, linkClass, SecondaryButton } from '../components/auth/FormControls';
import { Badge, LoadingSpinner, RoleBadge } from '../components/common/UiPrimitives';
import { DraftPrSettings } from '../components/repositories/DraftPrSettings';
import { GitHubAppConnection } from '../components/repositories/GitHubAppConnection';
import {
  RepositoryHealth,
  connectionStatusMeta,
} from '../components/repositories/RepositoryHealth';
import {
  useGitHubAppConnection,
  type RepositoryConnection,
} from '../hooks/useGitHubAppConnection';

const MANAGER_ROLES = new Set(['OWNER', 'ADMIN']);
const REPOSITORY_PATTERN = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

interface SecretView {
  repository: Pick<RepositoryConnection, 'repository' | 'callbackUrl'>;
  secret: string;
  previousValidUntil: string | null;
  kind: 'created' | 'rotated' | 'rollback';
}

function messageFor(error: unknown): string {
  if (hasProblemCode(error, 'WORKSPACE_ADMIN_REQUIRED')) {
    return 'Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý kết nối GitHub.';
  }
  if (error instanceof ApiError) {
    return error.problem?.detail || error.problem?.title || error.message;
  }
  return error instanceof Error ? error.message : 'Yêu cầu không thành công.';
}

function fieldErrorFor(error: unknown): string | null {
  if (!(error instanceof ApiError)) return null;
  return error.problem?.errors?.repository ?? null;
}

function CopyButton({ value, label }: { value: string; label: string }) {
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
        {status === 'copied' ? 'Đã sao chép' : label}
      </button>
      {status === 'failed' && (
        <p role="alert" className="mt-1 text-xs text-rose-700 dark:text-rose-300">
          Không sao chép được. Hãy chọn và sao chép thủ công.
        </p>
      )}
    </div>
  );
}

function SecretPanel({ view, onDismiss }: { view: SecretView; onDismiss(): void }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);

  const title = view.kind === 'rotated'
    ? 'Secret mới đã được tạo'
    : view.kind === 'rollback'
      ? 'Webhook thủ công đã được tạo'
      : 'Webhook secret (chỉ hiển thị một lần)';

  return (
    <section
      aria-label="Webhook secret một lần"
      className="rounded-xl border border-amber-200 bg-amber-50/80 p-4 sm:p-5 dark:border-amber-500/30 dark:bg-amber-500/10"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 tabIndex={-1} ref={heading} className="text-base font-bold text-amber-950 dark:text-amber-100">
            {title}
          </h2>
          <p className="mt-1 text-sm text-amber-900 dark:text-amber-200">
            Sao chép secret và dán vào GitHub cho <strong className="break-all">{view.repository.repository}</strong>. Rời trang này hoặc tải lại sẽ không xem lại được.
          </p>
        </div>
        <button
          type="button"
          onClick={onDismiss}
          className="rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-1.5 text-xs font-semibold text-amber-900 hover:bg-[var(--df-surface-subtle)] dark:border-amber-500/40 dark:text-amber-100 focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
        >
          Đã lưu, ẩn secret
        </button>
      </div>

      <div className="mt-3 grid gap-3 lg:grid-cols-2">
        <div className="rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">Secret</p>
          <code className="mt-1 mb-2 block select-all break-all font-mono text-xs text-[var(--df-ink)]">{view.secret}</code>
          <CopyButton value={view.secret} label="Sao chép secret" />
        </div>
        <div className="rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">Payload URL</p>
          <code className="mt-1 mb-2 block select-all break-all font-mono text-xs text-[var(--df-ink)]">
            {view.repository.callbackUrl ?? 'Chưa có callback URL công khai'}
          </code>
          {view.repository.callbackUrl && (
            <CopyButton value={view.repository.callbackUrl} label="Sao chép URL" />
          )}
        </div>
      </div>

      {view.previousValidUntil && (
        <p className="mt-3 rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-2 text-xs text-amber-900 dark:border-amber-500/40 dark:text-amber-100">
          Secret cũ vẫn được chấp nhận đến <strong>{new Date(view.previousValidUntil).toLocaleString('vi-VN')}</strong>.
          Hãy cập nhật secret trong GitHub trước mốc này.
        </p>
      )}

      {view.kind === 'rollback' && (
        <p className="mt-3 rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-2 text-xs text-amber-900 dark:border-amber-500/40 dark:text-amber-100">
          DevFlow đã tắt webhook App. Hãy dùng secret mới để xác minh webhook thủ công.
        </p>
      )}

      <div className="mt-3 rounded-lg border border-[var(--df-border)] bg-[var(--df-surface)] p-3 text-sm leading-6 text-[var(--df-ink-secondary)]">
        <p className="font-semibold text-slate-900">Thiết lập trên GitHub</p>
        <ol className="mt-1 list-decimal space-y-0.5 pl-4">
          <li>Mở repository → Settings → Webhooks → Add webhook.</li>
          <li>Dán Payload URL ở trên và chọn Content type <code className="font-mono">application/json</code>.</li>
          <li>Dán Secret, chọn <em>Just the push event</em> hoặc chọn thêm pull request và workflow run.</li>
          <li>Sau khi lưu, GitHub gửi một <code className="font-mono">ping</code> để xác minh kết nối.</li>
        </ol>
      </div>
    </section>
  );
}

function ConnectionCard({
  connection,
  boardName,
  canManage,
  busy,
  locked,
  appRetryAfter,
  request,
  workspaceId,
  onRotate,
  onUpgrade,
  onRollback,
}: {
  connection: RepositoryConnection;
  boardName?: string;
  locked: boolean;
  appRetryAfter: number | null;
  canManage: boolean;
  busy: boolean;
  request: ApiRequest;
  workspaceId: string;
  onRotate(trigger: HTMLButtonElement): void;
  onUpgrade(connection: RepositoryConnection): void;
  onRollback(focusTarget: HTMLElement | null): Promise<boolean>;
}) {
  const meta = connectionStatusMeta(connection);
  const app = connection.connectionMode === 'APP';
  const heading = useRef<HTMLHeadingElement>(null);
  const rollbackButton = useRef<HTMLButtonElement>(null);
  const confirmButton = useRef<HTMLButtonElement>(null);
  const [confirmRollback, setConfirmRollback] = useState(false);

  useEffect(() => {
    if (confirmRollback) confirmButton.current?.focus();
  }, [confirmRollback]);

  function cancelRollback() {
    setConfirmRollback(false);
    requestAnimationFrame(() => rollbackButton.current?.focus());
  }

  return (
    <article className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 tabIndex={-1} ref={heading} className="break-all font-mono text-sm font-bold text-[var(--df-ink)]">{connection.repository}</h3>
          <p className="mt-1 [overflow-wrap:anywhere] text-xs text-[var(--df-ink-muted)]">
            Board {boardName ?? connection.boardId ?? '—'} · {app
              ? 'GitHub App'
              : connection.managedSecret ? 'Secret do DevFlow quản lý' : 'Secret cấu hình triển khai'}
          </p>
        </div>
        {!app && <Badge tone={meta.tone}>{meta.label}</Badge>}
      </div>

      <RepositoryHealth connection={connection} />

      {app && (
        <DraftPrSettings
          key={connection.appAccess}
          locked={locked}
          request={request}
          workspaceId={workspaceId}
          repositoryId={connection.id}
          canManage={canManage}
        />
      )}

      <div className="mt-3 flex flex-wrap items-center gap-2">
        {connection.callbackUrl && (
          <CopyButton value={connection.callbackUrl} label="Sao chép URL" />
        )}
        {canManage && !app && connection.managedSecret && (
          <button
            type="button"
            onClick={(event) => onRotate(event.currentTarget)}
            disabled={locked}
            className="min-h-9 rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {busy ? 'Đang xoay…' : 'Xoay secret'}
          </button>
        )}
        {canManage && !app && !connection.removalPending && (
          <button
            type="button"
            onClick={() => onUpgrade(connection)}
            disabled={locked}
            className="min-h-9 rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            Nâng cấp lên GitHub App
          </button>
        )}
        {canManage && app && (
          confirmRollback ? (
            <div role="group" aria-label="Xác nhận chuyển về webhook thủ công" className="flex flex-wrap items-center gap-2">
              <button
                type="button"
                ref={confirmButton}
                onClick={() => {
                  void onRollback(heading.current).then((rolledBack) => {
                    if (rolledBack) setConfirmRollback(false);
                  });
                }}
                disabled={locked || appRetryAfter !== null}
                className="min-h-9 rounded-lg border border-rose-300 bg-rose-50 px-2.5 py-1 text-xs font-semibold text-rose-800 hover:bg-rose-100 disabled:opacity-60 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
              >
                {busy ? 'Đang chuyển…' : 'Xác nhận chuyển về thủ công'}
              </button>
              <button
                type="button"
                onClick={cancelRollback}
                disabled={busy}
                className="min-h-9 rounded-lg border border-[var(--df-border)] px-2.5 py-1 text-xs font-semibold text-[var(--df-ink)] hover:bg-[var(--df-surface-subtle)] disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                Hủy
              </button>
            </div>
          ) : (
            <button
              type="button"
              ref={rollbackButton}
              onClick={() => setConfirmRollback(true)}
              disabled={locked}
              className="min-h-9 rounded-lg border border-rose-300 bg-rose-50 px-2.5 py-1 text-xs font-semibold text-rose-800 hover:bg-rose-100 disabled:opacity-60 dark:border-rose-500/40 dark:bg-rose-500/10 dark:text-rose-200 focus:outline-none focus-visible:ring-2 focus-visible:ring-rose-500"
            >
              {busy ? 'Đang chuyển…' : 'Chuyển về webhook thủ công'}
            </button>
          )
        )}
        <a
          href={connection.repositoryUrl}
          target="_blank"
          rel="noreferrer noopener"
          className={`${linkClass} inline-flex min-h-9 items-center text-xs`}
        >
          Mở trên GitHub
        </a>
      </div>
    </article>
  );
}

export default function RepositoryConnectionsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
  const { sessionGeneration, user } = useAuth();
  // Secrets and pending writes belong exclusively to the current session and workspace.
  return <WorkspaceRepositories key={JSON.stringify([sessionGeneration, user?.id, workspaceId])} workspaceId={workspaceId} />;
}

function WorkspaceRepositories({ workspaceId }: { workspaceId: string }) {
  const { ready, request, user } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
  const [repository, setRepository] = useState('');
  const [boardId, setBoardId] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const [formError, setFormError] = useState<string | null>(null);
  const [fieldError, setFieldError] = useState<string | null>(null);
  const [secretView, setSecretView] = useState<SecretView | null>(null);
  const [rotatingId, setRotatingId] = useState<string | null>(null);
  const [upgradeTarget, setUpgradeTarget] = useState<RepositoryConnection | null>(null);
  const [refreshing, setRefreshing] = useState(false);

  const activeWorkspace = workspaces.find((workspace) => workspace.id === workspaceId) ?? null;
  const canManage = Boolean(activeWorkspace && MANAGER_ROLES.has(activeWorkspace.role));

  const app = useGitHubAppConnection({ request, workspaceId, actorId: user?.id ?? '', canManage });
  const { connections, loadConnections, addConnection, applyConnection, rollbackToManual } = app;
  const mutation = useRef<AbortController | null>(null);
  const appSection = useRef<HTMLDivElement>(null);
  const secretTrigger = useRef<HTMLElement | null>(null);
  const connectButton = useRef<HTMLButtonElement>(null);
  useEffect(() => {
    if (!secretView && secretTrigger.current) {
      secretTrigger.current.focus();
      secretTrigger.current = null;
    }
  }, [secretView]);
  const manualLocked = submitting || rotatingId !== null || secretView !== null;
  const locked = manualLocked || refreshing || app.saving || app.rollingBackId !== null;
  useEffect(() => () => mutation.current?.abort(), []);

  useEffect(() => {
    if (!ready) return;
    const controller = new AbortController();
    setLoading(true);
    setLoadError(null);
    (async () => {
      try {
        const list = await listWorkspaces(request);
        if (controller.signal.aborted) return;
        setWorkspaces(list);
        if (!workspaceId) return;
        const [boardList] = await Promise.all([
          listBoards(request, workspaceId, 0, controller.signal),
          loadConnections(controller.signal),
        ]);
        if (!controller.signal.aborted) {
          setBoards(boardList.items.filter((board) => !board.archived && board.workspaceId === workspaceId));
        }
      } catch (error) {
        if (!controller.signal.aborted) setLoadError(messageFor(error));
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    })();
    return () => controller.abort();
  }, [ready, request, workspaceId, loadConnections]);

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (!canManage || locked || mutation.current) return;
    setFormError(null);
    setFieldError(null);
    if (!REPOSITORY_PATTERN.test(repository.trim())) {
      setFieldError('Nhập repository theo dạng owner/name, ví dụ devflow/app.');
      return;
    }
    if (!boardId) {
      setFormError('Chọn một board trong workspace này.');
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
        kind: 'created',
      });
      setRepository('');
      setBoardId('');
      addConnection(created.repository);
    } catch (error) {
      if (controller.signal.aborted) return;
      setFormError(messageFor(error));
      setFieldError(fieldErrorFor(error));
    } finally {
      mutation.current = null;
      setSubmitting(false);
    }
  };

  const rotate = async (connection: RepositoryConnection, trigger: HTMLButtonElement) => {
    if (!canManage || locked || mutation.current || connection.connectionMode !== 'MANUAL' || !connection.managedSecret) return;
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
        kind: 'rotated',
      });
      applyConnection(rotated.repository);
    } catch (error) {
      if (controller.signal.aborted) return;
      setFormError(messageFor(error));
    } finally {
      mutation.current = null;
      setRotatingId(null);
    }
  };

  async function rollback(connection: RepositoryConnection, focusTarget: HTMLElement | null) {
    if (!canManage || locked || mutation.current || connection.connectionMode !== 'APP') return false;
    const manual = await rollbackToManual(connection.id);
    if (!manual) return false;
    secretTrigger.current = focusTarget;
    setSecretView({
      repository: { repository: connection.repository, callbackUrl: manual.callbackUrl },
      secret: manual.webhookSecret,
      previousValidUntil: null,
      kind: 'rollback',
    });
    return true;
  }

  async function refreshConnections() {
    if (!canManage || locked || mutation.current) return;
    const controller = new AbortController();
    mutation.current = controller;
    setRefreshing(true);
    setFormError(null);
    try {
      await loadConnections(controller.signal);
    } catch (error) {
      if (!controller.signal.aborted) setFormError(messageFor(error));
    } finally {
      if (!controller.signal.aborted) {
        mutation.current = null;
        setRefreshing(false);
      }
    }
  }

  return (
    <SettingsPage
      title="Kết nối GitHub repository"
      description="Liên kết repository qua GitHub App hoặc webhook thủ công và theo dõi trạng thái gửi sự kiện."
      action={<Link className={linkClass} to={`/boards?workspace=${encodeURIComponent(workspaceId)}`}>Về board</Link>}
    >
      <div className="space-y-5">
        <div className="flex min-w-0 flex-wrap items-center gap-2 text-sm">
          <span className="font-semibold text-[var(--df-ink-muted)]">Workspace</span>
          <span className="min-w-0 break-all font-bold">{activeWorkspace?.name ?? workspaceId}</span>
          {activeWorkspace && <RoleBadge role={activeWorkspace.role} />}
        </div>

        {loading && (
          <div role="status" className="flex items-center gap-2 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
            <LoadingSpinner className="size-4 text-indigo-600" />
            Đang tải kết nối repository…
          </div>
        )}

        {!loading && loadError && (
          <FormAlert tone="error">{loadError}</FormAlert>
        )}

        {!loading && !loadError && activeWorkspace && !canManage && (
          <FormAlert tone="warning">Chỉ OWNER hoặc ADMIN của workspace mới có thể quản lý kết nối GitHub.</FormAlert>
        )}

        {!loading && !loadError && canManage && (
          <section className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5">
            <h2 className="text-base font-bold">Đăng ký repository bằng webhook thủ công</h2>
            <form className="mt-3 grid items-start gap-3 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)_auto]" onSubmit={(event) => void submit(event)}>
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
                  <option value="">Chọn board</option>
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
                {submitting ? 'Đang tạo…' : 'Kết nối'}
              </button>
            </form>
            {boards.length === 0 && (
              <p className="mt-2 text-xs text-amber-800 dark:text-amber-300">Workspace chưa có board đang hoạt động để gắn kết nối.</p>
            )}
          </section>
        )}

        {!loading && !loadError && canManage && (
          <div ref={appSection} tabIndex={-1} role="group" aria-labelledby="github-app-onboarding-heading">
            <GitHubAppConnection
              controller={app}
              boards={boards}
              canManage={canManage}
              locked={locked}
              upgradeTarget={upgradeTarget}
              onCancelUpgrade={() => setUpgradeTarget(null)}
              onConnectionSaved={() => setUpgradeTarget(null)}
            />
          </div>
        )}

        {formError && <FormAlert tone="error">{formError}</FormAlert>}

        {secretView && (
          <SecretPanel
            view={secretView}
            onDismiss={() => setSecretView(null)}
          />
        )}

        {!loading && !loadError && (
          <section aria-labelledby="repository-list-heading" className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <h2 id="repository-list-heading" className="text-base font-bold">Danh sách kết nối</h2>
              {canManage && (
                <SecondaryButton onClick={() => void refreshConnections()} disabled={locked}>
                  {refreshing ? 'Đang làm mới…' : 'Làm mới trạng thái kết nối'}
                </SecondaryButton>
              )}
            </div>
            {connections.length === 0 ? (
              <p className="rounded-xl border border-dashed border-[var(--df-border)] bg-[var(--df-surface)] p-4 text-sm text-[var(--df-ink-secondary)]">
                Chưa có repository nào được kết nối trong workspace này.
              </p>
            ) : (
              connections.map((connection) => (
                <ConnectionCard
                  key={connection.id}
                  connection={connection}
                  boardName={boards.find((board) => board.id === connection.boardId)?.name}
                  locked={locked}
                  appRetryAfter={app.retryAfterSeconds}
                  canManage={canManage}
                  busy={rotatingId === connection.id || app.rollingBackId === connection.id}
                  request={request}
                  workspaceId={workspaceId}
                  onUpgrade={(target) => {
                    setUpgradeTarget(target);
                    appSection.current?.focus();
                  }}
                  onRollback={(focusTarget) => rollback(connection, focusTarget)}
                  onRotate={(trigger) => void rotate(connection, trigger)}
                />
              ))
            )}
          </section>
        )}

      </div>
    </SettingsPage>
  );
}
