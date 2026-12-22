import { Activity, lazy, Suspense, useEffect, useLayoutEffect, useRef, useState } from "react";
import { CalendarDays, ChartGantt, FolderOpen } from "lucide-react";
import { toast } from "sonner";
import { Board } from "@/Board";
import { Button } from "@/components/ui/button";
import { Toaster } from "@/components/ui/sonner";
import { BoardSession, ShellScope, GalleryProvider, useGallery, type Language } from "@/gallery";
import type { Notice } from "@/notices";
import { useGalleryTheme } from "@/theme";
import { scopes, type Page, type Scope } from "./contract";
import { pages, parseRoute, path, replaceRoute, showDetail, type Route } from "./routes";
import Shell from "./shell";
import { Workflow, Detail } from "./workflows";
import Demo from "./Demo";
import { IdentityProvider } from "./identity/session";
import { useIdentity } from "./identity/contract";

const Calendar = lazy(() => import("@/sections/KiboCalendar").then(m => ({ default: m.CalendarDemo })));
const Sprint = lazy(() => import("@/sections/SprintReview"));
const Backlog = lazy(() => import("@/sections/TableSection").then(m => ({ default: m.TableDemo })));

function navigate(page: Page, scope: Scope = "core", incident = false) {
  const next = path(page, scope) + (incident && scope === "core" ? "/142" : "");
  if (next === location.hash) return;
  history.pushState(null, "", next);
  window.dispatchEvent(new Event("hashchange"));
}

function Content({ page, pr }: { page: Page; pr?: number }) {
  const { t, tasks } = useGallery();
  if (page === "board") {
    const views: Page[] = ["board", "backlog", "sprint", "calendar"];
    return <Board list={null} calendar={null} roadmap={null} onView={index => navigate(views[index])}/>;
  }
  if (page === "backlog") return <div className="min-w-0 space-y-4">
    <header>
      <h2 className="text-2xl font-bold">{t("Danh sách công việc", "Backlog")}</h2>
      <p className="mt-1 text-sm text-muted-foreground">Sprint 14 · {tasks.length} {t("công việc","tasks")}</p>
    </header>
    <Backlog/>
  </div>;
  if (page === "calendar" || page === "sprint") return <div className="min-w-0 space-y-4">
    <header className="flex flex-wrap items-center justify-between gap-3">
      <h2 className="text-2xl font-bold">{t("Kế hoạch", "Planning")}</h2>
      <div className="flex gap-1 rounded-xl border bg-muted p-1">
        {(["calendar", "sprint"] as const).map(key =>
          <Button key={key} aria-pressed={page === key} variant={page === key ? "outline" : "ghost"}
            onClick={() => navigate(key)}>
            {key === "calendar" ? <><CalendarDays/>{t("Lịch tháng", "Month")}</> : <><ChartGantt/>Sprint</>}
          </Button>)}
      </div>
    </header>
    {page === "calendar" ? <Calendar/> : <Sprint/>}
  </div>;
  return <Workflow page={page} pr={pr}/>;
}

function Workspace({ route, changeLang, trigger }: {
  route: Route; changeLang: () => void;
  trigger: React.RefObject<HTMLElement | null>;
}) {
  const { reset } = useIdentity();
  const session = useGallery();
  const { tasks, t, openTask, setNotices, boardOrigin, select } = session;
  const { theme } = useGalleryTheme();
  const { page, scope, taskId } = route;
  const empty = scope !== "core";
  const missing = route.invalid || (taskId && (empty || !tasks.some(task => task.id === taskId)));
  const [visited, setVisited] = useState<Page[]>([]);
  const positions = useRef(new Map<string, number>());
  useLayoutEffect(() => {
    const key = path(page, scope) + (route.pr ?? "");
    window.scrollTo({ top: positions.current.get(key) ?? 0, behavior: "instant" });
    const remember = () => positions.current.set(key, window.scrollY);
    window.addEventListener("scroll", remember);
    return () => window.removeEventListener("scroll", remember);
  }, [page, scope, route.pr]);
  // Keep the same task during the dialog's exit animation, including deep links.
  useEffect(() => {
    if (taskId && !missing) select(taskId);
  }, [taskId, missing, select]);
  useEffect(() => {
    if (!empty && !visited.includes(page)) setVisited([...visited, page]);
  }, [empty, page, visited]);
  useEffect(() => {
    if (missing) {
      toast.error(t("Liên kết không còn khả dụng", "Link no longer available"), { id: "invalid-route" });
      replaceRoute(path(page, scope));
    }
  }, [missing, page, scope, t]);

  function openNotice(n: Notice) {
    setNotices(list => list.map(item => item.id === n.id ? {...item, read:true} : item));
    if (n.archived || (n.task && !tasks.some(task => task.id === n.task))) {
      toast.error(t("Liên kết đã lưu trữ", "Archived link"));
      navigate("notifications");
    } else if (n.kind === "ci" && n.task === "T-201") navigate("triage", "core", true);
    else if (n.task) openTask(n.task);
    else navigate("settings");
  }

  function restoreFocus() {
    const card = boardOrigin.current;
    boardOrigin.current = null;
    const origin = card && page === "board" ?
      document.querySelector<HTMLElement>(`[data-task="${card}"] [data-open]`) : trigger.current;
    const fallback = document.querySelector<HTMLElement>(
      `[data-product-page="${page}"] :is(.month-cell[aria-pressed=true],input[type=search])`
    );
    const destination = origin?.getClientRects().length && origin !== document.body
      ? origin : fallback ?? document.querySelector<HTMLElement>("main");
    destination?.focus({preventScroll:true});
  }
  function switchScope(next: Scope) {
    toast.dismiss();
    navigate(page, next);
  }
  const props = {page, scope, changeLang, switchScope, navigate: (next: Page) => navigate(next, scope),
    openNotice, demo: <Demo empty={empty} reset={reset}/>};
  return <>
    <ShellScope empty={empty}>
      <Shell {...props}>
        <BoardSession value={session}>
        {pages.map(key => (visited.includes(key) || (!empty && key === page)) &&
          <Activity key={key} mode={!empty && key === page ? "visible" : "hidden"}>
            <div data-product-page={key} className="min-w-0">
              <Suspense fallback={<p role="status">{t("Đang tải…", "Loading…")}</p>}>
                <Content page={key} pr={route.pr}/>
              </Suspense>
            </div>
          </Activity>)}
        </BoardSession>
        {empty && <section className="grid justify-items-center gap-3 rounded-2xl border bg-card px-5 py-16 text-center">
          <FolderOpen size={36} className="text-primary"/>
          <h2 className="text-2xl font-bold">{scopes[scope].workspace} · {scopes[scope].board}</h2>
          <p className="max-w-sm text-sm text-muted-foreground">
            {t("Bảng này chưa có dữ liệu mẫu. Mở Platform để thử các tính năng.",
              "This board has no sample data yet. Open Platform to explore the features.")}
          </p>
          <Button onClick={() => switchScope("core")}>{t("Về DevFlow · Platform", "Return to DevFlow · Platform")}</Button>
        </section>}
      </Shell>
    </ShellScope>
    <Detail open={!!taskId && !missing} restoreFocus={restoreFocus} close={() => {
      const parent = path(page) + (route.pr ? "/" + route.pr : "");
      if (history.state?.source === parent) history.back();
      else replaceRoute(parent);
    }}/>
    <Toaster theme={theme} position="bottom-center" duration={2400} visibleToasts={1}
      className="product-toast" closeButton/>
  </>;
}

export default function Product({ hash, lang, changeLang }: {
  hash: string; lang: Language; changeLang: () => void;
}) {
  const route = parseRoute(hash);
  const [revision, setRevision] = useState(0);
  const trigger = useRef<HTMLElement | null>(null);
  useEffect(() => {
    const previous = history.scrollRestoration;
    history.scrollRestoration = "manual";
    return () => { history.scrollRestoration = previous; };
  }, []);
  function resetGallery() {
    toast.dismiss();
    trigger.current = null;
    setRevision(n => n + 1);
  }
  return <IdentityProvider hash={hash} resetGallery={resetGallery} changeLang={changeLang} frame={content =>
    <GalleryProvider key={revision} team lang={lang} navigation={{
      taskId: route.taskId,
      navigate: page => navigate(page, route.scope, page === "triage"),
      open: id => {
        trigger.current = document.activeElement as HTMLElement;
        showDetail(route.page, id, route.pr);
      },
    }}>{content}</GalleryProvider>}>
    <Workspace route={route} trigger={trigger} changeLang={changeLang}/>
  </IdentityProvider>;
}
