import { chromium } from 'playwright-core';
import assert from 'node:assert/strict';
const browser=await chromium.launch();
const base='http://127.0.0.1:4180/#product/';
try{
for(const width of [1440,390]){
 const p=await browser.newPage({viewport:{width,height:890},reducedMotion:'reduce'});
 p.setDefaultTimeout(5500);
 const errors=[];
 p.on('pageerror',e=>errors.push(e.name));
 const btn=(name,root=p)=>root.getByRole('button',{name,exact:typeof name==='string'});
 const screen=p.locator('[data-first-board]');
 const dialog=p.getByRole('dialog');
 async function board(name){
  const input=p.getByRole('textbox',{name:'Board name'});
  await input.fill(name);await input.press('Enter');await screen.waitFor();
  await screen.getByRole('heading',{name,exact:true}).waitFor();
 }
 await p.goto(base+'workspaces/new');
 await p.locator('[data-language]').first().click();
 const workspace=p.getByRole('textbox',{name:'Workspace name'});
 await workspace.fill('Release Team');await workspace.press('Enter');
 await btn('Create first board').click();await board('Launch');
 const getTask=()=>screen.getByText('Prepare release',{exact:true}).first();
 await p.locator('[data-first-create="0"]').click();
 await dialog.getByRole('textbox').first().fill('Prepare release');
 await btn('Create task',dialog).click();await getTask().waitFor();
 await getTask().click();await dialog.waitFor();await p.keyboard.press('Escape');await dialog.waitFor({state:'hidden'});
 if(width===1440){
   const handle=screen.locator("[data-task] button").first();
   const target=screen.locator("[data-column]").nth(1);
   const source=await handle.boundingBox(), drop=await target.boundingBox();
   await p.mouse.move(source.x+source.width/2, source.y+8);
   await p.mouse.down();
   await p.mouse.move(source.x+source.width/2+22,source.y+15,{steps:5});
   await p.waitForTimeout(150);
   await p.mouse.move(drop.x+50,drop.y+75,{steps:18});
   await p.waitForTimeout(150);
   await p.mouse.up();
   await target.locator("[data-task]").waitFor();
   await p.waitForTimeout(150);
 } else {
   await screen.getByRole('combobox').first().selectOption({index:1});
 }
 if(width===390){
   const moved = screen.locator('[data-column="In progress"] [data-task]');
   await moved.waitFor();
   await p.waitForFunction(() => document.activeElement.closest('[data-task]'));
   await p.waitForTimeout(500);
   const box = await moved.boundingBox();
   assert.ok(box.x >= 0 && box.x + box.width <= width, JSON.stringify(box));
 }
 await p.evaluate(() => document.fonts.ready);
 await p.screenshot({path:new URL('populated-'+width+'.png', import.meta.url).pathname,fullPage:true,animations:'disabled'});
 await btn('Release Team').click();await btn('Create board').click();await board('Second');
 assert.equal(await getTask().count(),0);
 await btn('Release Team').click();await btn('Choose a workspace').first().click();
 await btn(/^DevFlow/).click();await p.locator('[data-onboarding=boards]').waitFor();
 await btn('Choose a workspace').first().click();await btn(/^Release Team/).click();await btn(/^Launch/).click();
 await getTask().waitFor();assert.equal(await screen.getByRole('combobox').first().evaluate(x=>x.selectedIndex),1);
 assert.equal(await p.locator('[data-task="T-201"]').count(),0);
 assert.equal(await p.evaluate(()=>document.documentElement.scrollWidth-innerWidth),0);
 await p.locator('[data-identity-reset]').click();await p.locator('[data-dashboard]').first().waitFor();
 await p.goto(base+'workspaces');await p.locator('[data-onboarding=workspaces]').waitFor();
 assert.equal(await btn(/^Release Team/).count(),0);
 assert.deepEqual(errors,[]);
 console.log(JSON.stringify({width,pointer:width===1440,detail:true,move:true,isolated:true,switch:true,reset:true,errors}));
 await p.close();
}
}finally{await browser.close()}
