import { useRef, useState } from "react";
import { ArrowRight, CircleCheck, Mail, ShieldAlert } from "lucide-react";
import { Button } from "../../components/ui/button";
import { useGallery } from "../../gallery";
import { useIdentity, type WorkspaceFixture } from "../identity/contract";
import { action, actions, card, Feedback, Heading, RequestFeedback, Scenarios, useRetry, WorkspaceAvatar } from "./Presentation";

type InviteScenario = "normal" | "wrong" | "expired" | "revoked" | "already" | "server" | "rate";
const invitedWorkspace: WorkspaceFixture = { id: "preview-invite-workspace", name: "Design Systems", boards: [] };
const recipient = "alex@example.test";

export function Invitation() {
  const { t } = useGallery();
  const { session, user, workspaces, setWorkspaces, selectWorkspace, go, loginForInvite } = useIdentity();
  const [scenario, setScenario] = useState<InviteScenario>("normal");
  const [accepted, setAccepted] = useState<{ workspace: WorkspaceFixture; already: boolean }>();
  const [failure, setFailure] = useState<"expired" | "revoked" | "wrong">();
  const accepting = useRef(false);
  const retry = useRetry();
  const isGuest = session !== "authenticated";
  const preview = scenario === "already" ? workspaces[0] ?? invitedWorkspace : invitedWorkspace;
  const workspace = accepted?.workspace ?? preview;

  function accept() {
    if (isGuest || accepting.current || retry.seconds > 0) return;
    if (scenario === "expired" || scenario === "revoked") {
      setFailure(scenario);
      return;
    }
    if (scenario === "wrong" || user === "new") {
      setFailure("wrong");
      return;
    }
    if (scenario === "server" || scenario === "rate") {
      retry.fail(scenario);
      setScenario("normal");
      return;
    }

    accepting.current = true;
    const existing = workspaces.find((item) => item.id === workspace.id);
    if (!existing) {
      setWorkspaces((current) => current.some((item) => item.id === workspace.id) ? current : [...current, workspace]);
    }
    setAccepted({ workspace: existing ?? workspace, already: Boolean(existing) });
  }

  const title = accepted?.already ? t("Bạn đã là thành viên", "You’re already a member")
    : accepted ? t("Đã tham gia workspace", "You joined the workspace")
    : failure === "expired" ? t("Lời mời đã hết hạn", "This invitation has expired")
    : failure === "revoked" ? t("Lời mời đã bị thu hồi", "This invitation was revoked")
    : failure === "wrong" ? t("Tài khoản không khớp", "This invitation is for a different account")
    : t("Lời mời tham gia workspace", "Workspace invitation");
  const description = accepted?.already
    ? t("Vai trò hiện tại của bạn được giữ nguyên.", "Your current workspace role stays the same.")
    : accepted ? t("Bạn có thể mở workspace và xem board của nhóm.", "Open the workspace to view your team’s boards.")
    : failure === "wrong" ? t("Đăng nhập bằng địa chỉ email được mời để tiếp tục.", "Sign in with the invited email address to continue.")
    : failure ? t("Hãy nhờ quản trị viên workspace gửi lời mời mới.", "Ask a workspace administrator to send a new invitation.")
    : isGuest ? t("Đăng nhập bằng email được mời để tham gia.", "Sign in with the invited email address to join.")
    : t("Chấp nhận lời mời để tham gia nhóm trong DevFlow.", "Accept the invitation to join the team in DevFlow.");

  return (
    <div className="mx-auto max-w-lg space-y-5">
      <Heading title={title} description={description} icon={accepted ? CircleCheck : failure ? ShieldAlert : Mail}
        focusKey={accepted ? "accepted" : failure ?? "invitation"} />
      <section aria-label={t("Chi tiết lời mời", "Invitation details")} className={`${card} space-y-4 p-4 sm:p-6`}>
        {failure === "expired" || failure === "revoked" ? <Feedback>{title}</Feedback> : (
          <div className="flex gap-3.5 rounded-xl border border-border bg-muted/40 p-4">
            <WorkspaceAvatar name={workspace.name} seed={workspace.id} size="md" />
            <dl className="min-w-0 space-y-2">
              <div><dt className="text-xs font-medium text-muted-foreground">Workspace</dt>
                <dd className="break-words text-sm font-semibold">{workspace.name}</dd></div>
              {!accepted && <div>
                <dt className="text-xs font-medium text-muted-foreground">{t("Email được mời", "Invited email")}</dt>
                <dd className="break-all text-sm font-medium">{recipient}</dd>
              </div>}
              {!accepted?.already && <div>
                <dt className="text-xs font-medium text-muted-foreground">{t("Vai trò", "Role")}</dt>
                <dd className="text-sm font-medium">{t("Thành viên", "Member")}</dd>
              </div>}
            </dl>
          </div>
        )}
        <RequestFeedback failure={accepted || failure ? null : retry.failure} seconds={retry.seconds} />
        <div className={actions}>
          {accepted ? <Button className={action} onClick={() => { selectWorkspace(workspace.id); go("boards"); }}>
            {t("Mở workspace", "Open workspace")}<ArrowRight aria-hidden />
          </Button> : failure === "wrong" || isGuest ? <Button className={action} onClick={loginForInvite}>
            {failure ? t("Đổi tài khoản", "Switch account") : t("Đăng nhập để chấp nhận", "Sign in to accept")}<ArrowRight aria-hidden />
          </Button> : !failure && <Button className={action} disabled={retry.seconds > 0} onClick={accept}>
            {retry.failure ? t("Thử lại", "Retry") : t("Tham gia workspace", "Join workspace")}<ArrowRight aria-hidden />
          </Button>}
          {(!isGuest || failure) && <Button className={action} variant="outline" onClick={() => go(isGuest ? "login" : "workspaces")}>
            {isGuest ? t("Quay lại đăng nhập", "Back to sign in") : t("Xem tất cả workspace", "All workspaces")}
          </Button>}
        </div>
      </section>
      {!accepted && !isGuest && <Scenarios id="invite-scenario" value={scenario} onChange={(next) => {
        setScenario(next);
        setFailure(undefined);
        retry.clear();
      }} options={[
        ["normal", t("Lời mời hợp lệ", "Valid invitation")],
        ["wrong", t("Sai tài khoản", "Wrong account")],
        ["expired", t("Hết hạn", "Expired")],
        ["revoked", t("Đã thu hồi", "Revoked")],
        ...(workspaces.length > 0 ? [["already", t("Đã là thành viên", "Already a member")] as const] : []),
        ["rate", t("Giới hạn lần gửi tiếp theo (429)", "Rate limit the next attempt (429)")],
        ["server", t("Lỗi dịch vụ ở lần gửi tiếp theo (503)", "Fail the next attempt (503)")],
      ]} />}
    </div>
  );
}
