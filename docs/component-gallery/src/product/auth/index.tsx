import { useEffect, useRef, useState } from "react";
import { GitFork, KeyRound, LogIn, Mail, UserPlus } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { useIdentity, type AuthRoute } from "../identity/contract";
import { AuthCard, Feedback, Primary, Secondary, TextAction } from "./controls";
import EmailForm from "./EmailForm";
import PasswordFlow, { MailSent, type LinkState } from "./PasswordFlow";
import SecondFactor from "./SecondFactor";

type Notice = "oauth-denied" | "oauth-expired" | "password-reset";
type OAuthOutcome = "allow" | "deny" | "expire";

export default function Auth({ route }: { route: AuthRoute }) {
  const { t } = useGallery();
  const { go, mfa, session, signIn, startRegistration, completeRegistration } = useIdentity();
  const [notice, setNotice] = useState<Notice | null>(null);
  const [deadline, setDeadline] = useState<number | null>(null);
  const [mail, setMail] = useState<"verify" | "reset" | null>(null);
  const registering = useRef(false);
  const [verification, setVerification] = useState<LinkState>("missing");
  const [reset, setReset] = useState<LinkState>("missing");
  const oauth = useRef<{ requireMfa: boolean } | null>(null);
  const [pendingOAuth, setPendingOAuth] = useState(false);

  useEffect(() => {
    if (route !== "mfa") setDeadline(null);
    if (route !== "oauth/github/callback") {
      oauth.current = null;
      setPendingOAuth(false);
    }
    if (route !== "register" && route !== "forgot-password") setMail(null);
  }, [route]);

  function login(requireMfa: boolean) {
    setNotice(null);
    if (mfa || requireMfa) {
      setDeadline(Date.now() + 120_000);
      go("mfa", true);
    } else signIn();
  }

  function finishOAuth(outcome: OAuthOutcome) {
    const handoff = oauth.current;
    if (!handoff) return;
    oauth.current = null;
    setPendingOAuth(false);
    if (outcome === "allow") login(handoff.requireMfa);
    else {
      setNotice(outcome === "deny" ? "oauth-denied" : "oauth-expired");
      go("login", true);
    }
  }

  if (session === "pending") {
    return (
      <AuthCard route={route} icon={<LogIn />} title={t("Đang đăng nhập", "Signing in")}
        illustrated={route === "login" || route === "register"}>
        <Feedback tone="info">{t("Đang chuẩn bị không gian làm việc…", "Preparing your workspace…")}</Feedback>
      </AuthCard>
    );
  }

  if (route === "oauth/github/callback") {
    return (
      <AuthCard route={route} icon={<GitFork />} title={t("Đăng nhập với GitHub", "Sign in with GitHub")}
        description={pendingOAuth ? t("Xác nhận quyền truy cập trên GitHub để tiếp tục.", "Approve access on GitHub to continue.") : undefined}
        footer={<TextAction onClick={() => pendingOAuth ? finishOAuth("deny") : go("login", true)}>{t("Quay lại đăng nhập", "Back to sign in")}</TextAction>}>
        {pendingOAuth ? (
          <div className="space-y-3">
            <Primary data-auth-oauth="allow" onClick={() => finishOAuth("allow")}>{t("Cho phép đăng nhập", "Authorize sign-in")}</Primary>
            <Secondary data-auth-oauth="deny" onClick={() => finishOAuth("deny")}>{t("Từ chối quyền truy cập", "Deny access")}</Secondary>
            <DemoOnly><TextAction data-auth-oauth="expire" onClick={() => finishOAuth("expire")}>{t("Làm hết hạn yêu cầu mẫu", "Expire demo request")}</TextAction></DemoOnly>
          </div>
        ) : <Feedback>{t("Yêu cầu GitHub đã hết hạn hoặc đã được sử dụng. Hãy bắt đầu lại.", "This GitHub request has expired or was already used. Start again.")}</Feedback>}
      </AuthCard>
    );
  }

  if (route === "mfa") {
    return <SecondFactor deadline={deadline}
      onRestart={() => { setDeadline(null); go("login", true); }}
      onComplete={() => { setDeadline(null); signIn(); }} />;
  }

  if (route === "register") {
    return mail === "verify" ? (
      <MailSent purpose="verify" onOpen={() => { registering.current = true; setVerification("valid"); go("verify-email"); }} />
    ) : (
      <AuthCard route={route} icon={<UserPlus />} title={t("Tạo tài khoản", "Create your account")} illustrated
        description={t("Dùng email công việc để thiết lập tài khoản DevFlow.", "Use your work email to set up your DevFlow account.")}
        footer={<><span>{t("Đã có tài khoản?", "Already have an account?")} </span><TextAction onClick={() => go("login")}>{t("Đăng nhập", "Sign in")}</TextAction></>}>
        <EmailForm key={route} mode="register" onSuccess={() => setMail("verify")} />
      </AuthCard>
    );
  }

  if (route === "forgot-password") {
    return mail === "reset" ? (
      <MailSent purpose="reset" onOpen={() => { setReset("valid"); go("reset-password"); }} />
    ) : (
      <AuthCard route={route} icon={<Mail />} title={t("Quên mật khẩu", "Forgot your password?")}
        description={t("Nhập email công việc để nhận hướng dẫn đặt lại mật khẩu.", "Enter your work email to receive password reset instructions.")}
        footer={<TextAction onClick={() => go("login")}>{t("Quay lại đăng nhập", "Back to sign in")}</TextAction>}>
        <EmailForm key={route} mode="forgot" onSuccess={() => setMail("reset")} />
      </AuthCard>
    );
  }

  if (route === "verify-email") {
    return <PasswordFlow key={route} purpose="verify" link={verification} onLink={setVerification}
      onComplete={() => {
        if (registering.current) completeRegistration();
        registering.current = false;
      }} />;
  }

  if (route === "reset-password") {
    return <PasswordFlow key={route} purpose="reset" link={reset} onLink={setReset}
      onComplete={() => { setNotice("password-reset"); go("login", true); }} />;
  }

  return (
    <AuthCard route="login" icon={<KeyRound />} title={t("Đăng nhập vào DevFlow", "Sign in to DevFlow")} illustrated
      description={t("Mở không gian làm việc bằng tài khoản của bạn.", "Open your workspace with your account.")}
      footer={<><span>{t("Chưa có tài khoản?", "New to DevFlow?")} </span><TextAction data-auth-register onClick={startRegistration}>{t("Tạo tài khoản", "Create an account")}</TextAction></>}>
      {session === "expired" && <Feedback tone="info">{t("Phiên đăng nhập đã hết hạn. Hãy đăng nhập lại để tiếp tục.", "Your session expired. Sign in again to continue.")}</Feedback>}
      {notice === "password-reset" && <Feedback tone="success">{t("Đã cập nhật mật khẩu. Hãy đăng nhập bằng mật khẩu mới.", "Password updated. Sign in with your new password.")}</Feedback>}
      {notice === "oauth-denied" && <Feedback>{t("Đã hủy đăng nhập với GitHub.", "GitHub sign-in was canceled.")}</Feedback>}
      {notice === "oauth-expired" && <Feedback>{t("Yêu cầu GitHub đã hết hạn. Hãy thử lại.", "Your GitHub request expired. Try again.")}</Feedback>}
      <EmailForm key={route} mode="login" onSuccess={(scenario) => login(scenario === "mfa")} onGitHub={(requireMfa) => {
        oauth.current = { requireMfa };
        setPendingOAuth(true);
        go("oauth/github/callback");
      }} onForgot={() => { setNotice(null); go("forgot-password"); }}
      onVerify={() => { registering.current = false; setVerification("missing"); go("verify-email"); }} />
    </AuthCard>
  );
}
