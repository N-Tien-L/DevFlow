import { useCallback, useEffect, useRef, useState } from 'react';
import type { FormEvent } from 'react';
import { Link, useParams } from 'react-router-dom';
import clsx from 'clsx';
import { useAuth } from '../auth/AuthProvider';
import { ApiError, type BoardSummary, type WorkspaceSummary } from '../types/board';
import type { GitHubRepositoryConnection } from '../types/gitci';
import { listBoards, listWorkspaces } from '../api/boardApi';
import {
  fetchGitHubRepositories,
  registerGitHubRepository,
  rotateGitHubRepositorySecret,
} from '../api/gitciApi';
import { hasProblemCode } from '../api/problemDetail';
import { SettingsPage } from '../components/account/SettingsPage';
import { FormAlert, linkClass } from '../components/auth/FormControls';
import { Badge, LoadingSpinner, RoleBadge, type BadgeTone } from '../components/common/UiPrimitives';
import { formatRelativeTime } from '../utils/formatRelativeTime';

const MANAGER_ROLES = new Set(['OWNER', 'ADMIN']);
const REPOSITORY_PATTERN = /^[A-Za-z0-9](?:[A-Za-z0-9-]{0,37}[A-Za-z0-9])?\/[A-Za-z0-9._-]{1,100}$/;

interface SecretView {
  repository: GitHubRepositoryConnection;
  secret: string;
  previousValidUntil: string | null;
  rotated: boolean;
}

const STATUS_META: Record<string, { label: string; tone: BadgeTone }> = {
  PENDING: { label: 'Chờ ping', tone: 'warning' },
  VERIFIED: { label: 'Đã xác minh', tone: 'success' },
  DEGRADED: { label: 'Có lỗi gần đây', tone: 'danger' },
  VERIFIED_LEGACY: { label: 'Đã xác minh (cấu hình cũ)', tone: 'info' },
};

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

  return (
    <section
      aria-label="Webhook secret một lần"
      className="rounded-xl border border-amber-200 bg-amber-50/80 p-4 sm:p-5 dark:border-amber-500/30 dark:bg-amber-500/10"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 tabIndex={-1} ref={heading} className="text-base font-bold text-amber-950 dark:text-amber-100">
            {view.rotated ? 'Secret mới đã được tạo' : 'Webhook secret (chỉ hiển thị một lần)'}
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

      {view.rotated && view.previousValidUntil && (
        <p className="mt-3 rounded-lg border border-amber-300 bg-[var(--df-surface)] px-3 py-2 text-xs text-amber-900 dark:border-amber-500/40 dark:text-amber-100">
          Secret cũ vẫn được chấp nhận đến <strong>{new Date(view.previousValidUntil).toLocaleString('vi-VN')}</strong>.
          Hãy cập nhật secret trong GitHub trước mốc này.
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

function ConnectionCard({ connection, boardName, canManage, busy, locked, onRotate }: {
  connection: GitHubRepositoryConnection;
  boardName?: string;
  locked: boolean;
  canManage: boolean;
  busy: boolean;
  onRotate(trigger: HTMLButtonElement): void;
}) {
  const meta = STATUS_META[connection.status] ?? STATUS_META.PENDING;
  return (
    <article className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="break-all font-mono text-sm font-bold text-[var(--df-ink)]">{connection.repository}</h3>
          <p className="mt-1 [overflow-wrap:anywhere] text-xs text-[var(--df-ink-muted)]">
            Board {boardName ?? connection.boardId ?? '—'} · {connection.managedSecret ? 'Secret do DevFlow quản lý' : 'Secret cấu hình triển khai'}
          </p>
        </div>
        <Badge tone={meta.tone}>{meta.label}</Badge>
      </div>

      <dl className="mt-3 grid grid-cols-2 gap-3 border-y border-[var(--df-border)] py-3 text-xs lg:grid-cols-[1fr_1fr_2fr]">
        <div>
          <dt className="text-slate-500">Lần gửi gần nhất</dt>
          <dd className="font-semibold text-slate-800">
            {connection.lastDeliveryAt ? formatRelativeTime(connection.lastDeliveryAt) : 'Chưa có'}
          </dd>
        </div>
        <div>
          <dt className="text-slate-500">Lỗi xác thực 24 giờ</dt>
          <dd className={clsx('font-semibold', connection.recentFailureCount > 0 ? 'text-rose-700 dark:text-rose-300' : 'text-[var(--df-ink)]')}>
            {connection.recentFailureCount}
          </dd>
        </div>
        <div className="col-span-2 lg:col-span-1">
          <dt className="text-slate-500">Callback URL</dt>
          <dd className="select-all break-all font-mono text-xs text-[var(--df-ink-secondary)]" title={connection.callbackUrl ?? undefined}>
            {connection.callbackUrl ?? 'Chưa cấu hình public base URL'}
          </dd>
        </div>
      </dl>

      <div className="mt-3 flex flex-wrap items-center gap-2">
        {connection.callbackUrl && (
          <CopyButton value={connection.callbackUrl} label="Sao chép URL" />
        )}
        {canManage && connection.managedSecret && (
          <button
            type="button"
            onClick={(event) => onRotate(event.currentTarget)}
            disabled={locked}
            className="min-h-9 rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 dark:border-indigo-500/40 dark:bg-indigo-500/10 dark:text-indigo-300 dark:hover:bg-indigo-500/20 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {busy ? 'Đang xoay…' : 'Xoay secret'}
          </button>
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
  const { sessionGeneration } = useAuth();
  // Secrets and pending writes belong exclusively to the current session and workspace.
  return <WorkspaceRepositories key={JSON.stringify([sessionGeneration, workspaceId])} workspaceId={workspaceId} />;
}

function WorkspaceRepositories({ workspaceId }: { workspaceId: string }) {
  const { ready, request } = useAuth();
  const [workspaces, setWorkspaces] = useState<WorkspaceSummary[]>([]);
  const [boards, setBoards] = useState<BoardSummary[]>([]);
  const [connections, setConnections] = useState<GitHubRepositoryConnection[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadError, setLoadError] = useState<string | null>(null);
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

  const load = useCallback(async (signal: AbortSignal) => {
    if (!workspaceId) return;
    const [boardList, connectionList] = await Promise.all([
      listBoards(request, workspaceId),
      fetchGitHubRepositories(request, workspaceId, signal),
    ]);
    if (signal.aborted) return;
    setBoards(boardList.items.filter((board) => !board.archived));
    setConnections(connectionList);
  }, [request, workspaceId]);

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
        await load(controller.signal);
      } catch (error) {
        if (!controller.signal.aborted) setLoadError(messageFor(error));
      } finally {
        if (!controller.signal.aborted) setLoading(false);
      }
    })();
    return () => controller.abort();
  }, [ready, request, load]);

  const submit = async (event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (locked || mutation.current) return;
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
        rotated: false,
      });
      setRepository('');
      setBoardId('');
      setConnections((current) => [...current, created.repository]);
    } catch (error) {
      if (controller.signal.aborted) return;
      setFormError(messageFor(error));
      setFieldError(fieldErrorFor(error));
    } finally {
      mutation.current = null;
      setSubmitting(false);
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
      setFormError(messageFor(error));
    } finally {
      mutation.current = null;
      setRotatingId(null);
    }
  };

  return (
    <SettingsPage
      title="Kết nối GitHub repository"
      description="Đăng ký repository, thiết lập webhook trên GitHub và theo dõi trạng thái gửi sự kiện."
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
          <FormAlert tone="warning">Chỉ OWNER hoặc ADMIN của workspace mới có thể đăng ký hoặc xoay secret webhook.</FormAlert>
        )}

        {!loading && !loadError && canManage && (
          <section className="min-w-0 rounded-xl border border-[var(--df-border)] bg-[var(--df-surface)] p-4 sm:p-5">
            <h2 className="text-base font-bold">Đăng ký repository</h2>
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
            {formError && (
              <FormAlert tone="error" className="mt-3">{formError}</FormAlert>
            )}
          </section>
        )}

        {secretView && (
          <SecretPanel
            view={secretView}
            onDismiss={() => setSecretView(null)}
          />
        )}

        {!loading && !loadError && (
          <section aria-labelledby="repository-list-heading" className="space-y-3">
            <h2 id="repository-list-heading" className="text-base font-bold">Danh sách kết nối</h2>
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
