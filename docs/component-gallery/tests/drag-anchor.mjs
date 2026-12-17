import { chromium } from "playwright-core";
import assert from "node:assert/strict";

const browser = await chromium.launch();
const results = [];
try {
  for (const width of [1900, 1280]) {
    const page = await browser.newPage({ viewport: { width, height: 860 } });
    page.setDefaultTimeout(3000);
    await page.goto("http://127.0.0.1:4180/#team");
    const cards = page.locator('[data-column="review"] [data-task]');
    await cards.first().waitFor();
    await page.evaluate(() => document.fonts.ready);
    for (const index of [0, 1, (await cards.count()) - 1]) {
      const card = cards.nth(index);
      await card.scrollIntoViewIfNeeded();
      await page.waitForTimeout(200);
      const rect = await card.boundingBox();
      const x = rect.x + rect.width * 0.6;
      const y = rect.y + 23;
      await page.mouse.move(x, y);
      await page.mouse.down();
      const errors = [];
      for (const [dx, dy] of [[12, 0], [-90, -45], [-460, 0]]) {
        await page.mouse.move(x + dx, y + dy, { steps: 6 });
        await page.waitForTimeout(80);
        // The tilted card must pivot at the actual grab point, even off-center.
        const anchor = await page.locator("article[inert]").evaluate(card => {
          const tilted = card.parentElement;
          const frame = tilted.parentElement.getBoundingClientRect();
          const [ox, oy] = getComputedStyle(tilted).transformOrigin.split(" ").map(parseFloat);
          return { x: frame.left + ox, y: frame.top + oy };
        });
        errors.push(Math.round(Math.hypot(anchor.x - x - dx, anchor.y - y - dy)));
      }
      results.push({ width, index, errors });
      await page.keyboard.press("Escape");
      await page.mouse.up();
    }
    await page.close();
  }
  console.table(results);
  assert.ok(results.every(r => r.errors.every(px => px <= 2)), "Card left the grab point");
} finally {
  await browser.close();
}
