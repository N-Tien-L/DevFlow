import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import { gzipSync } from "node:zlib";

const browser = await chromium.launch();
const url = "http://127.0.0.1:4183/";
const result = { url, version: browser.version(), direct: [], errors: [], cases: [] };
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
  const paths = [];
  page.on("request", (r) => paths.push(r.url()));
  page.on("pageerror", (e) => result.errors.push(e.message));
  page.setDefaultTimeout(5500);
  await page.addInitScript(() => {
    window.shifts = [];
    new PerformanceObserver((list) => {
      for (const shift of list.getEntries()) if (!shift.hadRecentInput) window.shifts.push(shift.value);
    }).observe({ type: "layout-shift", buffered: true });
  });
  await page.goto(url + "#board", { waitUntil: "networkidle" });
  await page.locator("[data-task=T-201]").waitFor();
  await page.evaluate(() => document.fonts.ready.then(() => {}));
  const entries = await page.evaluate(() =>
    [...performance.getEntriesByType("navigation"), ...performance.getEntriesByType("resource")].map((e) => ({
      path: new URL(e.name).pathname,
      transferSize: e.transferSize,
      encodedBodySize: e.encodedBodySize,
      decodedBodySize: e.decodedBodySize,
    })),
  );
  result.initial = {
    requestCount: paths.length,
    resources: entries,
    totals: {},
    shifts: await page.evaluate(() => window.shifts),
  };
  for (const k of ["transferSize", "encodedBodySize", "decodedBodySize"])
    result.initial.totals[k] = entries.reduce((s, r) => s + r[k], 0);
  for (const ext of ["js", "css"]) {
    let raw = 0,
      gzip = 0;
    for (const r of entries.filter((e) => e.path.endsWith("." + ext))) {
      const content = Buffer.from(await (await fetch(new URL(r.path, url))).arrayBuffer());
      raw += content.length;
      gzip += gzipSync(content).length;
    }
    result.initial[ext] = { raw, gzip };
  }
  assert.ok(paths.every((p) => p.startsWith(url)));
  assert.ok(!paths.some((p) => /KiboRoadmap|Chart|AiCodeHighlight|MantineSection/.test(p)));
  result.cases.push("First load and deferred chunks");
  for (const id of ["shadcn", "kibo", "ai", "table", "feedback", "mantine", "overview"]) {
    const p = await browser.newPage();
    p.setDefaultTimeout(6000);
    await p.goto(url + "#" + id);
    const ready = p.locator("#" + id);
    await ready.first().waitFor();
    await p.locator("nav a[href='#board']").first().click();
    await p.locator("[data-task=T-201]").waitFor();
    await p.goBack();
    await ready.first().waitFor();
    assert.equal(p.url(), url + "#" + id);
    result.direct.push(id);
    await p.close();
  }
  result.cases.push("Direct anchors and browser Back");
  const fail = await browser.newPage();
  fail.setDefaultTimeout(5000);
  await fail.route("**/KiboRoadmap-*.js", (r) => r.abort());
  await fail.goto(url + "#calendar");
  await fail.evaluate(() => window.scrollTo({ top: document.body.scrollHeight, behavior: "instant" }));
  await fail.getByText("Không tải được lộ trình.").waitFor();
  assert.equal(await fail.locator("main").count(), 1);
  await fail.locator("nav a[href='#board']").first().click();
  await fail.locator("[data-task=T-201]").waitFor();
  result.cases.push("Isolated roadmap chunk failure, navigation alive");
  assert.deepEqual(result.errors, []);
  console.log(result.cases, result.initial.totals, result.initial.js, result.initial.css);
} finally {
  await browser.close();
  await writeFile("evidence/loading.json", JSON.stringify(result, null, 2));
}
