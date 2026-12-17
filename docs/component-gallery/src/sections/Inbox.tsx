import { useEffect, useState } from "react";
import { AtSign, BellOff, BellRing, CheckCheck, CircleAlert, Clock3, GitPullRequest, Inbox as Tray, Mail, MessageSquare, RefreshCcw, Search, Sparkles, UserPlus } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import type { Notice, Kind } from "@/notices";
import { failureLabel } from "./failure";
import { teamMembers } from "./shared";

const icons = {ci:CircleAlert,mention:AtSign,pr:GitPullRequest,assignment:UserPlus,comment:MessageSquare,deadline:Clock3,update:Mail};
type Filter = "all"|"unread"|"mention"|"ci";

export function Inbox(){
  const {notices,setNotices,lang,t,settings,setSettings,go,select,openTask,tasks,title,date,status,failure,product}=useGallery();
  const [filter,setFilter]=useState<Filter>("all");
  const [query,setQuery]=useState("");
  const [picked,pick]=useState<number>();
  const [sync,setSync]=useState<"idle"|"busy"|"error"|"done">("idle");
  const [feedback,setFeedback]=useState("");
  const syncing=sync==="busy";
  const disconnect=product&&settings.syncError==="yes";
  useEffect(()=>{
    if(!syncing) return;
    const timer=setTimeout(()=>setSync("done"),500);
    return ()=>clearTimeout(timer);
  },[syncing]);
  useEffect(()=>{
    if(!disconnect) return;
    setSync("error");
    setSettings(previous=>{
      const next={...previous};
      delete next.syncError;
      return next;
    });
  },[disconnect,setSettings]);
  const unread=notices.filter(n=>!n.read).length;
  const labels:Record<Kind,string>={ci:"CI",pr:"Pull request",mention:t("Nhắc tên","Mention"),assignment:t("Giao việc","Assignment"),comment:t("Bình luận","Comment"),deadline:t("Hạn chót","Deadline"),update:t("Cập nhật","Update")};
  const filters: [Filter,string][]=[["all",t("Tất cả","All")],["unread",t("Chưa đọc","Unread")+" · "+unread],["mention",t("Nhắc đến tôi","Mentions")],["ci","CI / PR"]];
  const taskFor=(n:Notice)=>tasks.find(item=>item.id===n.task);
  const body=(n:Notice)=>n.body?.[lang==="vi"?0:1];
  const matches=notices.filter(n=>{
    const task=taskFor(n);
    return (filter==="all" || (filter==="unread"?!n.read:filter==="ci"?["pr","ci"].includes(n.kind):n.kind==="mention")) &&
      [n[lang],body(n),n.task,task&&title(task),labels[n.kind]].join(" ").toLowerCase().includes(query.trim().toLowerCase());
  });
  const active=matches.find(n=>n.id===picked)??matches[0];
  function mark(id:number,read=true){
    setNotices(list=>list.map(n=>n.id===id?{...n,read}:n));
  }
  function show(n:Notice,compact:boolean){
    if(!product && n.kind==="update" && n.task && taskFor(n)){mark(n.id);openTask(n.task);return}
    pick(compact&&picked===n.id?undefined:n.id);
    if(filter!=="unread")mark(n.id);
  }
  function simulate(){
    const item=notices.find(n=>n.id===7)!;
    if(settings["pref:mentionApp"]==="no"){
      setFeedback(t("Bạn đã tắt lượt nhắc trong cài đặt cá nhân.","Mentions are disabled in your settings."));
      return;
    }
    if(settings["mute:"+item.task]){
      setFeedback(t("T-204 đã tắt thông báo. Sự kiện mới được bỏ qua.","T-204 is muted. New event suppressed."));
      return;
    }
    const next:Notice={...item,id:Math.max(...notices.map(n=>n.id))+1,read:false,time:undefined,
      vi:"Xuan Le nhắc bạn kiểm tra phím tắt",en:"Xuan Le asked you to check shortcuts",
      body:["@Tien Lam Mình vừa cập nhật PR #138. Bạn thử lại Ctrl K và Esc trong ô bình luận nhé.","@Tien Lam I updated PR #138. Please try Ctrl K and Esc in the comment editor."]};
    setNotices(list=>[next,...list]);
    setFeedback(t("Đã nhận lượt nhắc mới · T-204","New mention received · T-204"));
    if(active)pick(active.id);
  }
  function preview(n:Notice){
    const task=taskFor(n);
    const incident=n.kind==="ci"&&(!product||task?.id==="T-201");
    const unavailable=product&&!!n.task&&!task&&!n.archived;
    const muteKey="mute:"+n.task;
    const muted=settings[muteKey]==="yes";
    const owner=teamMembers.find(m=>m.initials===task?.owner);
    return <div className="grid min-w-0 gap-4 p-4 text-sm @min-[52rem]:p-5">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="font-bold text-primary">{labels[n.kind]} · {n.actor??"DevFlow"}</span>
        <span className="text-xs text-muted-foreground">{n.yesterday?"15/12":"16/12"} · {n.time??t("Vừa xong","Just now")}</span>
      </div>
      <h3 className="text-lg font-bold wrap-anywhere">{n.archived?t("Liên kết cũ","Old link"):n[lang]}</h3>
      {n.archived?<p role="alert" className="rounded-lg bg-muted p-3 text-(--warning)">{t("Bản T-208 trong liên kết này đã được lưu trữ.","This linked snapshot of T-208 was archived.")}</p>:<>
        {body(n)&&<p className="leading-relaxed">{body(n)}</p>}
        {n.failure && incident && <div className="rounded-lg bg-[#202022] p-3 font-mono text-xs leading-6 text-stone-100">
          board-sync.test.ts:84<br/>Expected: progress<br/><span className="text-rose-300">Received: backlog</span>
        </div>}
        {task && <div className="grid gap-2 rounded-xl border bg-muted/40 p-4">
          <span className="text-xs text-muted-foreground">{task.id} · {status(task.column)}</span>
          <strong>{title(task)}</strong>
          <span className="text-xs text-muted-foreground">{owner?.name} · {t("Hạn","Due")} {date(task.due)}</span>
          {incident && <span className="border-t pt-2">{failureLabel(failure,t)} · {teamMembers.find(m=>m.initials===failure.owner)?.name??t("Hàng đợi","Queue")}</span>}
        </div>}
        {unavailable && <p role="status" className="text-muted-foreground">{t("Công việc trong liên kết này không còn khả dụng.","The linked task is no longer available.")}</p>}
        <div className="flex flex-wrap gap-2">
          {incident && task && <Button onClick={()=>{mark(n.id);select(task.id);go("triage")}}><Sparkles/>{t("Mở phân tích AI","Open AI triage")}</Button>}
          {task?<Button variant={n.kind==="ci"?"outline":"default"} onClick={()=>{mark(n.id);openTask(task.id)}}>{t("Xem công việc","View task")}</Button>:
          !unavailable&&<Button variant="outline" onClick={()=>{mark(n.id);go("settings")}}>{t("Mở cài đặt","Open settings")}</Button>}
        </div>
      </>}
      <div className="flex flex-wrap gap-1 border-t pt-2">
        <Button variant="ghost" onClick={()=>mark(n.id,!n.read)}><Mail/>{n.read?t("Đánh dấu chưa đọc","Mark unread"):t("Đánh dấu đã đọc","Mark read")}</Button>
        {task&&!n.archived&&<Button variant="ghost" className="h-auto min-h-10 whitespace-normal" onClick={()=>{setSettings(s=>({...s,[muteKey]:muted?"":"yes"}));setFeedback("")}}>
          {muted?<BellRing/>:<BellOff/>}{muted?t("Bật lại","Unmute"):t("Tắt thông báo","Mute")} {task.id}
        </Button>}
      </div>
    </div>
  }
  return <section data-inbox className="@container mx-auto max-w-6xl space-y-4">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div><h2 className="text-2xl font-bold">{t("Trung tâm thông báo","Notification center")}</h2>
        <p className="mt-1 text-sm text-muted-foreground">DevFlow · Sprint 14 · {unread} {t("chưa đọc","unread")}</p>
      </div>
      <div className="flex flex-wrap gap-2">
        <Button variant="outline" disabled={!unread} onClick={()=>setNotices(list=>list.map(n=>({...n,read:true})))}><CheckCheck/>{t("Đọc tất cả","Mark all read")}</Button>
        <Button variant="outline" disabled={syncing} onClick={()=>setSync("busy")}><RefreshCcw className={syncing?"motion-safe:animate-spin":""}/>{syncing?t("Đang đồng bộ…","Syncing…"):t("Đồng bộ lại","Resync")}</Button>
      </div>
    </div>
    {sync==="error" && <div role="alert" className="flex flex-wrap items-center gap-3 rounded-lg bg-muted p-3 text-sm">{t("Mất kết nối. Bạn vẫn có thể đọc các thông báo đã tải.","Disconnected. Loaded notifications remain available.")}<Button variant="outline" onClick={()=>setSync("busy")}>{t("Thử lại","Retry")}</Button></div>}
    <div className="flex flex-wrap items-center justify-between gap-2">
      <div className="flex flex-wrap gap-1">{filters.map(([key,text])=><button key={key} aria-pressed={filter===key} onClick={()=>{setFilter(key);pick(undefined)}} className={cn("min-h-10 rounded-lg px-3 text-sm font-semibold hover:bg-muted",filter===key&&"bg-accent text-accent-foreground hover:bg-accent")}>{text}</button>)}</div>
      <label className="flex min-h-10 min-w-0 items-center gap-2 rounded-lg border bg-card px-3 max-sm:w-full"><Search size={16}/><input type="search" aria-label={t("Tìm thông báo","Search notifications")} placeholder={t("Tìm người, task, PR…","Search people, tasks, PRs…")} value={query} onChange={e=>{setQuery(e.target.value);pick(undefined)}} className="min-w-0 flex-1 bg-transparent py-2 text-sm"/></label>
    </div>
    {!matches.length?<div className="grid justify-items-center gap-3 rounded-xl border bg-card py-14"><Tray className="text-muted-foreground"/><h3 className="font-bold">{filter==="unread"&&!query?t("Bạn đã đọc hết thông báo","You're all caught up"):t("Không có thông báo phù hợp","No matching notifications")}</h3><Button variant="outline" onClick={()=>{setQuery("");setFilter("all")}}>{t("Xem tất cả","Show all")}</Button></div>:
    <div className="grid items-start gap-4 @min-[52rem]:grid-cols-[1.1fr_1fr]">
      <div className="min-w-0 overflow-hidden rounded-xl border bg-card">
        {[false,true].map(old=>{
          const rows=matches.filter(n=>!!n.yesterday===old);
          return !!rows.length&&<div key={String(old)}>
            <h3 className="border-b bg-muted/60 px-4 py-2 text-xs font-bold">{old?t("Hôm qua","Yesterday"):t("Hôm nay","Today")} · {rows.length}</h3>
            <ul className="divide-y">{rows.map(n=>{
              const Icon=n.failure?CircleAlert:icons[n.kind];
              const task=taskFor(n);
              return <li key={n.id}>
                <button aria-current={n.id===picked?"true":undefined} onClick={event=>show(n,!event.currentTarget.closest("[data-inbox]")?.querySelector("aside")?.clientWidth)} className={cn("flex w-full items-start gap-3 border-l-[3px] border-transparent px-3 py-4 text-left text-sm hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-primary",n.id===active.id&&"@min-[52rem]:border-primary @min-[52rem]:bg-primary/5",picked===n.id&&"border-primary bg-primary/5")}>
                  <span className={cn("grid size-9 shrink-0 place-items-center rounded-full bg-muted",n.failure?"text-destructive":n.kind==="mention"?"bg-accent text-accent-foreground":"text-(--success)")}><Icon size={17}/></span>
                  <span className="grid min-w-0 flex-1 gap-1">
                    <span className={cn("wrap-anywhere",!n.read&&"font-bold")}>{n[lang]}</span>
                    <span className="truncate text-xs text-muted-foreground">{task&&!n.archived?task.id+" · "+title(task):labels[n.kind]}</span>
                  </span>
                  <span className="grid shrink-0 justify-items-end gap-2 text-xs text-muted-foreground">{n.time??t("Vừa xong","Just now")}{!n.read&&<span className="size-2 rounded-full bg-primary"/>}</span>
                  <span className="sr-only">{n.read?t("Đã đọc","Read"):t("Chưa đọc","Unread")}</span>
                </button>
                {picked===n.id&&<div className="border-t @min-[52rem]:hidden">{preview(n)}</div>}
              </li>
            })}</ul>
          </div>
        })}
      </div>
      <aside className="sticky top-4 hidden min-w-0 rounded-xl border bg-card @min-[52rem]:block">{preview(active)}</aside>
    </div>}
    <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
      {!product && <>
        <span>{t("Mô phỏng","Simulation")}</span>
        <Button size="sm" variant="outline" onClick={simulate}>{t("Nhận lượt nhắc T-204","Receive T-204 mention")}</Button>
        <Button size="sm" variant="outline" onClick={()=>setSync("error")}>{t("Mất kết nối","Disconnect")}</Button>
        <span role="status">{feedback}</span>
      </>}
      <span role="status">{sync==="done"&&t("Đã đồng bộ","Synced")}</span>
    </div>
  </section>
}
