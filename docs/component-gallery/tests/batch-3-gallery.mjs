import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { desktop, mobile, setAppearance } from "./product-harness.mjs";

const browser = await chromium.launch();
const cases = [desktop, mobile].flatMap(viewport =>
  ["vi", "en"].flatMap(lang => ["light", "dark"].map(theme => [viewport, lang, theme])));
try {
  for (const [viewport, lang, theme] of cases) {
    const page = await browser.newPage({ viewport, hasTouch: viewport === mobile });
    page.setDefaultTimeout(5000);
    const t = (vi, en) => lang === "vi" ? vi : en;
    const issues = [];
    page.on("pageerror", error => issues.push(error.message));
    page.on("console", event => { if (event.type() === "error") issues.push(event.text()); });
    await page.route("**/*", route => {
      if (new URL(route.request().url()).origin === "http://127.0.0.1:4180") return route.continue();
      issues.push("Non-local request");
      return route.abort();
    });
    await page.goto("http://127.0.0.1:4180/#batch-3");
    await setAppearance(page, { lang, theme });
    const button = name => page.getByRole("button", { name, exact: true });
    const review = page.locator("[data-board-review]");
    const task = id => review.getByRole("link", { name: new RegExp("^" + id) });
    const next = button(t("Trang sau", "Next page"));
    const prev = button(t("Trang trước", "Previous page"));
    const firstTask = await review.locator("[data-review-task]").first().getAttribute("data-review-task");
    await next.click();
    assert.notEqual(await review.locator("[data-review-task]").first().getAttribute("data-review-task"), firstTask);
    const lastOnPage = review.locator("[data-review-task]").last();
    await lastOnPage.scrollIntoViewIfNeeded();
    const anchorId = await lastOnPage.getAttribute("data-review-task");
    const scroll = await page.evaluate(() => scrollY);
    await lastOnPage.click();
    await review.getByRole("heading", { name: new RegExp("^" + anchorId) }).waitFor();
    await page.goBack();
    await task(anchorId).waitFor();
    assert.ok(await prev.isEnabled());
    await page.waitForFunction(({ anchorId, scroll }) =>
      document.activeElement?.getAttribute("data-review-task") === anchorId && Math.abs(scrollY - scroll) <= 1,
      { anchorId, scroll });
    await prev.click();
    await review.getByLabel(t("Độ ưu tiên", "Priority"), { exact: true }).selectOption("high");
    const original = task("T-201");
    await original.focus();
    await page.keyboard.press("Enter");
    await review.getByRole("heading", { name: /^T-201/ }).waitFor();
    await page.goBack();
    await original.waitFor();
    assert.equal(await review.getByLabel(t("Độ ưu tiên", "Priority"), { exact: true }).inputValue(), "high");
    await page.waitForFunction(() => document.activeElement?.getAttribute("data-review-task") === "T-201");
    if (viewport === mobile) await original.tap();
    else await original.click();
    await review.getByRole("link", { name: t("Mở board", "Open board"), exact: true }).click();
    await review.getByLabel(t("Tìm task", "Find tasks")).fill("T-");
    await button(t("Danh sách", "List")).click();
    const check = id => review.getByRole("checkbox", { name: id, exact: true });
    await check("T-201").check();
    await button(t("Trang sau", "Next page")).click();
    await check("T-181").check();
    await review.getByLabel(t("Thao tác hàng loạt", "Bulk action"), { exact: true }).selectOption("archive");
    await review.getByLabel(t("Mô phỏng lỗi một task", "Simulate one task failing")).check();
    await button(t("Xem trước", "Preview")).click();
    assert.match(await page.getByRole("dialog").innerText(), /Platform[\s\S]*2/);
    await button(t("Xác nhận", "Confirm")).click();
    assert.equal(await task("T-201").count(), 0);
    assert.ok(await check("T-181").isChecked());
    await button(t("Tiến độ và lịch sử", "Progress and activity")).click();
    assert.equal(await review.locator("[data-progress-total]").textContent(), "14");
    assert.match(await review.locator("[data-activity]").innerText(), /T-201/);
    await next.click();
    assert.doesNotMatch(await review.locator("[data-activity]").innerText(), /T-201/);
    await button(t("Xem các task", "View tasks")).click();
    assert.equal(await review.locator("[data-review-task]").count(), 14);
    await review.getByRole("link", { name: t("Việc của tôi", "My tasks"), exact: true }).click();
    assert.equal(await task("T-201").count(), 0);
    await task("T-181").waitFor();
    await review.getByRole("link", { name: "Platform", exact: true }).click();
    await review.getByText(t("Cài đặt board", "Board settings"), { exact: true }).click();
    await button(t("Lưu trữ board", "Archive board")).click();
    await review.getByRole("status").filter({ hasText: t("Chỉ đọc", "Read only") }).waitFor();
    await button(t("Danh sách", "List")).click();
    assert.equal(await button(t("Xem trước", "Preview")).count(), 0);
    await button(t("Khôi phục board", "Restore board")).click();
    await review.getByRole("link", { name: "Design", exact: true }).click();
    await review.getByText(t("Bộ lọc đã lưu", "Filter presets"), { exact: true }).click();
    assert.deepEqual(await review.getByLabel(t("Phạm vi preset", "Preset scope")).locator("option").evaluateAll(nodes => nodes.map(node => node.value)), ["PERSONAL"]);
    await button(t("Tiến độ và lịch sử", "Progress and activity")).click();
    await review.getByText(t("Chưa đủ dữ liệu cho board này.", "Data is unavailable for this board.")).waitFor();
    assert.equal(await review.locator("[data-progress-total]").count(), 0);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
    assert.deepEqual(issues, []);
    console.log(viewport.width, lang, theme, "PASS T-201/T-181 journey, 14 active platform tasks");
    await page.close();
  }
} finally {
  await browser.close();
}
