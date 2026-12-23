import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { chromium } from "playwright-core";
import { desktop, mobile, openProduct, setAppearance } from "./product-harness.mjs";

const BASE = "http://127.0.0.1:4180";
const downloadDir = fs.mkdtempSync(path.join(os.tmpdir(), "devflow-batch4-e2e-"));

async function checkNoOverflow(page, label) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  assert.ok(overflow <= 2, `${label}: horizontal overflow ${overflow}px`);
}

async function runFullChain(browser) {
  const context = await browser.newContext({ viewport: desktop, acceptDownloads: true });
  const page = await context.newPage();
  page.setDefaultTimeout(8000);
  const consoleErrors = [];
  const pageErrors = [];
  page.on("console", msg => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  page.on("pageerror", err => pageErrors.push(err.message));

  await openProduct(page);
  await setAppearance(page, { lang: "vi", theme: "light" });

  // 1. GAP-026: Create task from built-in template with Vietnamese + formula trigger prefix
  await page.locator('[data-nav="automation"]').click();
  await page.waitForSelector("[data-automation-page]");
  await page.getByRole("button", { name: "Mẫu task" }).click();
  const bugCard = page.locator("li", { hasText: "Bug Report" }).first();
  const customTitle = "=Kiểm thử E2E tiếng Việt";
  await bugCard.locator("input").fill(customTitle);
  await bugCard.getByRole("button", { name: "Tạo task" }).click();

  // TaskDetail opens automatically with the newly created task; open Configure modal for custom fields
  await page.waitForSelector("[data-open-task-config]");
  await page.locator("[data-open-task-config]").click();
  await page.waitForSelector("[data-task-custom-fields]");
  const hashMatch = new URL(page.url()).hash.match(/T-\d+/);
  const newTaskId = hashMatch?.[0];
  assert.ok(newTaskId && /^T-\d+$/.test(newTaskId), `Expected new task ID in URL ${page.url()}, got: ${newTaskId}`);

  // 2. GAP-027: Custom fields — invalid number rejected without overwriting, then valid 0 saved
  const cfSection = page.locator("[data-task-custom-fields]");
  const estInput = cfSection.getByLabel("Estimate (h)");
  await estInput.fill("not-a-number");
  await cfSection.getByRole("button", { name: "Lưu trường" }).click();
  await cfSection.locator('[role="alert"]').waitFor();
  assert.ok((await cfSection.locator('[role="alert"]').textContent()).includes("INVALID_FIELD_VALUE"));

  await estInput.fill("0");
  await cfSection.getByLabel("Release note").fill("Đạt E2E");
  await cfSection.getByRole("button", { name: "Lưu trường" }).click();
  await page.waitForTimeout(150);
  await page.keyboard.press("Escape");
  await page.locator("[data-task-config-dialog]").waitFor({ state: "hidden" });
  await page.keyboard.press("Escape");

  // 3. GAP-023: Assign task to Sprint 14, test conflict simulation, check Start disabled when active exists
  await page.locator('[data-nav="sprints"]').click();
  await page.waitForSelector("[data-sprints-page]");
  const newTaskRow = page.locator("[data-backlog-rank] li", { hasText: newTaskId });
  await newTaskRow.waitFor();
  await newTaskRow.getByRole("button", { name: "Thêm" }).click();
  await page.locator(`[data-sprint-card="sprint-14"]`, { hasText: newTaskId }).waitFor();

  // Verify Start button on Sprint 15 is disabled while Sprint 14 is ACTIVE
  const sp15Start = page.locator('[data-sprint-card="sprint-15"]').getByRole("button", { name: "Bắt đầu" });
  assert.equal(await sp15Start.isDisabled(), true, "Start should be disabled while an active sprint exists");

  // Conflict simulation & auto-refresh feedback
  const conflictToggle = page.locator("[data-sprints-page] input[type='checkbox']");
  await conflictToggle.check();
  await page.getByRole("button", { name: "Tạo sprint" }).click();
  const dlg = page.locator('[role="dialog"]');
  await dlg.getByLabel("Tên sprint").fill("Sprint Conflict Test");
  await dlg.getByRole("button", { name: "Lưu" }).click();
  await page.locator('[data-sprints-page] [role="alert"]').waitFor();
  assert.ok((await page.locator('[data-sprints-page] [role="alert"]').textContent()).includes("CONFLICT"));
  await dlg.getByRole("button", { name: "Hủy" }).click();

  // 4. GAP-024: Timeline zoom + valid schedule edit across month boundary
  await page.locator('[data-nav="sprint"]').click();
  await page.waitForSelector("[data-sprint]");
  await page.getByRole("button", { name: "30 ngày" }).click();
  await page.waitForTimeout(100);
  const taskSchedule = page.locator(`[data-schedule="${newTaskId}"]`);
  await taskSchedule.waitFor();
  await taskSchedule.getByRole("button", { name: "Sửa ngày" }).click();
  const form = taskSchedule.locator("form");
  await form.locator('input[type="date"]').nth(0).fill("2026-12-22");
  await form.locator('input[type="date"]').nth(1).fill("2027-01-05");
  await form.getByRole("button", { name: "Lưu" }).click();
  await page.waitForTimeout(150);

  // Also test Calendar unscheduled / Week view
  await page.locator('[data-nav="calendar"]').click();
  await page.waitForSelector('[data-unscheduled-tasks]');
  await page.getByRole("button", { name: "Tuần" }).click();
  await page.waitForSelector("[data-calendar-week]");

  // 5. GAP-021: Board OVERDUE filter excludes T-165 and T-160 (DONE)
  await page.locator('[data-nav="board"]').click();
  await page.waitForSelector('[data-product-page="board"]:visible');
  await page.getByRole("button", { name: "Bộ lọc", exact: true }).click();
  const filterDlg = page.locator('[role="dialog"]');
  await filterDlg.waitFor({ state: "visible" });
  await filterDlg.getByLabel("Hạn").selectOption("OVERDUE");
  await page.keyboard.press("Escape");
  await filterDlg.waitFor({ state: "hidden" });
  const visibleText = await page.locator('[data-product-page="board"]').textContent();
  assert.ok(!visibleText.includes("T-165"), "DONE task T-165 must not appear in OVERDUE");
  assert.ok(!visibleText.includes("T-160"), "DONE task T-160 must not appear in OVERDUE");
  // Reset filter
  await page.getByRole("button", { name: "Bộ lọc", exact: true }).click();
  await filterDlg.waitFor({ state: "visible" });
  await filterDlg.getByRole("button", { name: "Xóa bộ lọc", exact: true }).click();
  await page.keyboard.press("Escape");
  await filterDlg.waitFor({ state: "hidden" });

  // 6. GAP-023: Complete Sprint 14 -> unfinished task returns to Backlog
  await page.locator('[data-nav="sprints"]').click();
  await page.locator('[data-sprint-card="sprint-14"]').getByRole("button", { name: "Hoàn tất" }).click();
  const completeDlg = page.locator('[role="dialog"]');
  await completeDlg.getByLabel("Đích task còn lại").selectOption("BACKLOG");
  await completeDlg.getByRole("button", { name: "Xác nhận hoàn tất" }).click();
  await page.locator('[data-completed-sprints]', { hasText: "Sprint 14" }).waitFor();
  await page.locator('[data-backlog-rank] li', { hasText: newTaskId }).waitFor();

  // 7. GAP-025: Reports reflect updated task count & workload threshold overload badge
  await page.locator('[data-nav="reports"]').click();
  await page.waitForSelector("[data-reports-page]");
  await page.locator('[data-reports-page]').getByLabel("Ngưỡng task/người").fill("1");
  await page.waitForTimeout(100);
  assert.ok(await page.locator('[data-reports-page]').getByText("Vượt ngưỡng").first().isVisible());

  // 8. GAP-028: Export CSV & PDF — read real downloaded content & verify formula neutralization + Vietnamese
  await page.locator('[data-nav="board"]').click();
  await page.getByRole("button", { name: "Xuất board" }).click();
  const exportPanel = page.locator("[data-board-export]");
  await exportPanel.waitFor();
  assert.ok((await exportPanel.textContent()).includes("Không bị giới hạn bởi bộ lọc UI"));

  const [csvDownload] = await Promise.all([
    page.waitForEvent("download"),
    exportPanel.getByRole("button", { name: "Tải CSV" }).click(),
  ]);
  const csvPath = path.join(downloadDir, csvDownload.suggestedFilename());
  await csvDownload.saveAs(csvPath);
  const csvBytes = fs.readFileSync(csvPath);
  assert.deepEqual([...csvBytes.slice(0, 3)], [0xef, 0xbb, 0xbf], "CSV must start with UTF-8 BOM");
  const csvText = csvBytes.toString("utf8");
  assert.ok(csvText.includes(newTaskId), "CSV must include newly created task ID");
  assert.ok(csvText.includes(`'${customTitle}`), "CSV must neutralize leading '=' formula injection while preserving Vietnamese");
  assert.ok(csvText.includes("Đạt E2E"), "CSV must include saved custom field value");

  const [pdfDownload] = await Promise.all([
    page.waitForEvent("download"),
    exportPanel.getByRole("button", { name: "Tải PDF" }).click(),
  ]);
  const pdfPath = path.join(downloadDir, pdfDownload.suggestedFilename());
  await pdfDownload.saveAs(pdfPath);
  const pdfText = fs.readFileSync(pdfPath, "utf8");
  assert.ok(pdfText.startsWith("%PDF-1.4\n"));
  assert.ok(pdfText.includes("%%EOF\n"));
  assert.ok(pdfText.includes(newTaskId), "PDF must include newly created task ID");
  await page.keyboard.press("Escape");

  // 9. Archived board read-only check across Sprints & Automation
  await page.getByRole("button", { name: "Cài đặt board", exact: true }).click();
  await page.locator('[role="dialog"]').waitFor({ state: "visible" });
  await page.locator('[role="dialog"]').getByRole("button", { name: "Lưu trữ board", exact: true }).click();
  await page.keyboard.press("Escape");
  await page.locator('[role="dialog"]').waitFor({ state: "hidden" });
  await page.locator('[data-nav="sprints"]').click();
  assert.ok((await page.locator("[data-sprints-page]").textContent()).includes("Chỉ đọc"));
  assert.equal(await page.locator("[data-sprints-page]").getByRole("button", { name: "Tạo sprint" }).count(), 0);
  await page.locator('[data-nav="automation"]').click();
  assert.equal(await page.locator("[data-automation-page]").getByRole("button", { name: "Thêm quy tắc" }).count(), 0);
  // Restore board
  await page.locator('[data-nav="board"]').click();
  await page.getByRole("button", { name: "Cài đặt board", exact: true }).click();
  await page.locator('[role="dialog"]').waitFor({ state: "visible" });
  await page.locator('[role="dialog"]').getByRole("button", { name: "Khôi phục board", exact: true }).click();
  await page.keyboard.press("Escape");
  await page.locator('[role="dialog"]').waitFor({ state: "hidden" });

  assert.deepEqual(pageErrors, [], `Page errors: ${pageErrors.join("; ")}`);
  assert.deepEqual(consoleErrors, [], `Console errors: ${consoleErrors.join("; ")}`);
  console.log(`PASS full E2E chain (${newTaskId}): template -> custom field (0/invalid/valid) -> sprint assign/conflict/complete -> timeline month-boundary -> GAP-021 OVERDUE -> reports overload -> CSV/PDF verified -> archive read-only`);
  await context.close();
}

async function runAppearanceMatrix(browser) {
  const combos = [
    [desktop, "vi", "light"],
    [desktop, "en", "dark"],
    [mobile, "vi", "dark"],
    [mobile, "en", "light"],
  ];
  for (const [viewport, lang, theme] of combos) {
    const context = await browser.newContext({ viewport, hasTouch: viewport === mobile });
    const page = await context.newPage();
    page.setDefaultTimeout(8000);
    const errors = [];
    page.on("pageerror", err => errors.push(err.message));

    await openProduct(page);
    await setAppearance(page, { lang, theme });
    for (const nav of ["sprints", "calendar", "reports", "automation"]) {
      await page.goto(`${BASE}/#product/${nav}`, { waitUntil: "domcontentloaded" });
      await page.waitForSelector("main");
      await page.waitForTimeout(150);
      await checkNoOverflow(page, `${viewport.width} ${lang} ${theme} ${nav}`);
    }
    // Keyboard Tab smoke check on sprints
    await page.goto(`${BASE}/#product/sprints`, { waitUntil: "domcontentloaded" });
    await page.waitForSelector("[data-sprints-page]");
    await page.keyboard.press("Tab");
    const focused = await page.evaluate(() => document.activeElement?.tagName);
    assert.ok(focused && focused !== "BODY", `${viewport.width} ${lang} ${theme}: keyboard focus moved to ${focused}`);
    assert.deepEqual(errors, [], `Errors in ${viewport.width} ${lang} ${theme}: ${errors.join("; ")}`);
    console.log(`PASS matrix ${viewport.width}x${viewport.height} ${lang} ${theme}`);
    await context.close();
  }
}

const browser = await chromium.launch();
try {
  await runFullChain(browser);
  await runAppearanceMatrix(browser);
} finally {
  await browser.close();
  fs.rmSync(downloadDir, { recursive: true, force: true });
}
