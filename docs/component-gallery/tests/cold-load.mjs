import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
const browser = await chromium.launch();
const base = process.env.GALLERY_URL || "http://127.0.0.1:4183/#board";
const rows = [];
try {
  for (const [width,height] of [[1280,720],[390,844]]) {
    for (let attempt=1;attempt<=5;attempt++) {
      const page = await browser.newPage({viewport:{width,height},hasTouch:width===390});
      await page.addInitScript(()=>{
        const observer = new MutationObserver(()=>{
          if (!document.querySelector("[data-task=T-201]")) return;
          performance.mark("first-card");
          observer.disconnect();
        });
        observer.observe(document,{childList:true,subtree:true});
      });
      await page.goto(base);
      await page.locator("[data-task=T-201]").waitFor();
      await page.evaluate(()=>document.fonts.ready);
      await page.waitForTimeout(250);
      rows.push({width,height,attempt,...await page.evaluate(()=>({
        cardMs:performance.getEntriesByName("first-card")[0].startTime,
        fcpMs:performance.getEntriesByName("first-contentful-paint")[0]?.startTime,
        loadMs:performance.getEntriesByType("navigation")[0].loadEventEnd,
      }))});
      await page.close();
    }
  }
} finally {
  await browser.close();
  await writeFile("evidence/review/after/cold-load.json",JSON.stringify({base,rows},null,2));
}
