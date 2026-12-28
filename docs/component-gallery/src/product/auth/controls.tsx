import { useEffect, useId, useRef, useState, type ComponentProps, type ReactNode } from "react";
import { AlertCircle, Check, CheckCircle2, ChevronDown, Circle, Eye, EyeOff, ShieldCheck } from "lucide-react";
import { useGallery } from "@/gallery";
import { demoControls } from "@/product/demo-mode";
import type { AuthRoute } from "../identity/contract";

const focus = "focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-ring";
const action = `inline-flex min-h-11 items-center justify-center gap-2 rounded-lg px-4 py-2 text-center text-sm font-semibold transition-colors ${focus} disabled:cursor-not-allowed disabled:opacity-60`;
const primary = `${action} w-full bg-primary text-primary-foreground enabled:hover:bg-[var(--df-brand-hover)]`;
const secondary = `${action} w-full border border-input bg-card text-foreground enabled:hover:bg-muted`;
const link = `inline-flex min-h-9 items-center rounded-sm text-left text-sm font-semibold text-primary hover:underline ${focus}`;
const authShell = "mx-auto grid w-full grid-cols-1 overflow-hidden rounded-2xl border border-border bg-card text-card-foreground shadow-sm";
const authShellIllustrated = "@min-[55rem]:min-h-[32rem] @min-[55rem]:grid-cols-[minmax(0,1fr)_minmax(0,1.07fr)]";
const authBody = "flex min-w-0 flex-1 flex-col px-5 pt-6 pb-5 sm:px-8 sm:pt-8 sm:pb-7 @min-[55rem]:justify-center @min-[55rem]:px-[7%] @min-[55rem]:py-8";
const authFooter = "mx-auto mt-6 w-full max-w-[26rem] border-t border-border pt-3 text-sm text-muted-foreground @min-[55rem]:max-w-none";

function BranchIllustration() {
  return (
    <div
      aria-hidden="true"
      data-auth-illustration
      className="relative order-first h-28 overflow-hidden bg-[var(--df-canvas)] bg-[radial-gradient(var(--df-border)_1px,transparent_1px)] [background-size:15px_15px] text-[var(--df-brand)] @min-[55rem]:order-last @min-[55rem]:m-3.5 @min-[55rem]:h-auto @min-[55rem]:rounded-2xl"
    >
      <svg className="absolute inset-0 size-full" viewBox="0 0 600 840" preserveAspectRatio="xMidYMid slice" focusable="false">
        {Array.from({ length: 25 }, (_, index) => {
          const y = 100 + index * 24;
          const offset = (index % 6) * 36;
          return (
            <g key={y} fill="none" stroke="currentColor" strokeWidth="3">
              <path d={`M-20 ${y}H${60 + offset}c90 0 64 120 162 120h50c120 0 40 -240 210 -240h170`} />
              {index % 3 === 0 && <circle cx={240 + offset} cy={y + 120} r="8" fill="var(--df-canvas)" />}
            </g>
          );
        })}
      </svg>
    </div>
  );
}

export function AuthCard({ route, icon, title, description, children, footer, illustrated = false }: {
  route: AuthRoute;
  icon: ReactNode;
  title: string;
  description?: string;
  children: ReactNode;
  footer?: ReactNode;
  illustrated?: boolean;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus({ preventScroll: true }); }, [route, title]);

  return (
    <div className={`${illustrated ? "mx-auto w-full max-w-[31rem] lg:max-w-6xl" : "mx-auto w-full max-w-[31rem]"} @container`}>
      <section aria-labelledby="auth-title" data-auth-route={route} data-auth-layout={illustrated ? "illustrated" : "focused"}
        className={`${authShell} ${illustrated ? authShellIllustrated : ""}`}>
        <div className="flex min-w-0 flex-col">
          <div className={authBody}>
            <header className="mx-auto w-full max-w-[26rem] @min-[55rem]:max-w-none">
              <span aria-hidden="true" className="mb-4 inline-flex size-11 items-center justify-center rounded-xl bg-accent text-accent-foreground [&>svg]:size-5">{icon}</span>
              <h1 id="auth-title" ref={heading} tabIndex={-1} className="text-2xl leading-tight font-bold tracking-tight outline-none! sm:text-[1.75rem]">{title}</h1>
              {description && <p className="mt-2 text-sm leading-6 text-muted-foreground">{description}</p>}
            </header>
            <div className="mx-auto mt-6 min-w-0 w-full max-w-[26rem] space-y-6 @min-[55rem]:max-w-none">{children}</div>
            {footer && <footer className={authFooter}>{footer}</footer>}
          </div>
        </div>
        {illustrated && <BranchIllustration />}
      </section>
    </div>
  );
}

export function Primary({ children, ...props }: ComponentProps<"button">) {
  return <button type="button" className={primary} {...props}>{children}</button>;
}

export function Secondary({ children, ...props }: ComponentProps<"button">) {
  return <button type="button" className={secondary} {...props}>{children}</button>;
}

export function TextAction({ children, ...props }: ComponentProps<"button">) {
  return <button type="button" className={link} {...props}>{children}</button>;
}

export function Feedback({ children, tone = "error" }: {
  children: ReactNode;
  tone?: "error" | "info" | "success";
}) {
  const Icon = tone === "success" ? CheckCircle2 : tone === "info" ? ShieldCheck : AlertCircle;
  const color = tone === "error" ? "border-destructive/35 bg-destructive/5 text-destructive"
    : tone === "success" ? "border-[var(--success)]/35 bg-[var(--success)]/5 text-[var(--success)]"
      : "border-border bg-muted/60 text-foreground";

  return (
    <div role={tone === "error" ? "alert" : "status"} className={`flex items-start gap-2.5 rounded-lg border px-3 py-2.5 text-sm leading-5 ${color}`}>
      <Icon aria-hidden="true" className="mt-0.5 size-4 shrink-0" />
      <div className="min-w-0">{children}</div>
    </div>
  );
}

type FieldProps = Omit<ComponentProps<"input">, "onChange"> & {
  label: string;
  error?: string;
  hint?: ReactNode;
  aside?: ReactNode;
  onChange: (value: string) => void;
};

export function Field({ label, error, hint, aside, onChange, type = "text", ...props }: FieldProps) {
  const { t } = useGallery();
  const id = useId();
  const [visible, setVisible] = useState(false);
  const isPassword = type === "password";

  return (
    <div>
      <div className="mb-1 flex min-h-6 flex-wrap items-center justify-between gap-x-2">
        <label htmlFor={id} className="text-sm font-semibold">{label}</label>
        {aside}
      </div>
      <div className="relative">
        <input
          {...props}
          id={id}
          type={isPassword && visible ? "text" : type}
          aria-invalid={error ? true : undefined}
          aria-describedby={[error && `${id}-error`, hint && `${id}-hint`].filter(Boolean).join(" ") || undefined}
          className={`min-h-11 w-full rounded-lg border bg-background px-3 text-base text-foreground placeholder:text-muted-foreground sm:text-sm ${focus} ${error ? "border-destructive" : "border-input"} ${isPassword ? "pr-14" : ""}`}
          onChange={(event) => onChange(event.target.value)}
        />
        {isPassword && (
          <button
            type="button"
            aria-label={visible ? t("Ẩn mật khẩu", "Hide password") : t("Hiện mật khẩu", "Show password")}
            onClick={() => setVisible(!visible)}
            className={`absolute top-0 right-0 grid size-11 place-items-center rounded-lg text-muted-foreground hover:text-foreground ${focus}`}
          >
            {visible ? <EyeOff aria-hidden="true" size={16} /> : <Eye aria-hidden="true" size={16} />}
          </button>
        )}
      </div>
      {error && <p id={`${id}-error`} className="mt-1.5 text-xs font-medium text-destructive">{error}</p>}
      {hint && <div id={`${id}-hint`} className="mt-2.5 text-xs text-muted-foreground">{hint}</div>}
    </div>
  );
}

export function EmailField(props: Omit<FieldProps, "label" | "type">) {
  const { t } = useGallery();
  return <Field {...props} label={t("Email công việc", "Work email")} type="email" autoComplete="email" inputMode="email" autoCapitalize="none" spellCheck={false} maxLength={254} placeholder="alex@example.test" required />;
}

export function passwordRules(value: string) {
  return [
    value.length >= 8 && new TextEncoder().encode(value).length <= 72,
    /[A-Z]/.test(value),
    /[a-z]/.test(value),
    /[0-9]/.test(value),
  ];
}

export function PasswordChecklist({ password }: { password: string }) {
  const { t } = useGallery();
  const labels = [
    t("Tối thiểu 8 ký tự, tối đa 72 byte", "At least 8 characters, up to 72 bytes"),
    t("Một chữ hoa", "An uppercase letter"),
    t("Một chữ thường", "A lowercase letter"),
    t("Một chữ số", "A number"),
  ];

  return (
    <ul className="grid grid-cols-2 gap-x-2 gap-y-1.5 rounded-lg bg-muted/60 px-3 py-2.5">
      {passwordRules(password).map((met, i) => (
        <li key={i} className={`flex items-start gap-1.5 ${i === 0 ? "col-span-2" : ""}`}>
          {met
            ? <Check aria-hidden="true" className="mt-0.5 size-3 shrink-0 text-[var(--success)]" />
            : <Circle aria-hidden="true" className="mt-0.5 size-3 shrink-0" />}
          <span className="sr-only">{met ? t("Đạt. ", "Met. ") : t("Chưa đạt. ", "Unmet. ")}</span>
          {labels[i]}
        </li>
      ))}
    </ul>
  );
}

export function DemoChallenge({ checked, onChange, invalid }: {
  checked: boolean;
  onChange: (checked: boolean) => void;
  invalid: boolean;
}) {
  const { t } = useGallery();
  const description = useId();
  return (
    <label className="flex min-h-14 cursor-pointer items-center gap-3 rounded-lg border border-input bg-background px-3 py-2.5 text-sm">
      <input
        type="checkbox"
        data-auth-challenge
        className={`size-5 shrink-0 accent-primary ${focus}`}
        checked={checked}
        aria-invalid={invalid ? true : undefined}
        aria-describedby={description}
        onChange={(event) => onChange(event.target.checked)}
      />
      <span className="min-w-0 flex-1">
        <span className="block font-medium">{t("Tôi là con người", "I am human")}</span>
        <small id={description} className="block text-xs text-muted-foreground">{demoControls ? t("Turnstile mô phỏng", "Simulated Turnstile") : t("Xác minh chống bot", "Bot check")}</small>
      </span>
      <ShieldCheck aria-hidden="true" className="size-5 shrink-0 text-muted-foreground" />
    </label>
  );
}

export type DemoOption<T extends string> = readonly [value: T, vi: string, en: string];

export function DemoOptions<T extends string>({ options, value, onChange, children }: {
  options: readonly DemoOption<T>[];
  value: T;
  onChange: (value: T) => void;
  children?: ReactNode;
}) {
  const { t } = useGallery();
  if (!demoControls) return null;
  return (
    <details className="group rounded-lg border border-border bg-muted/40 px-3">
      <summary className={`flex min-h-10 cursor-pointer list-none items-center justify-between gap-2 rounded-sm text-xs font-semibold text-muted-foreground marker:content-none [&::-webkit-details-marker]:hidden ${focus}`}>
        {t("Tùy chọn mô phỏng", "Demo options")}
        <ChevronDown aria-hidden="true" className="size-4 group-open:rotate-180" />
      </summary>
      <div className="space-y-2 pb-3">
        <label className="block text-xs text-muted-foreground">
          {t("Kịch bản", "Scenario")}
          <select data-auth-scenario value={value} onChange={(e) => {
            const selected = options.find(([option]) => option === e.target.value);
            if (selected) onChange(selected[0]);
          }} className={`mt-1 min-h-10 w-full rounded-lg border border-input bg-background px-2 text-sm text-foreground ${focus}`}>
            {options.map(([option, vi, en]) => <option key={option} value={option}>{t(vi, en)}</option>)}
          </select>
        </label>
        {children}
      </div>
    </details>
  );
}

export function useCooldown() {
  const [until, setUntil] = useState(0);
  const [seconds, setSeconds] = useState(0);

  useEffect(() => {
    if (!until) return;
    function update() {
      const remaining = Math.max(0, Math.ceil((until - Date.now()) / 1000));
      setSeconds(remaining);
      if (!remaining) setUntil(0);
    }
    const timer = window.setInterval(update, 250);
    return () => window.clearInterval(timer);
  }, [until]);

  return {
    seconds,
    start(duration = 5) {
      setSeconds(duration);
      setUntil(Date.now() + duration * 1000);
    },
  };
}
