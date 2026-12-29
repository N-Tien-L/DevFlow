import {chromium} from "playwright-core";
import assert from "node:assert/strict";
const browser = await chromium.launch();
try {
  const page = await browser.newPage();
  page.setDefaultTimeout(3000);
  await page.goto("http://127.0.0.1:4180/#sprint");
  const sprint = page.locator("[data-sprint]");
  const rows = page.locator("[data-schedule]");
  await sprint.waitFor();
  for (const width of [1440,1024,694,390,320]) {
    await page.setViewportSize({width,height:900});
    await page.evaluate(() => document.fonts.ready);
    assert.equal(await rows.count(),15);
    assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
    const first = page.locator("[data-schedule=T-201] [data-duration]");
    assert.equal(await first.isVisible(), width >= 694);
    assert.equal(await first.getAttribute("data-duration"),"1");
    assert.equal(await page.locator("[data-schedule=T-198] [data-duration]").count(),0);
    if ([1440,390].includes(width)) await sprint.screenshot({path:"evidence/review/choices/sprint-"+width+".png"});
    await sprint.getByRole("combobox").selectOption("review");
    assert.equal(await rows.count(),4);
    await sprint.getByRole("combobox").selectOption("all");
  }
  await page.getByRole("button",{name:/A ·/}).first().click();
  await page.getByLabel("Thu phóng").waitFor();
  await page.getByRole("button",{name:/B ·/}).first().click();
  await rows.first().click();
  await page.locator("[data-detail]").waitFor();
  console.log("5 widths, durations, no deadline, filter, A/B, detail OK");
} finally {await browser.close()}
