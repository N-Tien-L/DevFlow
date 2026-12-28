import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { chromium } from "playwright-core";

const base = `http://127.0.0.1:${process.env.DEVFLOW_GALLERY_PORT ?? "4182"}/`;
const browser = await chromium.launch();
const report = { base, chromium: browser.version(), cases: [], errors: [] };

async function open(page, route, ready) {
  const response = await page.goto(base + "#" + route, { waitUntil: "load" });
  if (response) assert.ok(response.ok(), `HTTP ${response.status()} on #${route}`);
  await ready.waitFor();
  assert.equal(await page.getByRole("main").count(), 1);
  const widths = await page.evaluate(() => [document.documentElement.scrollWidth, innerWidth]);
  assert.ok(widths[0] <= widths[1] + 1, `Page overflows on #${route}: ${widths.join("/")}`);
}

async function table(page) {
  const grid = page.getByRole("table", { name: "Bảng tác vụ", exact: true });
  await open(page, "table", grid);
  const rows = grid.locator("tbody tr").filter({ has: page.getByRole("checkbox") });
  const menu = page.getByRole("button", { name: "Cột hiển thị" });
  const priority = grid.getByRole("columnheader", { name: "Ưu tiên" });
  const selectAll = grid.getByRole("checkbox", { name: "Chọn tất cả trên trang" });

  await menu.click();
  assert.equal(await page.getByRole("menuitemcheckbox").count(), 5);
  assert.equal(await page.getByRole("menuitemcheckbox", { name: /^(Mã|Tác vụ|Chọn)$/ }).count(), 0);
  await page.getByRole("menuitemcheckbox", { name: "Ưu tiên" }).click();
  await priority.waitFor({ state: "hidden" });
  await page.getByRole("menuitem", { name: "Khôi phục cột mặc định" }).click();
  await priority.waitFor();
  assert.ok(await selectAll.isVisible());
  assert.ok(await grid.getByRole("columnheader", { name: "Mã", exact: true }).isVisible());
  assert.equal(await grid.getByRole("columnheader", { name: "Nhãn" }).count(), 0);

  const scrollable = page.getByRole("region", { name: "Bảng có thể cuộn ngang" });
  await scrollable.focus();
  assert.ok(await scrollable.evaluate((element) => document.activeElement === element));
  const scrollLeft = await scrollable.evaluate((element) => {
    element.scrollLeft = 200;
    return element.scrollLeft;
  });
  if (scrollLeft > 0) {
    const firstCells = await grid.getByRole("columnheader").evaluateAll((headers) =>
      headers.slice(0, 2).map((header) => getComputedStyle(header).position));
    assert.deepEqual(firstCells, ["sticky", "sticky"]);
    await scrollable.evaluate((element) => { element.scrollLeft = 0; });
  }

  await selectAll.press("Space");
  await page.getByText(/Chọn 5 trên trang · 5 toàn bảng/).waitFor();
  const filter = page.getByRole("searchbox", { name: "Lọc theo mã, tiêu đề hoặc nhãn" });
  await filter.fill("T-201");
  await page.getByText(/Chọn 1 trên trang · 5 toàn bảng/).waitFor();
  assert.equal(await rows.count(), 1);
  await filter.fill("unmatched-filter");
  await page.getByText("Không có tác vụ khớp bộ lọc.").waitFor();
  assert.ok(await page.getByRole("button", { name: "Trang sau" }).isDisabled());
  await page.getByRole("button", { name: "Xóa lọc" }).click();
  await page.getByRole("button", { name: "Bỏ chọn tất cả" }).click();
  await page.getByText(/Chọn 0 trên trang · 0 toàn bảng/).waitFor();

  await priority.getByRole("button").click();
  assert.equal(await priority.getAttribute("aria-sort"), "ascending");
  const high = await rows.allTextContents();
  assert.equal(high.length, 5);
  assert.ok(high.every((row) => row.includes("Cao")));
  await priority.getByRole("button").click();
  assert.equal(await priority.getAttribute("aria-sort"), "descending");
  assert.match(await rows.first().innerText(), /Thấp/);

  await page.getByRole("combobox", { name: "Dòng mỗi trang" }).selectOption("10");
  assert.equal(await rows.count(), 10);
  await page.getByRole("button", { name: "Trang sau" }).click();
  await page.getByText("Trang 2/2").waitFor();
  assert.equal(await rows.count(), 5);
  await page.getByRole("button", { name: "Trang trước" }).click();
  await page.getByText("Trang 1/2").waitFor();

  await page.getByRole("button", { name: "Đổi sang tiếng Anh" }).click();
  await page.getByRole("table", { name: "Task table", exact: true }).waitFor();
  assert.equal(await page.getByRole("columnheader", { name: "Priority" }).getAttribute("aria-sort"), "descending");
}

async function dashboard(page, mobile) {
  await open(page, "dashboard", page.locator('[data-dashboard="c"]'));
  const heading = page.getByRole("heading", { name: "Tổng quan DevFlow" });
  await open(page, "dashboard/original", heading);
  const sidebar = page.getByRole("navigation", { name: "Điều hướng không gian làm việc" });
  const target = sidebar.getByRole("button", { name: "Danh sách tác vụ" });
  if (mobile) {
    const toggle = page.getByRole("button", { name: "Điều hướng không gian làm việc" });
    assert.equal(await toggle.getAttribute("aria-expanded"), "false");
    await sidebar.waitFor({ state: "hidden" });
    await toggle.press("Space");
    await target.waitFor();
    assert.equal(await toggle.getAttribute("aria-expanded"), "true");
    await toggle.click();
    await sidebar.waitFor({ state: "hidden" });
    await toggle.click();
  } else {
    await page.getByRole("button", { name: "Thu gọn thanh bên" }).press("Enter");
    const expand = page.getByRole("button", { name: "Mở rộng thanh bên" });
    assert.equal(await expand.getAttribute("aria-expanded"), "false");
    assert.ok(await target.isVisible());
    await expand.click();
    assert.equal(await page.getByRole("button", { name: "Thu gọn thanh bên" }).getAttribute("aria-expanded"), "true");
  }
  await target.click();
  await page.waitForURL("**/#backlog");
  await page.getByRole("table", { name: "Bảng tác vụ", exact: true }).waitFor();
}

async function ai(page, context) {
  await context.grantPermissions(["clipboard-read", "clipboard-write"], { origin: base });
  const region = page.getByRole("region", { name: "Hội thoại về CI #882" });
  const jump = page.getByRole("button", { name: "Cuộn đến cuối hội thoại" });
  await open(page, "ai", region);
  const viewport = "#ai [data-slot=message-scroller-viewport]";
  const nearEnd = (selector) => {
    const element = document.querySelector(selector);
    return element && element.scrollHeight - element.clientHeight - element.scrollTop < 4;
  };
  const jumpReady = () => page.locator("#ai [data-slot=message-scroller-button][data-active=true]").waitFor();
  assert.ok(await region.evaluate((element) => element.scrollHeight > element.clientHeight));
  await page.waitForFunction(nearEnd, viewport);
  await region.focus();
  await region.press("Home");
  await page.waitForFunction((selector) => document.querySelector(selector)?.scrollTop === 0, viewport);
  await jumpReady();
  await jump.press("Enter");
  await page.waitForFunction(nearEnd, viewport);
  assert.ok(await region.evaluate((element) => document.activeElement === element));

  const removeTest = page.getByRole("button", { name: "Xóa tệp board-sync.test.ts" });
  await removeTest.press("Space");
  await removeTest.waitFor({ state: "detached" });
  const removeLog = page.getByRole("button", { name: "Xóa tệp ci-882.log" });
  assert.ok(await removeLog.evaluate((element) => document.activeElement === element));
  await page.getByRole("button", { name: "Đổi sang tiếng Anh" }).click();
  assert.equal(await page.getByRole("button", { name: "Remove board-sync.test.ts" }).count(), 0);
  const englishRegion = page.getByRole("region", { name: "Conversation about CI #882" });
  await englishRegion.waitFor();
  await englishRegion.press("Home");
  await page.waitForFunction((selector) => document.querySelector(selector)?.scrollTop === 0, viewport);
  await jumpReady();
  const englishJump = page.getByRole("button", { name: "Scroll to end of conversation" });
  await englishJump.click();
  await page.waitForFunction(nearEnd, viewport);
  await page.getByRole("button", { name: "Remove ci-882.log" }).click();
  await page.getByRole("button", { name: "Remove pr-142.diff" }).click();
  await page.getByText("No attachments left.").waitFor();

  const copy = page.getByRole("button", { name: "Copy board-sync.ts" });
  await copy.click();
  await page.getByRole("status").filter({ hasText: /^Copied$/ }).waitFor({ state: "attached" });
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()),
    "export async function reconnectBoard() {\n  await connect();\n  refreshBoard();\n}");
  await page.locator("#ai [data-slot=code-block-code] span[style*='--shiki']").first().waitFor();
  await page.getByRole("button", { name: "Open CI #882 triage" }).click();
  await page.waitForURL("**/#triage");
  await page.getByText("T-201 / PR #142", { exact: true }).waitFor();
}

async function run(name, exercise, width, height) {
  const context = await browser.newContext({ viewport: { width, height }, hasTouch: width < 600 });
  const page = await context.newPage();
  page.setDefaultTimeout(6000);
  const browserErrors = [];
  page.on("pageerror", (error) => browserErrors.push(error.message));
  page.on("console", (message) => {
    if (message.type() === "error") browserErrors.push(message.text());
  });
  try {
    await exercise(page, context);
    assert.deepEqual(browserErrors, []);
    report.cases.push({ name, width, height, passed: true });
    console.log(`PASS ${name} ${width}×${height}`);
  } catch (error) {
    report.cases.push({ name, width, height, passed: false });
    report.errors.push({ name, width, message: error.message, browserErrors });
    console.error(`FAIL ${name} ${width}×${height}: ${error.message}`);
  } finally {
    await context.close();
  }
}

try {
  for (const [width, height] of [[1440, 900], [390, 844]]) {
    await run("table", table, width, height);
    await run("dashboard", (page) => dashboard(page, width < 600), width, height);
    await run("ai", ai, width, height);
  }
} finally {
  await browser.close();
  await writeFile(process.env.DEVFLOW_TABLE_REPORT ?? new URL("../evidence/table-ui.json", import.meta.url), JSON.stringify(report, null, 2) + "\n",
    process.env.DEVFLOW_TABLE_REPORT ? { flag: "wx" } : undefined);
}
if (report.errors.length) process.exitCode = 1;
