import { blocksSettingsTraversal } from "./product/workspace/history";
import { Example } from "./Example";
import { Activity, lazy, Suspense, useEffect, useState, type ReactNode } from "react";
import {
  ArrowLeftRight,
  Bell,
  Boxes,
  CalendarDays,
  CheckSquare,
  Columns3,
  Command,
  GitPullRequest,
  LayoutDashboard,
  List,
  Moon,
  PanelsTopLeft,
  RotateCcw,
  Settings,
  Sun,
  Workflow,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { Toaster } from "@/components/ui/sonner";
import { TooltipProvider } from "@/components/ui/tooltip";
import { GalleryProvider, useGallery, type Language, type Screen } from "./gallery";
import { GalleryThemeProvider, useGalleryTheme } from "./theme";

import { Board } from "./Board";
import { BoardDemo } from "./components/kibo-ui/kanban";

const WorkspaceReview = lazy(() => import("./product/workspace/ReviewSettings"));
const BoardReview = lazy(() => import("./product/board-review/Review"));
const Product = lazy(() => import("./product"));

const ThemeAdapter = lazy(() => import("./sections/ThemeAdapter").then((m) => ({ default: m.ThemeAdapter })));
const Shadcn = lazy(() => import("./sections/ShadcnSection").then((m) => ({ default: m.ShadcnSection })));
const Kibo = lazy(() => import("./sections/KiboSection").then((m) => ({ default: m.KiboSection })));
const Calendar = lazy(() => import("./sections/KiboSection").then((m) => ({ default: m.CalendarDemo })));
const SprintReview = lazy(() => import("./sections/SprintReview"));
const Roadmap = lazy(() => import("./sections/KiboSection").then((m) => ({ default: m.RoadmapDemo })));
const Table = lazy(() => import("./sections/TableSection").then((m) => ({ default: m.TableSection })));
const Backlog = lazy(() => import("./sections/TableSection").then((m) => ({ default: m.TableDemo })));
const Dashboard = lazy(() => import("./sections/Dashboard").then((m) => ({ default: m.Dashboard })));
const TeamReview = lazy(() => import("./sections/TeamReview"));
const Detail = lazy(() => import("./sections/TaskDetail").then((m) => ({ default: m.TaskDetail })));
const Ai = lazy(() => import("./sections/AiSection").then((m) => ({ default: m.AiSection })));
const Triage = lazy(() => import("./sections/Triage").then((m) => ({ default: m.Triage })));
const Inbox = lazy(() => import("./sections/Delivery").then((m) => ({ default: m.Inbox })));
const Integrations = lazy(() => import("./sections/Delivery").then((m) => ({ default: m.Integrations })));
const Feedback = lazy(() =>
  import("./sections/FeedbackSection").then((m) => ({ default: m.FeedbackSection })),
);
const Mantine = lazy(() => import("./sections/MantineSection").then((m) => ({ default: m.MantineSection })));

const screens = {
  dashboard: [LayoutDashboard, "Tổng quan", "Dashboard"],
  board: [Columns3, "Kanban", "Kanban"],
  detail: [CheckSquare, "Chi tiết", "Task detail"],
  backlog: [List, "Danh sách", "Backlog"],
  calendar: [CalendarDays, "Lịch & lộ trình", "Calendar & roadmap"],
  triage: [GitPullRequest, "Phân tích AI", "AI triage"],
  notifications: [Bell, "Thông báo", "Notifications"],
  settings: [Settings, "Cài đặt", "Settings"],
} as const;
const library = {
  shadcn: "shadcn/ui",
  kibo: "Kibo UI",
  ai: "AI Elements",
  table: "TanStack Table",
  feedback: "Sonner",
  mantine: "Mantine",
  overview: "DevFlow",
};
const workflows: Screen[] = ["board", "detail", "backlog", "calendar", "triage", "notifications", "settings"];
function ScreenView({ screen }: { screen: Screen }) {
  const { t } = useGallery();
  return {
    dashboard: <Dashboard />,
    board: <Board list={<Backlog />} calendar={<Calendar />} roadmap={<Roadmap />} />,
    detail: <Detail />,
    backlog: (
      <>
        <h2 className="mb-4 text-2xl font-bold">{t("Danh sách công việc", "Backlog")}</h2>
        <Backlog />
      </>
    ),
    calendar: (
      <div className="grid min-w-0 gap-6">
        <h2 className="text-2xl font-bold">{t("Lịch & lộ trình", "Calendar & roadmap")}</h2>
        <Example>
          <Calendar />
        </Example>
        <Example>
          <Roadmap />
        </Example>
      </div>
    ),
    triage: <Triage />,
    notifications: <Inbox />,
    settings: <Integrations />,
  }[screen];
}

function Compare({ group }: { group: string }) {
  const { t, lang } = useGallery();
  const [tab, setTab] = useState(0);
  const [visitedBoth, setVisitedBoth] = useState(() => matchMedia("(min-width: 1180px)").matches);
  const [wide, setWide] = useState(() => matchMedia("(min-width: 1180px)").matches);
  useEffect(() => {
    const media = matchMedia("(min-width: 1180px)");
    const change = () => {
      setWide(media.matches);
      if (media.matches) setVisitedBoth(true);
    };
    media.addEventListener("change", change);
    return () => media.removeEventListener("change", change);
  }, []);
  const [Component, source, a, b, script] =
    group === "table"
      ? ([
          Backlog,
          "TanStack Table",
          t("Bảng chi tiết", "Detailed grid"),
          t("Theo ưu tiên", "Priority first"),
          t("Lọc T-201, chọn và sắp xếp theo ưu tiên.", "Filter T-201, select and sort by priority."),
        ] as const)
      : group === "calendar"
        ? ([
            Calendar,
            "Kibo UI",
            t("Theo tháng", "Month"),
            t("Lịch 5 ngày", "Five-day agenda"),
            t(
              "Tìm T-201 vào ngày 16 rồi chuyển sang tháng 1.",
              "Find T-201 on the 16th and switch to January.",
            ),
          ] as const)
        : ([
            BoardDemo,
            "Kibo UI · dnd-kit",
            t("Thẻ có hạn", "Due dates"),
            t("Chuyển nhanh", "Quick move"),
            t(
              "Chuyển T-201 sang Đang làm bằng kéo hoặc menu.",
              "Move T-201 into In progress by dragging or using its menu.",
            ),
          ] as const);
  return (
    <div className="space-y-4">
      <p className="text-sm text-muted-foreground">
        {script}{" "}
        {t(
          "Hai bản dùng dữ liệu riêng. Đặt lại để thử từ đầu.",
          "Each variant has its own data. Reset for a fresh start.",
        )}
      </p>
      {!wide && (
        <div className="flex gap-2">
          {[a, b].map((label, i) => (
            <Button
              key={i}
              aria-pressed={tab === i}
              variant={tab === i ? "default" : "outline"}
              onClick={() => {
                setTab(i);
                if (i === 1) setVisitedBoth(true);
              }}
            >
              {label}
            </Button>
          ))}
        </div>
      )}
      <div className={"grid gap-5 " + (wide ? "grid-cols-2" : "")}>
        {[a, b].map((label, i) => (
          <GalleryProvider lang={lang} key={i} comparing>
            {(wide || tab === i || (visitedBoth && group !== "board")) && (
              <Activity mode={wide || tab === i ? "visible" : "hidden"}>
                <section className="min-w-0 space-y-4 rounded-xl border bg-card p-3">
                  <h2 className="flex flex-wrap items-center justify-between gap-2 font-bold">
                    {i ? "B" : "A"} · {label}
                    <span className="text-xs font-medium text-muted-foreground">{source}</span>
                  </h2>
                  <Example>
                    <Component alternate={!!i} />
                  </Example>
                </section>
              </Activity>
            )}
          </GalleryProvider>
        ))}
      </div>
    </div>
  );
}

function Shell({ changeLang, reset }: { changeLang: () => void; reset: () => void }) {
  const { t, lang, notices } = useGallery();
  const { theme, toggle } = useGalleryTheme();
  const [commands, setCommands] = useState(0);
  const [route, setRoute] = useState(() => location.hash.slice(1) || "board");
  useEffect(() => {
    const navigate = () => {
      setRoute(location.hash.slice(1) || "board");
      if (!location.hash.startsWith("#batch-3")) window.scrollTo({ top: 0, behavior: "instant" });
    };
    const key = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k" && !e.repeat && !e.isComposing) {
        e.preventDefault();
        if (
          ![...document.querySelectorAll("dialog[open],[role=dialog],[role=menu],[role=listbox]")].some(
            (node) => node.getClientRects().length,
          )
        )
          setCommands((n) => n + 1);
      }
    };
    window.addEventListener("keydown", key);
    window.addEventListener("hashchange", navigate);
    return () => {
      window.removeEventListener("keydown", key);
      window.removeEventListener("hashchange", navigate);
    };
  }, []);
  const [prefix, sub] = route.split("/");
  const settingsReview = prefix === "settings" && (sub === "general" || sub === "audit") ? sub : null;
  const category = prefix === "batch-3" ? "batch-3" : prefix === "dashboard" ? "dashboard" : settingsReview ? "settings" : route;
  const screen = workflows.find((s) => s === (prefix === "flow" ? sub : prefix)) ?? "dashboard";
  const mode = Object.hasOwn(library, route)
    ? "library"
    : prefix === "compare"
      ? "compare"
      : prefix === "flow"
        ? "flow"
        : "screens";
  const modes = [
    ["library", "shadcn", Boxes, t("Theo thư viện", "Libraries")],
    ["flow", "flow/board", Workflow, t("Theo nghiệp vụ", "Workflows")],
    ["compare", "compare/board", ArrowLeftRight, t("So sánh", "Compare")],
    ["screens", "board", PanelsTopLeft, t("Màn hình mẫu", "Screens")],
  ] as const;
  const links: [string, ReactNode][] =
    mode === "library"
      ? Object.entries(library)
      : mode === "compare"
        ? [
            ["compare/board", "Kanban"],
            ["compare/table", t("Bảng", "Table")],
            ["compare/calendar", t("Lịch", "Calendar")],
          ]
        : Object.entries({ ...screens, "batch-3": [Columns3, "Việc và board", "Tasks and boards"] as const })
            .filter(([id]) => mode !== "flow" || id !== "dashboard")
            .map(([id, [Icon, vi, en]], index) => [
              (mode === "flow" ? "flow/" : "") + id,
              <>
                {mode === "flow" ? (
                  <span className="grid size-5 place-items-center rounded-full border text-xs">
                    {index + 1}
                  </span>
                ) : (
                  <Icon size={16} />
                )}
                {t(vi, en)}
              </>,
            ]);
  const content: Record<string, ReactNode> = {
    shadcn: <Shadcn />,
    kibo: <Kibo />,
    ai: <Ai />,
    table: <Table />,
    feedback: <Feedback />,
    overview: <Dashboard />,
  };
  return (
    <>
      <header className="border-b bg-card">
        <div className="frame flex flex-wrap items-center justify-between gap-1 py-2 sm:py-3">
          <div className="flex items-center gap-2">
            <a href="#board" className="flex items-center gap-2 text-lg font-extrabold tracking-tight" aria-label="DevFlow · Component Gallery">
              <span className="grid size-8 place-items-center rounded-lg bg-primary text-primary-foreground">
                <Workflow size={20} />
              </span>
              <span className="hidden md:inline">DevFlow</span>
              <span className="hidden font-medium text-muted-foreground lg:inline">/ Component Gallery</span>
            </a>
            <a href={productHome} data-open-product className="rounded-md px-1 py-2 text-sm font-semibold text-primary hover:underline">
              <span className="max-sm:hidden">{t("Mở prototype", "Open prototype")}</span>
              <span className="sm:hidden">Prototype</span>
            </a>
          </div>
          <div className="flex items-center gap-1 max-sm:gap-0">
            <Button
              variant="ghost"
              size="sm"
              onClick={() => setCommands((n) => n + 1)}
              aria-label={t("Ctrl K · Lệnh nhanh", "Ctrl K · Commands")}
            >
              <Command />
              <span className="hidden sm:inline">Ctrl K</span>
            </Button>
            <Button
              variant="ghost"
              size="icon"
              aria-label={t("Thông báo", "Notifications")}
              className="relative"
              onClick={() => (location.hash = "notifications")}
            >
              <Bell />
              {notices.some((n) => !n.read) && (
                <span className="absolute top-2 right-2 size-2 rounded-full bg-primary" />
              )}
            </Button>
            <Button
              variant="ghost"
              size="sm"
              data-language
              onClick={changeLang}
              aria-label={t("EN · Đổi sang tiếng Anh", "VI · Switch to Vietnamese")}
            >
              {lang === "vi" ? "EN" : "VI"}
            </Button>
            <Button
              variant="ghost"
              size="icon"
              data-theme-toggle
              onClick={toggle}
              aria-label={t("Đổi giao diện", "Toggle theme")}
            >
              {theme === "light" ? <Moon /> : <Sun />}
            </Button>
            <Button variant="outline" size="sm" onClick={reset} aria-label={t("Đặt lại", "Reset")}>
              <RotateCcw />
              <span className="hidden sm:inline">{t("Đặt lại", "Reset")}</span>
            </Button>
          </div>
        </div>
      </header>
      <main className="frame pb-14">
        <h1 className="sr-only">{t("Thư viện thành phần DevFlow", "DevFlow component gallery")}</h1>
        <nav
          aria-label={t("Cách xem", "View mode")}
          className="my-2 grid grid-cols-4 gap-1 rounded-xl border bg-muted/60 p-1 sm:my-3 sm:flex sm:w-fit"
        >
          {modes.map(([key, id, Icon, label]) => (
            <a
              key={id}
              href={"#" + id}
              aria-current={key === mode ? "page" : undefined}
              className="mode-link"
            >
              <Icon size={16} />
              <span className="sm:hidden">
                {
                  {
                    library: t("Thư viện", "Library"),
                    flow: t("Luồng", "Flows"),
                    compare: t("So sánh", "Compare"),
                    screens: t("Màn hình", "Screens"),
                  }[key]
                }
              </span>
              <span className="hidden sm:inline">{label}</span>
            </a>
          ))}
        </nav>
        <nav
          className="mb-4 hidden sm:flex flex-wrap gap-1 border-b pb-2"
          aria-label={t("Danh mục", "Categories")}
        >
          {links.map(([id, label]) => (
            <a
              key={id}
              className="category-link"
              href={"#" + id}
              aria-current={id === category ? "page" : undefined}
            >
              {label}
            </a>
          ))}
        </nav>
        <select
          aria-label={t("Danh mục", "Categories")}
          value={category}
          onChange={(e) => (location.hash = e.target.value)}
          className="mb-3 w-full rounded-lg border bg-card p-2 text-sm font-bold sm:hidden"
        >
          {links.map(([id, label]) => {
            const entry = Object.entries(screens).find(([key]) => key === id.split("/").at(-1));
            return (
              <option key={id} value={id}>
                {id === "batch-3" ? t("Việc và board", "Tasks and boards") : typeof label === "string" ? label : entry && t(entry[1][1], entry[1][2])}
              </option>
            );
          })}
        </select>
        {(route === "mantine" || commands > 0) && (
          <Example>
            <ThemeAdapter commands={commands}>
              {route === "mantine" ? (
                <Example>
                  <Mantine />
                </Example>
              ) : null}
            </ThemeAdapter>
          </Example>
        )}
        {route !== "mantine" && (
          <Example key={category}>
            {prefix === "batch-3" ? <Suspense>
              <p className="border-b px-4 py-3 text-sm text-muted-foreground">
                {t("Bản thử độc lập đợt 3.", "Standalone Batch 3 study.")}{" "}
                <a href="#product/dashboard" className="font-medium text-primary underline">
                  {t("Mở Product Prototype hiện tại", "Open the current Product Prototype")}
                </a>
              </p>
              <BoardReview route={route}/>
            </Suspense> : settingsReview ? <Suspense><WorkspaceReview key={settingsReview} kind={settingsReview}/></Suspense> : prefix === "dashboard" ? <Dashboard variant={sub} /> : route === "sprint" ? <SprintReview /> : route === "team" ? (
              <GalleryProvider lang={lang} team><TeamReview /></GalleryProvider>
            ) : mode === "library" ? (
              content[route]
            ) : mode === "compare" ? (
              <Compare group={sub} />
            ) : (
              <ScreenView screen={screen} />
            )}
          </Example>
        )}
      </main>
      <Toaster theme={theme} position="bottom-right" closeButton />
    </>
  );
}
const productHome = "#product/dashboard";
function currentHash() {
  return !location.hash || location.hash === "#product" ? productHome : location.hash;
}

export default function App() {
  const [lang, setLang] = useState<Language>(() => localStorage.getItem("devflow.gallery.language") === "en" ? "en" : "vi");
  const [revision, setRevision] = useState(0);
  const [hash, setHash] = useState(currentHash);
  const product = hash === "#product" || hash.startsWith("#product/");
  useEffect(() => {
    const sync = () => {
      if (blocksSettingsTraversal()) return;
      // Canonicalize the review URL without adding a second Back entry.
      const next = currentHash();
      if (location.hash !== next) history.replaceState(null, "", next);
      setHash(next);
    };
    sync();
    window.addEventListener("hashchange", sync);
    return () => window.removeEventListener("hashchange", sync);
  }, []);
  useEffect(() => {
    localStorage.setItem("devflow.gallery.language", lang);
    document.documentElement.lang = lang;
    document.title = product ? "DevFlow · Sprint 14" : titles[lang];
  }, [lang, product]);
  return (
    <GalleryThemeProvider>
      <TooltipProvider>
        {product ? (
          <Suspense fallback={<p role="status" className="p-6">{lang === "vi" ? "Đang mở DevFlow…" : "Opening DevFlow…"}</p>}>
            <Product hash={hash} lang={lang} changeLang={() => setLang(lang === "vi" ? "en" : "vi")}/>
          </Suspense>
        ) : <GalleryProvider key={revision} lang={lang}>
          <Shell
            changeLang={() => setLang(lang === "vi" ? "en" : "vi")}
            reset={() => setRevision((v) => v + 1)}
          />
        </GalleryProvider>}
      </TooltipProvider>
    </GalleryThemeProvider>
  );
}
const titles = { vi: "DevFlow · Thư viện thành phần", en: "DevFlow · Component gallery" };
