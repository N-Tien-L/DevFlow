import assert from "node:assert/strict";
import { chromium } from "playwright-core";
import { setAppearance } from "./product-harness.mjs";

const browser = await chromium.launch();
try {
  const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
  page.setDefaultTimeout(5000);
  await page.goto("http://127.0.0.1:4180/#batch-3/platform");
  await setAppearance(page, { lang: "en", theme: "light" });
  const review = page.locator("[data-board-review]");
  const link = name => review.getByRole("link", { name, exact: true });
  const button = name => review.getByRole("button", { name, exact: true });
  const field = name => review.getByLabel(name, { exact: true });
  const alert = text => review.getByRole("alert").filter({ hasText: text }).waitFor();
  const errorCode = code => review.getByRole("alert").locator(`[data-error-code="${code}"]`).waitFor();
  const confirm = async () => {
    await button("Preview").click();
    await page.getByRole("dialog").getByRole("button", { name: "Confirm", exact: true }).click();
  };

  await review.getByText("Board settings", { exact: true }).click();
  await field("Board name").fill("Platform Review");
  await button("Save board").click();
  await review.getByRole("heading", { name: "Platform Review" }).waitFor();
  await button("Add column").click();
  await field("Column name").fill("Temporary");
  await button("Save column").click();
  await button("Edit Temporary").click();
  await field("Column name").fill("QA");
  await field("Status").selectOption("IN_REVIEW");
  await field("Soft WIP limit").fill("1");
  await button("Save column").click();
  await button("Move up QA").click();
  assert.deepEqual(await review.locator("details ol strong").allTextContents(), ["Backlog", "In progress", "In review", "QA", "Done"]);
  await button("Delete column Backlog").click();
  await errorCode("COLUMN_NOT_EMPTY");

  await button("List").click();
  await field("T-201").check();
  await field("T-198").check();
  await field("Bulk action").selectOption("move");
  await field("Destination column").selectOption({ label: "QA" });
  await confirm();
  await review.getByText("T-198 · WIP_EXCEEDED").waitFor();
  await button("Delete column QA").click();
  await errorCode("COLUMN_NOT_EMPTY");

  await field("Find tasks").fill("T-201");
  await field("Sort").selectOption("key");
  await field("Order").selectOption("desc");
  await button("Simulate due-date update").click();
  assert.equal(await field("Find tasks").inputValue(), "T-201");
  assert.equal(await field("Order").inputValue(), "desc");
  await review.getByText("Filter presets", { exact: true }).click();
  await field("Preset name").fill("Platform key");
  await field("Preset scope").selectOption("BOARD");
  await button("Save preset").click();
  await field("Find tasks").fill("irrelevant");
  await button("Platform key · BOARD").click();
  assert.equal(await field("Find tasks").inputValue(), "T-201");

  await button("Select page").click();
  await field("Bulk action").selectOption("assign");
  await field("Assign to").selectOption("XL");
  await confirm();
  await review.getByText("T-201 · Succeeded").waitFor();
  await button("Select page").click();
  await field("Bulk action").selectOption("priority");
  await field("New priority").selectOption("urgent");
  await confirm();
  await review.getByText(/Platform Review · (Khẩn cấp|Urgent)/).waitFor();

  await button("Archive board").click();
  await page.locator('[data-review-task="T-201"]').click();
  await review.getByRole("status").filter({ hasText: "Read only" }).waitFor();
  await review.getByRole("heading", { name: /^T-201/ }).waitFor();
  await link("Open board").click();
  await review.getByText("Board settings", { exact: true }).click();
  await button("Restore board").click();
  await field("Type the exact board name to delete").fill("platform review");
  assert.ok(await button("Delete board").isDisabled());
  await field("Type the exact board name to delete").fill("Platform Review");
  await button("Delete board").click();
  await review.getByRole("heading", { name: "Mobile" }).waitFor();
  await page.evaluate(() => { location.hash = "#batch-3/platform/T-201"; });
  await alert("Board no longer available");

  await link("Mobile").click();
  await button("List").click();
  await button("Select page").click();
  await button("Preview").click();
  const modal = page.getByRole("dialog");
  await modal.getByLabel("Simulate permission on submit").selectOption("none");
  await modal.getByRole("button", { name: "Confirm", exact: true }).click();
  await errorCode("NOT_FOUND");
  assert.equal(await review.locator("[data-review-task]").count(), 0);
  await link("Design").click();
  assert.equal(await review.getByRole("link", { name: "Mobile", exact: true }).count(), 0);
  await review.getByRole("heading", { name: "Design" }).waitFor();
  console.log("PASS board settings, WIP, presets, all bulk variants across Batch 3 browser tests, archive deep link, deletion and permission loss");
} finally {
  await browser.close();
}
