import { chromium } from "playwright-core";
import assert from "node:assert/strict";

const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  page.setDefaultTimeout(7500);
  const button = name => page.getByRole("button", {name, exact: typeof name === "string"});
  const first = page.locator("[data-first-board]");
  const atBoard = name => first.getByRole("heading", { name, exact: true, level: 1 }).waitFor();
  const list = () => page.locator('[data-onboarding="boards"]').waitFor();
  const choose = () => page.locator('[data-onboarding="workspaces"]').waitFor();

  async function create(title) {
    await button("Create board").click();
    const field = page.getByRole("textbox", { name: "Board name" });
    await field.fill(title);
    await field.press("Enter");
    await atBoard(title);
  }
  await page.goto("http://127.0.0.1:4180/#product/workspaces");
  await page.locator("[data-language]").first().click();
  await button(/^DevFlow/).click();
  await create("Alpha");
  const dialog = page.getByRole("dialog");
  async function add(title) {
    await first.locator('[data-first-create="0"]').click();
    await dialog.getByRole("textbox").first().fill(title);
    await dialog.getByRole("button", { name: "Create task" }).click();
    await check(title);
  }
  async function check(title) {
    await first.getByText(title, { exact: true }).waitFor();
    assert.equal(await first.locator("[data-task]").count(), 1);
  }
  await add("Only Alpha");
  await button("DevFlow").click();
  await create("Beta");
  await add("Only Beta");
  await page.goBack();
  await list();
  await page.goBack();
  await atBoard("Alpha");
  await check("Only Alpha");
  await first.locator("[data-open]").click();
  await dialog.getByRole("textbox").fill("Updated Alpha");
  await dialog.getByRole("button", { name: "Save changes" }).click();
  await check("Updated Alpha");
  await page.goForward();
  await list();
  await page.goForward();
  await atBoard("Beta");
  await check("Only Beta");

  await button("DevFlow").click();
  await button(/^Alpha/).click();
  await atBoard("Alpha");
  await check("Updated Alpha");
  await button("DevFlow").click();
  await button(/^Beta/).click();
  await atBoard("Beta");
  await check("Only Beta");
  await button("DevFlow").click();
  await button("Choose a workspace").click();
  await button(/^Studio/).click();
  await create("Gamma");
  await add("Only Gamma");

  await page.goBack();
  await list();
  await page.goBack();
  await choose();
  await page.goBack();
  await button(/^Alpha/).waitFor();
  await page.goBack();
  await atBoard("Beta");
  await check("Only Beta");
  await page.goForward();
  await list();
  await page.goForward();
  await choose();
  await page.goForward();
  await button(/^Design/).waitFor();
  await page.goForward();
  await atBoard("Gamma");
  await check("Only Gamma");

  await button("Studio").click();
  await button(/^Design/).click();
  await page.waitForURL("**/#product/studio/board");
  await page.goBack();
  await list();
  await page.goBack();
  await atBoard("Gamma");
  await check("Only Gamma");
  await page.goForward();
  await list();
  await page.goForward();
  await page.waitForURL("**/#product/studio/board");
  assert.equal(await first.count(), 0);
  console.log("PASS same workspace, different workspace and sample board Back/Forward");
} finally {
  await browser.close();
}
