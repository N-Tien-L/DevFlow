import { priorityLabels } from "./automationLabels";
import { useId, useRef, useState, type ReactNode } from "react";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Dialog, DialogContent, DialogClose, DialogDescription, DialogTitle, DialogTrigger } from "@/components/ui/dialog";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { ErrorText, errorText } from "../errors";
import { boardFor, type Scope } from "../contract";
import { path } from "../routes";
import { BoardSettings, Choice, Field, FilterFields, Pages, Progress } from "./Review";
import { BoardCustomFieldsManager } from "./CustomFieldsUi";
import { BoardExportPanel } from "./ExportMenu";
import { ArchivedCardsDrawer, BoardLabelsManager, CreateTaskFullDialog } from "./TaskOpsUi";
import { NotificationMuteMenu } from "@/product/notifications-settings/NotificationMuteMenu";
import { bulkLimit, list, preview, priorities, statuses, type Action, type Command, type Query, type Sort, type State } from "./model";
import type { BoardWork } from "./session";

type Board = State["boards"][number];
const fields = "grid grid-cols-[repeat(auto-fit,minmax(min(100%,9rem),1fr))] gap-3";

function Panel({ title, children }: { title: string; children: ReactNode | ((close: () => void) => ReactNode) }) {
  const [open, setOpen] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  return <Dialog open={open} onOpenChange={setOpen}>
    <DialogTrigger asChild><Button variant="outline" size="sm">{title}</Button></DialogTrigger>
    <DialogContent className="max-h-[90dvh] gap-4 overflow-y-auto p-4 sm:max-w-xl sm:p-6" aria-describedby={undefined}
      onOpenAutoFocus={event => { event.preventDefault(); heading.current?.focus(); }}>
      <DialogTitle ref={heading} tabIndex={-1} className="pr-6 text-lg font-semibold outline-none">{title}</DialogTitle>
      {typeof children === "function" ? children(() => setOpen(false)) : children}
    </DialogContent>
  </Dialog>;
}

export function BoardControls({ work, board, drill }: { work: BoardWork; board: Board; drill: (ids: string[]) => void }) {
  const { t } = useGallery();
  const prefix = useId();
  const sequence = useRef(0);
  const serial = () => prefix + "-" + ++sequence.current;
  const [name, setName] = useState("");
  const [scope, setScope] = useState<"PERSONAL" | "BOARD">("PERSONAL");
  const [error, setError] = useState("");
  const [createOpen, setCreateOpen] = useState(false);
  const canShare = work.state.workspaces.some(space => space.id === board.workspaceId && (space.role === "ADMIN" || space.role === "OWNER"));
  const criteria = work.filters[board.id] ?? {};
  const boardLabelDefs = work.labelsDeps.labels.filter(l => l.boardId === board.id);
  const labels = boardLabelDefs.length
    ? boardLabelDefs.map(l => l.name).sort()
    : [...new Set(work.state.tasks.filter(task => task.boardId === board.id).map(task => task.tag))].sort();
  const archivedCount = work.state.tasks.filter(task => task.boardId === board.id && task.archived).length;
  function apply(action: Action) {
    try {
      work.apply(board.id, action);
      setError("");
      return true;
    } catch (reason) {
      setError((reason as Error).message);
      return false;
    }
  }
  const errorText = error && <p role="alert" className="text-sm text-destructive"><ErrorText code={error}/></p>;
  return <div className="flex flex-wrap items-center gap-2">
    {board.archived && <p role="status">{t("Board lưu trữ · Chỉ đọc", "Archived board · Read only")}</p>}
    <Panel title={t("Cài đặt board", "Board settings")}>
      <BoardSettings expanded board={board} apply={apply} serial={serial}/>
      {errorText}
    </Panel>
    <Panel title={t("Bộ lọc", "Filters")}>
      <section className="space-y-2">
        <div className={fields}><FilterFields board boardLabels={labels} criteria={criteria} change={value => work.setCriteria(board.id, value)}/></div>
        <Button size="sm" variant="outline" onClick={() => work.setCriteria(board.id, {})}>{t("Xóa bộ lọc", "Reset filters")}</Button>
      </section>
      <section className="space-y-3 border-t pt-4">
        <h3 className="font-semibold">{t("Bộ lọc đã lưu", "Saved presets")}</h3>
      {board.presets.map(preset => <div key={preset.id} className="flex flex-wrap items-center gap-2">
        <Button variant="outline" onClick={() => work.setCriteria(board.id, preset.criteria)}>{preset.name}</Button>
        <Button variant="ghost" disabled={board.archived || (!canShare && preset.scope === "BOARD")}
          onClick={() => apply({ kind: "removePreset", id: preset.id })}>{t("Xóa", "Delete")}</Button>
      </div>)}
      {!board.archived && <form className="space-y-3 rounded-xl border bg-muted/25 p-3" onSubmit={event => {
        event.preventDefault();
        if (apply({ kind: "preset", id: serial(), scope: canShare ? scope : "PERSONAL", name, criteria })) setName("");
      }}>
        <Field label={t("Tên bộ lọc", "Preset name")}><Input required maxLength={80} value={name} onChange={event => setName(event.target.value)}/></Field>
        <Choice label={t("Phạm vi preset", "Preset scope")} value={canShare ? scope : "PERSONAL"}
          options={[["PERSONAL", t("Cá nhân", "Personal")], ...(canShare ? [["BOARD", "Board"]] as const : [])]}
          change={value => setScope(value as typeof scope)}/>
        <Button>{t("Lưu bộ lọc", "Save preset")}</Button>
      </form>}
      </section>
      {!board.archived && <DemoOnly><Button size="sm" variant="ghost" className="justify-self-start text-muted-foreground" onClick={() => {
        const task = list(work.state, { boardId: board.id, criteria, size: 1 }).rows[0];
        if (task) apply({ kind: "realtime", id: task.id, due: work.state.date });
      }}>{t("Mô phỏng cập nhật hạn", "Simulate due-date update")}</Button></DemoOnly>}
      {errorText}
    </Panel>
    <Panel title={t("Tiến độ và lịch sử", "Progress and activity")}>
      {close => <Progress state={work.state} boardId={board.id} drill={ids => { close(); drill(ids); }}/>}
    </Panel>
    <Panel title={t("Trường tùy chỉnh", "Custom fields")}>
      <BoardCustomFieldsManager work={work} boardId={board.id}/>
    </Panel>
    <Panel title={t("Xuất board", "Export board")}>
      <BoardExportPanel work={work} boardId={board.id}/>
    </Panel>
    <Panel title={t("Nhãn", "Labels")}>
      <BoardLabelsManager work={work} boardId={board.id}/>
    </Panel>
    <Panel title={t(`Đã lưu trữ (${archivedCount})`, `Archived (${archivedCount})`)}>
      <ArchivedCardsDrawer work={work} boardId={board.id}/>
    </Panel>
    <NotificationMuteMenu workspaceId={board.workspaceId} boardId={board.id} scope="BOARD" compact />
    {!board.archived && <>
      <Button size="sm" variant="default" onClick={() => setCreateOpen(true)}>{t("Tạo chi tiết", "New detailed task")}</Button>
      <CreateTaskFullDialog work={work} boardId={board.id} open={createOpen} onOpenChange={setCreateOpen}/>
    </>}
  </div>;
}

export function BulkControls({ work, board, ids, complete }: { work: BoardWork; board: Board; ids: string[]; complete: (ids: string[]) => void }) {
  const { t } = useGallery();
  const [command, setCommand] = useState<Command>({ kind: "archive", archived: true });
  const [error, setError] = useState("");
  const [results, setResults] = useState<State["receipts"][string]["results"]>([]);
  const [pending, setPending] = useState<(ReturnType<typeof preview> & { token: string })>();
  const sending = useRef(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);
  const [failOne, setFailOne] = useState(false);
  if (board.archived) return null;
  function confirm() {
    if (!pending || sending.current) return;
    sending.current = true;
    try {
      const next = work.apply(pending.boardId, { kind: "bulk", ...pending,
        unavailableId: failOne ? pending.ids.at(-1) : undefined });
      const response = next.receipts[pending.token].results;
      setResults(response);
      complete(response.filter(item => item.ok).map(item => item.id));
      setError("");
      setFailOne(false);
    } catch (reason) { setError((reason as Error).message); }
    setPending(undefined);
  }
  return <div className={ids.length || results.length || error ? "space-y-2" : undefined}>
    {!!ids.length && <div className="flex flex-wrap items-end gap-2">
      <Choice label={t("Thao tác hàng loạt", "Bulk action")} value={command.kind}
        options={[["archive", t("Lưu trữ", "Archive")], ["move", t("Di chuyển", "Move")], ["assign", t("Giao việc", "Assign")], ["priority", t("Độ ưu tiên", "Priority")]]}
        change={kind => setCommand(kind === "move" ? { kind, columnId: board.columns[0]?.id ?? "" } :
          kind === "assign" ? { kind, owner: "TL" } : kind === "priority" ? { kind, value: "high" } : { kind: "archive", archived: true })}/>
      {command.kind === "move" && <Choice label={t("Cột đích", "Destination column")} value={command.columnId}
        options={board.columns.map(column => [column.id, column.name])} change={columnId => setCommand({ kind: "move", columnId })}/>}
      {command.kind === "assign" && <Choice label={t("Người nhận", "Assign to")} value={command.owner}
        options={[["", t("Bỏ giao", "Unassign")], ["TL", "TL"], ["XL", "XL"], ["AL", "AL"]]} change={owner => setCommand({ kind: "assign", owner })}/>}
      {command.kind === "priority" && <Choice label={t("Ưu tiên mới", "New priority")} value={command.value}
        options={priorities.map(value => [value, value])} change={value => setCommand({ kind: "priority", value: value as typeof command.value })}/>}
      <Button ref={trigger} size="sm" disabled={ids.length > bulkLimit} onClick={() => {
        try {
          setPending({ ...preview(work.state, board.id, ids, command), token: crypto.randomUUID() });
          sending.current = false;
          setError("");
        } catch (reason) { setError((reason as Error).message); }
      }}>{t("Xem trước", "Preview")}</Button>
      <span className="text-xs">{ids.length}/{bulkLimit}</span>
    </div>}
    {error && <p role="alert"><ErrorText code={error}/></p>}
    {!!results.length && <ul role="status" className="divide-y rounded-lg border px-3 text-sm">
      {results.map(result => <li key={result.id} title={result.error ?? result.warning}
        className={result.ok ? "py-1.5" : "py-1.5 text-destructive"}>
        {result.id} · {result.warning === "WIP_EXCEEDED" ? t("Đã chuyển, vượt WIP", "Moved, WIP exceeded")
          : result.ok ? t("Thành công", "Succeeded")
            : result.error === "TEMPORARILY_UNAVAILABLE" ? t("Tạm thời thất bại · Có thể thử lại", "Temporarily unavailable · Retry available")
            : errorText(result.error ?? "", t)}
      </li>)}
    </ul>}
    <Dialog open={!!pending} onOpenChange={open => { if (!open) setPending(undefined); }}>
      {pending && <DialogContent className="max-h-[90dvh] gap-4 overflow-y-auto p-4 sm:max-w-md sm:p-6"
        onOpenAutoFocus={event => { event.preventDefault(); cancel.current?.focus(); }}
        onCloseAutoFocus={event => { if (trigger.current) { event.preventDefault(); trigger.current.focus(); } }}>
        <div className="space-y-1 pr-6">
          <DialogTitle className="text-lg font-semibold">{t("Xem trước thao tác", "Preview bulk action")}</DialogTitle>
          <DialogDescription>
            {pending.boardName} · {pending.ids.length} {t("task", pending.ids.length === 1 ? "task" : "tasks")} · {{
              archive: t("Lưu trữ", "Archive"), move: t("Di chuyển", "Move"),
              assign: t("Giao việc", "Assign"), priority: t("Đổi ưu tiên", "Change priority"),
            }[pending.command.kind]}
          </DialogDescription>
        </div>
        <ul className="flex max-h-36 flex-wrap gap-1.5 overflow-y-auto rounded-xl border bg-muted/35 p-3"
          aria-label={t("Task sẽ thay đổi", "Affected tasks")}>
          {pending.ids.map(id => <li key={id} className="rounded-md border bg-background px-2 py-1 text-xs font-medium tabular-nums">{id}</li>)}
        </ul>
        <DemoOnly><label className="flex min-h-9 items-center gap-2 text-sm text-muted-foreground">
          <input className="size-4 accent-primary" type="checkbox" checked={failOne} onChange={event => setFailOne(event.target.checked)}/>
          {t("Mô phỏng lỗi một task", "Simulate one task failing")}
        </label></DemoOnly>
        <div className="flex flex-wrap justify-end gap-2 border-t pt-3">
          <DialogClose asChild><Button ref={cancel} variant="outline">{t("Hủy", "Cancel")}</Button></DialogClose>
          <Button onClick={confirm}>{t("Xác nhận", "Confirm")}</Button>
        </div>
      </DialogContent>}
    </Dialog>
  </div>;
}

export function MyTasks({ work, open }: { work: BoardWork; open: (id: string, scope: Scope) => void }) {
  const { t, title, date, status } = useGallery();
  const [query, setQuery] = useState<Query>({ mine: true, sort: "due", size: 20 });
  const patch = (value: Partial<Query>) => setQuery(previous => ({ ...previous, page: 0, ...value }));
  const any = ["", t("Tất cả", "Any")] as const;
  let result: ReturnType<typeof list> = { rows: [], total: 0 };
  let error = "";
  let page = query.page ?? 0;
  try {
    result = list(work.state, query);
    page = Math.min(page, Math.max(0, Math.ceil(result.total / 20) - 1));
    if (page !== query.page && query.page) result = list(work.state, { ...query, page });
  } catch (reason) { error = (reason as Error).message; }
  return <section className="min-w-0 space-y-4">
    <h2 className="text-2xl font-bold">{t("Việc của tôi", "My Tasks")}</h2>
    <div className={fields}>
      <Choice label="Workspace" value={query.workspaceId ?? ""} options={[any, ...work.state.workspaces.filter(space => space.role).map(space => [space.id, space.name] as const)]}
        change={workspaceId => patch({ workspaceId: workspaceId || undefined })}/>
      <FilterFields criteria={query.criteria ?? {}} change={criteria => patch({ criteria })}/>
      <Choice label={t("Trạng thái", "Status")} value={query.status ?? ""} options={[any, ...statuses.map(value => [value, value] as const)]}
        change={value => patch({ status: (value || undefined) as Query["status"] })}/>
      <Field label={t("Hạn từ", "Due from")}><Input type="date" value={query.dueFrom ?? ""} onChange={event => patch({ dueFrom: event.target.value })}/></Field>
      <Field label={t("Hạn đến", "Due to")}><Input type="date" value={query.dueTo ?? ""} onChange={event => patch({ dueTo: event.target.value })}/></Field>
      <Choice label={t("Sắp xếp", "Sort")} value={query.sort ?? "due"}
        options={[["due", t("Hạn", "Due")], ["priority", t("Độ ưu tiên", "Priority")], ["status", t("Trạng thái", "Status")]]}
        change={sort => patch({ sort: sort as Sort })}/>
      <Choice label={t("Thứ tự", "Order")} value={query.descending ? "desc" : "asc"}
        options={[["asc", t("Tăng dần", "Ascending")], ["desc", t("Giảm dần", "Descending")]]}
        change={value => patch({ descending: value === "desc" })}/>
    </div>
    {error ? <p role="alert"><ErrorText code={error}/></p> : <>
      {!result.rows.length && <p role="status">{t("Không tìm thấy task.", "No matching tasks.")}</p>}
      <ul className="divide-y rounded-xl border bg-card">{result.rows.map(task => {
        const board = work.state.boards.find(item => item.id === task.boardId)!;
        const scope = (Object.keys(boardFor) as Scope[]).find(key => boardFor[key] === board.id)!;
        return <li key={task.id} className="flex flex-wrap items-center justify-between gap-2 px-3 py-2">
          <div className="min-w-0">
            <button className="break-words text-left font-medium hover:underline" onClick={() => open(task.id, scope)}>
              {task.id} · {title(task)}
            </button>
            <p className="text-xs text-muted-foreground">{status(task.column)} · {t(...priorityLabels[task.priority])} · {date(task.due)}</p>
          </div>
          <a className="text-sm text-primary underline" href={path("board", scope)}>{board.name}</a>
        </li>;
      })}</ul>
      <Pages page={page} total={result.total} size={20} change={value => patch({ page: value })}/>
    </>}
  </section>;
}
