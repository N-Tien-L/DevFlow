import {chromium} from "playwright-core";
import assert from "node:assert/strict";
const browser=await chromium.launch();
try {
 for(const width of [1440,390]){
  const p=await browser.newPage({viewport:{width,height:900},hasTouch:width===390});
  p.setDefaultTimeout(4000);
  await p.addInitScript(()=>Object.defineProperty(navigator,"clipboard",{value:{writeText:async text=>{
    if(window.blockCopy)throw Error("denied");
    window.sample=text;
  }}}));
  await p.goto("http://127.0.0.1:4180/#triage");
  const click=name=>p.getByRole("button",{name}).click();
  await click("Sao chép lệnh MCP");
  assert.match(await p.evaluate(()=>window.sample),/^lookupTaskFailure\(workspaceId="[\da-f-]{36}", taskId="[\da-f-]{36}"\)$/);
  await click("Phân tích bằng AI");
  await click("Sao chép hướng dẫn sửa lỗi");
  const md=await p.evaluate(()=>window.sample);
  for(const part of ["T-201","CI #882","PR #142","onConnect","await connect()","119 ms"]) assert.ok(md.includes(part));
  await p.evaluate(()=>window.blockCopy=true);
  await click("Sao chép hướng dẫn sửa lỗi");
  assert.equal(await p.getByRole("textbox").inputValue(),md);
  await p.getByRole("checkbox").first().check();
  await click("Thêm vào checklist (1)");
  await click("Xem công việc");
  await p.getByText("Danh sách kiểm tra từ AI").waitFor();
  console.log(width,"PASS MCP, Markdown, denied clipboard, checklist");
  await p.close();
 }
}finally{await browser.close()}
