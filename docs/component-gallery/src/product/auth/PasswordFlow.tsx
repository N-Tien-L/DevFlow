import { useState, type FormEvent } from "react";
import { Clock3, KeyRound, MailCheck, MailOpen } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { useIdentity } from "../identity/contract";
import { AuthCard, DemoOptions, Feedback, Field, PasswordChecklist, Primary, Secondary, TextAction, passwordRules, useCooldown } from "./controls";
import EmailForm from "./EmailForm";

export type LinkState = "missing" | "valid" | "expired" | "used";
type LinkScenario = "normal" | "rate-limit" | "unavailable";
type MailPurpose = "verify" | "reset";

export function MailSent({ purpose, onOpen }: { purpose: MailPurpose; onOpen: () => void }) {
  const { t } = useGallery();
  const { go } = useIdentity();
  const verification = purpose === "verify";
  return (
    <AuthCard icon={<MailOpen />} route={verification ? "register" : "forgot-password"} title={t("Kiểm tra hộp thư", "Check your inbox")}
      description={verification
        ? t("Nếu địa chỉ email đủ điều kiện, bạn sẽ nhận được hướng dẫn xác minh hoặc đăng nhập.", "If the email address is eligible, you’ll receive instructions to verify it or sign in.")
        : t("Nếu địa chỉ email khớp với một tài khoản, bạn sẽ nhận được liên kết đặt lại mật khẩu.", "If the email address matches an account, you’ll receive a link to reset your password.")}
      footer={<TextAction onClick={() => go("login")}>{t("Quay lại đăng nhập", "Back to sign in")}</TextAction>}>
      <DemoOnly><p className="text-sm text-muted-foreground">{t("Mở liên kết mẫu bên dưới để tiếp tục trong bản mô phỏng.", "Open the demo link below to continue the simulation.")}</p></DemoOnly>
      <DemoOnly><Secondary data-auth-open-link onClick={onOpen}>
        {verification ? t("Mở liên kết xác minh mẫu", "Open demo verification link") : t("Mở liên kết đặt lại mẫu", "Open demo reset link")}
      </Secondary></DemoOnly>
    </AuthCard>
  );
}

export default function PasswordFlow({ purpose, link, onLink, onComplete }: {
  purpose: MailPurpose;
  link: LinkState;
  onLink: (value: LinkState) => void;
  onComplete: () => void;
}) {
  const { t } = useGallery();
  const { go } = useIdentity();
  const [password, setPassword] = useState("");
  const [confirm, setConfirm] = useState("");
  const [validated, setValidated] = useState(false);
  const [sent, setSent] = useState(false);
  const [verified, setVerified] = useState(false);
  const [scenario, setScenario] = useState<LinkScenario>("normal");
  const [issue, setIssue] = useState<LinkScenario>("normal");
  const cooldown = useCooldown();
  const verification = purpose === "verify";
  const title = verification ? t("Xác minh email", "Verify your email") : t("Đặt lại mật khẩu", "Reset your password");
  const route = verification ? "verify-email" : "reset-password";
  const passwordValid = passwordRules(password).every(Boolean);
  const confirmValid = !!confirm && confirm === password;
  const back = <TextAction onClick={() => go("login")}>{t("Quay lại đăng nhập", "Back to sign in")}</TextAction>;

  function showLink(next: LinkState) {
    setPassword("");
    setConfirm("");
    setValidated(false);
    setVerified(false);
    setSent(false);
    setIssue("normal");
    onLink(next);
  }

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (link !== "valid" || cooldown.seconds) return;
    setValidated(true);
    if (!passwordValid || (!verification && !confirmValid)) {
      const invalid = !passwordValid ? "password" : "confirm";
      event.currentTarget.querySelector<HTMLInputElement>(`[data-auth-field="${invalid}"]`)?.focus();
      return;
    }
    if (scenario !== "normal") {
      setIssue(scenario);
      setScenario("normal");
      cooldown.start();
      return;
    }
    showLink("used");
    if (verification) setVerified(true);
    onComplete();
  }

  if (verified) {
    return (
      <AuthCard route={route} icon={<MailCheck />} title={t("Đã xác minh email", "Email verified")}>
        <Feedback tone="success">{t("Tài khoản đã được kích hoạt. Bạn có thể đăng nhập ngay.", "Your account is ready. You can sign in now.")}</Feedback>
        <Primary onClick={() => go("login", true)}>{t("Đến trang đăng nhập", "Go to sign in")}</Primary>
        <DemoOnly><TextAction data-auth-reopen-link onClick={() => showLink("used")}>{t("Mở lại liên kết mẫu", "Reopen demo link")}</TextAction></DemoOnly>
      </AuthCard>
    );
  }

  return (
    <AuthCard route={route} icon={verification ? <MailCheck /> : <KeyRound />} title={title}
      description={link === "valid" ? verification
        ? t("Đặt mật khẩu để kích hoạt tài khoản của bạn.", "Set your password to activate your account.")
        : t("Chọn mật khẩu mới cho tài khoản của bạn.", "Choose a new password for your account.")
        : undefined} footer={back}>
      {link === "valid" ? (
        <form noValidate onSubmit={submit} className="space-y-4">
          <Field data-auth-field="password" label={t("Mật khẩu mới", "New password")} type="password" required autoComplete="new-password"
            value={password} onChange={setPassword} hint={<PasswordChecklist password={password} />}
            error={validated && !passwordValid ? t("Mật khẩu cần đáp ứng các yêu cầu bên dưới.", "Meet the password requirements below.") : undefined} />
          {!verification && (
            <Field data-auth-field="confirm" label={t("Xác nhận mật khẩu", "Confirm password")} type="password" required autoComplete="new-password"
              value={confirm} onChange={setConfirm}
              error={validated && !confirmValid ? t("Mật khẩu nhập lại không khớp.", "The passwords don’t match.") : undefined} />
          )}
          {issue !== "normal" && <Feedback>{issue === "rate-limit"
            ? t("Có quá nhiều yêu cầu. Hãy đợi rồi thử lại.", "Too many requests. Wait before trying again.")
            : t("Chưa thể xử lý yêu cầu. Hãy đợi rồi thử lại.", "Your request could not be completed. Wait before trying again.")}</Feedback>}
          <Primary type="submit" data-auth-submit disabled={!!cooldown.seconds}>
            {cooldown.seconds ? t(`Thử lại sau ${cooldown.seconds} giây`, `Retry in ${cooldown.seconds}s`)
              : verification ? t("Xác minh và đặt mật khẩu", "Verify and set password") : t("Lưu mật khẩu mới", "Save new password")}
          </Primary>
        </form>
      ) : (
        <div className="space-y-4">
          <Feedback>{link === "expired"
            ? t("Liên kết đã hết hạn. Hãy yêu cầu liên kết mới.", "This link has expired. Request a new link.")
            : t("Liên kết thiếu, không hợp lệ hoặc đã được sử dụng.", "The link is missing, invalid, or already used.")}</Feedback>
          {verification ? sent ? (
            <div className="space-y-3">
              <Feedback tone="success">{t("Nếu địa chỉ email đủ điều kiện, bạn sẽ nhận được liên kết xác minh mới.", "If the email address is eligible, you’ll receive a new verification link.")}</Feedback>
              <Secondary data-auth-open-link onClick={() => showLink("valid")}>{t("Mở liên kết xác minh mẫu", "Open demo verification link")}</Secondary>
              <TextAction data-auth-resend disabled={!!cooldown.seconds} onClick={() => setSent(false)}>
                {cooldown.seconds
                  ? <><Clock3 aria-hidden="true" className="mr-1.5 size-4" />{t(`Gửi lại sau ${cooldown.seconds} giây`, `Resend in ${cooldown.seconds}s`)}</>
                  : t("Gửi lại email xác minh", "Resend verification email")}
              </TextAction>
            </div>
          ) : (
            <EmailForm mode="resend" onSuccess={() => { setSent(true); cooldown.start(); }} />
          ) : (
            <Primary onClick={() => go("forgot-password")}>{t("Yêu cầu liên kết mới", "Request a new link")}</Primary>
          )}
        </div>
      )}
      {link === "valid" && (
        <DemoOptions value={scenario} onChange={setScenario} options={[
          ["normal", "Bình thường", "Normal"],
          ["rate-limit", "Giới hạn yêu cầu (429)", "Too many requests (429)"],
          ["unavailable", "Tạm thời gián đoạn (503)", "Temporarily unavailable (503)"],
        ]}>
          <DemoOnly><TextAction data-auth-expire-link onClick={() => showLink("expired")}>{t("Làm hết hạn liên kết mẫu", "Expire demo link")}</TextAction></DemoOnly>
        </DemoOptions>
      )}
    </AuthCard>
  );
}
