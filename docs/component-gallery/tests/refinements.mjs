import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
const browser = await chromium.launch();
const base = process.env.GALLERY_URL || "http://127.0.0.1:4183/";
const dir = "evidence/review/after/";
const checks = [];
try {
  for (const lang of ["vi", "en"]) {
    const p = await browser.newPage({
      viewport: { width: 390, height: 844 },
      hasTouch: true,
      reducedMotion: "reduce",
    });
    p.setDefaultTimeout(5500);
    await p.goto(base + "#backlog");
    await p.getByRole("table").waitFor();
    if (lang === "en") await p.getByLabel("Đổi sang tiếng Anh").tap();
    else await p.getByLabel("Đổi giao diện").tap();
    const result = { lang };
    checks.push(result);
    result.statusRight = await p
      .locator("tbody tr td:nth-child(4) span")
      .first()
      .evaluate((el) => el.getBoundingClientRect().right);
    assert.ok(result.statusRight <= 375);
    result.headerTargets = await p
      .locator("header button")
      .evaluateAll((nodes) => nodes.map((el) => [el.offsetWidth, el.offsetHeight]));
    await p.goto(base + "#notifications");
    const notice = p.locator("main li button").first();
    await notice.tap();
    await p.getByRole("button",{name:lang==="vi"?"Xem công việc":"View task",exact:true}).tap();
    await p.locator("[data-detail]").waitFor();
    await p.goto(base + "#notifications");
    result.notice = await notice.innerText();
    assert.match(result.notice, /Đã đọc|Read/i);
    await notice.locator("svg.lucide-circle-alert").waitFor();
    await p.screenshot({ path: dir + "read-" + lang + ".png" });
    await p.goto(base + "#calendar");
    await p.locator("main h2").waitFor();
    await p.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
    const lane = p.locator("[data-gantt-feature=T-201]");
    await lane.waitFor();
    await p.evaluate(() => window.scrollTo(0, document.body.scrollHeight));
    await p.waitForTimeout(400);
    result.zoom = await p.getByLabel(lang === "vi" ? "Thu phóng" : "Zoom").inputValue();
    assert.equal(result.zoom, "150");
    result.bar = await lane.evaluate((el) => ({
      width: el.clientWidth,
      text: el.textContent,
      labelWidth: el.firstChild.offsetWidth,
      overflow: getComputedStyle(el).overflow,
    }));
    await p.screenshot({ path: dir + "roadmap-" + lang + ".png" });
    result.markerInset = await p.locator("[data-roadmap-ui=gantt-sidebar]").evaluate((sidebar) => {
      const marker = sidebar.parentElement.querySelector(".group.pointer-events-auto.sticky");
      return marker.getBoundingClientRect().left - sidebar.getBoundingClientRect().right;
    });
    assert.ok(result.markerInset >= 0, "Today label behind sidebar");
    await p.close();
  }
} finally {
  await writeFile(dir + "refinements.json", JSON.stringify(checks, null, 2));
  await browser.close();
}
