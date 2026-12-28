import assert from "node:assert/strict";
import {withBrowser,productUrl,button,demo} from "./product-harness.mjs";
await withBrowser(async browser=>{
 for(const width of [1440,390]){
  const page=await browser.newPage({viewport:{width,height:900}});
  page.setDefaultTimeout(4000);
  await page.goto(productUrl("triage/142"));
  const owner=page.locator("[data-ownership]");
  const submit=()=>button(owner,"Chờ CI xác nhận").click();
  const analyze=async i=>{
    await button(page,"Phân tích bằng AI").click();
    const result=page.locator("#ci-results");
    await result.getByRole("checkbox").first().check();
    await button(result,/Thêm vào checklist/).click();
    await result.getByText(new RegExp(i+"/3")).waitFor();
  };
  await analyze(1);
  await button(owner,"Nhận xử lý").click();
  await submit();
  const old=page.locator('[data-archive="882"]');
  await old.getByText(/CI #883 đang chạy/).waitFor();
  await old.getByText(/Độ tin cậy/).waitFor();
  assert.equal(await old.getByRole("checkbox").count(),0);
  await demo(page,"fail");
  await old.getByText(/CI #883 thất bại/).waitFor();
  await analyze(2);
  await submit();
  await demo(page,"pass");
  await page.locator('[data-archive="883"]').getByText(/CI #884 đạt/).waitFor();
  await page.locator('main a[href="#product/triage"]').click();
  await button(page.locator("[data-runs]"),/Đạt/).click();
  await page.locator('[data-pr="142"]').click();
  await page.locator('[data-archive="883"]').getByText(/Checklist.*2\/3/).waitFor();
  await old.locator("summary").click();
  await old.getByText(/Checklist.*1\/3/).waitFor();
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await page.reload({waitUntil:"domcontentloaded"}).then(()=>page.locator("[data-ownership]").waitFor());
  assert.equal(await page.locator("[data-archive]").count(),0);
  await button(owner,"Nhận xử lý").click();
  await submit();
  await old.getByText("Chưa phân tích").waitFor();
  await page.close();
  console.log(width,"history OK");
 }
});
