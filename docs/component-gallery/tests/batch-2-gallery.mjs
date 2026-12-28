import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { readFile } from "node:fs/promises";
const browser = await chromium.launch();
let failed = false;
async function scenario(width, id, run) {
  const page = await browser.newPage({ viewport: { width, height: width === 390 ? 844 : 900 } });
  const errors = [];
  page.setDefaultTimeout(4800);
  page.on("pageerror", error => errors.push(error.message));
  page.on("console", entry => { if (entry.type() === "error") errors.push(entry.text()); });
  await page.route("**/*", route => new URL(route.request().url()).origin === "http://127.0.0.1:4180"
    ? route.continue() : route.abort());
  try {
    await page.addInitScript(() => localStorage.setItem("devflow.gallery.language", "en"));
    await page.goto("http://127.0.0.1:4180/#settings/" + id);
    await run(page);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "Document overflows");
    assert.deepEqual(errors, []);
    console.log(id, width, "PASS");
  } catch (error) {
    failed = true;
    console.log(id, width, "FAIL", error.message);
  } finally { await page.close(); }
}

try {
  for (const width of [1440, 390]) {
    await scenario(width, "general", async page => {
      await page.getByLabel("Workspace name", { exact: true }).fill("Renamed DevFlow");
      await page.getByLabel("Default board", { exact: true }).selectOption("mobile");
      await page.getByRole("button", { name: "Workspace picker", exact: true }).click();
      await page.getByRole("button", { name: "Keep editing" }).click();
      assert.equal(await page.getByLabel("Workspace name", { exact: true }).inputValue(), "Renamed DevFlow");
      await page.getByRole("button", { name: "Save changes" }).click();
      await page.getByText("Workspace settings saved.").waitFor();
      await page.getByRole("button", { name: "Workspace picker", exact: true }).click();
      await page.getByRole("button", { name: "Renamed DevFlow" }).click();
      assert.equal(await page.getByLabel("Default board", { exact: true }).inputValue(), "mobile");
      await page.getByRole("button", { name: "Delete workspace", exact: true }).click();
      await page.getByLabel("Confirm workspace name").fill("renamed devflow");
      assert.ok(await page.getByRole("button", { name: "Confirm deletion" }).isDisabled());
      await page.getByLabel("Confirm workspace name").fill("Renamed DevFlow");
      await page.getByRole("button", { name: "Confirm deletion" }).click();
      await page.getByRole("alert").filter({ hasText: /temporarily unavailable/ }).waitFor();
      assert.equal(await page.getByLabel("Confirm workspace name").inputValue(), "Renamed DevFlow");
      await page.getByRole("button", { name: "Confirm deletion" }).click();
      await page.getByRole("button", { name: "Open previous link" }).click();
      await page.getByRole("alert").filter({ hasText: /no longer available/ }).waitFor();
      await page.getByRole("button", { name: "Studio" }).click();
      await page.getByRole("alert").filter({ hasText: /403/ }).waitFor();
    });
    await scenario(width, "audit", async page => {
      await page.getByLabel("Source", { exact: true }).selectOption("AUTH");
      await page.getByLabel("Action", { exact: true }).selectOption("WORKSPACE_SETTINGS_UPDATED");
      await page.getByLabel("Actor", { exact: true }).selectOption("self");
      await page.getByLabel("From", { exact: true }).fill("2026-12-15");
      await page.getByLabel("To", { exact: true }).fill("2026-12-22");
      await page.getByRole("button", { name: "Next page" }).click();
      assert.equal(await page.locator("[data-event-id]").count(), 1);
      const download = async (format) => {
        const pending = page.waitForEvent("download");
        await page.getByRole("button", { name: format, exact: true }).click();
        const item = await pending;
        return await readFile(await item.path(), "utf8");
      };
      const events = JSON.parse(await download("JSON"));
      assert.equal(events.length, 4);
      const csv = await download("CSV");
      for (const event of events) assert.ok(csv.includes(event.id));
      for (const state of ["busy", "limit", "forbidden"]) {
        await page.getByLabel("Export scenario").selectOption(state);
        await page.getByRole("button", { name: "CSV", exact: true }).click();
        await page.getByRole("alert").filter({ hasText: { busy: /already running/, limit: /row limit/, forbidden: /403/ }[state] }).waitFor();
        if (state === "busy") {
          // A busy exporter answers with Retry-After: both formats stay blocked for 5 seconds.
          const wait = page.locator("[data-export-wait]");
          await wait.waitFor();
          assert.ok(await page.getByRole("button", { name: "CSV", exact: true }).isDisabled());
          assert.ok(await page.getByRole("button", { name: "JSON", exact: true }).isDisabled());
          await wait.waitFor({ state: "hidden", timeout: 7000 });
        }
      }
      await page.getByLabel("Source", { exact: true }).selectOption("BOARD");
      await page.getByLabel("Action", { exact: true }).selectOption("BOARD_UPDATED");
      await page.getByLabel("Actor", { exact: true }).selectOption("sample-1");
      assert.equal(await page.locator("[data-event-id]").count(), 3);
      await page.locator("[data-event-id]").filter({ hasText: "Board updated" }).first().waitFor();
      await page.getByLabel("Preview workspace").selectOption("studio");
      await page.getByRole("alert").filter({ hasText: /403/ }).waitFor();
      assert.equal(await page.locator("[data-event-id]").count(), 0);
    });
  }
} finally { await browser.close(); }
process.exitCode = Number(failed);
