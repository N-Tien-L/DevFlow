import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { chromium } from "playwright-core";

const url = "http://127.0.0.1:4183/#kibo";
const origin = new URL(url).origin;
const viewport = { width: 390, height: 844 };
const report = {
  url,
  viewport,
  isMobile: true,
  hasTouch: true,
  startedAt: new Date().toISOString(),
  cases: [],
};

let browser;

async function runCase(name, reproduction, test) {
  const result = { name, reproduction, status: "failed", errors: [] };
  report.cases.push(result);
  const context = await browser.newContext({
    viewport,
    isMobile: true,
    hasTouch: true,
    locale: "vi-VN",
    timezoneId: "Asia/Ho_Chi_Minh",
  });
  const page = await context.newPage();
  page.setDefaultTimeout(6_000);
  page.on("pageerror", (error) => result.errors.push(error.message));
  await context.route("**/*", (route) => (new URL(route.request().url()).origin === origin
    ? route.continue()
    : route.abort()));

  try {
    const response = await page.goto(url, { waitUntil: "load" });
    assert.ok(response?.ok(), `Preview HTTP status: ${response?.status()}`);
    const appEntry = await page.evaluate(() =>
      [...document.scripts].find((script) => script.type === "module" && /\/assets\/[^/]+\.js(?:\?|$)/.test(script.src))?.src);
    assert.ok(appEntry, "Expected a built JS entry under /assets/ on the preview");
    report.appEntry = appEntry;
    const section = page.locator("#kibo");
    await section.getByRole("heading", { name: "Kibo UI", exact: true }).waitFor();
    assert.equal(await page.getByRole("main").count(), 1);
    assert.equal(await page.evaluate(() => innerWidth), viewport.width);
    assert.ok(await page.evaluate(() => navigator.maxTouchPoints > 0));

    result.observed = await test(page, section);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "Page overflows horizontally");
    assert.deepEqual(result.errors, [], "Uncaught browser errors");
    result.status = "passed";
  } catch (error) {
    result.failure = error.stack ?? String(error);
    result.actualUrl = page.url();
  } finally {
    await context.close();
  }
}

function card(section, title) {
  return section.locator('[data-slot="card"]').filter({ hasText: title });
}

async function calendar(page, section) {
  const monthCard = card(section, "Lịch tháng");
  const agendaCard = card(section, "Hạn việc theo ngày");
  const monthPicker = monthCard.getByRole("button", { name: /^Chọn tháng/ });
  const yearPicker = monthCard.getByRole("button", { name: /^Chọn năm/ });
  const prev = monthCard.getByRole("button", { name: "Tháng trước", exact: true });
  const next = monthCard.getByRole("button", { name: "Tháng sau", exact: true });

  for (const control of [monthPicker, yearPicker, prev, next]) {
    const box = await control.boundingBox();
    assert.ok(box && box.x >= 0 && box.x + box.width <= viewport.width, "Calendar control does not fit at 390 px");
  }
  assert.match(await monthPicker.innerText(), /tháng 12/i);
  assert.match(await yearPicker.innerText(), /2026/);
  await next.tap();
  assert.match(await monthPicker.innerText(), /tháng 1$/i);
  assert.match(await yearPicker.innerText(), /2027/);
  assert.match(await agendaCard.getByRole("button", { name: /^Chọn năm/ }).innerText(), /2026/);
  await prev.tap();
  assert.match(await monthPicker.innerText(), /tháng 12/i);
  assert.match(await yearPicker.innerText(), /2026/);
  await monthPicker.tap();
  await page.getByRole("option", { name: /^tháng 12$/i }).tap();
  await yearPicker.tap();
  await page.getByRole("option", { name: "2026", exact: true }).tap();
  const deadline = monthCard.getByRole("button", { name: /^22 .*việc đến hạn/ });
  await deadline.tap();
  await monthCard.getByRole("button", { name: /^T-187 Retry/ }).waitFor();
  assert.equal(await deadline.getAttribute("aria-pressed"), "true");
  return { monthRollover: "2026-12 ↔ 2027-01", selectedDeadline: "2026-12-22", visibleTask: "T-187" };
}

async function miniCalendar(_page, section) {
  const agenda = card(section, "Hạn việc theo ngày");
  const mini = agenda.getByRole("group", { name: "Lịch hạn việc 5 ngày" });
  const year = agenda.getByRole("button", { name: /^Chọn năm/ });
  await agenda.getByRole("button", { name: "Tháng sau", exact: true }).tap();
  assert.match(await year.innerText(), /2027/);
  await mini.getByRole("button", { name: /16 tháng 1\D+2027/ }).tap();
  await agenda.getByRole("button", { name: "Tháng trước", exact: true }).tap();
  assert.match(await year.innerText(), /2026/);
  await mini.getByRole("button", { name: "5 ngày sau", exact: true }).tap();
  const day = mini.getByRole("button", { name: /22 tháng 12\D+2026/ });
  await day.tap();
  assert.equal(await day.getAttribute("aria-pressed"), "true");
  await agenda.getByRole("button", { name: /^T-187 Retry/ }).waitFor();
  await mini.getByRole("button", { name: "5 ngày trước", exact: true }).tap();
  assert.equal(await mini.getByRole("button", { name: /16 tháng 12\D+2026/ }).getAttribute("aria-pressed"), "true");
  return { selectedDeadline: "2026-12-22", visibleTask: "T-187", returnedTo: "2026-12-16" };
}

async function gantt(_page, section) {
  const roadmap = card(section, "Lộ trình sprint");
  await roadmap.scrollIntoViewIfNeeded();
  const timeline = roadmap.getByRole("region", { name: "Tiến độ công việc theo thời gian" });
  const sidebar = timeline.locator("[data-roadmap-ui=gantt-sidebar]");
  const hide = roadmap.getByRole("button", { name: "Ẩn danh sách", exact: true });
  await hide.tap();
  assert.equal(await sidebar.count(), 0);
  const show = roadmap.getByRole("button", { name: "Hiện danh sách", exact: true });
  assert.equal(await show.getAttribute("aria-expanded"), "false");

  await roadmap.getByLabel("Đến công việc").selectOption("T-207");
  const bar = timeline.getByRole("img", { name: /^T-207 ·/ });
  const barInTimeline = () => bar.evaluate((element) => {
    const box = element.getBoundingClientRect();
    const area = element.closest("[role=region]").getBoundingClientRect();
    return box.left >= area.left && box.left < area.right && box.top >= area.top && box.bottom <= area.bottom;
  });
  assert.ok(await barInTimeline(), "Jump to task did not bring the bar into view");
  await roadmap.getByLabel("Thu phóng").selectOption("400");
  assert.ok(await barInTimeline(), "Zoom moved the selected task out of view");

  await show.tap();
  assert.equal(await hide.getAttribute("aria-expanded"), "true");
  const row = sidebar.getByRole("button", { name: /^T-207 ·/ });
  await row.press("Enter");
  assert.equal(await row.getAttribute("aria-pressed"), "true");
  assert.ok(await barInTimeline(), "Sidebar selection did not bring the bar into view");
  const beforeToday = await timeline.evaluate((element) => element.scrollLeft);
  await roadmap.getByRole("button", { name: "Hôm nay", exact: true }).tap();
  const afterToday = await timeline.evaluate((element) => element.scrollLeft);
  assert.ok(afterToday < beforeToday, `Today did not scroll backward: ${beforeToday} → ${afterToday}`);
  const marker = timeline.getByText(/^Hôm nay/);
  await marker.waitFor();
  assert.ok(await marker.evaluate((element) => {
    const label = element.getBoundingClientRect();
    const region = element.closest("[role=region]").getBoundingClientRect();
    return label.right > region.left && label.left < region.right
      && label.bottom > region.top && label.top < region.bottom;
  }), "Today marker is outside the visible timeline");
  return { task: "T-207", zoom: 400, beforeToday, afterToday };
}

async function keyboard(page, section) {
  const tree = section.getByRole("tree");
  const root = tree.getByRole("treeitem", { name: "src", exact: true });
  const folder = tree.getByRole("treeitem", { name: "components", exact: true });
  const file = tree.getByRole("treeitem", { name: "package.json", exact: true });
  await tree.focus();
  await page.waitForFunction(() => document.activeElement?.getAttribute("data-node-id") === "src");
  await page.keyboard.press("ArrowLeft");
  assert.equal(await root.getAttribute("aria-expanded"), "false");
  await page.keyboard.press("ArrowRight");
  assert.equal(await root.getAttribute("aria-expanded"), "true");
  await page.keyboard.press("ArrowDown");
  assert.ok(await folder.evaluate((element) => element === document.activeElement));
  await page.keyboard.press("ArrowUp");
  assert.ok(await root.evaluate((element) => element === document.activeElement));
  await page.keyboard.press("ArrowRight");
  assert.ok(await folder.evaluate((element) => element === document.activeElement));
  await page.keyboard.press("End");
  assert.ok(await file.evaluate((element) => element === document.activeElement));
  await page.keyboard.press("Enter");
  assert.equal(await file.getAttribute("aria-selected"), "true");
  await page.keyboard.press("Space");
  assert.equal(await file.getAttribute("aria-selected"), "false");

  const trigger = section.getByRole("button", { name: "Chọn nhãn", exact: true });
  const remove = section.getByRole("button", { name: "Xoá nhãn Xác thực", exact: true });
  await trigger.press("Enter");
  const search = page.getByRole("combobox", { name: "Tìm nhãn" });
  await search.fill("Xác thực");
  await search.press("Enter");
  await remove.waitFor();
  await search.press("Escape");
  await page.waitForFunction(() => document.activeElement?.textContent?.trim() === "Chọn nhãn");
  await remove.press("Space");
  await remove.waitFor({ state: "detached" });
  assert.ok(await trigger.evaluate((element) => element === document.activeElement));
  return { selectedFile: "package.json", addedAndRemovedTag: "Xác thực", focusReturned: true };
}

try {
  browser = await chromium.launch();
  report.chromium = browser.version();
  await runCase("Month calendar touch", "Tap next and previous in Lịch tháng, open both pickers and tap 22/12.", calendar);
  await runCase("Mini calendar touch", "In Hạn việc theo ngày, tap Jan 16 then return to December, advance five days and tap Dec 22.", miniCalendar);
  await runCase("Gantt navigation", "Hide tasks, jump to T-207, choose 400%, reopen tasks, press Enter on T-207, then tap Hôm nay.", gantt);
  await runCase("Tree and Tags keyboard", "Focus the tree, use arrows and End, toggle package.json with Enter/Space, then add/remove Xác thực by keyboard.", keyboard);
} catch (error) {
  report.failure = error.stack ?? String(error);
} finally {
  await browser?.close();
  report.passed = !report.failure && report.cases.length === 4 && report.cases.every(({ status }) => status === "passed");
  await writeFile(new URL("../evidence/kibo-ui.json", import.meta.url), JSON.stringify(report, null, 2) + "\n");
}

for (const result of report.cases) {
  console.log(`${result.status}: ${result.name}`);
  if (result.failure) console.error(result.failure);
}
if (report.failure) console.error(report.failure);
process.exitCode = report.passed ? 0 : 1;
