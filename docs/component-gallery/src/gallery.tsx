import {seed, type Notice} from "./notices";
import { initialFailure } from "./sections/failure";
import { createContext, useContext, useRef, useState, type ReactNode } from "react";
import { toast } from "sonner";
import { initialTasks, type Column, type Task } from "./fixtures";

export type Screen =
  "dashboard" | "board" | "detail" | "backlog" | "calendar" | "triage" | "notifications" | "settings";
export type Language = "vi" | "en";
export type Translate = (vi: string, en: string) => string;
type ProductNavigation = {
  taskId?: string;
  navigate: (screen: Exclude<Screen, "detail">) => void;
  open: (id: string) => void;
};
function useSession(lang: Language, comparing: boolean, team: boolean, navigation?: ProductNavigation) {
  const [panel, setPanel] = useState<Screen>("board");
  const [tasks, setTasks] = useState<Task[]>(() => team
    ? initialTasks.map(task => task.id === "T-201" ? {...task, column: "review"} : task)
    : initialTasks);
  const [id, select] = useState("T-201");
  const [boardQuery, setBoardQuery] = useState("");
  const boardOrigin = useRef<string | null>(null);
  const [notices, setNotices] = useState(seed);
  const [failure, setFailure] = useState(() => initialFailure());
  const [settings, setSettings] = useState<Record<string, string>>({});
  const current = tasks.find((task) => task.id === (navigation?.taskId ?? id)) ?? tasks[0] ?? initialTasks[0];
  // A sample PR can be linked to more than one task. Each review belongs to its task.
  const reviewTask = settings["link:" + current.id] ? current : tasks.find((task) => task.id === "T-201") ?? current;
  const reviewKey = reviewTask.id + ":";
  const accepted = Object.keys(settings)
    .filter((key) => key.startsWith(reviewKey + "suggest") && settings[key] === "accept")
    .map((key) => key.slice((reviewKey + "suggest").length))
    .sort();
  const t: Translate = (vi, en) => (lang === "vi" ? vi : en);
  const status = (column: Column) =>
    ({
      backlog: t("Chờ làm", "Backlog"),
      progress: t("Đang làm", "In progress"),
      review: t("Đang duyệt", "In review"),
      done: t("Hoàn tất", "Done"),
    })[column];
  const date = (iso: string | null) =>
    iso
      ? new Intl.DateTimeFormat(lang === "vi" ? "vi-VN" : "en-GB", {
          day: "numeric",
          month: "short",
          year: "numeric",
          timeZone: "Asia/Ho_Chi_Minh",
        }).format(new Date(iso + "T00:00:00+07:00"))
      : t("Chưa đặt", "No date");
  function update(id: string, patch: Partial<Task>) {
    setTasks((list) => list.map((task) => (task.id === id ? { ...task, ...patch, id } : task)));
  }
  function notify(vi: string, en: string, failure = false, kind: Notice["kind"] = "update", task?: string) {
    toast(t(vi, en));
    const target = task ?? en.match(/T-\d+/)?.[0];
    if (navigation && ((target && settings["mute:" + target] === "yes")
      || (failure && kind === "ci" && settings["pref:ciApp"] === "no"))) return;
    setNotices((list) => [
      { vi, en, failure, kind, task:target, read: false, id: Math.max(0, ...list.map((n) => n.id)) + 1 },
      ...list,
    ]);
  }
  function go(screen: Screen) {
    if (navigation) return screen === "detail" ? navigation.open(current.id) : navigation.navigate(screen);
    if (team) return setPanel(screen);
    if (!comparing)
      location.hash = (location.hash.startsWith("#flow/") && screen !== "dashboard" ? "flow/" : "") + screen;
  }
  function openTask(id: string) {
    if (navigation) return navigation.open(id);
    select(id);
    go("detail");
  }
  return {
    lang,
    t,
    tasks,
    setTasks,
    update,
    current,
    select,
    openTask,
    go,
    status,
    date,
    notices,
    setNotices,
    notify,
    title: (task: Task) => t(task.title, task.en),
    accepted,
    reviewTask,
    reviewKey,
    boardQuery,
    setBoardQuery,
    boardOrigin,
    settings,
    failure, setFailure,
    setSettings,
    comparing, team, panel, product: !!navigation,
  };
}
const Gallery = createContext<ReturnType<typeof useSession> | null>(null);
export function useGallery() {
  const value = useContext(Gallery);
  if (!value) throw new Error("Missing gallery provider");
  return value;
}
export function GalleryProvider({
  lang,
  children,
  comparing = false,
  team = false,
  navigation,
}: {
  lang: Language;
  children: ReactNode;
  comparing?: boolean;
  team?: boolean;
  navigation?: ProductNavigation;
}) {
  const value = useSession(lang, comparing, team, navigation);
  return <Gallery.Provider value={value}>{children}</Gallery.Provider>;
}

// Empty boards have no members, tasks, events or settings from the primary board.
// They expose only the shell and an empty state, never a task workflow.
export function ShellScope({ empty, children }: { empty: boolean; children: ReactNode }) {
  const session = useGallery();
  return <Gallery.Provider value={!empty ? session : { ...session, tasks: [], notices: [], settings: {}, boardQuery: "",
    failure: initialFailure("none"), accepted: [] }}>{children}</Gallery.Provider>;
}

export function BoardSession({ value, children }: { value: ReturnType<typeof useGallery>; children: ReactNode }) {
  return <Gallery.Provider value={value}>{children}</Gallery.Provider>;
}

// Share tasks, settings and notices with the board, but keep modal navigation local.
export function DashboardPanelScope({ children }: { children: ReactNode }) {
  const session = useGallery();
  const [panel, setPanel] = useState<Screen>("board");
  function go(screen: Screen) {
    if (["board", "detail", "triage", "notifications"].includes(screen)) setPanel(screen);
    else session.go(screen);
  }
  function openTask(id: string) {
    session.select(id);
    go("detail");
  }
  return <Gallery.Provider value={{...session, team: true, panel, openTask, go}}>{children}</Gallery.Provider>;
}
