import { lazy, Suspense, useLayoutEffect, useRef, useSyncExternalStore } from "react";
import { Building2, CircleUserRound, Languages, LogOut, Moon, RotateCcw, Sun } from "lucide-react";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { useGalleryTheme } from "@/theme";
import { Button } from "@/components/ui/button";
import { Toaster } from "@/components/ui/sonner";
import { Brand } from "../shell/navigation";
import { authRoutes, useIdentity, workspaceRoutes, type AuthRoute, type BoardFixture,
  type WorkspaceFixture, type WorkspaceRoute } from "./contract";
import { FirstBoard } from "./FirstBoard";

const Auth = lazy(() => import("../auth"));
const Onboarding = lazy(() => import("../onboarding"));
const Account = lazy(() => import("../account"));

export function RefreshNotice() {
  const { t } = useGallery();
  const modal = useRef<HTMLDialogElement>(null);
  useLayoutEffect(() => {
    const dialog = modal.current!;
    dialog.showModal();
    return () => dialog.close();
  }, []);
  return <dialog ref={modal} data-refresh-session aria-labelledby="refresh-status"
    onCancel={e => e.preventDefault()} className="m-auto rounded-xl border bg-card p-5 text-card-foreground shadow-lg backdrop:bg-black/20">
    <p role="status" id="refresh-status">{t("Đang làm mới phiên đăng nhập…", "Renewing your session…")}</p>
  </dialog>;
}

function observeConnection(update: () => void) {
  window.addEventListener("online", update);
  window.addEventListener("offline", update);
  return () => {
    window.removeEventListener("online", update);
    window.removeEventListener("offline", update);
  };
}

export function IdentityPage({ route, changeLang, workspace, board }: {
  route: AuthRoute | WorkspaceRoute | "account" | "first-board"; changeLang: () => void;
  workspace?: WorkspaceFixture; board?: BoardFixture;
}) {
  const online = useSyncExternalStore(observeConnection, () => navigator.onLine);
  const { t } = useGallery();
  const { toggle, theme } = useGalleryTheme();
  const { session, reset, go, signOut } = useIdentity();
  const main = useRef<HTMLElement>(null);
  const auth = authRoutes.find(r => r === route);
  const onboarding = workspaceRoutes.find(r => r === route);
  const active = session === "authenticated";
  const pending = <div className="p-8 text-center" role="status">{t("Đang tải…", "Loading…")}</div>;
  useLayoutEffect(() => {
    window.scrollTo({ top: 0, behavior: "instant" });
    main.current?.focus({ preventScroll: true });
  }, [route]);
  return <div data-identity={route} className="flex min-h-dvh flex-col bg-muted/40 text-foreground">
    <header className="border-b bg-background">
      <div className="mx-auto flex min-h-[61px] max-w-7xl items-center justify-between gap-1 px-3 sm:px-6">
        <Brand/>
        <div className="flex items-center sm:gap-1">
          <Button data-language variant="ghost" className="size-10" onClick={changeLang}
            aria-label={t("Đổi sang tiếng Anh", "Switch to Vietnamese")} title={t("English", "Tiếng Việt")}><Languages/></Button>
          <Button data-theme-toggle variant="ghost" className="size-10" onClick={toggle}
            aria-label={theme === "dark" ? t("Giao diện sáng","Light theme") : t("Giao diện tối","Dark theme")}>
            {theme === "dark" ? <Sun/> : <Moon/>}
          </Button>
          {active && <>
            {route === "account"
              ? <Button variant="ghost" className="size-10 sm:w-auto" onClick={() => go("workspaces")} aria-label={t("Không gian làm việc", "Workspaces")}>
                  <Building2/><span className="max-sm:hidden">{t("Không gian làm việc", "Workspaces")}</span></Button>
                : <Button data-identity-account variant="ghost" className="size-10 sm:w-auto" onClick={() => go("account")} aria-label={t("Tài khoản","Account")}>
                  <CircleUserRound/><span className="max-sm:hidden">{t("Tài khoản","Account")}</span></Button>}
            <Button data-logout variant="ghost" className="size-10 sm:w-auto" aria-label={t("Đăng xuất","Sign out")} onClick={() => signOut()}>
              <LogOut/><span className="max-sm:hidden">{t("Đăng xuất","Sign out")}</span></Button>
          </>}
        </div>
      </div>
    </header>
    <main tabIndex={-1} ref={main} className={"mx-auto w-full min-w-0 px-3 py-6 outline-none! sm:px-6 sm:py-10 " +
      (route === "login" || route === "register" ? "my-auto max-w-6xl" : auth ? "my-auto max-w-[31rem]" : onboarding ? "max-w-4xl" : "max-w-6xl")}>
      {!online && <p role="alert" className="mb-4 rounded-xl border bg-card p-4 text-sm">
        {t("Đã mất kết nối. Thử lại sau khi có mạng.", "You’re offline. Try again after reconnecting.")}
      </p>}
      <div inert={!online}>
        <Suspense fallback={pending}>
          {auth ? <Auth route={auth}/>
            : session === "pending" ? pending
            : onboarding ? <Onboarding route={onboarding}/>
            : route === "account" ? <Account/>
            : route === "first-board" && workspace && board ? <FirstBoard key={`${workspace.id}:${board.id}`} board={board} workspace={workspace}/>
            : pending}
        </Suspense>
      </div>
    </main>
    <DemoOnly><footer className="mt-auto flex flex-wrap items-center justify-center gap-x-2 px-3 pb-5 text-xs text-muted-foreground">
      <span>{t("Phiên mẫu · Dữ liệu giả lập", "Demo session · Sample data")}</span>
      <Button data-identity-reset variant="ghost" className="h-10 text-xs" onClick={reset}>
        <RotateCcw/>{t("Đặt lại demo", "Reset demo")}
      </Button>
    </footer></DemoOnly>
    <Toaster theme={theme} position="bottom-center" duration={2400} visibleToasts={1} closeButton/>
  </div>;
}
