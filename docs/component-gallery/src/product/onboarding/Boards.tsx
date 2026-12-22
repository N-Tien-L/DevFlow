import { useRef, useState, type FormEvent } from "react";
import { ArrowLeft, ArrowRight, Columns3, LayoutGrid, Plus, Sparkles } from "lucide-react";
import { Button } from "../../components/ui/button";
import { useGallery } from "../../gallery";
import { useIdentity, type BoardFixture, type WorkspaceFixture } from "../identity/contract";
import { action, actions, backButton, card, Feedback, Heading, RequestFeedback, Scenarios, useRetry, WorkspaceAvatar } from "./Presentation";
import { NameField, nameKey, type CreateScenario } from "./Workspaces";

const laneColors = ["var(--chart-1)", "var(--chart-2)", "var(--chart-3)", "var(--chart-4)"];

function MiniBoardPreview({ count, empty = false, emptyLabel = "Column" }: { count: number; empty?: boolean; emptyLabel?: string }) {
  if (empty) {
    return (
      <div
        aria-hidden="true"
        className="flex h-20 w-full items-center justify-center rounded-xl border border-dashed border-border/90 bg-muted/35 bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:10px_10px]"
      >
        <div className="flex items-center gap-1.5 rounded-lg border border-dashed border-border bg-card/80 px-2.5 py-1 text-[11px] font-medium text-muted-foreground">
          <Plus className="size-3" />
          <span>{emptyLabel}</span>
        </div>
      </div>
    );
  }
  const cols = Math.max(2, Math.min(4, count || 4));
  return (
    <div
      aria-hidden="true"
      className="grid h-20 w-full gap-1.5 rounded-xl border border-border/70 bg-muted/45 p-2"
      style={{ gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }}
    >
      {Array.from({ length: cols }, (_, idx) => (
        <div key={idx} className="flex flex-col gap-1 rounded-md border border-border/60 bg-card/90 p-1.5">
          <div className="flex items-center gap-1">
            <span className="size-1.5 shrink-0 rounded-full" style={{ background: laneColors[idx % laneColors.length] }} />
            <span className="h-1.5 w-3/4 rounded-full bg-muted-foreground/25" />
          </div>
          <div className="mt-0.5 h-3 rounded-[3px] bg-muted/80" />
          {idx < 2 && <div className="h-2.5 w-4/5 rounded-[3px] bg-muted/60" />}
        </div>
      ))}
    </div>
  );
}

export function Boards() {
  const { t } = useGallery();
  const { workspaces, selectedId, go } = useIdentity();
  const workspace = workspaces.find((item) => item.id === selectedId) ?? workspaces[0];
  return workspace ? <WorkspaceBoards key={workspace.id} workspace={workspace} /> : (
    <div className="space-y-5">
      <Heading
        icon={LayoutGrid}
        title={t("Board của nhóm", "Team boards")}
        description={t("Tạo một workspace để bắt đầu quản lý board của nhóm.", "Create a workspace to start managing your team’s boards.")}
      />
      <Button className={action} onClick={() => go("workspaces/new")}>
        <Plus aria-hidden />{t("Tạo workspace", "Create workspace")}
      </Button>
    </div>
  );
}

function WorkspaceBoards({ workspace }: { workspace: WorkspaceFixture }) {
  const { t } = useGallery();
  const { go, openBoard } = useIdentity();
  const [creating, setCreating] = useState(false);
  const [partialId, setPartialId] = useState<string>();
  const hasBoards = workspace.boards.length > 0;
  const partial = workspace.boards.find((board) => board.id === partialId);

  if (creating) return <CreateBoard workspace={workspace} cancel={() => setCreating(false)} onPartial={(board) => {
    setPartialId(board.id);
    setCreating(false);
  }} />;

  return (
    <div className="space-y-6">
      <div>
        <Button variant="ghost" className={backButton} onClick={() => go("workspaces")}>
          <ArrowLeft className="size-4" aria-hidden />{t("Chọn workspace", "Choose a workspace")}
        </Button>
      </div>

      <Heading
        icon={LayoutGrid}
        title={t("Board", "Boards")}
        badge={hasBoards && (
          <span className="inline-flex items-center rounded-full border border-border bg-muted/70 px-2.5 py-0.5 text-xs font-semibold tabular-nums text-muted-foreground">
            {workspace.boards.length}
          </span>
        )}
        description={
          <span className="inline-flex max-w-full items-center gap-2 font-medium text-foreground/85">
            <WorkspaceAvatar name={workspace.name} seed={workspace.id} size="sm" />
            <span className="min-w-0 break-words">{workspace.name}</span>
          </span>
        }
        trailing={hasBoards && (
          <Button className={action} onClick={() => setCreating(true)}>
            <Plus aria-hidden />{t("Tạo board", "Create board")}
          </Button>
        )}
      />

      {partial && (
        <Feedback tone="warning">
          <p>{partial.warning}</p>
          <Button variant="outline" className={action} onClick={() => openBoard(workspace, partial)}>
            {t("Mở board đã tạo", "Open created board")}<ArrowRight aria-hidden />
          </Button>
        </Feedback>
      )}

      {hasBoards ? (
        <ul aria-label={t("Board trong workspace", "Workspace boards")} className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
          {workspace.boards.map((board) => {
            const isSample = board.sample !== undefined;
            const colCount = isSample ? 4 : board.columns.length;
            const taskCount = board.tasks?.length ?? 0;
            return (
              <li key={board.id}>
                <button
                  type="button"
                  className="group flex h-full w-full flex-col justify-between gap-3.5 rounded-2xl border border-border bg-card p-4 text-left shadow-[0_1px_2px_rgba(35,30,25,0.05)] outline-none transition-all duration-150 hover:border-primary/45 hover:shadow-[0_6px_18px_rgba(35,30,25,0.08)] focus-visible:ring-2 focus-visible:ring-ring"
                  onClick={() => openBoard(workspace, board)}
                >
                  <MiniBoardPreview count={colCount} empty={!isSample && colCount === 0} emptyLabel={t("Thêm cột", "Add column")} />

                  <div className="flex w-full items-start justify-between gap-2.5">
                    <span className="min-w-0 flex-1">
                      <span className="block break-words text-base font-semibold leading-snug text-foreground">{board.name}</span>
                      {!isSample && (
                        <span className="mt-1 block text-xs font-medium tabular-nums text-muted-foreground">
                          {t(`${board.columns.length} cột`, `${board.columns.length} ${board.columns.length === 1 ? "column" : "columns"}`)}
                          {taskCount > 0 ? ` · ${t(`${taskCount} việc`, `${taskCount} ${taskCount === 1 ? "task" : "tasks"}`)}` : ""}
                        </span>
                      )}
                      {isSample && (
                        <span aria-hidden="true" className="mt-1 block text-xs font-medium text-muted-foreground">
                          {t("Kanban · Backlog · Lịch", "Kanban · Backlog · Calendar")}
                        </span>
                      )}
                      {board.description && !isSample && (
                        <span aria-hidden="true" className="mt-1.5 line-clamp-2 block text-xs leading-relaxed text-muted-foreground">
                          {board.description}
                        </span>
                      )}
                    </span>
                    <span aria-hidden="true" className="grid size-8 shrink-0 place-items-center rounded-lg text-muted-foreground transition-all duration-150 group-hover:bg-accent group-hover:text-accent-foreground">
                      <ArrowRight className="size-4 transition-transform duration-150 group-hover:translate-x-0.5" />
                    </span>
                  </div>
                </button>
              </li>
            );
          })}
        </ul>
      ) : (
        <section
          className="flex flex-col items-center rounded-2xl border border-dashed border-border bg-card/80 bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:16px_16px] px-6 py-12 text-center sm:px-10 sm:py-14"
          aria-labelledby="empty-boards"
        >
          <div aria-hidden="true" className="mb-6 w-full max-w-xs">
            <MiniBoardPreview count={3} />
          </div>
          <div className="max-w-md space-y-2">
            <h2 id="empty-boards" className="text-xl font-bold tracking-tight text-foreground">
              {t("Workspace chưa có board", "No boards yet")}
            </h2>
            <p className="text-sm leading-relaxed text-muted-foreground">
              {t("Tạo board đầu tiên để tổ chức backlog, kéo thả Kanban và theo dõi tiến độ cùng nhóm.", "Create your first board to organize tasks, track Kanban columns, and collaborate with your team.")}
            </p>
          </div>
          <Button className={`${action} mt-6`} onClick={() => setCreating(true)}>
            <Plus aria-hidden />{t("Tạo board đầu tiên", "Create first board")}
          </Button>
        </section>
      )}
    </div>
  );
}

function CreateBoard({ workspace, cancel, onPartial }: {
  workspace: WorkspaceFixture;
  cancel: () => void;
  onPartial: (board: BoardFixture) => void;
}) {
  const { t } = useGallery();
  const { setWorkspaces, openBoard } = useIdentity();
  const [name, setName] = useState("");
  const [description, setDescription] = useState("");
  const descriptionField = useRef<HTMLTextAreaElement>(null);
  const [descriptionError, setDescriptionError] = useState(false);
  const [error, setError] = useState("");
  const [template, setTemplate] = useState<"standard" | "empty">("standard");
  const [scenario, setScenario] = useState<CreateScenario>("normal");
  const field = useRef<HTMLInputElement>(null);
  const retry = useRetry();
  const columns = [t("Cần làm", "To do"), t("Đang làm", "In progress"), t("Chờ duyệt", "In review"), t("Hoàn thành", "Done")];

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (retry.seconds > 0) return;
    const trimmed = name.trim();
    const trimmedDescription = description.trim();
    const problem = !trimmed.replace(/<[^>]*>/g, "").trim()
      ? t("Nhập tên board.", "Enter a board name.")
      : [...trimmed].length > 255
        ? t("Tên board tối đa 255 ký tự.", "Use at most 255 characters.")
        : workspace.boards.some((board) => nameKey(board.name) === nameKey(trimmed))
          ? t("Tên board này đã được sử dụng trong workspace.", "A board with this name already exists in this workspace.")
          : "";
    const tooLong = description.length > 10_000;
    setError(problem);
    setDescriptionError(tooLong);
    if (problem || tooLong) {
      (problem ? field : descriptionField).current?.focus();
      return;
    }
    if (scenario === "server" || scenario === "rate") {
      retry.fail(scenario);
      setScenario("normal");
      return;
    }
    const partial = template === "standard" && scenario === "partial";
    const board: BoardFixture = {
      id: crypto.randomUUID(), name: trimmed, description: trimmedDescription || undefined,
      columns: template === "empty" ? [] : partial ? columns.slice(0, 2) : columns,
      warning: partial ? t("Board đã được tạo với 2 trong 4 cột. Bạn có thể mở board và bổ sung các cột còn thiếu.", "The board was created with 2 of 4 columns. Open it to add the missing columns.") : undefined,
    };
    const updated = { ...workspace, boards: [...workspace.boards, board] };
    setWorkspaces((items) => items.map((item) => item.id === workspace.id ? { ...item, boards: [...item.boards, board] } : item));
    if (partial) onPartial(board);
    else openBoard(updated, board);
  }

  return (
    <div className="space-y-5">
      <div>
        <Button variant="ghost" className={backButton} onClick={cancel}>
          <ArrowLeft className="size-4" aria-hidden />{t("Về danh sách board", "Back to boards")}
        </Button>
      </div>

      <Heading
        icon={Columns3}
        title={t("Tạo board", "Create a board")}
        description={
          <span className="inline-flex max-w-full items-center gap-2">
            <WorkspaceAvatar name={workspace.name} seed={workspace.id} size="sm" />
            <strong className="min-w-0 break-words font-semibold text-foreground">{workspace.name}</strong>
          </span>
        }
      />

      <form noValidate onSubmit={submit} className={`${card} space-y-6 p-5 sm:p-6`}>
        <div className="space-y-5">
          <NameField
            id="board-name"
            fieldRef={field}
            label={t("Tên board", "Board name")}
            placeholder={t("Ví dụ: Kế hoạch phát hành Q1", "e.g. Q1 release planning")}
            maxLength={255}
            value={name}
            error={error}
            onChange={(value) => { setName(value); setError(""); }}
          />

          <div className="space-y-1.5">
            <label htmlFor="board-description" className="block text-sm font-semibold">
              {t("Mô tả (không bắt buộc)", "Description (optional)")}
            </label>
            <textarea
              id="board-description"
              ref={descriptionField}
              value={description}
              placeholder={t("Mục tiêu, phạm vi sprint hoặc quy ước làm việc của board này…", "Goals, sprint scope, or working conventions for this board…")}
              aria-invalid={descriptionError}
              aria-describedby={descriptionError ? "board-description-error" : undefined}
              className="min-h-24 w-full rounded-lg border border-input bg-background px-3.5 py-2.5 text-base text-foreground outline-none transition-colors placeholder:text-muted-foreground hover:border-foreground/30 focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/35 aria-invalid:border-destructive sm:text-sm"
              onChange={(event) => { setDescription(event.target.value); setDescriptionError(false); }}
            />
            {descriptionError && (
              <p id="board-description-error" role="alert" className="text-sm font-medium text-destructive">
                {t("Mô tả board tối đa 10000 ký tự.", "Use at most 10000 characters for the description.")}
              </p>
            )}
          </div>
        </div>

        <fieldset className="space-y-3">
          <legend className="text-sm font-semibold text-foreground">{t("Mẫu cột", "Column template")}</legend>
          <div className="grid gap-3.5 sm:grid-cols-2">
            <label className="group flex cursor-pointer flex-col gap-3 rounded-xl border border-border bg-card p-4 transition-all duration-150 hover:border-primary/40 hover:bg-accent/20 has-checked:border-primary has-checked:bg-primary/[0.04] has-checked:ring-1 has-checked:ring-primary/30 has-focus-visible:ring-2 has-focus-visible:ring-ring">
              <div className="flex items-start gap-2.5">
                <input
                  type="radio"
                  name="column-template"
                  value="standard"
                  checked={template === "standard"}
                  onChange={() => setTemplate("standard")}
                  className="mt-0.5 size-4 shrink-0 accent-primary"
                />
                <div className="min-w-0 flex-1">
                  <span className="flex flex-wrap items-center gap-1.5 text-sm font-semibold text-foreground">
                    <span>{t("Kanban tiêu chuẩn", "Standard Kanban")}</span>
                    <span aria-hidden="true" className="inline-flex items-center gap-1 rounded-full bg-accent px-2 py-0.5 text-[11px] font-semibold text-accent-foreground">
                      <Sparkles className="size-3" />{t("Khuyên dùng", "Recommended")}
                    </span>
                  </span>
                  <span className="mt-1 block text-xs leading-relaxed text-muted-foreground">
                    {t("Sẵn 4 cột cơ bản để bắt đầu kéo thả ngay.", "Starts with 4 ready-to-use workflow columns.")}
                  </span>
                </div>
              </div>
              <MiniBoardPreview count={4} />
              <span className="flex flex-wrap gap-1.5">
                {columns.map((column, idx) => (
                  <span key={column} className="inline-flex items-center gap-1.5 rounded-md border border-border bg-background px-2 py-0.5 text-xs font-medium text-muted-foreground">
                    <span aria-hidden="true" className="size-1.5 rounded-full" style={{ background: laneColors[idx % laneColors.length] }} />
                    {column}
                  </span>
                ))}
              </span>
            </label>

            <label className="group flex cursor-pointer flex-col gap-3 rounded-xl border border-border bg-card p-4 transition-all duration-150 hover:border-primary/40 hover:bg-accent/20 has-checked:border-primary has-checked:bg-primary/[0.04] has-checked:ring-1 has-checked:ring-primary/30 has-focus-visible:ring-2 has-focus-visible:ring-ring">
              <div className="flex items-start gap-2.5">
                <input
                  type="radio"
                  name="column-template"
                  value="empty"
                  checked={template === "empty"}
                  onChange={() => setTemplate("empty")}
                  className="mt-0.5 size-4 shrink-0 accent-primary"
                />
                <div className="min-w-0 flex-1">
                  <span className="block text-sm font-semibold text-foreground">{t("Board trống", "Empty board")}</span>
                  <span className="mt-1 block text-xs leading-relaxed text-muted-foreground">
                    {t("Tự thêm cột phù hợp với nhóm.", "Add your team’s own columns later.")}
                  </span>
                </div>
              </div>
              <MiniBoardPreview count={0} empty emptyLabel={t("Thêm cột", "Add column")} />
              <span aria-hidden="true" className="text-xs text-muted-foreground">
                {t("Phù hợp với quy trình tùy biến hoàn toàn.", "Best for fully custom workflows.")}
              </span>
            </label>
          </div>
        </fieldset>

        <RequestFeedback failure={retry.failure} seconds={retry.seconds} />

        <div className={`${actions} border-t border-border/70 pt-4`}>
          <Button type="submit" className={action} disabled={retry.seconds > 0}>
            {retry.failure ? t("Thử lại", "Retry") : t("Tạo board", "Create board")}
            <ArrowRight aria-hidden />
          </Button>
          <Button type="button" variant="outline" className={action} onClick={cancel}>
            {t("Hủy", "Cancel")}
          </Button>
        </div>
      </form>

      <Scenarios id="create-board-scenario" value={scenario} onChange={setScenario} options={[
        ["normal", t("Tạo bình thường", "Normal creation")],
        ["partial", t("Dừng tạo cột sau 2 cột", "Stop seeding after 2 columns")],
        ["rate", t("Giới hạn lần gửi tiếp theo (429)", "Rate limit the next attempt (429)")],
        ["server", t("Lỗi dịch vụ ở lần gửi tiếp theo (503)", "Fail the next attempt (503)")],
      ]} />
    </div>
  );
}
