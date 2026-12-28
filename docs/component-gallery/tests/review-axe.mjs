import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
const base = process.env.GALLERY_URL || "http://127.0.0.1:4180/";
const browser = await chromium.launch();
const audit = [];
try {
  for (const theme of ["light", "dark"]) {
    for (const lang of ["vi","en"]) {
      const p = await browser.newPage({viewport:{width:390,height:844},hasTouch:true});
      await p.goto(base+"#board");
      if(theme==="dark") await p.getByRole("button",{name:"Đổi giao diện"}).click();
      await p.addScriptTag({path:"node_modules/axe-core/axe.min.js"});
      if(lang==="en") await p.getByRole("button",{name:"Đổi sang tiếng Anh"}).click();
      for (const route of ["board","detail","backlog","calendar","triage","notifications","settings","dashboard","compare/board","compare/table","compare/calendar"]) {
        await p.evaluate(r=>{location.hash=r},route);
        await p.waitForTimeout(450);
        if(route==="detail") await p.getByRole("button",{name:lang==="vi"?"Hai ngăn":"Split view"}).click();
        if(route==="triage") {
          await p.getByRole("button",{name:lang==="vi"?"Phân tích bằng AI":"Analyze with AI"}).click();
          await p.getByText(/Medium confidence|Độ tin cậy trung bình/).waitFor();
        }
        const data=await p.evaluate(async()=>{
          const {violations,incomplete}=await window.axe.run(document,{runOnly:{type:"tag",values:["wcag2a","wcag2aa","wcag21aa"]}});
          const sample=({id,nodes})=>({id,count:nodes.length,example:nodes[0].html.slice(0,220),reason:nodes[0].failureSummary});
          return {violations:violations.map(sample),incomplete:incomplete.map(sample)};
        });
        audit.push({route,lang,theme,...data});
      }
      await p.close();
    }
  }
  assert.equal(audit.length,44);
  assert.equal(audit.filter(x=>x.violations.length).length,0);
} finally {
  await browser.close();
  await writeFile("evidence/review/after/mobile-axe.json",JSON.stringify(audit,null,2));
}
