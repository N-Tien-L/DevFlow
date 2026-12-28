import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import assert from "node:assert/strict";

const browser = await chromium.launch();
const base = "http://127.0.0.1:4183/#compare/";
const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
const report = { version: browser.version(), passed: [], errors: [] };
page.on("pageerror", error => report.errors.push(error.message));
page.on("console", m => { if (["error","warning"].includes(m.type())) report.errors.push(m.text()); });
page.setDefaultTimeout(5000);
const panel = i => page.locator("section").filter({ has: page.getByRole("heading", { name: i ? /^B ·/ : /^A ·/ }) });
const button = (scope,name) => scope.getByRole("button",{name,exact:typeof name==="string"});
try {
  for (const group of ["board","table","calendar"]) {
    await page.goto(base + group);
    await panel(1).waitFor();
    for (const index of [0,1]) {
      const current = panel(index);
      const other = panel(1-index);
      if (group === "board") {
        await current.locator("[data-task=T-201] select").selectOption("progress");
        await current.locator("[data-column=progress] [data-task=T-201]").waitFor();
        await other.locator("[data-column=backlog] [data-task=T-201]").waitFor();
      } else if (group === "table") {
        await current.getByRole("searchbox").fill("T-201");
        await current.getByRole("checkbox",{ name:"Chọn T-201" }).click();
        await current.getByText(/Chọn 1 trên trang · 1 toàn bảng/).waitFor();
        await current.getByRole("columnheader",{name:"Ưu tiên"}).getByRole("button").click();
        await other.getByText(/Chọn 0 trên trang · 0 toàn bảng/).waitFor();
        assert.equal(await other.getByRole("searchbox").inputValue(), "");
      } else {
        await button(current,/^T-201/).click();
        await button(current,"Tháng sau").click();
        assert.match(await button(current,/^Chọn năm/).innerText(), /2027/);
        assert.match(await button(other,/^Chọn năm/).innerText(), /2026/);
      }
      await button(page,"Đặt lại").click();
      await panel(index).waitFor();
      if(group === "board") await current.locator("[data-column=backlog] [data-task=T-201]").waitFor();
      if(group === "table") await current.getByText(/Chọn 0 trên trang · 0 toàn bảng/).waitFor();
      if(group === "calendar") await button(current,/^T-201/).waitFor();
      report.passed.push(group + (index ? " B" : " A"));
    }
  }
  assert.deepEqual(report.errors, []);
  console.log(report.passed);
} finally {
  await browser.close();
  await writeFile("evidence/compare.json", JSON.stringify(report,null,2));
}
