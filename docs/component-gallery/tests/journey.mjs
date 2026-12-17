import { chromium } from "playwright-core";
import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
const browser = await chromium.launch();
const base = process.env.GALLERY_URL || "http://127.0.0.1:4180/";
const out = "evidence/review/" + (process.argv[2] || "after");
const log = [];
try {
  for (const width of [390, 1440]) {
    const p = await browser.newPage({
      viewport: { width, height: width === 390 ? 844 : 900 },
      hasTouch: width === 390,
    });
    const events = [];
    p.on("pageerror", (e) => events.push(e.message));
    p.on("console", (m) => {
      if (["error", "warning"].includes(m.type())) events.push(m.text());
    });
    p.on("request", (r) => {
      if (/^https?:/.test(r.url()) && !r.url().startsWith(base)) events.push("external");
    });
    p.setDefaultTimeout(4000);
    const button = (name) => p.getByRole("button", { name }).first();
    const press = (name) => (width === 390 ? button(name).tap() : button(name).click());
    await p.goto(base + "#flow/board");
    await p.locator("[data-task=T-201]").waitFor();
    if (width === 390) await press("Đổi giao diện");
    const search = p.getByRole("searchbox");
    await search.fill("201");
    const original = p.locator("[data-task=T-201] button").last();
    await original.press("Enter");
    await button("Về bảng Kanban").waitFor();
    assert.equal(await p.locator("h2:focus").count(), 1, "Focus detail heading");
    await press("Về bảng Kanban");
    await original.waitFor();
    await p.waitForTimeout(180);
    const context = {
      filter: await search.inputValue(),
      focus: await original.evaluate((e) => e === document.activeElement),
    };
    await search.fill("");
    await press("Tạo công việc");
    const name = "Đồng bộ thẻ sau khi trở lại mạng";
    await p.locator("dialog[open] input").fill(name);
    await p.keyboard.press("Enter");
    const card = p.locator("[data-task]").filter({ hasText: name });
    const id = await card.getAttribute("data-task");
    await card.locator("select").selectOption("progress");
    await p.locator("[data-column=progress] [data-task=" + id + "]").waitFor();
    await press(name);
    await press(/Hạn chót/);
    await p.locator("[role=dialog]").getByText("22", { exact: true }).first().click();
    await button(/Hạn chót.*22/).waitFor();
    const link = button(/Liên kết PR mẫu/);
    log.push({ width, id, context, canLink: (await link.count()) > 0, events });
    assert.ok(await link.count(), "No PR path for new task");
    await press(/Liên kết PR mẫu/);
    await press(/PR #142/);
    await p.getByText(id + " / PR #142").waitFor();
    await p
      .getByText(/CI #882 thất bại/)
      .first()
      .waitFor();
    await press("Mô phỏng lỗi");
    await press("Thử lại");
    await p.getByText(/Độ tin cậy trung bình/).waitFor();
    await p.locator("main input[type=checkbox]").first().check();
    await press("Thêm vào checklist (1)");
    await press("Xem thông báo");
    await press(new RegExp(id + ".*Đã thêm"));
    await button(/Hạn chót.*22/).waitFor();
    assert.equal(await p.locator("h2:focus").count(), 1, "Focus detail heading");
    await p.getByRole("checkbox").check();
    await press("Về bảng Kanban");
    await original.click();
    await button(/CI #882/).waitFor();
    assert.equal(await p.getByRole("checkbox").count(), 0);
    await press("Hai ngăn");
    await p.locator("[data-sonner-toast]").first().waitFor({ state: "hidden", timeout: 7000 });
    await p.screenshot({ path: out + "/split-" + width + ".png", animations: "disabled" });
    await press("Bản gốc");
    await press(/CI #882/);
    await button("Phân tích bằng AI").waitFor();
    assert.equal(await p.getByRole("checkbox").count(), 0);
    assert.deepEqual(events, []);
    assert.deepEqual(context, { filter: "201", focus: true });
    log.at(-1).completed = true;
    await p.close();
  }
} finally {
  await browser.close();
  await writeFile(out + "/journey.json", JSON.stringify(log, null, 2));
}
