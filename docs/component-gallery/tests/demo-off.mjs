// Builds the prototype with VITE_DEMO_CONTROLS=false and checks that no review-only control or wording is left.
import assert from "node:assert/strict";
import { execFileSync, spawn } from "node:child_process";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";

const port = 4190;
const base = `http://127.0.0.1:${port}/`;
const root = fileURLToPath(new URL("..", import.meta.url));
const outDir = await mkdtemp(join(tmpdir(), "gallery-demo-off-"));
const vite = args => [["node_modules/vite/bin/vite.js", ...args, "--outDir", outDir], { cwd: root, env: { ...process.env, VITE_DEMO_CONTROLS: "false" }, stdio: "ignore" }];
execFileSync(process.execPath, ...vite(["build", "--emptyOutDir"]));
const server = spawn(process.execPath, ...vite(["preview", "--host", "127.0.0.1", "--port", String(port), "--strictPort"]));
const banned = /mô phỏng|giả lập|dữ liệu mẫu|sample data|simulat|GAP-\d|GAP-?0|\bdemo\b|\bfixture|\bmock\b|authoritative|idempotent/i;
const routes = ["dashboard", "my-tasks", "board", "backlog", "sprints", "calendar", "timeline", "sprint", "reports", "automation",
  "triage", "triage/142", "notifications", "settings", "settings/general", "settings/audit", "board/task/T-201", "board/task/T-204",
  "workspaces", "workspaces/new", "account", "invitations/accept", "boards"];
const guestRoutes = ["login", "register", "forgot-password", "reset-password", "verify-email"];
const found = [];
let browser;
try {
  for (let i = 0; i < 60; i++) {
    if (await fetch(base).then(res => res.ok, () => false)) break;
    await new Promise(resolve => setTimeout(resolve, 250));
  }
  browser = await chromium.launch();
const errors = [];
  const visited = new Set();
  await Promise.all(["vi", "en"].map(async lang => {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  page.on("pageerror", error => errors.push(error.message));
  const scan = async where => {
    const text = await page.evaluate(() => {
      const parts = [document.body.innerText];
      for (const node of document.querySelectorAll("[aria-label],[title],[placeholder]")) if (node.getClientRects().length)
        parts.push(node.getAttribute("aria-label") ?? "", node.getAttribute("title") ?? "", node.getAttribute("placeholder") ?? "");
      return parts.join("\n");
    });
    for (const line of new Set(text.split("\n"))) if (banned.test(line)) found.push(`${where}: ${line.trim().slice(0, 140)}`);
  };
    await page.goto(`${base}#product/dashboard`, { waitUntil: "networkidle" });
    await page.reload({ waitUntil: "networkidle" });
    for (const route of [...routes, "logout", ...guestRoutes]) {
      if (route === "logout") {
        await page.evaluate(() => { location.hash = "#product/workspaces"; });
        await page.locator("[data-logout]:visible").click();
        continue;
      }
      await page.evaluate(target => { location.hash = "#product/" + target; }, route);
      await page.waitForTimeout(500);
      if (await page.evaluate(() => document.documentElement.lang) !== lang) {
        const toggle = page.locator("[data-language]:visible");
        if (await toggle.isEnabled({ timeout: 500 }).catch(() => false)) await toggle.click({ timeout: 2000 }).catch(() => {});
      }
      if (guestRoutes.includes(route)) assert.ok(page.url().includes(route), `${route} redirected to ${page.url()}`);
      visited.add(route);
      // Features kept for later must not reach the real app view.
      assert.equal(await page.locator('[data-nav="dashboard"], [data-dashboard-scope-note], [data-ownership], [data-inbox] input[type="search"]').count(), 0, `${route} shows a future feature`);
      await scan(`${lang} ${route}`);
      if (route === "settings") for (const section of await page.locator("[data-section]:visible").all()) {
        await section.click();
        await scan(`${lang} settings/${await section.getAttribute("data-section")}`);
      }
      if (route === "automation") for (const tab of await page.locator("[data-automation-page] header button").all()) {
        await tab.click();
        await scan(`${lang} automation`);
      }
      if (route === "board" && await page.getByTestId("b7-open-chat").isVisible()) {
        await page.getByTestId("b7-open-chat").click();
        await scan(`${lang} chat`);
        await page.getByRole("button", { name: /Đóng chat|Close chat/ }).click();
      }
    }
    assert.equal(await page.locator("[data-demo]").count(), 0);
  }));
  assert.deepEqual(errors, []);
  assert.deepEqual([...new Set(found)], [], "Review-only wording is still visible with demo controls off");
  console.log("PASS demo controls off: no review-only wording on", visited.size, "routes, VI and EN");
} finally {
  await browser?.close();
  server.kill();
  await rm(outDir, { recursive: true, force: true });
}
