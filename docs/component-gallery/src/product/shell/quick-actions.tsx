import { useEffect, useId, useRef, useState } from "react";
import {
  ArrowDown, ArrowRight, ArrowUp, AtSign, Bell, CircleAlert, Clock3, GitPullRequest,
  Inbox, Mail, MessageSquare, Search, UserPlus,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { Command, CommandEmpty, CommandGroup, CommandInput, CommandItem, CommandList } from "@/components/ui/command";
import { Dialog, DialogContent, DialogDescription, DialogTitle, DialogTrigger } from "@/components/ui/dialog";
import { Popover, PopoverContent, PopoverTrigger } from "@/components/ui/popover";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import { boardFor, scopes, workspaceFor, type Page, type ShellProps } from "../contract";
import { useIdentity } from "../identity/contract";
import { searchTasks } from "../workspace/search";
import { pages } from "./navigation";
import { pages as available } from "../routes";

const pageIds = (Object.keys(pages) as Page[]).filter(page => available.includes(page));
const shownOverlay = "dialog[open], [role=dialog], [role=menu], [role=listbox]";
/** The search endpoint rejects shorter queries. */
const minSearch = 3;
const editable = 'input, textarea, select, [role="textbox"], [role="searchbox"], [role="combobox"]';

function isEditing(target: EventTarget | null) {
  return target instanceof HTMLElement && (target.isContentEditable || Boolean(target.closest(editable)));
}

export function CommandSearch({ navigate, scope, openSearchTask, searchData }: Pick<ShellProps, "navigate" | "scope" | "openSearchTask" | "searchData">) {
  const { t, title } = useGallery();
  const { workspaces } = useIdentity();
  const { tasks, settings, scoped } = searchData;
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const origin = useRef<HTMLElement | null>(null);
  const pending = useRef<(() => void) | null>(null);
  const label = t("Tìm kiếm", "Search");
  const commandName = t("Bảng lệnh", "Command palette");
  const inputLabel = t("Tìm công việc hoặc màn hình", "Search tasks or pages");
  const shortcut = /Mac|iPhone|iPad/.test(navigator.platform) ? "⌘ K" : "Ctrl K";
  const [query, setQuery] = useState("");
  const [workspace, setWorkspace] = useState(() => workspaceFor(scope));
  const [result, setResult] = useState<{ workspace: string; query: string; items: ReturnType<typeof searchTasks> }>();
  const allowed = workspaces.find(item => item.id === workspace);
  const activeQuery = query.trim();
  const tooShort = activeQuery.length > 0 && activeQuery.length < minSearch;
  const visible = result?.workspace === workspace && result.query === activeQuery && !!allowed;
  const availableTasks = visible ? result.items : [];

  useEffect(() => {
    setWorkspace(workspaceFor(scope));
    setResult(undefined);
  }, [scope]);

  useEffect(() => {
    if (!open || !allowed) return;
    const request = window.setTimeout(() => {
      const items = tooShort ? [] : searchTasks(workspace === "studio" ? "studio" : "core", tasks, settings, activeQuery, scoped)
        .filter(item => allowed.boards.some(board => board.id === boardFor[item.scope]));
      setResult({ workspace, query: activeQuery, items });
    }, 180);
    return () => window.clearTimeout(request);
  }, [open, allowed, workspace, activeQuery, tooShort, tasks, settings, scoped]);

  useEffect(() => {
    const handleKey = (event: KeyboardEvent) => {
      if (
        event.defaultPrevented || event.repeat || event.isComposing || event.keyCode === 229 ||
        !(event.ctrlKey || event.metaKey) || event.altKey || event.shiftKey ||
        event.key.toLowerCase() !== "k" || isEditing(event.target) ||
        [...document.querySelectorAll(shownOverlay)].some((node) => node.getClientRects().length > 0)
      ) return;

      event.preventDefault();
      origin.current = document.activeElement instanceof HTMLElement && document.activeElement !== document.body
        ? document.activeElement
        : trigger.current;
      setOpen(true);
    };
    window.addEventListener("keydown", handleKey);
    return () => window.removeEventListener("keydown", handleKey);
  }, []);

  function run(action: () => void) {
    pending.current = action;
    setQuery("");
    setResult(undefined);
    setWorkspace(workspaceFor(scope));
    setOpen(false);
  }

  return (
    <Dialog open={open} onOpenChange={(next) => {
      if (next) origin.current = trigger.current;
      else { setQuery(""); setResult(undefined); setWorkspace(workspaceFor(scope)); }
      setOpen(next);
    }}>
      <DialogTrigger asChild>
        <Button
          ref={trigger}
          type="button"
          variant="ghost"
          aria-label={`${label} ${shortcut} · ${inputLabel}`}
          aria-keyshortcuts="Control+K Meta+K"
          title={inputLabel}
          data-command-trigger
          className="h-11 min-w-11 gap-2 px-2 text-muted-foreground hover:bg-muted hover:text-foreground motion-reduce:transition-none xl:h-9 xl:border-border xl:bg-background xl:px-2.5"
        >
          <Search aria-hidden="true" className="size-[18px]!" />
          <span className="hidden text-xs font-semibold xl:inline">{label}</span>{" "}
          <kbd className="ml-2 hidden rounded border bg-card px-1 py-0.5 font-sans text-[10px] leading-none xl:inline">{shortcut}</kbd>
        </Button>
      </DialogTrigger>
      <DialogContent
        showCloseButton={false}
        onOpenAutoFocus={event => {
          const input = event.currentTarget instanceof HTMLElement
            ? event.currentTarget.querySelector("input") : null;
          if (input) { event.preventDefault(); input.focus(); }
        }}
        className="gap-0 overflow-hidden rounded-2xl p-0 motion-reduce:animate-none sm:max-w-xl"
        onCloseAutoFocus={(event) => {
          event.preventDefault();
          const previous = origin.current;
          (previous?.isConnected ? previous : trigger.current)?.focus({ preventScroll: true });
          const action = pending.current;
          pending.current = null;
          action?.();
        }}
      >
        <DialogTitle className="sr-only">{commandName}</DialogTitle>
        <DialogDescription className="sr-only">{inputLabel}</DialogDescription>
        <Command label={commandName} className="min-w-0 p-2" shouldFilter={false}>
          <CommandInput aria-label={inputLabel} autoFocus value={query} onValueChange={setQuery} placeholder={`${inputLabel}…`} className="min-h-11" />
          <label className="flex flex-wrap items-center gap-2 p-2 text-sm">
            Workspace
            <select aria-label="Workspace" className="min-h-10 min-w-0 max-w-full rounded-lg border bg-background px-2" value={workspace}
              onChange={event => { setResult(undefined); setWorkspace(event.target.value); }}>
              {workspaces.filter(item => item.boards.some(board => board.sample)).map(item => <option key={item.id} value={item.id}>{item.name}</option>)}
            </select>
          </label>
          <CommandList className="mt-1 max-h-[min(52dvh,22rem)]">
            {(!visible && allowed) ? <p role="status" className="px-3 py-2 text-xs">{t("Đang tìm…", "Searching…")}</p>
              : tooShort ? <p role="status" data-search-hint className="px-3 py-2 text-xs text-muted-foreground">{t(`Nhập ít nhất ${minSearch} ký tự để tìm công việc.`, `Type at least ${minSearch} characters to search tasks.`)}</p>
              : <CommandEmpty>{t("Không tìm thấy kết quả.", "No matching results.")}</CommandEmpty>}
            {availableTasks.length > 0 && (
              <CommandGroup heading={t("Công việc", "Tasks")}>
                {availableTasks.map(({ task, scope: board }) => (
                  <CommandItem
                    key={task.id}
                    value={`${task.id} ${title(task)}`}
                    keywords={[task.title, task.en]}
                    onSelect={() => run(() => openSearchTask(task.id, board))}
                    className="min-h-11 cursor-pointer gap-3 data-selected:bg-accent! data-selected:text-accent-foreground!"
                  >
                    <span className="shrink-0 font-mono text-xs text-muted-foreground">{task.id}</span>
                    <span className="min-w-0 font-semibold break-words">{title(task)} · {scopes[board].board}</span>
                  </CommandItem>
                ))}
              </CommandGroup>
            )}
            <CommandGroup heading={t("Đi đến", "Go to")}>
              {pageIds.filter(page => [page, pages[page].en, pages[page].vi].some(value => value.toLowerCase().includes(activeQuery.toLowerCase()))).map((page) => {
                const { icon: Icon, vi, en } = pages[page];
                return (
                  <CommandItem
                    key={page}
                    value={page}
                    keywords={[vi, en]}
                    className="min-h-10 cursor-pointer gap-3 data-selected:bg-accent! data-selected:text-accent-foreground!"
                    onSelect={() => run(() => navigate(page))}
                  >
                    <Icon aria-hidden="true" /> {t(vi, en)}
                  </CommandItem>
                );
              })}
            </CommandGroup>
          </CommandList>
        </Command>
        <footer className="flex flex-wrap items-center justify-between gap-x-4 gap-y-1 border-t bg-background px-4 text-xs text-muted-foreground">
          <span className="flex items-center gap-1.5 py-2">
            <ArrowUp aria-hidden="true" className="size-3" />
            <ArrowDown aria-hidden="true" className="size-3" />
            {t("Di chuyển", "Navigate")}
          </span>
          <Button type="button" variant="ghost" className="min-h-11 gap-2 px-2 text-xs motion-reduce:transition-none" onClick={() => setOpen(false)}>
            {t("Đóng", "Close")} <kbd className="rounded border bg-card px-1.5 py-0.5 font-sans">Esc</kbd>
          </Button>
        </footer>
      </DialogContent>
    </Dialog>
  );
}

const noticeIcons = {
  ci: GitPullRequest, mention: AtSign, assignment: UserPlus, comment: MessageSquare,
  deadline: Clock3, pr: GitPullRequest, update: Mail,
};

export function NotificationBell({ navigate, openNotice }: Pick<ShellProps, "navigate" | "openNotice">) {
  const { t, notices } = useGallery();
  const [open, setOpen] = useState(false);
  const trigger = useRef<HTMLButtonElement>(null);
  const pending = useRef<(() => void) | null>(null);
  const titleId = useId();
  const unread = notices.filter((notice) => !notice.read).length;
  const unreadLabel = t(`${unread} chưa đọc`, `${unread} unread`);
  const badge = unread > 99 ? "99+" : unread;
  const title = t("Thông báo", "Notifications");
  const bellLabel = unread > 99 ? `${title} · ${unreadLabel} · ${badge}` : `${title} · ${unreadLabel}`;

  function visit(action: () => void) {
    pending.current = action;
    setOpen(false);
  }

  return (
    <Popover open={open} onOpenChange={setOpen}>
      <PopoverTrigger asChild>
        <Button
          ref={trigger}
          type="button"
          variant="ghost"
          size="icon"
          data-bell
          aria-label={bellLabel}
          title={`${title} · ${unreadLabel}`}
          className="relative size-11 text-muted-foreground hover:bg-muted hover:text-foreground motion-reduce:transition-none"
        >
          <Bell aria-hidden="true" className="size-[18px]!" />
          {unread > 0 && (
            <span aria-hidden="true" className="absolute top-0.5 right-0 inline-grid h-4 min-w-4 place-items-center rounded-full bg-primary px-1 text-[10px] leading-none font-extrabold text-primary-foreground tabular-nums ring-2 ring-card">
              {badge}
            </span>
          )}
        </Button>
      </PopoverTrigger>
      <PopoverContent
        align="end"
        collisionPadding={10}
        sideOffset={8}
        aria-labelledby={titleId}
        className="w-[min(23rem,calc(100vw-1.25rem))] max-h-(--radix-popover-content-available-height) gap-0 overflow-hidden rounded-xl border p-0 shadow-lg ring-0 motion-reduce:animate-none"
        onCloseAutoFocus={(event) => {
          const action = pending.current;
          if (action) {
            event.preventDefault();
            pending.current = null;
            trigger.current?.focus({ preventScroll: true });
            action();
          }
        }}
      >
        <div className="flex shrink-0 items-center justify-between gap-2 border-b px-4 py-3">
          <h2 id={titleId} className="text-base font-extrabold">{title}</h2>
          {unread > 0 && <span className="rounded-full bg-accent px-2 py-1 text-xs font-bold text-accent-foreground tabular-nums">{unreadLabel}</span>}
        </div>
        {notices.length > 0 ? (
          <ul className="min-h-0 divide-y overflow-y-auto overscroll-contain">
            {notices.slice(0, 5).map((notice) => {
              const Icon = notice.failure ? CircleAlert : noticeIcons[notice.kind];
              const caption = [notice.task, notice.time && (notice.yesterday ? t(`Hôm qua · ${notice.time}`, `Yesterday · ${notice.time}`) : notice.time)].filter(Boolean).join(" · ");
              return (
                <li key={notice.id}>
                  <button
                    type="button"
                    data-notice-id={notice.id}
                    onClick={() => visit(() => openNotice(notice))}
                    className="flex min-h-12 w-full items-start gap-3 px-4 py-2.5 text-left hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-ring"
                  >
                    <span className={cn("grid size-8 shrink-0 place-items-center rounded-lg bg-muted text-muted-foreground", notice.failure && "bg-destructive/10 text-destructive")}>
                      <Icon aria-hidden="true" className="size-4" />
                    </span>
                    <span className="min-w-0 flex-1">
                      <span className={cn("block text-sm break-words", notice.read ? "font-semibold" : "font-extrabold")}>{t(notice.vi, notice.en)}</span>
                      {caption && <span className="text-xs text-muted-foreground tabular-nums">{caption}</span>}
                    </span>
                    {!notice.read && <span className="mt-2 size-2 shrink-0 rounded-full bg-primary"><span className="sr-only">{t("Chưa đọc", "Unread")}</span></span>}
                  </button>
                </li>
              );
            })}
          </ul>
        ) : (
          <div className="grid min-h-0 justify-items-center gap-2 overflow-y-auto px-4 py-6 text-center text-muted-foreground">
            <Inbox aria-hidden="true" className="size-5" />
            <p>{t("Chưa có thông báo.", "No notifications yet.")}</p>
          </div>
        )}
        <div className="shrink-0 border-t p-1.5">
          <Button
            type="button"
            variant="ghost"
            data-open-inbox
            className="min-h-11 w-full justify-between px-3 font-bold text-primary motion-reduce:transition-none"
            onClick={() => visit(() => navigate("notifications"))}
          >
            {t("Mở hộp thông báo", "Open inbox")}
            <ArrowRight aria-hidden="true" />
          </Button>
        </div>
      </PopoverContent>
    </Popover>
  );
}
