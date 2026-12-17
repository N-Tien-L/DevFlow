import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import assert from "node:assert/strict";
const browser = await chromium.launch();
const base = process.env.GALLERY_URL || "http://127.0.0.1:4183/";
const report = { base, version: browser.version(), errors: [], checks: [] };
try {
  const p = await browser.newPage({ viewport: { width: 1280, height: 720 } });
  p.on("pageerror", (e) => report.errors.push(e.message));
  p.setDefaultTimeout(6000);
  await p.goto(base + "#board");
  const cards = p.locator("[data-task]");
  await cards.first().waitFor();
  const count = await cards.count();
  for (let i = 0; i < 45; i++) {
    await p.keyboard.press("n");
    await p
      .locator("dialog[open] input")
      .fill("Đối soát triển khai và đồng bộ thông báo khi kết nối lại · " + i);
    await p.keyboard.press("Enter");
    await cards.nth(count + i).waitFor();
  }
  assert.equal(await cards.count(), count + 45);
  await p.locator("[data-task=T-210] select").selectOption("review");
  await p.getByRole("searchbox").fill("T-210");
  await p.locator("[data-column=review] [data-task=T-210]").waitFor();
  assert.equal(await cards.count(), 1);
  await p.getByRole("searchbox").fill("");
  await p.waitForTimeout(4500);
  for (const [width, height] of [
    [1280, 720],
    [390, 844],
  ]) {
    await p.setViewportSize({ width, height });
    await p.evaluate(() => scrollTo(0, 0));
    await p.waitForTimeout(250);
    const metrics = await p.evaluate(() => ({
      count: document.querySelectorAll("[data-task]").length,
      clipped: [...document.querySelectorAll("[data-open]")].filter((e) => e.scrollWidth > e.clientWidth + 1)
        .length,
      overflow: document.documentElement.scrollWidth - innerWidth,
      first: document.querySelector("[data-task]").getBoundingClientRect().top,
      moveWidth: document.querySelector("[data-task] select").getBoundingClientRect().width,
    }));
    report.checks.push({ width, height, ...metrics });
    await p.screenshot({ path: "evidence/review/after/dense-" + width + ".png" });
    assert.equal(metrics.clipped + metrics.overflow, 0);
    assert.equal(metrics.count, 60);
  }
  assert.deepEqual(report.errors, []);
} finally {
  await writeFile("evidence/review/after/density.json", JSON.stringify(report, null, 2));
  await browser.close();
}
