import { useCallback, useEffect, useState } from 'react';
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

function SecretPanel({ view, onDismiss, onCopied }: {
  view: SecretView;
  onDismiss(): void;
  onCopied(): void;
}) {
  const [copied, setCopied] = useState<'secret' | 'url' | null>(null);

  const copy = async (kind: 'secret' | 'url', value: string) => {
    try {
      await navigator.clipboard?.writeText(value);
      setCopied(kind);
      onCopied();
    } catch {
      setCopied(null);
    }
  };

  return (
    <section
      aria-label="Webhook secret một lần"
      className="rounded-2xl border border-amber-200 bg-amber-50/80 p-4 shadow-sm sm:p-5"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="text-sm font-bold text-amber-950">
            {view.rotated ? 'Secret mới đã được tạo' : 'Webhook secret (chỉ hiển thị một lần)'}
          </h2>
          <p className="mt-1 text-xs text-amber-900">
            Sao chép secret và dán vào GitHub ngay. Rời trang này hoặc tải lại sẽ không xem lại được.
          </p>
        </div>
        <button
          type="button"
          onClick={onDismiss}
          className="rounded-lg border border-amber-300 bg-white/70 px-3 py-1.5 text-xs font-semibold text-amber-900 hover:bg-white focus:outline-none focus-visible:ring-2 focus-visible:ring-amber-500"
        >
          Đã lưu, ẩn secret
        </button>
      </div>

      <div className="mt-3 grid gap-3 lg:grid-cols-2">
        <div className="rounded-xl border border-amber-200 bg-white p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">Secret</p>
          <code className="mt-1 block break-all font-mono text-xs text-slate-900">{view.secret}</code>
          <button
            type="button"
            onClick={() => void copy('secret', view.secret)}
            className="mt-2 rounded-lg bg-slate-900 px-3 py-1.5 text-xs font-semibold text-white hover:bg-slate-800 focus:outline-none focus-visible:ring-2 focus-visible:ring-slate-500"
          >
            {copied === 'secret' ? 'Đã sao chép' : 'Sao chép secret'}
          </button>
        </div>
        <div className="rounded-xl border border-amber-200 bg-white p-3">
          <p className="text-[11px] font-semibold uppercase tracking-wide text-slate-500">Payload URL</p>
          <code className="mt-1 block break-all font-mono text-xs text-slate-900">
            {view.repository.callbackUrl ?? 'Chưa có callback URL công khai'}
          </code>
          {view.repository.callbackUrl && (
            <button
              type="button"
              onClick={() => void copy('url', view.repository.callbackUrl as string)}
              className="mt-2 rounded-lg border border-slate-300 px-3 py-1.5 text-xs font-semibold text-slate-700 hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
            >
              {copied === 'url' ? 'Đã sao chép' : 'Sao chép URL'}
            </button>
          )}
        </div>
      </div>

      {view.rotated && view.previousValidUntil && (
        <p className="mt-3 rounded-xl border border-amber-300 bg-white px-3 py-2 text-xs text-amber-900">
          Secret cũ vẫn được chấp nhận đến <strong>{new Date(view.previousValidUntil).toLocaleString('vi-VN')}</strong>.
          Hãy cập nhật secret trong GitHub trước mốc này.
        </p>
      )}

      <div className="mt-3 rounded-xl border border-amber-200 bg-white/80 p-3 text-xs text-slate-700">
        <p className="font-semibold text-slate-900">Thiết lập trên GitHub</p>
        <ol className="mt-1 list-decimal space-y-0.5 pl-4">
          <li>Mở repository → Settings → Webhooks → Add webhook.</li>
          <li>Dán Payload URL ở trên và chọn Content type <code className="font-mono">application/json</code>.</li>
          <li>Dán Secret, chọn <em>Just the push event</em> hoặc chọn thêm pull request và workflow run.</li>
          <li>Lưu; GitHub gửi một <code className="font-mono">ping</code> để xác minh kết nối.</li>
        </ol>
      </div>
    </section>
  );
}

function ConnectionCard({ connection, canManage, busy, onRotate }: {
  connection: GitHubRepositoryConnection;
  canManage: boolean;
  busy: boolean;
  onRotate(): void;
}) {
  const meta = STATUS_META[connection.status] ?? STATUS_META.PENDING;
  return (
    <article className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0">
          <h3 className="truncate font-mono text-sm font-bold text-slate-950">{connection.repository}</h3>
          <p className="mt-0.5 text-xs text-slate-500">
            Board {connection.boardId ?? '—'} · {connection.managedSecret ? 'Secret do DevFlow quản lý' : 'Secret cấu hình triển khai'}
          </p>
        </div>
        <Badge tone={meta.tone}>{meta.label}</Badge>
      </div>

      <dl className="mt-3 grid grid-cols-2 gap-2 text-xs sm:grid-cols-3">
        <div>
          <dt className="text-slate-500">Lần gửi gần nhất</dt>
          <dd className="font-semibold text-slate-800">
            {connection.lastDeliveryAt ? formatRelativeTime(connection.lastDeliveryAt) : 'Chưa có'}
          </dd>
        </div>
        <div>
          <dt className="text-slate-500">Lỗi xác thực 24 giờ</dt>
          <dd className={clsx('font-semibold', connection.recentFailureCount > 0 ? 'text-rose-700' : 'text-slate-800')}>
            {connection.recentFailureCount}
          </dd>
        </div>
        <div>
          <dt className="text-slate-500">Callback URL</dt>
          <dd className="truncate font-mono text-[11px] text-slate-700" title={connection.callbackUrl ?? undefined}>
            {connection.callbackUrl ?? 'Chưa cấu hình public base URL'}
          </dd>
        </div>
      </dl>

      <div className="mt-3 flex flex-wrap items-center gap-2">
        {connection.callbackUrl && (
          <button
            type="button"
            onClick={() => void navigator.clipboard?.writeText(connection.callbackUrl as string)}
            className="rounded-lg border border-slate-300 px-2.5 py-1 text-xs font-semibold text-slate-700 hover:bg-slate-50 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            Sao chép URL
          </button>
        )}
        {canManage && connection.managedSecret && (
          <button
            type="button"
            onClick={onRotate}
            disabled={busy}
            className="rounded-lg border border-indigo-200 bg-indigo-50 px-2.5 py-1 text-xs font-semibold text-indigo-700 hover:bg-indigo-100 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
          >
            {busy ? 'Đang xoay…' : 'Xoay secret'}
          </button>
        )}
        <a
          href={connection.repositoryUrl}
          target="_blank"
          rel="noreferrer noopener"
          className="text-xs font-semibold text-indigo-700 hover:underline"
        >
          Mở trên GitHub
        </a>
      </div>
    </article>
  );
}

export default function RepositoryConnectionsPage() {
  const { workspaceId = '' } = useParams<{ workspaceId: string }>();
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

  // The route reuses this component when switching workspaces; never carry a one-time secret or
  // half-filled form into another workspace's page.
  useEffect(() => {
    setSecretView(null);
    setRepository('');
    setBoardId('');
    setFormError(null);
    setFieldError(null);
    return () => setSecretView(null);
  }, [workspaceId]);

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
    setSubmitting(true);
    try {
      const created = await registerGitHubRepository(request, workspaceId, { repository, boardId });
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
      setFormError(messageFor(error));
      setFieldError(fieldErrorFor(error));
    } finally {
      setSubmitting(false);
    }
  };

  const rotate = async (connection: GitHubRepositoryConnection) => {
    setRotatingId(connection.id);
    setFormError(null);
    try {
      const rotated = await rotateGitHubRepositorySecret(request, workspaceId, connection.id);
      setSecretView({
        repository: rotated.repository,
        secret: rotated.webhookSecret,
        previousValidUntil: rotated.previousSecretValidUntil,
        rotated: true,
      });
      setConnections((current) => current.map((item) =>
        item.id === rotated.repository.id ? rotated.repository : item));
    } catch (error) {
      setFormError(messageFor(error));
    } finally {
      setRotatingId(null);
    }
  };

  return (
    <div className="min-h-screen bg-[#f4f6fa] px-3 py-6 dark:bg-slate-950 sm:px-6 lg:px-8">
      <div className="mx-auto max-w-5xl space-y-5">
        <header className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <p className="text-xs font-semibold uppercase tracking-wide text-indigo-600">Git &amp; CI</p>
            <h1 className="mt-1 font-display text-2xl font-extrabold tracking-tight text-slate-950 dark:text-slate-100">
              Kết nối GitHub repository
            </h1>
            <p className="mt-1 max-w-2xl text-sm text-slate-600 dark:text-slate-300">
              Đăng ký repository, thiết lập webhook thủ công trên GitHub và theo dõi sức khỏe delivery.
              Không cần cài GitHub App ở giai đoạn này.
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
        </div>

        {loading && (
          <div role="status" className="flex items-center gap-2 rounded-2xl border border-slate-200 bg-white p-4 text-sm text-slate-600">
            <LoadingSpinner className="size-4 text-indigo-600" />
            Đang tải kết nối repository…
          </div>
        )}

        {!loading && loadError && (
          <div role="alert" className="rounded-2xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">
            {loadError}
          </div>
        )}

        {!loading && !loadError && activeWorkspace && !canManage && (
          <div role="alert" className="rounded-2xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">
            Chỉ OWNER hoặc ADMIN của workspace mới có thể đăng ký hoặc xoay secret webhook.
          </div>
        )}

        {!loading && !loadError && canManage && (
          <section className="rounded-2xl border border-slate-200 bg-white p-4 shadow-sm sm:p-5">
            <h2 className="text-sm font-bold text-slate-950">Đăng ký repository</h2>
            <form className="mt-3 grid gap-3 sm:grid-cols-[1fr_1fr_auto]" onSubmit={(event) => void submit(event)}>
              <label className="block text-xs font-semibold text-slate-700">
                Repository (owner/name)
                <input
                  value={repository}
                  onChange={(event) => setRepository(event.target.value)}
                  placeholder="devflow/app"
                  autoComplete="off"
                  spellCheck={false}
                  className="mt-1 w-full rounded-xl border border-slate-300 px-3 py-2 font-mono text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                />
                {fieldError && <span className="mt-1 block text-[11px] font-medium text-rose-700">{fieldError}</span>}
              </label>
              <label className="block text-xs font-semibold text-slate-700">
                Board
                <select
                  value={boardId}
                  onChange={(event) => setBoardId(event.target.value)}
                  className="mt-1 w-full rounded-xl border border-slate-300 bg-white px-3 py-2 text-sm text-slate-900 focus:border-indigo-500 focus:outline-none focus:ring-2 focus:ring-indigo-500/20"
                >
                  <option value="">Chọn board</option>
                  {boards.map((board) => (
                    <option key={board.id} value={board.id}>{board.name}</option>
                  ))}
                </select>
              </label>
              <button
                type="submit"
                disabled={submitting}
                className="mt-5 h-10 rounded-xl bg-indigo-600 px-4 text-sm font-semibold text-white hover:bg-indigo-700 disabled:opacity-60 focus:outline-none focus-visible:ring-2 focus-visible:ring-indigo-500"
              >
                {submitting ? 'Đang tạo…' : 'Kết nối'}
              </button>
            </form>
            {boards.length === 0 && (
              <p className="mt-2 text-xs text-amber-800">Workspace chưa có board đang hoạt động để gắn kết nối.</p>
            )}
            {formError && (
              <p role="alert" className="mt-3 rounded-xl border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-800">
                {formError}
              </p>
            )}
          </section>
        )}

        {secretView && (
          <SecretPanel
            view={secretView}
            onDismiss={() => setSecretView(null)}
            onCopied={() => undefined}
          />
        )}

        {!loading && !loadError && (
          <section aria-label="Danh sách kết nối" className="space-y-3">
            {connections.length === 0 ? (
              <p className="rounded-2xl border border-dashed border-slate-300 bg-white p-4 text-sm text-slate-600">
                Chưa có repository nào được kết nối trong workspace này.
              </p>
            ) : (
              connections.map((connection) => (
                <ConnectionCard
                  key={connection.id}
                  connection={connection}
                  canManage={canManage}
                  busy={rotatingId === connection.id}
                  onRotate={() => void rotate(connection)}
                />
              ))
            )}
          </section>
        )}

        {formError && !canManage && (
          <p role="alert" className="rounded-2xl border border-rose-200 bg-rose-50 p-4 text-sm text-rose-800">{formError}</p>
        )}
      </div>
    </div>
  );
}
