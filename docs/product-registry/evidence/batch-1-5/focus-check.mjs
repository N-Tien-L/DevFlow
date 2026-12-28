import assert from "node:assert/strict";
import {
  atRoute,
  browserIssues,
  desktop,
  insideDialog,
  mobile,
  openProduct,
  productUrl,
  setAppearance,
  settle,
  withBrowser,
  withPage,
} from "../../../component-gallery/tests/product-harness.mjs";

await withBrowser(async (browser) => {
  for (const viewport of [
    desktop,
    { width: 1280, height: 720 },
    { width: 768, height: 1024 },
    mobile,
  ]) {
    for (const lang of ["vi", "en"])
      for (const theme of ["light", "dark"]) {
        const session = {};
        await withPage(
          browser,
          session,
          { viewport, hasTouch: viewport.width <= 768 },
          async (page) => {
            await openProduct(page);
            await setAppearance(page, { lang, theme });
            const route = "dashboard/task/T-201";
            await page.evaluate(
              (hash) => {
                location.hash = hash;
              },
              new URL(productUrl(route)).hash,
            );
            await atRoute(page, route);
            await page
              .locator('[role="dialog"] [data-detail="original"]')
              .waitFor();
            await settle(page);
            for (const key of ["Shift+Tab", "Tab", "Shift+Tab"])
              await insideDialog(page, key, 35);
            await page.keyboard.press("Escape");
            await atRoute(page, "dashboard");
            await page.getByRole("dialog").waitFor({ state: "hidden" });
          },
        );
        assert.deepEqual(browserIssues(session.browser), []);
        console.log(
          JSON.stringify({
            width: viewport.width,
            lang,
            theme,
            result: "PASS",
          }),
        );
      }
  }
});
