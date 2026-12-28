import { useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogTitle } from "@/components/ui/dialog";
import { initialTasks } from "@/fixtures";
import { useGallery } from "@/gallery";
import { ErrorText, errorText } from "../errors";
import { priorityLabels } from "./automationLabels";
import { sampleWorkspaces, type Role } from "../workspace/model";
import { bulkLimit, fixture, insights, list, mutate, preview, priorities, statuses, types,
  type Action, type Command, type Criteria, type Query, type Sort, type State } from "./model";

const control = "min-h-10 min-w-0 max-w-full rounded-lg border border-input bg-background px-3 py-2 leading-5 outline-none focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/40 disabled:opacity-60";
const panel = "min-w-0 space-y-3 rounded-lg border bg-card p-3";
const fields = "grid grid-cols-[repeat(auto-fit,minmax(min(100%,9rem),1fr))] gap-2";
const base = "#batch-3";
const href = (boardId: string, taskId?: string) => `${base}/${boardId}${taskId ? "/" + taskId : ""}`;
const priorityOptions = priorities.map(value => [value, value] as const);
const statusOptions = statuses.map(value => [value, value] as const);
const statusLabel = (value: typeof statuses[number], t: ReturnType<typeof useGallery>["t"]) => ({
  TODO: t("Chờ làm", "To do"), IN_PROGRESS: t("Đang làm", "In progress"),
  IN_REVIEW: t("Đang duyệt", "In review"), DONE: t("Hoàn tất", "Done"),
})[value];
const labels = [...new Set(initialTasks.map(task => task.tag)), "mobile"];

export function Field({ label, children }: { label: string; children: ReactNode }) {
  return <label className="grid min-w-0 content-start gap-1 text-sm font-medium">{label}{children}</label>;
}

export function Choice({ label, value, options, change }: {
  label: string; value: string; options: ReadonlyArray<readonly [string, string]>; change: (value: string) => void;
}) {
  return <Field label={label}><select aria-label={label} className={control} value={value} onChange={event => change(event.target.value)}>
    {options.map(([key, name]) => <option key={key} value={key}>{name}</option>)}
  </select></Field>;
}

export function Pages({ page, total, size, change }: { page: number; total: number; size: number; change: (page: number) => void }) {
  const { t } = useGallery();
  const count = Math.max(1, Math.ceil(total / size));
  return <div className="flex flex-wrap items-center gap-2">
    <Button variant="outline" disabled={page === 0} onClick={() => change(page - 1)}>{t("Trang trước", "Previous page")}</Button>
    <span aria-live="polite">{page + 1} / {count}</span>
    <Button variant="outline" disabled={page + 1 >= count} onClick={() => change(page + 1)}>{t("Trang sau", "Next page")}</Button>
  </div>;
}

export function FilterFields({ criteria, change, board, boardLabels }: {
  criteria: Criteria; change: (criteria: Criteria) => void; board?: boolean; boardLabels?: string[];
}) {
  const { t } = useGallery();
  const any = ["", t("Tất cả", "Any")] as const;
  const selected = criteria.labelIds ?? (criteria.label ? [criteria.label] : []);
  return <>
    {board && <>
      <Field label={t("Tìm task", "Find tasks")}><input className={control} type="search" maxLength={200}
        value={criteria.text ?? ""} onChange={event => change({ ...criteria, text: event.target.value })}/></Field>
      <Choice label={t("Người thực hiện", "Assignee")} value={criteria.owner ?? ""} options={[any, ["unassigned", t("Chưa giao", "Unassigned")], ["TL", "TL"], ["XL", "XL"], ["AL", "AL"]]}
        change={owner => change({ ...criteria, owner })}/>
    </>}
    <Choice label={t("Độ ưu tiên", "Priority")} value={criteria.priority ?? ""} options={[any, ...priorityOptions]}
      change={value => change({ ...criteria, priority: (value || undefined) as Criteria["priority"] })}/>
    {board && <>
      <Choice label={t("Hạn", "Due")} value={criteria.due ?? ""} options={[any, ["OVERDUE", t("Quá hạn", "Overdue")], ["TODAY", t("Hôm nay", "Today")], ["THIS_WEEK", t("Tuần này", "This week")]]}
        change={value => change({ ...criteria, due: (value || undefined) as Criteria["due"] })}/>
      <Choice label={t("Loại", "Type")} value={criteria.type ?? ""} options={[any, ...types.map(type => [type, type] as const)]}
        change={value => change({ ...criteria, type: (value || undefined) as Criteria["type"] })}/>
      <fieldset className="col-span-full min-w-0">
        <legend className="mb-1.5 text-sm font-medium">{t("Nhãn", "Labels")}</legend>
        <div className="flex flex-wrap gap-2">
          {(boardLabels ?? labels).map(label =>
            <Button key={label} type="button" size="sm" variant={selected.includes(label) ? "secondary" : "outline"}
              className="min-h-9 aria-pressed:border-primary aria-pressed:text-primary" aria-pressed={selected.includes(label)}
              onClick={() => change({ ...criteria, label: undefined, labelIds: selected.includes(label)
                ? selected.filter(value => value !== label) : [...selected, label] })}>{label}</Button>)}
          {(boardLabels ?? labels).length === 0 && <span className="text-muted-foreground">{t("Board chưa có nhãn.", "No labels on this board.")}</span>}
        </div>
      </fieldset>
      <label className="col-span-full flex min-h-9 items-center gap-2 text-sm font-medium">
        <input className="size-4 accent-primary" type="checkbox" checked={!!criteria.blocked}
          onChange={event => change({ ...criteria, blocked: event.target.checked })}/>{t("Đang bị chặn", "Blocked only")}
      </label>
    </>}
  </>;
}

function ColumnEditor({ initial, apply, close }: {
  initial: State["boards"][number]["columns"][number];
  apply: (action: Action) => boolean; close: () => void;
}) {
  const { t } = useGallery();
  const [value, setValue] = useState(initial);
  return <form className="space-y-3" onSubmit={event => {
    event.preventDefault();
    if (apply({ kind: "column", ...value })) close();
  }}>
    <div className={fields}>
      <Field label={t("Tên cột", "Column name")}><input className={control} value={value.name} required maxLength={100}
        onChange={event => setValue({ ...value, name: event.target.value })}/></Field>
      <Choice label={t("Trạng thái", "Status")} value={value.status} options={statusOptions}
        change={status => setValue({ ...value, status: status as typeof value.status })}/>
      <Field label={t("Giới hạn WIP mềm", "Soft WIP limit")}><input className={control} type="number" min={1} max={500} value={value.wip ?? ""}
        onChange={event => setValue({ ...value, wip: event.target.value ? Number(event.target.value) : null })}/></Field>
    </div>
    <Button type="submit">{t("Lưu cột", "Save column")}</Button>{" "}
    <Button type="button" variant="outline" onClick={close}>{t("Hủy", "Cancel")}</Button>
  </form>;
}

export function BoardSettings({ board, apply, serial, expanded }: {
  board: State["boards"][number]; apply: (action: Action) => boolean; serial: () => string; expanded?: boolean;
}) {
  const { t } = useGallery();
  const [column, setColumn] = useState<State["boards"][number]["columns"][number]>();
  const [confirm, setConfirm] = useState("");
  const body = <>
    <form key={JSON.stringify([board.name, board.description])} className="space-y-3" onSubmit={event => {
      event.preventDefault();
      const form = new FormData(event.currentTarget);
      apply({ kind: "edit", name: String(form.get("name")), description: String(form.get("description")) });
    }}>
      <Field label={t("Tên board", "Board name")}><input name="name" className={control} defaultValue={board.name} required maxLength={255} disabled={board.archived}/></Field>
      <Field label={t("Mô tả", "Description")}><textarea name="description" className={control + " min-h-20 resize-y"} defaultValue={board.description} maxLength={10000} disabled={board.archived}/></Field>
      <Button type="submit" disabled={board.archived}>{t("Lưu board", "Save board")}</Button>
    </form>
    {!board.archived && <section className="space-y-3 border-t pt-4">
      <div className="flex items-center justify-between gap-2">
        <h3 className="font-semibold">{t("Cột công việc", "Columns")}</h3>
        <Button size="sm" variant="outline" onClick={() => setColumn({ id: serial(), name: "", status: "TODO", wip: null })}>{t("Thêm cột", "Add column")}</Button>
      </div>
      {column && <ColumnEditor key={column.id} initial={column} apply={apply} close={() => setColumn(undefined)}/>}
      <ol className="divide-y rounded-xl border bg-muted/25">
        {board.columns.map((item, index) => <li key={item.id} className="flex flex-wrap items-center justify-between gap-x-3 gap-y-1 p-2.5">
          <div className="min-w-0">
            <strong className="block break-words">{item.name}</strong>
            <span className="text-xs text-muted-foreground">{statusLabel(item.status, t)}{item.wip !== null && " · WIP " + item.wip}</span>
          </div>
          <div className="flex flex-wrap gap-1">
          <Button size="sm" variant="outline" onClick={() => setColumn(item)} aria-label={t("Sửa ", "Edit ") + item.name}>{t("Sửa", "Edit")}</Button>
          <Button size="sm" variant="outline" disabled={index === 0} onClick={() => apply({ kind: "reorder", id: item.id, position: index - 1 })}
            aria-label={t("Đưa lên ", "Move up ") + item.name}>↑</Button>
          <Button size="sm" variant="outline" disabled={index === board.columns.length - 1} onClick={() => apply({ kind: "reorder", id: item.id, position: index + 1 })}
            aria-label={t("Đưa xuống ", "Move down ") + item.name}>↓</Button>
          <Button size="sm" variant="outline" onClick={() => apply({ kind: "removeColumn", id: item.id })}
            aria-label={t("Xóa cột ", "Delete column ") + item.name}>{t("Xóa", "Delete")}</Button>
          </div>
        </li>)}
      </ol>
    </section>}
    <section className="space-y-3 border-t pt-4">
      <h3 className="font-semibold">{t("Lưu trữ và xóa board", "Archive and deletion")}</h3>
      <Button variant="outline" onClick={() => apply({ kind: "archive", archived: !board.archived })}>
      {board.archived ? t("Khôi phục board", "Restore board") : t("Lưu trữ board", "Archive board")}
    </Button>
    <form className="space-y-2" onSubmit={event => { event.preventDefault(); apply({ kind: "delete", name: confirm }); }}>
      <Field label={t("Nhập đúng tên board để xóa", "Type the exact board name to delete")}>
        <input className={control} value={confirm} onChange={event => setConfirm(event.target.value)}/>
      </Field>
      <Button type="submit" variant="destructive" disabled={confirm !== board.name}>{t("Xóa board", "Delete board")}</Button>
    </form>
    </section>
  </>;
  return expanded ? <div className="space-y-3">{body}</div> : <details className={panel}>
    <summary className="cursor-pointer font-semibold">{t("Cài đặt board", "Board settings")}</summary>
    {body}
  </details>;
}

function eventLabel(action: string, t: ReturnType<typeof useGallery>["t"]) {
  return ({
    archive: t("Lưu trữ", "Archived"), created: t("Tạo task", "Created"),
    move: t("Di chuyển", "Moved"), assign: t("Giao việc", "Assigned"),
    priority: t("Đổi ưu tiên", "Priority updated"), realtime: t("Cập nhật hạn", "Due date updated"),
    edit: t("Sửa board", "Board updated"), column: t("Sửa cột", "Column updated"),
    reorder: t("Đổi thứ tự cột", "Columns reordered"), removeColumn: t("Xóa cột", "Column deleted"),
    preset: t("Lưu bộ lọc", "Preset saved"), removePreset: t("Xóa bộ lọc", "Preset deleted"),
  } as Record<string, string>)[action] ?? action;
}

export function Progress({ state, boardId, drill }: { state: State; boardId: string; drill: (ids: string[]) => void }) {
  const { t } = useGallery();
  const [days, setDays] = useState("7");
  const [page, setPage] = useState(0);
  const data = insights(state, boardId, Number(days), page, 3);
  return <section className="min-w-0 space-y-4">
    {!data.available ? <p role="status" className="rounded-lg bg-muted p-3 text-muted-foreground">{t("Chưa đủ dữ liệu cho board này.", "Data is unavailable for this board.")}</p> : <>
      <div className="rounded-xl border bg-muted/40 p-3 sm:p-4">
        <div className="flex flex-wrap items-end justify-between gap-2">
          <div>
            <p className="text-sm font-medium">{t("Task đang hoạt động", "Active tasks")}</p>
            <strong className="text-3xl font-semibold tabular-nums" data-progress-total>{data.total}</strong>
            <p className="text-xs text-muted-foreground">{t("Board hiện tại · Dữ liệu đến", "Current board · Data as of")} <time dateTime={data.asOf}>{data.asOf}</time></p>
          </div>
          <Button variant="outline" size="sm" onClick={() => drill(data.ids)}>{t("Xem các task", "View tasks")}</Button>
        </div>
        <ul className="mt-3 grid grid-cols-2 gap-2 sm:grid-cols-4">
          {data.groups.map(group => <li key={group.status}>
            <Button className="h-auto min-h-12 w-full flex-col gap-0.5 whitespace-normal px-1 py-2" size="sm" variant="outline" onClick={() => drill(group.ids)}>
              <strong className="text-base tabular-nums">{group.ids.length}</strong><span className="text-xs">{statusLabel(group.status, t)}</span>
            </Button>
          </li>)}
        </ul>
      </div>
      <section className="space-y-3 pt-1">
        <div className="flex flex-wrap items-end justify-between gap-2">
          <div>
            <h3 className="font-semibold">{t("Lịch sử", "Activity")}</h3>
            <p className="text-xs tabular-nums text-muted-foreground">{data.totalActivity} {t("sự kiện từ", "events since")} <time dateTime={data.from}>{data.from}</time></p>
          </div>
          <Choice label={t("Cửa sổ lịch sử", "Activity window")} value={days} options={["7", "14", "30"].map(value => [value, value + t(" ngày", " days")])}
            change={value => { setDays(value); setPage(0); }}/>
        </div>
        <ul data-activity className="divide-y rounded-lg border px-3">{data.activity.map((event, index) => <li key={index} className="flex flex-wrap items-baseline gap-x-3 py-2 text-sm">
          <time className="text-xs tabular-nums text-muted-foreground" dateTime={event.date}>{event.date}</time>
          <span>{eventLabel(event.action, t)} {event.taskId && <strong>{event.taskId}</strong>}</span>
        </li>)}</ul>
        {!data.totalActivity && <p className="text-sm text-muted-foreground">{t("Không có sự kiện trong khoảng này.", "No activity in this window.")}</p>}
        <Pages page={page} total={data.totalActivity} size={3} change={setPage}/>
      </section>
    </>}
  </section>;
}

export default function Review({ route }: { route: string }) {
  const { t } = useGallery();
  const [state, setState] = useState(() => fixture(sampleWorkspaces(), initialTasks, "2026-12-22"));
  const [error, setError] = useState("");
  const [myQuery, setMyQuery] = useState<Query>({ mine: true, size: 20, sort: "due" });
  const [boardQuery, setBoardQuery] = useState<Query>({ size: 6, sort: "column" });
  const [view, setView] = useState<"board" | "list" | "progress">("board");
  const [picked, setPicked] = useState<string[]>([]);
  const [command, setCommand] = useState<Command>({ kind: "archive", archived: true });
  const [pending, setPending] = useState<ReturnType<typeof preview> & { token: string }>();
  const [simulate, setSimulate] = useState(false);
  const [results, setResults] = useState<State["receipts"][string]["results"]>([]);
  const [presetName, setPresetName] = useState("");
  const [presetScope, setPresetScope] = useState<"PERSONAL" | "BOARD">("PERSONAL");
  const [drill, setDrill] = useState<string[]>();
  const sequence = useRef(0);
  const submitted = useRef("");
  const opener = useRef<{ route: string; id: string; scroll: number } | null>(null);
  const [, boardId, taskId] = route.split("/");
  const role = (id: string) => state.workspaces.find(space => space.id === id)?.role;
  const boards = state.boards.filter(board => role(board.workspaceId));
  const board = boards.find(item => item.id === boardId);
  const mine = !boardId;
  const detail = board && taskId ? state.tasks.find(task => task.id === taskId && task.boardId === board.id && !task.archived) : undefined;
  const query = mine ? myQuery : { ...boardQuery, boardId };
  const serial = () => "mock-" + ++sequence.current;
  const selectQuery = (patch: Partial<Query>) => (mine ? setMyQuery : setBoardQuery)(previous => ({ ...previous, page: 0, ...patch }));

  useLayoutEffect(() => {
    const source = opener.current;
    if (source?.route !== route) return;
    document.querySelector<HTMLElement>(`[data-review-task="${source.id}"]`)?.focus({ preventScroll: true });
    window.scrollTo(0, source.scroll);
    opener.current = null;
  }, [route]);

  function apply(action: Action) {
    if (!boardId) return false;
    try {
      const next = mutate(state, boardId, action);
      setState(next);
      setError("");
      if (action.kind === "delete") {
        const destination = next.workspaces.find(space => space.id === board?.workspaceId)?.defaultBoardId;
        location.hash = destination ? href(destination) : base;
      }
      return true;
    } catch (reason) {
      setError((reason as Error).message);
      return false;
    }
  }

  function goBoard() {
    setView("board");
    setBoardQuery({ size: 6, sort: "column" });
    setPicked([]);
    setResults([]);
    setPending(undefined);
    setDrill(undefined);
    setError("");
  }

  function confirm() {
    if (!pending || pending.token === submitted.current) return;
    submitted.current = pending.token;
    try {
      const next = mutate(state, pending.boardId, { kind: "bulk", ...pending,
        unavailableId: simulate ? pending.ids.at(-1) : undefined });
      const response = next.receipts[pending.token].results;
      setState(next);
      setResults(response);
      setPicked(previous => previous.filter(id => !response.some(result => result.id === id && result.ok)));
      setSimulate(false);
      setError("");
    } catch (reason) {
      setError((reason as Error).message);
    }
    setPending(undefined);
  }

  let result = { total: 0, rows: [] } as ReturnType<typeof list>;
  let queryError = "";
  if (mine || board) {
    try {
      result = list(state, query);
      const last = Math.max(0, Math.ceil(result.total / (query.size ?? 20)) - 1);
      if ((query.page ?? 0) > last) result = list(state, { ...query, page: last });
    } catch (reason) { queryError = (reason as Error).message; }
  }
  const visible = board && drill ? state.tasks.filter(task => drill.includes(task.id) && task.boardId === boardId && !task.archived) : result.rows;
  const validPicks = picked.filter(id => state.tasks.some(task => task.id === id && task.boardId === boardId && !task.archived));
  const taskLink = (task: State["tasks"][number]) => <a className="min-w-0 break-words font-medium text-primary underline-offset-4 hover:underline"
    href={href(task.boardId, task.id)} data-review-task={task.id}
    onClick={() => { opener.current = { route, id: task.id, scroll: window.scrollY }; }}>
    {task.id} · {t(task.title, task.en)}
  </a>;
  const page = Math.min(query.page ?? 0, Math.max(0, Math.ceil(result.total / (query.size ?? 20)) - 1));
  const boardRole = board && role(board.workspaceId);
  const any = ["", t("Tất cả", "Any")] as const;
  const sortFields: Sort[] = mine ? ["due", "priority", "status"] : ["key", "title", "column", "priority", "owner", "type", "points", "due"];

  return <div data-board-review className="min-w-0 space-y-4 p-3 sm:p-5">
    <nav className="flex flex-wrap items-center gap-x-4 gap-y-2 text-sm" aria-label={t("Việc và board", "Tasks and boards")}>
      <a className="underline" href={base}>{t("Việc của tôi", "My tasks")}</a>
      {boards.map(item => <a className="underline" href={href(item.id)} key={item.id} onClick={goBoard}>{item.name}</a>)}
    </nav>
    {(error || queryError) && <p className="rounded border p-2 text-sm text-destructive" role="alert"><ErrorText code={error || queryError}/></p>}
    {!mine && !board && <p role="alert">{t("Board không còn khả dụng.", "Board no longer available.")}</p>}
    {board?.archived && <p role="status">{t("Board lưu trữ · Chỉ đọc", "Archived board · Read only")}</p>}
    {board && taskId ? detail ? <section className={panel}>
      <h2 className="text-xl font-bold">{detail.id} · {t(detail.title, detail.en)}</h2>
      <p>{board.name} · {detail.owner} · {detail.due ?? t("Chưa đặt hạn", "No due date")}</p>
      <a className="underline" href={href(board.id)} onClick={goBoard}>{t("Mở board", "Open board")}</a>
    </section> : <p role="alert">{t("Task không còn khả dụng.", "Task no longer available.")}</p> : (mine || board) && <>
      <h2 className="text-xl font-bold">{mine ? t("Việc của tôi", "My tasks") : board?.name}</h2>
      {board && <>
        <div className="flex flex-wrap gap-2">
          {([["board", t("Kanban", "Board")], ["list", t("Danh sách", "List")], ["progress", t("Tiến độ và lịch sử", "Progress and activity")]] as const)
            .map(([key, label]) => <Button key={key} variant="outline" aria-pressed={view === key}
              onClick={() => { setView(key); setDrill(undefined); }}>{label}</Button>)}
        </div>
        <BoardSettings key={board.id} board={board} apply={apply} serial={serial}/>
      </>}
      {board && view === "progress" ? <Progress key={board.id} state={state} boardId={board.id}
        drill={ids => { setDrill(ids); setView("list"); }}/> : <>
        <div className={fields}>
          {mine && <Choice label="Workspace" value={query.workspaceId ?? ""} options={[any, ...state.workspaces.filter(space => space.role).map(space => [space.id, space.name] as const)]}
            change={value => selectQuery({ workspaceId: value || undefined })}/>}
          <FilterFields board={!!board} criteria={query.criteria ?? {}} change={criteria => { selectQuery({ criteria }); setDrill(undefined); }}/>
          {mine && <>
            <Choice label={t("Trạng thái", "Status")} value={query.status ?? ""} options={[any, ...statusOptions]}
              change={value => selectQuery({ status: (value || undefined) as Query["status"] })}/>
            {(["dueFrom", "dueTo"] as const).map(key => <Field key={key} label={key === "dueFrom" ? t("Hạn từ", "Due from") : t("Hạn đến", "Due to")}>
              <input className={control} type="date" value={query[key] ?? ""} onChange={event => selectQuery({ [key]: event.target.value })}/>
            </Field>)}
          </>}
          {(mine || view === "list") && <>
            <Choice label={t("Sắp xếp", "Sort")} value={query.sort ?? ""} options={sortFields.map(key => [key, key])}
              change={value => selectQuery({ sort: value as Sort })}/>
            <Choice label={t("Thứ tự", "Order")} value={query.descending ? "desc" : "asc"}
              options={[["asc", t("Tăng dần", "Ascending")], ["desc", t("Giảm dần", "Descending")]]}
              change={value => selectQuery({ descending: value === "desc" })}/>
          </>}
        </div>
        {board && <details className={panel}>
          <summary className="cursor-pointer font-semibold">{t("Bộ lọc đã lưu", "Filter presets")}</summary>
          {board.presets.map(preset => <div className="flex flex-wrap items-center gap-2" key={preset.id}>
            <Button variant="outline" onClick={() => { selectQuery({ criteria: preset.criteria }); setDrill(undefined); }}>{preset.name} · {preset.scope}</Button>
            <Button variant="ghost" disabled={board.archived || (preset.scope === "BOARD" && boardRole === "MEMBER")}
              onClick={() => apply({ kind: "removePreset", id: preset.id })}>{t("Xóa", "Delete")}</Button>
          </div>)}
          {!board.archived && <form className="flex flex-wrap items-end gap-2" onSubmit={event => {
            event.preventDefault();
            if (apply({ kind: "preset", id: serial(), name: presetName, scope: presetScope, criteria: query.criteria ?? {} })) setPresetName("");
          }}>
            <Field label={t("Tên bộ lọc", "Preset name")}><input className={control} value={presetName} required maxLength={80} onChange={event => setPresetName(event.target.value)}/></Field>
            <Choice label={t("Phạm vi preset", "Preset scope")} value={boardRole === "MEMBER" ? "PERSONAL" : presetScope}
              options={[["PERSONAL", t("Cá nhân", "Personal")], ...(boardRole === "MEMBER" ? [] : [["BOARD", "Board"]] as const)]}
              change={value => setPresetScope(value as typeof presetScope)}/>
            <Button type="submit">{t("Lưu bộ lọc", "Save preset")}</Button>
          </form>}
        </details>}
        {board && !board.archived && <Button variant="outline" disabled={!visible.length}
          onClick={() => apply({ kind: "realtime", id: visible[0].id, due: state.date })}>{t("Mô phỏng cập nhật hạn", "Simulate due-date update")}</Button>}
        {board && view === "list" && !board.archived && <div className={panel}>
          <div className="flex flex-wrap items-center gap-2">
            <Button variant="outline" disabled={!visible.length} onClick={() => setPicked([...new Set([...validPicks, ...visible.map(task => task.id)])].slice(0, bulkLimit))}>
              {t("Chọn trang", "Select page")}
            </Button>
            <Button variant="ghost" disabled={!validPicks.length} onClick={() => setPicked([])}>{t("Bỏ chọn", "Clear selection")}</Button>
            <span aria-live="polite">{validPicks.length} / {bulkLimit}</span>
          </div>
          <div className={fields}>
            <Choice label={t("Thao tác hàng loạt", "Bulk action")} value={command.kind}
              options={[["move", t("Di chuyển", "Move")], ["assign", t("Giao việc", "Assign")], ["priority", t("Độ ưu tiên", "Priority")], ["archive", t("Lưu trữ", "Archive")]]}
              change={kind => setCommand(kind === "move" ? { kind, columnId: board.columns[0]?.id ?? "" } :
                kind === "assign" ? { kind, owner: "TL" } : kind === "priority" ? { kind, value: "high" } : { kind: "archive", archived: true })}/>
            {command.kind === "move" && <Choice label={t("Cột đích", "Destination column")} value={command.columnId}
              options={board.columns.map(column => [column.id, column.name])} change={columnId => setCommand({ kind: "move", columnId })}/>}
            {command.kind === "assign" && <Choice label={t("Người nhận", "Assign to")} value={command.owner}
              options={[["", t("Bỏ giao", "Unassign")], ["TL", "TL"], ["XL", "XL"], ["AL", "AL"]]} change={owner => setCommand({ kind: "assign", owner })}/>}
            {command.kind === "priority" && <Choice label={t("Ưu tiên mới", "New priority")} value={command.value}
              options={priorityOptions} change={value => setCommand({ kind: "priority", value: value as typeof command.value })}/>}
          </div>
          <label className="flex items-center gap-2"><input type="checkbox" checked={simulate} onChange={event => setSimulate(event.target.checked)}/>
            {t("Mô phỏng lỗi một task", "Simulate one task failing")}
          </label>
          <Button disabled={!validPicks.length} onClick={() => {
            try { setPending({ ...preview(state, board.id, validPicks, command), token: serial() }); setError(""); }
            catch (reason) { setError((reason as Error).message); }
          }}>{t("Xem trước", "Preview")}</Button>
          {results.length > 0 && <ul aria-live="polite" className="space-y-1">{results.map(result => <li key={result.id}>
            {result.id} · {result.ok ? result.warning ?? t("Thành công", "Succeeded") : errorText(result.error ?? "", t)}
          </li>)}</ul>}
        </div>}
        {!visible.length && <p role="status">{t("Không tìm thấy task.", "No matching tasks.")}</p>}
        {board && view === "board" ? <div className={fields}>
          {board.columns.map(column => <section className={panel} key={column.id}>
            <h3 className="font-semibold">{column.name}{column.wip !== null && ` · WIP ${column.wip}`}</h3>
            <ul className="space-y-2">{visible.filter(task => task.columnId === column.id).map(task => <li key={task.id}>{taskLink(task)}</li>)}</ul>
          </section>)}
        </div> : <ul className="divide-y rounded-lg border">
          {visible.map(task => <li className="flex items-start gap-2 p-2" key={task.id}>
            {board && !board.archived && <input className="mt-1 size-4 shrink-0" type="checkbox" aria-label={task.id}
              checked={validPicks.includes(task.id)} disabled={validPicks.length >= bulkLimit && !validPicks.includes(task.id)}
              onChange={event => setPicked(event.target.checked ? [...validPicks, task.id] : validPicks.filter(id => id !== task.id))}/>}
            <div>{taskLink(task)}<p className="text-xs text-muted-foreground">
              {boards.find(item => item.id === task.boardId)?.name} · {t(...priorityLabels[task.priority])} · {task.due ?? t("Chưa đặt hạn", "No due date")}
            </p></div>
          </li>)}
        </ul>}
        {board && drill ? <Button variant="outline" onClick={() => setDrill(undefined)}>{t("Quay lại bộ lọc", "Return to filters")}</Button> :
          <Pages page={page} total={result.total} size={query.size ?? 20} change={value => selectQuery({ page: value })}/>}
      </>}
    </>}
    <Dialog open={!!pending} onOpenChange={open => { if (!open) setPending(undefined); }}>
      {pending && <DialogContent>
        <DialogTitle>{t("Xem trước thao tác", "Preview bulk action")}</DialogTitle>
        <DialogDescription>{pending.boardName} · {pending.ids.length} {t("task", "tasks")} · {pending.command.kind}</DialogDescription>
        <div className="max-h-36 overflow-y-auto break-words">{pending.ids.join(", ")}</div>
        <Choice label={t("Mô phỏng quyền khi gửi", "Simulate permission on submit")}
          value={role(board?.workspaceId ?? "") ?? "none"}
          options={[["OWNER", "OWNER"], ["ADMIN", "ADMIN"], ["MEMBER", "MEMBER"], ["none", t("Mất quyền", "Access lost")]]}
          change={value => setState(current => ({ ...current, workspaces: current.workspaces.map(space =>
            space.id === board?.workspaceId ? { ...space, role: value === "none" ? undefined : value as Role } : space) }))}/>
        <Button onClick={confirm}>{t("Xác nhận", "Confirm")}</Button>
      </DialogContent>}
    </Dialog>
  </div>;
}
