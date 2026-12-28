import { useEffect, useMemo, useState } from "react";
import { AlertTriangle, Check, Copy, GitBranch, KeyRound, Shield, X } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import {
  createInitialRepoState,
  isManagerRole,
  listWorkspaceBoards,
  listWorkspaceConnections,
  registerRepository,
  rotateRepositorySecret,
  type BoardRef,
  type RepoRole,
  type RepositoryConnection,
  type SecretHandoff,
} from "./model";

export interface RepositoryConnectionsPanelProps {
  workspaceId?: string;
  role?: RepoRole;
  boards?: BoardRef[];
  onInspectRepoFailures?: (repositoryId: string) => void;
  onChanged?: () => void;
}

function CopyField({ label, value, testId }: { label: string; value: string; testId?: string }) {
  const { t } = useGallery();
  const [copied, setCopied] = useState(false);

  async function copy() {
    try {
      await navigator.clipboard?.writeText(value);
      setCopied(true);
      setTimeout(() => setCopied(false), 1800);
    } catch {
      setCopied(false);
    }
  }

  return (
    <div className="space-y-1">
      <div className="text-xs font-semibold text-muted-foreground">{label}</div>
      <div className="flex flex-wrap items-center gap-2">
        <code
          data-testid={testId}
          className="min-w-0 flex-1 break-all rounded-md border bg-background px-2.5 py-2 font-mono text-xs"
        >
          {value}
        </code>
        <Button type="button" variant="outline" size="sm" onClick={copy}>
          {copied ? <Check data-icon="inline-start" /> : <Copy data-icon="inline-start" />}
          {copied ? t("Đã chép", "Copied") : t("Sao chép", "Copy")}
        </Button>
      </div>
    </div>
  );
}

function SecretPanel({
  view,
  onDismiss,
}: {
  view: SecretHandoff;
  onDismiss: () => void;
}) {
  const { t } = useGallery();
  return (
    <section
      data-testid="b6-secret-panel"
      aria-live="polite"
      className="space-y-3 rounded-xl border border-amber-500/50 bg-amber-500/10 p-4 text-sm"
    >
      <div className="flex flex-wrap items-start justify-between gap-2">
        <div className="space-y-1">
          <div className="flex items-center gap-2 font-semibold">
            <KeyRound size={16} />
            {view.kind === "created"
              ? t("Thông tin webhook (hiển thị một lần)", "Webhook credentials (shown once)")
              : t("Đã xoay secret webhook (hiển thị một lần)", "Webhook secret rotated (shown once)")}
          </div>
          <p className="text-xs text-muted-foreground">
            {view.fullName} ·{" "}
            {t(
              "Secret chỉ hiển thị lần này. Hãy sao chép trước khi đóng.",
              "This secret is shown only once. Copy it before closing.",
            )}
          </p>
        </div>
        <Button type="button" variant="outline" size="sm" onClick={onDismiss} data-testid="b6-secret-dismiss">
          <X data-icon="inline-start" />
          {t("Đã lưu, đóng", "Saved, close")}
        </Button>
      </div>
      <CopyField label={t("Webhook URL", "Webhook URL")} value={view.webhookUrl} testId="b6-secret-url" />
      <CopyField label={t("Webhook secret (hiển thị một lần)", "Webhook secret (shown once)")} value={view.secret} testId="b6-secret-value" />
      <div className="rounded-lg border bg-background/80 p-3 text-xs leading-5">
        <strong>{t("Hướng dẫn cập nhật GitHub:", "GitHub update steps:")}</strong>
        <ol className="mt-1 list-decimal space-y-0.5 pl-4 text-muted-foreground">
          <li>{t("Mở Settings → Webhooks của kho mã trên GitHub.", "Open Settings → Webhooks on GitHub.")}</li>
          <li>{t("Dán Webhook URL và Secret mới ở trên (Content type: application/json).", "Paste the Webhook URL and new Secret above (Content type: application/json).")}</li>
          {view.kind === "rotated" && view.previousSecretValidUntil && (
            <li>
              {t(
                "Secret cũ hết hạn sau 24 giờ kể từ lúc xoay.",
                "The previous secret expires 24 hours after rotation.",
              )}
            </li>
          )}
        </ol>
      </div>
    </section>
  );
}

export function RepositoryConnectionsPanel({
  workspaceId = "devflow",
  role = "OWNER",
  boards: externalBoards,
  onInspectRepoFailures,
  onChanged,
}: RepositoryConnectionsPanelProps) {
  const { t } = useGallery();
  const initial = useMemo(() => createInitialRepoState(), []);
  const [connections, setConnections] = useState<RepositoryConnection[]>(initial.connections);
  const boards = externalBoards ?? initial.boards;

  const canManage = isManagerRole(role);
  const workspaceBoards = useMemo(
    () => listWorkspaceBoards(boards, workspaceId),
    [boards, workspaceId],
  );
  const visibleConnections = useMemo(
    () => listWorkspaceConnections(connections, workspaceId),
    [connections, workspaceId],
  );

  const [selectedBoardId, setSelectedBoardId] = useState<string>(workspaceBoards[0]?.id ?? "");
  const [repoInput, setRepoInput] = useState("");
  const [formOpen, setFormOpen] = useState(false);
  const [error, setError] = useState<string>("");
  const [secretView, setSecretView] = useState<SecretHandoff | null>(null);
  const [rotateConfirmId, setRotateConfirmId] = useState<string | null>(null);
  const [statusNote, setStatusNote] = useState<string>("");

  // Sync selected board when workspace changes & always purge any displayed secret.
  useEffect(() => {
    setSecretView(null);
    setRotateConfirmId(null);
    setError("");
    setStatusNote("");
    setSelectedBoardId(workspaceBoards[0]?.id ?? "");
  }, [workspaceId, workspaceBoards]);

  // Purge secret immediately on permission downgrade.
  useEffect(() => {
    if (!canManage) {
      setSecretView(null);
      setRotateConfirmId(null);
      setFormOpen(false);
    }
  }, [canManage]);

  // Purge secret on unmount (Back / navigation away).
  useEffect(() => {
    return () => {
      setSecretView(null);
    };
  }, []);

  function handleConnect(event: React.FormEvent) {
    event.preventDefault();
    setError("");
    setStatusNote("");
    const result = registerRepository(
      { boards, connections },
      {
        workspaceId,
        role,
        boardId: selectedBoardId,
        fullName: repoInput,
      },
    );
    if (!result.ok) {
      setError(`${result.code}: ${result.message}`);
      return;
    }
    setConnections(result.data.connections);
    setSecretView(result.data.handoff);
    setRepoInput("");
    setFormOpen(false);
    setStatusNote(t(`Đã kết nối ${result.data.connection.fullName}.`, `Connected ${result.data.connection.fullName}.`));
    onChanged?.();
  }

  function handleRotate(repositoryId: string) {
    setError("");
    setStatusNote("");
    const result = rotateRepositorySecret(
      { boards, connections },
      {
        workspaceId,
        role,
        repositoryId,
      },
    );
    setRotateConfirmId(null);
    if (!result.ok) {
      setError(`${result.code}: ${result.message}`);
      return;
    }
    setConnections(result.data.connections);
    setSecretView(result.data.handoff);
    setStatusNote(
      t(
        `Đã xoay secret cho ${result.data.connection.fullName} (v${result.data.connection.secretVersion}).`,
        `Rotated secret for ${result.data.connection.fullName} (v${result.data.connection.secretVersion}).`,
      ),
    );
    onChanged?.();
  }

  const boardNameById = useMemo(
    () => new Map(workspaceBoards.map((b) => [b.id, b.name + (b.archived ? t(" (đã lưu trữ)", " (archived)") : "")])),
    [workspaceBoards, t],
  );

  return (
    <section data-testid="b6-repo-connections" className="space-y-4 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border bg-card p-4">
        <div className="space-y-0.5">
          <div className="flex items-center gap-2 font-semibold">
            <GitBranch size={16} />
            <span>{t("Kết nối kho mã GitHub", "GitHub repository connections")}</span>
            <Badge variant="outline">{workspaceId}</Badge>
          </div>
          <p className="text-xs text-muted-foreground">
            {t(
              "Chọn board và nhập kho theo dạng owner/repo. Secret chỉ hiển thị một lần.",
              "Select a board in the same workspace, validate owner/repo format, prevent duplicates, and receive a synthetic secret once.",
            )}
          </p>
        </div>
        {canManage ? (
          <Button
            type="button"
            variant={formOpen ? "outline" : "default"}
            onClick={() => {
              setFormOpen((v) => !v);
              setError("");
            }}
            data-testid="b6-repo-toggle-form"
          >
            {formOpen ? t("Đóng biểu mẫu", "Close form") : t("Kết nối kho mã", "Connect repository")}
          </Button>
        ) : (
          <span className="inline-flex items-center gap-1.5 rounded-md bg-muted px-2.5 py-1 text-xs font-medium text-muted-foreground">
            <Shield size={14} />
            {t("Chỉ đọc (MEMBER)", "Read-only (MEMBER)")}
          </span>
        )}
      </div>

      {secretView && canManage && (
        <SecretPanel view={secretView} onDismiss={() => setSecretView(null)} />
      )}

      {error && (
        <div
          role="alert"
          data-testid="b6-repo-error"
          className="flex items-start gap-2 rounded-lg border border-destructive/40 bg-destructive/10 p-3 text-xs text-destructive"
        >
          <AlertTriangle size={15} className="mt-0.5 shrink-0" />
          <span>{error}</span>
        </div>
      )}

      {statusNote && (
        <p role="status" className="text-xs font-medium text-(--success)">
          {statusNote}
        </p>
      )}

      {canManage && formOpen && (
        <form
          onSubmit={handleConnect}
          data-testid="b6-repo-form"
          className="grid gap-3 rounded-xl border bg-card p-4"
        >
          <label className="grid gap-1 text-xs font-semibold">
            {t("Board trong workspace", "Board in workspace")}
            <select
              data-testid="b6-repo-board-select"
              value={selectedBoardId}
              onChange={(e) => setSelectedBoardId(e.target.value)}
              className="min-h-10 rounded-lg border bg-background px-3 text-sm font-normal"
            >
              {workspaceBoards.map((board) => (
                <option key={board.id} value={board.id}>
                  {board.name}
                  {board.archived ? t(" (Đã lưu trữ)", " (Archived)") : ""}
                </option>
              ))}
            </select>
          </label>
          <label className="grid gap-1 text-xs font-semibold">
            {t("Kho mã (owner/repo)", "Repository (owner/repo)")}
            <input
              data-testid="b6-repo-name-input"
              type="text"
              placeholder="devflow/mobile"
              value={repoInput}
              onChange={(e) => setRepoInput(e.target.value)}
              className="min-h-10 rounded-lg border bg-background px-3 text-sm font-normal"
            />
          </label>
          <div className="flex flex-wrap gap-2">
            <Button type="submit" data-testid="b6-repo-submit">
              {t("Xác nhận kết nối", "Confirm connection")}
            </Button>
            <Button type="button" variant="outline" onClick={() => setFormOpen(false)}>
              {t("Huỷ", "Cancel")}
            </Button>
          </div>
        </form>
      )}

      <div className="space-y-2.5">
        {visibleConnections.length === 0 ? (
          <p className="rounded-xl border bg-card p-4 text-xs text-muted-foreground">
            {t("Workspace này chưa có kho mã nào.", "No repositories connected in this workspace.")}
          </p>
        ) : (
          visibleConnections.map((conn) => {
            const board = workspaceBoards.find((b) => b.id === conn.boardId);
            const archived = Boolean(board?.archived);
            return (
              <div
                key={conn.id}
                data-testid={`b6-repo-card-${conn.id}`}
                className="space-y-3 rounded-xl border bg-card p-4"
              >
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0 space-y-1">
                    <div className="flex flex-wrap items-center gap-2">
                      <span className="font-semibold">{conn.fullName}</span>
                      <Badge variant={conn.status === "ACTIVE" ? "secondary" : "outline"}>
                        {conn.status === "ACTIVE"
                          ? t("Đã kết nối", "Connected")
                          : t("Chờ sự kiện", "Awaiting events")}
                      </Badge>
                      <Badge variant="outline">v{conn.secretVersion}</Badge>
                    </div>
                    <p className="text-xs text-muted-foreground">
                      {t("Board:", "Board:")} {boardNameById.get(conn.boardId) ?? conn.boardId}
                      {conn.previousSecretValidUntil
                        ? ` · ${t("Secret cũ còn hiệu lực 24h", "Previous secret valid 24h")}`
                        : ""}
                    </p>
                    <p data-testid={`b6-repo-failures-${conn.id}`} className={conn.recentFailureCount ? "text-xs font-semibold text-destructive" : "text-xs text-muted-foreground"}>
                      {t("Lỗi xác thực webhook gần đây:", "Recent webhook authentication failures:")} {conn.recentFailureCount}
                    </p>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    {onInspectRepoFailures && (
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        onClick={() => onInspectRepoFailures(conn.id)}
                      >
                        {t("Cụm lỗi CI", "CI clusters")}
                      </Button>
                    )}
                    {canManage && (
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        disabled={archived}
                        data-testid={`b6-rotate-btn-${conn.id}`}
                        onClick={() => {
                          setError("");
                          setRotateConfirmId(conn.id);
                        }}
                      >
                        <KeyRound data-icon="inline-start" />
                        {t("Xoay secret", "Rotate secret")}
                      </Button>
                    )}
                  </div>
                </div>
                {canManage && rotateConfirmId === conn.id && (
                  <div
                    data-testid={`b6-rotate-confirm-${conn.id}`}
                    className="space-y-2 rounded-lg border border-amber-500/40 bg-muted/60 p-3 text-xs"
                  >
                    <p>
                      {t(
                        "Xác nhận xoay webhook secret? Secret cũ sẽ hết hạn sau 24 giờ và bạn cần cập nhật lại trên GitHub.",
                        "Confirm webhook secret rotation? The old secret will expire after 24 hours and you must update GitHub.",
                      )}
                    </p>
                    <div className="flex flex-wrap gap-2">
                      <Button
                        type="button"
                        size="sm"
                        data-testid={`b6-rotate-confirm-btn-${conn.id}`}
                        onClick={() => handleRotate(conn.id)}
                      >
                        {t("Xác nhận xoay", "Confirm rotation")}
                      </Button>
                      <Button type="button" variant="outline" size="sm" onClick={() => setRotateConfirmId(null)}>
                        {t("Huỷ", "Cancel")}
                      </Button>
                    </div>
                  </div>
                )}
              </div>
            );
          })
        )}
      </div>
    </section>
  );
}
