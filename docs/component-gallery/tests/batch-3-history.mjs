import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { openProduct, atRoute, demo, setAppearance } from "./product-harness.mjs";

const browser = await chromium.launch();
try {
  for (const [width, height, lang, theme] of [[1440, 900, "en", "light"], [390, 844, "vi", "dark"]]) {
    const page = await browser.newPage({ viewport: { width, height }, hasTouch: width === 390 });
    page.setDefaultTimeout(6000);
    page.setDefaultNavigationTimeout(6000);
    const t = (vi, en) => lang === "vi" ? vi : en;
    const link = page.getByRole("link", { name: t("Cài đặt workspace", "Workspace settings"), exact: true });
    await openProduct(page, "settings");
    await setAppearance(page, { lang, theme });
    await link.click();
    await atRoute(page, "settings/general");
    const name = page.getByLabel(t("Tên workspace", "Workspace name"), { exact: true });
    const board = page.getByLabel(t("Bảng mặc định", "Default board"), { exact: true });
    const length = await page.evaluate(() => history.length);
    const dialogs = [];
    let accept = false;
    page.on("dialog", async dialog => {
      dialogs.push(dialog.type());
      await (accept ? dialog.accept() : dialog.dismiss());
    });
    await name.fill("Preview Platform");
    await board.selectOption("mobile");
    for (let index = 0; index < 2; index++) {
      await page.goBack();
      await atRoute(page, "settings/general");
      assert.equal(await name.inputValue(), "Preview Platform");
      assert.equal(await board.inputValue(), "mobile");
      assert.equal(dialogs.length, index + 1);
    }
    accept = true;
    await page.goBack();
    await atRoute(page, "settings");
    await page.goForward();
    await atRoute(page, "settings/general");
    assert.equal(await name.inputValue(), "DevFlow");
    assert.notEqual(await board.inputValue(), "mobile");
    await name.fill("Preview Platform");
    await page.getByRole("button", { name: t("Lưu thay đổi", "Save changes") }).click();
    await page.goBack();
    await atRoute(page, "settings");
    await page.goForward();
    await atRoute(page, "settings/general");
    assert.equal(await name.inputValue(), "Preview Platform");
    assert.deepEqual(dialogs, ["confirm", "confirm", "confirm"]);
    assert.equal(await page.evaluate(() => history.length), length);
    await page.getByRole("link", { name: t("Cài đặt", "Settings"), exact: true }).click();
    await page.goBack();
    await atRoute(page, "settings/general");
    await name.fill("Forward draft");
    assert.equal(await page.evaluate(() => dispatchEvent(new Event("beforeunload", { cancelable: true }))), false);
    accept = false;
    await page.goForward();
    await atRoute(page, "settings/general");
    assert.equal(await name.inputValue(), "Forward draft");
    assert.equal(dialogs.length, 4);
    await demo(page, "role");
    await page.getByRole("alert").filter({ hasText: "403" }).waitFor();
    assert.equal(await name.count(), 0);
    assert.equal(dialogs.length, 4);
    assert.equal(await page.evaluate(() => dispatchEvent(new Event("beforeunload", { cancelable: true }))), true);
    await page.close();
    console.log(width, lang, theme, "PASS dirty Back, dismiss, accept, Forward and saved Back");
  }
} finally {
  await browser.close();
}
