import {chromium} from "playwright-core";
import assert from "node:assert/strict";
const browser=await chromium.launch();
try{
for(const width of [1440,390]){
 const page=await browser.newPage({viewport:{width,height:900},hasTouch:width===390});
 page.setDefaultTimeout(4000);
 await page.goto("http://127.0.0.1:4180/#triage");
 const panel=page.locator("[data-ownership]");
 const click=name=>panel.getByRole("button",{name,exact:true}).click();
 const actor=value=>panel.getByLabel("Thao tác với vai trò").selectOption(value);
 await click("Nhận xử lý");
 await click("Yêu cầu hỗ trợ");
 await panel.getByLabel("Chọn thành viên").selectOption("AL");
 await click("Gửi yêu cầu");
 await click("Chuyển giao");
 await panel.getByLabel("Chọn thành viên").selectOption("TL");
 await click("Đề nghị chuyển giao");
 await actor("TL");
 await page.screenshot({path:"evidence/review/ownership/"+width+".png",fullPage:true});
 await click("Đồng ý nhận");
 await click("Chờ CI xác nhận");
 await click("CI thất bại");
 await click("Chờ CI xác nhận");
 await click("CI đạt");
 await panel.getByText("Đã giải quyết",{exact:true}).waitFor();
 assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
 await page.goto("http://127.0.0.1:4180/#dashboard");
 await page.getByText(/CI #882 đã giải quyết/).waitFor();
 await page.goto("http://127.0.0.1:4180/#triage");
 await click("Thử lại tình huống");
 await panel.getByLabel("Nguồn phân công").selectOption("none");
 await click("Nhận xử lý");
 await panel.getByText("Đang xử lý",{exact:true}).waitFor();
 console.log(width,"passed");
 await page.close();
}
}finally{await browser.close()}
