// Proves the recently added Product Prototype behaviours in a real browser. PARITY_URL overrides the server.
import assert from "node:assert/strict";
import { createRequire } from "node:module";
import { join } from "node:path";

function load(name) {
  for (const from of [new URL("../package.json", import.meta.url), join(process.cwd(), "package.json")]) {
    try { return createRequire(from)(name); } catch (error) { if (error.code !== "MODULE_NOT_FOUND") throw error; }
  }
  throw new Error(`Cannot resolve ${name}; run from docs/component-gallery`);
}
const { chromium } = load("playwright-core");
const base = new URL(process.env.PARITY_URL ?? "http://127.0.0.1:4180").href;
const browser = await chromium.launch();
const failures = [];

const gone = locator => locator.waitFor({ state: "detached", timeout: 10_000 });
const seen = locator => locator.waitFor({ timeout: 10_000 });
const button = (root, name) => root.getByRole("button", { name, exact: typeof name === "string" });
const field = (root, name) => root.getByLabel(name, { exact: typeof name === "string" });
const goHash = (page, route) => page.evaluate(hash => { location.hash = hash; }, "#product/" + route);

async function behaviour(name, route, run) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await context.newPage();
  page.setDefaultTimeout(10_000);
  const errors = [];
  page.on("pageerror", error => errors.push("pageerror: " + error.message));
  page.on("console", message => { if (message.type() === "error") errors.push("console: " + message.text()); });
  try {
    await page.goto(`${base}#product/${route}`, { waitUntil: "domcontentloaded" });
    await seen(page.locator("[data-bell]:visible"));
    await run(page);
    assert.deepEqual(errors, [], "browser errors");
    console.log("PASS " + name);
  } catch (error) {
    failures.push(name);
    console.log(`FAIL ${name}: ${error.message.split("\n").slice(0, 6).join(" | ")}${errors.length ? " || " + errors.join(" | ") : ""}`);
  } finally {
    await context.close();
  }
}

// Edit through the row's own button, save, then check that delete asks: keep first, delete second.
async function editAndDelete(page, row, oldName, newName, label) {
  await button(row(oldName), `Sửa ${oldName}`).click();
  const form = page.locator('[data-automation-form="edit"]');
  await field(form, label).fill(newName);
  await button(form, "Lưu thay đổi").click();
  await gone(form);
  await seen(row(newName));
  await button(row(newName), `Xóa ${newName}`).click();
  const confirm = page.getByRole("group", { name: `Xác nhận xóa ${newName}` });
  await button(confirm, "Giữ lại").click();
  await gone(confirm);
  assert.equal(await row(newName).count(), 1, "kept item disappeared");
  await button(row(newName), `Xóa ${newName}`).click();
  await button(confirm, "Xóa").click();
  await gone(row(newName));
}

await behaviour("automation: edit and delete rule, template, recurring", "automation", async page => {
  const create = page.locator('[data-automation-form="create"]');
  const rows = attribute => name => page.locator(`[${attribute}]`).filter({ hasText: name });
  await field(create, "Tên quy tắc").fill("Parity rule");
  await field(create, "Điều kiện").selectOption({ index: 1 });
  await field(create, "Giá trị").selectOption({ index: 1 });
  await button(create, "Thêm quy tắc").click();
  await editAndDelete(page, rows("data-rule"), "Parity rule", "Parity rule edited", "Tên quy tắc");
  await button(page, "Mẫu task").click();
  await field(create, "Tên mẫu").fill("Parity template");
  await button(create, "Tạo mẫu").click();
  await editAndDelete(page, rows("data-template"), "Parity template", "Parity template edited", "Tên mẫu");
  await button(page, "Lịch lặp").click();
  await field(create, "Tiêu đề công việc lặp").fill("Parity schedule");
  await button(create, "Thêm lịch lặp").click();
  await editAndDelete(page, rows("data-recurring"), "Parity schedule", "Parity schedule edited", "Tiêu đề công việc lặp");
});

await behaviour("custom fields: edit, fixed type, cancel, confirm delete", "board", async page => {
  await button(page, "Trường tùy chỉnh").click();
  const manager = page.locator("[data-custom-fields-manager]");
  await field(manager, "Tên trường").fill("Parity field");
  await button(manager, "Thêm trường").click();
  await button(manager, "Sửa trường Parity field").click();
  assert.equal(await field(manager, "Kiểu dữ liệu").count(), 0, "type is editable");
  await seen(manager.getByText("Kiểu dữ liệu không đổi được:"));
  await field(manager, "Tên trường").fill("Parity renamed");
  await button(manager, "Lưu thay đổi").click();
  await seen(button(manager, "Sửa trường Parity renamed"));
  await button(manager, "Sửa trường Parity renamed").click();
  await field(manager, "Tên trường").fill("discard me");
  await button(manager, "Hủy").click();
  await seen(button(manager, "Thêm trường"));
  assert.equal(await field(manager, "Tên trường").inputValue(), "");
  assert.equal(await field(manager, "Kiểu dữ liệu").count(), 1, "add form lost the type choice");
  await button(manager, "Xóa trường Parity renamed").click();
  await button(manager, "Giữ lại").click();
  await seen(button(manager, "Sửa trường Parity renamed"));
  await button(manager, "Xóa trường Parity renamed").click();
  await button(manager, "Xóa").click();
  await gone(button(manager, "Sửa trường Parity renamed"));
});

await behaviour("timeline: WIP, unscheduled due date, edit dates, start-after-due alert", "timeline", async page => {
  assert.ok(await page.locator("[data-timeline-wip] li").count() > 0, "no WIP badges");
  const unscheduled = page.locator("[data-timeline-unscheduled]");
  const opener = unscheduled.getByRole("button", { name: /^Đặt hạn cho / }).first();
  const id = (await opener.getAttribute("aria-label")).split(" ").at(-1);
  await opener.click();
  const form = page.locator("[data-timeline-edit]").filter({ hasText: id });
  const start = field(form, "Bắt đầu"), due = field(form, "Hạn");
  await start.fill("2026-12-20");
  await due.fill("2026-12-29");
  await button(form, "Lưu").click();
  await gone(button(unscheduled, `Đặt hạn cho ${id}`));
  await due.fill("2026-12-30");
  await button(form, "Lưu").click();
  await page.waitForFunction(() => document.querySelector('[data-timeline-edit] button[type="submit"]')?.disabled);
  await start.fill("2027-01-05");
  await button(form, "Lưu").click();
  await seen(form.getByRole("alert"));
  // The task's own configuration reads saved state, not this form's draft.
  await goHash(page, "board/task/" + id);
  await page.locator("[data-open-task-config]").click();
  const modal = page.locator("[data-task-config-dialog]");
  assert.deepEqual(await modal.locator('input[type="date"]').evaluateAll(inputs => inputs.slice(0, 2).map(input => input.value)),
    ["2026-12-20", "2026-12-30"], "invalid dates were saved");
});

await behaviour("search: short query hint, three characters search", "dashboard", async page => {
  await page.locator("[data-command-trigger]:visible").click();
  const input = page.getByRole("dialog").locator("[cmdk-input]");
  const hint = page.locator("[data-search-hint]");
  for (const query of ["T", "T-"]) {
    await input.fill(query);
    await seen(hint);
    assert.equal(await page.getByRole("option", { name: /T-201/ }).count(), 0, `"${query}" searched tasks`);
  }
  await input.fill("T-2");
  await seen(page.getByRole("option", { name: /T-2\d\d/ }).first());
  await gone(hint);
});

await behaviour("audit export: retry wait appears and clears", "settings/audit", async page => {
  await field(page, "Kịch bản xuất").selectOption("busy");
  const csv = button(page, "CSV");
  await csv.click();
  const wait = page.locator("[data-export-wait]");
  await seen(wait);
  assert.ok(await csv.isDisabled(), "export stays enabled during the wait");
  await gone(wait);
  assert.ok(await csv.isEnabled(), "export stays disabled after the wait");
});

await behaviour("AI chat: disconnect, retry, length limit, new conversation", "board", async page => {
  await page.locator('[data-testid="b7-open-chat"]').click();
  const panel = page.locator('[data-testid="b7-chat-panel"]');
  const input = panel.locator('[data-testid="b7-chat-input"]');
  const send = panel.locator('[data-testid="b7-chat-send"]');
  const asked = panel.locator('[data-testid="b7-chat-msg-user"]');
  const demo = panel.locator("[data-chat-demo]");
  await input.fill("Parity question");
  await button(demo, "Mô phỏng mất kết nối").click();
  assert.ok(await send.isDisabled(), "send enabled while disconnected");
  await input.press("Enter");
  assert.equal(await asked.count(), 0, "Enter sent while disconnected");
  await button(panel, "Kết nối lại").click();
  await seen(panel.locator('[data-chat-connection="connected"]'));
  assert.ok(await send.isEnabled(), "send disabled after reconnect");
  await demo.locator("select").selectOption("AI_CHAT_FAILED");
  await send.click();
  const error = panel.locator('[data-chat-error="AI_CHAT_FAILED"]');
  await seen(error);
  await error.locator("[data-chat-retry]").click();
  await asked.nth(1).waitFor();
  assert.deepEqual(await asked.allInnerTexts(), ["Parity question", "Parity question"]);
  await seen(send); // the stop button gives way to send once the answer finishes
  await input.fill("a".repeat(2000));
  assert.ok(await send.isEnabled(), "2,000 characters rejected");
  await input.fill("a".repeat(2001));
  assert.equal(await panel.locator("[data-chat-count]").innerText(), "2001/2000");
  assert.ok(await send.isDisabled(), "send enabled over the limit");
  await button(panel, "Cuộc trò chuyện mới").click();
  await gone(asked.first());
  assert.equal(await panel.locator('[data-testid^="b7-chat-msg-"]').count(), 0);
});

// Escape, keep editing (text survives), Escape again, discard (dialog closes).
async function guarded(page, surface, typed, value) {
  const prompt = page.locator("[data-unsaved-prompt]");
  await page.keyboard.press("Escape");
  await seen(prompt);
  await button(prompt, "Tiếp tục chỉnh sửa").click();
  await gone(prompt);
  assert.equal(await typed.inputValue(), value, "typed text was lost");
  await page.keyboard.press("Escape");
  await button(prompt, "Bỏ thay đổi").click();
  await gone(prompt);
  await gone(surface);
}

await behaviour("unsaved guard: Configure modal", "board/task/T-201", async page => {
  await page.locator("[data-open-task-config]").click();
  const modal = page.locator("[data-task-config-dialog]");
  const points = modal.getByLabel(/story point/i).first();
  const value = (await points.inputValue()) === "13" ? "8" : "13";
  await points.fill(value);
  await guarded(page, modal, points, value);
  await page.locator("[data-open-task-config]").click();
  assert.notEqual(await points.inputValue(), value, "discarded value was kept");
});

await behaviour("unsaved guard: Task Detail comment", "board/task/T-201", async page => {
  const comment = field(page, "Nội dung bình luận");
  await comment.fill("Parity unsaved comment");
  await guarded(page, page.getByRole("dialog").filter({ hasText: "Chi tiết công việc" }), comment, "Parity unsaved comment");
});

await behaviour("create task: template fills the fields", "board", async page => {
  await button(page, "Tạo chi tiết").click();
  const form = page.locator("[data-create-task-full]");
  await form.locator("[data-create-template]").selectOption({ label: "Bug Report" });
  assert.equal(await field(form, "Mô tả task").inputValue(), "Các bước tái hiện, kết quả mong đợi và thực tế.");
  assert.equal(await field(form, "Ưu tiên").inputValue(), "high");
  assert.equal(await field(form, "Loại việc").inputValue(), "BUG");
  await seen(form.getByText("Thêm sẵn 2 mục checklist"));
});

await behaviour("reports: CFD, durations with P85, burndown unit toggle", "reports", async page => {
  assert.ok(await page.locator("[data-report-cfd] ol > li").count() > 1, "CFD has no days");
  const durations = page.locator("[data-report-duration]");
  assert.equal(await durations.count(), 2);
  for (const text of await durations.allInnerTexts()) assert.match(text, /P85\s+(\d+([.,]\d+)?\s*ngày|—)/);
  const scope = field(page, "Phạm vi sprint");
  const table = page.locator("[data-reports-page] table");
  const values = await scope.locator("option").evaluateAll(options => options.map(option => option.value).filter(Boolean));
  for (const value of values) {
    await scope.selectOption(value);
    if (await table.count()) break;
  }
  await seen(table);
  const points = button(page, "Điểm"), tasks = button(page, "Công việc");
  assert.equal(await points.getAttribute("aria-pressed"), "true");
  const before = await table.locator("tbody").innerText();
  await tasks.click();
  assert.equal(await tasks.getAttribute("aria-pressed"), "true");
  assert.equal(await points.getAttribute("aria-pressed"), "false");
  assert.notEqual(await table.locator("tbody").innerText(), before, "table did not change with the unit");
  await points.click();
  assert.equal(await table.locator("tbody").innerText(), before);
});

await browser.close();
console.log(failures.length ? `${failures.length} behaviour(s) failed` : "All behaviours passed");
process.exitCode = failures.length ? 1 : 0;
