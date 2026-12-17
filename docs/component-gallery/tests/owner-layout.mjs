import assert from "node:assert/strict";
import {withBrowser,productUrl,button} from "./product-harness.mjs";
await withBrowser(async browser=>{
  for(const width of [1640,1440,1280,1152,1024,768,390,360]){
    const page=await browser.newPage({viewport:{width,height:920}});
    page.setDefaultTimeout(5000);
    await page.goto(productUrl("triage/142"));
    const card=page.locator("[data-ownership]");
    await button(page,"Phân tích bằng AI").click();
    await page.locator("#ci-results").waitFor();
    const positions=[];
    async function record(){
      positions.push(await page.evaluate(()=>["[data-ownership] + section","#ci-results"].map(s=>Math.round(document.querySelector(s).getBoundingClientRect().top+scrollY))));
    }
    await record();
    async function click(label){await button(card,label).click();await record()}
    await click("Chuyển giao");await click("Huỷ");await click("Nhận xử lý");
    await click("Yêu cầu hỗ trợ");
    await card.getByLabel("Chọn thành viên").selectOption("AL");
    await click("Gửi yêu cầu");
    await click("Chuyển giao");
    await card.getByLabel("Chọn thành viên").selectOption("TL");
    await click("Đề nghị chuyển giao");await click("Huỷ chuyển giao");
    await card.getByText(/Lịch sử xử lý/).first().click();await record();
    await page.keyboard.press("Escape");
    await card.locator("dialog").waitFor({state:"hidden"});
    console.log(width, "unique positions", new Set(positions.map(String)).size);
    assert.equal(new Set(positions.map(String)).size,1);
    await page.close();
  }
});
