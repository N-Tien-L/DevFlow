import { chromium } from "playwright-core";
import assert from "node:assert/strict";
const browser = await chromium.launch();
try {
  const p = await browser.newPage({viewport:{width:1440,height:900}});
  p.setDefaultTimeout(2500);
  await p.goto("http://127.0.0.1:4180/#team");
  const card = p.locator("[data-task=T-201]");
  const title = card.locator("[data-open]");
  const modal = p.getByRole("dialog");
  await title.hover();
  assert.equal(await title.evaluate(e => getComputedStyle(e).textDecorationLine), "none");
  for (const click of [
    () => card.click({position:{x:6,y:45}}),
    () => card.getByText("TL", {exact:true}).click(),
    () => card.getByText("T-201", {exact:false}).first().click(),
    () => title.click(),
  ]) {
    await click();
    await modal.locator('[data-detail="original"]').waitFor();
    await p.keyboard.press("Escape");
    await modal.waitFor({state:"hidden"});
    await p.waitForFunction(() => document.activeElement.matches("[data-open]"));
  }
  await card.locator("select").selectOption("progress");
  await p.locator("[data-column=progress] [data-task=T-201]").waitFor();
  assert.equal(await modal.count(),0);
  await card.scrollIntoViewIfNeeded();
  await p.waitForTimeout(200);
  const a = await card.boundingBox();
  await p.mouse.move(a.x+6,a.y+45);
  await p.mouse.down();
  await p.mouse.move(a.x+10,a.y+130,{steps:15});
  await p.locator("[data-placeholder]").waitFor();
  await p.mouse.up();
  await p.waitForTimeout(200);
  assert.equal(await modal.count(),0);
  console.log("PASS hover, card, avatar, ID, title, focus, select, drag");
} finally {await browser.close()}
