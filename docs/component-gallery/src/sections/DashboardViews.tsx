import { useRef, useState, type ReactNode } from "react";
import {
  ArrowUpRight, Check, ChevronDown, CircleAlert, GitPullRequest, ListChecks,
  Pin, SlidersHorizontal, Sparkles, Users, Activity, CalendarDays,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { columns, today, type Task } from "@/fixtures";
import { DemoOnly } from "@/product/demo-mode";
import { DashboardPanelScope, useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { failureLabel } from "./failure";
import { teamMembers } from "./shared";
import { TaskPanel } from "./TeamReview";
import { reviews } from "./dashboardReviews";
import { statusTone } from "./kiboDates";
import { pipelineRun } from "./PipelineEvidence";

type Variant = "a" | "b" | "c";
const box = "@container/panel min-w-0 rounded-xl border bg-card p-4 shadow-xs";
const item = "min-w-0 rounded-lg text-left transition-colors hover:bg-muted focus-visible:outline-2 focus-visible:outline-ring";
const label = "text-xs font-medium text-muted-foreground";

function Heading({icon: Icon, children, action}: {
  icon: typeof Pin; children: ReactNode; action?: ReactNode;
}) {
  return <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
    <h3 className="flex items-center gap-2 text-base font-bold"><Icon className="size-4 text-muted-foreground" />{children}</h3>
    {action}
  </div>;
}

function usePreference(key: string) {
  const { settings, setSettings } = useGallery();
  const id = "dashboard."+key;
  return [settings[id] === "yes", () => setSettings(s => ({ ...s, [id]: s[id] === "yes" ? "no" : "yes" }))] as const;
}

const dueToday = (task: Task) => task.due === today && task.column !== "done";

function WorkRow({task, personal}: {task: Task; personal: boolean}) {
  const {t, title, openTask, status, date} = useGallery();
  const [pinned, toggle] = usePreference("pin."+task.id);
  const urgent = task.column !== "done" && task.due && task.due <= today;
  return <div data-work={task.id} className="flex items-center gap-1 border-b last:border-0">
    <button className={cn(item, "flex flex-1 items-start gap-2 py-3 px-1")} onClick={() => openTask(task.id)}>
      <span className="mt-1.5 size-2 shrink-0 rounded-full" style={{background:statusTone[task.column]}}/>
      <span className="min-w-0 flex-1">
        <span className="block text-sm font-semibold wrap-anywhere">{title(task)}</span>
        <span className={cn(label,"mt-1 flex flex-wrap items-center gap-x-2 gap-y-1")}>
          <span className="font-mono">{task.id}</span>
          {!personal && <span>{task.owner}</span>}
          <span>{status(task.column)}</span>
          <span className={urgent ? "font-bold text-destructive" : ""}>
            {task.due === today ? t("Hôm nay", "Today") : date(task.due)}
          </span>
        </span>
      </span>
    </button>
    {personal && <Button size="icon" className="size-11 shrink-0" variant="ghost"
      aria-label={(pinned ? t("Bỏ ghim ","Unpin ") : t("Ghim ","Pin "))+task.id} aria-pressed={pinned} onClick={toggle}>
      <Pin className={pinned ? "fill-primary text-primary" : "text-muted-foreground"} />
    </Button>}
  </div>;
}

function WorkList({personal, filter, clear}: {personal:boolean; filter:string; clear:()=>void}) {
  const {t,tasks,settings,status} = useGallery();
  const [showAll,setShowAll] = useState(false);
  const [scope,setScope] = useState("open");
  const pinned = (task:Task) => Number(settings["dashboard.pin."+task.id] === "yes");
  const owner = teamMembers.find(m => m.initials === filter);
  const name = columns.find(c => c === filter);
  const rows = tasks.filter(task => {
    if (!personal && filter === "today") return dueToday(task);
    if (!personal) return !filter || (owner ? task.owner === filter : task.column === filter);
    if (task.owner !== "TL" || task.column === "done") return false;
    if (scope === "due") return task.due && task.due <= today;
    if (scope === "pinned") return pinned(task);
    return true;
  }).sort((a,b) => (personal ? pinned(b)-pinned(a) : 0) || (a.due ?? "z").localeCompare(b.due ?? "z"));
  return <section className={box}>
    <Heading icon={ListChecks} action={personal ?
      <select className="h-9 rounded-lg border bg-background px-2 text-sm" aria-label={t("Lọc việc của tôi","Filter my work")}
        value={scope} onChange={e=>setScope(e.target.value)}>
        <option value="open">{t("Đang mở","Open")}</option>
        <option value="due">{t("Đến hạn","Due by today")}</option>
        <option value="pinned">{t("Đã ghim","Pinned")}</option>
      </select> : filter && <Button size="sm" variant="outline" onClick={clear}>{t("Xoá lọc","Clear filter")}</Button>}>
      {personal ? t("Việc của tôi","My work") : filter === "today" ? t("Đến hạn hôm nay","Due today") : owner?.name ?? (name ? status(name) : t("Việc trong sprint","Sprint tasks"))}
      <span className={label}>{rows.length}</span>
    </Heading>
    {(showAll ? rows : rows.slice(0,6)).map(task=><WorkRow key={task.id} task={task} personal={personal}/>)}
    {rows.length > 6 && <Button variant="ghost" className="mt-2 w-full" aria-expanded={showAll} onClick={()=>setShowAll(!showAll)}>
      {showAll ? t("Thu gọn","Show less") : t("Hiện thêm "+(rows.length-6)+" việc","Show "+(rows.length-6)+" more")}
    </Button>}
    {!rows.length && <p role="status" className="py-5 text-sm text-muted-foreground">{t("Không có việc khớp bộ lọc.","No matching work.")}</p>}
  </section>;
}

function Incident() {
  const {t, settings, select, go, openTask, failure, product, tasks} = useGallery();
  const done = failure.phase==="resolved";
  const run = pipelineRun(failure, t);
  const pending = product && run.pending;
  const Status = product ? run.Icon : done ? Check : CircleAlert;
  const count = Object.entries(settings).filter(([key,v])=>key.startsWith("T-201:suggest") && v==="accept").length;
  if (product && !tasks.some(task=>task.id==="T-201")) return null;
  return <section className={cn("flex flex-wrap items-center justify-between gap-3 rounded-xl border p-4", !done && !pending && "border-destructive/30 bg-destructive/5")}>
    <div className="min-w-0">
      <h3 className={cn("flex items-center gap-2 text-sm font-bold", product ? run.tone : done ? "text-(--success)" : "text-destructive")}>
        <Status className="size-4"/>
        {product ? run.id + " " + run.state : done ? t("CI #882 đã giải quyết","CI #882 resolved") : t("CI #882 thất bại","CI #882 failed")} · PR #142</h3>
      <p className="mt-1 text-sm font-semibold">{t("Thẻ về sai cột sau khi kết nối lại","Card returns to the wrong column after reconnect")}</p>
      <p className={cn(label,"mt-1 wrap-anywhere")}>board-sync.test.ts · {failureLabel(failure,t)} · {teamMembers.find(m=>m.initials===failure.owner)?.name ?? t("Hàng đợi","Queue")}{count > 0 && " · " + t(count+" mục đã thêm vào checklist",count+" items added to checklist")}</p>
    </div>
    <div className="flex flex-wrap gap-2">
      <Button variant="outline" onClick={()=>openTask("T-201")}>T-201 <ArrowUpRight/></Button>
      <Button onClick={()=>{ select("T-201"); go("triage"); }}><Sparkles/>{t("Phân tích bằng AI","Analyze with AI")}</Button>
    </div>
  </section>;
}

function Reviews() {
  const { t, tasks, title, openTask, settings, setSettings } = useGallery();
  const [expanded, setExpanded] = useState<number>();
  const seen = (id:number) => settings["dashboard.pr."+id] === "yes";
  const pending = reviews.filter(pr=>!seen(pr.id)).length;
  return <section className={box}>
    <Heading icon={GitPullRequest} action={<span className={label}>{pending} {t("chưa xem","unseen")}</span>}>
      {t("Chờ tôi review","My review queue")}
    </Heading>
    {reviews.map(pr=>{
      const task = tasks.find(task=>task.id===pr.task);
      if (!task) return null;
      const active = expanded === pr.id;
      return <div key={pr.id} className="border-b last:border-0">
        <button aria-expanded={active} className={cn(item,"flex w-full items-center gap-2 p-2")} onClick={()=>setExpanded(active ? undefined : pr.id)}>
          <span className="min-w-0 flex-1">
            <span className="block text-sm font-semibold">PR #{pr.id} · {title(task)}</span>
            <span className={cn(label,"mt-1 block")}>{pr.author} · <span className="text-[var(--success)]">CI ✓</span> · {seen(pr.id) ? t("Đã xem","Seen") : t("Chưa xem","Unseen")}</span>
          </span>
          <ChevronDown className={cn("size-4 shrink-0",active && "rotate-180")}/>
        </button>
        {active && <div className="mb-2 space-y-2 rounded-lg bg-muted p-3 text-xs">
          <code className="wrap-anywhere">{pr.branch} → develop</code>
          <p>{pr.files} {t("tệp","files")} · +{pr.added} / −{pr.removed}</p>
          <div className="flex flex-wrap gap-2">
            <Button size="sm" variant="outline" onClick={()=>openTask(pr.task)}>{pr.task} <ArrowUpRight/></Button>
            <Button size="sm" variant="outline" onClick={()=>setSettings(s=>({...s,["dashboard.pr."+pr.id]:seen(pr.id)?"no":"yes"}))}>
              <Check/>{seen(pr.id) ? t("Đánh dấu chưa xem","Mark unseen") : t("Đánh dấu đã xem","Mark seen")}
            </Button>
          </div>
        </div>}
      </div>;
    })}
  </section>;
}

type FilterProps = { filter:string; choose:(value:string)=>void };
function Health({filter,choose}:FilterProps) {
  const {t,tasks,status,product,go} = useGallery();
  const groups = columns.map(column=>({column,count:tasks.filter(task=>task.column===column).length}));
  const done = groups.find(g=>g.column==="done")!.count;
  const actionClass = "flex items-center gap-1 text-xs font-bold text-primary hover:underline";
  return <section className={box}>
    <Heading icon={CalendarDays} action={product
      ? <button type="button" onClick={()=>go("calendar")} className={actionClass}>{t("Mở kế hoạch","Open planning")} <ArrowUpRight className="size-4"/></button>
      : <a href="#sprint" className={actionClass}>{t("Xem lịch trình","Timeline")} <ArrowUpRight className="size-4"/></a>}>Sprint 14</Heading>
    <div className="mb-3 flex flex-wrap items-baseline gap-2">
      <strong className="text-3xl font-bold tracking-tight tabular-nums">{Math.round(done / Math.max(1,tasks.length)*100)}%</strong>
      <span className={label}>{done}/{tasks.length} {t("việc hoàn tất","tasks done")} · 16–30/12</span>
    </div>
    <div className="flex h-3 gap-1 overflow-hidden rounded-full" aria-hidden>
      {groups.map(({column,count})=><span key={column} style={{flex:count,background:statusTone[column]}}/>)}
    </div>
    <div className="mt-3 grid grid-cols-2 gap-1 @min-[30rem]/panel:grid-cols-4">
      {groups.map(({column,count})=>(
        <button key={column} aria-pressed={filter===column} onClick={()=>choose(column)}
          className={cn(item,"flex min-h-11 items-center gap-1.5 p-2 text-xs font-medium",filter===column && "bg-accent")}>
          <span aria-hidden className="size-2 shrink-0 rounded-full" style={{background:statusTone[column]}}/>
          {status(column)} <strong className="ml-auto text-base tabular-nums">{count}</strong>
        </button>
      ))}
    </div>
  </section>;
}

function Workload({filter,choose}:FilterProps) {
  const {t,tasks} = useGallery();
  return <section className={box}>
    <Heading icon={Users}>{t("Phân công trong sprint","Sprint assignments")}</Heading>
    {teamMembers.map(m=>{
      const assigned = tasks.filter(task=>task.owner===m.initials);
      const open = assigned.filter(task=>task.column!=="done").length;
      if (!assigned.length) return null;
      return <button key={m.initials} aria-pressed={filter===m.initials} onClick={()=>choose(m.initials)}
        className={cn(item,"flex min-h-14 w-full items-center gap-3 px-2",filter===m.initials && "bg-accent")}>
        <span aria-hidden className={cn("grid size-8 shrink-0 place-items-center rounded-full text-xs font-bold",m.color)}>{m.initials}</span>
        <span className="flex-1 text-sm font-semibold">{m.name}</span>
        <span className={label}>{open}/{assigned.length} {t("đang mở","open")}</span>
      </button>;
    })}
  </section>;
}

function Events() {
  const {t,openTask,product,tasks,go,failure} = useGallery();
  const run = pipelineRun(failure, t);
  const feed = [
    [product && failure.attempts ? t("Vừa xong","Just now") : "10:42","T-201",
      product ? run.id + " " + run.state + " · PR #142" : t("CI #882 thất bại trên PR #142","CI #882 failed on PR #142")],
    ["10:18","T-208", t("Anh Ly yêu cầu review PR #139","Anh Ly requested review on PR #139")],
    ["09:54","T-204", t("Xuan Le mở PR #138","Xuan Le opened PR #138")],
    ["09:21","T-165", t("Tien Lam hoàn tất đăng nhập OAuth","Tien Lam completed OAuth sign-in")],
  ];
  return <section className={box}>
    <Heading icon={Activity}>{t("Hoạt động nhóm","Team activity")}</Heading>
    {feed.filter(([,id])=>!product || tasks.some(task=>task.id===id)).map(([time,id,text])=><button key={id} className={cn(item,"flex w-full items-baseline gap-3 p-2 text-sm")}
      onClick={()=>{if(product && id==="T-201") go("triage"); else openTask(id);}}>
      <time className="font-mono text-xs text-muted-foreground">{time}</time>
      <span>{text}</span>
    </button>)}
  </section>;
}

function Overview({variant}: {variant:Variant}) {
  const {t,panel,tasks,product} = useGallery();
  const trigger = useRef<HTMLElement | null>(null);
  const [lead,toggleLead] = usePreference("lead");
  const [hideEvents,toggleEvents] = usePreference("hideEvents");
  const [hideReviews,toggleReviews] = usePreference("hideReviews");
  const [custom,setCustom] = useState(false);
  const [filter,setFilter] = useState("");
  const work = useRef<HTMLDivElement>(null);
  const team = variant==="b";
  const hybrid = variant==="c";
  const management = team || (hybrid && lead);
  const choose = (key:string) => {
    setFilter(value=>value===key ? "" : key);
    requestAnimationFrame(()=>{
      const element = work.current;
      if (element && (element.getBoundingClientRect().top < 0 || element.getBoundingClientRect().top > window.innerHeight * 0.75))
        element.scrollIntoView({block:"start"});
      element?.focus({preventScroll:true});
    });
  };
  const personal = !management && !filter;
  const health = <Health filter={filter} choose={choose}/>;
  const list = <div ref={work} tabIndex={-1} className="min-w-0 rounded-xl focus-visible:outline-2 focus-visible:outline-ring">
    <WorkList key={personal ? "me" : "team"+filter} personal={personal} filter={filter} clear={()=>setFilter("")} />
  </div>;
  const owners = <Workload filter={filter} choose={choose}/>;
  return (
    <div data-slot={product ? undefined : "sidebar-inset"} data-dashboard={variant}
      className={cn("@container min-w-0 space-y-4", !product && "order-3 p-3 sm:p-5")}
      onClickCapture={product ? undefined : e=>{if(panel==="board") trigger.current=(e.target as Element).closest("button");}}>
      <header className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p className={label}>DevFlow · Sprint 14 · 16/12/2026</p>
          <h2 className="mt-1 text-2xl font-bold tracking-tight">{team ? t("Tiến độ đội kỹ thuật","Engineering overview") :
            hybrid ? t("Không gian làm việc","Workspace") : t("Hôm nay của bạn","Your day")}</h2>
        </div>
        {hybrid ? <div className="flex flex-wrap gap-2">
          <div className="flex rounded-lg border bg-muted p-1">
            {[false,true].map(value=><Button key={String(value)} size="sm" variant={lead===value?"outline":"ghost"}
              aria-pressed={lead===value} onClick={()=>{if(lead!==value) toggleLead(); setFilter("");}}>
              {value ? t("Trưởng nhóm","Team lead") : product ? t("Lập trình viên","Developer") : "Developer"}
            </Button>)}
          </div>
          <Button variant="outline" aria-expanded={custom} onClick={()=>setCustom(!custom)}><SlidersHorizontal/>{t("Tuỳ chỉnh","Customize")}</Button>
        </div> : team ?
          <Button variant="outline" aria-pressed={filter==="today"} onClick={()=>choose("today")}>
            <CalendarDays/>{t("Đến hạn hôm nay","Due today")} · {tasks.filter(dueToday).length}
          </Button> :
          <a className="flex items-center gap-1 rounded-lg border bg-card px-3 py-2 text-sm font-semibold hover:bg-accent" href="#board">
            {t("Mở Kanban","Open board")} <ArrowUpRight className="size-4"/>
          </a>}
      </header>
      <DemoOnly><p
        role="note"
        data-dashboard-scope-note
        className="rounded-lg border border-dashed bg-muted/40 px-3 py-2 text-xs text-muted-foreground"
      >
        {t(
          "Phạm vi: dữ liệu mẫu trên board đang tải. Nguồn CI/PR thật chưa kết nối nên đánh dấu thiếu dữ liệu. Tuỳ biến ghim/đã xem chỉ lưu cục bộ; đổi vai trò hiển thị không thay đổi quyền workspace.",
          "Scope: loaded board fixture only. Live CI/PR sources are unavailable and treated as missing data. Pin/seen states are local only; switching persona does not change workspace permissions.",
        )}
      </p></DemoOnly>
      {hybrid && custom && <fieldset className="flex flex-wrap gap-4 rounded-lg border p-3 text-sm">
        <legend className="px-1 font-semibold">{t("Hiện trên tổng quan","Show on overview")}</legend>
        <label className="flex items-center gap-2"><input type="checkbox" checked={!hideEvents} onChange={toggleEvents}/>{t("Hoạt động nhóm","Team activity")}</label>
        <label className="flex items-center gap-2"><input type="checkbox" checked={!hideReviews} onChange={toggleReviews}/>{t("Chờ tôi review","My review queue")}</label>
      </fieldset>}
      {management ? health : <Incident />}
      <div className="grid min-w-0 items-start gap-4 @min-[46rem]:grid-cols-[minmax(0,1.35fr)_minmax(0,1fr)]">
        <div className="grid min-w-0 gap-4">
          {management && <Incident/>}
          {list}
          {hybrid && !management && !hideEvents && <div className="hidden @min-[46rem]:block"><Events/></div>}
          {management && hybrid && <details className={box}>
            <summary className="cursor-pointer text-sm font-semibold">{t("Việc của tôi","My work")}</summary>
            <div className="mt-3"><WorkList personal filter="" clear={()=>setFilter("")}/></div>
          </details>}
        </div>
        <div className="grid min-w-0 gap-4">
          {management ? owners : hybrid && health}
          {!team && (!hybrid || !hideReviews) && <Reviews/>}
          {(!hybrid || !hideEvents) && <div className={hybrid && !management ? "@min-[46rem]:hidden" : undefined}><Events/></div>}
          {hybrid && !management && owners}
        </div>
      </div>
      {!product && <TaskPanel trigger={trigger} dashboard/>}
    </div>
  );
}

export default function DashboardViews({variant}: {variant:Variant}) {
  const {product} = useGallery();
  if (product) return <Overview key={variant} variant={variant}/>;
  return <DashboardPanelScope><Overview key={variant} variant={variant}/></DashboardPanelScope>;
}
