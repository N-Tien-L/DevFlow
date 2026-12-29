import assert from "node:assert/strict";
import { readFile, readdir, writeFile, mkdtemp } from "node:fs/promises";
import { gzipSync } from "node:zlib";
import { createServer } from "node:http";
import { withBrowser } from "./product-harness.mjs";

const root = "evidence/product/";
const dir = await mkdtemp(root + "timings-");
const runs = [], bundles = {};
const mime = {js:"text/javascript",css:"text/css",woff2:"font/woff2",html:"text/html"};
const sources = {};
for (const name of ["before", "build"]) {
  const files = sources[name] = new Map();
  const totals = bundles[name] = { js: 0, css: 0, gzipJsCss: 0 };
  for (const f of await readdir(root + name, {recursive:true})) {
    const ext = f.split(".").pop();
    if (!mime[ext]) continue;
    const bytes = await readFile(root + name + "/" + f);
    files.set("/" + f, { bytes, type:mime[ext] });
    if (ext === "js" || ext === "css") {
      totals[ext] += bytes.length;
      totals.gzipJsCss += gzipSync(bytes).length;
    }
  }
}
let active;
const server = createServer((req,res)=>{
  const file = sources[active].get(req.url === "/" ? "/index.html" : req.url);
  if (!file) return res.writeHead(404).end();
  res.writeHead(200,{"Content-Type":file.type,"Cache-Control":"no-store"});
  res.end(file.bytes);
});
await new Promise(resolve => server.listen(0,"127.0.0.1",resolve));
const origin = "http://127.0.0.1:" + server.address().port;
const cases = [["before","#dashboard/c"],["build","#dashboard/c"],["build","#product/dashboard"]];
try {
  await withBrowser(async browser => {
    for (const [width,height] of [[1440,900],[390,844]]) {
      for (let repeat=0; repeat<6; repeat++) {
        for (let i=0; i<cases.length; i++) {
          const [bundle,hash]=cases[(i+repeat)%cases.length];
          active=bundle;
          const page=await browser.newPage({viewport:{width,height},hasTouch:width===390});
          const errors=[];
          page.on("pageerror",e=>errors.push(e.message));
          page.on("request",r=>{if(!r.url().startsWith(origin+"/")) errors.push("External request");});
          await page.addInitScript(()=>{
            const observer = new MutationObserver(()=>{
              if (!document.querySelector('[data-dashboard=c] [data-work]')) return;
              performance.mark("work");
              observer.disconnect();
            });
            observer.observe(document,{childList:true,subtree:true});
          });
          await page.goto(origin+"/"+hash);
          await page.locator("[data-dashboard=c] [data-work]").first().waitFor({timeout:5000});
          await page.evaluate(()=>document.fonts.ready);
          await page.waitForTimeout(250);
          const metrics=await page.evaluate(()=>({
            workMs:performance.getEntriesByName("work")[0].startTime,
            fcpMs:performance.getEntriesByName("first-contentful-paint")[0]?.startTime,
            loadMs:performance.getEntriesByType("navigation")[0].loadEventEnd,
            assets:performance.getEntriesByType("resource").reduce((n,r)=>n+r.decodedBodySize,0),
          }));
          assert.deepEqual(errors,[]);
          if(repeat>0) runs.push({width,repeat,bundle,hash,...metrics});
          await page.close();
        }
      }
    }
    const medians=[];
    for(const width of [1440,390]) for(const [bundle,hash] of cases) {
      const data=runs.filter(r=>r.width===width && r.bundle===bundle && r.hash===hash);
      const median=key=>Math.round(data.map(row=>row[key]).sort((a,b)=>a-b)[2]);
      medians.push({width,bundle,hash,workMs:median("workMs"),fcpMs:median("fcpMs"),loadMs:median("loadMs"),assets:median("assets")});
    }
    await writeFile(dir+"/report.json", JSON.stringify({version:browser.version(),bundles,medians,runs},null,2));
    console.log(dir,bundles);
    console.table(medians);
  });
} finally {
  server.close();
}
