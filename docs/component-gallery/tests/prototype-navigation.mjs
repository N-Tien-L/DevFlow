import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { mkdir, mkdtemp, writeFile } from "node:fs/promises";

const root = "evidence/product/coord/";
await mkdir(root, {recursive:true});
const out = await mkdtemp(root+"navigation-");
const browser = await chromium.launch();
const p = await browser.newPage({viewport:{width:1280,height:720},reducedMotion:"reduce"});
const base = "http://127.0.0.1:4180/#product/";
const errors = [];
const passed = [];
p.setDefaultTimeout(4500);
p.on("pageerror",e=>errors.push(e.message));
p.on("console",m=>{if(["warning","error"].includes(m.type()))errors.push(m.text().slice(0,160));});
p.on("request",r=>{if(/^https?:/.test(r.url()) && !r.url().startsWith("http://127.0.0.1:4180/"))errors.push(r.url());});
const dialog = p.getByRole("dialog");
const page = key => p.locator(`[data-product-page="${key}"]:visible`);
async function goto(key) {
  await p.goto(base+key);
  await p.locator("[data-bell]").waitFor();
}
async function go(key) {
  await p.locator(`[data-nav="${key}"]`).click();
  await page(key).waitFor();
}
async function close() {
  await p.keyboard.press("Escape");
  await dialog.waitFor({state:"detached"});
}
try {
  await goto("backlog/task/T-201");
  await dialog.getByText(/T-201/).first().waitFor();
  await close();
  assert.equal(p.url(),base+"backlog");
  await goto("calendar/task/T-999");
  await p.waitForURL(base+"calendar");
  await goto("mobile/board/task/T-201");
  await p.waitForURL(base+"mobile/board");
  assert.equal(await dialog.count(),0);
  await goto("unknown");
  await p.waitForURL(base+"dashboard");
  passed.push("Direct link, missing task, inaccessible board task, missing page");
  await go("board");
  const cards = page("board").locator("[data-column=review] [data-task]");
  const card = cards.last();
  const id = await card.getAttribute("data-task");
  await card.scrollIntoViewIfNeeded();
  await p.waitForTimeout(200);
  const rect = await card.boundingBox();
  const x = rect.x+rect.width*0.48, y = rect.y+rect.height-25;
  await p.mouse.move(x,y);
  await p.mouse.down();
  for (const dx of [-18,-125,-280]) {
    await p.mouse.move(x+dx,y,{steps:8});
    await p.waitForTimeout(100);
    const metrics = await p.locator("article[inert]").evaluate(el=>{
      const tilt=el.parentElement;
      const box=tilt.parentElement.getBoundingClientRect();
      const [ox,oy]=getComputedStyle(tilt).transformOrigin.split(" ").map(parseFloat);
      return [box.left+ox,box.top+oy,document.querySelector("[data-placeholder]").offsetHeight, String(getSelection())];
    });
    assert.ok(Math.hypot(metrics[0]-x-dx,metrics[1]-y)<=2, JSON.stringify(metrics));
    assert.ok(Math.abs(metrics[2]-rect.height)<1);
    assert.equal(metrics[3],"");
  }
  await p.keyboard.press("Escape");
  await p.mouse.up();
  await p.locator("article[inert]").waitFor({state:"detached"});
  assert.equal(await dialog.count(),0);
  passed.push("Last card body after scrolling, anchor, placeholder, Esc");
  const before = await p.evaluate(()=>scrollY);
  await card.locator("[data-open]").click();
  await dialog.waitFor();
  assert.equal(p.url(),base+"board/task/"+id);
  await p.goBack();
  await dialog.waitFor({state:"detached"});
  await p.waitForTimeout(180);
  assert.equal(await p.evaluate(()=>scrollY),before);
  assert.ok(await card.locator("[data-open]").evaluate(el=>el===document.activeElement));
  await p.goForward();
  await dialog.waitFor();
  await close();
  passed.push("Modal scroll/focus and Back/Forward");
  await go("backlog");
  const search=page("backlog").getByRole("searchbox");
  await search.fill("T-198");
  await go("calendar");
  await go("backlog");
  assert.equal(await search.inputValue(),"T-198");
  await p.locator("[data-board-switch]").click();
  await p.getByRole("menuitemradio",{name:"Mobile"}).click();
  await p.waitForURL(base+"mobile/backlog");
  assert.ok(!(await p.locator("body").innerText()).includes("T-198"));
  await p.goBack();
  await search.waitFor();
  assert.equal(await search.inputValue(),"T-198");
  passed.push("Backlog filter survives navigation, isolated board");
  await p.locator("[data-demo]").click();
  await p.locator("[data-demo-action=reset]").click();
  await page("dashboard").waitFor();
  await go("backlog");
  assert.equal(await search.inputValue(),"");
  passed.push("Reset clears page state");
  assert.deepEqual(errors,[]);
} finally {
  console.log({out,passed,errors});
  await writeFile(out+"/result.json", JSON.stringify({passed,errors},null,2));
  await p.screenshot({path:out+"/last.png"});
  await browser.close();
}
