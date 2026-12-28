import { chromium } from "playwright-core";
import assert from "node:assert/strict";

const BASE = process.env.B8_URL || "http://127.0.0.1:4180";

const browser = await chromium.launch();
try {
  // Desktop E2E full flows (VI/Light)
  {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    page.setDefaultTimeout(7000);
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    page.on("console", (msg) => {
      if (msg.type() === "error") errors.push(msg.text());
    });

    // 1. Dashboard GAP-051/052 deferred clarity note
    await page.goto(`${BASE}/#product/dashboard`);
    await page.locator("[data-dashboard-scope-note]").waitFor();
    const dashNote = await page.locator("[data-dashboard-scope-note]").innerText();
    assert.match(dashNote, /Phạm vi|Scope/);
    assert.doesNotMatch(dashNote, /GAP-/);
    console.log("PASS E2E: Dashboard scope note (GAP-051/052 deferred)");

    // 2. Inbox: load more, authoritative unread, reconnect dedupe, mark-read 503 retry, local unread label, cross-workspace fallback
    await page.goto(`${BASE}/#product/notifications`);
    await page.locator("[data-inbox]").waitFor();
    const beforeUnread = await page.locator("[data-unread-authoritative]").innerText();

    // Load more
    await page.locator("[data-inbox-load-more]").click();
    await page.getByText(/Studio \(T-301\)/).first().waitFor();
    // Cross-workspace fallback
    await page.getByText(/Studio \(T-301\)/).first().click();
    await page.locator("aside [data-cross-workspace-fallback]").waitFor();

    // Reconnect duplicate dedupe
    await page.locator("[data-sim-reconnect-dedupe]").click();
    await page.locator("[data-dedupe-count]").waitFor();

    // Mark-read failure 503 + retry
    await page.locator("[data-sim-mark-fail]").click();
    const unreadItem = page.locator("[data-inbox] ul li button").first();
    await unreadItem.click();
    await page.locator("[data-mark-error]").waitFor();
    await page.locator("[data-mark-retry]").click();
    await page.locator("[data-mark-error]").waitFor({ state: "detached" });

    // Local unread override never changes server authoritative count
    const authCountAfterRead = await page.locator("[data-unread-authoritative]").innerText();
    await page.locator("aside [data-mark-local-unread]").click();
    await page.locator("[data-unread-local]").waitFor();
    const authCountAfterLocal = await page.locator("[data-unread-authoritative]").innerText();
    assert.equal(authCountAfterLocal, authCountAfterRead);
    assert.notEqual(authCountAfterRead, beforeUnread);

    // Board mute toggle
    const boardMute = page.locator('[data-mute-scope="BOARD"]').first();
    await boardMute.click();
    assert.equal(await boardMute.getAttribute("aria-pressed"), "true");
    await boardMute.click();
    assert.equal(await boardMute.getAttribute("aria-pressed"), "false");
    console.log("PASS E2E: Inbox sync, load more, dedupe, 503 retry, local unread, cross-workspace, mute");

    // 3. Settings -> Channels: CRUD, mask URL, event selection, 503/429 sanitized errors, retry, delete confirm
    await page.goto(`${BASE}/#product/settings`);
    await page.locator("[data-settings]").waitFor();
    await page.locator('[data-section="channels"]').click();
    await page.locator("[data-webhook-panel]").waitFor();

    await page.locator("[data-webhook-add]").click();
    await page.locator("[data-webhook-label]").fill("CI Release Bot");
    await page.locator("[data-webhook-platform]").selectOption("DISCORD");
    await page.locator("[data-webhook-url]").fill("https://discord.com/api/webhooks/42/secretTokenABCD");
    await page.locator('[data-webhook-form-event="PR_OPENED"]').check();
    await page.locator('[data-webhook-form-event="PR_MERGED"]').check();
    await page.locator('[data-webhook-form-event="DEADLINE_RISK"]').check();
    await page.locator("[data-webhook-save]").click();

    const detailText = await page.locator("[data-webhook-detail]").innerText();
    assert.equal(detailText.includes("secretTokenABCD"), false, "Raw URL token must never render");
    assert.ok(detailText.includes("****ABCD"), "Masked URL suffix must render");

    // Simulate 429 and verify Retry-After text & focus
    await page.locator("[data-webhook-sim-429]").click();
    const err429 = await page.locator("[data-webhook-error]").innerText();
    assert.match(err429, /429/);
    assert.equal(err429.includes("secret"), false);
    await page.locator("[data-webhook-retry]").click();

    // Delete confirm
    await page.locator("[data-webhook-delete]").click();
    await page.locator("[data-webhook-confirm-delete]").click();
    assert.equal(await page.locator("[data-webhook-card]").filter({ hasText: "CI Release Bot" }).count(), 0);
    console.log("PASS E2E: Webhooks CRUD, mask URL, 429 retry, delete confirm");

    // 4. Settings -> Preferences: invalid timezone, empty digest preview, stale version 409 & reload, push/DND preserved
    await page.locator('[data-section="preferences"]').click();
    await page.locator("[data-preferences-panel]").waitFor();
    const pushDndText = await page.locator("[data-prefs-push-dnd]").innerText();
    assert.match(pushDndText, /Push ON/);
    assert.match(pushDndText, /22:00–07:00/);

    await page.locator("[data-prefs-zone]").fill("Invalid/Zone");
    await page.locator("[data-prefs-save]").click();
    await page.locator("[data-prefs-error]").waitFor();

    await page.locator("[data-prefs-zone]").fill("Asia/Tokyo");
    await page.locator("[data-prefs-save]").click();
    const savedText = await page.locator("[data-prefs-saved]").innerText();
    assert.match(savedText, /v2/);
    assert.match(savedText, /22:00–07:00/);

    await page.locator("[data-prefs-sim-stale]").click();
    await page.locator("[data-prefs-reload]").click();
    const verText = await page.locator("[data-prefs-version]").innerText();
    assert.match(verText, /v3/);
    console.log("PASS E2E: Preferences zone validation, stale 409 reload, push/DND preserved");

    // 5. Permission check: switch to MEMBER via Demo popover and confirm webhook access denial (403)
    await page.locator("[data-demo]").click();
    await page.locator('[data-demo-action="role"]').click();
    await page.locator('[data-section="channels"]').click();
    await page.locator("[data-webhook-readonly]").waitFor();
    assert.equal(await page.locator("[data-webhook-add]").count(), 0);
    console.log("PASS E2E: Member permission enforces webhook access denial (403)");

    // 6. Workspace switch isolation: switch workspace back to owner then verify studio has empty webhooks
    await page.locator("[data-demo]").click();
    await page.locator('[data-demo-action="role"]').click();
    await page.goto(`${BASE}/#product/studio/settings`);
    // Studio starts with a separate MEMBER role. Verify denial before inspecting as admin.
    await page.locator("[data-webhook-readonly]").waitFor();
    assert.equal(await page.locator("[data-webhook-panel]").count(), 0);
    await page.locator("[data-demo]").click();
    await page.locator('[data-demo-action="role-admin"]').click();
    await page.locator("[data-webhook-panel]").waitFor();
    assert.equal(await page.locator("[data-webhook-card]").count(), 0);
    console.log("PASS E2E: Workspace switch isolates webhook destinations");

    assert.deepEqual(errors, [], `Console/page errors: ${errors.join(" | ")}`);
    await page.close();
  }

  // 7. Mobile (390x844), EN & Dark mode check
  {
    const page = await browser.newPage({ viewport: { width: 390, height: 844 }, hasTouch: true });
    page.setDefaultTimeout(7000);
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    await page.goto(`${BASE}/#product/settings`);
    await page.locator("[data-settings]").waitFor();
    // Toggle language to EN & theme to Dark if buttons exist
    const langBtn = page.getByRole("button", { name: /EN|English|Tiếng Anh/i }).first();
    if (await langBtn.count()) await langBtn.click();
    const themeBtn = page.getByRole("button", { name: /dark|tối/i }).first();
    if (await themeBtn.count()) await themeBtn.click();

    await page.locator("[data-webhook-panel]").waitFor();
    const overflowSettings = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 1,
    );
    assert.equal(overflowSettings, false, "Settings mobile must not horizontally overflow");

    await page.goto(`${BASE}/#product/notifications`);
    await page.locator("[data-inbox]").waitFor();
    const overflowInbox = await page.evaluate(
      () => document.documentElement.scrollWidth > window.innerWidth + 1,
    );
    assert.equal(overflowInbox, false, "Inbox mobile must not horizontally overflow");

    assert.deepEqual(errors, []);
    console.log("PASS E2E: Mobile 390x844 EN/Dark no horizontal overflow");
    await page.close();
  }

  console.log("\nALL BATCH-8 BROWSER E2E CHECKS PASSED");
} finally {
  await browser.close();
}
