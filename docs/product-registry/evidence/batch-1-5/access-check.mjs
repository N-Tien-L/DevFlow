import assert from "node:assert/strict";
import {
  withBrowser,
  withPage,
  openProduct,
  setAppearance,
  settle,
  insideDialog,
  focusIs,
  browserIssues,
} from "../../../component-gallery/tests/product-harness.mjs";
await withBrowser(async (browser) => {
  for (const [width, height, scale] of [
    [1440, 900, 1],
    [390, 844, 1],
    [720, 450, 2],
    [640, 360, 2],
  ])
    for (const lang of ["vi", "en"]) {
      const session = {};
      await withPage(
        browser,
        session,
        {
          viewport: { width, height },
          deviceScaleFactor: scale,
          reducedMotion: "reduce",
        },
        async (page) => {
          await openProduct(page, "backlog");
          await setAppearance(page, {
            lang,
            theme: lang === "vi" ? "light" : "dark",
          });
          const checks = page.locator("main table [role=checkbox]");
          await checks.first().waitFor();
          await settle(page);
          const hit = [];
          for (const el of await checks.all()) {
            await el.evaluate((n) =>
              n.scrollIntoView({
                block: "center",
                inline: "center",
                behavior: "instant",
              }),
            );
            await settle(page);
            hit.push(
              await el.evaluate((n) => {
                const b = n.getBoundingClientRect(),
                  x = b.x + b.width / 2,
                  y = b.y + b.height / 2;
                const hits = (x, y) =>
                  n.contains(document.elementFromPoint(x, y));
                let w = 0,
                  h = 0;
                for (let i = -30; i <= 30; i++) {
                  if (hits(x + i, y)) w++;
                  if (hits(x, y + i)) h++;
                }
                return [w, h];
              }),
            );
          }
          assert.ok(
            hit.length >= 6 && hit.every(([w, h]) => w >= 24 && h >= 24),
            JSON.stringify(hit),
          );
          const profile = page.locator("[data-profile]:visible");
          for (const key of ["profile", "bell", "command-trigger"]) {
            const trigger = page.locator("[data-" + key + "]:visible").first();
            assert.ok(await trigger.getAttribute("title"));
            assert.ok(
              (await trigger.getAttribute("aria-label")).includes(
                await trigger.getAttribute("title"),
              ),
            );
          }
          await profile.press("Enter");
          const menu = page.getByRole("menu");
          await menu.waitFor();
          await page.keyboard.press("ArrowDown");
          assert.ok(
            await menu.evaluate((n) => n.contains(document.activeElement)),
          );
          const menuTree = await menu.ariaSnapshot();
          assert.match(menuTree, /menuitem/);
          await page.keyboard.press("Escape");
          await menu.waitFor({ state: "hidden" });
          await focusIs(profile);
          await page.evaluate(() => {
            location.hash = "#product/dashboard/task/T-201";
          });
          const modal = page.getByRole("dialog");
          await modal.locator('[data-detail="original"]').waitFor();
          await settle(page);
          const tree = await modal.ariaSnapshot();
          assert.match(tree, /dialog .*T-201/);
          assert.match(tree, /heading/);
          await insideDialog(page, "Shift+Tab", 3);
          await insideDialog(page, "Tab", 4);
          const overflow = await page.evaluate(
            () => document.documentElement.scrollWidth - innerWidth,
          );
          assert.ok(overflow <= 0);
          await page.keyboard.press("Escape");
          await modal.waitFor({ state: "hidden" });
          // A deep link can arrive while the closing menu restores focus.
          await profile.press("Enter");
          await menu.waitFor();
          await page.keyboard.press("Escape");
          await page.evaluate(() => {
            location.hash = "#product/dashboard/task/T-201";
          });
          await modal.locator('[data-detail="original"]').waitFor();
          await settle(page);
          await insideDialog(page, "Shift+Tab", 1);
          await page.keyboard.press("Escape");
          await modal.waitFor({ state: "hidden" });
          console.log(
            JSON.stringify({
              width,
              scale,
              lang,
              hit,
              overflow,
              immediateMenuToTask: true,
              menu: true,
              dialog: true,
            }),
          );
        },
      );
      assert.deepEqual(browserIssues(session.browser), []);
    }
});
