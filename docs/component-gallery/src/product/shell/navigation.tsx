import { pages as servedPages } from "../routes";
import {
  BarChart3, Bell, Building2, CalendarDays, ChartGantt, ChevronDown, Columns3, GitPullRequest,
  Layers, LayoutDashboard, List, Settings, Timer, Workflow, Zap,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuLabel, DropdownMenuRadioGroup,
  DropdownMenuRadioItem, DropdownMenuSeparator, DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { useGallery } from "@/gallery";
import { useIdentity } from "../identity/contract";
import { cn } from "@/lib/utils";
import { scopes, workspaceFor, type Page, type Scope, type ShellProps } from "../contract";

export const pages = {
  dashboard: { vi: "Tổng quan", en: "Dashboard", icon: LayoutDashboard },
  "my-tasks": { vi: "Việc của tôi", en: "My Tasks", icon: List },
  board: { vi: "Bảng Kanban", en: "Board", icon: Columns3 },
  backlog: { vi: "Danh sách công việc", en: "Backlog", icon: List },
  sprints: { vi: "Lập kế hoạch sprint", en: "Sprint planning", icon: Layers },
  calendar: { vi: "Lịch", en: "Calendar", icon: CalendarDays },
  timeline: { vi: "Tiến độ", en: "Timeline", icon: ChartGantt },
  sprint: { vi: "Sprint", en: "Sprint", icon: Timer },
  reports: { vi: "Báo cáo", en: "Reports", icon: BarChart3 },
  automation: { vi: "Tự động hóa", en: "Automation", icon: Zap },
  triage: { vi: "Phân tích AI", en: "AI triage", icon: GitPullRequest },
  notifications: { vi: "Thông báo", en: "Notifications", icon: Bell },
  settings: { vi: "Cài đặt", en: "Settings", icon: Settings },
} satisfies Record<Page, { vi: string; en: string; icon: typeof Bell }>;

const groups = [
  { vi: "Công việc", en: "Work", links: ["dashboard", "my-tasks", "board", "backlog", "sprints"] },
  { vi: "Kế hoạch", en: "Planning", links: ["timeline", "calendar", "sprint", "reports"] },
  { vi: "Vận hành", en: "Operations", links: ["automation", "triage", "notifications", "settings"] },
] as const;

export function Brand() {
  return (
    <div className="flex items-center gap-2.5">
      <span className="grid size-8 shrink-0 place-items-center rounded-lg bg-primary text-primary-foreground">
        <Workflow aria-hidden="true" className="size-[18px]" strokeWidth={2} />
      </span>
      <span className="text-[17px] font-extrabold tracking-tight">DevFlow</span>
    </div>
  );
}

type ScopeOption = { value: Scope; label: string };
const workspaceOptions: ScopeOption[] = [
  { value: "core", label: scopes.core.workspace },
  { value: "studio", label: scopes.studio.workspace },
];
function ScopePicker({ scope, options, kind, switchScope }: {
  scope: Scope;
  options: ScopeOption[];
  kind: "workspace" | "board";
  switchScope: ShellProps["switchScope"];
}) {
  const { t } = useGallery();
  const workspace = kind === "workspace";
  const label = workspace ? t("Không gian làm việc", "Workspace") : t("Bảng", "Board");
  const selected = workspace ? options.find(option => workspaceFor(option.value) === workspaceFor(scope))?.value : scope;
  const current = options.find(option => option.value === selected)?.label ?? scopes[scope][kind];
  const Icon = workspace ? Building2 : Columns3;

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button
          type="button"
          variant={workspace ? "outline" : "ghost"}
          className={cn(
            "h-auto min-h-11 w-full justify-start gap-2.5 px-2 text-left motion-reduce:transition-none",
            workspace ? "border-border bg-card py-1.5 shadow-sm" : "pl-4 text-muted-foreground",
          )}
          data-workspace={workspace ? "" : undefined}
          data-board-switch={workspace ? undefined : ""}
          aria-label={workspace ? undefined : `${current} · ${label}`}
        >
          <span className={cn("grid shrink-0 place-items-center", workspace && "size-8 rounded-md bg-accent text-accent-foreground")}>
            <Icon aria-hidden="true" className="size-4" />
          </span>
          <span className="grid min-w-0 flex-1 leading-tight">
            {workspace && <span className="text-[11px] font-medium text-muted-foreground">{label}</span>}
            <span className="truncate text-sm font-bold text-foreground">{current}</span>
          </span>
          <ChevronDown aria-hidden="true" className="size-3.5! text-muted-foreground" />
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent align="start" sideOffset={6} className="motion-reduce:animate-none">
        <DropdownMenuLabel>{label}</DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuRadioGroup value={selected}>
          {options.map(({ value, label: optionLabel }) => (
            <DropdownMenuRadioItem
              key={value}
              value={value}
              className="min-h-11 cursor-pointer pl-2"
              onSelect={() => { if (value !== selected) switchScope(value); }}
            >
              {optionLabel}
            </DropdownMenuRadioItem>
          ))}
        </DropdownMenuRadioGroup>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

export function SidebarNavigation({ page, scope, navigate, switchScope }:
  Pick<ShellProps, "page" | "scope" | "navigate" | "switchScope">) {
  const { t } = useGallery();
  const { workspaces } = useIdentity();
  const available = workspaceOptions.flatMap(option => {
    const workspace = workspaces.find(item => item.id === workspaceFor(option.value));
    if (!workspace) return [];
    const target = workspace.boards.find(board => board.id === workspace.access?.defaultBoardId && !board.archived)?.sample
      ?? workspace.boards.find(board => board.sample && !board.archived)?.sample ?? workspace.boards.find(board => board.sample)?.sample;
    if (!target) return [];
    return [{ value: target, label: workspace.name }];
  });
  const boardOptions = workspaces.find(workspace => workspace.id === workspaceFor(scope))?.boards.flatMap(board =>
    board.sample ? [{ value: board.sample, label: board.name }] : []) ?? [];
  return (
    <>
      <div className="px-3 pt-4">
        <ScopePicker scope={scope} options={available} kind="workspace" switchScope={switchScope} />
        <div className="relative mt-0.5 before:absolute before:inset-y-2.5 before:left-2 before:w-px before:bg-border">
          <ScopePicker scope={scope} options={boardOptions} kind="board" switchScope={switchScope} />
        </div>
      </div>
      <nav aria-label={t("Điều hướng chính", "Main navigation")} className="space-y-5 px-3 pt-5 pb-4">
        {groups.map(({ vi, en, links }) => (
          <div key={en}>
            <p className="mb-1 px-2.5 text-xs font-bold text-muted-foreground">{t(vi, en)}</p>
            <ul className="grid gap-0.5">
              {links.filter(target => servedPages.includes(target)).map((target) => {
                const { vi: labelVi, en: labelEn, icon: Icon } = pages[target];
                const active = page === target;
                return (
                  <li key={target}>
                    <Button
                      type="button"
                      variant="ghost"
                      data-nav={target}
                      aria-current={active ? "page" : undefined}
                      onClick={() => navigate(target)}
                      className={cn(
                        "relative min-h-11 w-full justify-start gap-2.5 px-2.5 text-left font-semibold motion-reduce:transition-none lg:min-h-9",
                        active
                          ? "bg-sidebar-accent font-extrabold text-sidebar-accent-foreground before:absolute before:inset-y-2.5 before:left-0 before:w-[3px] before:rounded-r before:bg-primary"
                          : "text-muted-foreground hover:bg-muted hover:text-foreground",
                      )}
                    >
                      <Icon aria-hidden="true" strokeWidth={1.8} />
                      {t(labelVi, labelEn)}
                    </Button>
                  </li>
                );
              })}
            </ul>
          </div>
        ))}
      </nav>
    </>
  );
}
