import {chromium} from "playwright-core";
import {createRequire} from "node:module";
import assert from "node:assert/strict";
import {writeFile} from "node:fs/promises";
const dir="evidence/review/triage-layout/";
const browser=await chromium.launch();
const results=[];
try {
 for(const [width,height] of [[1440,900],[390,844],[768,1024],[1280,720]]) for(const en of [false,true]) for(const theme of ["light","dark"]){
  const p=await browser.newPage({viewport:{width,height},hasTouch:width===390,reducedMotion:"reduce"});
  p.setDefaultTimeout(4000);
  const errors=[];
  p.on("pageerror",e=>errors.push(e.message));
  p.on("console",m=>{if(["warning","error"].includes(m.type()))errors.push(m.text())});
  await p.route("**/*",r=>{if(r.request().url().startsWith("http://127.0.0.1:4180/"))return r.continue(); errors.push("external");return r.abort()});
  await p.addInitScript(v=>localStorage.setItem("devflow-gallery-theme",v),theme);
  await p.goto("http://127.0.0.1:4180/#triage");
  const click=async name=>{const b=p.getByRole("button",{name}); await (width===390?b.tap():b.click())};
  if(en)await click(/^EN ·/);
  await p.getByText(/Expected: progress/).waitFor();
  await p.addScriptTag({path:createRequire(import.meta.url).resolve("axe-core/axe.min.js")});
  for(const state of ["initial","ready"]){
    if(state==="ready"){
      await click(/Lint/);await p.getByText(/eslint/).waitFor();
      await click(/Unit tests/);
      await click(en?"Analyze with AI":"Phân tích bằng AI");
      await p.getByText(en?/Medium confidence/:/Độ tin cậy trung bình/).waitFor();
    }
    await p.evaluate(()=>document.fonts.ready);
    const [ci, owner, ai] = await Promise.all([
      "[data-incident] > section", "[data-incident] [data-ownership]", "[data-analysis]"
    ].map(selector => p.locator(selector).evaluate(node => node.getBoundingClientRect().toJSON())));
    if(width>=1280) assert.ok(ci.top===owner.top && owner.left>ci.left);
    else assert.ok(owner.top>=ci.bottom);
    assert.ok(ai.top>=Math.max(ci.bottom,owner.bottom) && ai.width>=ci.width);
    const violations=await p.evaluate(async()=> (await window.axe.run({runOnly:{type:"tag",values:["wcag2a","wcag2aa","wcag21aa","wcag22aa"]}})).violations.map(v=>[v.id,v.nodes.map(n=>n.target)]));
    const overflow=await p.evaluate(()=>document.documentElement.scrollWidth-innerWidth);
    results.push({width,en,theme,state,violations,overflow,errors});
    if([1440,390].includes(width)&&en===(theme==="dark"))await p.screenshot({path:dir+width+"-"+theme+"-"+state+".png",fullPage:true,animations:"disabled"});
  }
  await p.close();
 }
 await writeFile(dir+"results.json",JSON.stringify(results,null,2));
 assert.deepEqual(results.filter(r=>r.violations.length||r.overflow||r.errors.length),[]);
 console.log(results.length,"passed");
} finally {await browser.close()}
