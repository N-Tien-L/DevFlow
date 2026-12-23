import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import vm from "node:vm";
import { createRequire } from "node:module";
import ts from "typescript";

const require = createRequire(import.meta.url);
const modelPath = path.resolve(import.meta.dirname, "../src/product/notifications-settings/model.ts");

function loadModel() {
  assert.ok(fs.existsSync(modelPath), `Missing model file: ${modelPath}`);
  const source = fs.readFileSync(modelPath, "utf8");
  const { outputText } = ts.transpileModule(source, {
    compilerOptions: {
      module: ts.ModuleKind.CommonJS,
      target: ts.ScriptTarget.ES2022,
      strict: true,
    },
  });
  const mod = { exports: {} };
  const context = vm.createContext({
    module: mod,
    exports: mod.exports,
    require,
    Intl,
    URL,
    Date,
    Math,
    Number,
    String,
    Set,
    Map,
    Array,
    Object,
    Error,
    RegExp,
    JSON,
    console,
  });
  vm.runInContext(outputText, context, { filename: modelPath });
  return mod.exports;
}

const m = loadModel();

let passed = 0;
function test(name, fn) {
  fn();
  passed++;
  console.log(`PASS: ${name}`);
}

// 1. GAP-054: Retry-After delay & idempotency guard
test("GAP-054: computeRetryDelayMs respects Retry-After floor and jitter", () => {
  const noFloor = m.computeRetryDelayMs(0, undefined, () => 0);
  assert.equal(noFloor, 2000);
  const withFloor = m.computeRetryDelayMs(0, 12, () => 0);
  assert.equal(withFloor, 12000);
  const withJitter = m.computeRetryDelayMs(0, 10, () => 1);
  assert.equal(withJitter, 15000);
  const capped = m.computeRetryDelayMs(20, undefined, () => 0);
  assert.equal(capped, 30000);
});

test("GAP-054: createIdempotencyGuard blocks duplicate in-flight or completed writes", () => {
  const guard = m.createIdempotencyGuard();
  assert.equal(guard.tryAcquire("mark-read:n1"), true);
  assert.equal(guard.tryAcquire("mark-read:n1"), false);
  guard.complete("mark-read:n1");
  assert.equal(guard.tryAcquire("mark-read:n1"), false);
  assert.equal(guard.tryAcquire("mark-read:n2"), true);
  guard.fail("mark-read:n2");
  assert.equal(guard.tryAcquire("mark-read:n2"), true);
});

// 2. GAP-047: Inbox load more, authoritative unread, reconnect dedupe, mark retry, link scope
test("GAP-047: reconcileIncomingEvent dedupes eventId and updates authoritative unread only once", () => {
  const initial = m.createInitialInboxState("devflow");
  const baseUnread = initial.authoritativeUnreadCount;
  const incoming = {
    id: "n-new-1",
    eventId: "evt-900",
    workspaceId: "devflow",
    type: "MENTION",
    titleVi: "Xuan Le nhắc bạn",
    titleEn: "Xuan Le mentioned you",
    referenceId: "T-204",
    referenceScope: "core",
    isRead: false,
    createdAt: "2026-12-22T18:00:00Z",
    readAt: null,
  };
  const once = m.reconcileIncomingEvent(initial, incoming);
  assert.equal(once.items.filter((i) => i.eventId === "evt-900").length, 1);
  assert.equal(once.authoritativeUnreadCount, baseUnread + 1);

  // Reconnect replay with same eventId must not duplicate or increment unread
  const twice = m.reconcileIncomingEvent(once, incoming);
  assert.equal(twice.items.filter((i) => i.eventId === "evt-900").length, 1);
  assert.equal(twice.authoritativeUnreadCount, baseUnread + 1);
});

test("GAP-047: appendInboxPage loads more items, dedupes overlaps, and keeps server unread authoritative", () => {
  const initial = m.createInitialInboxState("devflow");
  const overlap = initial.items[0];
  const extra = m.SECOND_PAGE_FIXTURES[0];
  const next = m.appendInboxPage(initial, [overlap, extra], false, 9);
  assert.equal(next.items.filter((i) => i.eventId === overlap.eventId).length, 1);
  assert.ok(next.items.some((i) => i.eventId === extra.eventId));
  assert.equal(next.hasNext, false);
  assert.equal(next.authoritativeUnreadCount, 9);
});

test("GAP-047: markReadFailure records retryable failure and markReadSuccess updates authoritative count", () => {
  const initial = m.createInitialInboxState("devflow");
  const target = initial.items.find((i) => !i.isRead);
  assert.ok(target);
  const failed = m.markReadFailure(initial, target.id, {
    status: 503,
    title: "Service unavailable",
    detail: "Temporary outage",
    retryAfterSeconds: 5,
    retryable: true,
  });
  assert.ok(failed.failedMarkIds.includes(target.id));
  assert.equal(failed.items.find((i) => i.id === target.id).isRead, false);
  assert.equal(failed.authoritativeUnreadCount, initial.authoritativeUnreadCount);

  const recovered = m.markReadSuccess(failed, target.id, initial.authoritativeUnreadCount - 1);
  assert.equal(recovered.failedMarkIds.includes(target.id), false);
  assert.equal(recovered.items.find((i) => i.id === target.id).isRead, true);
  assert.equal(recovered.authoritativeUnreadCount, initial.authoritativeUnreadCount - 1);
});

test("GAP-047: resolveNoticeLink handles archived, cross-workspace, and missing references safely", () => {
  assert.equal(
    m.resolveNoticeLink({ referenceId: "T-208", workspaceId: "devflow", archived: true }, "devflow", new Set(["T-208"])),
    "ARCHIVED",
  );
  assert.equal(
    m.resolveNoticeLink({ referenceId: "T-301", workspaceId: "studio", archived: false }, "devflow", new Set(["T-201"])),
    "CROSS_WORKSPACE",
  );
  assert.equal(
    m.resolveNoticeLink({ referenceId: "T-999", workspaceId: "devflow", archived: false }, "devflow", new Set(["T-201"])),
    "MISSING",
  );
  assert.equal(
    m.resolveNoticeLink({ referenceId: "T-201", workspaceId: "devflow", archived: false }, "devflow", new Set(["T-201"])),
    "OK",
  );
});

// 3. GAP-048: Local unread override never mutates server authoritative unread count
test("GAP-048: toggleLocalUnreadPreview marks local only and preserves authoritativeUnreadCount", () => {
  const initial = m.createInitialInboxState("devflow");
  const readItem = initial.items.find((i) => i.isRead);
  assert.ok(readItem);
  const next = m.toggleLocalUnreadPreview(initial, readItem.id);
  const updated = next.items.find((i) => i.id === readItem.id);
  assert.equal(updated.localUnreadOverride, true);
  assert.equal(updated.isRead, true);
  assert.equal(next.authoritativeUnreadCount, initial.authoritativeUnreadCount);
  assert.equal(m.countLocalUnreadOverrides(next), 1);
});

// 4. GAP-049: Preferences timezone, empty preview, stale version 409, preserve push/DND, board/task mute
test("GAP-049: validatePreferencesDraft rejects invalid zoneId and empty digestTime", () => {
  const prefs = m.createDefaultPreferences();
  const bad = m.validatePreferencesDraft({ ...prefs, zoneId: "Mars/Olympus", digestTime: "" });
  assert.ok(bad.zoneId);
  assert.ok(bad.digestTime);
  const good = m.validatePreferencesDraft(prefs);
  assert.equal(Object.keys(good).length, 0);
});

test("GAP-049: savePreferences returns 409 on stale version and preserves push/DND fields on success", () => {
  const server = {
    ...m.createDefaultPreferences(),
    version: 3,
    pushEnabled: true,
    dndEnabled: true,
    dndStart: "22:00",
    dndEnd: "07:00",
  };
  const staleDraft = {
    ...server,
    version: 2,
    zoneId: "Asia/Tokyo",
  };
  const conflict = m.savePreferences(server, staleDraft);
  assert.equal(conflict.ok, false);
  assert.equal(conflict.problem.status, 409);

  const freshDraft = {
    version: 3,
    zoneId: "Asia/Tokyo",
    digestTime: "09:15",
    channels: {
      ...server.channels,
      CI_FAILURE: { inApp: true, email: "DAILY" },
    },
    // intentionally omit push/DND to simulate older form payload
  };
  const saved = m.savePreferences(server, freshDraft);
  assert.equal(saved.ok, true);
  assert.equal(saved.preferences.version, 4);
  assert.equal(saved.preferences.zoneId, "Asia/Tokyo");
  assert.equal(saved.preferences.pushEnabled, true);
  assert.equal(saved.preferences.dndEnabled, true);
  assert.equal(saved.preferences.dndStart, "22:00");
  assert.equal(saved.preferences.dndEnd, "07:00");
});

test("GAP-049: buildDigestPreview returns empty when no category uses DAILY", () => {
  const prefs = m.createDefaultPreferences();
  for (const key of Object.keys(prefs.channels)) {
    prefs.channels[key] = { ...prefs.channels[key], email: "OFF" };
  }
  const preview = m.buildDigestPreview(prefs);
  assert.equal(preview.total, 0);
  assert.equal(preview.items.length, 0);
});

test("GAP-049: board mute cascades to task effectiveMuted without erasing task preference", () => {
  let mutes = m.toggleMute({}, "devflow", "BOARD", "platform", true);
  const effective1 = m.resolveEffectiveMute(mutes, "devflow", "platform", "T-201");
  assert.equal(effective1.effectiveMuted, true);
  assert.equal(effective1.source, "BOARD");

  mutes = m.toggleMute(mutes, "devflow", "BOARD", "platform", false);
  const effective2 = m.resolveEffectiveMute(mutes, "devflow", "platform", "T-201");
  assert.equal(effective2.effectiveMuted, false);
  assert.equal(effective2.source, "NONE");

  mutes = m.toggleMute(mutes, "devflow", "TASK", "T-201", true);
  const effective3 = m.resolveEffectiveMute(mutes, "devflow", "platform", "T-201");
  assert.equal(effective3.effectiveMuted, true);
  assert.equal(effective3.source, "TASK");
});

// 5. GAP-050: Webhook CRUD, masking, URL leak prevention, event families, RBAC 403
test("GAP-050: maskWebhookUrl masks secret path and rejects unsafe URLs", () => {
  const masked = m.maskWebhookUrl("https://hooks.slack.com/services/T000/B111/secretToken9876");
  assert.ok(masked.startsWith("https://hooks.slack.com/"));
  assert.ok(masked.includes("…"));
  assert.ok(masked.includes("****9876"));
  assert.equal(masked.includes("secretToken"), false);
  assert.equal(m.isMaskedWebhookUrl(masked), true);
  assert.throws(() => m.maskWebhookUrl("http://insecure.example.com/hook/1234"));
  assert.throws(() => m.maskWebhookUrl("https://hooks.slack.com/services/a/b?token=secret"));
});

test("GAP-050: sanitizeErrorForWebhook never leaks raw credential URL", () => {
  const raw = "https://discord.com/api/webhooks/12345/super-secret-xyz";
  const safe = m.sanitizeErrorForWebhook(`POST ${raw} failed with HTTP 503`, raw);
  assert.equal(safe.includes("super-secret-xyz"), false);
  assert.ok(safe.includes("[redacted-webhook-url]"));
});

test("GAP-050: create/update/disable/delete/test webhook enforce OWNER/ADMIN and keep URL on metadata update", () => {
  const state = m.createInitialWebhookState("devflow");
  const denied = m.createWebhook(state, "MEMBER", {
    label: "Nope",
    platform: "SLACK",
    url: "https://hooks.slack.com/services/A/B/secret1234",
    events: ["CI_FAILURE"],
    enabled: true,
  });
  assert.equal(denied.ok, false);
  assert.equal(denied.problem.status, 403);

  const created = m.createWebhook(state, "OWNER", {
    label: "Release Alerts",
    platform: "DISCORD",
    url: "https://discord.com/api/webhooks/99/tokenAbcd",
    events: ["CI_FAILURE", "PR_OPENED", "PR_MERGED", "DEADLINE_RISK"],
    enabled: true,
  });
  assert.equal(created.ok, true);
  assert.equal(created.destination.maskedUrl.includes("tokenAbcd"), false);
  assert.equal(created.destination.maskedUrl.includes("****Abcd"), true);

  // Metadata-only update without url preserves maskedUrl
  const updated = m.updateWebhook(created.state, "ADMIN", created.destination.id, {
    label: "Release Alerts v2",
    platform: "DISCORD",
    events: ["PR_MERGED", "DEADLINE_RISK"],
    enabled: false,
  });
  assert.equal(updated.ok, true);
  assert.equal(updated.destination.label, "Release Alerts v2");
  assert.equal(updated.destination.enabled, false);
  assert.equal(updated.destination.maskedUrl, created.destination.maskedUrl);

  const disabledTest = m.testWebhookDelivery(updated.state, "OWNER", created.destination.id, true);
  assert.equal(disabledTest.ok, false);
  assert.equal(disabledTest.problem.status, 400);

  const reEnabled = m.updateWebhook(updated.state, "OWNER", created.destination.id, {
    label: "Release Alerts v2",
    platform: "DISCORD",
    events: ["PR_MERGED", "DEADLINE_RISK"],
    enabled: true,
  });
  assert.equal(reEnabled.ok, true);

  const failedTest = m.testWebhookDelivery(
    reEnabled.state,
    "OWNER",
    created.destination.id,
    true,
    "https://discord.com/api/webhooks/99/tokenAbcd",
    503,
  );
  assert.equal(failedTest.ok, false);
  assert.equal(failedTest.problem.status, 503);
  assert.equal(failedTest.problem.detail.includes("tokenAbcd"), false);

  const deleted = m.deleteWebhook(updated.state, "OWNER", created.destination.id);
  assert.equal(deleted.ok, true);
  assert.equal(deleted.state.destinations.some((d) => d.id === created.destination.id), false);
});

test("GAP-050: workspace webhook isolation keeps devflow and studio separate", () => {
  const devflowState = m.createInitialWebhookState("devflow");
  const studioState = m.createInitialWebhookState("studio");
  assert.ok(devflowState.destinations.length > 0);
  assert.equal(studioState.destinations.length, 0);
});

console.log(`\nALL ${passed}/${passed} BATCH-8 MODEL TESTS PASSED`);
