import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { desktop, mobile, openProduct, setAppearance } from "./product-harness.mjs";

const BASE = "http://127.0.0.1:4180";

async function checkNoOverflow(page, label) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  assert.ok(overflow <= 2, `${label}: horizontal overflow ${overflow}px`);
}

async function runBatch5Flow(browser) {
  const context = await browser.newContext({ viewport: desktop });
  const page = await context.newPage();
  page.setDefaultTimeout(10000);
  const consoleErrors = [];
  const pageErrors = [];
  page.on("console", msg => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  page.on("pageerror", err => pageErrors.push(err.message));

  await openProduct(page);
  await setAppearance(page, { lang: "vi", theme: "light" });
  await page.locator('[data-nav="board"]').click();
  await page.waitForSelector('[data-product-page="board"]:visible');
  await checkNoOverflow(page, "board initial");

  // 1. GAP-029: Create task with full fields (title, priority urgent, story points 0, due date)
  await page.getByRole("button", { name: "Tạo chi tiết", exact: true }).click();
  const createDlg = page.locator("[data-create-task-full]");
  await createDlg.waitFor({ state: "visible" });
  await createDlg.getByLabel("Tiêu đề task").fill("Batch 5 E2E Task");
  await createDlg.locator("[data-assignee-picker]").getByRole("button", { name: "TL" }).click();
  await createDlg.locator("[data-assignee-picker]").getByRole("button", { name: "XL" }).click();
  await createDlg.getByLabel("Ưu tiên").selectOption("urgent");
  await createDlg.getByLabel("Story points").fill("0");
  await createDlg.getByLabel("Hạn chót").fill("2026-12-29");
  await createDlg.getByRole("button", { name: "Tạo task", exact: true }).click();
  await createDlg.waitFor({ state: "hidden" });

  // 2. GAP-032: Open Labels modal, create label, test duplicate rejection
  await page.getByRole("button", { name: "Nhãn", exact: true }).click();
  const labelsDlg = page.locator("[data-labels-manager]");
  await labelsDlg.waitFor({ state: "visible" });
  await labelsDlg.locator('input[placeholder*="bug"]').fill("batch5-e2e");
  await labelsDlg.getByRole("button", { name: "Thêm nhãn", exact: true }).click();
  await labelsDlg.getByText("batch5-e2e").waitFor();
  // Duplicate rejected
  await labelsDlg.locator('input[placeholder*="bug"]').fill("BATCH5-E2E");
  await labelsDlg.getByRole("button", { name: "Thêm nhãn", exact: true }).click();
  assert.ok((await labelsDlg.locator('[role="alert"]').textContent()).includes("LABEL_NAME_CONFLICT"));
  await page.keyboard.press("Escape");
  await labelsDlg.waitFor({ state: "hidden" });

  // 3. GAP-030: Drag locked when filter is active
  await page.getByRole("button", { name: "Bộ lọc", exact: true }).click();
  const filterDlg = page.locator('[role="dialog"]');
  await filterDlg.waitFor({ state: "visible" });
  await filterDlg.getByLabel("Tìm task").fill("Batch 5 E2E Task");
  await page.keyboard.press("Escape");
  await filterDlg.waitFor({ state: "hidden" });
  await page.locator('[data-drag-locked="FILTERED"]').waitFor({ state: "visible" });
  // Clear filter -> drag unlocked
  await page.getByRole("button", { name: "Bộ lọc", exact: true }).click();
  await filterDlg.waitFor({ state: "visible" });
  await filterDlg.getByRole("button", { name: "Xóa bộ lọc", exact: true }).click();
  await page.keyboard.press("Escape");
  await filterDlg.waitFor({ state: "hidden" });
  assert.equal(await page.locator('[data-drag-locked="FILTERED"]').count(), 0);

  // 4. Open newly created task detail -> open Configure modal -> attach label, conflict simulate, close -> comment + reaction -> archive -> restore
  await page.getByRole("button", { name: "Batch 5 E2E Task" }).first().click();
  await page.locator("[data-open-task-config]").waitFor({ state: "visible" });
  const hashMatch = new URL(page.url()).hash.match(/T-\d+/);
  const taskId = hashMatch?.[0];
  assert.ok(taskId, "Expected created task ID in URL");

  // Open Configure dialog
  await page.locator("[data-open-task-config]").click();
  const cfgDlg = page.locator("[data-task-config-dialog]");
  await cfgDlg.waitFor({ state: "visible" });
  const extras = cfgDlg.locator("[data-task-extras]");

  // Attach label batch5-e2e
  await cfgDlg.locator("[data-task-label-picker]").getByRole("button", { name: "batch5-e2e" }).click();
  assert.equal(await cfgDlg.locator("[data-task-label-picker]").getByRole("button", { name: "batch5-e2e" }).getAttribute("aria-pressed"), "true");

  // Simulate conflict (inside collapsible QA tools) -> draft preserved -> reload latest
  await extras.locator("[data-qa-tools] summary").click();
  await extras.getByRole("button", { name: "Mô phỏng conflict" }).click();
  await extras.getByRole("button", { name: "Lưu thuộc tính" }).click();
  await extras.locator('[role="alertdialog"]').waitFor({ state: "visible" });
  await extras.getByRole("button", { name: "Tải bản mới" }).click();

  // Close Configure dialog & verify label + multi-assignees appear read-only in TaskDetail header
  await page.keyboard.press("Escape");
  await cfgDlg.waitFor({ state: "hidden" });
  await page.locator("[data-task-meta-summary]").getByText("batch5-e2e").waitFor({ state: "visible" });
  assert.ok((await page.locator("[data-task-assignees]").textContent()).includes("TL, XL"), "Header must show both assignees TL, XL");

  // Add comment with mention + reaction on clean read-only view
  const disc = page.locator("[data-task-discussion]");
  await disc.getByRole("button", { name: "@xuanle" }).click();
  await disc.getByLabel("Nội dung bình luận").fill("Bình luận kiểm thử @xuanle");
  await disc.getByRole("button", { name: "Gửi bình luận" }).click();
  await disc.getByText("Bình luận kiểm thử @xuanle").waitFor();
  await disc.locator('[data-comment-id]').first().getByRole("button", { name: /👍/ }).click();

  // Archive task via Configure dialog -> close both dialogs -> open Archived drawer -> restore task
  await page.locator("[data-open-task-config]").click();
  await cfgDlg.waitFor({ state: "visible" });
  await cfgDlg.locator("[data-task-extras]").getByRole("button", { name: "Lưu trữ", exact: true }).click();
  await page.keyboard.press("Escape");
  await cfgDlg.waitFor({ state: "hidden" });
  await page.keyboard.press("Escape");
  await page.waitForTimeout(150);

  await page.getByRole("button", { name: /Đã lưu trữ \(/ }).click();
  const drawer = page.locator("[data-archived-drawer]");
  await drawer.waitFor({ state: "visible" });
  assert.ok((await drawer.textContent()).includes(taskId));
  await drawer.locator("li", { hasText: taskId }).getByRole("button", { name: "Khôi phục" }).click();
  await page.keyboard.press("Escape");
  await drawer.waitFor({ state: "hidden" });

  // Open restored task from My Tasks
  await page.locator('[data-nav="my-tasks"]').click();
  await page.waitForSelector('[data-product-page="my-tasks"]:visible');
  assert.equal(pageErrors.length, 0, `Page errors: ${pageErrors.join("; ")}`);
  assert.equal(consoleErrors.length, 0, `Console errors: ${consoleErrors.join("; ")}`);
  console.log(`PASS batch-5 desktop E2E (${taskId}): create -> labels+dup -> drag-lock -> conflict+reload -> comment+mention+reaction -> archive -> restore -> my-tasks`);
  await context.close();
}

async function runResponsiveMatrix(browser) {
  for (const [viewport, lang, theme] of [
    [desktop, "vi", "light"],
    [desktop, "en", "dark"],
    [mobile, "vi", "dark"],
    [mobile, "en", "light"],
  ]) {
    const context = await browser.newContext({ viewport, hasTouch: viewport === mobile });
    const page = await context.newPage();
    page.setDefaultTimeout(10000);
    const errors = [];
    page.on("pageerror", err => errors.push(err.message));

    await openProduct(page);
    await setAppearance(page, { lang, theme });
    await page.goto(`${BASE}/#product/board`, { waitUntil: "domcontentloaded" });
    await page.waitForSelector('[data-product-page="board"]:visible');
    await checkNoOverflow(page, `${viewport.width} ${lang} ${theme} board`);
    assert.deepEqual(errors, [], `Errors in ${viewport.width} ${lang} ${theme}: ${errors.join("; ")}`);
    console.log(`PASS batch-5 matrix ${viewport.width}x${viewport.height} ${lang} ${theme}`);
    await context.close();
  }
}

const browser = await chromium.launch();
try {
  await runBatch5Flow(browser);
  await runResponsiveMatrix(browser);
} finally {
  await browser.close();
}
