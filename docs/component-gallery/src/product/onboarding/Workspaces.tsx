import { useRef, useState, type FormEvent } from "react";
import { ArrowLeft, ArrowRight, Building2, Check, Columns3, GitPullRequest, Plus, Search, Users } from "lucide-react";
import { Button } from "../../components/ui/button";
import { useGallery } from "../../gallery";
import { useIdentity } from "../identity/contract";
import { action, actions, backButton, card, Heading, input, RequestFeedback, Scenarios, useRetry, WorkspaceAvatar } from "./Presentation";

type ListScenario = "normal" | "empty" | "server" | "rate";
export type CreateScenario = "normal" | "server" | "rate" | "partial";

export function nameKey(value: string) {
  return value.trim().normalize("NFC").toLowerCase();
}

function slugify(value: string) {
  const clean = value
    .trim()
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .replace(/đ/gi, "d")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");
  return clean || "workspace-cua-ban";
}

export function Workspaces() {
  const { t } = useGallery();
  const { workspaces, selectWorkspace, go } = useIdentity();
  const [query, setQuery] = useState("");
  const [scenario, setScenario] = useState<ListScenario>("normal");
  const retry = useRetry();
  const visible = scenario === "empty" ? [] : workspaces;
  const results = visible.filter((workspace) => nameKey(workspace.name).includes(nameKey(query)));
  const filtering = query.trim().length > 0;

  return (
    <div className="space-y-6">
      <Heading
        icon={Building2}
        title={t("Chọn workspace", "Choose a workspace")}
        badge={!retry.failure && visible.length > 0 && (
          <span className="inline-flex items-center rounded-full border border-border bg-muted/70 px-2.5 py-0.5 text-xs font-semibold tabular-nums text-muted-foreground">
            {visible.length}
          </span>
        )}
        description={t("Mở workspace của nhóm hoặc tạo một workspace mới.", "Open your team’s workspace or create a new one.")}
        trailing={
          <Button className={action} onClick={() => go("workspaces/new")}>
            <Plus aria-hidden />{t("Tạo workspace", "Create workspace")}
          </Button>
        }
      />

      <section aria-label={t("Danh sách workspace", "Workspace list")} className="space-y-4">
        <div className="flex flex-col gap-2 sm:flex-row sm:items-center sm:justify-between">
          <div className="relative flex-1">
            <Search className="pointer-events-none absolute top-3.5 left-3.5 size-4 text-muted-foreground" aria-hidden />
            <label className="sr-only" htmlFor="onboarding-search">{t("Tìm workspace", "Search workspaces")}</label>
            <input
              id="onboarding-search"
              type="search"
              className={`${input} bg-card pl-10 shadow-[0_1px_2px_rgba(35,30,25,0.04)]`}
              value={query}
              placeholder={t("Tìm workspace theo tên…", "Search workspaces by name…")}
              onChange={(event) => setQuery(event.target.value)}
            />
          </div>
          {filtering && !retry.failure && (
            <p className="shrink-0 text-xs font-medium tabular-nums text-muted-foreground">
              {t(`${results.length} / ${visible.length} workspace`, `${results.length} of ${visible.length} workspaces`)}
            </p>
          )}
        </div>

        {retry.failure ? (
          <div className={`${card} space-y-4 p-5`}>
            <RequestFeedback failure={retry.failure} seconds={retry.seconds} />
            <Button className={action} variant="outline" disabled={retry.seconds > 0} onClick={() => {
              setScenario("normal");
              retry.clear();
            }}>
              {t("Thử lại", "Retry")}
            </Button>
          </div>
        ) : results.length > 0 ? (
          <ul className="grid gap-3.5 sm:grid-cols-2">
            {results.map((workspace) => (
              <li key={workspace.id}>
                <button
                  type="button"
                  className="group flex h-full w-full flex-col justify-between gap-4 rounded-2xl border border-border bg-card p-4 text-left shadow-[0_1px_2px_rgba(35,30,25,0.05)] outline-none transition-all duration-150 hover:border-primary/45 hover:shadow-[0_6px_18px_rgba(35,30,25,0.08)] focus-visible:ring-2 focus-visible:ring-ring sm:p-5"
                  onClick={() => { selectWorkspace(workspace.id); go("boards"); }}
                >
                  <div className="flex w-full items-start gap-3.5">
                    <WorkspaceAvatar name={workspace.name} seed={workspace.id} size="md" />
                    <span className="min-w-0 flex-1 pt-0.5">
                      <span className="block break-words text-base font-semibold leading-snug text-foreground">{workspace.name}</span>
                      <span className="mt-0.5 block text-xs font-medium tabular-nums text-muted-foreground">
                        {t(`${workspace.boards.length} board`, `${workspace.boards.length} ${workspace.boards.length === 1 ? "board" : "boards"}`)}
                      </span>
                    </span>
                    <span aria-hidden="true" className="grid size-8 shrink-0 place-items-center rounded-lg text-muted-foreground transition-all duration-150 group-hover:bg-accent group-hover:text-accent-foreground">
                      <ArrowRight className="size-4 transition-transform duration-150 group-hover:translate-x-0.5" />
                    </span>
                  </div>

                  <div aria-hidden="true" className="flex w-full flex-wrap items-center gap-1.5 border-t border-border/70 pt-3">
                    {workspace.boards.length > 0 ? (
                      <>
                        {workspace.boards.slice(0, 3).map((board) => (
                          <span key={board.id} className="inline-flex max-w-[11rem] items-center gap-1.5 rounded-md border border-border/80 bg-muted/50 px-2 py-0.5 text-xs font-medium text-muted-foreground">
                            <Columns3 className="size-3 shrink-0 text-primary/80" />
                            <span className="truncate">{board.name}</span>
                          </span>
                        ))}
                        {workspace.boards.length > 3 && (
                          <span className="px-1 text-xs font-medium tabular-nums text-muted-foreground">
                            +{workspace.boards.length - 3}
                          </span>
                        )}
                      </>
                    ) : (
                      <span className="text-xs text-muted-foreground">{t("Chưa có board nào", "No boards yet")}</span>
                    )}
                  </div>
                </button>
              </li>
            ))}
          </ul>
        ) : (
          <div
            role="status"
            className="flex flex-col items-center justify-center rounded-2xl border border-dashed border-border bg-card/70 bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:16px_16px] px-6 py-12 text-center"
          >
            <div aria-hidden="true" className="mb-4 grid size-12 place-items-center rounded-2xl border border-border bg-card text-primary shadow-xs">
              {visible.length ? <Search className="size-5" /> : <Building2 className="size-5" />}
            </div>
            <p className="text-base font-semibold text-foreground">
              {visible.length ? t("Không tìm thấy workspace", "No matching workspaces") : t("Bạn chưa có workspace nào", "You don’t have any workspaces yet")}
            </p>
            <p className="mt-1.5 max-w-sm text-sm leading-relaxed text-muted-foreground">
              {visible.length ? t("Hãy thử từ khóa khác.", "Try a different search.") : t("Tạo workspace để bắt đầu cùng nhóm.", "Create a workspace to get started with your team.")}
            </p>
            {!visible.length && (
              <Button className={`${action} mt-5`} onClick={() => go("workspaces/new")}>
                <Plus aria-hidden />{t("Tạo workspace đầu tiên", "Create first workspace")}
              </Button>
            )}
          </div>
        )}
      </section>

      <Scenarios id="workspace-list-scenario" value={scenario} onChange={(next) => {
        setScenario(next);
        if (next === "server" || next === "rate") retry.fail(next);
        else retry.clear();
      }} options={[
        ["normal", t("Danh sách hiện tại", "Current list")],
        ["empty", t("Danh sách trống", "Empty list")],
        ["rate", t("Giới hạn yêu cầu (429)", "Rate limited (429)")],
        ["server", t("Lỗi dịch vụ (503)", "Service unavailable (503)")],
      ]} />
    </div>
  );
}

export function NameField({ id, label, value, error, placeholder, onChange, fieldRef, maxLength, hint }: {
  id: string;
  label: string;
  value: string;
  error: string;
  placeholder: string;
  onChange: (value: string) => void;
  fieldRef: React.RefObject<HTMLInputElement | null>;
  maxLength?: number;
  hint?: string;
}) {
  const count = Array.from(value.trim()).length;
  const nearLimit = maxLength ? count > Math.floor(maxLength * 0.85) : false;
  return (
    <div className="space-y-1.5">
      <div className="flex items-baseline justify-between gap-2">
        <label htmlFor={id} className="block text-sm font-semibold">{label}</label>
        {maxLength && (
          <span aria-hidden="true" className={`text-xs font-medium tabular-nums ${count > maxLength ? "text-destructive" : nearLimit ? "text-[var(--warning)]" : "text-muted-foreground"}`}>
            {count}/{maxLength}
          </span>
        )}
      </div>
      <input
        ref={fieldRef}
        id={id}
        className={input}
        value={value}
        placeholder={placeholder}
        required
        aria-invalid={error ? true : undefined}
        aria-describedby={error ? `${id}-error` : hint ? `${id}-hint` : undefined}
        onChange={(event) => onChange(event.target.value)}
      />
      {hint && !error && <p id={`${id}-hint`} className="text-xs text-muted-foreground">{hint}</p>}
      {error && <p id={`${id}-error`} role="alert" className="text-sm font-medium text-destructive">{error}</p>}
    </div>
  );
}

export function CreateWorkspace() {
  const { t } = useGallery();
  const { workspaces, setWorkspaces, selectWorkspace, go } = useIdentity();
  const [name, setName] = useState("");
  const [error, setError] = useState("");
  const [scenario, setScenario] = useState<CreateScenario>("normal");
  const field = useRef<HTMLInputElement>(null);
  const retry = useRetry();
  const suggestions = [
    t("Phát triển sản phẩm", "Product Engineering"),
    t("Nhóm Mobile", "Mobile Squad"),
    t("Hạ tầng & DevOps", "Platform & DevOps"),
  ];

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (retry.seconds > 0) return;
    const trimmed = name.trim();
    const problem = !trimmed.replace(/<[^>]*>/g, "").trim()
      ? t("Nhập tên workspace.", "Enter a workspace name.")
      : trimmed.length > 100
        ? t("Tên workspace tối đa 100 ký tự.", "Use at most 100 characters.")
        : workspaces.some((workspace) => nameKey(workspace.name) === nameKey(trimmed))
          ? t("Tên workspace này đã được sử dụng.", "A workspace with this name already exists.")
          : "";
    setError(problem);
    if (problem) {
      field.current?.focus();
      return;
    }
    if (scenario === "server" || scenario === "rate") {
      retry.fail(scenario);
      setScenario("normal");
      return;
    }
    const workspace = { id: crypto.randomUUID(), name: trimmed, boards: [] };
    setWorkspaces((current) => [...current, workspace]);
    selectWorkspace(workspace.id);
    go("boards");
  }

  const previewName = name.trim() || t("Nhóm phát triển sản phẩm", "Product engineering");

  return (
    <div className="space-y-5">
      <div>
        <Button variant="ghost" className={backButton} onClick={() => go("workspaces")}>
          <ArrowLeft className="size-4" aria-hidden />{t("Chọn workspace", "Choose a workspace")}
        </Button>
      </div>

      <Heading
        icon={Building2}
        title={t("Tạo workspace", "Create a workspace")}
        description={t("Workspace là nơi nhóm quản lý các board, luồng Git/CI và công việc cùng nhau.", "A workspace is where your team keeps its boards, Git/CI flow, and work together.")}
      />

      <div className="grid grid-cols-1 gap-5 lg:grid-cols-[minmax(0,1.25fr)_minmax(0,0.9fr)] lg:items-start">
        <form noValidate onSubmit={submit} className={`${card} min-w-0 space-y-5 p-5 sm:p-6`}>
          <NameField
            id="workspace-name"
            fieldRef={field}
            label={t("Tên workspace", "Workspace name")}
            placeholder={t("Ví dụ: Nhóm phát triển sản phẩm", "e.g. Product engineering")}
            hint={t("Bạn có thể đổi tên này bất cứ lúc nào trong phần cài đặt workspace.", "You can rename this anytime in workspace settings.")}
            maxLength={100}
            value={name}
            error={error}
            onChange={(value) => { setName(value); setError(""); }}
          />

          <div className="space-y-2">
            <p className="text-xs font-medium text-muted-foreground">{t("Gợi ý nhanh", "Quick suggestions")}</p>
            <div className="flex flex-wrap gap-1.5">
              {suggestions.map((suggestion) => (
                <button
                  key={suggestion}
                  type="button"
                  className="rounded-lg border border-border bg-muted/40 px-2.5 py-1 text-xs font-medium text-muted-foreground transition-colors hover:border-primary/40 hover:bg-accent/50 hover:text-foreground focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring"
                  onClick={() => {
                    setName(suggestion);
                    setError("");
                    field.current?.focus();
                  }}
                >
                  {suggestion}
                </button>
              ))}
            </div>
          </div>

          <RequestFeedback failure={retry.failure} seconds={retry.seconds} />

          <div className={`${actions} border-t border-border/70 pt-4`}>
            <Button type="submit" className={action} disabled={retry.seconds > 0}>
              {retry.failure ? t("Thử lại", "Retry") : t("Tạo workspace", "Create workspace")}
              <ArrowRight aria-hidden />
            </Button>
            <Button type="button" variant="outline" className={action} onClick={() => go("workspaces")}>
              {t("Hủy", "Cancel")}
            </Button>
          </div>
        </form>

        <aside
          aria-hidden="true"
          className="min-w-0 overflow-hidden rounded-2xl border border-border bg-[var(--df-canvas)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:14px_14px] p-5"
        >
          <p className="text-xs font-semibold tracking-wide text-muted-foreground">
            {t("Xem trước workspace", "Workspace preview")}
          </p>
          <div className="mt-3 rounded-xl border border-border bg-card p-4 shadow-[0_4px_16px_rgba(35,30,25,0.06)]">
            <div className="flex items-center gap-3">
              <WorkspaceAvatar name={previewName} seed={previewName} size="md" />
              <div className="min-w-0 flex-1">
                <p className={`truncate text-sm font-semibold ${name.trim() ? "text-foreground" : "text-muted-foreground"}`}>
                  {previewName}
                </p>
                <p className="truncate font-mono text-xs text-muted-foreground">
                  devflow.app/w/{slugify(previewName)}
                </p>
              </div>
            </div>
            <ul className="mt-4 space-y-2 border-t border-border/70 pt-3.5 text-xs text-muted-foreground">
              <li className="flex items-center gap-2">
                <span className="grid size-5 shrink-0 place-items-center rounded-md bg-accent text-accent-foreground"><Columns3 className="size-3" /></span>
                <span>{t("Nhiều board Kanban & Backlog độc lập", "Multiple Kanban & Backlog boards")}</span>
              </li>
              <li className="flex items-center gap-2">
                <span className="grid size-5 shrink-0 place-items-center rounded-md bg-accent text-accent-foreground"><GitPullRequest className="size-3" /></span>
                <span>{t("Liên kết PR, commit & phân loại lỗi CI", "Linked PRs, commits & CI triage")}</span>
              </li>
              <li className="flex items-center gap-2">
                <span className="grid size-5 shrink-0 place-items-center rounded-md bg-accent text-accent-foreground"><Users className="size-3" /></span>
                <span>{t("Mời thành viên và phân quyền linh hoạt", "Team invites and role permissions")}</span>
              </li>
            </ul>
            <div className="mt-3.5 flex items-center gap-1.5 rounded-lg bg-muted/60 px-2.5 py-1.5 text-xs font-medium text-muted-foreground">
              <Check className="size-3.5 text-[var(--success)]" />
              <span>{t("Sẵn sàng tạo board đầu tiên ngay sau bước này", "Ready for your first board right after")}</span>
            </div>
          </div>
        </aside>
      </div>

      <Scenarios id="create-workspace-scenario" value={scenario} onChange={setScenario} options={[
        ["normal", t("Tạo bình thường", "Normal creation")],
        ["rate", t("Giới hạn lần gửi tiếp theo (429)", "Rate limit the next attempt (429)")],
        ["server", t("Lỗi dịch vụ ở lần gửi tiếp theo (503)", "Fail the next attempt (503)")],
      ]} />
    </div>
  );
}
