import { useRef, useState } from "react";
import { Check, RefreshCcw } from "lucide-react";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import {
  buildDigestPreview,
  createDefaultPreferences,
  formatProblemMessage,
  NOTIFICATION_CATEGORIES,
  savePreferences,
  type AsyncProblemDetail,
  type ExtendedNotificationPreferences,
  type NotificationCategory,
  type NotificationEmailMode,
} from "./model";

const field = "min-h-10 min-w-0 max-w-full rounded-lg border bg-background px-3 text-sm";
const panel = "min-w-0 overflow-hidden rounded-xl border bg-card";

const CATEGORY_LABELS: Record<NotificationCategory, [string, string]> = {
  ASSIGNMENT: ["Được giao việc", "Assignments"],
  COMMENT: ["Bình luận", "Comments"],
  MENTION: ["Nhắc đến tôi", "Mentions"],
  CI_FAILURE: ["CI thất bại", "CI failures"],
  DEADLINE_RISK: ["Rủi ro trễ hạn", "Deadline risks"],
};

const KNOWN_ZONES = [
  "Asia/Ho_Chi_Minh",
  "Asia/Tokyo",
  "Europe/London",
  "America/New_York",
  "UTC",
];

export function PreferencesPanel() {
  const { t, lang, go, setSettings } = useGallery();
  const [serverPrefs, setServerPrefs] = useState<ExtendedNotificationPreferences>(() =>
    createDefaultPreferences(),
  );
  const [draft, setDraft] = useState<ExtendedNotificationPreferences>(() =>
    createDefaultPreferences(),
  );
  const [previewOpen, setPreviewOpen] = useState(false);
  const [savedNotice, setSavedNotice] = useState("");
  const [problem, setProblem] = useState<AsyncProblemDetail | null>(null);
  const errorRef = useRef<HTMLDivElement>(null);

  const dirty =
    JSON.stringify(draft.channels) !== JSON.stringify(serverPrefs.channels) ||
    draft.zoneId !== serverPrefs.zoneId ||
    draft.digestTime !== serverPrefs.digestTime;

  const preview = buildDigestPreview(draft);

  function focusError(next: AsyncProblemDetail) {
    setProblem(next);
    setSavedNotice("");
    requestAnimationFrame(() => errorRef.current?.focus());
  }

  function updateChannel(
    cat: NotificationCategory,
    patch: Partial<{ inApp: boolean; email: NotificationEmailMode }>,
  ) {
    setDraft((prev) => ({
      ...prev,
      channels: {
        ...prev.channels,
        [cat]: { ...prev.channels[cat], ...patch },
      },
    }));
    setSavedNotice("");
  }

  function handleSave() {
    // Submit without push/DND fields to prove server-side preservation of M-003 fields
    const payload: ExtendedNotificationPreferences = {
      version: draft.version,
      zoneId: draft.zoneId,
      digestTime: draft.digestTime,
      channels: draft.channels,
    };
    const res = savePreferences(serverPrefs, payload);
    if (!res.ok) {
      focusError(res.problem);
      return;
    }
    setServerPrefs(res.preferences);
    setDraft(res.preferences);
    setProblem(null);
    setSavedNotice(
      t(
        `Đã lưu v${res.preferences.version} · Giữ nguyên push/DND (${res.preferences.dndStart}–${res.preferences.dndEnd}).`,
        `Saved v${res.preferences.version} · Preserved push/DND (${res.preferences.dndStart}–${res.preferences.dndEnd}).`,
      ),
    );
    // Sync mention app toggle into gallery settings so Inbox/Demo simulation stays aligned
    setSettings((s) => ({
      ...s,
      "pref:mentionApp": res.preferences.channels.MENTION.inApp ? "yes" : "no",
      "pref:ciApp": res.preferences.channels.CI_FAILURE.inApp ? "yes" : "no",
    }));
  }

  function simulateStaleConflict() {
    setServerPrefs((prev) => ({ ...prev, version: prev.version + 1 }));
    setSavedNotice("");
    setProblem({
      status: 409,
      title: "Version conflict",
      detail: t(
        "Phiên bản trên server đã thay đổi. Hãy thử Lưu để xác nhận cảnh báo hoặc bấm Tải lại.",
        "Server version changed elsewhere. Save to verify conflict handling or click Reload.",
      ),
      retryable: false,
    });
  }

  function reloadFromServer() {
    setDraft({
      ...serverPrefs,
      channels: { ...serverPrefs.channels },
    });
    setProblem(null);
    setSavedNotice(t(`Đã tải lại v${serverPrefs.version}.`, `Reloaded v${serverPrefs.version}.`));
  }

  const grid =
    "grid grid-cols-[minmax(0,1fr)_4rem_7.5rem] items-center gap-1 p-3 @min-[35rem]:grid-cols-[1fr_8rem_10rem] @min-[35rem]:px-5";

  return (
    <div data-preferences-panel className="space-y-4">
      <DemoOnly><div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
        <span data-prefs-version>
          {t("Phiên bản", "Version")}: v{draft.version} ({t("server", "server")} v{serverPrefs.version})
        </span>
        <span data-prefs-push-dnd>
          {t("Bảo toàn M-003", "Preserved M-003")}: Push {serverPrefs.pushEnabled ? "ON" : "OFF"} · DND{" "}
          {serverPrefs.dndEnabled ? `${serverPrefs.dndStart}–${serverPrefs.dndEnd}` : "OFF"}
        </span>
      </div></DemoOnly>

      {problem && (
        <div
          ref={errorRef}
          tabIndex={-1}
          role="alert"
          data-prefs-error
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/5 p-3 text-sm text-destructive outline-none focus-visible:ring-2 focus-visible:ring-destructive"
        >
          <span>{formatProblemMessage(problem, lang)}</span>
          {problem.status === 409 && (
            <Button size="sm" variant="outline" data-prefs-reload onClick={reloadFromServer}>
              <RefreshCcw className="size-3.5" />
              {t("Tải lại phiên bản mới", "Reload latest")}
            </Button>
          )}
        </div>
      )}

      <div className={panel}>
        <div className={cn(grid, "bg-muted/50 text-xs font-bold")}>
          <span>{t("Sự kiện", "Event")}</span>
          <span className="text-center">{t("Trong app", "In-app")}</span>
          <span>Email</span>
        </div>
        {NOTIFICATION_CATEGORIES.map((cat) => {
          const [vi, en] = CATEGORY_LABELS[cat];
          const label = t(vi, en);
          const pref = draft.channels[cat];
          return (
            <div key={cat} className={cn(grid, "border-t")}>
              <span className="text-sm">{label}</span>
              <input
                type="checkbox"
                aria-label={`${label} · ${t("Trong app", "In-app")}`}
                className="size-4 justify-self-center accent-primary"
                checked={pref.inApp}
                onChange={(e) => updateChannel(cat, { inApp: e.target.checked })}
              />
              <select
                aria-label={`${label} · Email`}
                className={field + " !px-1"}
                value={pref.email}
                onChange={(e) =>
                  updateChannel(cat, { email: e.target.value as NotificationEmailMode })
                }
              >
                <option value="OFF">{t("Tắt", "Off")}</option>
                <option value="IMMEDIATE">{t("Ngay", "Immediate")}</option>
                <option value="DAILY">{t("Hằng ngày", "Daily")}</option>
              </select>
            </div>
          );
        })}
      </div>

      <div className={panel + " space-y-3 p-4"}>
        <h4 className="font-bold">{t("Email tổng hợp", "Daily digest")}</h4>
        <div className="flex flex-wrap items-end gap-3">
          <label className="grid gap-1 text-xs font-semibold">
            {t("Giờ gửi", "Send at")}
            <input
              type="time"
              className={field}
              data-prefs-time
              value={draft.digestTime}
              onChange={(e) => {
                setDraft((p) => ({ ...p, digestTime: e.target.value }));
                setSavedNotice("");
              }}
            />
          </label>
          <label className="grid min-w-0 gap-1 text-xs font-semibold">
            {t("Múi giờ (IANA)", "Time zone (IANA)")}
            <input
              list="devflow-zones"
              className={field}
              data-prefs-zone
              value={draft.zoneId}
              onChange={(e) => {
                setDraft((p) => ({ ...p, zoneId: e.target.value }));
                setSavedNotice("");
              }}
            />
            <datalist id="devflow-zones">
              {KNOWN_ZONES.map((z) => (
                <option key={z} value={z} />
              ))}
            </datalist>
          </label>
          <Button
            variant="outline"
            aria-expanded={previewOpen}
            data-prefs-preview-btn
            onClick={() => setPreviewOpen((v) => !v)}
          >
            {t("Xem trước", "Preview")}
          </Button>
        </div>
        {previewOpen && (
          <div
            data-prefs-preview
            className="rounded-lg bg-muted p-3 text-xs leading-relaxed"
          >
            {!preview.validZone ? (
              <p className="text-destructive">
                {t("Múi giờ không hợp lệ.", "Invalid IANA time zone.")}
              </p>
            ) : preview.total === 0 ? (
              <p className="text-muted-foreground">
                {t(
                  "Chưa có sự kiện nào chọn chế độ Email hằng ngày.",
                  "No daily email events selected.",
                )}
              </p>
            ) : (
              <p>
                <strong>
                  {preview.digestTime} ({preview.zoneId}):
                </strong>{" "}
                {preview.items.map((item) => t(item.titleVi, item.titleEn)).join(" · ")}
              </p>
            )}
          </div>
        )}
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <Button data-prefs-save disabled={!dirty} onClick={handleSave}>
          <Check className="size-4" />
          {t("Lưu thay đổi", "Save changes")}
        </Button>
        {dirty && (
          <Button variant="outline" onClick={reloadFromServer}>
            {t("Huỷ", "Cancel")}
          </Button>
        )}
        <DemoOnly><Button
          size="sm"
          variant="outline"
          data-prefs-sim-stale
          onClick={simulateStaleConflict}
        >
          {t("Mô phỏng version cũ (409)", "Simulate stale version (409)")}
        </Button></DemoOnly>
        <Button variant="ghost" onClick={() => go("notifications")}>
          {t("Xem thông báo", "View notifications")}
        </Button>
        {savedNotice && (
          <span role="status" data-prefs-saved className="text-xs font-medium text-(--success)">
            {savedNotice}
          </span>
        )}
      </div>
    </div>
  );
}
