import assert from "node:assert/strict";
import { withBrowser, withPage, browserIssues, makeRun, setAppearance, openProduct, insideDialog, settle } from "./product-harness.mjs";

const run = await makeRun("access");
const report = [];
try {
  await withBrowser(async browser => {
    for (const [width,height] of [[1440,900],[1280,720],[768,1024],[390,844]]) {
      const record = {width,height,cases:[]};
      report.push(record);
      await withPage(browser,record,{viewport:{width,height}},async page => {
        await openProduct(page);
        for(const lang of ["vi","en"]) for(const theme of ["light","dark"]) {
          const entry = {lang,theme};
          record.cases.push(entry);
          await setAppearance(page,{lang,theme});
          await page.locator("[data-work=T-201] button").first().click();
          const modal = page.getByRole("dialog");
          await modal.waitFor();
          await settle(page);
          const count=await modal.locator("button:visible:enabled,input:visible,textarea:visible").count();
          await insideDialog(page,"Tab",count+2);
          await insideDialog(page,"Shift+Tab",count+2);
          entry.trappedKeys=2*(count+2);
          await page.keyboard.press("Escape");
          await modal.waitFor({state:"detached"});
          await page.waitForFunction(()=>document.activeElement.closest("[data-work=T-201]"));
          entry.returned=true;
          // Use the least contrasting background of each family (including
          // the full muted tint behind board headings and sprint markers).
          entry.contrast=await page.evaluate(()=>{
            const root=getComputedStyle(document.documentElement);
            const lum=name=>{
              const rgb=root.getPropertyValue("--"+name).trim().slice(1).match(/../g).map(x=>parseInt(x,16)/255)
                .map(c=>c<=0.04045?c/12.92:((c+.055)/1.055)**2.4);
              return .2126*rgb[0]+.7152*rgb[1]+.0722*rgb[2];
            };
            const ratio=(a,b)=>+( (Math.max(lum(a),lum(b))+.05)/(Math.min(lum(a),lum(b))+.05) ).toFixed(2);
            return {
              laneTitle:ratio("foreground","muted"),
              laneCount:ratio("muted-foreground","muted"),
              sprint:ratio("muted-foreground","card"),
              selectedDay:ratio("primary","card"),
              badge:ratio("primary","primary-foreground"),
            };
          });
          assert.ok(Math.min(...Object.values(entry.contrast))>=4.5);
          if(lang==="vi" && [390,1440].includes(width)) {
            await page.evaluate(()=>{document.activeElement.blur();window.scrollTo({top:0,behavior:"instant"});});
            await settle(page);
            await run.screenshot(page,"dashboard-"+width+"-"+theme);
          }
        }
      });
      assert.deepEqual(browserIssues(record.browser),[]);
      console.log(width,record.cases.length,"passed");
    }
  });
} finally {
  await run.json(report);
}
