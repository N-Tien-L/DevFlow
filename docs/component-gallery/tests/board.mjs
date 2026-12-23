import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";

const browser = await chromium.launch();
const results = [];
try {
  for (const port of process.env.DEVFLOW_GALLERY_PORT ? [Number(process.env.DEVFLOW_GALLERY_PORT)] : [4182, 4183]) {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    page.setDefaultTimeout(5000);
    const errors = [];
    page.on("pageerror", (e) => errors.push(e.message));
    page.on("console", (m) => {
      if (m.type() === "error") errors.push(m.text());
    });
    const board = page.locator("#kibo");
    const card = (id) => board.locator('[data-task="T-' + id + '"]');
    const handle = (id) => card(id).locator("button").first();
    const lane = (c) => board.locator('[data-column="' + c + '"]');
    const ids = () => board.locator("[data-task]").evaluateAll((nodes) => nodes.map((n) => n.dataset.task));
    const column = (id) => card(id).evaluate((n) => n.closest("[data-column]").dataset.column);
    await page.goto("http://127.0.0.1:" + port + "/#kibo");
    await handle(201).waitFor();
    await page.evaluate(() => document.fonts.ready.then(() => {}));
    const all = (await ids()).sort();
    assert.equal(new Set(all).size, 15);
    const center = async (l) => {
      const b = await l.boundingBox();
      return [b.x + b.width / 2, b.y + b.height / 2];
    };
    async function drag(to, cancel = false) {
      await handle(201).scrollIntoViewIfNeeded();
      await page.waitForTimeout(180);
      await page.mouse.move(...(await center(handle(201))));
      await page.mouse.down();
      await page.mouse.move(...(to ? await center(to) : [2, 2]), { steps: 14 });
      if (cancel) await page.keyboard.press("Escape");
      await page.mouse.up();
      await page.waitForTimeout(120);
      assert.deepEqual((await ids()).sort(), all);
      assert.deepEqual(errors, []);
    }
    for (const [target, expected] of [
      [204, "progress"],
      [181, "review"],
      [198, "backlog"],
    ]) {
      await drag(handle(target));
      assert.equal(await column(201), expected);
    }
    await drag(handle(198));
    assert.ok((await ids()).indexOf("T-201") > (await ids()).indexOf("T-198"));
    await drag(null);
    await drag(handle(181), true);
    assert.equal(await column(201), "backlog");
    const key = async (k) => handle(201).press(k);
    await key("Space");
    await key("ArrowRight");
    await key("Escape");
    assert.equal(await column(201), "backlog");
    await key("Space");
    await key("ArrowRight");
    await key("Space");
    assert.equal(await column(201), "progress");
    while (await lane("review").locator("select").count())
      await lane("review").locator("select").first().selectOption("done");
    await drag(lane("review"));
    assert.equal(await column(201), "review");
    for (const c of ["backlog", "progress", "review", "done"]) {
      assert.equal(
        Number(await lane(c).locator("h3 span").last().textContent()),
        await lane(c).locator("[data-task]").count(),
      );
    }
    assert.deepEqual(errors, []);
    results.push({
      port,
      chromium: browser.version(),
      cases: "T-204 T-181 same-column outside Escape keyboard empty count",
      cards: all.length,
      root: await page.locator("#root").evaluate((n) => n.childElementCount),
      errors,
    });
    console.log(results.at(-1));
    await page.close();
  }
  await writeFile(process.env.DEVFLOW_BOARD_REPORT ?? "evidence/board.json", JSON.stringify(results, null, 2),
    process.env.DEVFLOW_BOARD_REPORT ? { flag: "wx" } : undefined);
} finally {
  await browser.close();
}
