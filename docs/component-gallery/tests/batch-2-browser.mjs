import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { atRoute, demo, focusIs, go, openProduct, productUrl, setAppearance, settle } from "./product-harness.mjs";

const browser = await chromium.launch();
const test = process.argv[2];
const dimensions = [{ width: 1440, height: 900 }, { width: 390, height: 844 }];
const failures = [];
const group = (name, run) => ({ name, run });

const checks = [
  group("011", async page => {
    await openProduct(page, "settings");
    await setAppearance(page, { lang: "en", theme: "light" });
    await page.locator('[data-section="repos"]').click();
    await page.getByRole("button", { name: "Connect repository" }).click();
    await page.getByRole("button", { name: "Confirm connection" }).waitFor();
    await demo(page, "role");
    await page.getByRole("button", { name: "Confirm connection" }).waitFor({ state: "hidden" });
    assert.equal(await page.getByTestId("b6-repo-connections").count(), 0);
    assert.equal(await page.getByText("devflow/web", { exact: true }).count(), 0);
    await page.locator('[data-section="channels"]').click();
    await page.locator("[data-webhook-readonly]").waitFor();
    assert.equal(await page.locator("[data-webhook-panel]").count(), 0);
    assert.equal(await page.locator("[data-webhook-add]").count(), 0);
    assert.equal(await page.getByText("#devflow-ci", { exact: true }).count(), 0);
    await page.locator('[data-section="preferences"]').click();
    await page.getByRole("button", { name: "Save changes" }).waitFor();
    await demo(page, "role-admin");
    await page.locator('[data-section="repos"]').click();
    await page.getByRole("button", { name: "Connect repository" }).click();
    await page.getByTestId("b6-repo-name-input").fill("devflow/mobile");
    await page.getByRole("button", { name: "Confirm connection" }).click();
    await page.getByTestId("b6-secret-dismiss").click();
    await page.getByText("devflow/mobile", { exact: true }).waitFor();
  }),
  group("012", async page => {
    await openProduct(page, "settings");
    await setAppearance(page, { lang: "en", theme: "light" });
    await page.locator('[data-section="members"]').click();
    const root = page.locator("[data-view=members]");
    await root.getByRole("button", { name: "Next page" }).click();
    await root.getByText("Sample Member 4", { exact: true }).waitFor();
    await root.getByRole("searchbox").fill("Sample Member 2");
    const row = root.getByRole("listitem").filter({ hasText: "Sample Member 2" });
    await row.getByText("Sample Member 2", { exact: true }).waitFor();
    await root.getByRole("button", { name: "Invite member" }).click();
    await root.getByRole("textbox", { name: "Email" }).fill("new@example.test");
    await root.getByLabel("Invitation role").selectOption("ADMIN");
    await root.getByRole("button", { name: "Send invite" }).click();
    const invited = root.getByText("new@example.test", { exact: true });
    await invited.waitFor();
    assert.match(await root.getByText("expired@example.test", { exact: true }).locator("..").textContent(), /Expired/);
    await root.getByRole("button", { name: "Invite member" }).click();
    await root.getByRole("textbox", { name: "Email" }).fill("new@example.test");
    await root.getByRole("button", { name: "Send invite" }).click();
    await root.getByRole("alert").filter({ hasText: /pending invitation or membership/ }).waitFor();
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "Invitation error overflows");
    await invited.locator("../..").getByRole("button", { name: "Revoke" }).click();
    await root.getByRole("button", { name: "Confirm" }).click();
    assert.match(await invited.locator("..").textContent(), /Revoked/);
    await row.getByRole("button", { name: "Change role" }).click();
    await root.getByRole("button", { name: "Confirm" }).click();
    await row.getByText("Admin", { exact: true }).waitFor();
    await root.getByRole("searchbox").fill("Sample Member 3");
    await root.getByRole("button", { name: "Remove member" }).click();
    await root.getByRole("button", { name: "Confirm" }).click();
    await root.getByText("No members found.").waitFor();
    await root.getByRole("searchbox").fill("Sample Member 2");
    await row.getByRole("button", { name: "Transfer ownership" }).click();
    await root.getByRole("button", { name: "Cancel" }).click();
    await row.getByRole("button", { name: "Transfer ownership" }).click();
    await root.getByRole("button", { name: "Confirm" }).click();
    await row.getByText("Owner", { exact: true }).waitFor();
    await root.getByRole("button", { name: "Invite member" }).click();
    assert.deepEqual(await root.getByLabel("Invitation role").locator("option").allTextContents(), ["Member"]);
  }),
  group("015", async page => {
    await openProduct(page, "board");
    await setAppearance(page, { lang: "en", theme: "light" });
    const filter = page.locator("main").getByRole("searchbox");
    await filter.fill("201");
    const search = page.locator("[data-command-trigger]:visible");
    // Focus can scroll the sticky trigger into view. Establish the baseline afterwards.
    await search.focus();
    await page.evaluate(() => window.scrollTo({ top: document.documentElement.scrollHeight, behavior: "instant" }));
    await settle(page);
    const scroll = await page.evaluate(() => window.scrollY);
    await page.keyboard.press("Control+k");
    const command = page.getByRole("dialog");
    const query = command.locator("input");
    const picker = command.getByRole("combobox", { name: "Workspace", exact: true });
    await query.fill("T-301");
    await picker.selectOption("studio");
    await command.getByText("No matching results.").waitFor();
    assert.equal(await command.getByRole("option", { name: /T-301/ }).count(), 0);
    await picker.selectOption("devflow");
    await command.getByRole("option", { name: /T-301.*Mobile/ }).click();
    await page.waitForURL("**/#product/boards/mobile?task=T-301&workspace=devflow");
    await page.getByRole("dialog").getByText("T-301", { exact: true }).first().waitFor();
    await page.goBack();
    await atRoute(page, "board");
    assert.equal(await filter.inputValue(), "201");
    await focusIs(search);
    assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - scroll) < 3);
    await page.goto(productUrl("boards/platform?task=00000000-0000-4000-8000-000000000201&workspace=devflow"));
    await page.getByRole("dialog").getByText("T-201", { exact: true }).first().waitFor();
    await page.goto(productUrl("boards/platform?task=T-201&workspace=studio"));
    await page.getByText(/Link no longer available/).waitFor();
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    await page.goto(productUrl("boards/platform?task=T-999&workspace=devflow"));
    await page.getByText(/Link no longer available/).waitFor();
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    await demo(page, "archive-search-task");
    await page.evaluate(() => { location.hash = "#product/boards/mobile?task=T-301&workspace=devflow"; });
    await page.getByText("Archived link", { exact: true }).waitFor();
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    await page.evaluate(() => { location.hash = "#product/board"; });
    await atRoute(page, "board");
    await demo(page, "revoke-access");
    await atRoute(page, "workspaces");
    await page.evaluate(() => { location.hash = "#product/boards/platform?task=T-201&workspace=devflow"; });
    await atRoute(page, "workspaces");
    await page.getByRole("heading", { name: /Choose a workspace/i }).waitFor();
    await page.getByRole("dialog").waitFor({ state: "hidden" });
    await page.evaluate(() => { location.hash = "#product/boards?workspace=studio"; });
    await atRoute(page, "boards?workspace=studio");
    await page.getByRole("button", { name: /^Design$/ }).waitFor();
    assert.equal(await page.getByRole("button", { name: /^Platform$/ }).count(), 0);
  }),
  group("016", async page => {
    await openProduct(page, "board");
    await setAppearance(page, { lang: "en", theme: "dark" });
    await page.keyboard.press("3");
    await atRoute(page, "timeline");
    await page.getByRole("heading", { name: "Timeline", exact: true }).first().waitFor();
    await page.keyboard.press("4");
    await atRoute(page, "calendar");
    await page.locator('[data-product-page="calendar"]:visible').getByRole("heading", { name: "Planning" }).waitFor();
    if (await page.locator("[data-mobile-nav]").isVisible()) await page.locator("[data-mobile-nav]").click();
    await go(page, "sprint");
    await page.locator("[data-sprint]:visible").waitFor();
    if (await page.locator("[data-mobile-nav]").isVisible()) await page.locator("[data-mobile-nav]").click();
    await go(page, "board");
    await page.getByRole("dialog", { name: "Navigation menu" }).waitFor({ state: "hidden" });
    await page.keyboard.press("?");
    await page.getByRole("dialog").getByText(/Kanban.*Timeline.*Calendar/).waitFor();
    await page.keyboard.press("Escape");
    const filter = page.locator("main").getByRole("searchbox");
    await filter.press("n");
    await filter.press("/");
    await focusIs(filter);
    assert.equal(await page.getByRole("dialog").count(), 0);
    await filter.blur();
    for (const key of ["n", "/"]) {
      await page.evaluate(key => document.body.dispatchEvent(new KeyboardEvent("keydown", { key, isComposing: true, bubbles: true })), key);
    }
    assert.equal(await page.getByRole("dialog").count(), 0);
    await page.reload();
    await page.locator("[data-bell]:visible").waitFor();
    assert.equal(await page.locator("html").getAttribute("lang"), "en");
    assert.match(await page.locator("html").getAttribute("class"), /dark/);
  }),
];

try {
  for (const { name, run } of checks.filter(item => !test || item.name === test)) {
    for (const viewport of dimensions) {
      const context = await browser.newContext({ viewport, hasTouch: viewport.width < 500 });
      const page = await context.newPage();
      const issues = [];
      page.setDefaultTimeout(4800);
      page.on("pageerror", error => issues.push(error.message));
      page.on("console", entry => { if (entry.type() === "error") issues.push(entry.text()); });
      await context.route("**/*", route => {
        if (new URL(route.request().url()).origin === "http://127.0.0.1:4180") return route.continue();
        issues.push("Non-local request: " + new URL(route.request().url()).origin);
        return route.abort();
      });
      try {
        await run(page);
        await settle(page);
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), "Document overflows");
        assert.deepEqual(issues, []);
        console.log(name, viewport, "PASS");
      } catch (error) {
        failures.push(name);
        console.log(name, viewport, "FAIL", error.message);
      } finally {
        await context.close();
      }
    }
  }
} finally {
  await browser.close();
}
process.exitCode = Number(failures.length > 0);
