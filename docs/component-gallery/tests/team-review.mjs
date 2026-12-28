import { chromium } from "playwright-core";
import assert from "node:assert/strict";
const browser = await chromium.launch();
try {
  for (const width of [1440, 1038, 390]) {
    const page = await browser.newPage({viewport:{width,height:900}});
    page.setDefaultTimeout(3500);
    const errors = [];
    page.on("pageerror", e => errors.push(e.message));
    await page.goto("http://127.0.0.1:4180/#team");
    const open = page.locator("[data-column=review] [data-task=T-201] [data-open]");
    await open.click();
    const modal = page.getByRole("dialog");
    await modal.waitFor();
    const button = name => modal.getByRole("button", {name}).first().click();
    for (const [layout, name] of [["original","Bản gốc"],["split","Hai ngăn"]]) {
      await button(name);
      await page.waitForTimeout(250);
      assert.ok(await modal.evaluate(e=>e.scrollWidth<=e.clientWidth+1));
      await page.screenshot({path:'evidence/review/choices/team-'+width+'-'+layout+'.png'});
    }
    await modal.getByRole("checkbox").last().check();
    await modal.locator("textarea").fill("Mình sẽ kiểm tra lại.");
    await button("Gửi");
    await button("CI #882");
    await button("Phân tích bằng AI");
    await modal.getByRole("checkbox").first().check();
    await button("Thêm vào checklist");
    await button("Xem công việc");
    await modal.getByText("Mình sẽ kiểm tra lại.").waitFor();
    await page.keyboard.press("Escape");
    await modal.waitFor({state:"hidden"});
    await page.waitForTimeout(200);
    assert.ok(await open.evaluate(e=>document.activeElement===e));
    assert.deepEqual(errors,[]);
    console.log(width,"passed");
  }
} finally {await browser.close()}
