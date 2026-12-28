import { useState, type FormEvent } from "react";
import { ArrowRight, GitFork } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { DemoChallenge, DemoOptions, EmailField, Feedback, Field, PasswordChecklist, Primary, Secondary, TextAction, passwordRules, useCooldown, type DemoOption } from "./controls";

export type Scenario = "normal" | "failed-challenge" | "rate-limit" | "unavailable" | "credentials" | "unverified" | "duplicate" | "mfa" | "no-provider";
type Mode = "login" | "register" | "forgot" | "resend";

const shared: DemoOption<Scenario>[] = [
  ["normal", "Bình thường", "Normal"],
  ["failed-challenge", "Kiểm tra bảo mật thất bại", "Security check fails"],
  ["rate-limit", "Giới hạn yêu cầu (429)", "Too many requests (429)"],
  ["unavailable", "Tạm thời gián đoạn (503)", "Temporarily unavailable (503)"],
];

const login: DemoOption<Scenario>[] = [
  ["credentials", "Thông tin đăng nhập sai", "Invalid credentials"],
  ["unverified", "Chưa xác minh email", "Email unverified"],
  ["mfa", "Yêu cầu xác thực hai bước", "Require two-factor authentication"],
  ["no-provider", "Tắt GitHub", "GitHub disabled"],
];

export default function EmailForm({ mode, onSuccess, onGitHub, onForgot, onVerify }: {
  mode: Mode;
  onSuccess: (scenario: Scenario) => void;
  onGitHub?: (requireMfa: boolean) => void;
  onForgot?: () => void;
  onVerify?: () => void;
}) {
  const { t } = useGallery();
  const [email, setEmail] = useState("");
  const [password, setPassword] = useState("");
  const [checked, setChecked] = useState(false);
  const [scenario, selectScenario] = useState<Scenario>("normal");
  const [issue, setIssue] = useState<Scenario | "missing-challenge" | null>(null);
  const [validated, setValidated] = useState(false);
  const cooldown = useCooldown();
  const isLogin = mode === "login";
  const isRegister = mode === "register";
  const hasPassword = isLogin || isRegister;
  const emailValid = email.trim().length <= 254 && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email.trim());
  const passwordValid = !!password && (!isRegister || passwordRules(password).every(Boolean));
  const label = {
    login: t("Đăng nhập", "Sign in"),
    register: t("Tạo tài khoản", "Create account"),
    forgot: t("Gửi liên kết đặt lại", "Send reset link"),
    resend: t("Gửi lại email xác minh", "Resend verification email"),
  }[mode];

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (cooldown.seconds) return;
    setValidated(true);
    setIssue(null);
    if (!emailValid || (hasPassword && !passwordValid)) {
      const invalid = !emailValid ? "email" : "password";
      event.currentTarget.querySelector<HTMLInputElement>(`[data-auth-field="${invalid}"]`)?.focus();
      return;
    }
    if (!checked) {
      setIssue("missing-challenge");
      event.currentTarget.querySelector<HTMLInputElement>("[data-auth-challenge]")?.focus();
      return;
    }
    setChecked(false);
    switch (scenario) {
      case "rate-limit":
      case "unavailable":
        cooldown.start();
        selectScenario("normal");
        setIssue(scenario);
        return;
      case "failed-challenge":
      case "credentials":
      case "unverified":
        selectScenario("normal");
        setIssue(scenario);
        return;
      default:
        onSuccess(scenario);
    }
  }

  const issueMessage = {
    normal: "",
    mfa: "",
    duplicate: "",
    "no-provider": "",
    "missing-challenge": t("Hãy hoàn tất bước kiểm tra bảo mật.", "Complete the security check."),
    "failed-challenge": t("Kiểm tra bảo mật thất bại. Hãy xác nhận lại và thử lại.", "Security check failed. Confirm it again, then retry."),
    "rate-limit": t("Có quá nhiều yêu cầu. Hãy đợi rồi thử lại.", "Too many requests. Wait before trying again."),
    unavailable: t("Dịch vụ tạm thời gián đoạn. Hãy đợi rồi thử lại.", "The service is temporarily unavailable. Wait before trying again."),
    credentials: t("Email hoặc mật khẩu không đúng.", "The email or password is incorrect."),
    unverified: t("Hãy xác minh email trước khi đăng nhập.", "Verify your email before signing in."),
  };

  return (
    <div className="space-y-4">
      {onGitHub && scenario !== "no-provider" && (
        <div className="space-y-4">
          <Secondary data-auth-github onClick={() => onGitHub(scenario === "mfa")}>
            <GitFork aria-hidden="true" size={17} /> {t("Tiếp tục với GitHub", "Continue with GitHub")}
          </Secondary>
          <div className="flex items-center gap-3 text-xs text-muted-foreground before:h-px before:flex-1 before:bg-border after:h-px after:flex-1 after:bg-border">
            {t("hoặc dùng email công việc", "or use your work email")}
          </div>
        </div>
      )}

      <form className="space-y-4" onSubmit={submit} noValidate>
        <EmailField data-auth-field="email" value={email}
          onChange={setEmail}
          error={validated && !emailValid ? t("Nhập email hợp lệ.", "Enter a valid email address.") : undefined}
        />
        {hasPassword && (
          <Field data-auth-field="password" label={t("Mật khẩu", "Password")} type="password" required
            placeholder={isLogin ? t("Nhập mật khẩu", "Enter your password") : t("Tạo mật khẩu", "Create a password")}
            autoComplete={isLogin ? "current-password" : "new-password"} value={password} onChange={setPassword}
            aside={onForgot && <TextAction onClick={onForgot}>{t("Quên mật khẩu?", "Forgot password?")}</TextAction>}
            error={validated && !passwordValid ? t(
              isRegister ? "Mật khẩu cần đáp ứng các yêu cầu bên dưới." : "Nhập mật khẩu.",
              isRegister ? "Meet the password requirements below." : "Enter your password.",
            ) : undefined}
            hint={isRegister && <PasswordChecklist password={password} />}
          />
        )}
        <DemoChallenge checked={checked} onChange={(value) => {
          setChecked(value);
          if (issue === "missing-challenge") setIssue(null);
        }} invalid={issue === "missing-challenge" || issue === "failed-challenge"} />
        {issue && <Feedback>{issueMessage[issue]}</Feedback>}
        {issue === "unverified" && onVerify && <TextAction data-auth-resend onClick={onVerify}>{t("Gửi lại email xác minh", "Resend verification email")}</TextAction>}
        <Primary type="submit" data-auth-submit disabled={!!cooldown.seconds}>
          {cooldown.seconds ? t(`Thử lại sau ${cooldown.seconds} giây`, `Retry in ${cooldown.seconds}s`) : label}
          {!cooldown.seconds && <ArrowRight aria-hidden="true" size={16} />}
        </Primary>
      </form>
      {isLogin && (
        <DemoOnly><TextAction data-auth-demo-fill onClick={() => {
          setEmail("alex@example.test");
          setPassword("DemoFlow123");
          setIssue(null);
          setValidated(false);
        }}>{t("Điền thông tin đăng nhập mẫu", "Use demo credentials")}</TextAction></DemoOnly>
      )}
      <DemoOptions
        options={isLogin ? [...shared, ...login] : isRegister ? [...shared, ["duplicate", "Email đã đăng ký", "Email already registered"]] : shared}
        value={scenario}
        onChange={selectScenario}
      />
    </div>
  );
}
