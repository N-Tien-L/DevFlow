import { useLayoutEffect, useRef, useState, type FormEvent } from "react";
import { CheckCircle2, GitFork, ScanLine } from "lucide-react";
import { Button } from "@/components/ui/button";
import { Dialog, DialogContent, DialogDescription, DialogFooter, DialogHeader, DialogTitle } from "@/components/ui/dialog";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";
import { useGallery } from "@/gallery";
import { CopyAction } from "@/sections/CopyAction";

export type Operation =
  | { type: "link-github" | "unlink-github" | "enable-mfa" | "replace-codes" | "create-token" | "delete-account" }
  | { type: "revoke-session" | "revoke-token"; id: string; name: string };

type Result =
  | { type: "done" }
  | { type: "error"; message: string }
  | { type: "codes"; values: string[] }
  | { type: "token"; name: string };

const samplePassword = "DemoFlow123";
const mockToken = "EXAMPLE_TOKEN_NOT_VALID";
const mockSnippet = JSON.stringify({
  mcpServers: {
    devflow: {
      url: "https://example.invalid/mcp",
      headers: { Authorization: `Bearer ${mockToken}` },
    },
  },
}, null, 2);

type Stage = "reauth" | "verify" | "confirm" | "token-form";

export function AccountDialog({ operation, hasPassword, owner, lastMethod, restoreFocus, close, apply }: {
  operation: Operation;
  hasPassword: boolean;
  owner: boolean;
  lastMethod: boolean;
  restoreFocus: () => void;
  close: () => void;
  apply: (input?: { name: string; expiry: number | null }) => Result;
}) {
  const { t } = useGallery();
  const { type } = operation;
  const needsReauth = type === "link-github" || type === "unlink-github" || type === "enable-mfa" || type === "delete-account";
  const blocked = type === "unlink-github" && lastMethod;
  const [stage, setStage] = useState<Stage>(() => {
    if (needsReauth && !blocked) return "reauth";
    if (type === "replace-codes") return "verify";
    return type === "create-token" ? "token-form" : "confirm";
  });
  const [value, setValue] = useState("");
  const [expiry, setExpiry] = useState("30");
  const [error, setError] = useState("");
  const [invalid, setInvalid] = useState(false);
  const [receipt, setReceipt] = useState<Extract<Result, { type: "codes" | "token" }>>();
  const field = useRef<HTMLInputElement>(null);
  const confirm = useRef<HTMLButtonElement>(null);
  const cancel = useRef<HTMLButtonElement>(null);

  useLayoutEffect(() => {
    if (receipt || (stage === "confirm" && !blocked)) cancel.current?.focus();
    else if (field.current) field.current.focus();
    else confirm.current?.focus();
  }, [stage, receipt, blocked]);

  const titles = {
    "link-github": t("Liên kết GitHub", "Link GitHub"),
    "unlink-github": t("Ngắt liên kết GitHub", "Unlink GitHub"),
    "enable-mfa": t("Bật xác thực hai bước", "Enable two-factor authentication"),
    "replace-codes": t("Thay mã khôi phục", "Replace recovery codes"),
    "revoke-session": t("Thu hồi phiên", "Revoke session"),
    "create-token": t("Tạo mã truy cập", "Create access token"),
    "revoke-token": t("Thu hồi mã truy cập", "Revoke access token"),
    "delete-account": t("Xóa tài khoản", "Delete account"),
  };
  const descriptions = {
    "link-github": t("Thêm tài khoản GitHub mẫu làm phương thức đăng nhập.", "Add the sample GitHub account as a sign-in method."),
    "unlink-github": blocked
      ? t("Giữ ít nhất một phương thức đăng nhập. GitHub là phương thức duy nhất của tài khoản này.", "Keep at least one sign-in method. GitHub is this account’s only sign-in method.")
      : t("Phương thức đăng nhập GitHub sẽ bị gỡ khỏi tài khoản mẫu.", "GitHub sign-in will be removed from the sample account."),
    "enable-mfa": t("Xác minh danh tính rồi nhập mã từ ứng dụng xác thực mẫu.", "Verify your identity and enter the sample authenticator code."),
    "replace-codes": t("Mã mới sẽ thay toàn bộ mã hiện tại. Mỗi bộ chỉ hiển thị một lần.", "A new set replaces all existing codes. Each set is shown once."),
    "revoke-session": "name" in operation ? t(
      `Kết thúc phiên ${operation.name}?`, `End the ${operation.name} session?`,
    ) : "",
    "create-token": t("Đặt tên và thời hạn cho mã giả dùng trong ví dụ cấu hình MCP.", "Name the sample token and choose an expiration for the MCP configuration example."),
    "revoke-token": "name" in operation ? t(
      `Thu hồi mã “${operation.name}” và xóa mã khỏi danh sách?`, `Revoke “${operation.name}” and remove it from the list?`,
    ) : "",
    "delete-account": t("Xóa hồ sơ mẫu và kết thúc phiên hiện tại. Hành động này cần xác minh danh tính.", "Delete the sample profile and end this session. This action requires identity verification."),
  };
  const destructive = type === "delete-account" || type === "revoke-token" || type === "revoke-session" || type === "unlink-github";
  const label = stage === "reauth"
    ? hasPassword ? t("Xác minh mật khẩu", "Verify password") : t("Xác minh với GitHub mẫu", "Verify with sample GitHub")
    : stage === "verify" && type === "enable-mfa" ? t("Xác nhận thiết lập", "Confirm setup")
    : titles[type];

  function reject(message: string) {
    setInvalid(true);
    setError(message);
    field.current?.focus();
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (receipt || blocked) return;
    setError("");
    setInvalid(false);
    if (stage === "reauth") {
      if (hasPassword && value !== samplePassword) {
        reject(t("Mật khẩu mẫu không đúng. Dùng mật khẩu mẫu bên dưới.", "Incorrect sample password. Use the sample password below."));
        return;
      }
      setValue("");
      setStage(type === "enable-mfa" ? "verify" : "confirm");
      return;
    }
    if (stage === "verify" && value !== "123456") {
      reject(t("Mã xác thực không đúng. Hãy kiểm tra rồi thử lại.", "The authenticator code is incorrect. Check it and try again."));
      return;
    }
    const name = value.trim();
    if (stage === "token-form" && !name) {
      reject(t("Nhập tên cho mã truy cập.", "Enter a token name."));
      return;
    }
    const result = apply(stage === "token-form" ? { name, expiry: expiry === "never" ? null : Number(expiry) } : undefined);
    if (result.type === "done") close();
    else if (result.type === "error") setError(result.message);
    else {
      setValue("");
      setReceipt(result);
    }
  }

  const description = receipt?.type === "codes"
    ? t("Lưu bộ mã mẫu trước khi đóng. Bạn chỉ có thể tạo bộ mới sau đó.", "Save this sample set before closing. After closing, you can only generate a new set.")
    : receipt?.type === "token"
      ? t("Sao chép thông tin mẫu trước khi đóng. Mã chỉ hiển thị ở bước này.", "Copy the sample details before closing. The token is visible only at this step.")
      : descriptions[type];
  const title = receipt?.type === "codes" ? t("Mã khôi phục mẫu", "Sample recovery codes")
    : receipt?.type === "token" ? t("Đã tạo mã truy cập mẫu", "Sample access token created") : titles[type];

  return <Dialog open onOpenChange={open => { if (!open) close(); }}>
    <DialogContent className="max-h-[calc(100dvh-2rem)] overflow-y-auto sm:max-w-md"
      onOpenAutoFocus={event => {
        event.preventDefault();
        (field.current ?? (stage === "confirm" && !blocked ? cancel.current : confirm.current))?.focus();
      }}
      onCloseAutoFocus={event => { event.preventDefault(); restoreFocus(); }}
      onPointerDownOutside={event => event.preventDefault()}
      data-account-dialog={type}>
      <DialogHeader className="pr-8">
        <DialogTitle>{title}</DialogTitle>
        <DialogDescription className="break-words">{description}</DialogDescription>
      </DialogHeader>
      {receipt ? <>
        {receipt.type === "codes"
          ? <div className="grid gap-3" data-account-receipt="codes">
              <ul aria-label={title} className="grid grid-cols-2 gap-2 rounded-lg border bg-muted/50 p-3 font-mono text-xs sm:grid-cols-3">
                {receipt.values.map(code => <li key={code}>{code}</li>)}
              </ul>
              <CopyAction label={t("Sao chép bộ mã", "Copy recovery codes")} value={receipt.values.join("\n")} />
            </div>
          : <div className="grid min-w-0 gap-3" data-account-receipt="token">
              <p className="flex min-w-0 items-center gap-2 text-sm font-medium"><CheckCircle2 className="size-4 shrink-0" /><span className="break-all">{receipt.name}</span></p>
              <code className="break-all rounded-lg border bg-muted/50 p-3 font-mono text-xs">{mockToken}</code>
              <pre className="min-w-0 max-w-full overflow-auto rounded-lg border bg-muted/50 p-3 font-mono text-xs" tabIndex={0}
                aria-label={t("Cấu hình MCP mẫu", "Sample MCP configuration")}><code>{mockSnippet}</code></pre>
              <div className="flex flex-wrap gap-2">
                <CopyAction label={t("Sao chép mã mẫu", "Copy sample token")} value={mockToken} />
                <CopyAction label={t("Sao chép cấu hình MCP", "Copy MCP snippet")} value={mockSnippet} />
              </div>
            </div>}
        <DialogFooter><Button type="button" className="min-h-11" ref={cancel} onClick={close}>{t("Xong", "Done")}</Button></DialogFooter>
      </> : <form className="grid min-w-0 gap-4" onSubmit={submit} noValidate>
        {stage === "reauth" && hasPassword && <div className="grid gap-2">
          <Label htmlFor="account-password">{t("Mật khẩu mẫu", "Sample password")}</Label>
          <Input id="account-password" data-account-field="password" ref={field} type="password" autoComplete="off" className="min-h-11"
            value={value} aria-invalid={invalid || undefined} aria-describedby={invalid ? "account-error account-password-hint" : "account-password-hint"}
            onChange={event => { setValue(event.target.value); setInvalid(false); setError(""); }} />
          <p id="account-password-hint" className="text-xs text-muted-foreground">{t("Dùng mật khẩu mẫu", "Use the sample password")} <code className="font-medium text-foreground">{samplePassword}</code></p>
        </div>}
        {stage === "reauth" && !hasPassword && <p className="flex items-center gap-2 rounded-lg border bg-muted/40 p-3 text-sm">
          <GitFork className="size-4" /> alex-demo · GitHub
        </p>}
        {stage === "verify" && <div className="grid gap-2">
          <div id="account-code-hint" className="flex items-center gap-3 rounded-lg border bg-muted/40 p-3 text-sm">
            <ScanLine aria-hidden="true" className="size-5 shrink-0 text-muted-foreground" />
            <span>{t("Mã xác thực mẫu", "Sample authenticator code")} <code className="font-mono font-semibold">123456</code></span>
          </div>
          <Label htmlFor="account-code">{t("Mã xác thực", "Authenticator code")}</Label>
          <Input id="account-code" data-account-field="otp" ref={field} inputMode="numeric" autoComplete="off" maxLength={6}
            className="min-h-11 font-mono tracking-widest" value={value} aria-invalid={invalid || undefined}
            aria-describedby={invalid ? "account-error account-code-hint" : "account-code-hint"}
            onChange={event => { setValue(event.target.value.replace(/\D/g, "")); setInvalid(false); setError(""); }} />
        </div>}
        {stage === "token-form" && <div className="grid gap-2">
          <Label htmlFor="account-token-name">{t("Tên mã", "Token name")}</Label>
          <Input id="account-token-name" data-account-field="token-name" ref={field} value={value} maxLength={100} className="min-h-11"
            placeholder={t("Ví dụ: MCP trên máy làm việc", "Example: Work laptop MCP")} aria-invalid={invalid || undefined}
            aria-describedby={invalid ? "account-error" : undefined}
            onChange={event => { setValue(event.target.value); setInvalid(false); setError(""); }} />
          <Label htmlFor="account-token-expiry" className="mt-2">{t("Hết hạn", "Expiration")}</Label>
          <select id="account-token-expiry" data-account-field="token-expiry" value={expiry} onChange={event => setExpiry(event.target.value)}
            className="min-h-11 min-w-0 rounded-lg border border-input bg-background px-3 text-sm focus-visible:outline-2 focus-visible:outline-ring">
            {[30, 90, 365].map(days => <option key={days} value={days}>{t(`${days} ngày`, `${days} days`)}</option>)}
            <option value="never">{t("Không hết hạn", "No expiration")}</option>
          </select>
        </div>}
        {stage === "confirm" && type === "delete-account" && owner &&
          <p className="rounded-lg border border-destructive/25 bg-destructive/5 p-3 text-sm text-destructive" data-account-owner-warning>
            {t("Bạn vẫn là chủ sở hữu duy nhất của một workspace. Chuyển quyền sở hữu hoặc xóa workspace trước khi xóa tài khoản.", "You still own a workspace. Transfer ownership or delete that workspace before deleting this account.")}
          </p>}
        {stage === "confirm" && type === "revoke-session" && "id" in operation && operation.id === "current" &&
          <p className="text-sm text-muted-foreground">{t("Bạn sẽ đăng xuất khỏi trình duyệt này.", "You will be signed out of this browser.")}</p>}
        {error && <p role="alert" id="account-error" className="rounded-lg border border-destructive/25 bg-destructive/5 p-3 text-sm text-destructive">{error}</p>}
        <DialogFooter className="mt-0">
          {blocked ? <Button type="button" ref={confirm} className="min-h-11" onClick={close}>{t("Đóng", "Close")}</Button> : <>
            <Button type="button" ref={cancel} variant="outline" className="min-h-11" onClick={close}>{t("Hủy", "Cancel")}</Button>
            <Button type="submit" ref={confirm} data-account-confirm
              data-account-reauth={stage === "reauth" ? hasPassword ? "password" : "github" : undefined}
              disabled={stage === "confirm" && type === "delete-account" && owner}
              variant={stage === "confirm" && destructive ? "destructive" : "default"} className="min-h-11">
              {stage === "reauth" && !hasPassword && <GitFork />}{label}
            </Button>
          </>}
        </DialogFooter>
      </form>}
    </DialogContent>
  </Dialog>;
}
