import assert from "node:assert/strict";
import { chromium } from "../../../../component-gallery/node_modules/playwright-core/index.mjs";
const browser = await chromium.launch({ headless: false, args: ["--force-renderer-accessibility"] });
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  await page.goto("http://127.0.0.1:4180/#product/dashboard");
  await page.locator("[data-bell]:visible").waitFor();
  if (await page.locator("html").getAttribute("lang") === "vi") await page.locator("[data-language]").click();
  await page.bringToFront();
  const trigger = page.locator("[data-command-trigger]:visible");
  await trigger.focus();
  await page.keyboard.press("Control+k");
  const command = page.getByRole("dialog");
  await command.locator("input").fill("T-301");
  const task = command.getByRole("option", { name: /T-301.*Mobile/ });
  await task.waitFor();
  await page.waitForTimeout(1000);
  await task.click();
  await command.getByText("T-301", { exact: true }).first().waitFor();
  await page.waitForTimeout(1000);
  await page.keyboard.press("Escape");
  await page.waitForURL("**/#product/dashboard");
  await page.waitForFunction(() => document.activeElement?.hasAttribute("data-command-trigger"));
  assert.equal(await page.getByRole("dialog").count(), 0);
  console.log("Headed Chromium command → Mobile task → Escape → restored search focus: PASS");
} finally { await browser.close(); }
