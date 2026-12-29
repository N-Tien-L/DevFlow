import { useState } from "react";
import { FlaskConical } from "lucide-react";
import { toast } from "sonner";
import { useGallery } from "@/gallery";
import { Button } from "@/components/ui/button";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { teamMembers } from "@/sections/shared";
import { useIdentity } from "./identity/contract";
import { workspaceFor, type Scope } from "./contract";
import { permits, roleOf } from "./workspace/model";
import { seed } from "@/notices";

export default function Demo({ reset, empty, scope }: { reset: () => void; empty: boolean; scope: Scope }) {
  const { signOut, startRegistration, scheduleRefresh, go: visit, getWorkspace, applyWorkspace } = useIdentity();
  const [open, setOpen] = useState(false);
  const { failure, setFailure, settings, setSettings, t, go, notify, setNotices } = useGallery();
  const workspaceId = workspaceFor(scope);
  const role = roleOf(getWorkspace(workspaceId));
  const member = !permits(role, "integrations");
  const checking = failure.phase === "checking";

  function retest(passed: boolean) {
    if (!checking) return;
    const prefix = "CI #" + (882 + failure.attempts);
    const vi = prefix + (passed ? " đạt, đã giải quyết" : " thất bại, tiếp tục sửa");
    const en = prefix + (passed ? " passed, resolved" : " failed, continue fixing");
    const time = new Date().toLocaleTimeString("en-GB", {hour: "2-digit", minute: "2-digit"});
    setFailure({...failure, phase: passed ? "resolved" : "active",
      fixes: failure.fixes?.map(fix => fix.ci+1===882+failure.attempts
        ? {...fix,result:{passed,time}} : fix),
      history: [{vi, en, time}, ...failure.history]});
    notify("T-201 · " + vi, "T-201 · " + en, !passed, "ci", "T-201");
  }

  function mention() {
    if (settings["pref:mentionApp"] === "no" || settings["mute:T-204"] === "yes") {
      toast(t("Đã tắt thông báo nhắc tên cho T-204", "Mentions muted for T-204"));
      return;
    }
    const item = seed.find(n => n.id === 7)!;
    setNotices(list => [{...item, time: undefined, id: Math.max(...list.map(n => n.id)) + 1,
      vi: "Xuan Le nhắc bạn kiểm tra phím tắt", en: "Xuan Le asked you to check shortcuts"}, ...list]);
    toast(t("Đã nhận lượt nhắc mới · T-204", "New mention received · T-204"));
  }

  function action(id: string, text: string, onClick: () => void, disabled = false) {
    return <Button variant="ghost" className="h-auto min-h-9 justify-start whitespace-normal text-left"
      data-demo-action={id} disabled={disabled} onClick={() => {setOpen(false); onClick();}}>{text}</Button>;
  }
  return <Popover open={open} onOpenChange={setOpen}>
    <PopoverTrigger asChild>
      <Button data-demo size="sm" variant="outline" className="px-2">
        <FlaskConical className="max-sm:hidden"/>Demo
      </Button>
    </PopoverTrigger>
    <PopoverContent align="end" collisionPadding={8} aria-label="Demo"
      className="data-[state=closed]:hidden max-h-[var(--radix-popover-content-available-height)] w-80 max-w-[calc(100vw-16px)] gap-1 overflow-y-auto">
      <p className="px-3 py-1 text-xs font-bold text-muted-foreground">{t("Dữ liệu mẫu · Chỉ trong phiên", "Sample data · This session only")}</p>
      <p className="px-3 pt-1 text-xs font-bold text-muted-foreground">{t("Truy cập và tài khoản", "Access and account")}</p>
      {action("login", t("Đăng nhập", "Sign in"), () => signOut())}
      {action("new-user", t("Người dùng mới", "New user"), startRegistration)}
      {action("invite", t("Nhận lời mời", "Accept invitation"), () => { signOut(); visit("invitations/accept", true); })}
      {role && <>
        {action("role", member ? t("Đổi sang chủ workspace","Switch to workspace owner") : t("Đổi sang thành viên","Switch to member"),
          () => applyWorkspace(workspaceId, { kind: "simulateRole", role: member ? "OWNER" : "MEMBER" }))}
        {action("role-admin", t("Đổi sang quản trị viên","Switch to admin"),
          () => applyWorkspace(workspaceId, { kind: "simulateRole", role: "ADMIN" }))}
        {action("revoke-access", t("Mô phỏng mất quyền workspace", "Simulate loss of workspace access"),
          () => applyWorkspace(workspaceId, { kind: "simulateAccessLoss" }))}
      </>}
      {!empty && <>
        <p className="border-t px-3 pt-2 text-xs font-bold text-muted-foreground">{t("Vai trò và sự kiện", "Roles and events")}</p>
        <label className="flex items-center justify-between gap-2 px-3 py-1">{t("Thao tác CI với vai", "Act on CI as")}
          <select data-demo-actor className="h-9 rounded-md border bg-background px-2" value={failure.actor}
            onChange={e => { setFailure({...failure, actor: e.target.value}); setOpen(false); }}>
            {teamMembers.map(m => <option value={m.initials} key={m.initials}>{m.name}</option>)}
          </select>
        </label>

        <div className="my-1 border-t"/>
        {action("archive-search-task", t("Lưu trữ công việc mẫu T-301", "Archive sample task T-301"),
          () => setSettings(s => ({ ...s, "archived-T-301": "yes" })))}
        {action("mention", t("Phát lượt nhắc · T-204","Send mention · T-204"), mention)}
        {action("timeout", t("AI quá thời gian", "AI timeout"), () => {
          setSettings(s => ({...s, aiTimeout: String(Date.now())})); go("triage");
        })}
        {action("sync-error", t("Mất kết nối hộp thư", "Disconnect inbox"), () => {
          setSettings(s => ({...s, syncError: "yes"})); go("notifications");
        })}
        {action("delivery-error", t("Gây lỗi lần gửi thử CI tiếp theo", "Fail the next CI test delivery"), () => {
          setSettings(s => ({...s, section: "channels", deliveryError: "yes"})); go("settings");
        }, member)}
        <p className="border-t px-3 pt-3 text-xs text-muted-foreground">
          {checking ? "CI #" + (882 + failure.attempts) : failure.phase === "resolved"
            ? t("CI đã đạt. Đặt lại phiên để thử từ đầu.", "CI passed. Reset the session to try again.")
            : t("Chọn “Chờ CI xác nhận” để thử kết quả.", "Choose “Await CI” to test results.")}
        </p>
        <div className="flex">
          {action("fail", t("CI thất bại","CI failed"), () => retest(false), !checking)}
          {action("pass", t("CI đạt","CI passed"), () => retest(true), !checking)}
        </div>
      </>}
      <div className="my-1 border-t"/>
      <p className="px-3 pt-1 text-xs font-bold text-muted-foreground">{t("Phiên đăng nhập", "Sign-in session")}</p>
      {action("renew-soon", t("Làm mới phiên sau 3 giây", "Renew session in 3 seconds"), () => scheduleRefresh(true))}
      {action("expire-soon", t("Hết phiên sau 8 giây", "Expire in 8 seconds"), () => {
        scheduleRefresh(false);
        toast(t("Mở một công việc để thử đăng nhập lại sau 8 giây.", "Open a task to test sign-in again in 8 seconds."));
      })}
      {action("expired", t("Hết phiên đăng nhập", "Session expired"), () => signOut(true))}
      <div className="my-1 border-t"/>
      {action("reset", t("Đặt lại phiên mẫu","Reset demo session"), reset)}
      {action("gallery", t("Về thư viện thành phần","Return to gallery"), () => {location.hash = "board";})}
    </PopoverContent>
  </Popover>;
}
