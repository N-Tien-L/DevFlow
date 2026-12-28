import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { ArrowLeft, ClipboardList, Download, Settings, Trash2 } from "lucide-react";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { guardSettingsHistory } from "./history";
import type { WorkspaceFixture } from "../identity/contract";
import { field, Pagination, panel, WorkspaceError } from "./Members";
import {
  applyWorkspaceAction, auditPageSize, exportAudit, permits, readAudit, roleOf, sampleWorkspaces,
  type AuditFilters, type WorkspaceAction,
} from "./model";

const control = field + " w-full focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring";
const label = "grid min-w-0 gap-1.5 text-sm font-medium";
const auditColumns = "grid grid-cols-[3.25rem_minmax(0,1fr)_auto] items-center gap-x-3 @min-[38rem]:grid-cols-[minmax(4.5rem,.7fr)_minmax(0,2fr)_minmax(0,1.25fr)_minmax(6rem,.8fr)] @min-[38rem]:gap-x-4";

export type WorkspaceSettingsView = "general" | "audit";

export default function ReviewSettings({ kind }: { kind: WorkspaceSettingsView }) {
  const { t } = useGallery();
  const [spaces, setSpaces] = useState(sampleWorkspaces);
  const [id, setId] = useState("devflow");
  const [previous, setPrevious] = useState("");
  const [missing, setMissing] = useState(false);
  const workspace = spaces.find(item => item.id === id);
  function choose(next: string) {
    setMissing(!spaces.some(item => item.id === next));
    setId(next);
  }
  function apply(action: WorkspaceAction) {
    const changed = applyWorkspaceAction(workspace, action);
    setSpaces(current => changed ? current.map(item => item.id === id ? changed : item) : current.filter(item => item.id !== id));
    if (!changed) { setPrevious(id); setId(""); }
  }

  return <WorkspaceSettingsFrame kind={kind} backHref="#settings" gallery picker={kind === "audit" &&
    <label className="flex min-w-0 flex-wrap items-center gap-2 text-sm font-medium">
      {t("Workspace mẫu", "Preview workspace")}
      <select aria-label={t("Workspace mẫu", "Preview workspace")} className={field} value={id} onChange={event => choose(event.target.value)}>
        {spaces.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
      </select>
    </label>}>
    {kind === "audit" && <Audit key={id} workspace={workspace}/>}
    {kind === "general" && (workspace
      ? <General key={id} workspace={workspace} apply={apply} leave={() => setId("")}/>
      : <section className={panel + " space-y-3 p-4"}>
        {missing && <p role="alert">{t("Liên kết không còn khả dụng.", "Link no longer available.")}</p>}
        <h3 className="font-bold">{t("Chọn workspace", "Choose a workspace")}</h3>
        <div className="flex flex-wrap gap-2">
          {spaces.map(item => <Button variant="outline" key={item.id} onClick={() => choose(item.id)}>{item.name}</Button>)}
          {previous && <Button variant="outline" onClick={() => choose(previous)}>{t("Mở liên kết trước", "Open previous link")}</Button>}
        </div>
      </section>)}
  </WorkspaceSettingsFrame>;
}

export function WorkspaceSettingsFrame({ kind, backHref, gallery = false, picker, children }: {
  kind: WorkspaceSettingsView; backHref: string; gallery?: boolean; picker?: ReactNode; children: ReactNode;
}) {
  const { t } = useGallery();
  const Icon = kind === "general" ? Settings : ClipboardList;
  return <section className={`@container mx-auto min-w-0 space-y-5 py-2 ${kind === "general" ? "max-w-4xl" : "max-w-6xl"}`}
    data-workspace-review={kind}>
    <header className="space-y-3">
      <a href={backHref} onClick={event => { if (!allowSettingsNavigation()) event.preventDefault(); }}
        className="inline-flex items-center gap-1.5 rounded-sm text-sm font-medium text-muted-foreground hover:text-foreground hover:underline focus-visible:outline-2 focus-visible:outline-ring">
        <ArrowLeft className="size-3.5 shrink-0 rtl:rotate-180" aria-hidden="true"/>
        {gallery ? t("Cài đặt · Gallery", "Settings · Gallery") : t("Cài đặt", "Settings")}
      </a>
      <div className="flex flex-wrap items-center justify-between gap-4">
        <div className="flex min-w-0 items-center gap-3">
          <span className="grid size-10 shrink-0 place-items-center rounded-xl bg-primary/10 text-primary">
            <Icon size={20} aria-hidden="true"/>
          </span>
          <h2 className="min-w-0 text-2xl font-bold tracking-tight">
            {kind === "general" ? t("Cài đặt workspace", "Workspace settings") : t("Nhật ký workspace", "Workspace audit log")}
          </h2>
        </div>
        {picker}
      </div>
    </header>
    {children}
  </section>;
}

export function allowSettingsNavigation() {
  return window.dispatchEvent(new Event("workspace-settings-leave", { cancelable: true }));
}

export function General({ workspace, apply, leave }: { workspace: WorkspaceFixture; apply: (action: WorkspaceAction) => void; leave: () => void }) {
  const { t, product } = useGallery();
  const [name, setName] = useState(workspace.name);
  const [board, setBoard] = useState(workspace.access?.defaultBoardId ?? "");
  const [saved, setSaved] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [deleting, setDeleting] = useState(false);
  const [confirmation, setConfirmation] = useState("");
  const [error, setError] = useState("");
  const unavailable = useRef(true);
  const dirty = name !== workspace.name || board !== (workspace.access?.defaultBoardId ?? "");
  const owner = permits(roleOf(workspace), "delete");
  const discardMessage = t("Bỏ các thay đổi chưa lưu?", "Discard unsaved changes?");

  useLayoutEffect(() => {
    if (!dirty) return;
    const unguardHistory = guardSettingsHistory(discardMessage);
    const beforeUnload = (event: BeforeUnloadEvent) => { event.preventDefault(); event.returnValue = ""; };
    window.addEventListener("beforeunload", beforeUnload);
    const beforeNavigate = (event: Event) => {
      if (!window.confirm(discardMessage)) event.preventDefault();
    };
    window.addEventListener("workspace-settings-leave", beforeNavigate);
    return () => {
      unguardHistory();
      window.removeEventListener("beforeunload", beforeUnload);
      window.removeEventListener("workspace-settings-leave", beforeNavigate);
    };
  }, [dirty, discardMessage]);

  if (!permits(roleOf(workspace), "settings")) return <>
    <WorkspaceError code="forbidden"/>
    <Button variant="outline" onClick={leave}>{t("Chọn workspace", "Workspace picker")}</Button>
  </>;

  function execute(action: WorkspaceAction) {
    try {
      apply(action);
      setError("");
      if (action.kind === "settings") {
        setName(action.name.normalize("NFC").trim());
        setSaved(true);
      }
    } catch (reason) {
      setError((reason as Error).message);
    }
  }

  return <div className="min-w-0 space-y-4">
    <form className={panel + " grid gap-5 p-4 @min-[36rem]:p-5"} onSubmit={event => {
      event.preventDefault();
      execute({ kind: "settings", name, defaultBoardId: board || null });
    }}>
      <div className="grid gap-4 @min-[36rem]:grid-cols-2">
        <label className={label}>{t("Tên workspace", "Workspace name")}
          <input className={control} value={name} maxLength={100} onChange={event => { setName(event.target.value); setSaved(false); }}/>
        </label>
        <label className={label}>{t("Bảng mặc định", "Default board")}
          <select aria-label={t("Bảng mặc định", "Default board")} className={control} value={board} onChange={event => { setBoard(event.target.value); setSaved(false); }}>
            <option value="">{t("Không chọn", "No default")}</option>
            {workspace.boards.filter(item => !item.archived).map(item => <option value={item.id} key={item.id}>{item.name}</option>)}
          </select>
        </label>
      </div>
      <div className="flex flex-wrap items-center gap-2 border-t border-border/75 pt-4">
        <Button className="min-h-10" type="submit" disabled={!dirty}>{t("Lưu thay đổi", "Save changes")}</Button>
        <Button className="min-h-10" type="button" variant="outline" onClick={() => dirty ? setLeaving(true) : leave()}>{t("Chọn workspace", "Workspace picker")}</Button>
      </div>
      {saved && <p role="status">{t("Đã lưu cài đặt workspace.", "Workspace settings saved.")}</p>}
      {leaving && <div role="group" className="space-y-2 rounded-lg bg-muted/70 p-3 text-sm" aria-label={t("Thay đổi chưa lưu", "Unsaved changes")}>
        <p>{t("Workspace có thay đổi chưa lưu.", "This workspace has unsaved changes.")}</p>
        <div className="flex flex-wrap gap-2">
          <Button type="button" variant="outline" onClick={() => setLeaving(false)}>{t("Tiếp tục chỉnh sửa", "Keep editing")}</Button>
          <Button type="button" variant="destructive" onClick={leave}>{t("Bỏ thay đổi", "Discard changes")}</Button>
        </div>
      </div>}
    </form>
    {error && <WorkspaceError code={error}/>}
    {owner && <section className={panel + " space-y-4 border-destructive/25 p-4 @min-[36rem]:p-5"}>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0">
          <h3 className="flex items-center gap-2 font-semibold text-destructive">
            <Trash2 className="size-4 shrink-0" aria-hidden="true"/>{t("Xóa workspace", "Delete workspace")}
          </h3>
          <p className="mt-1 text-sm text-muted-foreground">
            {product
              ? t("Xóa vĩnh viễn workspace cùng toàn bộ board và công việc bên trong. Không thể hoàn tác.", "Permanently delete this workspace with all its boards and tasks. This cannot be undone.")
              : t("Xóa workspace mẫu và các bảng trong phiên Gallery này.", "Remove the sample workspace and its boards from this Gallery session.")}
          </p>
        </div>
        {!deleting && <Button className="min-h-10" variant="destructive" disabled={dirty} onClick={() => setDeleting(true)}>
          {t("Xóa workspace", "Delete workspace")}
        </Button>}
      </div>
      {deleting && <form className="grid gap-3" onSubmit={event => {
          event.preventDefault();
          execute({ kind: "delete", name: confirmation, unavailable: unavailable.current });
          unavailable.current = false;
        }}>
          <label className={label}>{t("Xác nhận tên workspace", "Confirm workspace name")}
            <input className={control + " max-w-md"} value={confirmation} onChange={event => setConfirmation(event.target.value)}/>
          </label>
          <div className="flex flex-wrap gap-2">
            <Button type="submit" variant="destructive" disabled={confirmation.normalize("NFC") !== workspace.name.normalize("NFC")}>
              {t("Xác nhận xóa", "Confirm deletion")}
            </Button>
            <Button type="button" variant="outline" onClick={() => { setConfirmation(""); setError(""); setDeleting(false); }}>{t("Huỷ", "Cancel")}</Button>
          </div>
        </form>}
    </section>}
  </div>;
}

export function Audit({ workspace }: { workspace?: WorkspaceFixture }) {
  const { t } = useGallery();
  const [filters, setFilters] = useState<AuditFilters>({});
  const [page, setPage] = useState(0);
  const [scenario, setScenario] = useState<"ready" | "busy" | "limit" | "forbidden" | "load">("ready");
  const [wait, setWait] = useState(0);
  const [error, setError] = useState("");
  const [busy, setBusy] = useState(false);
  const pending = useRef<number | undefined>(undefined);
  useEffect(() => () => window.clearTimeout(pending.current), []);
  useEffect(() => {
    if (!wait) return;
    const timer = window.setTimeout(() => setWait(wait - 1), 1000);
    return () => window.clearTimeout(timer);
  }, [wait]);
  if (!workspace?.access || !permits(roleOf(workspace), "audit")) return <WorkspaceError code="forbidden"/>;
  const invalidRange = !!filters.from && !!filters.to && filters.from > filters.to;
  const failed = scenario === "load";
  const result = invalidRange || failed ? { total: 0, events: [] } : readAudit(workspace, filters, page);
  const actions = [...new Set(workspace.access.audit.filter(event => !filters.source || filters.source === event.source).map(event => event.action))];
  function update(key: keyof AuditFilters, value: string) {
    setFilters(previous => ({ ...previous, [key]: value, ...(key === "source" ? { action: "" } : {}) }));
    setPage(0);
    setError("");
  }
  function download(format: "csv" | "json") {
    if (pending.current !== undefined || invalidRange || wait) return;
    setBusy(true);
    setError("");
    pending.current = window.setTimeout(() => {
      try {
        const data = exportAudit(workspace, filters, format, scenario === "load" ? "ready" : scenario);
        const url = URL.createObjectURL(new Blob([data], { type: format === "csv" ? "text/csv;charset=utf-8" : "application/json" }));
        const link = document.createElement("a");
        link.download = "workspace-audit." + format;
        link.href = url;
        link.click();
        window.setTimeout(() => URL.revokeObjectURL(url), 500);
      } catch (reason) {
        setError((reason as Error).message);
        // Rate limits and a busy exporter answer with Retry-After.
        if ((reason as Error).message === "busy") setWait(5);
      } finally {
        pending.current = undefined;
        setBusy(false);
      }
    }, 200);
  }

  function actionLabel(action: string) {
    const labels: Record<string, string> = {
      WORKSPACE_SETTINGS_UPDATED: t("Cập nhật cài đặt workspace", "Workspace settings updated"),
      BOARD_UPDATED: t("Cập nhật bảng", "Board updated"),
      WORKSPACE_INVITATION_CREATED: t("Tạo lời mời", "Invitation created"),
      WORKSPACE_INVITATION_REVOKED: t("Thu hồi lời mời", "Invitation revoked"),
      WORKSPACE_MEMBER_ROLE_CHANGED: t("Đổi vai trò thành viên", "Member role changed"),
      WORKSPACE_MEMBER_REMOVED: t("Xóa thành viên", "Member removed"),
      WORKSPACE_OWNERSHIP_TRANSFERRED: t("Chuyển quyền sở hữu", "Ownership transferred"),
    };
    return labels[action] ?? action;
  }

  return <div className="min-w-0 space-y-4">
    <div className={panel}>
      <fieldset aria-label={t("Bộ lọc nhật ký", "Audit filters")}
        className="grid min-w-0 grid-cols-2 gap-3 px-4 py-4 @min-[30rem]:grid-cols-3 @min-[38rem]:gap-4 @min-[38rem]:px-5 @min-[53rem]:grid-cols-[minmax(0,1fr)_minmax(0,1.65fr)_minmax(0,1.35fr)_minmax(0,1.1fr)_minmax(0,1.1fr)]"
        disabled={busy}>
        <label className={label}>{t("Nguồn", "Source")}
          <select aria-label={t("Nguồn", "Source")} className={control} value={filters.source ?? ""} onChange={event => update("source", event.target.value)}>
            <option value="">{t("Tất cả", "All")}</option><option>AUTH</option><option>BOARD</option>
          </select>
        </label>
        <label className={label}>{t("Hành động", "Action")}
          <select aria-label={t("Hành động", "Action")} className={control} value={filters.action ?? ""} onChange={event => update("action", event.target.value)}>
            <option value="">{t("Tất cả", "All")}</option>{actions.map(action => <option value={action} key={action}>{actionLabel(action)}</option>)}
          </select>
        </label>
        <label className={label + " col-span-2 @min-[30rem]:col-span-1"}>{t("Người thực hiện", "Actor")}
          <select aria-label={t("Người thực hiện", "Actor")} className={control} value={filters.actor ?? ""} onChange={event => update("actor", event.target.value)}>
            <option value="">{t("Tất cả", "All")}</option>
            {workspace.access.members.map(member => <option value={member.id} key={member.id}>{member.name}</option>)}
          </select>
        </label>
        <label className={label}>{t("Từ ngày", "From")}
          <input type="date" className={control} value={filters.from ?? ""} onChange={event => update("from", event.target.value)}/>
        </label>
        <label className={label}>{t("Đến ngày", "To")}
          <input type="date" className={control} value={filters.to ?? ""} onChange={event => update("to", event.target.value)}/>
        </label>
      </fieldset>
      <div className="flex flex-wrap items-end justify-between gap-3 border-t border-border/75 px-4 py-3 @min-[38rem]:px-5">
        <DemoOnly><label className={label + " w-full @min-[30rem]:w-auto"}>{t("Kịch bản xuất", "Export scenario")}
          <select aria-label={t("Kịch bản xuất", "Export scenario")} className={control} value={scenario} onChange={event => setScenario(event.target.value as typeof scenario)}>
            <option value="ready">{t("Bình thường", "Normal")}</option><option value="busy">{t("Bận", "Busy")}</option>
            <option value="limit">{t("Vượt giới hạn", "Limit exceeded")}</option><option value="forbidden">403</option>
            <option value="load">{t("Lỗi tải danh sách", "List load error")}</option>
          </select>
        </label></DemoOnly>
        <div className="flex flex-wrap items-center gap-2" role="group" aria-label={t("Định dạng xuất", "Export format")}>
          <Button className="min-h-10" variant="outline" disabled={busy || invalidRange || wait > 0} onClick={() => download("csv")}>
            <Download aria-hidden="true"/>CSV
          </Button>
          <Button className="min-h-10" variant="outline" disabled={busy || invalidRange || wait > 0} onClick={() => download("json")}>
            <Download aria-hidden="true"/>JSON
          </Button>
          {wait > 0 && <p data-export-wait className="text-sm text-muted-foreground tabular-nums">{t(`Thử lại sau ${wait} giây`, `Try again in ${wait}s`)}</p>}
          {busy && <p className="text-sm text-muted-foreground" role="status">{t("Đang xuất…", "Exporting…")}</p>}
        </div>
      </div>
    </div>
    {failed && <div role="alert" data-audit-error className="flex flex-wrap items-center justify-between gap-3 rounded-lg bg-destructive/10 p-3 text-sm text-destructive">
      {t("Không tải được nhật ký. Bộ lọc vẫn được giữ.", "Could not load the audit log. Your filters are kept.")}
      <Button size="sm" variant="outline" onClick={() => setScenario("ready")}>{t("Tải lại", "Reload")}</Button>
    </div>}
    {(invalidRange || error) && <WorkspaceError code={invalidRange ? "invalid-range" : error}/>}
    <div className={panel}>
      <div role="table" aria-label={t("Sự kiện workspace", "Workspace events")}>
        <div role="rowgroup" className="sr-only @min-[38rem]:not-sr-only">
          <div role="row" className={auditColumns + " rounded-t-xl border-b bg-muted/60 px-5 py-3 text-xs font-semibold text-muted-foreground"}>
            <span role="columnheader">{t("Nguồn", "Source")}</span>
            <span role="columnheader">{t("Hành động", "Action")}</span>
            <span role="columnheader">{t("Người thực hiện", "Actor")}</span>
            <span role="columnheader" className="text-end">{t("Thời gian", "Date")}</span>
          </div>
        </div>
        <div role="rowgroup" className="divide-y">
          {result.events.map(event => <div role="row" className={auditColumns + " gap-y-2 px-4 py-3.5 text-sm @min-[38rem]:px-5"}
            data-event-id={event.id} key={event.id}>
            <span role="cell" className="min-w-0">
              <span className={`inline-flex rounded-md px-2 py-0.5 font-mono text-xs font-semibold ${event.source === "AUTH" ? "bg-primary/10 text-primary" : "bg-muted text-muted-foreground"}`}>
                {event.source}
              </span>
            </span>
            <span role="cell" className="col-span-2 min-w-0 font-medium wrap-anywhere @min-[38rem]:col-span-1" title={event.action}>{actionLabel(event.action)}</span>
            <span role="cell" className="col-span-2 min-w-0 wrap-anywhere text-muted-foreground @min-[38rem]:col-span-1">
              {workspace.access?.members.find(member => member.id === event.actor)?.name ?? event.actor}
            </span>
            <span role="cell" className="min-w-0 text-end text-xs text-muted-foreground tabular-nums @min-[38rem]:text-sm">
              <time dateTime={event.occurredAt}>{event.occurredAt.slice(0, 10)}</time>
            </span>
          </div>)}
        </div>
      </div>
      {result.total === 0 && !invalidRange && !failed &&
        <p className="px-4 py-6 text-center text-sm text-muted-foreground">{t("Không có sự kiện phù hợp.", "No matching events.")}</p>}
      <Pagination page={page} last={Math.ceil(result.total / auditPageSize) - 1} change={setPage}/>
    </div>
  </div>;
}
