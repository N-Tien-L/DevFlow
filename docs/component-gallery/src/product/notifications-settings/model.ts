/**
 * Batch 8 pure domain model (fixture/mock parity with origin/develop).
 * Covers GAP-047 (Inbox sync), GAP-048 (local vs persistent actions),
 * GAP-049 (preferences, timezone, version, push/DND preservation, board/task mute),
 * GAP-050 (chat webhook CRUD, masking, event families, RBAC),
 * and GAP-054 (shared problem/retry/idempotency semantics).
 *
 * Zero React dependencies so Node unit tests import it directly.
 */

export type ProblemStatus = 400 | 403 | 404 | 409 | 429 | 503;

export interface AsyncProblemDetail {
  status: ProblemStatus;
  title: string;
  detail: string;
  fieldErrors?: Record<string, string>;
  retryAfterSeconds?: number;
  retryable: boolean;
  staleDataLabel?: string;
}

export const RETRY_BASE_MS = 2_000;
export const RETRY_CAP_MS = 30_000;
export const RETRY_JITTER_RATIO = 0.5;

export function computeRetryDelayMs(
  attempt: number,
  retryAfterSeconds?: number,
  random: () => number = Math.random,
): number {
  const exponent = Math.min(Math.max(0, Math.floor(attempt)), 10);
  const backoff = Math.min(RETRY_CAP_MS, RETRY_BASE_MS * 2 ** exponent);
  const floor =
    retryAfterSeconds !== undefined && Number.isFinite(retryAfterSeconds) && retryAfterSeconds > 0
      ? retryAfterSeconds * 1_000
      : 0;
  const wait = Math.max(floor, backoff);
  return Math.round(wait + wait * RETRY_JITTER_RATIO * random());
}

export interface IdempotencyGuard {
  tryAcquire: (key: string) => boolean;
  complete: (key: string) => void;
  fail: (key: string) => void;
  status: (key: string) => "idle" | "in_flight" | "done";
}

export function createIdempotencyGuard(): IdempotencyGuard {
  const states = new Map<string, "in_flight" | "done">();
  return {
    tryAcquire(key: string) {
      if (states.has(key)) return false;
      states.set(key, "in_flight");
      return true;
    },
    complete(key: string) {
      states.set(key, "done");
    },
    fail(key: string) {
      if (states.get(key) === "in_flight") states.delete(key);
    },
    status(key: string) {
      return states.get(key) ?? "idle";
    },
  };
}

export function formatProblemMessage(problem: AsyncProblemDetail, lang: "vi" | "en"): string {
  const wait =
    problem.retryAfterSeconds && problem.retryAfterSeconds > 0
      ? lang === "vi"
        ? ` · Thử lại sau ${problem.retryAfterSeconds}s`
        : ` · Retry after ${problem.retryAfterSeconds}s`
      : "";
  return `HTTP ${problem.status}: ${problem.detail}${wait}`;
}

/* ===========================
 * GAP-047 & GAP-048: Inbox
 * =========================== */

export type InboxNoticeType =
  | "CI_FAILURE"
  | "MENTION"
  | "PR_OPENED"
  | "ASSIGNMENT"
  | "DEADLINE_RISK"
  | "COMMENT"
  | "UPDATE";

export interface InboxNoticeItem {
  id: string;
  eventId: string;
  workspaceId: string;
  type: InboxNoticeType;
  titleVi: string;
  titleEn: string;
  bodyVi?: string;
  bodyEn?: string;
  referenceId: string | null;
  referenceScope?: "core" | "studio" | "other";
  isRead: boolean;
  localUnreadOverride?: boolean;
  createdAt: string;
  readAt: string | null;
  failure?: boolean;
  actor?: string;
  yesterday?: boolean;
  timeLabel?: string;
  archived?: boolean;
}

export interface InboxPageState {
  workspaceId: string;
  items: InboxNoticeItem[];
  page: number;
  size: number;
  hasNext: boolean;
  authoritativeUnreadCount: number;
  loadingMore: boolean;
  syncing: boolean;
  syncError: AsyncProblemDetail | null;
  pendingMarkIds: string[];
  failedMarkIds: string[];
  markError: AsyncProblemDetail | null;
  lastDedupeCount: number;
}

export const INITIAL_INBOX_FIXTURES: InboxNoticeItem[] = [
  {
    id: "n-8",
    eventId: "evt-808",
    workspaceId: "devflow",
    type: "CI_FAILURE",
    titleVi: "CI #882 thất bại trên PR #142",
    titleEn: "CI #882 failed on PR #142",
    bodyVi: "Sau khi STOMP kết nối lại, thẻ quay về cột Chờ làm. Kiểm tra log trước khi duyệt PR.",
    bodyEn: "After STOMP reconnects, the card returns to Backlog. Check the log before reviewing the PR.",
    referenceId: "T-201",
    referenceScope: "core",
    isRead: false,
    createdAt: "2026-12-16T03:42:00Z",
    readAt: null,
    failure: true,
    timeLabel: "10:42",
  },
  {
    id: "n-7",
    eventId: "evt-807",
    workspaceId: "devflow",
    type: "MENTION",
    titleVi: "Xuan Le đã nhắc đến bạn",
    titleEn: "Xuan Le mentioned you",
    bodyVi: "@Tien Lam Khi bấm Ctrl K trong ô bình luận, bạn muốn mở bảng lệnh hay giữ con trỏ trong ô nhập?",
    bodyEn: "@Tien Lam When I press Ctrl K in a comment, should we open the command palette or keep focus in the editor?",
    referenceId: "T-204",
    referenceScope: "core",
    isRead: false,
    createdAt: "2026-12-16T03:36:00Z",
    readAt: null,
    actor: "Xuan Le",
    timeLabel: "10:36",
  },
  {
    id: "n-6",
    eventId: "evt-806",
    workspaceId: "devflow",
    type: "PR_OPENED",
    titleVi: "Anh Ly đã mở PR #139",
    titleEn: "Anh Ly opened PR #139",
    bodyVi: "Giữ cảnh báo khi đồng bộ lại thông báo có liên kết cũ. Đã bổ sung kiểm thử cho trường hợp task bị lưu trữ.",
    bodyEn: "Preserve warnings when resyncing stale links. Added coverage for archived tasks.",
    referenceId: "T-208",
    referenceScope: "core",
    isRead: false,
    createdAt: "2026-12-16T03:18:00Z",
    readAt: null,
    actor: "Anh Ly",
    timeLabel: "10:18",
  },
  {
    id: "n-5",
    eventId: "evt-805",
    workspaceId: "devflow",
    type: "ASSIGNMENT",
    titleVi: "Minh Khoa đã giao việc cho bạn",
    titleEn: "Minh Khoa assigned you a task",
    bodyVi: "Thống nhất nội dung báo lỗi khi dịch vụ AI quá tải.",
    bodyEn: "Standardize the error message when AI is overloaded.",
    referenceId: "T-198",
    referenceScope: "core",
    isRead: false,
    createdAt: "2026-12-16T02:45:00Z",
    readAt: null,
    actor: "Minh Khoa",
    timeLabel: "09:45",
  },
  {
    id: "n-4",
    eventId: "evt-804",
    workspaceId: "devflow",
    type: "DEADLINE_RISK",
    titleVi: "Công việc đến hạn hôm nay",
    titleEn: "Task due today",
    bodyVi: "Đối chiếu trạng thái bảng khi mất kết nối trước khi kết thúc ngày làm việc.",
    bodyEn: "Verify board state after a disconnect before the end of the day.",
    referenceId: "T-201",
    referenceScope: "core",
    isRead: true,
    createdAt: "2026-12-16T02:00:00Z",
    readAt: "2026-12-16T02:05:00Z",
    timeLabel: "09:00",
  },
  {
    id: "n-1",
    eventId: "evt-801",
    workspaceId: "devflow",
    type: "COMMENT",
    titleVi: "Mở liên kết lưu trữ T-208",
    titleEn: "Open archived link T-208",
    referenceId: "T-208",
    referenceScope: "core",
    isRead: true,
    createdAt: "2026-12-15T07:20:00Z",
    readAt: "2026-12-15T08:00:00Z",
    yesterday: true,
    timeLabel: "14:20",
    archived: true,
  },
];

export const SECOND_PAGE_FIXTURES: InboxNoticeItem[] = [
  {
    id: "n-102",
    eventId: "evt-790",
    workspaceId: "devflow",
    type: "COMMENT",
    titleVi: "Anh Ly bình luận trên bảng 500 thẻ",
    titleEn: "Anh Ly commented on the 500-card board",
    bodyVi: "Đã cập nhật truy vấn phân trang cho bảng lớn.",
    bodyEn: "Updated pagination query for large boards.",
    referenceId: "T-196",
    referenceScope: "core",
    isRead: true,
    createdAt: "2026-12-15T10:24:00Z",
    readAt: "2026-12-15T11:00:00Z",
    actor: "Anh Ly",
    yesterday: true,
    timeLabel: "17:24",
  },
  {
    id: "n-103",
    eventId: "evt-789",
    workspaceId: "studio",
    type: "MENTION",
    titleVi: "Liên kết chéo từ workspace Studio (T-301)",
    titleEn: "Cross-workspace link from Studio (T-301)",
    bodyVi: "Thông báo này thuộc workspace khác, cần fallback an toàn.",
    bodyEn: "This notification belongs to another workspace and requires a safe fallback.",
    referenceId: "T-301",
    referenceScope: "studio",
    isRead: false,
    createdAt: "2026-12-15T09:10:00Z",
    readAt: null,
    actor: "Minh Khoa",
    yesterday: true,
    timeLabel: "16:10",
  },
];

export function createInitialInboxState(workspaceId: string): InboxPageState {
  const items = INITIAL_INBOX_FIXTURES.map((n) => ({ ...n }));
  const unread = items.filter((n) => !n.isRead).length;
  return {
    workspaceId,
    items,
    page: 0,
    size: items.length,
    hasNext: true,
    authoritativeUnreadCount: unread,
    loadingMore: false,
    syncing: false,
    syncError: null,
    pendingMarkIds: [],
    failedMarkIds: [],
    markError: null,
    lastDedupeCount: 0,
  };
}

export function reconcileIncomingEvent(
  state: InboxPageState,
  event: InboxNoticeItem,
): InboxPageState {
  if (state.items.some((existing) => existing.eventId === event.eventId)) {
    return {
      ...state,
      lastDedupeCount: state.lastDedupeCount + 1,
    };
  }
  return {
    ...state,
    items: [event, ...state.items],
    authoritativeUnreadCount: event.isRead
      ? state.authoritativeUnreadCount
      : state.authoritativeUnreadCount + 1,
  };
}

export function appendInboxPage(
  state: InboxPageState,
  incoming: InboxNoticeItem[],
  hasNext: boolean,
  serverUnreadCount: number,
): InboxPageState {
  const seen = new Set(state.items.map((item) => item.eventId));
  const fresh: InboxNoticeItem[] = [];
  let dupes = 0;
  for (const item of incoming) {
    if (seen.has(item.eventId)) {
      dupes++;
      continue;
    }
    seen.add(item.eventId);
    fresh.push(item);
  }
  return {
    ...state,
    items: [...state.items, ...fresh],
    page: state.page + 1,
    hasNext,
    loadingMore: false,
    authoritativeUnreadCount: Math.max(0, serverUnreadCount),
    lastDedupeCount: state.lastDedupeCount + dupes,
  };
}

export function markReadFailure(
  state: InboxPageState,
  id: string,
  problem: AsyncProblemDetail,
): InboxPageState {
  return {
    ...state,
    pendingMarkIds: state.pendingMarkIds.filter((item) => item !== id),
    failedMarkIds: state.failedMarkIds.includes(id)
      ? state.failedMarkIds
      : [...state.failedMarkIds, id],
    markError: problem,
  };
}

export function markReadSuccess(
  state: InboxPageState,
  id: string,
  serverUnreadCount: number,
): InboxPageState {
  return {
    ...state,
    items: state.items.map((item) =>
      item.id === id
        ? { ...item, isRead: true, localUnreadOverride: false, readAt: new Date().toISOString() }
        : item,
    ),
    pendingMarkIds: state.pendingMarkIds.filter((item) => item !== id),
    failedMarkIds: state.failedMarkIds.filter((item) => item !== id),
    markError: null,
    authoritativeUnreadCount: Math.max(0, serverUnreadCount),
  };
}

export function markAllReadSuccess(
  state: InboxPageState,
  serverUnreadCount = 0,
): InboxPageState {
  const now = new Date().toISOString();
  return {
    ...state,
    items: state.items.map((item) => ({
      ...item,
      isRead: true,
      localUnreadOverride: false,
      readAt: item.readAt ?? now,
    })),
    pendingMarkIds: [],
    failedMarkIds: [],
    markError: null,
    authoritativeUnreadCount: Math.max(0, serverUnreadCount),
  };
}

/**
 * GAP-048: Local-only unread override for UI review.
 * Never alters `isRead` (server state) or `authoritativeUnreadCount`.
 */
export function toggleLocalUnreadPreview(
  state: InboxPageState,
  id: string,
): InboxPageState {
  return {
    ...state,
    items: state.items.map((item) =>
      item.id === id
        ? { ...item, localUnreadOverride: !item.localUnreadOverride }
        : item,
    ),
  };
}

export function countLocalUnreadOverrides(state: InboxPageState): number {
  return state.items.filter((item) => item.localUnreadOverride).length;
}

export type NoticeLinkResolution = "OK" | "ARCHIVED" | "CROSS_WORKSPACE" | "MISSING";

export function resolveNoticeLink(
  notice: Pick<InboxNoticeItem, "referenceId" | "workspaceId" | "archived">,
  currentWorkspaceId: string,
  availableTaskIds: Set<string>,
): NoticeLinkResolution {
  if (notice.archived) return "ARCHIVED";
  if (!notice.referenceId) return "MISSING";
  if (notice.workspaceId !== currentWorkspaceId) return "CROSS_WORKSPACE";
  if (!availableTaskIds.has(notice.referenceId)) return "MISSING";
  return "OK";
}

/* ===================================================
 * GAP-049: Preferences, Timezone, Version, Push/DND, Mute
 * =================================================== */

export const NOTIFICATION_CATEGORIES = [
  "ASSIGNMENT",
  "COMMENT",
  "MENTION",
  "CI_FAILURE",
  "DEADLINE_RISK",
] as const;

export type NotificationCategory = (typeof NOTIFICATION_CATEGORIES)[number];
export type NotificationEmailMode = "OFF" | "IMMEDIATE" | "DAILY";

export interface NotificationChannelPreference {
  inApp: boolean;
  email: NotificationEmailMode;
}

export interface ExtendedNotificationPreferences {
  version: number;
  zoneId: string;
  digestTime: string;
  channels: Record<NotificationCategory, NotificationChannelPreference>;
  /** M-003 fields preserved when saving from older/partial preference forms */
  pushEnabled?: boolean;
  dndEnabled?: boolean;
  dndStart?: string;
  dndEnd?: string;
}

export function createDefaultPreferences(): ExtendedNotificationPreferences {
  return {
    version: 1,
    zoneId: "Asia/Ho_Chi_Minh",
    digestTime: "08:30",
    channels: {
      ASSIGNMENT: { inApp: true, email: "DAILY" },
      COMMENT: { inApp: true, email: "OFF" },
      MENTION: { inApp: true, email: "IMMEDIATE" },
      CI_FAILURE: { inApp: true, email: "IMMEDIATE" },
      DEADLINE_RISK: { inApp: true, email: "DAILY" },
    },
    pushEnabled: true,
    dndEnabled: true,
    dndStart: "22:00",
    dndEnd: "07:00",
  };
}

export function isValidTimeZone(zoneId: string): boolean {
  if (!zoneId || !zoneId.trim()) return false;
  try {
    Intl.DateTimeFormat(undefined, { timeZone: zoneId.trim() });
    return true;
  } catch {
    return false;
  }
}

export function validatePreferencesDraft(
  draft: Pick<ExtendedNotificationPreferences, "zoneId" | "digestTime">,
): Record<string, string> {
  const errors: Record<string, string> = {};
  if (!isValidTimeZone(draft.zoneId)) {
    errors.zoneId = "INVALID_TIME_ZONE";
  }
  if (!/^\d{2}:\d{2}$/.test(draft.digestTime ?? "")) {
    errors.digestTime = "INVALID_DIGEST_TIME";
  } else {
    const [hh, mm] = draft.digestTime.split(":").map(Number);
    if (hh < 0 || hh > 23 || mm < 0 || mm > 59) {
      errors.digestTime = "INVALID_DIGEST_TIME";
    }
  }
  return errors;
}

export type SavePreferencesResult =
  | { ok: true; preferences: ExtendedNotificationPreferences }
  | { ok: false; problem: AsyncProblemDetail };

export function savePreferences(
  serverState: ExtendedNotificationPreferences,
  draft: ExtendedNotificationPreferences,
): SavePreferencesResult {
  const fieldErrors = validatePreferencesDraft(draft);
  if (Object.keys(fieldErrors).length > 0) {
    return {
      ok: false,
      problem: {
        status: 400,
        title: "Validation failed",
        detail: "Invalid notification preferences.",
        fieldErrors,
        retryable: false,
      },
    };
  }
  if (draft.version !== serverState.version) {
    return {
      ok: false,
      problem: {
        status: 409,
        title: "Version conflict",
        detail: "Preferences were updated elsewhere. Reload before saving.",
        retryable: false,
        staleDataLabel: `v${draft.version} vs v${serverState.version}`,
      },
    };
  }
  const next: ExtendedNotificationPreferences = {
    version: serverState.version + 1,
    zoneId: draft.zoneId.trim(),
    digestTime: draft.digestTime,
    channels: { ...draft.channels },
    // Explicitly preserve M-003 fields if omitted from the submitted form payload
    pushEnabled: draft.pushEnabled ?? serverState.pushEnabled,
    dndEnabled: draft.dndEnabled ?? serverState.dndEnabled,
    dndStart: draft.dndStart ?? serverState.dndStart,
    dndEnd: draft.dndEnd ?? serverState.dndEnd,
  };
  return { ok: true, preferences: next };
}

export interface DigestPreviewItem {
  category: NotificationCategory;
  taskId: string;
  titleVi: string;
  titleEn: string;
}

export interface DigestPreviewResult {
  zoneId: string;
  digestTime: string;
  validZone: boolean;
  total: number;
  items: DigestPreviewItem[];
}

const SAMPLE_DIGEST_EVENTS: DigestPreviewItem[] = [
  { category: "ASSIGNMENT", taskId: "T-198", titleVi: "Minh Khoa giao việc T-198", titleEn: "Minh Khoa assigned T-198" },
  { category: "DEADLINE_RISK", taskId: "T-201", titleVi: "T-201 đến hạn hôm nay", titleEn: "T-201 due today" },
  { category: "CI_FAILURE", taskId: "T-201", titleVi: "CI #882 thất bại trên PR #142", titleEn: "CI #882 failed on PR #142" },
  { category: "COMMENT", taskId: "T-196", titleVi: "Anh Ly bình luận T-196", titleEn: "Anh Ly commented on T-196" },
  { category: "MENTION", taskId: "T-204", titleVi: "Xuan Le nhắc bạn tại T-204", titleEn: "Xuan Le mentioned you in T-204" },
];

export function buildDigestPreview(
  prefs: ExtendedNotificationPreferences,
): DigestPreviewResult {
  const validZone = isValidTimeZone(prefs.zoneId);
  const dailyCats = new Set(
    NOTIFICATION_CATEGORIES.filter((cat) => prefs.channels[cat]?.email === "DAILY"),
  );
  const items = validZone ? SAMPLE_DIGEST_EVENTS.filter((e) => dailyCats.has(e.category)) : [];
  return {
    zoneId: prefs.zoneId,
    digestTime: prefs.digestTime,
    validZone,
    total: items.length,
    items,
  };
}

export type MuteScope = "BOARD" | "TASK";
export type MuteMap = Record<string, boolean>;

export function muteKey(workspaceId: string, scope: MuteScope, targetId: string): string {
  return `${workspaceId}:${scope}:${targetId}`;
}

export function toggleMute(
  map: MuteMap,
  workspaceId: string,
  scope: MuteScope,
  targetId: string,
  muted: boolean,
): MuteMap {
  return { ...map, [muteKey(workspaceId, scope, targetId)]: muted };
}

export function resolveEffectiveMute(
  map: MuteMap,
  workspaceId: string,
  boardId: string,
  taskId?: string,
): { boardMuted: boolean; taskMuted: boolean; effectiveMuted: boolean; source: "BOARD" | "TASK" | "NONE" } {
  const boardMuted = Boolean(map[muteKey(workspaceId, "BOARD", boardId)]);
  const taskMuted = taskId ? Boolean(map[muteKey(workspaceId, "TASK", taskId)]) : false;
  if (boardMuted) return { boardMuted, taskMuted, effectiveMuted: true, source: "BOARD" };
  if (taskMuted) return { boardMuted, taskMuted, effectiveMuted: true, source: "TASK" };
  return { boardMuted, taskMuted, effectiveMuted: false, source: "NONE" };
}

/* ======================================
 * GAP-050: Chat Webhook Destinations CRUD
 * ====================================== */

export const CHAT_WEBHOOK_PLATFORMS = ["SLACK", "DISCORD", "TEAMS"] as const;
export type ChatWebhookPlatform = (typeof CHAT_WEBHOOK_PLATFORMS)[number];

export const CHAT_WEBHOOK_EVENT_FAMILIES = [
  "CI_FAILURE",
  "PR_OPENED",
  "PR_MERGED",
  "DEADLINE_RISK",
] as const;
export type ChatWebhookEventFamily = (typeof CHAT_WEBHOOK_EVENT_FAMILIES)[number];

export type WebhookBreakerState = "CLOSED" | "OPEN" | "HALF_OPEN";

export interface ChatWebhookDestination {
  id: string;
  workspaceId: string;
  label: string;
  platform: ChatWebhookPlatform;
  maskedUrl: string;
  enabled: boolean;
  events: ChatWebhookEventFamily[];
  circuitBreakerState: WebhookBreakerState;
  lastTestOutcome?: "DELIVERED" | "FAILED" | null;
  lastTestStatus?: number | null;
}

export interface UpsertChatWebhookInput {
  label: string;
  platform: ChatWebhookPlatform;
  url?: string;
  events: ChatWebhookEventFamily[];
  enabled: boolean;
}

export interface WebhookState {
  workspaceId: string;
  destinations: ChatWebhookDestination[];
}

export type WorkspaceRole = "OWNER" | "ADMIN" | "MEMBER";

const ELLIPSIS = "\u2026";
const MAX_MASKED_URL_LENGTH = 255;

export function isMaskedWebhookUrl(value: unknown): value is string {
  if (typeof value !== "string" || value.length === 0 || value.length > MAX_MASKED_URL_LENGTH) {
    return false;
  }
  if (!value.includes(ELLIPSIS) || !value.includes("****")) return false;
  try {
    const parsed = new URL(value);
    return (
      parsed.protocol === "https:" &&
      parsed.username === "" &&
      parsed.password === "" &&
      parsed.search === "" &&
      parsed.hash === ""
    );
  } catch {
    return false;
  }
}

export function maskWebhookUrl(rawUrl: string): string {
  const trimmed = rawUrl.trim();
  const parsed = new URL(trimmed);
  if (parsed.protocol !== "https:") {
    throw new Error("WEBHOOK_URL_MUST_BE_HTTPS");
  }
  if (parsed.username || parsed.password || parsed.search || parsed.hash) {
    throw new Error("WEBHOOK_URL_CONTAINS_FORBIDDEN_PARTS");
  }
  const cleanPath = parsed.pathname.replace(/\/+$/, "");
  const tail = cleanPath.slice(-4).padStart(4, "x");
  return `https://${parsed.host}/${ELLIPSIS}/****${tail}`;
}

export function sanitizeErrorForWebhook(message: string, rawSecretUrl?: string): string {
  let out = message;
  if (rawSecretUrl && rawSecretUrl.trim().length > 0) {
    out = out.split(rawSecretUrl.trim()).join("[redacted-webhook-url]");
  }
  out = out.replace(/https?:\/\/[^\s]+/gi, (match) =>
    isMaskedWebhookUrl(match) ? match : "[redacted-webhook-url]",
  );
  return out;
}

export function createInitialWebhookState(workspaceId: string): WebhookState {
  if (workspaceId !== "devflow") {
    return { workspaceId, destinations: [] };
  }
  return {
    workspaceId,
    destinations: [
      {
        id: "wh-slack-1",
        workspaceId: "devflow",
        label: "Engineering #devflow-ci",
        platform: "SLACK",
        maskedUrl: `https://hooks.slack.com/${ELLIPSIS}/****7214`,
        enabled: true,
        events: ["CI_FAILURE", "PR_OPENED"],
        circuitBreakerState: "CLOSED",
        lastTestOutcome: "DELIVERED",
        lastTestStatus: 200,
      },
      {
        id: "wh-discord-1",
        workspaceId: "devflow",
        label: "DevFlow Lab #build-alerts",
        platform: "DISCORD",
        maskedUrl: `https://discord.com/${ELLIPSIS}/****3941`,
        enabled: true,
        events: ["CI_FAILURE", "DEADLINE_RISK"],
        circuitBreakerState: "CLOSED",
        lastTestOutcome: "DELIVERED",
        lastTestStatus: 200,
      },
      {
        id: "wh-teams-1",
        workspaceId: "devflow",
        label: "Platform Builds",
        platform: "TEAMS",
        maskedUrl: `https://outlook.office.com/${ELLIPSIS}/****6285`,
        enabled: false,
        events: ["CI_FAILURE"],
        circuitBreakerState: "CLOSED",
        lastTestOutcome: null,
        lastTestStatus: null,
      },
    ],
  };
}

function assertAdmin(role: WorkspaceRole): AsyncProblemDetail | null {
  if (role === "OWNER" || role === "ADMIN") return null;
  return {
    status: 403,
    title: "Forbidden",
    detail: "Only workspace owners and admins can manage webhook destinations.",
    retryable: false,
  };
}

export function validateWebhookDraft(
  input: UpsertChatWebhookInput,
  isCreate: boolean,
): Record<string, string> {
  const errors: Record<string, string> = {};
  const label = input.label.trim();
  if (!label || label.length > 80) errors.label = "INVALID_LABEL";
  if (!CHAT_WEBHOOK_PLATFORMS.includes(input.platform)) errors.platform = "INVALID_PLATFORM";
  if (!Array.isArray(input.events) || input.events.length === 0) errors.events = "EVENTS_REQUIRED";
  if (isCreate && (!input.url || !input.url.trim())) {
    errors.url = "URL_REQUIRED";
  } else if (input.url && input.url.trim()) {
    try {
      maskWebhookUrl(input.url);
    } catch {
      errors.url = "INVALID_URL";
    }
  }
  return errors;
}

export type WebhookMutationResult =
  | { ok: true; state: WebhookState; destination: ChatWebhookDestination }
  | { ok: false; problem: AsyncProblemDetail };

let webhookSeq = 10;
export const MAX_WEBHOOK_DESTINATIONS = 10;

export function createWebhook(
  state: WebhookState,
  role: WorkspaceRole,
  input: UpsertChatWebhookInput,
): WebhookMutationResult {
  const denied = assertAdmin(role);
  if (denied) return { ok: false, problem: denied };
  if (state.destinations.length >= MAX_WEBHOOK_DESTINATIONS) return { ok: false, problem: {
    status: 409, title: "Destination limit reached",
    detail: `A workspace can have up to ${MAX_WEBHOOK_DESTINATIONS} webhook destinations.`, retryable: false,
  } };
  const fieldErrors = validateWebhookDraft(input, true);
  if (Object.keys(fieldErrors).length > 0) {
    return {
      ok: false,
      problem: {
        status: 400,
        title: "Validation failed",
        detail: "Check webhook fields and use a valid https:// URL without query or user info.",
        fieldErrors,
        retryable: false,
      },
    };
  }
  const dest: ChatWebhookDestination = {
    id: `wh-${++webhookSeq}`,
    workspaceId: state.workspaceId,
    label: input.label.trim(),
    platform: input.platform,
    maskedUrl: maskWebhookUrl(input.url!),
    enabled: input.enabled,
    events: [...new Set(input.events)],
    circuitBreakerState: "CLOSED",
    lastTestOutcome: null,
    lastTestStatus: null,
  };
  return {
    ok: true,
    state: { ...state, destinations: [dest, ...state.destinations] },
    destination: dest,
  };
}

export function updateWebhook(
  state: WebhookState,
  role: WorkspaceRole,
  webhookId: string,
  input: UpsertChatWebhookInput,
): WebhookMutationResult {
  const denied = assertAdmin(role);
  if (denied) return { ok: false, problem: denied };
  const existing = state.destinations.find((d) => d.id === webhookId);
  if (!existing) {
    return {
      ok: false,
      problem: {
        status: 404,
        title: "Not found",
        detail: "Webhook destination not found.",
        retryable: false,
      },
    };
  }
  const fieldErrors = validateWebhookDraft(input, false);
  if (Object.keys(fieldErrors).length > 0) {
    return {
      ok: false,
      problem: {
        status: 400,
        title: "Validation failed",
        detail: "Check webhook fields before saving.",
        fieldErrors,
        retryable: false,
      },
    };
  }
  const updated: ChatWebhookDestination = {
    ...existing,
    label: input.label.trim(),
    platform: input.platform,
    maskedUrl: input.url && input.url.trim() ? maskWebhookUrl(input.url) : existing.maskedUrl,
    enabled: input.enabled,
    events: [...new Set(input.events)],
  };
  return {
    ok: true,
    state: {
      ...state,
      destinations: state.destinations.map((d) => (d.id === webhookId ? updated : d)),
    },
    destination: updated,
  };
}

export function deleteWebhook(
  state: WebhookState,
  role: WorkspaceRole,
  webhookId: string,
): { ok: true; state: WebhookState } | { ok: false; problem: AsyncProblemDetail } {
  const denied = assertAdmin(role);
  if (denied) return { ok: false, problem: denied };
  if (!state.destinations.some((d) => d.id === webhookId)) {
    return {
      ok: false,
      problem: {
        status: 404,
        title: "Not found",
        detail: "Webhook destination not found.",
        retryable: false,
      },
    };
  }
  return {
    ok: true,
    state: {
      ...state,
      destinations: state.destinations.filter((d) => d.id !== webhookId),
    },
  };
}

export function testWebhookDelivery(
  state: WebhookState,
  role: WorkspaceRole,
  webhookId: string,
  simulateFailure: boolean,
  rawSecretUrl?: string,
  statusCode: ProblemStatus = 503,
): WebhookMutationResult {
  const denied = assertAdmin(role);
  if (denied) return { ok: false, problem: denied };
  const existing = state.destinations.find((d) => d.id === webhookId);
  if (!existing) {
    return {
      ok: false,
      problem: {
        status: 404,
        title: "Not found",
        detail: "Webhook destination not found.",
        retryable: false,
      },
    };
  }
  if (!existing.enabled) {
    return {
      ok: false,
      problem: {
        status: 400,
        title: "Disabled destination",
        detail: "Enable the webhook destination before sending a test delivery.",
        retryable: false,
      },
    };
  }
  if (simulateFailure) {
    const rawDetail = rawSecretUrl
      ? `Delivery to ${rawSecretUrl} failed (HTTP ${statusCode}).`
      : `Delivery to ${existing.label} failed (HTTP ${statusCode}).`;
    return {
      ok: false,
      problem: {
        status: statusCode,
        title: statusCode === 429 ? "Rate limited" : "Delivery failed",
        detail: sanitizeErrorForWebhook(rawDetail, rawSecretUrl),
        retryAfterSeconds: statusCode === 429 ? 8 : 3,
        retryable: true,
      },
    };
  }
  const okDest: ChatWebhookDestination = {
    ...existing,
    circuitBreakerState: "CLOSED",
    lastTestOutcome: "DELIVERED",
    lastTestStatus: 200,
  };
  return {
    ok: true,
    state: {
      ...state,
      destinations: state.destinations.map((d) => (d.id === webhookId ? okDest : d)),
    },
    destination: okDest,
  };
}
