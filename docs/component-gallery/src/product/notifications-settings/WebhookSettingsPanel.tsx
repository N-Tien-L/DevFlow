import { useRef, useState } from "react";
import {
  CircleCheck,
  Pencil,
  Plus,
  Radio,
  Send,
  Shield,
  Trash2,
  XCircle,
} from "lucide-react";
import { Button } from "@/components/ui/button";
import { DemoOnly } from "@/product/demo-mode";
import { useGallery } from "@/gallery";
import { cn } from "@/lib/utils";
import {
  CHAT_WEBHOOK_EVENT_FAMILIES,
  CHAT_WEBHOOK_PLATFORMS,
  MAX_WEBHOOK_DESTINATIONS,
  createIdempotencyGuard,
  createInitialWebhookState,
  createWebhook,
  deleteWebhook,
  formatProblemMessage,
  testWebhookDelivery,
  updateWebhook,
  type AsyncProblemDetail,
  type ChatWebhookDestination,
  type ChatWebhookEventFamily,
  type ChatWebhookPlatform,
  type WebhookState,
  type WorkspaceRole,
} from "./model";

const field = "min-h-10 min-w-0 max-w-full rounded-lg border bg-background px-3 text-sm";
const panel = "min-w-0 overflow-hidden rounded-xl border bg-card";
const row = "flex flex-wrap items-center justify-between gap-3 p-4";

const PLATFORM_LABELS: Record<ChatWebhookPlatform, string> = {
  SLACK: "Slack",
  DISCORD: "Discord",
  TEAMS: "Microsoft Teams",
};

const EVENT_LABELS: Record<ChatWebhookEventFamily, [string, string]> = {
  CI_FAILURE: ["CI thất bại", "CI failure"],
  PR_OPENED: ["Mở PR", "PR opened"],
  PR_MERGED: ["Gộp PR", "PR merged"],
  DEADLINE_RISK: ["Rủi ro hạn chót", "Deadline risk"],
};

export function WebhookSettingsPanel({
  workspaceId,
  role,
  onSimulateExternalFailure,
  onConsumeExternalFailure,
}: {
  workspaceId: string;
  role: WorkspaceRole;
  onSimulateExternalFailure?: boolean;
  onConsumeExternalFailure?: () => void;
}) {
  const { t, lang, notify } = useGallery();
  const isReadOnly = role === "MEMBER";
  const [state, setState] = useState<WebhookState>(() =>
    createInitialWebhookState(workspaceId),
  );
  const [selectedId, setSelectedId] = useState<string>(
    () => createInitialWebhookState(workspaceId).destinations[0]?.id ?? "",
  );
  const [editing, setEditing] = useState<"create" | string | null>(null);
  const [confirmDeleteId, setConfirmDeleteId] = useState<string | null>(null);
  const [problem, setProblem] = useState<AsyncProblemDetail | null>(null);
  const [statusMessage, setStatusMessage] = useState("");
  const [deliveryLog, setDeliveryLog] = useState<
    Array<{ id: string; destLabel: string; ok: boolean; status: number; detail?: string }>
  >([]);
  const errorRef = useRef<HTMLDivElement>(null);
  const idempotency = useRef(createIdempotencyGuard());

  // Form draft
  const [label, setLabel] = useState("");
  const [platform, setPlatform] = useState<ChatWebhookPlatform>("SLACK");
  const [urlInput, setUrlInput] = useState("");
  const [events, setEvents] = useState<ChatWebhookEventFamily[]>(["CI_FAILURE"]);
  const [enabled, setEnabled] = useState(true);

  const selected: ChatWebhookDestination | undefined =
    state.destinations.find((d) => d.id === selectedId) ?? state.destinations[0];

  function focusError(next: AsyncProblemDetail) {
    setProblem(next);
    setStatusMessage("");
    requestAnimationFrame(() => errorRef.current?.focus());
  }

  function startCreate() {
    setEditing("create");
    setLabel("");
    setPlatform("SLACK");
    setUrlInput("");
    setEvents(["CI_FAILURE"]);
    setEnabled(true);
    setProblem(null);
    setConfirmDeleteId(null);
  }

  function startEdit(dest: ChatWebhookDestination) {
    setEditing(dest.id);
    setLabel(dest.label);
    setPlatform(dest.platform);
    setUrlInput(""); // Empty = preserve stored URL on metadata-only update
    setEvents([...dest.events]);
    setEnabled(dest.enabled);
    setProblem(null);
    setConfirmDeleteId(null);
  }

  function toggleEvent(ev: ChatWebhookEventFamily) {
    setEvents((prev) =>
      prev.includes(ev) ? prev.filter((item) => item !== ev) : [...prev, ev],
    );
  }

  function submitForm(e: React.FormEvent) {
    e.preventDefault();
    const res =
      editing === "create"
        ? createWebhook(state, role, { label, platform, url: urlInput, events, enabled })
        : updateWebhook(state, role, editing!, {
            label,
            platform,
            url: urlInput.trim() ? urlInput : undefined,
            events,
            enabled,
          });
    if (!res.ok) {
      focusError(res.problem);
      return;
    }
    setState(res.state);
    setSelectedId(res.destination.id);
    setEditing(null);
    setUrlInput("");
    setProblem(null);
    setStatusMessage(
      t(
        editing === "create" ? "Đã thêm đích webhook (URL đã được che)." : "Đã cập nhật đích webhook.",
        editing === "create" ? "Webhook destination added (URL masked)." : "Webhook destination updated.",
      ),
    );
  }

  function handleToggleEnabled(dest: ChatWebhookDestination) {
    const res = updateWebhook(state, role, dest.id, {
      label: dest.label,
      platform: dest.platform,
      events: dest.events,
      enabled: !dest.enabled,
    });
    if (!res.ok) {
      focusError(res.problem);
      return;
    }
    setState(res.state);
    setProblem(null);
  }

  function handleToggleEventInline(dest: ChatWebhookDestination, ev: ChatWebhookEventFamily) {
    const nextEvents = dest.events.includes(ev)
      ? dest.events.filter((x) => x !== ev)
      : [...dest.events, ev];
    const res = updateWebhook(state, role, dest.id, {
      label: dest.label,
      platform: dest.platform,
      events: nextEvents,
      enabled: dest.enabled,
    });
    if (!res.ok) {
      focusError(res.problem);
      return;
    }
    setState(res.state);
    setProblem(null);
  }

  function handleDelete(destId: string) {
    const res = deleteWebhook(state, role, destId);
    if (!res.ok) {
      focusError(res.problem);
      return;
    }
    setState(res.state);
    setConfirmDeleteId(null);
    if (selectedId === destId) {
      setSelectedId(res.state.destinations[0]?.id ?? "");
    }
    setProblem(null);
    setStatusMessage(t("Đã xoá đích webhook.", "Webhook destination deleted."));
  }

  function handleTest(
    dest: ChatWebhookDestination,
    simulateFailure: boolean,
    statusCode: 503 | 429 = 503,
  ) {
    const key = `test:${dest.id}:${deliveryLog.length}:${simulateFailure}`;
    if (!idempotency.current.tryAcquire(key)) return;
    const rawFake = `https://hooks.example.com/secret/${dest.id}`;
    const fail = simulateFailure || Boolean(onSimulateExternalFailure);
    if (onSimulateExternalFailure) onConsumeExternalFailure?.();
    const res = testWebhookDelivery(
      state,
      role,
      dest.id,
      fail,
      rawFake,
      statusCode,
    );
    if (!res.ok) {
      idempotency.current.fail(key);
      setState((prev) => ({
        ...prev,
        destinations: prev.destinations.map((d) =>
          d.id === dest.id
            ? {
                ...d,
                circuitBreakerState: statusCode === 503 ? "OPEN" : d.circuitBreakerState,
                lastTestOutcome: "FAILED",
                lastTestStatus: res.problem.status,
              }
            : d,
        ),
      }));
      setDeliveryLog((prev) => [
        {
          id: `${Date.now()}-${prev.length}`,
          destLabel: dest.label,
          ok: false,
          status: res.problem.status,
          detail: res.problem.detail,
        },
        ...prev,
      ]);
      focusError(res.problem);
      notify(`${dest.label} · Gửi thất bại`, `${dest.label} · Delivery failed`, true);
      return;
    }
    idempotency.current.complete(key);
    setState(res.state);
    setProblem(null);
    setDeliveryLog((prev) => [
      {
        id: `${Date.now()}-${prev.length}`,
        destLabel: dest.label,
        ok: true,
        status: 200,
      },
      ...prev,
    ]);
    setStatusMessage(
      t(
        `Đã gửi thử tới ${dest.label} (HTTP 200).`,
        `Test delivered to ${dest.label} (HTTP 200).`,
      ),
    );
    notify(`${dest.label} · Gửi thành công`, `${dest.label} · Delivered`, false);
  }

  return (
    <div data-webhook-panel className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <p className="text-xs text-muted-foreground">
          {t(
            `${state.destinations.length}/${MAX_WEBHOOK_DESTINATIONS} đích · URL webhook luôn được che khi hiển thị.`,
            `${state.destinations.length}/${MAX_WEBHOOK_DESTINATIONS} destinations · Webhook URLs are always masked.`,
          )}
        </p>
        {!isReadOnly && (
          <Button size="sm" data-webhook-add disabled={state.destinations.length >= MAX_WEBHOOK_DESTINATIONS} onClick={startCreate}>
            <Plus className="size-4" />
            {t("Thêm webhook", "Add webhook")}
          </Button>
        )}
      </div>

      {isReadOnly && (
        <p
          role="status"
          data-webhook-readonly
          className="flex items-center gap-2 rounded-lg bg-muted p-3 text-sm"
        >
          <Shield className="size-4 shrink-0" />
          {t(
            "Cần quyền Quản trị hoặc Chủ workspace để thay đổi webhook.",
            "Owner or Admin role is required to manage webhooks.",
          )}
        </p>
      )}

      {problem && (
        <div
          ref={errorRef}
          tabIndex={-1}
          role="alert"
          data-webhook-error
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-destructive/40 bg-destructive/5 p-3 text-sm text-destructive outline-none focus-visible:ring-2 focus-visible:ring-destructive"
        >
          <span>{formatProblemMessage(problem, lang)}</span>
          {problem.retryable && selected && !isReadOnly && (
            <Button
              size="sm"
              variant="outline"
              data-webhook-retry
              onClick={() => handleTest(selected, false)}
            >
              {t("Thử lại đúng đích", "Retry target")}
            </Button>
          )}
        </div>
      )}

      {statusMessage && (
        <p role="status" className="text-xs font-medium text-(--success)">
          {statusMessage}
        </p>
      )}

      {editing && !isReadOnly && (
        <form
          data-webhook-form
          onSubmit={submitForm}
          className={cn(panel, "space-y-3 p-4")}
        >
          <h4 className="font-bold">
            {editing === "create"
              ? t("Thêm đích webhook mới", "Add webhook destination")
              : t("Chỉnh sửa đích webhook", "Edit webhook destination")}
          </h4>
          <div className="grid gap-3 @min-[38rem]:grid-cols-2">
            <label className="grid gap-1 text-xs font-semibold">
              {t("Nhãn đích", "Label")}
              <input
                className={field}
                data-webhook-label
                maxLength={80}
                value={label}
                onChange={(e) => setLabel(e.target.value)}
                placeholder={t("VD: Kênh cảnh báo backend", "e.g. Backend alerts")}
              />
            </label>
            <label className="grid gap-1 text-xs font-semibold">
              {t("Nhà cung cấp", "Provider")}
              <select
                className={field}
                data-webhook-platform
                value={platform}
                onChange={(e) => setPlatform(e.target.value as ChatWebhookPlatform)}
              >
                {CHAT_WEBHOOK_PLATFORMS.map((p) => (
                  <option key={p} value={p}>
                    {PLATFORM_LABELS[p]}
                  </option>
                ))}
              </select>
            </label>
          </div>
          <label className="grid gap-1 text-xs font-semibold">
            {editing === "create"
              ? t("URL webhook (https://)", "Webhook URL (https://)")
              : t("Thay URL (để trống để giữ URL đã lưu)", "Replace URL (leave blank to keep stored URL)")}
            <input
              type="url"
              className={field}
              data-webhook-url
              value={urlInput}
              onChange={(e) => setUrlInput(e.target.value)}
              placeholder="https://hooks.slack.com/services/T000/B111/fakeToken1234"
            />
          </label>
          <fieldset className="space-y-2">
            <legend className="text-xs font-semibold">
              {t("Loại sự kiện nhận", "Subscribed events")}
            </legend>
            <div className="flex flex-wrap gap-3">
              {CHAT_WEBHOOK_EVENT_FAMILIES.map((ev) => (
                <label key={ev} className="flex min-h-9 items-center gap-2 text-xs">
                  <input
                    type="checkbox"
                    className="size-4 accent-primary"
                    checked={events.includes(ev)}
                    onChange={() => toggleEvent(ev)}
                    data-webhook-form-event={ev}
                  />
                  {t(EVENT_LABELS[ev][0], EVENT_LABELS[ev][1])}
                </label>
              ))}
            </div>
          </fieldset>
          <label className="flex min-h-9 items-center gap-2 text-xs font-semibold">
            <input
              type="checkbox"
              className="size-4 accent-primary"
              checked={enabled}
              onChange={(e) => setEnabled(e.target.checked)}
            />
            {t("Bật đích ngay khi lưu", "Enable destination on save")}
          </label>
          <div className="flex flex-wrap gap-2">
            <Button type="submit" size="sm" data-webhook-save>
              {t("Lưu webhook", "Save webhook")}
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              onClick={() => {
                setEditing(null);
                setProblem(null);
              }}
            >
              {t("Huỷ", "Cancel")}
            </Button>
          </div>
        </form>
      )}

      {state.destinations.length === 0 ? (
        <div className={cn(panel, "p-6 text-center text-sm text-muted-foreground")}>
          {t(
            "Workspace này chưa có đích webhook nào.",
            "This workspace has no webhook destinations yet.",
          )}
        </div>
      ) : (
        <>
          <div className="grid gap-2 @min-[35rem]:grid-cols-3">
            {state.destinations.map((dest) => {
              const active = selected?.id === dest.id;
              return (
                <button
                  key={dest.id}
                  type="button"
                  aria-pressed={active}
                  data-webhook-card={dest.id}
                  onClick={() => setSelectedId(dest.id)}
                  className={cn(
                    panel,
                    "flex flex-col gap-1 p-3 text-left hover:bg-muted",
                    active && "border-primary bg-primary/5 ring-1 ring-primary",
                  )}
                >
                  <div className="flex w-full items-center justify-between gap-2">
                    <strong className="truncate text-sm">{PLATFORM_LABELS[dest.platform]}</strong>
                    <span
                      className={cn(
                        "text-xs font-bold",
                        dest.enabled ? "text-(--success)" : "text-muted-foreground",
                      )}
                    >
                      {dest.enabled ? t("Đang bật", "On") : t("Đã tắt", "Off")}
                    </span>
                  </div>
                  <span className="truncate text-xs text-muted-foreground">{dest.label}</span>
                  <span className="font-mono text-[11px] text-muted-foreground truncate">
                    {dest.maskedUrl}
                  </span>
                </button>
              );
            })}
          </div>

          {selected && (
            <div className={panel} data-webhook-detail={selected.id}>
              <div className={cn(row, "border-b")}>
                <div className="min-w-0">
                  <h4 className="font-bold wrap-anywhere">{selected.label}</h4>
                  <p className="mt-1 font-mono text-xs text-muted-foreground wrap-anywhere">
                    {PLATFORM_LABELS[selected.platform]} · {selected.maskedUrl} ·{" "}
                    {selected.circuitBreakerState === "CLOSED" ? t("Đang gửi bình thường", "Sending normally")
                      : selected.circuitBreakerState === "OPEN" ? t("Tạm ngừng gửi do lỗi liên tiếp", "Paused after repeated failures")
                      : t("Đang thử gửi lại", "Trying again")}
                  </p>
                </div>
                <div className="flex flex-wrap items-center gap-2">
                  <label className="flex min-h-9 items-center gap-2 text-xs font-semibold">
                    <input
                      type="checkbox"
                      className="size-4 accent-primary"
                      aria-label={t("Bật/tắt " + selected.label, "Toggle " + selected.label)}
                      checked={selected.enabled}
                      disabled={isReadOnly}
                      onChange={() => handleToggleEnabled(selected)}
                    />
                    {selected.enabled ? t("Đang bật", "Enabled") : t("Đã tắt", "Disabled")}
                  </label>
                  {!isReadOnly && (
                    <>
                      <Button
                        size="sm"
                        variant="outline"
                        data-webhook-edit
                        onClick={() => startEdit(selected)}
                      >
                        <Pencil className="size-3.5" />
                        {t("Sửa", "Edit")}
                      </Button>
                      <Button
                        size="sm"
                        variant="outline"
                        className="text-destructive"
                        data-webhook-delete
                        onClick={() => setConfirmDeleteId(selected.id)}
                      >
                        <Trash2 className="size-3.5" />
                        {t("Xoá", "Delete")}
                      </Button>
                    </>
                  )}
                </div>
              </div>

              {confirmDeleteId === selected.id && !isReadOnly && (
                <div
                  role="alertdialog"
                  aria-label={t("Xác nhận xoá webhook", "Confirm webhook deletion")}
                  className={cn(row, "border-b bg-destructive/5")}
                >
                  <span className="text-xs font-medium">
                    {t(
                      `Xoá đích "${selected.label}"? Không thể hoàn tác.`,
                      `Delete destination "${selected.label}"? This cannot be undone.`,
                    )}
                  </span>
                  <div className="flex gap-2">
                    <Button
                      size="sm"
                      variant="destructive"
                      data-webhook-confirm-delete
                      onClick={() => handleDelete(selected.id)}
                    >
                      {t("Xác nhận xoá", "Confirm delete")}
                    </Button>
                    <Button
                      size="sm"
                      variant="outline"
                      onClick={() => setConfirmDeleteId(null)}
                    >
                      {t("Huỷ", "Cancel")}
                    </Button>
                  </div>
                </div>
              )}

              <div className="grid gap-5 p-4 @min-[42rem]:grid-cols-[1.2fr_1fr]">
                <div className="space-y-3">
                  <div>
                    <h4 className="mb-2 text-xs font-bold uppercase tracking-wide text-muted-foreground">
                      {t("Sự kiện đã đăng ký", "Subscribed event families")}
                    </h4>
                    <div className="flex flex-wrap gap-3">
                      {CHAT_WEBHOOK_EVENT_FAMILIES.map((ev) => (
                        <label key={ev} className="flex min-h-9 items-center gap-2 text-xs">
                          <input
                            type="checkbox"
                            className="size-4 accent-primary"
                            checked={selected.events.includes(ev)}
                            disabled={isReadOnly}
                            data-webhook-event={ev}
                            onChange={() => handleToggleEventInline(selected, ev)}
                          />
                          {t(EVENT_LABELS[ev][0], EVENT_LABELS[ev][1])}
                        </label>
                      ))}
                    </div>
                  </div>
                  <div className="space-y-1.5 rounded-lg border-l-4 border-destructive bg-muted/60 p-3 text-xs">
                    <div className="flex items-center gap-2 font-bold">
                      <Radio className="size-4" />
                      DevFlow · {PLATFORM_LABELS[selected.platform]}
                    </div>
                    <p className="font-bold text-destructive">
                      {t("CI #882 thất bại", "CI #882 failed")} · PR #142
                    </p>
                    <p className="text-muted-foreground">devflow/web · T-201</p>
                  </div>
                  <div className="flex flex-wrap gap-2">
                    <Button
                      size="sm"
                      disabled={!selected.enabled || isReadOnly}
                      data-webhook-test
                      onClick={() => handleTest(selected, false)}
                    >
                      <Send className="size-3.5" />
                      {selected.lastTestOutcome === "FAILED"
                        ? t("Thử lại", "Retry")
                        : t("Gửi thử", "Test delivery")}
                    </Button>
                    {!isReadOnly && (
                      <>
                        <DemoOnly><Button
                          size="sm"
                          variant="outline"
                          disabled={!selected.enabled}
                          data-webhook-sim-503
                          onClick={() => handleTest(selected, true, 503)}
                        >
                          {t("Mô phỏng lỗi 503", "Simulate 503")}
                        </Button></DemoOnly>
                        <DemoOnly><Button
                          size="sm"
                          variant="outline"
                          disabled={!selected.enabled}
                          data-webhook-sim-429
                          onClick={() => handleTest(selected, true, 429)}
                        >
                          {t("Mô phỏng 429", "Simulate 429")}
                        </Button></DemoOnly>
                      </>
                    )}
                  </div>
                </div>

                <div>
                  <h4 className="mb-2 text-xs font-bold uppercase tracking-wide text-muted-foreground">
                    {t("Kết quả gửi thử trong phiên này", "Test results in this session")}
                  </h4>
                  {deliveryLog.length === 0 ? (
                    <p className="text-xs text-muted-foreground">
                      {t("Chưa có lần gửi thử nào trong phiên.", "No test deliveries in this session yet.")}
                    </p>
                  ) : (
                    <ol aria-live="polite" className="max-h-56 divide-y overflow-auto">
                      {deliveryLog.map((entry) => (
                        <li key={entry.id} className="flex items-start gap-2 py-2.5 text-xs">
                          {entry.ok ? (
                            <CircleCheck className="mt-0.5 size-4 shrink-0 text-(--success)" />
                          ) : (
                            <XCircle className="mt-0.5 size-4 shrink-0 text-destructive" />
                          )}
                          <div className="min-w-0 flex-1">
                            <b className="block truncate">{entry.destLabel}</b>
                            <span className="text-muted-foreground">HTTP {entry.status}</span>
                            {entry.detail && (
                              <p className="mt-0.5 break-words text-destructive">{entry.detail}</p>
                            )}
                          </div>
                        </li>
                      ))}
                    </ol>
                  )}
                </div>
              </div>
            </div>
          )}
        </>
      )}
    </div>
  );
}
