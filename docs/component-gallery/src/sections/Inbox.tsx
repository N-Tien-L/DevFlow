import { useEffect, useRef, useState } from "react";
import {
  AtSign,
  CheckCheck,
  CircleAlert,
  Clock3,
  GitPullRequest,
  Inbox as Tray,
  Mail,
  MessageSquare,
  RefreshCcw,
  Search,
  Sparkles,
  UserPlus,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import type { Notice, Kind } from "@/notices";
import {
  appendInboxPage,
  createIdempotencyGuard,
  resolveNoticeLink,
  SECOND_PAGE_FIXTURES,
  type InboxNoticeItem,
} from "@/product/notifications-settings/model";
import { NotificationMuteMenu } from "@/product/notifications-settings/NotificationMuteMenu";
import { failureLabel } from "./failure";
import { teamMembers } from "./shared";

const icons = {
  ci: CircleAlert,
  mention: AtSign,
  pr: GitPullRequest,
  assignment: UserPlus,
  comment: MessageSquare,
  deadline: Clock3,
  update: Mail,
};

type Filter = "all" | "unread" | "mention" | "ci";

function noticeEventId(n: Notice): string {
  return `evt-${n.id}`;
}

function noticeWorkspaceId(n: Notice): string {
  return n.task === "T-301" ? "studio" : "devflow";
}

function toModelType(kind: Kind): InboxNoticeItem["type"] {
  switch (kind) {
    case "ci": return "CI_FAILURE";
    case "mention": return "MENTION";
    case "pr": return "PR_OPENED";
    case "assignment": return "ASSIGNMENT";
    case "deadline": return "DEADLINE_RISK";
    case "comment": return "COMMENT";
    default: return "UPDATE";
  }
}

export function Inbox() {
  const {
    notices,
    setNotices,
    lang,
    t,
    settings,
    setSettings,
    go,
    select,
    openTask,
    tasks,
    title,
    date,
    status,
    failure,
    product,
  } = useGallery();
  const [filter, setFilter] = useState<Filter>("all");
  const [query, setQuery] = useState("");
  const [picked, pick] = useState<number>();
  const [sync, setSync] = useState<"idle" | "busy" | "error" | "done">("idle");
  const [feedback, setFeedback] = useState("");
  const [hasNextPage, setHasNextPage] = useState(true);
  const [localUnreadIds, setLocalUnreadIds] = useState<number[]>([]);
  const [failedMarkId, setFailedMarkId] = useState<number | null>(null);
  const [simulateMarkFail, setSimulateMarkFail] = useState(false);
  const [dedupeCount, setDedupeCount] = useState(0);
  const [seenEventIds, setSeenEventIds] = useState<string[]>(() =>
    notices.map((n) => noticeEventId(n)),
  );
  const idempotency = useRef(createIdempotencyGuard());
  const markErrorRef = useRef<HTMLDivElement>(null);

  const syncing = sync === "busy";
  const disconnect = product && settings.syncError === "yes";
  const currentWorkspaceId = "devflow";
  const availableTaskIds = new Set(tasks.map((item) => item.id));

  useEffect(() => {
    if (!syncing) return;
    const timer = setTimeout(() => setSync("done"), 450);
    return () => clearTimeout(timer);
  }, [syncing]);

  useEffect(() => {
    if (!disconnect) return;
    setSync("error");
    setSettings((previous) => {
      const next = { ...previous };
      delete next.syncError;
      return next;
    });
  }, [disconnect, setSettings]);

  // Authoritative unread count comes strictly from server/fixture `read === false`
  // Local unread preview overrides (GAP-048) never alter authoritative unread count.
  const authoritativeUnread = notices.filter((n) => !n.read).length;
  const localUnreadCount = localUnreadIds.filter((id) =>
    notices.some((n) => n.id === id && n.read),
  ).length;

  const labels: Record<Kind, string> = {
    ci: "CI",
    pr: "Pull request",
    mention: t("Nhắc tên", "Mention"),
    assignment: t("Giao việc", "Assignment"),
    comment: t("Bình luận", "Comment"),
    deadline: t("Hạn chót", "Deadline"),
    update: t("Cập nhật", "Update"),
  };

  const filters: [Filter, string][] = [
    ["all", t("Tất cả", "All")],
    ["unread", t("Chưa đọc", "Unread") + " · " + authoritativeUnread],
    ["mention", t("Nhắc đến tôi", "Mentions")],
    ["ci", "CI / PR"],
  ];

  const taskFor = (n: Notice) => tasks.find((item) => item.id === n.task);
  const body = (n: Notice) => n.body?.[lang === "vi" ? 0 : 1];

  const matches = notices.filter((n) => {
    const task = taskFor(n);
    const isEffectivelyUnread = !n.read || localUnreadIds.includes(n.id);
    return (
      (filter === "all" ||
        (filter === "unread"
          ? isEffectivelyUnread
          : filter === "ci"
            ? ["pr", "ci"].includes(n.kind)
            : n.kind === "mention")) &&
      [n[lang], body(n), n.task, task && title(task), labels[n.kind]]
        .join(" ")
        .toLowerCase()
        .includes(query.trim().toLowerCase())
    );
  });

  const active = matches.find((n) => n.id === picked) ?? matches[0];

  function commitMarkRead(id: number, forceRetry = false) {
    const opKey = `mark-read:${id}:${forceRetry ? "retry" : "init"}`;
    if (!idempotency.current.tryAcquire(opKey)) return;
    if (simulateMarkFail && !forceRetry) {
      idempotency.current.fail(opKey);
      setFailedMarkId(id);
      setSimulateMarkFail(false);
      setFeedback(t("Chưa đánh dấu được. Hãy thử lại.", "Could not mark it as read. Try again."));
      requestAnimationFrame(() => markErrorRef.current?.focus());
      return;
    }
    idempotency.current.complete(opKey);
    setFailedMarkId(null);
    setLocalUnreadIds((prev) => prev.filter((item) => item !== id));
    setNotices((list) => list.map((n) => (n.id === id ? { ...n, read: true } : n)));
    setFeedback(t("Đã đánh dấu đã đọc.", "Marked read."));
  }

  function toggleLocalUnread(id: number) {
    setLocalUnreadIds((prev) =>
      prev.includes(id) ? prev.filter((item) => item !== id) : [...prev, id],
    );
    setFeedback(
      t(
        "Chỉ đánh dấu trên thiết bị này. Số chưa đọc không đổi.",
        "Marked on this device only. The unread count stays the same.",
      ),
    );
  }

  function show(n: Notice, compact: boolean) {
    if (!product && n.kind === "update" && n.task && taskFor(n)) {
      commitMarkRead(n.id);
      openTask(n.task);
      return;
    }
    pick(compact && picked === n.id ? undefined : n.id);
    if (filter !== "unread" && !n.read) commitMarkRead(n.id);
  }

  function simulate() {
    const item = notices.find((n) => n.id === 7) ?? notices[0];
    if (!item) return;
    if (settings["pref:mentionApp"] === "no") {
      setFeedback(t("Bạn đã tắt lượt nhắc trong cài đặt cá nhân.", "Mentions are disabled in your settings."));
      return;
    }
    if (settings["mute:T-204"] || settings["mute:devflow:BOARD:platform"]) {
      setFeedback(t("Thông báo cho T-204 hoặc board đang tắt. Sự kiện mới bị bỏ qua.", "T-204 or its board is muted. New event suppressed."));
      return;
    }
    const nextEventId = `evt-mention-${notices.length + 1}`;
    if (seenEventIds.includes(nextEventId)) {
      setDedupeCount((c) => c + 1);
      return;
    }
    const next: Notice = {
      ...item,
      id: Math.max(...notices.map((n) => n.id)) + 1,
      read: false,
      time: undefined,
      vi: "Xuan Le nhắc bạn kiểm tra phím tắt",
      en: "Xuan Le asked you to check shortcuts",
      body: [
        "@Tien Lam Mình vừa cập nhật PR #138. Bạn thử lại Ctrl K và Esc trong ô bình luận nhé.",
        "@Tien Lam I updated PR #138. Please try Ctrl K and Esc in the comment editor.",
      ],
    };
    setSeenEventIds((prev) => [...prev, nextEventId]);
    setNotices((list) => [next, ...list]);
    setFeedback(t("Đã nhận lượt nhắc mới · T-204", "New mention received · T-204"));
    if (active) pick(active.id);
  }

  function simulateReconnectReplay() {
    const existing = notices[0];
    if (!existing) return;
    setSync("busy");
    setDedupeCount((c) => c + 1);
    setFeedback(
      t(
        `Kết nối lại: đã bỏ qua sự kiện trùng (${noticeEventId(existing)}).`,
        `Reconnected: deduplicated replay (${noticeEventId(existing)}).`,
      ),
    );
  }

  function loadMore() {
    if (!hasNextPage) return;
    const baseState = {
      workspaceId: currentWorkspaceId,
      items: notices.map((n) => ({
        id: String(n.id),
        eventId: noticeEventId(n),
        workspaceId: noticeWorkspaceId(n),
        type: toModelType(n.kind),
        titleVi: n.vi,
        titleEn: n.en,
        referenceId: n.task ?? null,
        isRead: n.read,
        createdAt: "2026-12-16T00:00:00Z",
        readAt: n.read ? "2026-12-16T01:00:00Z" : null,
      })),
      page: 0,
      size: notices.length,
      hasNext: true,
      authoritativeUnreadCount: authoritativeUnread,
      loadingMore: false,
      syncing: false,
      syncError: null,
      pendingMarkIds: [],
      failedMarkIds: [],
      markError: null,
      lastDedupeCount: dedupeCount,
    };
    const merged = appendInboxPage(
      baseState,
      SECOND_PAGE_FIXTURES,
      false,
      authoritativeUnread + SECOND_PAGE_FIXTURES.filter((i) => !i.isRead).length,
    );
    const addedNotices: Notice[] = merged.items
      .slice(notices.length)
      .map((item, idx) => ({
        id: 100 + idx,
        kind: item.type === "MENTION" ? "mention" : "comment",
        task: item.referenceId ?? undefined,
        actor: item.actor,
        read: item.isRead,
        yesterday: item.yesterday,
        time: item.timeLabel,
        vi: item.titleVi,
        en: item.titleEn,
        body: item.bodyVi && item.bodyEn ? [item.bodyVi, item.bodyEn] : undefined,
      }));
    setNotices((prev) => [...prev, ...addedNotices]);
    setSeenEventIds((prev) => [...new Set([...prev, ...SECOND_PAGE_FIXTURES.map((i) => i.eventId)])]);
    setDedupeCount(merged.lastDedupeCount);
    setHasNextPage(false);
    setFeedback(
      t(
        `Đã tải thêm ${addedNotices.length} thông báo cũ hơn.`,
        `Loaded ${addedNotices.length} older notifications.`,
      ),
    );
  }

  function preview(n: Notice) {
    const task = taskFor(n);
    const linkState = resolveNoticeLink(
      {
        referenceId: n.task ?? null,
        workspaceId: noticeWorkspaceId(n),
        archived: n.archived,
      },
      currentWorkspaceId,
      availableTaskIds,
    );
    const incident = n.kind === "ci" && (!product || task?.id === "T-201");
    const isLocalUnread = n.read && localUnreadIds.includes(n.id);
    const owner = teamMembers.find((m) => m.initials === task?.owner);

    return (
      <div className="grid min-w-0 gap-4 p-4 text-sm @min-[52rem]:p-5">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <span className="font-bold text-primary">
            {labels[n.kind]} · {n.actor ?? "DevFlow"}
          </span>
          <span className="text-xs text-muted-foreground">
            {n.yesterday ? "15/12" : "16/12"} · {n.time ?? t("Vừa xong", "Just now")}
          </span>
        </div>
        <h3 className="text-lg font-bold wrap-anywhere">
          {linkState === "ARCHIVED" ? t("Liên kết cũ", "Old link") : n[lang]}
        </h3>

        {linkState === "ARCHIVED" ? (
          <p role="alert" className="rounded-lg bg-muted p-3 text-(--warning)">
            {t("Bản T-208 trong liên kết này đã được lưu trữ.", "This linked snapshot of T-208 was archived.")}
          </p>
        ) : linkState === "CROSS_WORKSPACE" ? (
          <p role="alert" data-cross-workspace-fallback className="rounded-lg border border-dashed bg-muted p-3 text-xs text-muted-foreground">
            {t(
              `Liên kết (${n.task}) thuộc workspace khác (${noticeWorkspaceId(n)}). Đã chặn điều hướng trực tiếp để tránh sai phạm vi.`,
              `Link (${n.task}) belongs to another workspace (${noticeWorkspaceId(n)}). Direct navigation blocked to preserve scope.`,
            )}
          </p>
        ) : (
          <>
            {body(n) && <p className="leading-relaxed">{body(n)}</p>}
            {n.failure && incident && (
              <div className="rounded-lg bg-[#202022] p-3 font-mono text-xs leading-6 text-stone-100">
                board-sync.test.ts:84<br />Expected: progress<br />
                <span className="text-rose-300">Received: backlog</span>
              </div>
            )}
            {task && (
              <div className="grid gap-2 rounded-xl border bg-muted/40 p-4">
                <span className="text-xs text-muted-foreground">
                  {task.id} · {status(task.column)}
                </span>
                <strong>{title(task)}</strong>
                <span className="text-xs text-muted-foreground">
                  {owner?.name} · {t("Hạn", "Due")} {date(task.due)}
                </span>
                {incident && (
                  <span className="border-t pt-2">
                    {failureLabel(failure, t)} ·{" "}
                    {teamMembers.find((m) => m.initials === failure.owner)?.name ?? t("Hàng đợi", "Queue")}
                  </span>
                )}
              </div>
            )}
            {linkState === "MISSING" && n.task && (
              <p role="status" className="text-muted-foreground">
                {t("Công việc trong liên kết này không còn khả dụng.", "The linked task is no longer available.")}
              </p>
            )}
            <div className="flex flex-wrap gap-2">
              {incident && task && (
                <Button
                  onClick={() => {
                    commitMarkRead(n.id);
                    select(task.id);
                    go("triage");
                  }}
                >
                  <Sparkles />
                  {t("Mở phân tích AI", "Open AI triage")}
                </Button>
              )}
              {task ? (
                <Button
                  variant={n.kind === "ci" ? "outline" : "default"}
                  onClick={() => {
                    commitMarkRead(n.id);
                    openTask(task.id);
                  }}
                >
                  {t("Xem công việc", "View task")}
                </Button>
              ) : (
                linkState === "MISSING" && (
                  <Button
                    variant="outline"
                    onClick={() => {
                      commitMarkRead(n.id);
                      go("settings");
                    }}
                  >
                    {t("Mở cài đặt", "Open settings")}
                  </Button>
                )
              )}
            </div>
          </>
        )}

        <div className="flex flex-wrap items-center gap-2 border-t pt-2">
          {!n.read ? (
            <Button variant="ghost" data-mark-read onClick={() => commitMarkRead(n.id)}>
              <Mail />
              {t("Đánh dấu đã đọc", "Mark read")}
            </Button>
          ) : (
            <Button
              variant="ghost"
              data-mark-local-unread
              onClick={() => toggleLocalUnread(n.id)}
            >
              <Mail />
              {isLocalUnread
                ? t("Bỏ đánh dấu chưa đọc", "Clear unread mark")
                : t("Đánh dấu chưa đọc trên máy này", "Mark unread on this device")}
            </Button>
          )}
          {n.read && (
            <span className="rounded bg-muted px-2 py-0.5 text-[11px] font-medium text-muted-foreground">
              {t("Chỉ trên thiết bị này", "This device only")}
            </span>
          )}
          {task && linkState === "OK" && (
            <NotificationMuteMenu
              workspaceId={currentWorkspaceId}
              boardId="platform"
              taskId={task.id}
              scope="TASK"
              compact
            />
          )}
        </div>
      </div>
    );
  }

  return (
    <section data-inbox className="@container mx-auto max-w-6xl space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-2xl font-bold">{t("Trung tâm thông báo", "Notification center")}</h2>
          <p className="mt-1 flex flex-wrap items-center gap-2 text-sm text-muted-foreground">
            <span>DevFlow · Sprint 14 ·</span>
            <span data-unread-authoritative className="font-semibold text-foreground">
              {authoritativeUnread} {t("chưa đọc", "unread")}
            </span>
            {localUnreadCount > 0 && (
              <span data-unread-local className="rounded bg-muted px-1.5 py-0.5 text-xs">
                +{localUnreadCount} {t("trên máy này", "on this device")}
              </span>
            )}
            {dedupeCount > 0 && (
              <span data-dedupe-count className="rounded bg-muted px-1.5 py-0.5 text-xs">
                {t(`Đã loại ${dedupeCount} trùng`, `${dedupeCount} deduplicated`)}
              </span>
            )}
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          <NotificationMuteMenu
            workspaceId={currentWorkspaceId}
            boardId="platform"
            scope="BOARD"
            compact
          />
          <Button
            variant="outline"
            disabled={!authoritativeUnread}
            onClick={() => {
              setLocalUnreadIds([]);
              setFailedMarkId(null);
              setNotices((list) => list.map((n) => ({ ...n, read: true })));
            }}
          >
            <CheckCheck />
            {t("Đọc tất cả", "Mark all read")}
          </Button>
          <Button variant="outline" disabled={syncing} onClick={() => setSync("busy")}>
            <RefreshCcw className={syncing ? "motion-safe:animate-spin" : ""} />
            {syncing ? t("Đang đồng bộ…", "Syncing…") : t("Đồng bộ lại", "Resync")}
          </Button>
        </div>
      </div>

      {sync === "error" && (
        <div role="alert" className="flex flex-wrap items-center gap-3 rounded-lg bg-muted p-3 text-sm">
          {t(
            "Mất kết nối. Bạn vẫn có thể đọc các thông báo đã tải.",
            "Disconnected. Loaded notifications remain available.",
          )}
          <Button variant="outline" onClick={() => setSync("busy")}>
            {t("Thử lại", "Retry")}
          </Button>
        </div>
      )}

      {failedMarkId !== null && (
        <div
          ref={markErrorRef}
          tabIndex={-1}
          role="alert"
          data-mark-error
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/5 p-3 text-sm text-destructive outline-none focus-visible:ring-2 focus-visible:ring-destructive"
        >
          <span>
            {t(
              `Không thể đánh dấu đã đọc thông báo #${failedMarkId} (HTTP 503). Số chưa đọc giữ nguyên.`,
              `Could not mark notification #${failedMarkId} read (HTTP 503). Unread count unchanged.`,
            )}
          </span>
          <Button
            size="sm"
            variant="outline"
            data-mark-retry
            onClick={() => commitMarkRead(failedMarkId, true)}
          >
            {t("Thử lại", "Retry")}
          </Button>
        </div>
      )}

      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap gap-1">
          {filters.map(([key, text]) => (
            <button
              key={key}
              aria-pressed={filter === key}
              onClick={() => {
                setFilter(key);
                pick(undefined);
              }}
              className={cn(
                "min-h-10 rounded-lg px-3 text-sm font-semibold hover:bg-muted",
                filter === key && "bg-accent text-accent-foreground hover:bg-accent",
              )}
            >
              {text}
            </button>
          ))}
        </div>
        <label className="flex min-h-10 min-w-0 items-center gap-2 rounded-lg border bg-card px-3 max-sm:w-full">
          <Search size={16} />
          <input
            type="search"
            aria-label={t("Tìm thông báo", "Search notifications")}
            placeholder={t("Tìm người, task, PR…", "Search people, tasks, PRs…")}
            value={query}
            onChange={(e) => {
              setQuery(e.target.value);
              pick(undefined);
            }}
            className="min-w-0 flex-1 bg-transparent py-2 text-sm"
          />
        </label>
      </div>

      {!matches.length ? (
        <div className="grid justify-items-center gap-3 rounded-xl border bg-card py-14">
          <Tray className="text-muted-foreground" />
          <h3 className="font-bold">
            {filter === "unread" && !query
              ? t("Bạn đã đọc hết thông báo", "You're all caught up")
              : t("Không có thông báo phù hợp", "No matching notifications")}
          </h3>
          <Button
            variant="outline"
            onClick={() => {
              setQuery("");
              setFilter("all");
            }}
          >
            {t("Xem tất cả", "Show all")}
          </Button>
        </div>
      ) : (
        <div className="grid items-start gap-4 @min-[52rem]:grid-cols-[1.1fr_1fr]">
          <div className="min-w-0 overflow-hidden rounded-xl border bg-card">
            {[false, true].map((old) => {
              const rows = matches.filter((n) => !!n.yesterday === old);
              return (
                !!rows.length && (
                  <div key={String(old)}>
                    <h3 className="border-b bg-muted/60 px-4 py-2 text-xs font-bold">
                      {old ? t("Hôm qua", "Yesterday") : t("Hôm nay", "Today")} · {rows.length}
                    </h3>
                    <ul className="divide-y">
                      {rows.map((n) => {
                        const Icon = n.failure ? CircleAlert : icons[n.kind];
                        const task = taskFor(n);
                        const isLocalUnread = n.read && localUnreadIds.includes(n.id);
                        return (
                          <li key={n.id}>
                            <button
                              aria-current={n.id === picked ? "true" : undefined}
                              onClick={(event) =>
                                show(
                                  n,
                                  !event.currentTarget.closest("[data-inbox]")?.querySelector("aside")
                                    ?.clientWidth,
                                )
                              }
                              className={cn(
                                "flex w-full items-start gap-3 border-l-[3px] border-transparent px-3 py-4 text-left text-sm hover:bg-muted focus-visible:outline-2 focus-visible:-outline-offset-2 focus-visible:outline-primary",
                                n.id === active.id && "@min-[52rem]:border-primary @min-[52rem]:bg-primary/5",
                                picked === n.id && "border-primary bg-primary/5",
                              )}
                            >
                              <span
                                className={cn(
                                  "grid size-9 shrink-0 place-items-center rounded-full bg-muted",
                                  n.failure
                                    ? "text-destructive"
                                    : n.kind === "mention"
                                      ? "bg-accent text-accent-foreground"
                                      : "text-(--success)",
                                )}
                              >
                                <Icon size={17} />
                              </span>
                              <span className="grid min-w-0 flex-1 gap-1">
                                <span className={cn("wrap-anywhere", (!n.read || isLocalUnread) && "font-bold")}>
                                  {n[lang]}
                                </span>
                                <span className="truncate text-xs text-muted-foreground">
                                  {task && !n.archived
                                    ? `${task.id} · ${title(task)}`
                                    : labels[n.kind]}
                                  {isLocalUnread ? ` · ${t("Cục bộ", "Local")}` : ""}
                                </span>
                              </span>
                              <span className="grid shrink-0 justify-items-end gap-2 text-xs text-muted-foreground">
                                {n.time ?? t("Vừa xong", "Just now")}
                                {!n.read && <span className="size-2 rounded-full bg-primary" />}
                              </span>
                              <span className="sr-only">
                                {n.read ? t("Đã đọc", "Read") : t("Chưa đọc", "Unread")}
                              </span>
                            </button>
                            {picked === n.id && (
                              <div className="border-t @min-[52rem]:hidden">{preview(n)}</div>
                            )}
                          </li>
                        );
                      })}
                    </ul>
                  </div>
                )
              );
            })}
            {hasNextPage && (
              <div className="border-t p-3 text-center">
                <Button size="sm" variant="outline" data-inbox-load-more onClick={loadMore}>
                  {t("Tải thêm thông báo cũ", "Load more notifications")}
                </Button>
              </div>
            )}
          </div>
          <aside className="sticky top-4 hidden min-w-0 rounded-xl border bg-card @min-[52rem]:block">
            {preview(active)}
          </aside>
        </div>
      )}

      <DemoOnly><div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
        <span>{t("Mô phỏng", "Simulation")}</span>
        <Button size="sm" variant="outline" onClick={simulate}>
          {t("Nhận lượt nhắc T-204", "Receive T-204 mention")}
        </Button>
        <Button size="sm" variant="outline" data-sim-reconnect-dedupe onClick={simulateReconnectReplay}>
          {t("Kết nối lại (trùng eventId)", "Reconnect (duplicate eventId)")}
        </Button>
        <Button
          size="sm"
          variant="outline"
          data-sim-mark-fail
          onClick={() => {
            setSimulateMarkFail(true);
            setFeedback(t("Lần đánh dấu đã đọc kế tiếp sẽ mô phỏng lỗi 503.", "Next mark-read action will simulate HTTP 503."));
          }}
        >
          {t("Mô phỏng lỗi mark-read", "Simulate mark-read 503")}
        </Button>
        <Button size="sm" variant="outline" onClick={() => setSync("error")}>
          {t("Mất kết nối", "Disconnect")}
        </Button>
      </div></DemoOnly>
      <p className="flex flex-wrap gap-2 text-xs text-muted-foreground">
        <span role="status">{feedback}</span>
        <span role="status">{sync === "done" && t("Đã đồng bộ", "Synced")}</span>
      </p>
    </section>
  );
}
