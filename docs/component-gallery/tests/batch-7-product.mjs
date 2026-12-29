import assert from "node:assert/strict";
import { chromium } from "playwright-core";

const BASE = process.env.B7_URL ?? "http://127.0.0.1:4187";
const consoleErrors = [];
const pageErrors = [];
const externalRequests = [];

const browser = await chromium.launch({ headless: true });

try {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();

  page.on("console", (msg) => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  page.on("pageerror", (err) => pageErrors.push(String(err)));
  page.on("request", (req) => {
    const url = req.url();
    if (!url.startsWith("http://127.0.0.1:") && !url.startsWith("data:") && !url.startsWith("blob:")) {
      externalRequests.push(url);
    }
  });

  // 1. Batch-6 follow-up: checklist persists after close & reopen (no reload)
  await page.goto(`${BASE}/#product/board/task/T-201`, { waitUntil: "networkidle" });
  await page.getByTestId("b6-checklist-input").fill("ReviewB7Persist");
  await page.getByTestId("b6-checklist-add").click();
  await page.getByText("ReviewB7Persist").waitFor({ timeout: 5000 });
  await page.keyboard.press("Escape");
  await page.waitForTimeout(300);
  await page.goto(`${BASE}/#product/board/task/T-201`, { waitUntil: "networkidle" });
  const persistedCount = await page.getByText("ReviewB7Persist").count();
  assert.ok(persistedCount >= 1, "Checklist item must persist across close/reopen without reload");
  console.log("PASS E2E: Batch-6 checklist persists across close/reopen");

  // 2. Single BoardPresenceStrip check on Board
  await page.goto(`${BASE}/#product/board`, { waitUntil: "networkidle" });
  const presenceCount = await page.getByTestId("b6-presence-bar").count();
  assert.equal(presenceCount, 1, "BoardPresenceStrip must render exactly once on Board");
  console.log("PASS E2E: BoardPresenceStrip rendered exactly once");

  // 3. Journey 1: Task -> Suggested Fix -> Partial checklist save -> Retry failed -> Reopen
  await page.goto(`${BASE}/#product/board/task/T-201`, { waitUntil: "networkidle" });
  await page.getByTestId("b7-fix-load").click();
  await page.getByTestId("b7-ai-chk-save").click();
  await page.getByTestId("b7-ai-chk-status-0").getByText(/Đã lưu|Saved/).waitFor({ timeout: 5000 });
  await page.getByTestId("b7-ai-chk-status-1").getByText(/Lỗi lưu|Failed/).waitFor({ timeout: 5000 });
  await page.getByTestId("b7-ai-chk-retry-failed").click();
  await page.getByTestId("b7-ai-chk-status-1").getByText(/Đã lưu|Saved/).waitFor({ timeout: 5000 });
  // Verify saved AI checklist appears inside TaskCollaborationPanel and survives reopen
  await page.getByText("Xác minh chữ ký webhook theo attempt #1").first().waitFor({ timeout: 5000 });
  await page.keyboard.press("Escape");
  await page.waitForTimeout(250);
  await page.goto(`${BASE}/#product/board/task/T-201`, { waitUntil: "networkidle" });
  const aiItemAfterReopen = await page.getByText("Xác minh chữ ký webhook theo attempt #1").count();
  assert.ok(aiItemAfterReopen >= 1, "AI checklist item must persist after reopen");
  console.log("PASS E2E: Journey 1 (Suggested Fix -> partial save -> retry -> reopen)");

  // 4. GAP-045 null-diff & error codes check
  await page.getByTestId("b7-fix-mode").selectOption("null-diff");
  await page.getByTestId("b7-fix-load").click();
  await page.getByTestId("b7-fix-no-diff").waitFor({ timeout: 5000 });
  await page.getByTestId("b7-fix-mode").selectOption("expired");
  await page.getByTestId("b7-fix-load").click();
  await page.getByTestId("b7-fix-error").getByText(/CI_SUMMARY_EXPIRED/).waitFor({ timeout: 5000 });
  console.log("PASS E2E: GAP-045 null-diff and error codes");

  // 5. GAP-043 Task Summary generate, edit, discard
  await page.getByTestId("b7-summary-generate").click();
  await page.getByTestId("b7-summary-overview").waitFor({ timeout: 5000 });
  await page.getByTestId("b7-summary-discard").click();
  assert.equal(await page.getByTestId("b7-summary-overview").count(), 0);
  console.log("PASS E2E: GAP-043 Task Summary generate & discard");

  // 6. GAP-042 CI Provenance & GAP-041 DEFERRED badge on Triage
  await page.goto(`${BASE}/#product/triage`, { waitUntil: "networkidle" });
  await page.getByTestId("b7-gap041-deferred").waitFor({ timeout: 5000 });
  await page.getByTestId("b7-sim-client-promote").click();
  await page.getByTestId("b7-ci-feedback").getByText(/CLIENT_OVERRIDE_BLOCKED/).waitFor({ timeout: 5000 });
  await page.getByTestId("b7-sim-late-webhook").click();
  await page.getByTestId("b7-ci-feedback").getByText(/LATE_WEBHOOK_DROPPED|SCOPE_MISMATCH|NEW_HEAD/).waitFor({ timeout: 5000 });
  console.log("PASS E2E: GAP-042 provenance & GAP-041 DEFERRED");

  // 7. GAP-044 AI Board Draft dialog
  await page.goto(`${BASE}/#product/board`, { waitUntil: "networkidle" });
  await page.getByTestId("b7-open-board-draft").click();
  await page.getByTestId("b7-draft-generate").click();
  await page.getByTestId("b7-draft-name").waitFor({ timeout: 5000 });
  await page.getByTestId("b7-draft-name").fill("Sprint AI Draft");
  await page.getByTestId("b7-draft-confirm").click();
  await page.getByTestId("b7-draft-created").getByText("Sprint AI Draft").waitFor({ timeout: 5000 });
  await page.getByRole("button", { name: /Đóng|Close/ }).first().click();
  console.log("PASS E2E: GAP-044 AI Board Draft confirm");

  // 8. Journey 2: Chat -> edit proposal -> confirm create -> reject second
  await page.getByTestId("b7-open-chat").click();
  assert.equal(await page.getByTestId("b7-chat-send").isDisabled(), true, "an empty message cannot be sent");
  await page.getByTestId("b7-chat-input").fill("x".repeat(2001));
  assert.equal(await page.getByTestId("b7-chat-send").isDisabled(), true, "over 2,000 characters cannot be sent");
  await page.getByTestId("b7-chat-input").fill("Chia task kiểm tra lại lỗi CI PR #142");
  await page.getByTestId("b7-chat-send").click();
  await page.getByTestId("b7-proposal-0").waitFor({ timeout: 6000 });
  await page.getByTestId("b7-proposal-title-0").fill("AI Task Verified B7");
  await page.getByTestId("b7-proposal-confirm-0").click();
  await page.getByTestId("b7-proposal-status-0").getByText(/Đã tạo|Created/).waitFor({ timeout: 5000 });
  await page.getByTestId("b7-proposal-reject-1").click();
  await page.getByTestId("b7-proposal-status-1").getByText(/Đã từ chối|Rejected/).waitFor({ timeout: 5000 });
  console.log("PASS E2E: Journey 2 (Chat -> edit proposal -> confirm / reject)");

  // 9. Mobile 390x844 overflow check
  await page.setViewportSize({ width: 390, height: 844 });
  await page.goto(`${BASE}/#product/triage`, { waitUntil: "networkidle" });
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  assert.ok(overflow <= 2, `Expected no significant horizontal overflow on 390px, got ${overflow}px`);
  console.log(`PASS E2E: Mobile 390x844 overflow=${overflow}px`);

  assert.equal(consoleErrors.length, 0, `Console errors: ${consoleErrors.join(" | ")}`);
  assert.equal(pageErrors.length, 0, `Page errors: ${pageErrors.join(" | ")}`);
  assert.equal(externalRequests.length, 0, `External requests: ${externalRequests.join(" | ")}`);
  console.log("ALL BATCH-7 BROWSER E2E CHECKS PASSED");
} finally {
  await browser.close();
}
