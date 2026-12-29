import { useEffect, useState, type FormEvent } from "react";
import { KeyRound, ShieldCheck } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { useIdentity } from "../identity/contract";
import { AuthCard, Feedback, Field, Primary, TextAction } from "./controls";

const maxAttempts = 5;

export default function SecondFactor({ deadline, onRestart, onComplete }: {
  deadline: number | null;
  onRestart: () => void;
  onComplete: () => void;
}) {
  const { t } = useGallery();
  const { codes, setCodes } = useIdentity();
  const [code, setCode] = useState("");
  const [recovery, setRecovery] = useState(false);
  const [attempts, setAttempts] = useState(0);
  const [problem, setProblem] = useState<"invalid-format" | "invalid-code" | null>(null);
  const [expired, setExpired] = useState(!deadline);
  const locked = attempts >= maxAttempts;

  useEffect(() => {
    if (!deadline) return;
    const timeout = window.setTimeout(() => setExpired(true), Math.max(0, deadline - Date.now()));
    return () => window.clearTimeout(timeout);
  }, [deadline]);

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (locked || expired || !deadline || deadline <= Date.now()) {
      if (!locked) setExpired(true);
      return;
    }
    const value = code.trim().toUpperCase();
    if (recovery ? !value : !/^\d{6}$/.test(value)) {
      setProblem("invalid-format");
      event.currentTarget.querySelector("input")?.focus();
      return;
    }
    if (recovery ? !codes.includes(value) : value !== "123456") {
      setAttempts(attempts + 1);
      setProblem("invalid-code");
      return;
    }
    if (recovery) setCodes((current) => current.filter((item) => item !== value));
    setCode("");
    onComplete();
  }

  return (
    <AuthCard route="mfa" icon={recovery ? <KeyRound /> : <ShieldCheck />} title={t("Xác thực hai bước", "Two-factor authentication")}
      description={recovery
        ? t("Nhập một mã khôi phục chưa dùng để hoàn tất đăng nhập.", "Enter an unused recovery code to finish signing in.")
        : t("Nhập mã 6 chữ số từ ứng dụng xác thực để hoàn tất đăng nhập.", "Enter the 6-digit code from your authenticator app to finish signing in.")}
      footer={<TextAction onClick={onRestart}>{t("Quay lại đăng nhập", "Back to sign in")}</TextAction>}>
      {locked || expired ? (
        <div className="space-y-4">
          <Feedback>{locked
            ? t("Đã hết lượt thử mã. Hãy đăng nhập lại.", "No attempts remain. Sign in again.")
            : t("Yêu cầu xác thực không còn hiệu lực. Hãy đăng nhập lại.", "This authentication request is no longer valid. Sign in again.")}</Feedback>
          <Primary onClick={onRestart}>{t("Bắt đầu lại", "Start over")}</Primary>
        </div>
      ) : (
        <>
          <form className="space-y-4" noValidate onSubmit={submit}>
            <Field data-auth-factor
              label={recovery ? t("Mã khôi phục", "Recovery code") : t("Mã xác thực", "Authentication code")}
              inputMode={recovery ? "text" : "numeric"}
              autoComplete={recovery ? "off" : "one-time-code"}
              autoCapitalize={recovery ? "characters" : "none"}
              spellCheck={false}
              maxLength={recovery ? 32 : 6}
              required value={code}
              onChange={(value) => { setCode(value); setProblem(null); }}
              error={problem === "invalid-format"
                ? recovery ? t("Nhập mã khôi phục.", "Enter a recovery code.") : t("Nhập đủ 6 chữ số.", "Enter all six digits.")
                : undefined}
            />
            {problem === "invalid-code" && <Feedback>{t(
              `Mã không đúng hoặc đã dùng. Còn ${maxAttempts - attempts} lượt thử.`,
              `Invalid or used code. ${maxAttempts - attempts} attempts remaining.`,
            )}</Feedback>}
            <Primary type="submit" data-auth-submit>{t("Xác minh", "Verify")}</Primary>
          </form>
          <TextAction data-auth-factor-switch onClick={() => { setRecovery(!recovery); setCode(""); setProblem(null); }}>
            {recovery ? t("Dùng mã từ ứng dụng xác thực", "Use authenticator code") : t("Dùng mã khôi phục", "Use a recovery code")}
          </TextAction>
          <DemoOnly><details className="rounded-lg border border-border bg-muted/40 px-3 py-2.5 text-xs text-muted-foreground">
            <summary className="cursor-pointer font-semibold">{t("Mã mô phỏng", "Demo codes")}</summary>
            <div className="mt-2 space-y-2">
              <p>{t("Mã xác thực mẫu", "Demo authenticator code")} <code className="font-semibold text-foreground">123456</code></p>
              {codes.includes("DF-DEMO-01")
                ? <p>{t("Mã khôi phục mẫu", "Demo recovery code")} <code className="font-semibold text-foreground">DF-DEMO-01</code></p>
                : <p>{t("Dùng một mã chưa sử dụng trong bộ mã bạn đã lưu.", "Use an unused code from your saved recovery codes.")}</p>}
              <TextAction data-auth-expire-factor onClick={() => { setCode(""); setExpired(true); }}>{t("Làm hết hạn yêu cầu mẫu", "Expire demo challenge")}</TextAction>
            </div>
          </details></DemoOnly>
        </>
      )}
    </AuthCard>
  );
}
