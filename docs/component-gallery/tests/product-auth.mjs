import assert from "node:assert/strict";
import { atRoute, browserIssues, demo, desktop, mobile, productUrl, withBrowser, withPage } from "./product-harness.mjs";

const field = (page, name) => page.locator(`[data-auth-field="${name}"]`);
const button = (page, name) => page.getByRole("button", { name, exact: true });
const submit = (page) => page.locator("[data-auth-submit]");
const challenge = (page) => page.locator("[data-auth-challenge]");
const tablet = { viewport: { width: 768, height: 1024 } };

async function layoutSnapshot(page, route) {
  await page.locator(`[data-auth-route="${route}"]`).waitFor();
  return page.evaluate(() => {
    const section = document.querySelector("[data-auth-route]");
    const art = section.querySelector("[data-auth-illustration]");
    const heading = section.querySelector("#auth-title");
    const main = document.querySelector("main");
    const box = section.getBoundingClientRect();
    const mainBox = main.getBoundingClientRect();
    const artBox = art?.getBoundingClientRect();
    const artStyle = art ? getComputedStyle(art) : null;
    return {
      layout: section.getAttribute("data-auth-layout"),
      left: box.left, width: box.width, center: box.left + box.width / 2,
      mainCenter: mainBox.left + mainBox.width / 2, viewport: innerWidth,
      overflow: document.documentElement.scrollWidth - innerWidth,
      illustration: art ? {
        display: artStyle.display, width: artBox.width, height: artBox.height, bottom: artBox.bottom, left: artBox.left, right: artBox.right,
        color: artStyle.color, radius: artStyle.borderRadius, hiddenFromAT: art.getAttribute("aria-hidden"),
        background: artStyle.backgroundColor, backgroundImage: artStyle.backgroundImage,
        label: art.textContent.trim(),
      } : null,
      headingTop: heading.getBoundingClientRect().top,
      heading: heading.textContent, headingFocused: document.activeElement === heading,
      headingVisible: heading.getBoundingClientRect().width > 0 && heading.getBoundingClientRect().height > 0,
    };
  });
}

function assertCenteredWithin(snapshot, tolerance = 1.5) {
  assert.ok(Math.abs(snapshot.center - snapshot.viewport / 2) <= tolerance, `Card is not centered in the viewport: ${JSON.stringify(snapshot)}`);
  assert.ok(Math.abs(snapshot.center - snapshot.mainCenter) <= tolerance, "Card is not centered with its parent");
}

function assertSplit(snapshot) {
  assert.equal(snapshot.layout, "illustrated");
  assert.ok(snapshot.illustration, "Illustrated layout is missing the decorative panel");
  assert.notEqual(snapshot.illustration.display, "none", "Decorative panel is hidden on desktop");
  assert.ok(snapshot.illustration.width > 400, "Decorative panel collapsed on desktop");
  assert.ok(snapshot.illustration.left >= snapshot.left + snapshot.width * 0.48, "Decorative panel must sit beside the form, not behind it");
  assert.ok(snapshot.illustration.right <= snapshot.left + snapshot.width + 0.5, "Decorative panel leaves the auth card");
  assert.equal(snapshot.illustration.hiddenFromAT, "true");
  assert.equal(snapshot.illustration.label, "");
  assert.ok(snapshot.illustration.radius !== "0px", "Decorative panel should be rounded");
  assert.ok(snapshot.illustration.backgroundImage.includes("radial-gradient"), "Decorative dot grid is missing");
  assert.ok(snapshot.width <= 1152 + 0.5, "Auth card exceeds the parent max-w-6xl width");
  assert.equal(snapshot.overflow, 0, "Illustrated auth layout overflows horizontally");
  assert.ok(snapshot.headingVisible && snapshot.headingFocused, "Form heading must stay visible and focused");
  assertCenteredWithin(snapshot);
}

function assertFocused(snapshot) {
  assert.equal(snapshot.layout, "focused");
  assert.equal(snapshot.illustration, null, "Focused auth routes must not render the decorative panel");
  assert.ok(snapshot.width <= 448 + 0.5, "Focused auth card grew past its reading width");
  assert.ok(snapshot.headingVisible && snapshot.headingFocused, "Focused heading must stay visible and focused");
  assert.equal(snapshot.overflow, 0);
  assertCenteredWithin(snapshot);
}

function assertSingleColumn(snapshot) {
  assert.equal(snapshot.layout, "illustrated");
  assert.equal(snapshot.illustration.display, "block", "Decorative strip must show on mobile and tablet");
  assert.equal(snapshot.illustration.height, 112);
  assert.ok(snapshot.illustration.bottom <= snapshot.headingTop, "Decorative strip must sit above the form");
  assert.equal(snapshot.illustration.hiddenFromAT, "true");
  assert.ok(snapshot.headingVisible && snapshot.headingFocused, "Form heading must stay visible and focused");
  assert.ok(snapshot.width <= Math.min(496, snapshot.viewport - 24) + 0.5, "Single-column card must retain page gutters");
  assert.ok(snapshot.width >= Math.min(496, snapshot.viewport - 48) - 0.5, "Single-column card should use the available width");
  assert.equal(snapshot.overflow, 0, "Single-column auth layout overflows horizontally");
  assertCenteredWithin(snapshot);
}
const fill = (page) => page.locator("[data-auth-demo-fill]").click();
const openLink = (page) => page.locator("[data-auth-open-link]").click();
const alert = (page, hasText) => page.getByRole("alert").filter({ hasText }).waitFor();
const status = (page, hasText) => page.getByRole("status").filter({ hasText }).waitFor();
const touch = { viewport: mobile, hasTouch: true, isMobile: true };

async function authRoute(page, route) {
  await atRoute(page, route);
  await page.locator(`[data-auth-route="${route}"]`).waitFor();
}

async function start(page, route) {
  await page.goto(productUrl(route));
  await authRoute(page, route);
  if (await page.locator("html").getAttribute("lang") !== "en") {
    await button(page, "Đổi sang tiếng Anh").click();
  }
}

async function scenario(page, value) {
  const select = page.locator("[data-auth-scenario]");
  if (!(await select.isVisible())) await page.getByText("Demo options", { exact: true }).click();
  await select.selectOption(value);
}

async function authorize(page) {
  await challenge(page).check();
  await submit(page).click();
}

const results = [];
async function journey(browser, name, options, run) {
  const result = { name };
  await withPage(browser, result, options, async (page) => {
    await run(page);
    const browserState = await page.evaluate(() => JSON.stringify({
      url: location.href, state: history.state, cookies: document.cookie,
      session: Object.entries(sessionStorage), local: Object.entries(localStorage),
    }));
    assert.doesNotMatch(browserState, /alex@example\.test|DemoFlow123|TestingPass451|DF-DEMO-01/);
  });
  assert.deepEqual(browserIssues(result.browser), [], JSON.stringify(result.browser));
  assert.doesNotMatch(result.browser.warnings.join("\n"), /alex@example\.test|DemoFlow123|TestingPass451|DF-DEMO-01/);
  results.push(name);
}

await withBrowser(async (browser) => {
  for (const options of [{ viewport: desktop }, tablet, touch]) {
    await journey(browser, "Auth layout " + options.viewport.width, options, async page => {
      for (const route of ["login", "register", "forgot-password"]) {
        await page.goto(productUrl(route));
        await authRoute(page, route);
        await page.locator("#auth-title:focus").waitFor();
        const layout = await layoutSnapshot(page, route);
        if (route === "forgot-password") assertFocused(layout);
        else if (options.viewport.width >= 1024) assertSplit(layout);
        else assertSingleColumn(layout);
      }
    });
  }

  await journey(browser, "Desktop validation, Turnstile, throttling and session return", { viewport: desktop }, async (page) => {
    await start(page, "login");
    await submit(page).click();
    assert.equal(await field(page, "email").getAttribute("aria-invalid"), "true");
    assert.equal(await field(page, "email").evaluate((input) => input === document.activeElement), true);
    await fill(page);
    await submit(page).click();
    await alert(page, "Complete the security check");
    await scenario(page, "failed-challenge");
    await authorize(page);
    await alert(page, "Security check failed");
    assert.equal(await challenge(page).isChecked(), false);
    await scenario(page, "rate-limit");
    await authorize(page);
    await alert(page, "Too many requests");
    assert.match(await submit(page).innerText(), /Retry in [1-5]s/);
    assert.equal(await submit(page).isDisabled(), true);
    await page.waitForFunction(() => !document.querySelector("[data-auth-submit]")?.disabled, undefined, { timeout: 10_000 });
    await authorize(page);
    await atRoute(page, "workspaces");

    await page.evaluate(() => { location.hash = "#product/board"; });
    await atRoute(page, "board");
    await demo(page, "expired");
    await authRoute(page, "login");
    await status(page, "Your session expired");
    await page.evaluate(() => { location.hash = "#product/board/task/T-201"; });
    await authRoute(page, "login");
    await fill(page);
    await authorize(page);
    await atRoute(page, "board/task/T-201");
  });

  await journey(browser, "Mobile registration, neutral response and verification", touch, async (page) => {
    await start(page, "register");
    const theme = button(page, "Dark theme");
    if (await theme.isVisible()) await theme.click();
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true);
    await field(page, "email").fill("alex@example.test");
    await field(page, "password").fill("weak");
    await authorize(page);
    assert.equal(await field(page, "password").getAttribute("aria-invalid"), "true");
    await field(page, "password").fill("TestingPass451!");
    await scenario(page, "duplicate");
    await authorize(page);
    await page.getByRole("heading", { name: "Check your inbox" }).waitFor();
    await page.getByText("If the email address is eligible", { exact: false }).waitFor();
    await openLink(page);
    await authRoute(page, "verify-email");
    await scenario(page, "normal");
    await page.locator("[data-auth-expire-link]").click();
    await alert(page, "This link has expired");
    await field(page, "email").fill("alex@example.test");
    await authorize(page);
    await status(page, "eligible");
    assert.equal(await page.locator("[data-auth-resend]").isDisabled(), true);
    await openLink(page);
    await field(page, "password").fill("TestingPass451!");
    await submit(page).click();
    await page.getByRole("heading", { name: "Email verified" }).waitFor();
    await page.locator("[data-auth-reopen-link]").click();
    await alert(page, "already used");
    await button(page, "Back to sign in").click();
    await authRoute(page, "login");
    await fill(page);
    await authorize(page);
    await atRoute(page, "workspaces");
  });

  await journey(browser, "Mobile password recovery, validation and completed reset", touch, async (page) => {
    await start(page, "login");
    await button(page, "Forgot password?").click();
    await authRoute(page, "forgot-password");
    await field(page, "email").fill("alex@example.test");
    await submit(page).click();
    await alert(page, "Complete the security check");
    await authorize(page);
    await page.getByRole("heading", { name: "Check your inbox" }).waitFor();
    await openLink(page);
    await authRoute(page, "reset-password");
    await field(page, "password").fill("TestingPass451!");
    await field(page, "confirm").fill("different");
    await submit(page).click();
    assert.equal(await field(page, "confirm").getAttribute("aria-invalid"), "true");
    assert.equal(await field(page, "password").inputValue(), "TestingPass451!");
    await field(page, "confirm").fill("TestingPass451!");
    await submit(page).click();
    await authRoute(page, "login");
    await status(page, "Password updated");
    await page.evaluate(() => { location.hash = "#product/reset-password"; });
    await authRoute(page, "reset-password");
    await alert(page, "already used");
  });

  await journey(browser, "Desktop provider availability, denial, expiration and MFA", { viewport: desktop }, async (page) => {
    await start(page, "login");
    await scenario(page, "no-provider");
    assert.equal(await page.locator("[data-auth-github]").count(), 0);
    await scenario(page, "normal");
    for (const [outcome, message] of [["deny", "GitHub sign-in was canceled"], ["expire", "GitHub request expired"]]) {
      await page.locator("[data-auth-github]").click();
      await authRoute(page, "oauth/github/callback");
      await page.locator(`[data-auth-oauth="${outcome}"]`).click();
      await authRoute(page, "login");
      await alert(page, message);
    }
    await scenario(page, "mfa");
    await page.locator("[data-auth-github]").click();
    await authRoute(page, "oauth/github/callback");
    await page.locator('[data-auth-oauth="allow"]').click();
    await authRoute(page, "mfa");
    await page.locator("[data-auth-factor]").fill("000000");
    await submit(page).click();
    await alert(page, "Invalid or used code");
    await page.locator("[data-auth-factor]").fill("123456");
    await submit(page).click();
    await atRoute(page, "workspaces");
  });

  await journey(browser, "Desktop MFA expiry, consumed recovery code and lockout", { viewport: desktop }, async (page) => {
    await start(page, "mfa");
    await alert(page, "no longer valid");
    await button(page, "Start over").click();
    await authRoute(page, "login");

    async function startMfa() {
      await fill(page);
      await scenario(page, "mfa");
      await authorize(page);
      await authRoute(page, "mfa");
    }

    await startMfa();
    await page.getByText("Demo codes", { exact: true }).click();
    await page.locator("[data-auth-expire-factor]").click();
    await alert(page, "no longer valid");
    await button(page, "Start over").click();
    await authRoute(page, "login");
    await startMfa();
    await page.locator("[data-auth-factor-switch]").click();
    await page.locator("[data-auth-factor]").fill("DF-DEMO-01");
    await submit(page).click();
    await atRoute(page, "workspaces");
    await page.locator("[data-logout]:visible").click();
    await authRoute(page, "login");
    await startMfa();
    await page.locator("[data-auth-factor-switch]").click();
    await page.locator("[data-auth-factor]").fill("DF-DEMO-01");
    await submit(page).click();
    await alert(page, "Invalid or used code");
    for (let i = 0; i < 4; i++) await submit(page).click();
    await alert(page, "No attempts remain");
    await atRoute(page, "mfa");
  });
});

console.log(JSON.stringify({ passed: results.length, journeys: results }));
