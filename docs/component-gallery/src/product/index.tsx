import { Activity, lazy, Suspense, useEffect, useLayoutEffect, useRef, useState } from "react";
import { CalendarDays, ChartGantt, FolderOpen } from "lucide-react";
import type { Task } from "@/fixtures";
import { toast } from "sonner";
import { Board } from "@/Board";
import { Button } from "@/components/ui/button";
import { Toaster } from "@/components/ui/sonner";
import { BoardSession, ShellScope, GalleryProvider, useGallery, type Language } from "@/gallery";
import type { Notice } from "@/notices";
import { useGalleryTheme } from "@/theme";
import { boardFor, scopes, workspaceFor, type Page, type Scope } from "./contract";
import { pages, parseRoute, path, replaceRoute, showDetail, type Route } from "./routes";
import Shell from "./shell";
import { Workflow, Detail } from "./workflows";
import Demo from "./Demo";
import { IdentityProvider } from "./identity/session";
import { useIdentity } from "./identity/contract";
import { taskIdMatches } from "./workspace/search";

import { BoardWorkProvider, useBoardWork, type BoardWork } from "./board-review/session";
import { BoardControls, BulkControls, MyTasks } from "./board-review/ProductControls";
import { SprintsPage } from "./board-review/SprintsPage";
import { ReportsPage } from "./board-review/ReportsPage";
import { AutomationPage } from "./board-review/AutomationPage";
import { list, type Work } from "./board-review/model";
import { hasActiveFilter, isDragLocked } from "./board-review/taskOps";
import { taskMatchesLabelsOr } from "./board-review/labelsDeps";
import type { KanbanBoard } from "@/components/kibo-ui/kanban";
import { allowSettingsNavigation } from "./workspace/ReviewSettings";
import { AiBoardDraftDialog } from "./ai-review/AiBoardDraftDialog";
import { AiChatPanel } from "./ai-review/AiChatPanel";
import type { AiRole } from "./ai-review/model";

const Timeline = lazy(() => import("@/sections/KiboSection").then(m => ({ default: m.RoadmapDemo })));
const boardViews: Page[] = ["board", "backlog", "timeline", "calendar"];

const Calendar = lazy(() => import("@/sections/KiboCalendar").then(m => ({ default: m.CalendarDemo })));
const Sprint = lazy(() => import("@/sections/SprintReview"));
const Backlog = lazy(() => import("@/sections/TableSection").then(m => ({ default: m.TableDemo })));

function navigate(page: Page, scope: Scope = "core", incident = false, settingsView?: Route["settingsView"]) {
  const next = path(page, scope) + (settingsView ? "/" + settingsView : incident && scope === "core" ? "/142" : "");
  if (next === location.hash || !allowSettingsNavigation()) return;
  history.pushState(null, "", next);
  window.dispatchEvent(new Event("hashchange"));
}

function Content({ page, pr, scope, settingsView, work, open, drill, setDrill }:
  Pick<Route, "page" | "pr" | "scope" | "settingsView"> & {
    work: BoardWork; open: (id: string, scope: Scope) => void;
    drill?: string[]; setDrill: (ids?: string[]) => void;
  }) {
  const session = useGallery();
  const { t, tasks, openTask } = session;
  const boardId = boardFor[scope];
  const board = work.state.boards.find(item => item.id === boardId);
  if (page === "my-tasks") return <MyTasks work={work} open={open}/>;
  if (page === "sprints" && board) return <SprintsPage work={work} boardId={board.id} openTask={id => open(id, scope)}/>;
  if (page === "reports" && board) return <ReportsPage work={work} boardId={board.id}/>;
  if (page === "automation" && board) return <AutomationPage work={work} boardId={board.id} openTask={id => open(id, scope)}/>;
  if (page === "dashboard") return <>
    <Button className="mb-3" variant="outline" onClick={() => navigate("my-tasks", scope)}>{t("Xem việc của tôi", "View my tasks")}</Button>
    <Workflow page={page} pr={pr} scope={scope}/>
  </>;
  if (board && (page === "board" || page === "backlog")) {
    const criteria = work.filters[boardId] ?? {};
    const change = (text: string) => { setDrill(); work.setCriteria(boardId, { ...criteria, text }); };
    const controls = <BoardControls work={work} board={board} drill={ids => {
      setDrill(ids);
      navigate("backlog", scope);
    }}/>;
    if (page === "backlog") return <div className="min-w-0 space-y-4">
      <header><h2 className="text-2xl font-bold">{t("Danh sách công việc", "Backlog")}</h2></header>
      {controls}
      {drill && <Button variant="outline" onClick={() => setDrill()}>{t("Quay lại bộ lọc", "Return to filters")}</Button>}
      <Backlog key={board.id + ":" + board.archived}
        query={{ text: criteria.text ?? "", change }} readOnly={board.archived}
        boardColumns={board.columns}
        bulk={(ids, complete) => <BulkControls work={work} board={board}
          ids={ids.filter(id => work.state.tasks.some(task => task.id === id && task.boardId === board.id && !task.archived))}
          complete={complete}/>}/>
    </div>;

    const dragLock = isDragLocked({
      hasFilter: hasActiveFilter(criteria),
      columnLoaded: !work.partialColumnLoad,
      archived: board.archived,
    });
    const model: KanbanBoard = {
      columns: board.columns.map(column => column.id),
      tasks: (tasks as Work[]).map(task => ({ ...task, column: task.columnId })),
      status: id => {
        const names: Record<string, string> = { backlog: "Backlog", progress: "In progress", review: "In review", done: "Done" };
        const column = board.columns.find(item => item.id === id);
        return column?.name === names[id] ? session.status(id as Task["column"]) : column?.name ?? id;
      },
      openTask, select: session.select,
      readOnly: dragLock.locked,
      setTasks(updater) {
        if (dragLock.locked) {
          toast.info(dragLock.reason === "FILTERED"
            ? t("Đã khóa kéo thẻ khi đang lọc. Xóa bộ lọc để sắp xếp lại.", "Drag locked while filtering. Clear filters to reorder.")
            : t("Không thể kéo thẻ lúc này.", "Cannot drag cards right now."));
          return;
        }
        const all = work.state.tasks.filter(task => task.boardId === board.id);
        const moved = updater(all.filter(task => !task.archived).map(task => ({ ...task, column: task.columnId })));
        const previous = new Map(all.map(task => [task.id, task]));
        const changed = moved.find(task => task.column !== previous.get(task.id)?.columnId);
        let current = all;
        if (changed) {
          const prevTask = previous.get(changed.id);
          try {
            const token = crypto.randomUUID();
            const next = work.apply(board.id, { kind: "bulk", token, ids: [changed.id],
              command: { kind: "move", columnId: changed.column } });
            const [result] = next.receipts[token].results;
            if (!result.ok) { toast.error(result.error); return; }
            if (result.warning) toast.warning(t("Đã chuyển task. Cột vượt WIP.", "Task moved. Column exceeds WIP."));
            else if (prevTask) {
              const undoEntry = {
                id: token,
                kind: "move" as const,
                boardId: board.id,
                taskIds: [changed.id],
                previousPositions: { [changed.id]: { columnId: prevTask.columnId, column: prevTask.column, orderIndex: 0 } },
                expiresAt: Date.now() + 8_000,
              };
              toast.success(t(`Đã chuyển ${changed.id}`, `Moved ${changed.id}`), {
                action: {
                  label: t("Hoàn tác", "Undo"),
                  onClick: () => {
                    const res = work.runUndo(undoEntry);
                    if (res.skippedDeletedIds.length) toast.error(t("Không thể hoàn tác task đã xóa.", "Cannot undo a deleted task."));
                  },
                },
              });
            }
            current = next.tasks.filter(task => task.boardId === board.id);
          } catch (reason) { toast.error((reason as Error).message); return; }
        }
        const fresh = new Map(current.map(task => [task.id, task]));
        work.updateTasks(board.id, [...moved.map(task => fresh.get(task.id)!), ...current.filter(task => task.archived)]);
      },
    };
    return <Board list={null} calendar={null} roadmap={null} model={model}
      boardId={board.id}
      boardName={scope === "core" && board.name === "Platform" ? undefined : board.name}
      controls={<div className="space-y-2">{controls}{dragLock.locked && dragLock.reason === "FILTERED" && (
        <p role="status" className="text-xs text-muted-foreground" data-drag-locked="FILTERED">
          {t("Đã khóa kéo thẻ khi đang lọc. Xóa bộ lọc để mở khóa.", "Card dragging is locked while filtering. Clear filters to unlock.")}
        </p>
      )}</div>} readOnly={board.archived || !board.columns.length}
      createTask={title => {
        const id = "T-" + (1 + Math.max(200, ...work.state.tasks.map(task => Number(task.id.slice(2)))));
        const all = work.state.tasks.filter(task => task.boardId === board.id);
        const first = board.columns[0];
        const column = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[first.status] as Task["column"];
        work.updateTasks(board.id, [{ id, title, en: title, column, columnId: first.id, boardId, owner: "TL",
          tag: "board", start: work.state.date, due: null, priority: "medium", type: "TASK", points: null,
          blocked: false, archived: false }, ...all]);
        return id;
      }}
      onView={index => navigate(boardViews[index], scope)}/>;
  }
  const boardLabel = boardId;
  if (page === "timeline") return <div className="min-w-0 space-y-4">
    <h2 className="text-2xl font-bold">{t("Tiến độ", "Timeline")}</h2><Timeline/>
  </div>;
  if (page === "calendar" || page === "sprint") return <div className="min-w-0 space-y-4">
    <header className="flex flex-wrap items-center justify-between gap-3">
      <h2 className="text-2xl font-bold">{t("Kế hoạch", "Planning")}</h2>
      <div className="flex gap-1 rounded-xl border bg-muted p-1">
        {(["calendar", "sprint"] as const).map(key =>
          <Button key={key} aria-pressed={page === key} variant={page === key ? "outline" : "ghost"}
            onClick={() => navigate(key, scope)}>
            {key === "calendar" ? <><CalendarDays/>{t("Lịch tháng", "Month")}</> : <><ChartGantt/>Sprint</>}
          </Button>)}
      </div>
    </header>
    {page === "calendar" ? <Calendar boardId={boardLabel}/> : <Sprint boardId={boardLabel}/>}
  </div>;
  if (page === "board" || page === "backlog" || page === "sprints" || page === "reports" || page === "automation") return null;
  return <Workflow page={page} pr={pr} scope={scope} settingsView={settingsView}/>;
}

function Workspace({ route, changeLang, trigger }: {
  route: Route; changeLang: () => void;
  trigger: React.RefObject<HTMLElement | null>;
}) {
  const { reset, go, getWorkspace } = useIdentity();
  const session = useGallery();
  const { tasks, t, openTask, setNotices, boardOrigin, select } = session;
  const { theme } = useGalleryTheme();
  const { page, scope, taskId } = route;
  const workspace = getWorkspace(workspaceFor(scope));
  const board = workspace?.boards.find(item => item.id === boardFor[scope]);
  const empty = scope !== "core";
  const work = useBoardWork();
  const [drill, setDrill] = useState<{ boardId: string; ids: string[] }>();
  const boardState = work.state.boards.find(item => item.id === board?.id);
  const boardTasks = work.state.tasks.filter(item => item.boardId === board?.id);
  const task = taskId && board ? boardTasks.find(item => taskIdMatches(item.id, taskId)) : undefined;
  const archived = task?.archived;
  const missing = route.invalid || (taskId && !task);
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
    if (task && !missing) select(task.id);
  }, [task, missing, select]);
  useEffect(() => {
    if (!visited.includes(page)) setVisited(previous => [...previous, page]);
  }, [page, visited]);
  useEffect(() => {
    if (!board) {
      const destination = workspace?.boards.find(item => item.id === workspace.access?.defaultBoardId && item.sample && !item.archived)
        ?? workspace?.boards.find(item => item.sample && !item.archived);
      if (destination?.sample) replaceRoute(path("board", destination.sample));
      else go("workspaces", true);
    } else if (missing || archived) {
      toast.error(archived ? t("Liên kết đã lưu trữ", "Archived link") : t("Liên kết không còn khả dụng", "Link no longer available"), { id: "invalid-route", duration: 5000 });
      replaceRoute(path(page, scope));
    }
  }, [board, workspace, missing, archived, page, scope, t, go]);
  useEffect(() => {
    if (!board || taskId || !["backlog", "timeline", "calendar"].includes(page)) return;
    function onKey(event: KeyboardEvent) {
      const editable = event.target instanceof Element && event.target.closest("input,textarea,select,[contenteditable],[role=textbox]");
      if (event.defaultPrevented || event.repeat || event.isComposing || event.keyCode === 229 || event.altKey || event.ctrlKey ||
          event.metaKey || editable || !/^[1-4]$/.test(event.key) || document.querySelector("dialog[open],[role=dialog],[role=menu]")) return;
      event.preventDefault();
      navigate(boardViews[Number(event.key) - 1], scope);
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [board, page, scope, taskId]);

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
    const currentPage = parseRoute(location.hash).page;
    const card = boardOrigin.current;
    boardOrigin.current = null;
    const origin = card && currentPage === "board" ?
      document.querySelector<HTMLElement>(`[data-task="${card}"] [data-open]`) : trigger.current;
    const fallback = document.querySelector<HTMLElement>(
      `[data-product-page="${currentPage}"] :is(.month-cell[aria-pressed=true],input[type=search])`
    );
    const destination = origin?.getClientRects().length && origin !== document.body
      ? origin : fallback ?? document.querySelector<HTMLElement>("main");
    destination?.focus({preventScroll:true});
  }
  function switchScope(next: Scope) {
    toast.dismiss();
    setDrill(undefined);
    navigate(page, next, false, route.settingsView);
  }
  function openSearchTask(id: string, target: Scope) {
    const candidate = getWorkspace(workspaceFor(target));
    if (!candidate?.boards.some(item => item.id === boardFor[target])) return;
    trigger.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    showDetail(page, id, route.pr, scope, target);
  }
  const searchableTasks = work.state.tasks.filter(item => !item.archived &&
    work.state.boards.some(board => board.id === item.boardId && work.state.workspaces.some(space =>
      space.id === board.workspaceId && space.role)));
  const props = {page, scope, changeLang, switchScope, navigate: (next: Page) => navigate(next, scope),
    openNotice, openSearchTask, searchData: { tasks: searchableTasks, settings: session.settings, scoped: true }, demo: <Demo empty={empty} reset={reset} scope={scope}/>};
  const showPage = !empty || ["settings", "my-tasks", "board", "backlog", "sprints", "reports", "automation", "calendar", "timeline", "sprint"].includes(page);
  const criteria = board ? work.filters[board.id] ?? {} : {};
  const drillIds = drill?.boardId === board?.id ? drill?.ids : undefined;
  let projection: Work[] = [];
  if (boardState) {
    const blockedMap = work.getBlockedMap(boardState.id);
    const hasLabels = (criteria.labelIds && criteria.labelIds.length > 0) || !!criteria.label;
    const baseCriteria = hasLabels ? { ...criteria, label: undefined, labelIds: undefined } : criteria;
    const query = { boardId: boardState.id, criteria: baseCriteria, size: 50 };
    const first = list(work.state, query);
    const rawRows = drillIds && page === "backlog" ? boardTasks.filter(task => !task.archived && drillIds.includes(task.id))
      : [...first.rows, ...Array.from({ length: Math.max(0, Math.ceil(first.total / 50) - 1) },
        (_, index) => list(work.state, { ...query, page: index + 1 }).rows).flat()];
    projection = rawRows
      .filter(item => !hasLabels || taskMatchesLabelsOr(work.labelsDeps, item, criteria))
      .map(item => ({ ...item, blocked: item.blocked || !!blockedMap[item.id]?.isBlocked }));
  }
  const detailSession = task ? {
    ...session, current: task, tasks: boardTasks,
    update: (id: string, patch: Partial<Task>) => {
      if (boardState && !boardState.archived) work.updateTasks(boardState.id, boardTasks.map(item => item.id === id ? { ...item, ...patch, id } : item));
    },
  } : session;
  const [draftOpen, setDraftOpen] = useState(false);
  const [chatOpen, setChatOpen] = useState(false);
  const activeWorkspaceId = boardState?.workspaceId ?? workspaceFor(scope);
  const activeRole = (work.state.workspaces.find(w => w.id === activeWorkspaceId)?.role ?? "OWNER") as AiRole;
  const activeBoardId = board?.id ?? boardFor[scope];
  if (!board) return null;
  return <>
    <ShellScope empty={empty}>
      <Shell {...props}>
        <BoardSession value={session}>
        {pages.map(key => (visited.includes(key) || (showPage && key === page)) &&
          <Activity key={key} mode={showPage && key === page ? "visible" : "hidden"}>
            <div data-product-page={key} className="min-w-0">
              <Suspense fallback={<p role="status">{t("Đang tải…", "Loading…")}</p>}>
                <BoardSession value={{
                  ...session,
                  tasks: ["board", "backlog", "timeline", "calendar"].includes(key) ? projection : boardTasks.filter(item => !item.archived),
                  boardQuery: criteria.text ?? "",
                  setBoardQuery: value => work.setCriteria(board.id, { ...criteria, text: typeof value === "function" ? value(criteria.text ?? "") : value }),
                }}>
                  <Content page={key} scope={scope} pr={route.pr} settingsView={route.settingsView} work={work}
                    open={openSearchTask} drill={drillIds} setDrill={ids => setDrill(ids ? { boardId: board.id, ids } : undefined)}/>
                </BoardSession>
              </Suspense>
            </div>
          </Activity>)}
        </BoardSession>
        {empty && !showPage && <section className="grid justify-items-center gap-3 rounded-2xl border bg-card px-5 py-16 text-center">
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
    <div className="flex flex-wrap items-center justify-end gap-2 p-3 lg:fixed lg:right-3 lg:bottom-3 lg:z-30 lg:p-0">
      <Button
        size="sm"
        variant="outline"
        data-testid="b7-open-board-draft"
        onClick={() => setDraftOpen(true)}
        className="bg-card shadow-md"
      >
        {t("Board nháp AI", "AI Board Draft")}
      </Button>
      <Button
        size="sm"
        data-testid="b7-open-chat"
        onClick={() => setChatOpen((v) => !v)}
        className="shadow-md"
      >
        {t("AI Chat", "AI Chat")}
      </Button>
    </div>
    <AiBoardDraftDialog
      workspaceId={activeWorkspaceId}
      role={activeRole}
      open={draftOpen}
      onClose={() => setDraftOpen(false)}
      onCreated={() => toast.success(t("Đã tạo board nháp mẫu.", "Sample draft board created."))}
    />
    <AiChatPanel
      workspaceId={activeWorkspaceId}
      boardId={activeBoardId}
      open={chatOpen}
      onClose={() => setChatOpen(false)}
      onCreateTask={(titleText) => {
        const id = "T-" + (1 + Math.max(200, ...work.state.tasks.map(tItem => Number(tItem.id.slice(2)))));
        const all = work.state.tasks.filter(tItem => tItem.boardId === activeBoardId);
        const first = boardState?.columns[0];
        if (!first) return id;
        const column = { TODO: "backlog", IN_PROGRESS: "progress", IN_REVIEW: "review", DONE: "done" }[first.status] as Task["column"];
        work.updateTasks(activeBoardId, [{
          id, title: titleText, en: titleText, column, columnId: first.id, boardId: activeBoardId,
          owner: "TL", tag: "ai-chat", start: work.state.date, due: null, priority: "medium",
          type: "TASK", points: null, blocked: false, archived: false,
        }, ...all]);
        toast.success(t(`Đã tạo ${id}`, `Created ${id}`));
        return id;
      }}
    />
    <BoardSession value={detailSession}>
      <Detail readOnly={boardState?.archived} open={!!task && !missing && !archived} restoreFocus={restoreFocus} close={() => {
        const parent = path(page, scope) + (route.pr ? "/" + route.pr : "");
        if (history.state?.taskDestination === location.hash && history.state?.source) history.back();
        else replaceRoute(parent);
      }}/>
    </BoardSession>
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
      navigate: page => navigate(page, route.scope, page === "triage"),
      open: id => {
        trigger.current = document.activeElement as HTMLElement;
        showDetail(route.page, id, route.pr, route.scope);
      },
    }}><BoardWorkProvider>{content}</BoardWorkProvider></GalleryProvider>}>
    <Workspace route={route} trigger={trigger} changeLang={changeLang}/>
  </IdentityProvider>;
}
