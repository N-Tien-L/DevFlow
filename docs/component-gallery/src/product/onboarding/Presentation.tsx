import { useEffect, useRef, useState, type ReactNode } from "react";
import { AlertCircle, AlertTriangle, ChevronDown, FlaskConical, type LucideIcon } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "../../gallery";

export const card = "rounded-2xl border border-border bg-card text-card-foreground shadow-[0_1px_2px_rgba(35,30,25,0.05)]";
export const input = "min-h-11 w-full rounded-lg border border-input bg-background px-3.5 text-base text-foreground outline-none transition-colors placeholder:text-muted-foreground hover:border-foreground/30 focus-visible:border-ring focus-visible:ring-2 focus-visible:ring-ring/35 aria-invalid:border-destructive sm:text-sm";
export const action = "min-h-11 gap-2 px-4 font-semibold";
export const actions = "flex flex-col gap-2.5 sm:flex-row sm:items-center";
export const row = "group flex min-h-16 w-full items-center gap-3.5 rounded-xl border border-border bg-card p-3.5 text-left outline-none transition-all duration-150 hover:border-primary/40 hover:bg-accent/35 focus-visible:ring-2 focus-visible:ring-ring sm:p-4";
export const backButton = "-ml-2.5 min-h-9 gap-1.5 px-2.5 text-sm font-medium text-muted-foreground hover:text-foreground";

const avatarTones = [
  "bg-[var(--df-tint)] text-[var(--accent-foreground)] ring-[var(--df-brand)]/20",
  "bg-[#e6f5f2] text-[#0c5953] ring-[#0f766e]/20 [.dark_&]:bg-[#163633] [.dark_&]:text-[#8ceee0] [.dark_&]:ring-[#5eead4]/25",
  "bg-[#fdf1de] text-[#7c3a06] ring-[#b45309]/20 [.dark_&]:bg-[#3d2914] [.dark_&]:text-[#ffd08a] [.dark_&]:ring-[#ffc46f]/25",
  "bg-[#f1ebfe] text-[#5521b5] ring-[#6d28d9]/20 [.dark_&]:bg-[#2e2246] [.dark_&]:text-[#dfd0ff] [.dark_&]:ring-[#c4b5fd]/25",
  "bg-[#e6f6ee] text-[#075e45] ring-[#047857]/20 [.dark_&]:bg-[#16362b] [.dark_&]:text-[#8be6c2] [.dark_&]:ring-[#7bdfb7]/25",
] as const;

export function monogram(name: string) {
  const words = name.trim().split(/\s+/).filter(Boolean);
  if (!words.length) return "DF";
  if (words.length === 1) {
    const chars = Array.from(words[0]);
    const uppers = chars.filter((c) => c !== c.toLowerCase() && c === c.toUpperCase());
    if (uppers.length >= 2) return (uppers[0] + uppers[1]).toUpperCase();
    return chars.slice(0, 2).join("").toUpperCase();
  }
  return (Array.from(words[0])[0] + Array.from(words[1])[0]).toUpperCase();
}

function toneIndex(seed: string) {
  let hash = 0;
  for (let i = 0; i < seed.length; i++) hash = (hash * 31 + seed.charCodeAt(i)) >>> 0;
  return hash % avatarTones.length;
}

export function WorkspaceAvatar({ name, seed = name, size = "md" }: {
  name: string;
  seed?: string;
  size?: "sm" | "md" | "lg";
}) {
  const dims = size === "sm" ? "size-7 rounded-lg text-xs" : size === "lg" ? "size-12 rounded-xl text-base" : "size-10 rounded-xl text-sm";
  return (
    <span
      aria-hidden="true"
      className={`grid shrink-0 place-items-center font-bold tracking-tight ring-1 ring-inset ${dims} ${avatarTones[toneIndex(seed)]}`}
    >
      {monogram(name)}
    </span>
  );
}

export function Mark({ icon: Icon }: { icon: LucideIcon }) {
  return (
    <span aria-hidden="true" className="grid size-10 shrink-0 place-items-center rounded-xl bg-accent text-accent-foreground ring-1 ring-inset ring-primary/15">
      <Icon className="size-5" aria-hidden />
    </span>
  );
}

export function Heading({ title, description, icon: Icon, badge, trailing, focusKey = "" }: {
  title: string;
  description: ReactNode;
  icon: LucideIcon;
  badge?: ReactNode;
  trailing?: ReactNode;
  focusKey?: string;
}) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => {
    heading.current?.focus({ preventScroll: true });
  }, [focusKey]);
  return (
    <header className="flex flex-col gap-4 sm:flex-row sm:items-center sm:justify-between">
      <div className="flex min-w-0 items-start gap-3.5">
        <Mark icon={Icon} />
        <div className="min-w-0 space-y-1">
          <div className="flex flex-wrap items-center gap-2.5">
            <h1 ref={heading} tabIndex={-1} className="break-words text-2xl font-bold leading-tight tracking-tight outline-none! sm:text-[1.75rem]">
              {title}
            </h1>
            {badge}
          </div>
          <p className="max-w-[58ch] text-sm leading-relaxed text-muted-foreground">{description}</p>
        </div>
      </div>
      {trailing && <div className="shrink-0">{trailing}</div>}
    </header>
  );
}

export function Feedback({ children, tone = "error" }: { children: ReactNode; tone?: "error" | "warning" }) {
  const Icon = tone === "warning" ? AlertTriangle : AlertCircle;
  return (
    <div role="alert" className={`flex items-start gap-2.5 rounded-xl border p-3.5 text-sm leading-relaxed ${tone === "warning" ? "border-[var(--warning)]/35 bg-[var(--warning)]/10 text-[var(--warning)]" : "border-destructive/35 bg-destructive/5 text-destructive"}`}>
      <Icon className="mt-0.5 size-4 shrink-0" aria-hidden />
      <div className="min-w-0 space-y-2">{children}</div>
    </div>
  );
}

export type RequestFailure = "server" | "rate" | null;

export function useRetry() {
  const [failure, setFailure] = useState<RequestFailure>(null);
  const [seconds, setSeconds] = useState(0);

  useEffect(() => {
    if (seconds === 0) return;
    const timeout = window.setTimeout(() => setSeconds(seconds - 1), 1_000);
    return () => window.clearTimeout(timeout);
  }, [seconds]);

  function fail(next: Exclude<RequestFailure, null>) {
    setFailure(next);
    setSeconds(next === "rate" ? 3 : 0);
  }

  return { failure, seconds, fail, clear: () => { setFailure(null); setSeconds(0); } };
}

export function RequestFeedback({ failure, seconds }: { failure: RequestFailure; seconds: number }) {
  const { t } = useGallery();
  if (failure === null) return null;
  return <Feedback>
    {failure === "server"
      ? t("Dịch vụ tạm thời không phản hồi. Vui lòng thử lại.", "The service is temporarily unavailable. Please try again.")
      : <>{t("Bạn đã gửi quá nhiều yêu cầu.", "Too many requests.")}{" "}
        <span aria-live="off">{seconds > 0
          ? t(`Thử lại sau ${seconds} giây.`, `Try again in ${seconds}s.`)
          : t("Bạn có thể thử lại ngay.", "You can try again now.")}</span></>}
  </Feedback>;
}

export function Scenarios<T extends string>({ id, value, onChange, options }: {
  id: string;
  value: T;
  onChange: (value: T) => void;
  options: ReadonlyArray<readonly [T, string]>;
}) {
  const { t } = useGallery();
  return (
    <DemoOnly><details className="group mt-2 rounded-xl border border-dashed border-border/80 bg-background/60 text-xs transition-colors open:border-border open:bg-card">
      <summary className="flex min-h-10 cursor-pointer list-none items-center gap-2 rounded-xl px-3.5 font-medium text-muted-foreground outline-none transition-colors hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring [&::-webkit-details-marker]:hidden">
        <FlaskConical className="size-3.5 shrink-0" aria-hidden />
        <span>{t("Tình huống mô phỏng", "Demo scenarios")}</span>
        <ChevronDown className="ml-auto size-3.5 transition-transform duration-150 group-open:rotate-180" aria-hidden />
      </summary>
      <div className="space-y-1.5 border-t border-border/60 px-3.5 py-3 text-sm">
        <label htmlFor={id} className="block text-xs font-semibold text-muted-foreground">{t("Tình huống", "Scenario")}</label>
        <select id={id} className={input} data-onboarding-scenario value={value}
          onChange={(event) => {
            const option = options.find(([key]) => key === event.target.value);
            if (option) onChange(option[0]);
          }}>
          {options.map(([key, label]) => <option value={key} key={key}>{label}</option>)}
        </select>
      </div>
    </details></DemoOnly>
  );
}
