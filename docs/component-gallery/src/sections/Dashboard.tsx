import { lazy, Suspense, useId, useState } from "react";
import { ArrowUpRight, Bell, Bot, CalendarDays, CircleAlert, Columns3, GitPullRequest, List, PanelLeft, Settings } from "lucide-react";
import { Avatar, AvatarFallback } from "@/components/ui/avatar";
import { Button } from "@/components/ui/button";
import { SidebarContent, SidebarGroup, SidebarHeader, SidebarMenu, SidebarMenuItem } from "@/components/ui/sidebar";
import { useGallery, type Screen } from "@/gallery";
import { cn } from "@/lib/utils";

const SprintChart = lazy(() => import("./DashboardChart").then(({ DashboardChart }) => ({ default: DashboardChart })));

const DashboardViews = lazy(() => import("./DashboardViews"));

export function Dashboard({ variant }: { variant?: string }) {
  const active = variant === undefined ? "c" : variant === "a" || variant === "b" || variant === "c" ? variant : "";
  const { t, tasks, notices, go, select, openTask, comparing } = useGallery();
  const navId = useId();
  const [desktopExpanded, setDesktopExpanded] = useState(true);
  const [mobileExpanded, setMobileExpanded] = useState(false);
  const nav = [
    { screen: "board", label: t("Bảng Kanban", "Board"), icon: Columns3 },
    { screen: "backlog", label: t("Danh sách tác vụ", "Backlog"), icon: List },
    { screen: "calendar", label: t("Lịch", "Calendar"), icon: CalendarDays },
    { screen: "triage", label: t("Phân tích AI", "AI triage"), icon: GitPullRequest },
    { screen: "notifications", label: t("Thông báo", "Notifications"), icon: Bell },
    { screen: "settings", label: t("Cài đặt", "Settings"), icon: Settings },
  ] satisfies { screen: Screen; label: string; icon: typeof Bell }[];
  const incident = tasks.find((task) => task.id === "T-201");
  const done = tasks.filter((task) => task.column === "done").length;
  const open = tasks.length - done;
  const unread = notices.filter((notice) => !notice.read).length;
  const metrics = [
    { label: t("Tác vụ đang mở", "Open tasks"), value: open, detail: t(`${done} đã hoàn tất`, `${done} completed`) },
    { label: t("PR cần xem", "PRs to review"), value: incident ? 1 : 0, detail: incident ? "PR #142" : null },
    { label: t("CI thất bại", "CI failures"), value: incident ? 1 : 0, detail: incident ? "CI #882" : null },
  ];
  const navigationLabel = t("Điều hướng không gian làm việc", "Workspace navigation");

  function openIncident() {
    if (!incident) return;
    select(incident.id);
    go("triage");
  }

  return (
    <>
    {!comparing && <nav aria-label={t("Bố cục tổng quan", "Dashboard layouts")} className="mb-3 flex flex-wrap items-center gap-1">
      {[
        ["", t("Bản gốc", "Original")],
        ["a", "A · Developer Focus"],
        ["b", "B · Team Overview"],
        ["c", "C · Hybrid"],
      ].map(([key, label]) => (
        <a key={key} href={key ? "#dashboard/" + key : "#dashboard/original"} aria-current={active === key ? "page" : undefined}
          className={cn("rounded-lg px-3 py-2 text-sm font-semibold hover:bg-accent", active === key && "bg-primary text-primary-foreground hover:bg-primary")}>
          {label}
        </a>
      ))}
    </nav>}
    <section id="overview"
      aria-label={t("Tổng quan DevFlow", "DevFlow overview")}
      className={cn(
        "grid min-w-0 overflow-hidden rounded-2xl border border-border bg-background shadow-sm",
        desktopExpanded ? "md:grid-cols-[13rem_minmax(0,1fr)]" : "md:grid-cols-[3.5rem_minmax(0,1fr)]",
      )}
    >
      <nav
        id={navId}
        data-slot="sidebar"
        aria-label={navigationLabel}
        className={cn(
          "order-2 col-span-full flex-col border-t border-sidebar-border bg-sidebar text-sidebar-foreground md:order-1 md:col-span-1 md:row-span-2 md:flex md:border-t-0 md:border-r",
          mobileExpanded ? "flex" : "hidden",
        )}
      >
        <SidebarHeader className="p-3">
          <div className="flex min-w-0 items-center gap-2.5">
            <span className="grid size-8 shrink-0 place-items-center rounded-lg bg-primary text-primary-foreground">
              <Bot aria-hidden="true" className="size-4" />
            </span>
            <span className={cn("truncate text-sm font-semibold", !desktopExpanded && "md:sr-only")}>DevFlow</span>
          </div>
        </SidebarHeader>
        <SidebarContent>
          <SidebarGroup>
            <SidebarMenu className="gap-1">
              {nav.map(({ screen, label, icon: Icon }) => (
                <SidebarMenuItem key={screen}>
                  <Button
                    variant="ghost"
                    title={label}
                    className={cn("w-full justify-start px-2 hover:bg-sidebar-accent hover:text-sidebar-accent-foreground", !desktopExpanded && "md:justify-center")}
                    disabled={comparing}
                    onClick={() => go(screen)}
                  >
                    <Icon aria-hidden="true" />
                    <span className={cn("truncate", !desktopExpanded && "md:sr-only")}>{label}</span>
                  </Button>
                </SidebarMenuItem>
              ))}
            </SidebarMenu>
          </SidebarGroup>
        </SidebarContent>
      </nav>

      <header className="order-1 flex min-w-0 items-center gap-1 border-b border-border px-2 py-2 md:order-2 md:gap-2 md:px-3">
        <Button
          variant="ghost"
          size="icon-sm"
          className="size-11 shrink-0 md:hidden"
          aria-label={navigationLabel}
          aria-expanded={mobileExpanded}
          aria-controls={navId}
          onClick={() => setMobileExpanded((expanded) => !expanded)}
        >
          <PanelLeft />
        </Button>
        <Button
          variant="ghost"
          size="icon-sm"
          className="hidden md:inline-flex"
          aria-label={desktopExpanded ? t("Thu gọn thanh bên", "Collapse sidebar") : t("Mở rộng thanh bên", "Expand sidebar")}
          aria-expanded={desktopExpanded}
          aria-controls={navId}
          onClick={() => setDesktopExpanded((expanded) => !expanded)}
        >
          <PanelLeft />
        </Button>
        <span className="truncate text-sm font-medium">{t("Không gian làm việc / Tổng quan", "Workspace / Overview")}</span>
        <div className="ml-auto flex shrink-0 items-center gap-2">
          <Button
            variant="ghost"
            size="sm"
            aria-label={t(`Thông báo, ${unread} chưa đọc`, `Notifications, ${unread} unread`)}
            disabled={comparing}
            onClick={() => go("notifications")}
          >
            <Bell />
            {unread > 0 && <span aria-hidden="true" className="tabular-nums">{unread}</span>}
          </Button>
          <Avatar className="size-7">
            <AvatarFallback className="bg-primary text-xs text-primary-foreground">TL</AvatarFallback>
          </Avatar>
        </div>
      </header>

      {active ? <Suspense fallback={<div role="status" className="order-3 p-6">{t("Đang tải…", "Loading…")}</div>}>
        <DashboardViews variant={active} />
      </Suspense> : <div data-slot="sidebar-inset" className="order-3 min-w-0 space-y-4 p-3 sm:p-4">
        <div className="flex flex-wrap items-end justify-between gap-3">
          <div>
            <p className="text-xs font-medium text-muted-foreground">{t("Sprint 14 · 16–30/12/2026", "Sprint 14 · 16–30 Dec 2026")}</p>
            <h2 className="mt-1 text-2xl font-bold tracking-tight">{t("Tổng quan DevFlow", "DevFlow overview")}</h2>
          </div>
          <Button variant="outline" size="sm" disabled={comparing} onClick={() => go("board")}>
            {t("Mở bảng Kanban", "Open board")}
            <ArrowUpRight data-icon="inline-end" />
          </Button>
        </div>

        <dl className="grid grid-cols-2 gap-2 sm:grid-cols-3 sm:gap-3">
          {metrics.map(({ label, value, detail }) => (
            <div key={label} className="min-w-0 rounded-xl border border-border bg-card p-3">
              <dt className="text-xs text-muted-foreground">{label}</dt>
              <dd className="mt-1 text-2xl font-semibold tabular-nums">{value}</dd>
              {detail && <dd className="mt-1 text-xs text-muted-foreground">{detail}</dd>}
            </div>
          ))}
        </dl>

        <div className="grid min-w-0 gap-3 xl:grid-cols-[minmax(0,1.25fr)_minmax(0,1fr)]">
          <div className="min-w-0 rounded-xl border border-border bg-card p-3">
            <h3 className="text-sm font-semibold">{t("Tiến độ theo sprint", "Sprint progress")}</h3>
            <ul className="mt-1 flex flex-wrap gap-x-3 gap-y-1 text-xs text-muted-foreground">
              <li className="flex items-center gap-1.5"><span aria-hidden="true" className="size-2 rounded-sm bg-chart-1" />{t("Hoàn tất", "Completed")}</li>
              <li className="flex items-center gap-1.5"><span aria-hidden="true" className="size-2 rounded-sm bg-chart-2" />{t("Kế hoạch", "Planned")}</li>
            </ul>
            <Suspense fallback={<p role="status" className="grid h-40 place-items-center text-sm text-muted-foreground">{t("Đang tải biểu đồ…", "Loading chart…")}</p>}>
              <SprintChart />
            </Suspense>
          </div>

          <div className="min-w-0 rounded-xl border border-border bg-card p-3">
            <h3 className="text-sm font-semibold">{t("Hoạt động gần đây", "Recent activity")}</h3>
            {incident ? (
              <ul className="mt-2 space-y-1">
                <li>
                  <Button variant="ghost" className="h-auto w-full justify-start px-2 py-1.5 text-left whitespace-normal" disabled={comparing} onClick={openIncident}>
                    <CircleAlert className="shrink-0 text-destructive" />
                    <span>{t("CI #882 thất bại trên PR #142", "CI #882 failed on PR #142")}</span>
                  </Button>
                </li>
                <li>
                  <Button variant="ghost" className="h-auto w-full justify-start px-2 py-1.5 text-left whitespace-normal" disabled={comparing} onClick={() => openTask(incident.id)}>
                    <GitPullRequest className="shrink-0" />
                    <span>{t("Đã liên kết PR #142 với T-201", "PR #142 linked to T-201")}</span>
                  </Button>
                </li>
              </ul>
            ) : <p className="mt-2 text-xs text-muted-foreground">{t("Chưa có hoạt động.", "No recent activity.")}</p>}
          </div>
        </div>
      </div>}
    </section>
    </>
  );
}
