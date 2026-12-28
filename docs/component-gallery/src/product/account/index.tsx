import { useRef, useState, type MouseEvent, type ReactNode } from "react";
import { ArrowDown, ArrowRight, Bell, Check, CircleUserRound, GitFork, KeyRound, Laptop, Mail, Monitor, ShieldCheck, Smartphone, Trash2 } from "lucide-react";
import { Badge } from "@/components/ui/badge";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { useAccountValue, useIdentity } from "../identity/contract";
import { AccountDialog, type Operation } from "./AccountDialog";

const sessions = [
  { id: "current", name: "Chrome · macOS", device: Laptop, location: "Da Nang" },
  { id: "firefox", name: "Firefox · Windows", device: Monitor, location: "Ho Chi Minh City" },
  { id: "safari", name: "Safari · iOS", device: Smartphone, location: "Da Nang" },
  { id: "edge", name: "Edge · Windows", device: Monitor, location: "Hanoi" },
];
const sessionPages = [
  { ids: ["current", "firefox"], nextCursor: "older" },
  { ids: ["safari", "edge"], nextCursor: null },
];
type Token = { id: number; name: string; expiry: number | null };
type SignInMethods = { hasPassword: boolean; github: boolean };

function Panel({ id, title, description, icon, children, danger }: {
  id: string;
  title: string;
  description: string;
  icon: ReactNode;
  children: ReactNode;
  danger?: boolean;
}) {
  return <section aria-labelledby={`account-${id}`} data-account-section={id}
    className={"min-w-0 rounded-2xl border bg-card text-card-foreground shadow-sm " + (danger ? "border-destructive/25" : "")}>
    <div className="flex gap-3 px-4 pt-4 pb-3 sm:px-5 sm:pt-5">
      <div className={"flex size-9 shrink-0 items-center justify-center rounded-lg border " +
        (danger ? "border-destructive/20 bg-destructive/5 text-destructive" : "bg-muted/50 text-muted-foreground")}>{icon}</div>
      <div className="min-w-0">
        <h2 id={`account-${id}`} tabIndex={-1} className="scroll-mt-6 text-base font-semibold tracking-tight focus-visible:outline-ring">{title}</h2>
        <p className="mt-0.5 text-sm leading-relaxed text-muted-foreground">{description}</p>
      </div>
    </div>
    <div className="px-4 pb-4 sm:px-5 sm:pb-5">{children}</div>
  </section>;
}

function Row({ icon, label, detail, action, children }: {
  icon: ReactNode; label: ReactNode; detail: ReactNode; action?: ReactNode; children?: ReactNode;
}) {
  return <div className="flex flex-wrap items-center justify-between gap-2 py-3 sm:flex-nowrap sm:gap-3">
    <div className="flex min-w-0 flex-[1_1_14rem] items-center gap-3">
      <div className="flex size-8 shrink-0 items-center justify-center rounded-md bg-muted/60 text-muted-foreground">{icon}</div>
      <div className="min-w-0">
        <div className="flex flex-wrap items-center gap-x-2 gap-y-1 text-sm font-medium"><span className="min-w-0 wrap-anywhere">{label}</span>{children}</div>
        <div className="mt-0.5 break-words text-xs leading-relaxed text-muted-foreground">{detail}</div>
      </div>
    </div>
    {action}
  </div>;
}

export default function Account() {
  const { t, setSettings } = useGallery();
  const { user, go, mfa, setMfa, setCodes, signOut, setAccountData, workspaces, setWorkspaces } = useIdentity();
  const isDemo = user === "demo";
  const name = isDemo ? "Alex Morgan" : t("Thành viên mới", "New member");
  const email = isDemo ? "alex@example.test" : "new@example.test";
  const [methods, setMethods] = useAccountValue<SignInMethods>("signInMethods", { hasPassword: true, github: false });
  const [owned, setOwned] = useAccountValue<boolean | null>("ownsWorkspace", null);
  const owner = owned ?? workspaces.some(workspace => isDemo ? workspace.id === "devflow" : !workspace.boards.some(board => board.sample));
  const [revoked, setRevoked] = useAccountValue<string[]>("revokedSessions", []);
  const [tokens, setTokens] = useAccountValue<Token[]>("accessTokens", isDemo ? [{ id: 1, name: "Local MCP", expiry: 30 }] : []);
  const [serial, setSerial] = useAccountValue("accessTokenSerial", isDemo ? 1 : 0);
  const [recoveryGeneration, setRecoveryGeneration] = useAccountValue("recoveryGeneration", 0);
  const [operation, setOperation] = useState<Operation>();
  const [olderLoaded, setOlderLoaded] = useState(false);
  const [requestFailure, setRequestFailure] = useState(false);
  const [loadError, setLoadError] = useState(false);
  const [status, setStatus] = useState<{ section: string; text: string }>();
  const opener = useRef<HTMLButtonElement>(null);

  function open(event: MouseEvent<HTMLButtonElement>, next: Operation) {
    opener.current = event.currentTarget;
    setStatus(undefined);
    setOperation(next);
  }

  function restoreFocus() {
    if (opener.current?.isConnected) opener.current.focus();
    else document.getElementById(operation?.type === "revoke-session" ? "account-sessions"
      : operation?.type === "revoke-token" ? "account-tokens" : "account-sign-in")?.focus();
  }

  function feedback(section: string) {
    return status?.section === section && <p role="status" className="mt-3 flex items-start gap-2 rounded-lg border bg-muted/50 p-3 text-sm">
      <Check className="mt-0.5 size-4 shrink-0" />{status.text}
    </p>;
  }

  function apply(input?: { name: string; expiry: number | null }) {
    if (!operation) return { type: "done" } as const;
    if (requestFailure) {
      setRequestFailure(false);
      return { type: "error", message: t("Yêu cầu chưa thực hiện được. Hãy thử lại.", "The request failed. Try again.") } as const;
    }
    switch (operation.type) {
      case "link-github":
      case "unlink-github": {
        const github = operation.type === "link-github";
        if (!github && !methods.hasPassword) return {
          type: "error", message: t("Giữ ít nhất một phương thức đăng nhập.", "Keep at least one sign-in method."),
        } as const;
        setMethods(previous => ({ ...previous, github }));
        setStatus({ section: "sign-in", text: github ? t("Đã liên kết GitHub.", "GitHub linked.") : t("Đã ngắt GitHub.", "GitHub unlinked.") });
        break;
      }
      case "enable-mfa":
      case "replace-codes": {
        const next = recoveryGeneration + 1;
        const values = Array.from({ length: 6 }, (_, index) => `DF-DEMO-${next}${index + 1}`);
        setRecoveryGeneration(next);
        setCodes(values);
        setMfa(true);
        setStatus({ section: "security", text: operation.type === "enable-mfa"
          ? t("Đã bật xác thực hai bước.", "Two-factor authentication enabled.")
          : t("Đã thay mã khôi phục. Bộ mã trước đã hết hiệu lực.", "Recovery codes replaced. Previous codes are invalid.") });
        return { type: "codes", values } as const;
      }
      case "revoke-session":
        if (operation.id === "current") signOut();
        else {
          setRevoked(previous => [...previous, operation.id]);
          setStatus({ section: "sessions", text: t(`Đã thu hồi phiên ${operation.name}.`, `${operation.name} session revoked.`) });
        }
        break;
      case "create-token": {
        if (!input) break;
        const id = serial + 1;
        setSerial(id);
        setTokens(previous => [...previous, { id, name: input.name, expiry: input.expiry }]);
        setStatus({ section: "tokens", text: t("Đã tạo mã truy cập.", "Access token created.") });
        return { type: "token", name: input.name } as const;
      }
      case "revoke-token":
        setTokens(previous => previous.filter(token => String(token.id) !== operation.id));
        setStatus({ section: "tokens", text: t(`Đã thu hồi “${operation.name}”.`, `“${operation.name}” revoked.`) });
        break;
      case "delete-account":
        if (owner) return {
          type: "error", message: t("Hãy chuyển quyền sở hữu workspace trước.", "Transfer workspace ownership first."),
        } as const;
        setAccountData({});
        setWorkspaces([]);
        setCodes([]);
        setMfa(false);
        signOut();
        break;
    }
    return { type: "done" } as const;
  }

  const listedSessions = sessions.filter(session => !revoked.includes(session.id) &&
    (sessionPages[0].ids.includes(session.id) || (olderLoaded && sessionPages[1].ids.includes(session.id))) &&
    (isDemo || session.id === "current"));
  const nextCursor = isDemo ? sessionPages[olderLoaded ? 1 : 0].nextCursor : null;
  const links = [
    { id: "profile", label: t("Hồ sơ", "Profile"), Icon: CircleUserRound },
    { id: "sign-in", label: t("Đăng nhập", "Sign-in methods"), Icon: GitFork },
    { id: "security", label: t("Bảo mật", "Security"), Icon: ShieldCheck },
    { id: "sessions", label: t("Phiên đăng nhập", "Browser sessions"), Icon: Monitor },
    { id: "tokens", label: t("Mã truy cập", "Access tokens"), Icon: KeyRound },
    { id: "notifications", label: t("Thông báo", "Notifications"), Icon: Bell },
  ];

  return <div data-account className="space-y-6 sm:space-y-8">
    <div className="space-y-1.5">
      <h1 className="text-2xl font-bold tracking-tight sm:text-3xl">{t("Cài đặt tài khoản", "Account settings")}</h1>
      <p className="text-sm leading-relaxed text-muted-foreground">{t("Quản lý hồ sơ, đăng nhập và quyền truy cập cá nhân.", "Manage your profile, sign-in methods, and personal access.")}</p>
    </div>
    <div className="grid min-w-0 items-start gap-5 lg:grid-cols-[12rem_minmax(0,1fr)] lg:gap-8">
      <aside className="min-w-0 lg:sticky lg:top-6">
        <nav aria-label={t("Mục cài đặt tài khoản", "Account settings sections")} className="grid grid-cols-2 gap-1 rounded-2xl border bg-card p-1.5 shadow-sm sm:grid-cols-3 lg:grid-cols-1">
          {links.map(({ id, label, Icon }) => <Button key={id} variant="ghost"
            className="min-h-11 min-w-0 justify-start px-2 text-left whitespace-normal sm:px-3"
            onClick={() => document.getElementById(`account-${id}`)?.focus()}><Icon />{label}</Button>)}
        </nav>
        <DemoOnly><details data-account-scenarios className="mt-3 rounded-2xl border border-dashed bg-card p-3 text-xs">
          <summary className="min-h-8 cursor-pointer py-2 text-sm font-medium focus-visible:outline-ring">{t("Tình huống demo", "Demo scenarios")}</summary>
          <div className="grid gap-3 pt-2 text-muted-foreground">
            <p>{t("Chỉ dùng dữ liệu mẫu. Thay đổi tồn tại trong phiên demo.", "Use sample data only. Changes last for the demo session.")}</p>
            <label className="flex min-h-8 items-center gap-2"><input type="checkbox" data-account-scenario="github-only" className="size-4 accent-primary"
              checked={!methods.hasPassword} onChange={event => setMethods(event.target.checked ? { hasPassword: false, github: true } : { ...methods, hasPassword: true })}/>
              {t("Chỉ đăng nhập GitHub", "GitHub-only sign-in")}</label>
            <label className="flex min-h-8 items-center gap-2"><input type="checkbox" data-account-scenario="owner" className="size-4 accent-primary"
              checked={owner} onChange={event => setOwned(event.target.checked)}/>{t("Chủ sở hữu workspace", "Workspace owner")}</label>
            <label className="flex min-h-8 items-center gap-2"><input type="checkbox" data-account-scenario="request-error" className="size-4 accent-primary"
              checked={requestFailure} onChange={event => setRequestFailure(event.target.checked)}/>{t("Lỗi ở yêu cầu kế tiếp", "Fail the next request")}</label>
          </div>
        </details></DemoOnly>
      </aside>

      <div className="grid min-w-0 gap-4">
        <Panel id="profile" title={t("Hồ sơ", "Profile")} description={t("Thông tin hiển thị trong workspace của bạn.", "Information displayed in your workspaces.")} icon={<CircleUserRound className="size-4" />}>
          <div className="flex items-center gap-3 rounded-lg border bg-muted/25 px-3 py-3 sm:px-4">
            <span aria-hidden="true" className="grid size-11 shrink-0 place-items-center rounded-full bg-primary/10 text-sm font-semibold text-primary">{isDemo ? "AM" : "N"}</span>
            <dl className="min-w-0 leading-snug">
              <dt className="sr-only">{t("Họ tên", "Name")}</dt><dd className="break-words text-sm font-semibold">{name}</dd>
              <dt className="sr-only">Email</dt><dd className="break-all text-sm text-muted-foreground">{email}</dd>
            </dl>
          </div>
        </Panel>

        <Panel id="sign-in" title={t("Phương thức đăng nhập", "Sign-in methods")}
          description={t("Quản lý các cách bạn đăng nhập vào DevFlow.", "Manage how you sign in to DevFlow.")} icon={<GitFork className="size-4" />}>
          <div className="divide-y border-t border-b">
            <Row icon={<Mail className="size-4" />} label={t("Email và mật khẩu", "Email and password")}
              detail={methods.hasPassword ? email : t("Tài khoản này dùng GitHub.", "This account uses GitHub.")}>
              <Badge variant="secondary">{methods.hasPassword ? t("Đã thiết lập", "Set up") : t("Chưa thiết lập", "Unavailable")}</Badge>
            </Row>
            <Row icon={<GitFork className="size-4" />} label="GitHub"
              detail={methods.github ? "alex-demo" : t("Sử dụng tài khoản GitHub để đăng nhập.", "Use your GitHub account to sign in.")}
              action={methods.github
                ? <Button variant="outline" className="min-h-11" data-account-action="unlink-github" onClick={event => open(event, { type: "unlink-github" })}>{t("Ngắt liên kết", "Unlink")}</Button>
                : <Button variant="outline" className="min-h-11" data-account-action="link-github" onClick={event => open(event, { type: "link-github" })}>{t("Liên kết GitHub", "Link GitHub")}</Button>}>
              <Badge variant="secondary">{methods.github ? t("Đã liên kết", "Connected") : t("Chưa liên kết", "Disconnected")}</Badge>
            </Row>
          </div>
          {feedback("sign-in")}
        </Panel>

        <Panel id="security" title={t("Xác thực hai bước", "Two-factor authentication")}
          description={t("Bảo vệ đăng nhập bằng mã từ ứng dụng xác thực.", "Protect your sign-in with a code from an authenticator app.")} icon={<ShieldCheck className="size-4" />}>
          <div className="border-y">
            <Row icon={<ShieldCheck className="size-4" />} label={t("Ứng dụng xác thực", "Authenticator app")}
              detail={mfa ? t("Thay mã nếu bạn làm mất bộ hiện tại.", "Replace your recovery codes if you lose them.") : t("Dùng ứng dụng xác thực để hoàn tất thiết lập.", "Use an authenticator app to finish setup.")}
              action={mfa
                ? <Button variant="outline" className="min-h-11" data-account-action="replace-codes" onClick={event => open(event, { type: "replace-codes" })}>{t("Thay mã khôi phục", "Replace recovery codes")}</Button>
                : <Button className="min-h-11" data-account-action="enable-mfa" onClick={event => open(event, { type: "enable-mfa" })}>{t("Bật xác thực hai bước", "Enable two-factor authentication")}</Button>}>
              <Badge variant={mfa ? "default" : "secondary"}>{mfa ? t("Đang bật", "Enabled") : t("Chưa bật", "Disabled")}</Badge>
            </Row>
          </div>
          {feedback("security")}
        </Panel>

        <Panel id="sessions" title={t("Phiên đăng nhập", "Browser sessions")}
          description={t("Xem trình duyệt đang đăng nhập và kết thúc phiên bạn không còn dùng.", "Review signed-in browsers and end sessions you no longer use.")} icon={<Monitor className="size-4" />}>
          <ul className="divide-y border-y">
            {listedSessions.map(({ id, name: deviceName, location, device: Icon }) => <li key={id} data-account-session={id}>
              <Row icon={<Icon className="size-4" />} label={deviceName}
                detail={`${location} · ${id === "current" ? t("Đang hoạt động", "Active now") : t("Hoạt động gần đây", "Recently active")}`}
                action={<Button variant="ghost" className="min-h-11" data-account-action="revoke-session"
                  aria-label={t(`Thu hồi phiên ${deviceName}`, `Revoke ${deviceName} session`)}
                  onClick={event => open(event, { type: "revoke-session", id, name: deviceName })}>{t("Thu hồi", "Revoke")}</Button>}>
                {id === "current" && <Badge variant="secondary">{t("Phiên hiện tại", "Current session")}</Badge>}
              </Row>
            </li>)}
          </ul>
          {nextCursor && <Button variant="outline" className="mt-3 min-h-11" data-account-action="load-sessions" data-account-cursor={nextCursor}
            onClick={() => {
              if (requestFailure) { setRequestFailure(false); setLoadError(true); }
              else { setLoadError(false); setOlderLoaded(true); }
            }}><ArrowDown />{loadError ? t("Thử lại", "Retry") : t("Tải thêm phiên", "Load more sessions")}</Button>}
          {loadError && <p role="alert" className="mt-2 text-sm text-destructive">{t("Không tải được danh sách phiên.", "Couldn’t load your sessions.")}</p>}
          {feedback("sessions")}
        </Panel>

        <Panel id="tokens" title={t("Mã truy cập cá nhân", "Personal access tokens")}
          description={t("Tạo và thu hồi mã dùng cho cấu hình MCP.", "Create and revoke tokens for MCP configuration.")} icon={<KeyRound className="size-4" />}>
          {tokens.length ? <ul className="divide-y border-y">
            {tokens.map(token => <li key={token.id} data-account-token={token.id}>
              <Row icon={<KeyRound className="size-4" />} label={token.name}
                detail={token.expiry === null ? t("Không hết hạn", "No expiration") : t(`Hết hạn sau ${token.expiry} ngày`, `Expires in ${token.expiry} days`)}
                action={<Button variant="ghost" className="min-h-11" data-account-action="revoke-token"
                  aria-label={t(`Thu hồi mã ${token.name}`, `Revoke ${token.name} token`)}
                  onClick={event => open(event, { type: "revoke-token", id: String(token.id), name: token.name })}>{t("Thu hồi", "Revoke")}</Button>} />
            </li>)}
          </ul> : <p className="rounded-lg border border-dashed p-4 text-sm text-muted-foreground">{t("Chưa có mã truy cập cá nhân.", "You have no personal access tokens.")}</p>}
          <Button className="mt-3 min-h-11" data-account-action="create-token" onClick={event => open(event, { type: "create-token" })}>
            {t("Tạo mã truy cập", "Create access token")}
          </Button>
          {feedback("tokens")}
        </Panel>

        <Panel id="notifications" title={t("Tùy chọn thông báo", "Notification preferences")}
          description={isDemo ? t("Chọn kênh và lịch nhận thông báo trong workspace.", "Choose when and where you receive workspace notifications.") :
            t("Tùy chọn xuất hiện khi bạn tham gia workspace có thông báo.", "Preferences become available when you join a workspace with notifications.")} icon={<Bell className="size-4" />}>
          {isDemo && <Button variant="outline" className="min-h-11" data-account-action="notifications" onClick={() => {
            setSettings(current => ({ ...current, section: "preferences" }));
            go("settings");
          }}>
            {t("Mở cài đặt thông báo", "Open notification settings")}<ArrowRight />
          </Button>}
        </Panel>

        <Panel id="delete" title={t("Xóa tài khoản", "Delete account")} danger
          description={t("Xóa hồ sơ và kết thúc phiên hiện tại.", "Remove your profile and end the current session.")} icon={<Trash2 className="size-4" />}>
          <Button variant="destructive" className="min-h-11" data-account-action="delete-account" onClick={event => open(event, { type: "delete-account" })}>
            {t("Xóa tài khoản", "Delete account")}
          </Button>
        </Panel>
      </div>
    </div>
    {operation && <AccountDialog operation={operation} hasPassword={methods.hasPassword} owner={owner}
      lastMethod={!methods.hasPassword && methods.github} restoreFocus={restoreFocus} close={() => setOperation(undefined)} apply={apply}/>}
  </div>;
}
