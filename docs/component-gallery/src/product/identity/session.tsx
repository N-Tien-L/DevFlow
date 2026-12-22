import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from "react";
import { toast } from "sonner";
import { parseRoute, path, replaceRoute } from "../routes";
import { authRoutes, IdentityContext, workspaceRoutes, type BoardFixture, type Destination,
  type Identity, type Session, type WorkspaceFixture } from "./contract";
import { IdentityPage, RefreshNotice } from "./views";

const identityRoutes = [...authRoutes, ...workspaceRoutes, "account", "first-board"] as const;
const expiredKey = "devflow.demo.signed-out";
const defaultCodes = () => ["DF-DEMO-01", "DF-DEMO-02", "DF-DEMO-03"];
function samples(): WorkspaceFixture[] {
  return [
    { id: "devflow", name: "DevFlow", boards: [
      { id: "platform", name: "Platform", sample: "core", columns: [] },
      { id: "mobile", name: "Mobile", sample: "mobile", columns: [] },
    ] },
    { id: "studio", name: "Studio", boards: [
      { id: "design", name: "Design", sample: "studio", columns: [] },
    ] },
  ];
}

function destination(route: Destination) {
  return "#product/" + route;
}
function visit(hash: string, replace = false) {
  if (replace) replaceRoute(hash);
  else if (location.hash !== hash) {
    history.pushState(null, "", hash);
    window.dispatchEvent(new Event("hashchange"));
  }
}
function isAuth(key: string) {
  return authRoutes.some(r => r === key);
}

// Return targets are rebuilt from known segments. Never keep raw fragments or callback payloads.
function safeTarget(hash: string) {
  if (identityRoutes.some(r => !isAuth(r) && destination(r) === hash)) return hash;
  const route = parseRoute(hash);
  if (route.invalid) return null;
  const canonical = path(route.page, route.scope) + (route.pr ? "/" + route.pr : "")
    + (route.taskId ? "/task/" + route.taskId : "");
  return canonical === hash ? canonical : null;
}

export function IdentityProvider({ hash, changeLang, resetGallery, frame, children }: {
  hash: string; changeLang: () => void; resetGallery: () => void; frame: (content: ReactNode) => ReactNode; children: ReactNode;
}) {
  const clean = hash.slice(1).split(/[?#]/, 1)[0];
  const route = identityRoutes.find(r => "product/" + r === clean);
  const auth = !!route && isAuth(route);
  const invite = route === "invitations/accept";
  const [session, setSession] = useState<Session>(() => auth || sessionStorage.getItem(expiredKey) ? "guest" : "authenticated");
  const [user, setUser] = useState<Identity["user"]>("demo");
  const [workspaces, setWorkspaces] = useState<WorkspaceFixture[]>(samples);
  const [selectedId, selectWorkspace] = useState("devflow");
  const [boardId, selectBoard] = useState("");
  const [mfa, setMfa] = useState(false);
  const [codes, setCodes] = useState(defaultCodes);
  const [accountData, setAccountData] = useState<Record<string, unknown>>({});
  const demo = useRef({ workspaces, selectedId, boardId, accountData, mfa, codes });
  const target = useRef<string | null>(null);
  const pending = useRef<number | undefined>(undefined);
  const [refreshing, setRefreshing] = useState(false);
  const expiry = useRef<number | undefined>(undefined);
  function clearTimers() {
    window.clearTimeout(pending.current);
    window.clearTimeout(expiry.current);
  }
  const active = session === "authenticated";
  const blocked = !active && !auth && !invite;
  const noSampleAccess = !route && !workspaces.some(w => w.boards.some(b => b.sample));
  const workspace = workspaces.find(w => w.id === selectedId);
  const board = workspace?.boards.find(b => b.id === boardId && !b.sample);

  // Several workspace and board choices share one mock URL. Store only IDs
  // on each history entry, never credentials, tasks or invitation payloads.
  useLayoutEffect(() => {
    function restore(event: PopStateEvent) {
      if (!active || (location.hash !== destination("boards") && location.hash !== destination("first-board"))) return;
      const saved = event.state?.boardSelection;
      const space = workspaces.find(item => item.id === saved?.workspaceId);
      if (space) selectWorkspace(space.id);
      if (location.hash === destination("first-board")) {
        const previous = space?.boards.find(item => !item.sample && item.id === saved?.boardId);
        selectBoard(previous?.id ?? "");
      }
    }
    window.addEventListener("popstate", restore);
    return () => window.removeEventListener("popstate", restore);
  }, [active, workspaces]);

  useLayoutEffect(() => {
    if (hash !== location.hash || !active || !workspace) return;
    if (route !== "boards" && !(route === "first-board" && board)) return;
    const boardSelection = { workspaceId: workspace.id, boardId: route === "first-board" ? board?.id : undefined };
    history.replaceState({ boardSelection }, "", hash);
  }, [hash, active, route, workspace?.id, board?.id]);

  function go(next: Destination, replace = false) {
    visit(destination(next), replace);
  }
  useLayoutEffect(() => {
    if (hash !== location.hash) return;
    if (route && (location.search || hash !== destination(route))) {
      history.replaceState(null, "", location.pathname + destination(route));
      window.dispatchEvent(new Event("hashchange"));
    }
    if (blocked) {
      target.current = safeTarget(hash);
      go("login", true);
    } else if (active && auth) {
      go("workspaces", true);
    } else if (active && route === "first-board" && !board) {
      go("boards", true);
    } else if (active && noSampleAccess) {
      go("workspaces", true);
    }
  }, [blocked, hash, active, auth, route, board, noSampleAccess]);
  useEffect(() => clearTimers, []);
  // Only the lock survives reload. Identities, workspaces and credentials never enter storage.
  useLayoutEffect(() => {
    if (!active || user === "new") sessionStorage.setItem(expiredKey, "1");
    else sessionStorage.removeItem(expiredKey);
  }, [active, user]);

  function signOut(expired = false) {
    clearTimers();
    setRefreshing(false);
    target.current = expired ? safeTarget(location.hash) : null;
    setSession(expired ? "expired" : "guest");
    if (!expired) resetGallery();
    go("login", true);
  }
  function signIn() {
    window.clearTimeout(pending.current);
    setSession("pending");
    pending.current = window.setTimeout(() => {
      if (!navigator.onLine) {
        setSession("guest");
        go("login", true);
        return;
      }
      const next = target.current;
      target.current = null;
      setSession("authenticated");
      visit(next ?? destination("workspaces"), true);
    }, 280);
  }
  function startRegistration() {
    target.current = null;
    clearTimers();
    setRefreshing(false);
    if (active) resetGallery();
    setSession("guest");
    go("register");
  }
  // Merely visiting registration must not replace an existing identity or its second factor.
  function completeRegistration() {
    target.current = null;
    if (user === "demo") demo.current = { workspaces, selectedId, boardId, accountData, mfa, codes };
    setAccountData({});
    setUser("new");
    setWorkspaces([]);
    selectWorkspace("");
    selectBoard("");
    setMfa(false);
    setCodes(defaultCodes());
  }
  function reset() {
    clearTimers();
    setRefreshing(false);
    target.current = null;
    setAccountData({});
    setSession("authenticated");
    setUser("demo");
    setMfa(false);
    setCodes(defaultCodes());
    selectWorkspace("devflow");
    selectBoard("");
    setWorkspaces(samples());
    resetGallery();
    go("dashboard", true);
  }
  const value: Identity = {
    session, user, signIn, signOut, go, reset, startRegistration,
    codes, setCodes, mfa, setMfa, selectedId, selectWorkspace, workspaces, setWorkspaces,
    accountData, setAccountData,
    completeRegistration,
    scheduleRefresh(renew) {
      window.clearTimeout(expiry.current);
      expiry.current = window.setTimeout(() => {
        setRefreshing(true);
        expiry.current = window.setTimeout(() => {
          if (!renew || !navigator.onLine) signOut(true);
          else setRefreshing(false);
        }, 1000);
      }, renew ? 3000 : 7000);
    },
    loginForInvite() {
      clearTimers();
      setRefreshing(false);
      if (user === "new") {
        const saved = demo.current;
        setUser("demo");
        setWorkspaces(saved.workspaces.length ? saved.workspaces : samples());
        selectWorkspace(saved.selectedId || "devflow");
        selectBoard(saved.boardId);
        setAccountData(saved.accountData);
        setMfa(saved.mfa);
        setCodes(saved.codes);
      }
      target.current = destination("invitations/accept");
      setSession("guest");
      resetGallery();
      go("login");
    },
    openBoard(space: WorkspaceFixture, next: BoardFixture) {
      selectWorkspace(space.id);
      selectBoard(next.id);
      toast.dismiss();
      if (next.sample) visit(path("board", next.sample));
      else go("first-board");
    },
  };
  return <IdentityContext.Provider value={value}>
    {frame(<>
      {refreshing && <RefreshNotice/>}
      {blocked || (active && (auth || noSampleAccess)) ? null : route
        ? <IdentityPage route={route} changeLang={changeLang} board={board} workspace={workspace}/>
        : children}
    </>)}
  </IdentityContext.Provider>;
}
