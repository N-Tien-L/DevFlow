import assert from "node:assert/strict";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { chromium } from "playwright-core";

const BASE = "http://127.0.0.1:4180";
const downloadDir = fs.mkdtempSync(path.join(os.tmpdir(), "devflow-batch4-product-"));

async function checkNoOverflow(page, label) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  assert.ok(overflow <= 2, `${label}: horizontal overflow ${overflow}px`);
}

async function waitForMain(page) {
  await page.waitForSelector("main", { timeout: 15000 });
  await page.waitForTimeout(250);
}

async function runDesktopFlow(browser) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, acceptDownloads: true });
  const page = await context.newPage();
  const consoleErrors = [];
  const pageErrors = [];
  page.on("console", msg => {
    if (msg.type() === "error") consoleErrors.push(msg.text());
  });
  page.on("pageerror", err => pageErrors.push(err.message));

  await page.goto(`${BASE}/#product/board`, { waitUntil: "domcontentloaded" });
  await waitForMain(page);
  await checkNoOverflow(page, "desktop board");

  // 1. GAP-023: Sprints page
  await page.goto(`${BASE}/#product/sprints`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-sprints-page]", { timeout: 15000 });
  await checkNoOverflow(page, "desktop sprints");
  assert.ok(await page.locator("[data-sprint-card='sprint-14']").isVisible());
  assert.ok(await page.locator("[data-completed-sprints]").isVisible());

  // 2. GAP-024: Calendar (Month & Week) + Sprint timeline (zoom & edit dates)
  await page.goto(`${BASE}/#product/calendar`, { waitUntil: "domcontentloaded" });
  await waitForMain(page);
  await page.getByRole("button", { name: /^(Week|Tuần)$/ }).click();
  await page.waitForSelector("[data-calendar-week]", { timeout: 10000 });
  await checkNoOverflow(page, "desktop calendar week");
  assert.ok(await page.locator("[data-unscheduled-tasks]").isVisible());

  await page.goto(`${BASE}/#product/sprint`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-sprint]", { timeout: 10000 });
  await page.getByRole("button", { name: /^(30d|30 ngày)$/ }).click();
  await page.waitForTimeout(150);
  await checkNoOverflow(page, "desktop timeline 30d");

  // Test reversed date rejection inline
  const editBtns = page.getByRole("button", { name: /^(Edit dates|Sửa ngày)$/ });
  if (await editBtns.count() > 0) {
    await editBtns.first().click();
    const startInput = page.locator("[data-sprint] form input[type='date']").nth(0);
    const dueInput = page.locator("[data-sprint] form input[type='date']").nth(1);
    await startInput.fill("2026-12-25");
    await dueInput.fill("2026-12-20");
    await page.locator("[data-sprint] form button[type='submit']").click();
    await page.waitForSelector("[data-sprint] [role='alert']", { timeout: 5000 });
    assert.ok((await page.locator("[data-sprint] [role='alert']").textContent()).includes("INVALID_DATE_RANGE"));
  }

  // 3. GAP-027: Custom fields modal on board
  await page.goto(`${BASE}/#product/board`, { waitUntil: "domcontentloaded" });
  await waitForMain(page);
  await page.getByRole("button", { name: /^(Custom fields|Trường tùy chỉnh)$/ }).click();
  await page.waitForSelector("[data-custom-fields-manager]", { timeout: 10000 });
  await page.keyboard.press("Escape");

  // 4. GAP-026: Automation page
  await page.goto(`${BASE}/#product/automation`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-automation-page]", { timeout: 15000 });
  await checkNoOverflow(page, "desktop automation");
  await page.getByRole("button", { name: /^(Templates|Mẫu task)$/ }).click();
  await page.waitForTimeout(150);
  assert.ok(await page.getByText("Bug Report").isVisible());
  await page.getByRole("button", { name: /^(Recurring|Lịch lặp)$/ }).click();
  await page.waitForTimeout(150);
  await page.getByRole("button", { name: /^(Executions|Nhật ký)$/ }).click();
  await page.waitForSelector("[data-execution-log]", { timeout: 5000 });

  // 5. GAP-025: Reports page + error/retry preserves filter + Studio missing source
  await page.goto(`${BASE}/#product/reports`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-reports-page]", { timeout: 15000 });
  await checkNoOverflow(page, "desktop reports");
  const windowSelect = page.locator("[data-reports-page] select").nth(1);
  await windowSelect.selectOption("30");
  await page.locator("[data-reports-page] input[type='checkbox']").check();
  await page.waitForSelector("[data-reports-page] [role='alert']", { timeout: 5000 });
  await page.getByRole("button", { name: /^(Retry|Thử lại)$/ }).click();
  assert.equal(await windowSelect.inputValue(), "30");

  // Studio Design missing source vs 0
  await page.goto(`${BASE}/#product/studio/reports`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-reports-page] [role='status']", { timeout: 15000 });

  // 6. GAP-028: Export CSV and PDF real downloads
  await page.goto(`${BASE}/#product/board`, { waitUntil: "domcontentloaded" });
  await waitForMain(page);
  await page.getByRole("button", { name: /^(Export board|Xuất board)$/ }).click();
  await page.waitForSelector("[data-board-export]", { timeout: 10000 });

  const [csvDownload] = await Promise.all([
    page.waitForEvent("download"),
    page.getByRole("button", { name: /^(Download CSV|Tải CSV)$/ }).click(),
  ]);
  const csvPath = path.join(downloadDir, csvDownload.suggestedFilename());
  await csvDownload.saveAs(csvPath);
  const csvBytes = fs.readFileSync(csvPath);
  assert.equal(csvBytes[0], 0xef);
  assert.equal(csvBytes[1], 0xbb);
  assert.equal(csvBytes[2], 0xbf);
  const csvText = csvBytes.toString("utf8");
  assert.ok(csvText.includes("T-201"));

  const [pdfDownload] = await Promise.all([
    page.waitForEvent("download"),
    page.getByRole("button", { name: /^(Download PDF|Tải PDF)$/ }).click(),
  ]);
  const pdfPath = path.join(downloadDir, pdfDownload.suggestedFilename());
  await pdfDownload.saveAs(pdfPath);
  const pdfText = fs.readFileSync(pdfPath, "utf8");
  assert.ok(pdfText.startsWith("%PDF-1.4\n"));
  assert.ok(pdfText.includes("%%EOF\n"));

  // Check Mobile scope
  await page.goto(`${BASE}/#product/mobile/sprints`, { waitUntil: "domcontentloaded" });
  await page.waitForSelector("[data-sprints-page]", { timeout: 15000 });
  await checkNoOverflow(page, "desktop mobile sprints");

  assert.deepEqual(pageErrors, [], `Page errors: ${pageErrors.join("; ")}`);
  assert.deepEqual(consoleErrors, [], `Console errors: ${consoleErrors.join("; ")}`);
  console.log("PASS desktop 1440x900: sprints, calendar, timeline, custom-fields, automation, reports, export (CSV/PDF), mobile & studio scopes");
  await context.close();
}

async function runMobileFlow(browser) {
  const context = await browser.newContext({ viewport: { width: 390, height: 844 } });
  const page = await context.newPage();
  const pageErrors = [];
  page.on("pageerror", err => pageErrors.push(err.message));

  for (const hash of ["#product/sprints", "#product/calendar", "#product/reports", "#product/automation"]) {
    await page.goto(`${BASE}/${hash}`, { waitUntil: "domcontentloaded" });
    await waitForMain(page);
    await checkNoOverflow(page, `mobile ${hash}`);
  }
  assert.deepEqual(pageErrors, [], `Mobile page errors: ${pageErrors.join("; ")}`);
  console.log("PASS mobile 390x844: sprints, calendar, reports, automation (no horizontal overflow, 0 page errors)");
  await context.close();
}

const browser = await chromium.launch();
try {
  await runDesktopFlow(browser);
  await runMobileFlow(browser);
} finally {
  await browser.close();
  fs.rmSync(downloadDir, { recursive: true, force: true });
}
