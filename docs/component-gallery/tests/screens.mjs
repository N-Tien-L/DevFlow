import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import assert from "node:assert/strict";

const browser = await chromium.launch();
const base = process.env.GALLERY_URL ?? "http://127.0.0.1:4183/";
const report = { chromium: browser.version(), base, cases: [], errors: [] };
const routes = process.env.ROUTES?.split(",") ?? [
  "board",
  "detail",
  "backlog",
  "calendar",
  "triage",
  "notifications",
  "settings",
  "dashboard",
  "overview",
  "shadcn",
  "kibo",
  "ai",
  "table",
  "feedback",
  "mantine",
  "compare/board",
  "compare/calendar",
  "compare/table",
];
async function run(width, height, theme) {
  const context = await browser.newContext({
    viewport: { width, height },
    hasTouch: width < 800,
    timezoneId: "Asia/Ho_Chi_Minh",
  });
  const page = await context.newPage();
  page.setDefaultTimeout(6000);
  let route = "";
  const issue = (message) => report.errors.push({ width, theme, route, message });
  page.on("pageerror", (e) => issue(e.message));
  page.on("console", (m) => {
    if (["warning", "error"].includes(m.type())) issue(m.text().slice(0, 300));
  });
  page.on("request", (r) => {
    if (!r.url().startsWith(base) && r.url().startsWith("http")) issue("external " + r.url().split("?")[0]);
  });
  await page.addInitScript((theme) => localStorage.setItem("devflow-gallery-theme", theme), theme);
  for (route of routes) {
    try {
      await page.goto(base + "#" + route, { waitUntil: "load" });
      await page.locator("main").waitFor();
      await page.waitForFunction(() => !document.querySelector("main > [role=status]"));
      await page.evaluate(() => document.fonts.ready.then(() => {}));
      await page.waitForTimeout(380);
      const item = await page.evaluate(() => {
        const main = document.querySelector("main");
        const all = [...document.querySelectorAll("[id]")].map((el) => el.id);
        return {
          main: document.querySelectorAll("main").length,
          overflow: Math.max(
            main.scrollWidth - main.clientWidth,
            document.documentElement.scrollWidth - innerWidth,
          ),
          ids: all.filter((id, i) => id && i !== all.indexOf(id)),
          content: main.innerText.length,
          failed: !!main.querySelector(":scope > [role=alert]"),
          theme: document.documentElement.classList.contains("dark") ? "dark" : "light",
        };
      });
      if (
        item.main !== 1 ||
        item.overflow > 1 ||
        item.failed ||
        item.ids.length ||
        item.theme !== theme ||
        item.content < 140
      )
        issue(JSON.stringify(item));
      const photo = ["board", "calendar", "triage", "mantine", "compare/board", "dashboard", "kibo"].includes(
        route,
      );
      const path = photo ? "evidence/" + route.replace("/", "-") + "-" + width + "-" + theme + ".png" : null;
      if (route === "mantine") {
        await page
          .locator(".mantine-DonutChart-root")
          .evaluate((el) => el.scrollIntoView({ behavior: "instant", block: "center" }));
      }
      if (path) await page.screenshot({ path, animations: "disabled" });
      report.cases.push({ width, height, route, path, ...item });
    } catch (e) {
      issue(e.message.slice(0, 250));
    }
  }
  await context.close();
}
try {
  for (const theme of process.env.QUICK ? ["light"] : ["light", "dark"]) {
    await Promise.all(
      [
        [1440, 900],
        [768, 1024],
        [390, 844],
      ].map(([w, h]) => run(w, h, theme)),
    );
  }
} finally {
  await browser.close();
  await writeFile("evidence/screens.json", JSON.stringify(report, null, 2));
  console.log(
    report.cases.length + " renders, " + report.errors.length + " issues",
    report.errors.slice(0, 5),
  );
}
assert.equal(report.errors.length, 0);
