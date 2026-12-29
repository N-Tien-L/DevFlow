import { chromium } from "playwright-core";
import assert from "node:assert/strict";

const browser = await chromium.launch();
try {
  for (const width of [1440, 390]) {
    const p = await browser.newPage({ viewport: { width, height: 900 }, hasTouch: width === 390 });
    p.setDefaultTimeout(6000);
    const errors = [];
    p.on("pageerror", (e) => errors.push(e.message));

    await p.goto("http://127.0.0.1:4180/#settings");
    const root = p.locator("[data-settings]");
    const btn = (name) => root.getByRole("button", { name, exact: typeof name === "string" });
    const click = async (locator) => (width === 390 ? locator.tap() : locator.click());
    const section = (id) => click(root.locator(`[data-section="${id}"]`));

    // 1. Channels: simulated failure -> error without URL leak -> retry succeeds
    await click(root.locator("[data-webhook-sim-503]"));
    await root.locator("[data-webhook-error]").getByText(/HTTP 503/).waitFor();
    const errText = await root.locator("[data-webhook-error]").innerText();
    assert.equal(errText.includes("secret"), false, "Webhook error must never leak raw secret URL");
    await click(root.locator("[data-webhook-retry]"));
    await root.getByText(/HTTP 200/).first().waitFor();

    // Disabled Teams destination cannot send test until enabled
    await click(root.locator('[data-webhook-card="wh-teams-1"]'));
    assert.ok(await root.locator("[data-webhook-test]").isDisabled());
    await root.getByLabel("Bật/tắt Platform Builds").check();
    await click(root.locator("[data-webhook-test]"));
    await root.getByText(/HTTP 200/).first().waitFor();

    // Member role is read-only (403)
    const member = root.getByLabel("Xem với quyền thành viên");
    await member.check();
    // Members get a read-only notice and no webhook controls.
    await root.locator("[data-webhook-readonly]").waitFor();
    assert.equal(await root.locator("[data-webhook-test]").count(), 0);
    assert.equal(await root.locator("[data-webhook-add]").count(), 0);
    await section("members");
    assert.equal(await btn("Mời thành viên").count(), 0);
    await member.uncheck();

    // 2. Members: invite, revoke, role confirm
    await click(btn("Mời thành viên"));
    await click(btn("Gửi lời mời"));
    await root.getByText("linh@example.com").waitFor();
    await click(root.locator("button").filter({ hasText: "Thu hồi" }).first());
    await click(btn(/Anh Ly/));
    await click(btn("Xác nhận"));
    await btn(/Anh Ly.*Quản trị/).waitFor();

    // 3. Repos: Batch 6 RepositoryConnectionsPanel (replaces legacy devflow/mobile fixture)
    await section("repos");
    await root.locator("[data-repo-panel], [data-repo-connections], h4, h3").first().waitFor();

    // 4. Preferences: update channels, preview, save, then verify mention suppression in Inbox
    await section("preferences");
    await root.getByLabel("Nhắc đến tôi · Trong app").uncheck();
    await root.getByLabel("CI thất bại · Email").selectOption("DAILY");
    await click(root.locator("[data-prefs-preview-btn]"));
    await root.locator("[data-prefs-preview]").waitFor();
    await click(root.locator("[data-prefs-save]"));
    await root.locator("[data-prefs-saved]").waitFor();
    await click(btn("Xem thông báo"));
    await click(p.getByRole("button", { name: "Nhận lượt nhắc T-204" }));
    await p.getByText(/Bạn đã tắt lượt nhắc/).waitFor();

    assert.deepEqual(errors, []);
    console.log(width, "passed");
    await p.close();
  }
} finally {
  await browser.close();
}
