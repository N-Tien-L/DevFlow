import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { browserIssues, demo, desktop, mobile, productUrl, withPage } from "./product-harness.mjs";

const onboarding = (page, route) => page.locator(`[data-onboarding="${route}"]`);
const button = (root, name) => root.getByRole("button", { name, exact: typeof name === "string" });

async function at(page, route) {
  await page.waitForURL(productUrl(route));
  await onboarding(page, route).waitFor();
  return onboarding(page, route);
}

async function english(page) {
  await page.locator("[data-identity] main h1").waitFor();
  const switcher = button(page, "Đổi sang tiếng Anh");
  if (await switcher.isVisible()) await switcher.click();
  await page.waitForFunction(() => document.documentElement.lang === "en");
}

async function scenario(screen, value) {
  const select = screen.locator("[data-onboarding-scenario]");
  if (!(await select.isVisible())) await screen.getByText("Demo scenarios", { exact: true }).click();
  await select.selectOption(value);
}

async function noOverflow(page) {
  await page.evaluate(() => document.fonts.ready);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), "Horizontal page overflow");
}

async function boards(page, space) {
  const picker = await at(page, "workspaces");
  await button(picker, new RegExp(space)).click();
  return at(page, "boards");
}

async function firstBoard(page, title, columns) {
  await page.waitForURL(productUrl("first-board"));
  const screen = page.locator("[data-first-board]");
  await screen.getByRole("heading", { name: title, exact: true }).waitFor();
  const headers = await screen.getByRole("heading", { level: 2 }).allTextContents();
  assert.deepEqual(headers.map((header) => header.replace(/\s+\d+$/, "")), columns);
  await noOverflow(page);
  return screen;
}

async function workspaceJourney(page) {
  await page.goto(productUrl("workspaces"));
  const picker = await at(page, "workspaces");
  await english(page);
  const search = picker.getByRole("searchbox", { name: "Search workspaces" });
  await search.fill("absent");
  await picker.getByRole("status").filter({ hasText: "No matching workspaces" }).waitFor();
  await search.fill("studio");
  await search.press("Tab");
  assert.equal(await button(picker, /Studio/).evaluate((node) => document.activeElement === node), true);
  await page.keyboard.press("Enter");
  const studio = await at(page, "boards");
  await button(studio, /^Design$/).waitFor();
  assert.equal(await button(studio, /^Platform$/).count(), 0);
  await button(studio, "Choose a workspace").click();
  await scenario(picker, "empty");
  await picker.getByRole("status").filter({ hasText: "You don’t have any workspaces yet" }).waitFor();
  await scenario(picker, "rate");
  assert.equal(await button(picker, "Retry").isDisabled(), true);
  await button(picker, "Retry").click();
  await button(picker, /DevFlow/).waitFor();
  await scenario(picker, "server");
  await picker.getByRole("alert").filter({ hasText: "temporarily unavailable" }).waitFor();
  await button(picker, "Retry").click();

  await button(picker, "Create workspace").click();
  const creation = await at(page, "workspaces/new");
  const name = creation.getByRole("textbox", { name: "Workspace name" });
  await button(creation, "Create workspace").click();
  await creation.getByRole("alert").filter({ hasText: "Enter a workspace name" }).waitFor();
  await name.fill(" devflow ");
  await name.press("Enter");
  await creation.getByRole("alert").filter({ hasText: "already exists" }).waitFor();
  assert.equal(await name.inputValue(), " devflow ");
  await name.fill(" Release Team ");
  await scenario(creation, "server");
  await name.press("Enter");
  await creation.getByRole("alert").filter({ hasText: "temporarily unavailable" }).waitFor();
  assert.equal(await name.inputValue(), " Release Team ");
  await button(creation, "Retry").click();

  const list = await at(page, "boards");
  await list.getByRole("heading", { name: "No boards yet" }).waitFor();
  await noOverflow(page);
  await button(list, "Create first board").click();
  const boardName = list.getByRole("textbox", { name: "Board name" });
  await boardName.fill("Launch plan");
  const description = list.getByRole("textbox", { name: "Description (optional)" });
  await description.fill("x".repeat(10_001));
  await boardName.press("Enter");
  assert.ok(await description.evaluate(el => el === document.activeElement));
  assert.equal(await description.getAttribute("aria-invalid"), "true");
  await list.getByRole("alert").filter({ hasText: "10000" }).waitFor();
  await description.fill("Release checklist");
  assert.equal(await description.getAttribute("aria-invalid"), "false");
  await scenario(list, "rate");
  await boardName.press("Enter");
  assert.equal(await button(list, "Retry").isDisabled(), true);
  assert.equal(await boardName.inputValue(), "Launch plan");
  await button(list, "Retry").click();
  const kanbanColumns = ["To do", "In progress", "In review", "Done"];
  const board = await firstBoard(page, "Launch plan", kanbanColumns);
  await board.getByText("Release checklist").waitFor();
  assert.ok(await board.locator("h1").evaluate(el => el === document.activeElement));
  assert.equal(await board.getByText(/Drag the grip/).count(), 0);
  assert.equal(await board.locator("[data-task]").count(), 0, "New board must not reuse sample tasks");
  assert.equal(await board.locator("[data-task^='T-2']").count(), 0, "Sample task ids leaked into the new board");
  await board.locator("[data-first-create='0']").click();
  await page.getByRole("dialog").getByRole("textbox").fill("Prepare release");
  await page.getByRole("dialog").getByRole("button", { name: "Create task", exact: true }).click();
  const launchCard = board.locator('[data-task="T-1"]');
  await launchCard.getByRole("heading", { name: "Prepare release", exact: true }).waitFor();
  await launchCard.getByRole("button", { name: "Drag card T-1 · Prepare release", exact: true }).waitFor();
  const move = launchCard.getByRole("combobox");
  assert.equal(await move.getAttribute("aria-label"), "Move card T-1 · Prepare release");
  await move.selectOption("1");
  assert.equal(await move.inputValue(), "1");
  assert.equal(await move.locator("option:checked").textContent(), "In progress");
  await board.locator('[data-column="In progress"] [data-task="T-1"]').waitFor();
  const longTitle = "é".repeat(255);
  await launchCard.locator("[data-open]").click();
  const detailDialog = page.getByRole("dialog");
  await detailDialog.getByRole("textbox").fill(longTitle);
  await detailDialog.getByRole("button", { name: "Save changes", exact: true }).click();
  await board.getByRole("heading", { name: longTitle, exact: true }).waitFor();
  assert.equal(Array.from(await board.getByRole("heading", { name: longTitle, exact: true }).textContent()).length, 255);
  await launchCard.locator("button").first().focus();
  await page.keyboard.press("Space");
  await page.keyboard.press("ArrowLeft");
  await page.keyboard.press("Space");
  await board.locator('[data-column="To do"] [data-task="T-1"]').waitFor();
  assert.equal(await move.inputValue(), "0");
  assert.equal(await move.locator("option:checked").textContent(), "To do");

  await button(board, "Release Team").click();
  await button(list, "Create board").click();
  await boardName.fill(" LAUNCH PLAN ");
  await boardName.press("Enter");
  await list.getByRole("alert").filter({ hasText: "already exists in this workspace" }).waitFor();
  assert.equal(await boardName.inputValue(), " LAUNCH PLAN ");
  await boardName.fill("Slow seed");
  await scenario(list, "partial");
  await button(list, "Create board").click();
  await list.getByRole("alert").filter({ hasText: "2 of 4 columns" }).waitFor();
  await button(list, "Open created board").click();
  const partial = await firstBoard(page, "Slow seed", kanbanColumns.slice(0, 2));
  assert.equal(await partial.locator("[data-task]").count(), 0, "Partial board must start empty");
  await partial.locator("[data-first-create='0']").click();
  await page.getByRole("dialog").getByRole("textbox").fill("Partial task");
  await page.getByRole("dialog").getByRole("button", { name: "Create task", exact: true }).click();
  await partial.locator('[data-task="T-1"]').getByRole("heading", { name: "Partial task", exact: true }).waitFor();
  await button(partial, "Release Team").click();

  await button(list, "Create board").click();
  await boardName.fill("Scratch");
  await list.getByRole("radio", { name: /Empty board/ }).check();
  await button(list, "Create board").click();
  const blank = await firstBoard(page, "Scratch", []);
  await blank.getByText("Add your first column to start creating tasks.").waitFor();
  assert.equal(await blank.locator("[data-task]").count(), 0, "Empty board must not show sample tasks");
  assert.equal(await blank.getByRole("region", { name: "Task board" }).count(), 0);
  await button(blank, "Add column").click();
  await page.getByRole("dialog").getByRole("textbox").fill("Backlog");
  await page.getByRole("dialog").getByRole("button", { name: "Add column", exact: true }).click();
  await firstBoard(page, "Scratch", ["Backlog"]);
  await blank.locator("[data-first-create='0']").click();
  await page.getByRole("dialog").getByRole("textbox").fill("Scratch task");
  await page.getByRole("dialog").getByRole("button", { name: "Create task", exact: true }).click();
  await blank.locator('[data-task="T-1"]').getByRole("heading", { name: "Scratch task", exact: true }).waitFor();
  await button(blank, "Release Team").click();

  await button(list, "Choose a workspace").click();
  const other = await boards(page, "Studio");
  assert.equal(await button(other, /Launch plan|Slow seed|Scratch/).count(), 0);
  await button(other, "Choose a workspace").click();
  const reopened = await boards(page, "Release Team");
  await button(reopened, /Launch plan/).click();
  const restored = await firstBoard(page, "Launch plan", kanbanColumns);
  await restored.locator('[data-column="To do"] [data-task="T-1"]').getByRole("heading", { name: longTitle, exact: true }).waitFor();
  assert.equal(await restored.locator("[data-task]").count(), 1);
  await button(restored, "Release Team").click();
  await button(reopened, /Slow seed/).click();
  const restoredPartial = await firstBoard(page, "Slow seed", kanbanColumns.slice(0, 2));
  await restoredPartial.locator('[data-task="T-1"]').getByRole("heading", { name: "Partial task", exact: true }).waitFor();
  assert.equal(await restoredPartial.locator("[data-task]").count(), 1);
  await button(restoredPartial, "Release Team").click();
  await button(reopened, /Scratch/).click();
  const restoredBlank = await firstBoard(page, "Scratch", ["Backlog"]);
  await restoredBlank.locator('[data-task="T-1"]').getByRole("heading", { name: "Scratch task", exact: true }).waitFor();
  assert.equal(await restoredBlank.locator("[data-task]").count(), 1);
}

async function invitationFailures(page) {
  const marker = "fixture-invite-placeholder";
  await page.goto(productUrl(`invitations/accept?token=${marker}`));
  const screen = await at(page, "invitations/accept");
  await english(page);
  assert.equal(await page.evaluate((value) => {
    const browserStorage = Object.values(localStorage).join(" ") + Object.values(sessionStorage).join(" ");
    return [location.href, document.body.innerText, browserStorage].some((text) => text.includes(value));
  }, marker), false, "Invitation placeholder was exposed");
  for (const [state, title] of [
    ["wrong", "This invitation is for a different account"],
    ["expired", "This invitation has expired"],
    ["revoked", "This invitation was revoked"],
  ]) {
    await scenario(screen, state);
    await button(screen, "Join workspace").click();
    await screen.getByRole("heading", { name: title }).waitFor();
    assert.equal(await button(screen, "Open workspace").count(), 0);
  }

  await scenario(screen, "server");
  await button(screen, "Join workspace").click();
  await screen.getByRole("alert").filter({ hasText: "temporarily unavailable" }).waitFor();
  await button(screen, "Retry").dblclick();
  await screen.getByRole("heading", { name: "You joined the workspace" }).waitFor();
  await button(screen, "All workspaces").click();
  const picker = await at(page, "workspaces");
  assert.equal(await button(picker, /Design Systems/).count(), 1);
  await page.goBack();
  await at(page, "invitations/accept");
  await button(screen, "Join workspace").click();
  await screen.getByRole("heading", { name: "You’re already a member" }).waitFor();
  await button(screen, "Open workspace").click();
  await at(page, "boards");
  await page.getByRole("heading", { name: "No boards yet" }).waitFor();
  await noOverflow(page);
}

async function guestInvitation(page) {
  await page.goto(productUrl("dashboard"));
  await demo(page, "invite");
  const screen = await at(page, "invitations/accept");
  await english(page);
  assert.equal(await button(screen, "Join workspace").count(), 0);
  await button(screen, "Sign in to accept").tap();
  await page.waitForURL(productUrl("login"));
  assert.equal(await page.locator("[data-identity=login] main").evaluate((node) => node.classList.contains("max-w-6xl")), true);
  assert.equal(await page.locator("[data-identity=login] main").evaluate((node) => node.classList.contains("max-w-[31rem]")), false);
  await page.locator("[data-auth-demo-fill]").tap();
  await page.locator("[data-auth-challenge]").check();
  await page.locator("[data-auth-submit]").tap();
  await at(page, "invitations/accept");
  await button(screen, "Join workspace").tap();
  await screen.getByRole("heading", { name: "You joined the workspace" }).waitFor();
  await button(screen, "Open workspace").tap();
  await at(page, "boards");
  await noOverflow(page);
}

const browser = await chromium.launch();
try {
  for (const [name, options, journey] of [
    ["desktop workspace creation and scope isolation", { viewport: desktop }, workspaceJourney],
    ["360px invitation failures and replay", { viewport: { width: 360, height: 800 }, isMobile: true, hasTouch: true }, invitationFailures],
    ["390px guest invitation and return after sign in", { viewport: mobile, isMobile: true, hasTouch: true }, guestInvitation],
  ]) {
    const result = {};
    await withPage(browser, result, options, journey);
    assert.deepEqual(browserIssues(result.browser), [], `Unexpected browser activity in ${name}`);
    console.log(`PASS ${name}`);
  }
} finally {
  await browser.close();
}
