import assert from "node:assert/strict";
import { atRoute, browserIssues, button, card, demo, desktop, mobile, productUrl, setAppearance,
  settle, withBrowser, withPage } from "./product-harness.mjs";

const submit = p => p.locator("[data-auth-submit]").click();
const field = (p, key) => p.locator(`[data-auth-field="${key}"]`);
const authorize = async p => {
  await p.locator("[data-auth-challenge]").check();
  await submit(p);
};
async function login(p, mfa = false) {
  await p.locator("[data-auth-demo-fill]").click();
  if (mfa) {
    await p.getByText("Demo options", { exact: true }).click();
    await p.locator("[data-auth-scenario]").selectOption("mfa");
  }
  await authorize(p);
}
async function chooseBoard(p) {
  await button(p, /^DevFlow/).click();
  await button(p, /^Platform$/).click();
  await atRoute(p, "board");
  await card(p, "T-201").first().waitFor();
}
async function register(p) {
  await demo(p, "new-user");
  await field(p, "email").fill("alex@example.test");
  await field(p, "password").fill("TestingPass451!");
  await authorize(p);
  await p.locator("[data-auth-open-link]").click();
  await atRoute(p, "verify-email");
  await field(p, "password").fill("TestingPass451!");
  await submit(p);
  await button(p, "Go to sign in").click();
  await login(p);
  await atRoute(p, "workspaces");
  assert.equal(await button(p, /^DevFlow/).count(), 0);
}
const journeys = {
  "J01+J07": ["dashboard", async p => {
    await register(p);
    await button(p, "Create workspace").first().click();
    await p.getByRole("textbox", { name: "Workspace name" }).fill("Release Team");
    await button(p, "Create workspace").click();
    await button(p, "Create first board").click();
    const input = p.getByRole("textbox", { name: "Board name" });
    await input.fill("Launch");
    await input.press("Enter");
    await p.locator("[data-first-create='0']").click();
    await p.getByRole("dialog").getByRole("textbox").fill("Prepare release");
    await p.getByRole("dialog").getByRole("button", { name: "Create task" }).click();
    const firstBoard = p.locator("[data-first-board]");
    const task = firstBoard.locator("[data-task]");
    assert.equal(await task.count(), 1);
    await task.locator("[data-open]").click();
    const detail = p.getByRole("dialog");
    const title = detail.getByRole("textbox").first();
    assert.equal(await title.inputValue(), "Prepare release");
    await title.fill("Prepare release notes");
    await button(detail, "Save changes").click();
    await task.getByRole("combobox").selectOption({ label: "In progress" });
    await button(p, "Release Team").click();
    await button(p, /^Launch/).click();
    await firstBoard.getByRole("heading", { name: "Prepare release notes" }).waitFor();
    assert.equal(await task.count(), 1, "Only the newly created task belongs to this board");
    assert.equal(await task.locator("option:checked").textContent(), "In progress");
    await task.locator('[data-open]').click();
    await p.keyboard.press("Escape");
    await detail.waitFor({ state: "hidden" });
    await button(p, "Release Team").click();
    await button(p, "Create board").click();
    await input.fill("Second");
    await input.press("Enter");
    await firstBoard.getByRole("heading", { name: "Second" }).waitFor();
    assert.equal(await task.count(), 0, "An empty board must not inherit another board’s tasks");
    await button(p, "Release Team").click();
    await button(p, "Choose a workspace").click();
    await button(p, /^Release Team/).click();
    await button(p, /^Launch/).click();
    await task.getByRole("heading", { name: "Prepare release notes" }).waitFor();
    assert.equal(await task.locator("option:checked").textContent(), "In progress");
  }],
  J02: ["login", async p => { await login(p); await chooseBoard(p); }],
  J03: ["login", async p => {
    await p.locator("[data-auth-github]").click();
    await p.locator("[data-auth-oauth=allow]").click();
    await p.locator("[data-onboarding=workspaces]").waitFor();
  }],
  J04: ["login", async p => {
    await login(p, true);
    await p.locator("[data-auth-factor]").fill("123456");
    await submit(p);
    await chooseBoard(p);
  }],
  J05: ["login", async p => {
    for (const used of [false, true]) {
      await login(p, true);
      await p.locator("[data-auth-factor-switch]").click();
      await p.locator("[data-auth-factor]").fill("DF-DEMO-01");
      await submit(p);
      if (!used) {
        await chooseBoard(p);
        await p.locator("[data-profile]:visible").click();
        await p.locator("[data-logout]").click();
      } else {
        await p.getByRole("alert").filter({hasText:"Invalid or used code"}).waitFor();
        await atRoute(p, "mfa");
      }
    }
  }],
  J06: ["login", async p => {
    await button(p, "Forgot password?").click();
    await field(p, "email").fill("alex@example.test");
    await authorize(p);
    await p.locator("[data-auth-open-link]").click();
    for (const key of ["password", "confirm"]) await field(p, key).fill("TestingPass451!");
    await submit(p);
    await atRoute(p, "login");
    await p.getByRole("status").filter({hasText:"Password updated"}).waitFor();
  }],
  J08: ["dashboard", async p => {
    await demo(p, "invite");
    await button(p, "Sign in to accept").click();
    await login(p);
    await button(p, "Join workspace").click();
    await button(p, "Open workspace").click();
    await atRoute(p, "boards");
    await p.getByText("Design Systems", {exact:false}).first().waitFor();
  }],
  J09: ["invitations/accept", async p => {
    for (const [state, message] of [["wrong", "This invitation is for a different account"],
      ["expired", "This invitation has expired"], ["revoked", "This invitation was revoked"]]) {
      const select = p.locator("[data-onboarding-scenario]");
      if (!await select.isVisible()) await p.getByText("Demo scenarios", {exact:true}).click();
      await select.selectOption(state);
      await button(p, "Join workspace").click();
      await p.getByRole("heading", { name:message }).waitFor();
      assert.equal(await button(p, "Open workspace").count(), 0);
    }
  }],
  J10: ["board", async p => {
    await demo(p, "expire-soon");
    await card(p, "T-201").first().locator("[data-open]").click();
    await atRoute(p, "board/task/T-201");
    await p.locator("[data-refresh-session]").waitFor({timeout: 12000});
    await p.locator("[data-auth-demo-fill]").waitFor({timeout: 13000});
    await login(p);
    await atRoute(p, "board/task/T-201");
    await p.locator("[data-detail=original]").waitFor();
  }],
  "Cancel registration with MFA": ["workspaces/new", async p => {
    const name = p.getByRole("textbox", {name: "Workspace name"});
    await name.fill("Saved team");
    await name.press("Enter");
    await atRoute(p, "boards");
    await p.locator("[data-identity-account]").click();
    await p.locator("[data-account-action=enable-mfa]").click();
    await p.locator("[data-account-field=password]").fill("DemoFlow123");
    await p.locator("[data-account-reauth=password]").click();
    await p.locator("[data-account-field=otp]").fill("123456");
    await p.locator("[data-account-confirm]").click();
    await p.locator("[data-account-receipt=codes]").waitFor();
    await button(p, "Done").click();
    await p.locator("[data-logout]").click();
    await p.goto(productUrl("workspaces"));
    await atRoute(p, "login");
    await p.locator("[data-auth-register]").click();
    await atRoute(p, "register");
    await p.goBack();
    await atRoute(p, "login");
    await p.locator("[data-auth-register]").click();
    await button(p, "Sign in").click();
    await login(p);
    await p.locator("[data-auth-factor]").waitFor();
    await p.getByText("Demo codes", {exact:true}).click();
    assert.ok(!(await p.locator("main").textContent()).includes("DF-DEMO-"));
    await p.locator("[data-auth-factor]").fill("123456");
    await submit(p);
    await button(p, /^Saved team/).waitFor();
  }],
  "Renew task session": ["board", async p => {
    await demo(p, "renew-soon");
    await card(p, "T-201").first().locator("[data-open]").click();
    await atRoute(p, "board/task/T-201");
    const refreshing = p.locator("[data-refresh-session]");
    await refreshing.waitFor({timeout:10000});
    await refreshing.waitFor({state:"hidden"});
    await p.locator("[data-detail=original]").waitFor();
    assert.equal(p.url(), productUrl("board/task/T-201"));
  }],
  "Account navigation": ["dashboard", async p => {
    await p.locator("[data-profile]:visible").click();
    await p.locator("[data-profile-account]").click();
    await p.locator("[data-account-action=notifications]").click();
    await p.locator('[data-settings] [data-view=preferences]').waitFor();
    await p.goBack();
    await p.locator("[data-account]").waitFor();
  }],
  "Reconnect": ["login", async p => {
    await p.locator("[data-auth-demo-fill]").click();
    await p.context().setOffline(true);
    await p.getByRole("alert").filter({hasText:"offline"}).waitFor();
    await p.context().setOffline(false);
    await p.getByRole("alert").filter({hasText:"offline"}).waitFor({state:"hidden"});
    await authorize(p);
    await atRoute(p, "workspaces");
  }],
  J16: ["dashboard", async p => {
    await p.locator("[data-profile]:visible").click();
    await p.locator("[data-profile-workspaces]").click();
    await p.locator("[data-logout]").click();
    await atRoute(p, "login");
    await p.goBack();
    await p.locator("[data-auth-demo-fill]").waitFor();
    await p.reload();
    await p.locator("[data-auth-demo-fill]").waitFor();
    assert.equal(await p.locator("[data-dashboard]").count(), 0);
    await p.goto(productUrl("//outside.example"));
    await atRoute(p, "login");
    await login(p);
    await atRoute(p, "workspaces");
  }],
};

await withBrowser(async browser => {
  if (process.argv.includes("--matrix")) return matrix(browser);
  for (const viewport of [desktop, mobile]) {
    for (const [id, [route, test]] of Object.entries(journeys)) {
      if (process.env.IDENTITY_CASE && !id.includes(process.env.IDENTITY_CASE)) continue;
      const result = {};
      const options = {viewport, reducedMotion:"reduce", hasTouch: viewport === mobile, isMobile: viewport === mobile};
      await withPage(browser, result, options, async page => {
        await page.goto(productUrl(route));
        await page.locator("[data-language]:visible").first().waitFor();
        await setAppearance(page, { lang:"en", theme: viewport === mobile ? "dark" : "light" });
        await test(page);
        await settle(page);
        assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
      });
      assert.deepEqual(browserIssues(result.browser), []);
      console.log("PASS", viewport.width, id);
    }
  }
});

// Run with --matrix for 13 views × 5 widths × 2 languages × 2 themes.
// Keep the report free of form data, page text and account identifiers.
async function matrix(browser) {
  const { createRequire } = await import("node:module");
  const axe = createRequire(import.meta.url).resolve("axe-core/axe.min.js");
  const routes = ["login", "register", "oauth/github/callback", "verify-email", "forgot-password",
    "reset-password", "mfa", "workspaces", "workspaces/new", "invitations/accept", "boards", "first-board", "account"];
  let failed = 0;
  for (const route of routes) {
    const result = {};
    await withPage(browser, result, { reducedMotion:"reduce" }, async p => {
      await p.goto(productUrl(route === "first-board" ? "workspaces/new" : route));
      await p.locator("main h1").first().waitFor({timeout:15000});
      if (route === "first-board") {
        await setAppearance(p, {lang:"en",theme:"light"});
        const workspace = p.getByRole("textbox",{name:"Workspace name"});
        await workspace.fill("Release Team");
        await workspace.press("Enter");
        await button(p, "Create first board").click();
        const name = p.getByRole("textbox",{name:"Board name"});
        await name.fill("Launch");
        await name.press("Enter");
        await p.locator("[data-first-board]").waitFor();
      }
      await p.addScriptTag({ path:axe });
      for (const width of [1440,1280,768,390,360]) {
        await p.setViewportSize({width, height:width >= 768 ? 900 : 800});
        for (const lang of ["vi","en"]) for (const theme of ["light","dark"]) {
          await setAppearance(p,{lang,theme});
          await settle(p);
          const audit = await p.evaluate(async () => {
            const result = await window.axe.run(document, {
              runOnly: {type:"tag",values:["wcag2a","wcag2aa","wcag21a","wcag21aa"]},
            });
            return {
              route:document.querySelector("[data-identity]")?.getAttribute("data-identity"),
              overflow:document.documentElement.scrollWidth - innerWidth,
              violations:result.violations.map(v => ({id:v.id, impact:v.impact, targets:v.nodes.map(n => n.target)})),
              incomplete:result.incomplete.map(v => v.id),
            };
          });
          if (audit.route !== route || audit.overflow > 0 || audit.violations.length) failed++;
          console.log(JSON.stringify({width,lang,theme,...audit}));
        }
      }
    });
    assert.deepEqual(browserIssues(result.browser), []);
  }
  assert.equal(failed, 0, "Review viewport or accessibility failures");
}
