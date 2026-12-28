import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";

const browser = await chromium.launch();
const base = process.env.GALLERY_URL ?? "http://127.0.0.1:4183/";
const report = { base, version: browser.version(), passed: [], errors: [] };
const pass = (name) => {
  report.passed.push(name);
  console.log("✓", name);
};
const page = await browser.newPage({
  viewport: { width: 1440, height: 900 },
  timezoneId: "America/Los_Angeles",
});
page.setDefaultTimeout(4000);
page.on("pageerror", (e) => report.errors.push(e.message));
page.on("console", (m) => {
  if (["warning", "error"].includes(m.type())) report.errors.push(m.text().slice(0, 400));
});
page.on("request", (req) => {
  if (/^https?:/.test(req.url()) && !req.url().startsWith(base)) report.errors.push("External request");
});
const btn = (name, scope = page) => scope.getByRole("button", { name, exact: typeof name === "string" });
const click = async (name) => btn(name).first().click();
const key = (name) => page.keyboard.press(name);
const route = async (id) => {
  await page.evaluate((id) => (location.hash = id), id);
  await page.waitForURL(base + "#" + id);
  await page.waitForTimeout(160);
};
const see = async (text) =>
  page
    .getByText(text, { exact: typeof text === "string" })
    .first()
    .waitFor();
try {
  await page.goto(base + "#board");
  await page.locator("[data-task=T-201]").waitFor();
  await key("?");
  await page.locator("dialog[open]").waitFor();
  await key("Escape");
  await key("/");
  await page.locator("input[type=search]:focus").waitFor();
  await page.keyboard.type("n");
  assert.equal(await page.locator("dialog[open]").count(), 0);
  await page.keyboard.press("Backspace");
  await key("Tab");
  await page.evaluate(() =>
    window.dispatchEvent(new KeyboardEvent("keydown", { key: "n", isComposing: true })),
  );
  assert.equal(await page.locator("dialog[open]").count(), 0);
  await key("n");
  await page.locator("dialog[open] input").fill("QA sprint");
  await key("Enter");
  await see("QA sprint");
  await click("Đặt lại");
  await page.locator("[data-task=T-201]").waitFor();
  assert.equal(await page.getByText("QA sprint").count(), 0);
  await key("Control+k");
  await page.locator('[role="dialog"]').waitFor();
  assert.equal(await page.locator('[role="dialog"]').count(), 1);
  await key("Escape");
  await page.locator('[role="dialog"]').waitFor({ state: "detached" });
  pass("Shortcuts, IME, reset, Spotlight");
  const card = page.locator('[data-task="T-201"]');
  await card.locator("select").selectOption("progress");
  await page.locator('[data-column=progress] [data-task="T-201"]').waitFor();
  await card.locator("button").last().click();
  await click(/Hạn chót/);
  await page.locator("[role=dialog]").getByText("22", { exact: true }).first().click();
  await btn(/Hạn chót.*22/).waitFor();
  const reaction = page.locator("main button[aria-pressed]").first();
  await reaction.click();
  assert.equal(await reaction.getAttribute("aria-pressed"), "true");
  await click("EN · Đổi sang tiếng Anh");
  await click("Toggle theme");
  await route("backlog");
  await page.locator("main input").first().fill("T-201");
  const row = page.getByRole("row").filter({ hasText: "T-201" });
  await row.waitFor();
  assert.match(await row.innerText(), /In progress/);
  assert.match(await row.innerText(), /22/);
  await route("calendar");
  await click(/22 Dec 2026.*due/);
  await see(/Resync the board/);
  await route("detail");
  await btn(/Due date.*22/).waitFor();
  assert.equal(await reaction.getAttribute("aria-pressed"), "true");
  pass("T-201 board → detail → Dec 22 → table → calendar, reaction, VI/EN, dark theme");
  await click(/CI #882/);
  await click("Simulate error");
  await see(/Analysis timed out/);
  await click("Retry");
  await see(/Medium confidence/);
  await click("Unified diff");
  await click("Split diff");
  const choices = page.locator("main input[type=checkbox]");
  await choices.nth(2).check();
  await click("Skip");
  await choices.nth(0).check();
  await choices.nth(1).check();
  await click("Add to checklist (2)");
  await click("View notifications");
  await btn(/T-201.*Added to checklist/).click();
  await btn(/Due date.*22/).waitFor();
  await see("AI checklist");
  assert.equal(await page.getByRole("checkbox").count(), 2);
  await route("triage");
  await see("Checklist · 2/3");
  pass("CI → error → retry → diff → skip/accept → notice → task → persisted checklist");
  await route("settings");
  await page.locator("[data-webhook-sim-503]").click();
  await page.locator("[data-webhook-error]").getByText(/HTTP 503/).waitFor();
  await page.locator("[data-webhook-retry]").click();
  await page.getByText(/HTTP 200/).first().waitFor();
  await page.getByLabel("View as member").check();
  await page.locator("[data-webhook-readonly]").waitFor();
  assert.equal(await page.locator("[data-webhook-test]").count(), 0);
  assert.equal(await page.locator("[data-webhook-add]").count(), 0);
  pass("Local integration, failure/retry and read-only role");
  await route("notifications");
  await click(/Open archived link T-208/);
  await click("Resync");
  await see("Synced");
  await page.getByRole("alert").filter({hasText:/This linked snapshot/}).waitFor();
  await page.reload();
  await btn(/CI #882 failed/).first().waitFor();
  pass("Direct #notifications and resync");
  await route("compare/board");
  await page.locator("[data-task='T-201'] select").first().selectOption("progress");
  assert.equal(await page.locator("[data-column=backlog] [data-task='T-201']").count(), 1);
  await click("Reset");
  await page.waitForTimeout(150);
  assert.equal(await page.locator("[data-column=backlog] [data-task='T-201']").count(), 2);
  pass("Comparison isolation & reset");
  await route("board");
  await page.locator("[data-task=T-201]").waitFor();
  for (const [digit, selector] of [
    ["2", "table"],
    ["3", "main select:has(option[value='T-201'])"],
    ["4", "[aria-current=date]"],
    ["1", "[data-task]"],
  ]) {
    await key(digit);
    await page.locator(selector).first().waitFor();
  }
  pass("Board views 1–4");
  assert.deepEqual(report.errors, []);
} catch (error) {
  console.error((await page.locator("main").innerText()).slice(0, 580), report.errors.slice(0, 2));
  throw error;
} finally {
  await browser.close();
  await writeFile("evidence/flow.json", JSON.stringify(report, null, 2));
}
