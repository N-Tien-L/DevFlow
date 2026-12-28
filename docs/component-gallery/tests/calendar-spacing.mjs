import { chromium } from "playwright-core";
import assert from "node:assert/strict";

const browser = await chromium.launch();
const out = "evidence/review/choices/";
try {
  const page = await browser.newPage();
  page.setDefaultTimeout(3500);
  await page.goto("http://127.0.0.1:4180/#calendar");
  const calendar = page.locator('[class*="@container/month"]').first();
  const day = n => calendar.locator('button[aria-label^="' + n + ' "][aria-pressed]');
  await day(16).waitFor();
  await page.evaluate(() => document.fonts.ready);
  for (const width of [1840, 1440, 1280, 1024, 768, 640, 560, 390, 320]) {
    await page.setViewportSize({ width, height: 960 });
    await day(16).click();
    const measurements = await calendar.evaluate(root => {
      const badge = root.querySelector("button[aria-current=date] span:last-child");
      const date = badge.previousElementSibling.getBoundingClientRect();
      const count = badge.getBoundingClientRect();
      const size = el => parseFloat(getComputedStyle(el).fontSize);
      const label = root.querySelector("h3 [aria-hidden]") ;
      return {
        unused: root.clientWidth - root.firstElementChild.clientWidth,
        day: size(label.firstElementChild), month: size(label.lastElementChild),
        gap: Math.round(Math.max(count.top-date.bottom, date.top-count.bottom, count.left-date.right)),
        overflow: document.documentElement.scrollWidth - innerWidth
      };
    });
    console.log(width, measurements);
    assert.equal(measurements.unused, 0);
    assert.equal(measurements.overflow, 0);
    assert.ok(measurements.gap >= (width >= 1024 ? 6 : 2));
    if (width >= 1024) assert.ok(measurements.day >= 80 && measurements.month >= 18);
    if ([1840, 768, 390].includes(width)) {
      await calendar.screenshot({path:out+"month-"+width+".png"});
    }
    await day(18).click();
    await calendar.getByRole("button", {name:/^T-181/}).waitFor();
    if (width === 1840) {
      await calendar.screenshot({path:out+"month-single.png"});
      await calendar.locator("[data-next-day]").first().click();
      await page.waitForFunction(() => document.activeElement.matches(".month-cell[aria-pressed=true]"));
      assert.equal(await day(21).getAttribute("aria-pressed"), "true");
    }
  }
  await page.setViewportSize({width:1440,height:900});
  await page.getByRole("button",{name:"Đổi giao diện"}).click();
  await page.getByRole("button",{name:"Đổi sang tiếng Anh"}).click();
  await day(16).click();
  await calendar.screenshot({path:out+"month-dark-en.png"});
} finally { await browser.close(); }
