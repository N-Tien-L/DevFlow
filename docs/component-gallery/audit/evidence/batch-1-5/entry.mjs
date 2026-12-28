import assert from "node:assert/strict";
import { chromium } from "playwright-core";

const browser = await chromium.launch();
const base = "http://127.0.0.1:4180/";
try {
  for (const width of [1440, 1280, 768, 390, 360]) {
    const page = await browser.newPage({ viewport: { width, height: 840 } });
    const errors = [];
    page.on("pageerror", error => errors.push(error.name));
    page.on("console", message => {
      if (message.type() === "error") errors.push("console error");
    });
    page.setDefaultTimeout(7500);
    await page.goto(base + (width === 768 ? "#product" : ""));
    await page.locator("[data-dashboard]").first().waitFor();
    assert.equal(page.url(), base + "#product/dashboard");
    await page.locator("[data-demo]").click();
    await page.locator("[data-demo-action=gallery]").click();
    const link = page.locator("[data-open-product]");
    await link.waitFor();
    assert.equal(page.url(), base + "#board");
    const [headerHeight, overflow] = await page.locator("header").first().evaluate(
      el => [el.offsetHeight, document.documentElement.scrollWidth - innerWidth],
    );
    assert.ok(overflow <= 0);
    assert.ok(headerHeight <= 70, "Navigation wraps unexpectedly");
    await link.click();
    await page.locator("[data-dashboard]").first().waitFor();
    await page.goBack();
    await link.waitFor();
    await page.goForward();
    await page.locator("[data-demo]").click();
    await page.locator("[data-demo-action=login]").click();
    await page.locator('[data-identity="login"]').waitFor();
    await page.goto(base);
    await page.locator('[data-identity="login"]').waitFor();
    assert.deepEqual(errors, []);
    console.log(JSON.stringify({
      width, root: "dashboard", gallery: "board", back: true, forward: true,
      logoutLock: true, headerHeight, overflow, errors,
    }));
    await page.close();
  }
} finally {
  await browser.close();
}
