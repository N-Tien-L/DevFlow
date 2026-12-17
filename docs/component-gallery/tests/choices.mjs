import {chromium} from 'playwright-core';
import assert from 'node:assert/strict';
const browser=await chromium.launch();
try {
 const p=await browser.newPage({viewport:{width:1440,height:900}});
 const errors=[];
 p.on('pageerror',e=>errors.push(e.message));
 p.setDefaultTimeout(3500);
 await p.goto('http://127.0.0.1:4180/#kibo');
 const card=p.locator('[data-task=T-201]').first();
 await card.waitFor();
 await p.evaluate(()=>document.fonts.ready);
 await card.scrollIntoViewIfNeeded();
 const a=await card.boundingBox(), b=await p.locator('[data-task=T-204]').first().boundingBox();
 assert.equal(await card.evaluate(e=>getComputedStyle(e).userSelect),'none');
 await p.mouse.move(a.x+6,a.y+50);
 await p.mouse.down();
 await p.mouse.move(b.x+35,b.y+12,{steps:20});
 const slot=p.locator('[data-column=progress] [data-placeholder]');
 await slot.waitFor();
 const box=await slot.boundingBox();
 await p.waitForTimeout(200);
 assert.ok(Math.abs(a.height-box.height)<1 && Math.abs(a.width-box.width)<1);
 assert.ok((await p.locator('[data-task=T-204]').first().boundingBox()).y>=b.y+a.height);
 await p.screenshot({path:'evidence/review/choices/drag.png'});
 await p.mouse.up();
 await p.locator('[data-column=progress] [data-task=T-201]').waitFor();
 assert.deepEqual(errors,[]);
 console.log('drag OK');
} finally {await browser.close()}
const calendarBrowser=await chromium.launch();
try {
 for(const width of [1440,768,390]){
  const page=await calendarBrowser.newPage({viewport:{width,height:900}});
  await page.goto('http://127.0.0.1:4180/#calendar');
  const day=page.locator('button[aria-label^="22 "][aria-pressed]').first();
  await day.click({timeout:4000});
  await page.evaluate(()=>document.fonts.ready);
  const rect=await day.boundingBox();
  console.log(width,rect);
  assert.ok(Math.abs(rect.width-rect.height)<2);
  assert.equal(await day.getAttribute('aria-pressed'),'true');
  assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await page.screenshot({path:'evidence/review/choices/calendar-'+width+'.png'});
 }
}finally{await calendarBrowser.close()}
