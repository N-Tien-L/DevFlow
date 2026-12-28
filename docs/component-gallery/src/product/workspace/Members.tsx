import { useState } from "react";
import { MailPlus } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";
import type { WorkspaceFixture } from "../identity/contract";
import { invitationStatus, permits, roleOf, self, type Role, type WorkspaceAction } from "./model";

export const field = "min-h-11 min-w-0 max-w-full rounded-lg border bg-background px-3 text-base sm:text-sm";
export const panel = "min-w-0 rounded-xl border bg-card";
export const row = "flex flex-wrap items-center justify-between gap-3 p-4";
type Translate = ReturnType<typeof useGallery>["t"];

export function roleLabel(role: Role | undefined, t: Translate) {
  if (role === "OWNER") return t("Chủ sở hữu", "Owner");
  if (role === "ADMIN") return t("Quản trị viên", "Admin");
  return t("Thành viên", "Member");
}

export function WorkspaceError({ code }: { code: string }) {
  const { t } = useGallery();
  const messages: Record<string, string> = {
    forbidden: t("Bạn không có quyền thực hiện thao tác này (403).", "You do not have permission for this action (403)."),
    duplicate: t("Email đã có lời mời đang chờ hoặc đã là thành viên.", "A pending invitation or membership already exists for this email."),
    expired: t("Lời mời đã hết hạn.", "The invitation expired."),
    "invalid-email": t("Nhập địa chỉ email hợp lệ.", "Enter a valid email address."),
    "invalid-target": t("Không thể thực hiện thao tác với mục này.", "This item is not eligible for the action."),
    "invalid-board": t("Chọn bảng thuộc workspace này.", "Choose a board in this workspace."),
    "invalid-name": t("Nhập tên workspace từ 1 đến 100 ký tự.", "Enter a workspace name of 1 to 100 characters."),
    "name-mismatch": t("Tên xác nhận phải khớp tên workspace.", "The confirmation must match the workspace name."),
    "erasure-unavailable": t("Dịch vụ xóa dữ liệu workspace tạm thời không khả dụng. Tên xác nhận vẫn được giữ để bạn thử lại.",
      "Workspace data erasure is temporarily unavailable. Your confirmation is kept so you can try the deletion again."),
    "invalid-range": t("Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.", "The start date must be on or before the end date."),
    busy: t("Đang có yêu cầu xuất khác. Hãy thử lại.", "An export is already running. Try again."),
    limit: t("Kết quả vượt giới hạn xuất. Hãy thu hẹp bộ lọc.", "The export exceeds the row limit. Narrow your filters."),
  };
  return <p role="alert" className="wrap-anywhere rounded-lg bg-destructive/10 p-3 text-sm text-destructive">{messages[code] ?? messages["invalid-target"]}</p>;
}

export function Members({ workspace, apply }: { workspace: WorkspaceFixture; apply: (action: WorkspaceAction) => void }) {
  const { t } = useGallery();
  const [query, setQuery] = useState("");
  const [page, setPage] = useState(0);
  const [invite, setInvite] = useState(false);
  const [email, setEmail] = useState("");
  const [inviteRole, setInviteRole] = useState<"ADMIN" | "MEMBER">("MEMBER");
  const [confirmation, setConfirmation] = useState<{ action: WorkspaceAction; name: string } | null>(null);
  const [error, setError] = useState("");
  const role = roleOf(workspace);
  const access = workspace.access;
  if (!access || !permits(role, "members")) return <WorkspaceError code="forbidden"/>;
  const manager = permits(role, "invite");
  const owner = permits(role, "manageMembers");
  const members = access.members.filter(member => member.name.toLowerCase().includes(query.trim().toLowerCase()));
  const size = 3;
  const last = Math.max(0, Math.ceil(members.length / size) - 1);
  const current = Math.min(page, last);

  function execute(action: WorkspaceAction) {
    try {
      apply(action);
      setError("");
      setConfirmation(null);
      if (action.kind === "invite") {
        setEmail("");
        setInvite(false);
      }
    } catch (reason) {
      setError((reason as Error).message);
      setConfirmation(null);
    }
  }
  const confirm = (action: WorkspaceAction, name: string) => { setError(""); setConfirmation({ action, name }); };
  return <>
    {error && <WorkspaceError code={error}/>}
    <section className={panel}>
      <div className={row + " border-b"}>
        <h4 className="font-bold">{t("Thành viên", "Members")} · {access.members.length}</h4>
        {manager && <Button onClick={() => { setError(""); setInvite(!invite); }} aria-expanded={invite}><MailPlus/>{t("Mời thành viên", "Invite member")}</Button>}
        {invite && manager && <form className="flex w-full flex-wrap items-end gap-3" onSubmit={event => {
          event.preventDefault();
          execute({ kind: "invite", email, role: inviteRole });
        }}>
          <label className="grid min-w-0 flex-1 gap-1">Email<input type="email" required maxLength={254} className={field}
            value={email} onChange={event => setEmail(event.target.value)}/></label>
          <label className="grid gap-1">{t("Vai trò lời mời", "Invitation role")}
            <select className={field} value={inviteRole} onChange={event => setInviteRole(event.target.value === "ADMIN" ? "ADMIN" : "MEMBER")} disabled={!owner}>
              <option value="MEMBER">{roleLabel("MEMBER", t)}</option>
              {owner && <option value="ADMIN">{roleLabel("ADMIN", t)}</option>}
            </select>
          </label>
          <Button type="submit">{t("Gửi lời mời", "Send invite")}</Button>
        </form>}
        <input type="search" className={field} value={query} aria-label={t("Tìm thành viên", "Search members")}
          placeholder={t("Tìm thành viên", "Search members")} onChange={event => { setQuery(event.target.value); setPage(0); }}/>
      </div>
      <ul className="divide-y">
        {members.slice(current * size, current * size + size).map(member => <li key={member.id} className={row}>
          <span className="min-w-0 wrap-anywhere"><b>{member.name}</b> · <span>{roleLabel(member.role, t)}</span></span>
          {owner && member.id !== self && member.role !== "OWNER" && <div className="flex flex-wrap gap-2">
            <Button variant="outline" onClick={() => confirm({ kind: "role", memberId: member.id, role: member.role === "ADMIN" ? "MEMBER" : "ADMIN" }, member.name)}>{t("Đổi vai", "Change role")}</Button>
            <Button variant="outline" onClick={() => confirm({ kind: "remove", memberId: member.id }, member.name)}>{t("Loại thành viên", "Remove member")}</Button>
            <Button variant="outline" onClick={() => confirm({ kind: "transfer", memberId: member.id }, member.name)}>{t("Chuyển quyền sở hữu", "Transfer ownership")}</Button>
          </div>}
        </li>)}
      </ul>
      {members.length === 0 && <p className={row}>{t("Không tìm thấy thành viên.", "No members found.")}</p>}
      <Pagination page={current} last={last} change={setPage}/>
    </section>
    {manager && <section className={panel}>
      <h4 className="border-b p-4 font-bold">{t("Lời mời", "Invitations")}</h4>
      {access.invitations.map(item => {
        const status = invitationStatus(item);
        return <div key={item.id} className={row}>
          <span className="min-w-0 wrap-anywhere"><span>{item.email}</span> · {roleLabel(item.role, t)} · {
            status === "PENDING" ? t("Đang chờ", "Pending") : status === "EXPIRED" ? t("Hết hạn", "Expired") : t("Đã thu hồi", "Revoked")
          }</span>
          {status === "PENDING" && <Button variant="outline" onClick={() => confirm({ kind: "revoke", invitationId: item.id }, item.email)}>{t("Thu hồi", "Revoke")}</Button>}
        </div>;
      })}
    </section>}
    {confirmation && <section role="group" aria-label={t("Xác nhận thao tác", "Confirm action")} className={panel + " " + row}>
      <div className="min-w-0 wrap-anywhere">{{
        role: t("Đổi vai", "Change role"), remove: t("Loại thành viên", "Remove member"),
        transfer: t("Chuyển quyền sở hữu", "Transfer ownership"), revoke: t("Thu hồi", "Revoke"),
      }[confirmation.action.kind as "role" | "remove" | "transfer" | "revoke"]} · {confirmation.name}</div>
      <div className="flex gap-2">
        <Button onClick={() => execute(confirmation.action)}>{t("Xác nhận", "Confirm")}</Button>
        <Button variant="outline" onClick={() => setConfirmation(null)}>{t("Huỷ", "Cancel")}</Button>
      </div>
    </section>}
  </>;
}

export function Pagination({ page, last, change }: { page: number; last: number; change: (page: number) => void }) {
  const { t } = useGallery();
  if (last <= 0) return null;
  return <div className={row + " border-t"}>
    <Button variant="outline" disabled={page === 0} onClick={() => change(page - 1)}>{t("Trang trước", "Previous page")}</Button>
    <span aria-live="polite">{page + 1} / {last + 1}</span>
    <Button variant="outline" disabled={page >= last} onClick={() => change(page + 1)}>{t("Trang sau", "Next page")}</Button>
  </div>;
}
