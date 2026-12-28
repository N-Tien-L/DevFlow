import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { atRoute, button, card, demo, productUrl, setAppearance } from "../../../tests/product-harness.mjs";

const browser = await chromium.launch();
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 }, reducedMotion: "reduce" });
  const errors = [];
  page.on("pageerror", error => errors.push(error.name));
  await page.goto(productUrl("board"));
  await page.locator("[data-language]:visible").first().waitFor();
  await setAppearance(page, { lang: "en", theme: "light" });
  await demo(page, "expire-soon");
  await card(page, "T-201").first().locator("[data-open]").click();
  await atRoute(page, "board/task/T-201");
  await page.locator("[data-auth-register]").click({ timeout: 25000 });
  await atRoute(page, "register");
  await button(page, "Sign in").click();
  await page.locator("[data-auth-demo-fill]").click();
  await page.locator("[data-auth-challenge]").check();
  await page.locator("[data-auth-submit]").click();
  await page.locator('[data-auth-layout="illustrated"] h1').filter({ hasText: "Signing in" }).waitFor({timeout: 3000});
  await atRoute(page, "workspaces");
  assert.deepEqual(errors, []);
  console.log("PASS expired task → registration → sign in → illustrated pending → workspaces");
} finally {
  await browser.close();
}
