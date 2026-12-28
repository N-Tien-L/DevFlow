import {chromium} from "playwright-core";
import assert from "node:assert/strict";
const browser=await chromium.launch();
try {
 for(const width of [390,1440]){
  const p=await browser.newPage({viewport:{width,height:900},hasTouch:width===390});
  const errors=[];
  p.on("pageerror",e=>errors.push(e.message));
  const root=p.locator("[data-inbox]");
  const btn=name=>root.getByRole("button",{name,exact:typeof name==="string"});
  const click=async name=>width===390?btn(name).tap():btn(name).click();
  p.setDefaultTimeout(5000);
  const inbox="http://127.0.0.1:4180/#notifications";
  await p.goto(inbox);
  await btn("Chưa đọc · 4").waitFor();
  await click(/Xuan Le.*T-204/);
  await btn("Chưa đọc · 3").waitFor();
  await click("Tắt thông báo T-204");
  await click("Nhận lượt nhắc T-204");
  await root.getByText(/Sự kiện mới bị bỏ qua/).waitFor();
  await click("Bật lại T-204");
  await click("Nhận lượt nhắc T-204");
  await btn("Chưa đọc · 4").waitFor();
  await click("Mất kết nối");
  await click("Thử lại");
  await root.getByText("Đã đồng bộ",{exact:true}).waitFor();
  await click("Đọc tất cả");
  await click("Chưa đọc · 0");
  await click("Xem tất cả");
  await root.getByRole("searchbox").fill("#882");
  await click(/CI #882/);
  // Marking unread is local to this device, so the server count does not change.
  await click("Đánh dấu chưa đọc trên máy này");
  await btn("Bỏ đánh dấu chưa đọc").waitFor();
  await btn("Chưa đọc · 0").waitFor();
  await click("Mở phân tích AI");
  await p.locator("[data-ownership]").waitFor();
  await p.goto(inbox);
  await btn("Chưa đọc · 0").waitFor();
  await click(/Minh Khoa.*T-198/);
  await click("Xem công việc");
  await p.locator("[data-detail]").getByText("T-198",{exact:true}).first().waitFor();
  assert.deepEqual(errors,[]);
  console.log(width,"passed");
  await p.close();
 }
} finally { await browser.close() }
