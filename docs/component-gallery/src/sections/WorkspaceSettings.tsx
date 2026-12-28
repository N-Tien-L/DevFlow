import { useState } from "react";
import { Bell, GitBranch, GitFork, MailPlus, Shield, Users, Webhook } from "lucide-react";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { teamMembers } from "./shared";
import type { WorkspaceFixture } from "@/product/identity/contract";
import { Members as WorkspaceMembers, roleLabel } from "@/product/workspace/Members";
import { permits, roleOf, type WorkspaceAction } from "@/product/workspace/model";
import { RepositoryConnectionsPanel } from "@/product/repository-review/RepositoryConnectionsPanel";
import { WebhookSettingsPanel } from "@/product/notifications-settings/WebhookSettingsPanel";
import { PreferencesPanel } from "@/product/notifications-settings/PreferencesPanel";

const field = "min-h-10 min-w-0 max-w-full rounded-lg border bg-background px-3 text-sm";
const panel = "min-w-0 overflow-hidden rounded-xl border bg-card";
const row = "flex flex-wrap items-center justify-between gap-3 p-4";
const muted = "text-sm text-muted-foreground";
const scopes = ["channels","members","repos","preferences"] as const;

export function WorkspaceSettings({ workspace, apply, href = "#settings" }: {
  workspace?: WorkspaceFixture;
  href?: string;
  apply?: (action: WorkspaceAction) => void;
} = {}){
  const {t,settings,setSettings,product}=useGallery();
  const role = (product ? roleOf(workspace) : settings.role === "member" ? "MEMBER" : "OWNER") ?? "MEMBER";
  const member = !permits(role, "integrations");
  const key = workspace?.id + ":" + role;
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
    {<div className="flex flex-wrap gap-3">
      <a className="underline" href={href + "/general"}>{t("Cài đặt workspace", "Workspace settings")}</a>
      <a className="underline" href={href + "/audit"}>{t("Nhật ký workspace", "Workspace audit log")}</a>
    </div>}
    <div className="grid items-start gap-5 @min-[50rem]:grid-cols-[15rem_minmax(0,1fr)]">
      <nav aria-label={t("Danh mục cài đặt","Settings categories")} className={cn(panel,"p-2")}>
        <div className="mb-2 flex items-center gap-3 border-b px-2 pb-3 pt-1">
          <span className="grid size-10 place-items-center rounded-xl bg-primary text-primary-foreground"><GitBranch size={20}/></span>
          <div><b className="text-base">{workspace?.name ?? "DevFlow"}</b><p className="text-xs text-muted-foreground">{roleLabel(role, t)}</p></div>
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
        {member&&scope==="members"&&<p className="flex items-center gap-2 rounded-lg bg-muted p-3"><Shield size={17}/>{t("Chế độ chỉ đọc cho thành viên.","Read-only for members.")}</p>}
        {member && (scope === "repos" || scope === "channels") && (
          <p role="status" data-webhook-readonly={scope === "channels" ? "" : undefined}
            className="flex items-center gap-2 rounded-lg bg-muted p-3">
            <Shield size={17}/>{t("Chỉ chủ workspace và quản trị viên được xem cấu hình này.",
              "Only workspace owners and admins can view these settings.")}
          </p>
        )}
        {!member && scope === "repos" && (
          <RepositoryConnectionsPanel
            key={key}
            workspaceId={workspace?.id ?? "devflow"}
            role={role}
            onInspectRepoFailures={() => {
              location.hash = "#product/triage";
            }}
          />
        )}
        {!member && scope === "channels" && (
          <WebhookSettingsPanel
            key={key}
            workspaceId={workspace?.id ?? "devflow"}
            role={role}
            onSimulateExternalFailure={product && settings.deliveryError === "yes"}
            onConsumeExternalFailure={() =>
              setSettings((prev) => {
                if (!prev.deliveryError) return prev;
                const next = { ...prev };
                delete next.deliveryError;
                return next;
              })
            }
          />
        )}
        {scope === "members" && (product
          ? workspace && apply && <WorkspaceMembers key={key} workspace={workspace} apply={apply}/>
          : <Members key={String(member)} member={member}/>)}
        {scope==="preferences"&&<PreferencesPanel key={key}/>}
        <DemoOnly><p className="text-xs leading-5 text-muted-foreground">{t("Dữ liệu mẫu chỉ lưu trong phiên. Không gửi email, webhook hay yêu cầu đến GitHub.","Sample data stays in this session. No email, webhook or GitHub requests are sent.")}</p></DemoOnly>
      </div>
    </div>
  </section>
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
        <select className={field} aria-label={t("Email","Email")} value={email} onChange={e=>setCandidate(e.target.value)}>{choices.map(c=><option key={c}>{c}</option>)}</select>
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
