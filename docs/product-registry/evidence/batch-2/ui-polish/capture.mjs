import assert from "node:assert/strict";
import { chromium } from "../../../../component-gallery/node_modules/playwright-core/index.mjs";

const before = process.argv.includes("--before");
const browser = await chromium.launch();
const variants = [
  { name: "desktop", viewport: { width: 1440, height: 900 }, lang: "vi", theme: "light" },
  { name: "mobile", viewport: { width: 390, height: 844 }, lang: "vi", theme: "light" },
  { name: "compact", viewport: { width: 320, height: 700 }, lang: "en", theme: "dark" },
  { name: "tablet", viewport: { width: 768, height: 900 }, lang: "en", theme: "dark" },
  { name: "mirror", viewport: { width: 768, height: 900 }, lang: "vi", theme: "light", rtl: true },
  { name: "zoomed", viewport: { width: 1440, height: 900 }, lang: "vi", theme: "light", zoom: 2 },
];
try {
  for (const { name, viewport, lang, theme, rtl = false, zoom = 1 } of variants) {
    const page = await browser.newPage({ viewport, hasTouch: viewport.width <= 390 });
    const issues = [];
    page.on("pageerror", error => issues.push(error.message));
    page.on("console", message => { if (message.type() === "error") issues.push(message.text()); });
    await page.addInitScript(({ lang, theme }) => {
      localStorage.setItem("devflow.gallery.language", lang);
      localStorage.setItem("devflow-gallery-theme", theme);
    }, { lang, theme });
    for (const kind of ["general", "audit"]) {
      await page.goto("http://127.0.0.1:4180/#settings/" + kind);
      const review = page.locator("[data-workspace-review=" + kind + "]");
      await review.waitFor();
      await page.evaluate(async ({ rtl, zoom }) => {
        if (rtl) document.documentElement.dir = "rtl";
        if (zoom !== 1) document.documentElement.style.zoom = String(zoom);
        await document.fonts.ready;
      }, { rtl, zoom });
      if (name === "desktop" || (!before && name === "mobile")) {
        const path = new URL(`${before ? "before" : "after"}-${kind}-${name}.png`, import.meta.url).pathname;
        await review.screenshot({ path, animations: "disabled" });
      }
      const geometry = await review.evaluate(node => ({
        viewport: innerWidth,
        document: document.documentElement.scrollWidth,
        region: node.clientWidth,
        content: node.scrollWidth,
        rowStarts: [...node.querySelectorAll("[data-event-id]")].map(row =>
          [...row.children].map(cell => Math.round(cell.getBoundingClientRect().left))),
        headerStarts: [...node.querySelectorAll('[role="columnheader"]')]
          .map(cell => Math.round(cell.getBoundingClientRect().left)),
      }));
      console.log(JSON.stringify({ name, kind, ...geometry }));
      assert.deepEqual(issues, []);
      if (!before) {
        assert.ok(geometry.document <= geometry.viewport && geometry.content <= geometry.region, `${kind} at ${name} overflows`);
        if (kind === "audit") {
          assert.equal(geometry.rowStarts.length, 3);
          for (const row of geometry.rowStarts) assert.deepEqual(row, geometry.rowStarts[0], "Audit cell columns do not align");
          if (["desktop", "tablet", "mirror"].includes(name)) {
            assert.deepEqual(geometry.headerStarts, geometry.rowStarts[0], "Audit headings do not align with cells");
          }
        }
      }
    }
    await page.close();
  }
} finally {
  await browser.close();
}
