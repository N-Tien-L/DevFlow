import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import assert from "node:assert/strict";
const base = process.env.GALLERY_URL ?? "http://127.0.0.1:4183/";
const browser = await chromium.launch();
const report = { version: browser.version(), base, checks: [], violations: [] };
async function check(theme) {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  await page.addInitScript((theme) => localStorage.setItem("devflow-gallery-theme", theme), theme);
  await page.goto(base, { waitUntil: "networkidle" });
  await page.addScriptTag({ path: "node_modules/axe-core/axe.min.js" });
  for (const route of process.env.ROUTES?.split(",") ?? [
    "board",
    "dashboard",
    "detail",
    "backlog",
    "calendar",
    "triage",
    "notifications",
    "settings",
    "shadcn",
    "mantine",
    "kibo",
    "table",
    "ai",
    "feedback",
    "compare/table",
    "compare/calendar",
    "compare/board",
  ]) {
    await page.evaluate((r) => (location.hash = r), route);
    await page.waitForTimeout(400);
    await page.waitForFunction(() => !document.querySelector("main > [role=status]"));
    const { violations, passes, incomplete } = await page.evaluate(async () => {
      const results = await window.axe.run(document, {
        runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21aa"] },
      });
      return {
        passes: results.passes.length,
        incomplete: results.incomplete.map((r) => r.id),
        violations: results.violations.map(({ id, nodes }) => ({
          id,
          count: nodes.length,
          samples: nodes
            .slice(0, 4)
            .map(({ html, failureSummary }) => [html.slice(0, 200), failureSummary.slice(0, 330)]),
        })),
      };
    });
    report.checks.push({ theme, route, passes, incomplete });
    for (const issue of violations) report.violations.push({ theme, route, ...issue });
  }
  await page.close();
}
try {
  await Promise.all(["light", "dark"].map(check));
} finally {
  await browser.close();
  await writeFile("evidence/accessibility.json", JSON.stringify(report, null, 2));
}
console.log(
  report.checks.length,
  report.violations.map((v) => [v.theme, v.route, v.id, v.count]),
);
assert.equal(report.violations.length, 0);
