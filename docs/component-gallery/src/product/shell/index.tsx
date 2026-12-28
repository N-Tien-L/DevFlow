import { useEffect, useRef, useState } from "react";
import { Building2, CircleUserRound, LogOut, ChevronRight, Menu, Moon, Settings, Sun, X } from "lucide-react";
import { Button } from "@/components/ui/button";
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel,
  DropdownMenuSeparator, DropdownMenuTrigger,
} from "@/components/ui/dropdown-menu";
import { Sheet, SheetClose, SheetContent, SheetDescription, SheetTitle, SheetTrigger } from "@/components/ui/sheet";
import { useGallery } from "@/gallery";
import { useGalleryTheme } from "@/theme";
import { boardFor, scopes, type ShellProps } from "../contract";
import { roleOf } from "../workspace/model";
import { roleLabel } from "../workspace/Members";
import { workspaceFor } from "../contract";
import { useIdentity } from "../identity/contract";
import { Brand, pages, SidebarNavigation } from "./navigation";
import { CommandSearch, NotificationBell } from "./quick-actions";

const iconButton = "size-11 text-muted-foreground hover:bg-muted hover:text-foreground motion-reduce:transition-none";

function PersonalMenu({ navigate, scope }: Pick<ShellProps, "navigate" | "scope">) {
  const { t } = useGallery();
  const { go, signOut, getWorkspace } = useIdentity();
  const role = roleLabel(roleOf(getWorkspace(workspaceFor(scope))), t);
  const label = t("Menu cá nhân", "Account menu");

  return (
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <Button type="button" variant="ghost" size="icon" className={iconButton} aria-label={`AM · ${label} · Alex Morgan`} title={label} data-profile>
          <span aria-hidden="true" className="grid size-8 place-items-center rounded-full bg-accent text-xs font-extrabold text-accent-foreground ring-1 ring-inset ring-primary/15">AM</span>
        </Button>
      </DropdownMenuTrigger>
      <DropdownMenuContent
        align="end"
        sideOffset={6}
        className="min-w-52 rounded-xl motion-reduce:animate-none"
        onCloseAutoFocus={event => {
          // A task deep link can open before the menu finishes closing.
          if (document.querySelector('[role="dialog"][data-state="open"]')) event.preventDefault();
        }}
      >
        <DropdownMenuLabel className="px-3 py-2.5">
          <span className="block text-sm font-extrabold">Alex Morgan</span>
          <span className="font-medium text-muted-foreground">{role}</span>
        </DropdownMenuLabel>
        <DropdownMenuSeparator />
        <DropdownMenuItem data-profile-account className="min-h-11 gap-2 px-3" onSelect={() => go("account")}>
          <CircleUserRound/>{t("Tài khoản", "Account")}
        </DropdownMenuItem>
        <DropdownMenuItem data-profile-workspaces className="min-h-11 gap-2 px-3" onSelect={() => go("workspaces")}>
          <Building2/>{t("Không gian làm việc", "Workspaces")}
        </DropdownMenuItem>
        <DropdownMenuItem className="min-h-11 gap-2 px-3" onSelect={() => navigate("settings")}>
          <Settings aria-hidden="true" />{t("Cài đặt", "Settings")}
        </DropdownMenuItem>
        <DropdownMenuSeparator/>
        <DropdownMenuItem data-logout className="min-h-11 gap-2 px-3" onSelect={() => signOut()}>
          <LogOut/>{t("Đăng xuất", "Sign out")}
        </DropdownMenuItem>
      </DropdownMenuContent>
    </DropdownMenu>
  );
}

function Breadcrumbs({ page, scope }: Pick<ShellProps, "page" | "scope">) {
  const { t } = useGallery();
  const { getWorkspace } = useIdentity();
  const current = getWorkspace(workspaceFor(scope));
  const workspace = current?.name ?? scopes[scope].workspace;
  const board = current?.boards.find(item => item.id === boardFor[scope])?.name ?? scopes[scope].board;
  const pageLabel = t(pages[page].vi, pages[page].en);
  return (
    <nav aria-label={t("Đường dẫn", "Breadcrumb")} className="min-w-0 flex-1 self-center sm:col-start-2 sm:row-start-1 lg:col-start-1">
      <ol className="flex min-w-0 items-center gap-1.5 text-xs sm:gap-2 sm:text-sm">
        <li className="hidden font-semibold text-muted-foreground xl:block">{workspace}</li>
        <li className="hidden shrink-0 text-muted-foreground xl:block" aria-hidden="true"><ChevronRight className="size-3" /></li>
        <li className="shrink-0 font-semibold text-muted-foreground">{board}</li>
        <li className="shrink-0 text-muted-foreground" aria-hidden="true"><ChevronRight className="size-3" /></li>
        <li aria-current="page" className="min-w-0 truncate font-extrabold" title={pageLabel}>{pageLabel}</li>
      </ol>
    </nav>
  );
}

export default function ProductShell({ page, scope, navigate, switchScope, changeLang, openNotice, openSearchTask, searchData, demo, children }: ShellProps) {
  const { t, lang } = useGallery();
  const { theme, toggle } = useGalleryTheme();
  const { getWorkspace } = useIdentity();
  const currentWorkspace = getWorkspace(workspaceFor(scope));
  const currentBoardName = currentWorkspace?.boards.find(item => item.id === boardFor[scope])?.name ?? scopes[scope].board;
  const currentPageLabel = t(pages[page].vi, pages[page].en);
  const [drawerOpen, setDrawerOpen] = useState(false);
  const main = useRef<HTMLElement>(null);
  const mobileTrigger = useRef<HTMLButtonElement>(null);
  const navigationLabel = t("Menu điều hướng", "Navigation menu");
  const nextLanguage = lang === "vi" ? "EN" : "VI";
  const languageLabel = `${nextLanguage} · ${t("Đổi sang tiếng Anh", "Switch to Vietnamese")}`;
  const themeLabel = theme === "dark" ? t("Chuyển sang giao diện sáng", "Switch to light theme") : t("Chuyển sang giao diện tối", "Switch to dark theme");

  useEffect(() => {
    const desktop = window.matchMedia("(min-width: 64rem)");
    const onResize = (event: MediaQueryListEvent) => {
      if (event.matches) setDrawerOpen(false);
    };
    desktop.addEventListener("change", onResize);
    return () => desktop.removeEventListener("change", onResize);
  }, []);

  return (
    <div className="min-h-dvh bg-background text-foreground lg:grid lg:grid-cols-[14rem_minmax(0,1fr)]">
      <Button
        type="button"
        className="fixed top-2 left-2 z-40 -translate-y-[150%] focus-visible:translate-y-0"
        onClick={() => main.current?.focus()}
      >
        {t("Đến nội dung chính", "Skip to main content")}
      </Button>

      <aside className="hidden border-r border-sidebar-border bg-sidebar text-sidebar-foreground lg:block">
        <div className="sticky top-0 max-h-dvh overflow-y-auto">
          <div className="flex h-[61px] items-center border-b border-sidebar-border px-4"><Brand /></div>
          <SidebarNavigation page={page} scope={scope} navigate={navigate} switchScope={switchScope} />
        </div>
      </aside>

      <div className="min-w-0">
        <header className="sticky top-0 z-30 border-b bg-card/95 backdrop-blur-sm">
          <div className="grid min-h-[60px] min-w-0 grid-cols-[minmax(0,1fr)_auto] items-center gap-x-2 px-2 pt-1 sm:grid-cols-[auto_minmax(0,1fr)_auto_auto] sm:px-4 sm:pt-0 lg:grid-cols-[minmax(0,1fr)_auto_auto] lg:px-6">
            <div className="col-start-1 row-start-1 flex min-w-0 items-center gap-1 lg:hidden">
              <Sheet open={drawerOpen} onOpenChange={setDrawerOpen}>
                <SheetTrigger asChild>
                  <Button ref={mobileTrigger} type="button" variant="ghost" size="icon" className={iconButton} aria-label={navigationLabel} title={navigationLabel} data-mobile-nav>
                    <Menu aria-hidden="true" className="size-5!" />
                  </Button>
                </SheetTrigger>
                <SheetContent
                  side="left"
                  showCloseButton={false}
                  className="w-[min(19rem,calc(100vw-2.25rem))]! gap-0 overflow-y-auto overscroll-contain border-sidebar-border bg-sidebar p-0 text-sidebar-foreground motion-reduce:animate-none motion-reduce:transition-none"
                  onCloseAutoFocus={(event) => {
                    if (!mobileTrigger.current?.getClientRects().length) {
                      event.preventDefault();
                      main.current?.focus({ preventScroll: true });
                    }
                  }}
                >
                  <SheetTitle className="sr-only">{navigationLabel}</SheetTitle>
                  <SheetDescription className="sr-only">{t("Chuyển không gian làm việc, bảng hoặc màn hình.", "Switch workspace, board or page.")}</SheetDescription>
                  <div className="flex min-h-[61px] shrink-0 items-center justify-between border-b border-sidebar-border px-4">
                    <Brand />
                    <SheetClose asChild>
                      <Button type="button" variant="ghost" size="icon" className={iconButton} aria-label={t("Đóng menu", "Close menu")}>
                        <X aria-hidden="true" className="size-[18px]!" />
                      </Button>
                    </SheetClose>
                  </div>
                  <SidebarNavigation
                    page={page}
                    scope={scope}
                    navigate={(target) => { setDrawerOpen(false); navigate(target); }}
                    switchScope={(target) => { setDrawerOpen(false); switchScope(target); }}
                  />
                </SheetContent>
              </Sheet>
              <span className="hidden text-sm font-extrabold tracking-tight min-[360px]:inline sm:hidden">DevFlow</span>
            </div>

            <div className="col-start-2 row-start-1 flex items-center justify-self-end gap-0.5 sm:col-start-3 sm:gap-1 lg:col-start-2">
              <CommandSearch navigate={navigate} scope={scope} openSearchTask={openSearchTask} searchData={searchData} />
              <NotificationBell navigate={navigate} openNotice={openNotice} />
              <div className="shrink-0 [&>[data-demo]]:min-h-11 [&>[data-demo]]:min-w-11 xl:[&>[data-demo]]:min-h-9">{demo}</div>
              <PersonalMenu navigate={navigate} scope={scope} />
            </div>

            <div className="col-span-full row-start-2 flex min-w-0 items-center gap-2 sm:contents">
              <Breadcrumbs page={page} scope={scope} />
              <div className="flex shrink-0 items-center sm:col-start-4 sm:row-start-1 sm:border-l sm:pl-1 lg:col-start-3">
                <Button type="button" variant="ghost" size="icon" onClick={changeLang} data-language aria-label={languageLabel} title={languageLabel} className={`${iconButton} text-xs font-extrabold`}>
                  {nextLanguage}
                </Button>
                <Button type="button" variant="ghost" size="icon" onClick={toggle} data-theme-toggle aria-label={themeLabel} title={themeLabel} className={iconButton}>
                  {theme === "dark" ? <Sun aria-hidden="true" className="size-[18px]!" /> : <Moon aria-hidden="true" className="size-[18px]!" />}
                </Button>
              </div>
            </div>
          </div>
        </header>
        <main ref={main} tabIndex={-1} className="min-w-0 scroll-mt-24 px-3 py-4 focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring sm:scroll-mt-16 sm:px-5 sm:py-5 lg:pb-20 xl:px-6 xl:pt-6">
          <h1 className="sr-only">{currentPageLabel} — {currentBoardName}</h1>
          {children}
        </main>
      </div>
    </div>
  );
}
