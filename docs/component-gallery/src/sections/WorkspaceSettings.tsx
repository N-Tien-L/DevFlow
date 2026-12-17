import { useState } from "react";
import { Bell, Check, CircleCheck, GitBranch, GitFork, MailPlus, Radio, Send, Shield, Users, Webhook, XCircle } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { teamMembers } from "./shared";

const field = "min-h-10 min-w-0 max-w-full rounded-lg border bg-background px-3 text-sm";
const panel = "min-w-0 overflow-hidden rounded-xl border bg-card";
const row = "flex flex-wrap items-center justify-between gap-3 p-4";
const muted = "text-sm text-muted-foreground";
const channels = [
  ["Slack","#devflow-ci","Engineering"],
  ["Discord","#build-alerts","DevFlow Lab"],
  ["Microsoft Teams","Builds","Platform"],
];
const scopes = ["channels","members","repos","preferences"] as const;

export function WorkspaceSettings(){
  const {t,settings,setSettings,product}=useGallery();
  const member=settings.role==="member";
  const scope=scopes.find(key=>key===settings.section)??"channels";
  const titles={
    channels:t("Kênh báo lỗi CI","CI alerts"),members:t("Thành viên","Members"),
    repos:t("Kho mã GitHub","GitHub repositories"),preferences:t("Thông báo cá nhân","My notifications"),
  };
  const descriptions={
    channels:t("Chọn nơi nhóm nhận cảnh báo khi pipeline thất bại.","Choose where the team receives failed pipeline alerts."),
    members:t("Quản lý quyền truy cập và lời mời vào DevFlow.","Manage access and invitations to DevFlow."),
    repos:t("Liên kết kho mã với bảng để theo dõi commit, PR và CI.","Link repositories to boards to track commits, PRs and CI."),
    preferences:t("Chọn thông báo bạn nhận trong ứng dụng và qua email.","Choose which notifications you receive in the app and by email."),
  };
  const icons={channels:Webhook,members:Users,repos:GitFork,preferences:Bell};
  return <section data-settings className="@container mx-auto max-w-6xl space-y-5 text-sm">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <h2 className="text-2xl font-bold">{t("Cài đặt","Settings")}</h2>
      {!product && <label className="flex min-h-10 items-center gap-2 rounded-lg border bg-card px-3">
        <input className="size-4 accent-primary" type="checkbox" checked={member}
          onChange={()=>setSettings(s=>({...s,role:member?"owner":"member"}))}/>
        {t("Xem với quyền thành viên","View as member")}
      </label>}
    </div>
    <div className="grid items-start gap-5 @min-[50rem]:grid-cols-[15rem_minmax(0,1fr)]">
      <nav aria-label={t("Danh mục cài đặt","Settings categories")} className={cn(panel,"p-2")}>
        <div className="mb-2 flex items-center gap-3 border-b px-2 pb-3 pt-1">
          <span className="grid size-10 place-items-center rounded-xl bg-primary text-primary-foreground"><GitBranch size={20}/></span>
          <div><b className="text-base">DevFlow</b><p className="text-xs text-muted-foreground">{member?t("Thành viên","Member"):t("Chủ sở hữu","Owner")} · {t("Mô phỏng","Simulation")}</p></div>
        </div>
        <div className="grid grid-cols-2 gap-1 @min-[50rem]:grid-cols-1">
          {scopes.map(key=>{
            const Icon=icons[key];
            return <button key={key} data-section={key} aria-pressed={scope===key} onClick={()=>setSettings(s=>({...s,section:key}))}
              className={cn("flex min-h-11 items-center gap-2 rounded-lg px-2 py-2 text-left font-medium hover:bg-muted",scope===key&&"bg-accent font-bold text-accent-foreground hover:bg-accent")}>
              <Icon size={17} className="shrink-0"/>{titles[key]}
            </button>
          })}
        </div>
      </nav>
      <div data-view={scope} className="@container min-w-0 space-y-4">
        <div><h3 className="mb-1 text-xl font-bold">{titles[scope]}</h3><p className={muted}>{descriptions[scope]}</p></div>
        {member&&scope!=="preferences"&&<p className="flex items-center gap-2 rounded-lg bg-muted p-3"><Shield size={17}/>{t("Chế độ chỉ đọc cho thành viên.","Read-only for members.")}</p>}
        {scope==="channels"&&<Channels member={member}/>}
        {scope==="members"&&<Members key={String(member)} member={member}/>}
        {scope==="repos"&&<Repositories key={String(member)} member={member}/>}
        {scope==="preferences"&&<Preferences/>}
        <p className="text-xs leading-5 text-muted-foreground">{t("Dữ liệu mẫu chỉ lưu trong phiên. Không gửi email, webhook hay yêu cầu đến GitHub.","Sample data stays in this session. No email, webhook or GitHub requests are sent.")}</p>
      </div>
    </div>
  </section>
}

function Channels({member}:{member:boolean}){
  const {t,settings,setSettings,notify,product}=useGallery();
  const [channel,destination,team]=channels.find(c=>c[0]===settings.destination)??channels[0];
  const enabled=(settings[channel]??(channel==="Microsoft Teams"?"off":"on"))==="on";
  const log=settings[channel+"log"]??"";
  const alertLabel=t("Báo lỗi CI","CI failure alerts");
  function deliver(simulateFailure:boolean){
    if(member||!enabled)return;
    const fail=simulateFailure||(product&&settings.deliveryError==="yes");
    setSettings(s=>{
      if(s.role==="member") return s;
      const next={...s,[channel+"log"]:(fail?"0":"1")+(s[channel+"log"]??"")};
      if(product&&fail) delete next.deliveryError;
      return next;
    });
    notify(channel+(fail?" · Gửi thất bại":" · Gửi thành công"),channel+(fail?" · Delivery failed":" · Delivered"),fail);
  }
  return <>
    <div className="grid gap-2 @min-[35rem]:grid-cols-3">
      {channels.map(([key,target])=>{
        const active=(settings[key]??(key==="Microsoft Teams"?"off":"on"))==="on";
        return <button key={key} aria-pressed={channel===key} onClick={()=>setSettings(s=>({...s,destination:key}))}
          className={cn(panel,"flex flex-wrap items-center justify-between gap-2 p-3 text-left hover:bg-muted",channel===key&&"border-primary bg-primary/5 ring-1 ring-primary")}>
          <span><strong>{key}</strong><span className="block text-xs text-muted-foreground">{target}</span></span>
          <span className={cn("text-xs font-bold",active?"text-(--success)":"text-muted-foreground")}>{active?t("Đang bật","On"):t("Đã tắt","Off")}</span>
        </button>
      })}
    </div>
    <div className={panel}>
      <div className={cn(row,"border-b")}>
        <div><h4 className="font-bold">{team} · {destination}</h4><p className="mt-1 text-xs text-muted-foreground">Webhook · •••• {channel==="Slack"?"7214":channel==="Discord"?"3941":"6285"}</p></div>
        <label className="flex min-h-10 items-center gap-2 font-semibold">
          <input className="size-4 accent-primary" type="checkbox" aria-label={product ? alertLabel+" · "+channel : channel+" CI_FAILURE"} checked={enabled} disabled={member}
            onChange={()=>setSettings(s=>({...s,[channel]:enabled?"off":"on"}))}/>
          {alertLabel}
        </label>
      </div>
      <div className="grid gap-5 p-4 @min-[40rem]:grid-cols-[1.2fr_1fr]">
        <div className="space-y-3">
          <h4 className="font-bold">{t("Xem trước tin nhắn","Message preview")}</h4>
          <div className="space-y-2 rounded-lg border-l-4 border-destructive bg-muted/60 p-4">
            <div className="flex items-center gap-2 text-xs font-bold"><Radio size={16}/>DevFlow · {channel}</div>
            <p className="font-bold text-destructive">{t("CI #882 thất bại","CI #882 failed")} · PR #142</p>
            <p className="text-xs">devflow/web · 8c4a1de</p>
            <p className="text-xs">T-201 · board-sync.test.ts</p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Button disabled={!enabled||member} onClick={()=>deliver(false)}><Send/>{log.startsWith("0")?t("Thử lại","Retry"):t("Gửi thử","Test delivery")}</Button>
            {!product && <Button variant="outline" disabled={!enabled||member} onClick={()=>deliver(true)}>{t("Mô phỏng lỗi","Simulate error")}</Button>}
          </div>
        </div>
        <div><h4 className="mb-2 font-bold">{t("Lịch sử gửi","Delivery history")}</h4>
          {channel==="Microsoft Teams"&&!log&&<p className={muted}>{t("Chưa có lần gửi nào.","No deliveries yet.")}</p>}
          <ol aria-live="polite" className="max-h-60 divide-y overflow-auto">
            {[...log.slice(0,10),...(channel==="Microsoft Teams"?[]:["seed","prior"])].map((v,i)=>{
              const ok=v!=="0", Icon=ok?CircleCheck:XCircle;
              return <li key={log.length-i} className="flex items-start gap-2 py-3">
                <Icon size={16} className={ok?"text-(--success)":"text-destructive"}/>
                <div><b>{v==="seed"?"CI #882":v==="prior"?"CI #874":t("Gửi thử","Test")+" #"+(log.length-i)}</b>
                  <p className="text-xs text-muted-foreground">{v==="seed"?"10:42":v==="prior"?"15/12 · 16:08":t("Phiên này","This session")} · {ok?"HTTP 200":"HTTP 503"}</p></div>
                <span className={cn("ml-auto text-xs font-semibold",ok?"text-(--success)":"text-destructive")}>{ok?t("Thành công","Delivered"):t("Thất bại","Failed")}</span>
              </li>
            })}
          </ol>
        </div>
      </div>
    </div>
  </>
}

function Members({member}:{member:boolean}){
  const {t,settings,setSettings,product}=useGallery();
  const [invite,setInvite]=useState(false);
  const [confirm,setConfirm]=useState("");
  const [candidate,setCandidate]=useState("linh@example.com");
  const admin=t("Quản trị viên","Admin"), regular=t("Thành viên","Member");
  const invites=(settings.invites??"mai@example.com").split(",").filter(Boolean);
  const choices=["linh@example.com","an@example.com","mai@example.com"].filter(c=>!invites.includes(c));
  const email=choices.includes(candidate)?candidate:choices[0];
  return <>
    <div className={panel}>
      <div className={cn(row,"border-b")}><h4 className="font-bold">{t("Thành viên","Members")} · 4</h4>
        {!member&&<Button disabled={!choices.length} onClick={()=>setInvite(!invite)}><MailPlus/>{t("Mời thành viên","Invite member")}</Button>}
      </div>
      {!member&&invite&&<div className={cn(row,"border-b bg-muted")}>
        <select className={field} aria-label={t("Email mẫu","Sample email")} value={email} onChange={e=>setCandidate(e.target.value)}>{choices.map(c=><option key={c}>{c}</option>)}</select>
        <Button onClick={()=>{setSettings(s=>s.role==="member"?s:{...s,invites:[email,...invites].join(",")});setInvite(false)}}>{t("Gửi lời mời","Send invite")}</Button>
      </div>}
      <ul className="divide-y">{teamMembers.map((m,i)=>{
        const role=settings["access:"+m.initials]??(i===1?"admin":"member");
        const roleLabel=role==="admin"?admin:regular;
        const changeLabel=roleLabel+" · "+t("Đổi","Change");
        return <li key={m.initials} className={row}>
          <span className="flex items-center gap-3"><span className={cn("grid size-9 place-items-center rounded-full text-xs font-bold text-white",m.color)}>{m.initials}</span><b>{m.name}</b></span>
          {i===0||member?<span>{i===0?t("Chủ sở hữu","Owner"):roleLabel}</span>:
          confirm===m.initials?<div className="flex flex-wrap items-center gap-2">
            {role==="admin"?t("Hạ xuống thành viên?","Demote to member?"):t("Cấp quyền quản trị?","Grant admin access?")}
            <Button onClick={()=>{setSettings(s=>s.role==="member"?s:{...s,["access:"+m.initials]:role==="admin"?"member":"admin"});setConfirm("")}}>{t("Xác nhận","Confirm")}</Button>
            <Button variant="outline" onClick={()=>setConfirm("")}>{t("Huỷ","Cancel")}</Button>
          </div>:<Button variant="outline" aria-label={product ? changeLabel+" · "+m.name : m.name+" · "+roleLabel} onClick={()=>setConfirm(m.initials)}>{changeLabel}</Button>}
        </li>
      })}</ul>
    </div>
    {!member&&<div className={panel}><h4 className="border-b p-4 font-bold">{t("Lời mời đang chờ","Pending invitations")} · {invites.length}</h4>
      {invites.map(c=><div key={c} className={row}>{c}<Button variant="outline" onClick={()=>setSettings(s=>({...s,invites:invites.filter(x=>x!==c).join(",")}))}>{t("Thu hồi","Revoke")}</Button></div>)}
    </div>}
  </>
}

function Repositories({member}:{member:boolean}){
  const {settings,setSettings,t,go,select}=useGallery();
  const [confirm,setConfirm]=useState("");
  const [adding,setAdding]=useState(false);
  return <>
    <div className={row+" rounded-xl border bg-card"}>
      <div><h4 className="font-bold">GitHub · devflow</h4><p className={muted}>{t("Bảng","Board")} · DevFlow</p></div>
      {!settings.mobileRepo&&<Button disabled={member} onClick={()=>setAdding(!adding)}>{t("Kết nối kho mã","Connect repository")}</Button>}
      {adding&&!member&&<div className="flex w-full flex-wrap items-center justify-between gap-2 border-t pt-3">
        <span>devflow/mobile → DevFlow</span>
        <Button onClick={()=>{setSettings(s=>s.role==="member"?s:{...s,mobileRepo:"yes"});setAdding(false)}}>{t("Xác nhận kết nối","Confirm connection")}</Button>
      </div>}
    </div>
    {["web","api",...(settings.mobileRepo?["mobile"]:[])].map(repo=><div key={repo} className={panel}>
      <div className={row}>
        <div><h4 className="font-bold">devflow/{repo}</h4>
          <p className={muted}>{repo==="web"?"PR #142 · CI #882":repo==="api"?"main · CI #881":t("Chờ sự kiện đầu tiên","Awaiting first event")}</p>
        </div>
        <span className="text-(--success)">{t("Đã kết nối","Connected")}</span>
      </div>
      <div className={cn(row,"border-t bg-muted/30")}>
        <span className="text-xs text-muted-foreground">Webhook · {settings["key:"+repo]?t("Đã thay khoá","Secret rotated"):t("Khoá được quản lý","Managed secret")}</span>
        <div className="flex flex-wrap gap-2">
          {repo==="web"&&<Button variant="outline" onClick={()=>{select("T-201");go("triage")}}>{t("Xem lỗi CI","Inspect CI failure")}</Button>}
          {!member&&<Button variant="outline" onClick={()=>setConfirm(repo)}>{t("Thay khoá","Rotate secret")}</Button>}
        </div>
        {!member&&confirm===repo&&<div className="grid w-full gap-2">
          <p>{t("Khoá cũ sẽ hết hiệu lực. Cập nhật webhook GitHub sau khi thay khoá.","The old secret will expire. Update the GitHub webhook after rotation.")}</p>
          <div className="flex gap-2"><Button onClick={()=>{setSettings(s=>s.role==="member"?s:{...s,["key:"+repo]:"rotated"});setConfirm("")}}>{t("Xác nhận","Confirm")}</Button>
          <Button variant="outline" onClick={()=>setConfirm("")}>{t("Huỷ","Cancel")}</Button></div>
        </div>}
      </div>
    </div>)}
  </>
}

const defaults:Record<string,string>={assignment:"daily",comment:"off",mention:"now",ci:"now",deadline:"daily",time:"08:30",zone:"Asia/Ho_Chi_Minh"};
function Preferences(){
  const {settings,setSettings,t,go}=useGallery();
  const [saved,setSaved]=useState(false);
  const [preview,setPreview]=useState(false);
  const events={assignment:t("Được giao việc","Assignments"),comment:t("Bình luận","Comments"),mention:t("Nhắc đến tôi","Mentions"),ci:t("CI thất bại","CI failures"),deadline:t("Rủi ro trễ hạn","Deadline risks")};
  const value=(key:string)=>settings["draft:"+key]??settings["pref:"+key]??defaults[key]??"yes";
  const change=(key:string,v:string)=>{setSettings(s=>({...s,["draft:"+key]:v}));setSaved(false)};
  const dirty=Object.keys(settings).some(key=>key.startsWith("draft:"));
  function finish(save:boolean){
    setSettings(s=>{
      const next={...s};
      for(const [key,v] of Object.entries(s))if(key.startsWith("draft:")){
        if(save)next["pref:"+key.slice(6)]=v;
        delete next[key];
      }
      return next;
    });
    setSaved(save);
  }
  const daily=Object.entries(events).filter(([k])=>value(k)==="daily");
  const grid="grid grid-cols-[minmax(0,1fr)_4rem_7.5rem] items-center gap-1 p-3 @min-[35rem]:grid-cols-[1fr_8rem_10rem] @min-[35rem]:px-5";
  return <>
    <div className={panel}>
      <div className={cn(grid,"bg-muted/50 text-xs font-bold")}><span>{t("Sự kiện","Event")}</span><span className="text-center">{t("Trong app","In-app")}</span><span>Email</span></div>
      {Object.entries(events).map(([k,label])=><div key={k} className={cn(grid,"border-t")}>
        <span>{label}</span>
        <input type="checkbox" aria-label={label+" · "+t("Trong app","In-app")} className="size-4 justify-self-center accent-primary" checked={value(k+"App")==="yes"} onChange={e=>change(k+"App",e.target.checked?"yes":"no")}/>
        <select aria-label={label+" · Email"} className={field+" !px-1"} value={value(k)} onChange={e=>change(k,e.target.value)}>
          <option value="off">{t("Tắt","Off")}</option><option value="now">{t("Ngay","Immediate")}</option><option value="daily">{t("Hằng ngày","Daily")}</option>
        </select>
      </div>)}
    </div>
    <div className={panel+" space-y-3 p-4"}>
      <h4 className="font-bold">{t("Email tổng hợp","Daily digest")}</h4>
      <div className="flex flex-wrap items-end gap-3">
        <label className="grid gap-1">{t("Giờ gửi","Send at")}<input type="time" className={field} value={value("time")} onChange={e=>change("time",e.target.value)}/></label>
        <label className="grid min-w-0 gap-1">{t("Múi giờ","Time zone")}<select className={field} value={value("zone")} onChange={e=>change("zone",e.target.value)}>{["Asia/Ho_Chi_Minh","Asia/Tokyo","Europe/London","America/New_York","UTC"].map(z=><option key={z}>{z}</option>)}</select></label>
        <Button variant="outline" aria-expanded={preview} onClick={()=>setPreview(!preview)}>{t("Xem trước","Preview")}</Button>
      </div>
      {!value("time")&&<p role="alert" className="text-destructive">{t("Chọn giờ gửi.","Select a time.")}</p>}
      {preview&&<p className="rounded-lg bg-muted p-3">{daily.length?value("time")+" · "+daily.map(([,name])=>name).join(", "):t("Chưa chọn sự kiện hằng ngày.","No daily events selected.")}</p>}
    </div>
    <div className="flex flex-wrap items-center gap-2">
      <Button disabled={!dirty||!value("time")} onClick={()=>finish(true)}><Check/>{t("Lưu thay đổi","Save changes")}</Button>
      {dirty&&<Button variant="outline" onClick={()=>finish(false)}>{t("Huỷ","Cancel")}</Button>}
      <span role="status" className="text-(--success)">{saved&&t("Đã lưu trong phiên","Saved for this session")}</span>
      <Button variant="ghost" onClick={()=>go("notifications")}>{t("Xem thông báo","View notifications")}</Button>
    </div>
  </>
}
