import assert from "node:assert/strict";
import {
  atRoute, browserIssues, button, desktop, dialog, focusIs, insideDialog, mobile,
  productUrl, settle, withBrowser, withPage,
} from "./product-harness.mjs";

const action = (page, name) => page.locator(`[data-account-action="${name}"]`);
const scenario = (page, name) => page.locator(`[data-account-scenario="${name}"]`);
const field = (page, name) => page.locator(`[data-account-field="${name}"]`);
const receipt = (page, name) => page.locator(`[data-account-receipt="${name}"]`);
const session = (page, name) => page.locator(`[data-account-session="${name}"]`);
const confirm = (page) => page.locator("[data-account-confirm]");
const alert = (page, hasText) => dialog(page).getByRole("alert").filter({ hasText });
const setPassword = (page) => field(page, "password").fill("DemoFlow123");

async function authorize(page, method) {
  if (method === "password") await setPassword(page);
  await page.locator(`[data-account-reauth="${method}"]`).click();
}

async function noHorizontalOverflow(page) {
  await settle(page);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), "Page overflows");
  if (await dialog(page).isVisible()) {
    assert.ok(await dialog(page).evaluate(element => element.scrollWidth <= element.clientWidth + 1), "Dialog overflows");
  }
}

async function start(page) {
  await page.goto(productUrl("account"));
  await page.locator("[data-account]").waitFor();
  if (await page.locator("html").getAttribute("lang") !== "en") {
    await button(page, "Đổi sang tiếng Anh").click();
  }
  await page.getByRole("heading", { name: "Account settings", exact: true }).waitFor();
}

async function showScenarios(page) {
  if (!(await scenario(page, "owner").isVisible())) await page.getByText("Demo scenarios", { exact: true }).click();
}

async function assertNoFixtureValuesPersisted(page) {
  const browserState = await page.evaluate(() => JSON.stringify({
    url: location.href, history: history.state, cookies: document.cookie,
    session: Object.entries(sessionStorage), local: Object.entries(localStorage),
  }));
  assert.doesNotMatch(browserState, /alex@example\.test|DemoFlow123|123456|DF-DEMO-|EXAMPLE_TOKEN_NOT_VALID|example\.invalid|Work laptop test/);
}

async function verifyGitHub(page) {
  const link = action(page, "link-github");
  await link.click();
  await field(page, "password").waitFor();
  await insideDialog(page, "Tab", 5);
  await insideDialog(page, "Shift+Tab", 5);
  await page.keyboard.press("Escape");
  await dialog(page).waitFor({ state: "hidden" });
  await focusIs(link);

  await link.click();
  await field(page, "password").fill("wrong-demo-value");
  await confirm(page).click();
  await alert(page, "Incorrect sample password").waitFor();
  await focusIs(field(page, "password"));
  await authorize(page, "password");
  await confirm(page).click();
  const unlink = action(page, "unlink-github");
  await unlink.waitFor();

  await unlink.click();
  await authorize(page, "password");
  await confirm(page).click();
  await link.waitFor();

  await showScenarios(page);
  await scenario(page, "github-only").check();
  await unlink.click();
  await dialog(page).getByText(/only sign-in method/).waitFor();
  assert.equal(await confirm(page).count(), 0);
  await page.keyboard.press("Escape");
  await focusIs(unlink);
}

async function verifyMfa(page, method) {
  await scenario(page, "github-only").setChecked(method === "github");
  await action(page, "enable-mfa").click();
  await authorize(page, method);
  await field(page, "otp").fill("000000");
  await confirm(page).click();
  await alert(page, "The authenticator code is incorrect").waitFor();
  await field(page, "otp").fill("123456");
  await confirm(page).click();
  await receipt(page, "codes").waitFor();
  assert.equal(await receipt(page, "codes").getByRole("listitem").count(), 6);
  const oldCodes = await receipt(page, "codes").getByRole("listitem").allTextContents();
  await button(page, "Done").click();
  await receipt(page, "codes").waitFor({ state: "hidden" });
  assert.ok(!(await page.locator("body").textContent()).includes(oldCodes[0]));

  await action(page, "replace-codes").click();
  await field(page, "otp").fill("123456");
  await confirm(page).click();
  await receipt(page, "codes").waitFor();
  const newCodes = await receipt(page, "codes").getByRole("listitem").allTextContents();
  assert.equal(newCodes.length, oldCodes.length);
  assert.ok(newCodes.every(code => !oldCodes.includes(code)));
  await page.keyboard.press("Escape");
  await receipt(page, "codes").waitFor({ state: "hidden" });
  assert.ok(!(await page.locator("body").textContent()).includes(newCodes[0]));
}

async function verifyTokens(page) {
  await page.context().grantPermissions(["clipboard-read", "clipboard-write"], { origin: "http://127.0.0.1:4180" });
  await action(page, "create-token").click();
  await confirm(page).click();
  await alert(page, "Enter a token name").waitFor();
  await field(page, "token-name").fill(" Work laptop test ");
  await field(page, "token-expiry").selectOption("90");
  await confirm(page).click();
  await receipt(page, "token").waitFor();
  await noHorizontalOverflow(page);
  await button(page, "Copy sample token").click();
  await receipt(page, "token").getByRole("status").filter({ hasText: "Copied" }).waitFor();
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), "EXAMPLE_TOKEN_NOT_VALID");
  await button(page, "Copy MCP snippet").click();
  await page.waitForFunction(async () => (await navigator.clipboard.readText()).includes("example.invalid"));
  const snippet = JSON.parse(await page.evaluate(() => navigator.clipboard.readText()));
  assert.equal(snippet.mcpServers.devflow.headers.Authorization, "Bearer EXAMPLE_TOKEN_NOT_VALID");
  await button(page, "Done").click();
  await receipt(page, "token").waitFor({ state: "hidden" });
  assert.ok(!(await page.locator("body").textContent()).includes("EXAMPLE_TOKEN_NOT_VALID"));

  const row = page.locator("[data-account-token]").filter({ hasText: "Work laptop test" });
  await row.getByText("Expires in 90 days").waitFor();
  const revoke = button(row, "Revoke Work laptop test token");
  await revoke.click();
  await button(page, "Cancel").click();
  await focusIs(revoke);
  await scenario(page, "request-error").check();
  await revoke.click();
  await confirm(page).click();
  await alert(page, "The sample request failed").waitFor();
  assert.ok(await row.isVisible());
  await confirm(page).click();
  await row.waitFor({ state: "hidden" });
}

async function verifySessions(page) {
  const load = action(page, "load-sessions");
  assert.equal(await load.getAttribute("data-account-cursor"), "older");
  await scenario(page, "request-error").check();
  await load.click();
  await page.getByRole("alert").filter({ hasText: "Couldn’t load sample sessions" }).waitFor();
  await load.click();
  await session(page, "safari").waitFor();
  await load.waitFor({ state: "hidden" });
  await action(session(page, "firefox"), "revoke-session").click();
  await confirm(page).click();
  await session(page, "firefox").waitFor({ state: "hidden" });
  await action(session(page, "current"), "revoke-session").click();
  await confirm(page).click();
  await atRoute(page, "login");
  await page.locator('[data-auth-route="login"]').waitFor();
  await assertNoFixtureValuesPersisted(page);
}

async function verifyDeletion(page, method) {
  await showScenarios(page);
  await scenario(page, "github-only").setChecked(method === "github");
  await action(page, "delete-account").click();
  await authorize(page, method);
  await page.locator("[data-account-owner-warning]").waitFor();
  assert.equal(await confirm(page).isEnabled(), false);
  await button(page, "Cancel").click();
  await focusIs(action(page, "delete-account"));

  await scenario(page, "owner").uncheck();
  await action(page, "delete-account").click();
  await authorize(page, method);
  await confirm(page).click();
  await atRoute(page, "login");
  await page.locator('[data-auth-route="login"]').waitFor();
  await assertNoFixtureValuesPersisted(page);
}

await withBrowser(async (browser) => {
  for (const viewport of [desktop, mobile]) {
    const method = viewport === desktop ? "password" : "github";
    const options = { viewport, hasTouch: viewport === mobile, isMobile: viewport === mobile };
    const result = {};
    await withPage(browser, result, options, async (page) => {
      await start(page);
      await page.getByText("alex@example.test", { exact: true }).first().waitFor();
      await noHorizontalOverflow(page);
      if (viewport === mobile) await button(page, "Dark theme").click();
      await verifyGitHub(page);
      await verifyMfa(page, method);
      await verifyTokens(page);
      await assertNoFixtureValuesPersisted(page);
      await verifySessions(page);
    });
    assert.deepEqual(browserIssues(result.browser), [], JSON.stringify(result.browser));

    const deletion = {};
    await withPage(browser, deletion, options, async (page) => {
      await start(page);
      await action(page, "notifications").click();
      await atRoute(page, "settings");
      await page.goBack();
      await page.locator("[data-account]").waitFor();
      await verifyDeletion(page, method);
    });
    assert.deepEqual(browserIssues(deletion.browser), [], JSON.stringify(deletion.browser));
    console.log(`${viewport.width}px: J11–15 passed (${method} MFA and deletion reauthentication)`);
  }
});
