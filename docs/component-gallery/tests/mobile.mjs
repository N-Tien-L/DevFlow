import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
const url = process.env.GALLERY_URL ?? "http://127.0.0.1:4183/";
const browser = await chromium.launch();
const report = { url, version: browser.version(), passed: [], errors: [] };
const page = await browser.newPage({ viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true });
page.setDefaultTimeout(5000);
page.on("pageerror", (e) => report.errors.push(e.message));
page.on("console", (m) => {
  if (["error", "warning"].includes(m.type())) report.errors.push(m.text());
});
const tap = (name) => page.getByRole("button", { name, exact: true }).tap();
async function route(hash) {
  await page.goto(url + "#" + hash);
  await page.waitForURL(url + "#" + hash);
}
try {
  await route("board");
  const from = page.locator("[data-task='T-201'] button").first();
  const to = page.locator("[data-task='T-198'] button").first();
  await from.waitFor();
  await page.evaluate(() => document.fonts.ready.then(() => {}));
  const cdp = await page.context().newCDPSession(page);
  const touch = async (type, x, y) =>
    cdp.send("Input.dispatchTouchEvent", { type, touchPoints: x === undefined ? [] : [{ x, y }] });
  const a = await from.boundingBox(),
    b = await to.boundingBox();
  await touch("touchStart", a.x + 30, a.y + 6);
  await page.waitForTimeout(240);
  for (let i = 1; i <= 10; i++) await touch("touchMove", a.x + 30, a.y + 6 + ((b.y - a.y) * i) / 10);
  await touch("touchEnd");
  await page.waitForTimeout(200);
  assert.equal(await page.locator("[data-task]").first().getAttribute("data-task"), "T-198");
  report.passed.push("390×844 touch drag");
  await page.locator("[data-task='T-201'] button").last().tap();
  await tap("Về bảng Kanban");
  await page.locator("[data-task='T-201']").waitFor();
  await route("compare/board");
  await page.locator("[data-task='T-201'] select").selectOption("review");
  await tap("Chuyển nhanh");
  await page.locator("[data-column=backlog] [data-task='T-201']").waitFor();
  await tap("Thẻ có hạn");
  await page.locator("[data-column=review] [data-task='T-201']").waitFor();
  report.passed.push("Mobile detail back + separate board tabs");
  await route("compare/table");
  const input = page.getByRole("searchbox");
  await input.fill("T-201");
  await tap("Theo ưu tiên");
  assert.equal(await input.inputValue(), "");
  await tap("Bảng chi tiết");
  assert.equal(await input.inputValue(), "T-201");
  await route("compare/calendar");
  await page.getByRole("button", { name: /22 thg 12.*việc đến hạn/ }).tap();
  await tap("Lịch 5 ngày");
  await page.getByRole("group", { name: "Lịch hạn việc 5 ngày" }).waitFor();
  await tap("Theo tháng");
  assert.equal(
    await page.getByRole("button", { name: /22 thg 12.*việc đến hạn/ }).getAttribute("aria-pressed"),
    "true",
  );
  report.passed.push("Table filter and selected date retained across mobile tabs");
  await page.setViewportSize({ width: 740, height: 360 });
  await route("board");
  await tap("Phím tắt");
  await tap("Đóng");
  await tap("Tạo công việc");
  await page.locator("dialog[open] input").fill("Landscape");
  await tap("Tạo");
  await page.getByText("Landscape", { exact: true }).waitFor();
  await page.keyboard.press("Control+k");
  await page.getByRole("dialog").waitFor();
  await page.keyboard.press("Escape");
  await page.getByRole("dialog").waitFor({ state: "hidden" });
  report.passed.push("740×360 help, create and Spotlight");
  assert.deepEqual(report.errors, []);
  console.log(report.passed);
} finally {
  await browser.close();
  await writeFile("evidence/mobile.json", JSON.stringify(report, null, 2));
}
