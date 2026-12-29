import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { atRoute, demo, openProduct, setAppearance } from "./product-harness.mjs";
import { readFile } from "node:fs/promises";

const browser = await chromium.launch();
let failures = 0;
try {
  for (const viewport of [{ width: 1440, height: 900 }, { width: 390, height: 844 }]) {
    const page = await browser.newPage({ viewport, hasTouch: viewport.width === 390 });
    page.setDefaultTimeout(4600);
    const issues = [];
    page.on("pageerror", error => issues.push(error.message));
    page.on("console", event => { if (event.type() === "error") issues.push(event.text()); });
    await page.route("**/*", route => {
      if (new URL(route.request().url()).origin === "http://127.0.0.1:4180") return route.continue();
      issues.push("Non-local request");
      return route.abort();
    });
    const button = name => page.getByRole("button", { name, exact: true });
    const link = name => page.getByRole("link", { name, exact: true });
    const section = kind => page.locator(`[data-workspace-review="${kind}"]:visible`);
    const switchRoute = async path => page.evaluate(path => { location.hash = "#product/" + path; }, path);
    try {
      await openProduct(page, "settings");
      await setAppearance(page, { lang: "en", theme: "light" });
      await link("Workspace settings").click();
      await atRoute(page, "settings/general");
      const general = section("general");
      const name = general.getByLabel("Workspace name", { exact: true });
      await name.fill("Preview Platform");
      const defaultBoard = general.getByLabel("Default board", { exact: true });
      await defaultBoard.selectOption("mobile");
      await button("Workspace picker").click();
      await button("Keep editing").click();
      assert.equal(await name.inputValue(), "Preview Platform");
      page.once("dialog", dialog => dialog.dismiss());
      await link("Settings").click();
      await atRoute(page, "settings/general");
      assert.equal(await name.inputValue(), "Preview Platform");
      await button("Save changes").click();
      await general.getByText("Workspace settings saved.").waitFor();
      await link("Settings").click();
      await atRoute(page, "settings");
      await page.locator('[data-settings]:visible').getByText("Preview Platform", { exact: true }).waitFor();
      await link("Workspace audit log").click();
      await atRoute(page, "settings/audit");
      const audit = section("audit");
      await audit.getByLabel("Source", { exact: true }).selectOption("AUTH");
      await audit.getByLabel("Action", { exact: true }).selectOption("WORKSPACE_SETTINGS_UPDATED");
      await audit.getByLabel("Actor", { exact: true }).selectOption("self");
      await audit.getByLabel("From", { exact: true }).fill("2026-12-15");
      await audit.getByLabel("To", { exact: true }).fill("2099-12-31");
      await button("Next page").click();
      const download = async name => {
        const pending = page.waitForEvent("download");
        await button(name).click();
        return readFile(await (await pending).path(), "utf8");
      };
      const entries = JSON.parse(await download("JSON"));
      assert.equal(entries.length, 5, "Includes settings mutation from the shared session and rows from other pages");
      const csv = await download("CSV");
      for (const entry of entries) assert.ok(csv.includes(entry.id));
      for (const [value, pattern] of [["busy", /already running/], ["limit", /row limit/], ["forbidden", /403/]]) {
        await audit.getByLabel("Export scenario").selectOption(value);
        await button("CSV").click();
        await audit.getByRole("alert").filter({ hasText: pattern }).waitFor();
        if (value === "busy") {
          // A busy exporter answers with Retry-After: both formats stay blocked for 5 seconds.
          const wait = audit.locator("[data-export-wait]");
          await wait.waitFor();
          assert.ok(await button("CSV").isDisabled());
          assert.ok(await button("JSON").isDisabled());
          await wait.waitFor({ state: "hidden", timeout: 7000 });
        }
      }
      await audit.getByLabel("Source", { exact: true }).selectOption("BOARD");
      await audit.getByLabel("Actor", { exact: true }).selectOption("sample-1");
      await audit.getByRole("cell", { name: "Board updated", exact: true }).first().waitFor();
      await demo(page, "role");
      await audit.getByRole("alert").filter({ hasText: /403/ }).waitFor();
      assert.equal(await audit.locator("[data-event-id]").count(), 0);
      await demo(page, "role-admin");
      await audit.locator("[data-event-id]").first().waitFor();
      await switchRoute("studio/settings/audit");
      await section("audit").getByRole("alert").filter({ hasText: /403/ }).waitFor();
      await switchRoute("studio/settings/general");
      await section("general").getByRole("alert").filter({ hasText: /403/ }).waitFor();
      if (viewport.width < 1024) await page.locator("[data-mobile-nav]").click();
      await page.locator("[data-workspace]:visible").click();
      await page.getByRole("menuitemradio", { name: "Preview Platform", exact: true }).click();
      await atRoute(page, "mobile/settings/general");
      await general.getByLabel("Workspace name").waitFor();
      assert.equal(await name.inputValue(), "Preview Platform");
      assert.equal(await defaultBoard.inputValue(), "mobile");
      assert.equal(await button("Delete workspace").count(), 0, "ADMIN cannot erase");
      await page.getByRole("menu").waitFor({ state: "hidden" });
      await page.getByRole("dialog").waitFor({ state: "hidden" });
      await switchRoute("settings/general");
      await atRoute(page, "settings/general");
      await demo(page, "role");
      await page.locator('[data-demo-action="role"]').waitFor({ state: "hidden" });
      await demo(page, "role");
      await button("Delete workspace").click();
      const confirm = general.getByLabel("Confirm workspace name");
      await confirm.fill("preview platform");
      assert.ok(await button("Confirm deletion").isDisabled());
      await confirm.fill("Preview Platform");
      await button("Confirm deletion").click();
      await general.getByRole("alert").filter({ hasText: /temporarily unavailable/ }).waitFor();
      assert.equal(await confirm.inputValue(), "Preview Platform");
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      await button("Confirm deletion").click();
      await atRoute(page, "workspaces");
      assert.equal(await page.getByText("Preview Platform", { exact: true }).count(), 0);
      await switchRoute("settings/general");
      await atRoute(page, "workspaces");
      await switchRoute("settings/audit");
      await atRoute(page, "workspaces");
      await page.getByRole("heading", { name: "Choose a workspace" }).waitFor();
      assert.deepEqual(issues, []);
      console.log(viewport.width, "PASS integrated settings and audit");
    } catch (error) {
      failures++;
      console.log(viewport.width, "FAIL", error);
    } finally { await page.close(); }
  }
} finally { await browser.close(); }
process.exitCode = Number(failures > 0);
