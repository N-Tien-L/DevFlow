#!/usr/bin/env node
import assert from "node:assert/strict";
import {
  atRoute, browserIssues, button, card, demo, dialog, focusIs, go, insideDialog, makeRun, mobile,
  nav, noticeRows, openProduct, setAppearance, settle, unread, withBrowser, withPage,
} from "./product-harness.mjs";

const task = "T-201";
const ownership = (page) => page.locator("[data-ownership]:visible");
const analysis = (page) => page.locator("[data-analysis]:visible");
const detail = (page) => dialog(page).locator("[data-detail]");
const main = (page) => page.getByRole("main");
const drawer = (page) => page.locator("[data-mobile-nav]:visible");
const toast = (page, text) => page.locator("[data-sonner-toast]").filter({ hasText: text }).first();
const bell = (page) => page.locator("[data-bell]:visible");
const search = (page) => main(page).getByRole("searchbox");
const bodyText = (page, text) => main(page).getByText(text).first();

async function closeDetail(page, source, opener) {
  await page.keyboard.press("Escape");
  await atRoute(page, source);
  await detail(page).waitFor({ state: "hidden" });
  if (opener) await focusIs(opener);
}

async function assignDue(page, day) {
  const iso = `2026-12-${String(day).padStart(2, "0")}`;
  await detail(page).locator("[data-open-task-config]").click();
  const config = page.locator("[data-task-config-dialog]:visible");
  await config.waitFor();
  const dueInput = config.getByLabel(/^(Hạn chót|Due)$/);
  await dueInput.fill(iso);
  await button(config, /^(Lưu thuộc tính|Save fields)$/).click();
  await page.keyboard.press("Escape");
  await config.waitFor({ state: "hidden" });
  await detail(page).locator("[data-task-meta-summary]").filter({ hasText: new RegExp(`\\b${day}[ /]`) }).waitFor();
}

async function createTask(page, title) {
  await button(main(page), /Tạo công việc|New task/).click();
  await dialog(page).getByRole("textbox", { name: /Tiêu đề|Title/ }).fill(title);
  await button(dialog(page), /^(Tạo|Create)$/).click();
  const newCard = page.locator("[data-task]:visible").filter({ hasText: title });
  await newCard.waitFor();
  const id = await newCard.getAttribute("data-task");
  assert.match(id, /^T-\d+$/);
  assert.notEqual(id, task);
  return id;
}

async function pressedDay(page, day) {
  const date = page.locator(`.month-cell[aria-label^="${day} "]:visible`);
  await date.click();
  assert.equal(await date.getAttribute("aria-pressed"), "true");
  return date;
}

async function morning(page, step) {
  await step("Dashboard bell to CI #882 with read badge and STOMP evidence", async () => {
    await openProduct(page);
    await page.locator('[data-dashboard="c"]').waitFor();
    const before = await unread(page);
    assert.ok(before > 0);
    await bell(page).click();
    const quickNotice = page.locator('[data-notice-id="8"]').filter({ hasText: /CI #882.*PR #142/ });
    await quickNotice.click();
    await atRoute(page, "triage/142");
    await main(page).getByRole("heading", { name: /CI #882 thất bại|CI #882 failed/ }).waitFor();
    await settle(page);
    assert.equal(await unread(page), before - 1);
    await bodyText(page, /Nhật ký kết nối STOMP|STOMP connection log/).click();
    await bodyText(page, "AssertionError: column mismatch").waitFor();
    await bodyText(page, /refreshBoard\(\) → backlog/).waitFor();
  });
  await step("Claim failure, request help and hand off to another actor", async () => {
    await button(ownership(page), "Nhận xử lý").click();
    const viewTask = button(main(page), "Xem công việc");
    await viewTask.click();
    await atRoute(page, `triage/142/task/${task}`);
    await detail(page).locator("dt").filter({ hasText: /Phụ trách|Assignees?/ }).locator("+ dd")
      .locator("span").last().getByText("TL", { exact: true }).waitFor();
    await closeDetail(page, "triage/142", viewTask);
    await button(ownership(page), "Yêu cầu hỗ trợ").click();
    await ownership(page).getByLabel("Chọn thành viên").selectOption("AL");
    await button(ownership(page), "Gửi yêu cầu").click();
    await ownership(page).getByText(/Đã nhờ hỗ trợ.*Anh Ly/).waitFor();
    await button(ownership(page), "Chuyển giao").click();
    await ownership(page).getByLabel("Chọn thành viên").selectOption("TL");
    await button(ownership(page), "Đề nghị chuyển giao").click();
    await ownership(page).getByText(/Chờ Tien Lam xác nhận.*Xuan Le vẫn phụ trách/).waitFor();
    await button(ownership(page), "Đồng ý nhận").waitFor({ state: "hidden" });
    await page.locator("[data-demo]").click();
    const actor = page.locator("[data-demo-actor]");
    assert.equal(await actor.inputValue(), "XL");
    await actor.selectOption("TL");
    await button(ownership(page), "Đồng ý nhận").click();
    await ownership(page).locator("strong").getByText("Tien Lam", { exact: true }).waitFor();
  });
  await step("AI analysis, timeout, retry, diff, and exactly one accepted item", async () => {
    await button(analysis(page), "Phân tích bằng AI").click();
    await button(analysis(page), "Đang phân tích…").waitFor();
    await analysis(page).getByText(/Độ tin cậy trung bình/).waitFor();
    await demo(page, "timeout");
    await atRoute(page, "triage/142");
    await analysis(page).getByRole("alert").filter({ hasText: /quá thời gian/ }).waitFor();
    await button(analysis(page), "Thử lại").click();
    await analysis(page).getByText(/Độ tin cậy trung bình/).waitFor();
    await analysis(page).getByText("Sau", { exact: true }).waitFor();
    await button(analysis(page), "Xem liền mạch").click();
    await button(analysis(page), "Xem cạnh nhau").click();
    await analysis(page).getByRole("checkbox").first().check();
    await button(analysis(page), "Thêm vào checklist (1)").click();
  });
  await step("Open checklist notice, verify task and preserve inbox context", async () => {
    await button(analysis(page), "Xem thông báo").click();
    await atRoute(page, "notifications");
    await search(page).fill("checklist");
    const row = noticeRows(page).filter({ hasText: /Đã thêm vào checklist/ }).filter({ hasText: task }).first();
    await row.click();
    const preview = button(main(page), "Xem công việc");
    await preview.click();
    await atRoute(page, `notifications/task/${task}`);
    const checklist = detail(page).getByRole("group", { name: "Danh sách kiểm tra từ AI" });
    await checklist.waitFor();
    assert.equal(await checklist.getByRole("checkbox").count(), 1);
    assert.notEqual(await detail(page).getByText(/PR #142/).count(), 0);
    const assignee = detail(page).locator("dt").filter({ hasText: /Phụ trách|Assignees?/ }).locator("+ dd").locator("span").last();
    assert.equal(await assignee.textContent(), "TL");
    await closeDetail(page, "notifications", preview);
    assert.equal(await search(page).inputValue(), "checklist");
    await page.goForward({ waitUntil: "commit" });
    await atRoute(page, `notifications/task/${task}`);
    await detail(page).waitFor();
    await page.goBack({ waitUntil: "commit" });
    await atRoute(page, "notifications");
    await detail(page).waitFor({ state: "hidden" });
  });
  await step("CI fails then passes with matching history, inbox, dashboard and badges", async () => {
    await go(page, "triage");
    await page.locator('[data-pr="142"]').click();
    await button(ownership(page), "Chờ CI xác nhận").click();
    await demo(page, "fail");
    await main(page).getByRole("heading", { name: /CI #883 thất bại/ }).waitFor();
    await button(ownership(page), "Chờ CI xác nhận").click();
    await demo(page, "pass");
    await main(page).getByRole("heading", { name: /CI #884 đạt/ }).waitFor();
    await ownership(page).getByText(/Lịch sử xử lý/).click();
    await ownership(page).getByText(/CI #883 thất bại, tiếp tục sửa/).waitFor();
    await ownership(page).getByText(/CI #884 đạt, đã giải quyết/).waitFor();
    await page.keyboard.press("Escape");
    await go(page, "dashboard");
    await bodyText(page, /CI #884 (đạt|đã giải quyết)/).waitFor();
    await bodyText(page, /1 mục đã thêm vào checklist/).waitFor();
    await go(page, "notifications");
    await search(page).fill("");
    await noticeRows(page).filter({ hasText: /CI #883 thất bại/ }).waitFor();
    await noticeRows(page).filter({ hasText: /CI #884 đạt/ }).waitFor();
    const inboxBadge = button(main(page), /Chưa đọc · \d+/);
    assert.equal(Number((await inboxBadge.textContent()).match(/\d+/)?.[0]), await unread(page));
  });
}

async function planning(page, step) {
  const title = "QA · Synchronize the offline board";
  const backlog = page.locator('[data-product-page="backlog"]:visible');
  const backlogFilter = backlog.getByRole("searchbox");
  let id;
  await step("Create an unrelated card and move it using a pointer drag", async () => {
    await openProduct(page, "board");
    id = await createTask(page, title);
    const source = card(page, id);
    const lane = page.locator('[data-column="progress"]:visible');
    await source.scrollIntoViewIfNeeded();
    const from = await source.boundingBox();
    const to = await lane.boundingBox();
    // Start on the card border padding, away from the open and move buttons.
    const point = { x: from.x + 6, y: from.y + 22 };
    await page.mouse.move(point.x, point.y);
    await page.mouse.down();
    await page.mouse.move(point.x + 12, point.y, { steps: 4 });
    const overlay = page.locator("article[inert]:visible");
    await overlay.waitFor();
    const target = { x: to.x + to.width / 2, y: point.y + 12 };
    await page.mouse.move(target.x, target.y, { steps: 12 });
    const gap = lane.locator("[data-placeholder]");
    await gap.waitFor();
    assert.ok(Math.abs((await gap.boundingBox()).height - from.height) <= 1, "Drop placeholder height differs from card");
    const anchor = await overlay.evaluate((el) => {
      const tilt = el.parentElement;
      const frame = tilt.parentElement.getBoundingClientRect();
      const [x, y] = getComputedStyle(tilt).transformOrigin.split(" ").map(parseFloat);
      return { x: frame.left + x, y: frame.top + y, rotate: getComputedStyle(tilt).rotate, selection: getSelection().toString() };
    });
    assert.equal(anchor.selection, "");
    assert.ok(Math.abs(parseFloat(anchor.rotate)) > 0 && Math.abs(parseFloat(anchor.rotate)) <= 10, "Drag preview should tilt slightly");
    assert.ok(Math.hypot(anchor.x - target.x, anchor.y - target.y) <= 3, "Drag preview left its grab point");
    await page.mouse.up();
    await lane.locator(`[data-task="${id}"]`).waitFor();
    await atRoute(page, "board");
    assert.equal(await detail(page).count(), 0);
  });
  await step("Open from card body, set deadline and find the same card in filtered backlog", async () => {
    const opener = card(page, id).locator("[data-open]");
    await card(page, id).click({ position: { x: 6, y: 22 } });
    await atRoute(page, `board/task/${id}`);
    await assignDue(page, 22);
    assert.equal(await detail(page).getByText(/PR #142/).count(), 0);
    await closeDetail(page, "board", opener);
    await go(page, "backlog");
    await backlog.getByRole("table").waitFor();
    await backlogFilter.fill(title);
    assert.equal(await backlogFilter.inputValue(), title);
    const row = backlog.getByRole("row").filter({ hasText: title });
    await row.getByText(id, { exact: true }).waitFor();
    await row.getByText(/Đang làm|In progress/).waitFor();
    await row.getByText(/\b22[ /]/).waitFor();
    const titleButton = button(row, new RegExp(title));
    await titleButton.click();
    await atRoute(page, `backlog/task/${id}`);
    await closeDetail(page, "backlog", titleButton);
    assert.equal(await backlogFilter.inputValue(), title, "Backlog lost its filter when detail closed");
  });
  await step("Find the task in Planning, edit its date and restore calendar day and scroll", async () => {
    await go(page, "calendar");
    const day = await pressedDay(page, 22);
    const opener = button(main(page), new RegExp(`^${id}\\b`));
    await opener.scrollIntoViewIfNeeded();
    await settle(page);
    const before = await page.evaluate(() => window.scrollY);
    await opener.click();
    await atRoute(page, `calendar/task/${id}`);
    const editedTitle = `${title} · Verified in Planning`;
    await detail(page).locator("[data-edit-title]").click();
    await detail(page).getByRole("textbox", { name: "Tiêu đề công việc" }).fill(editedTitle);
    await button(detail(page), "Lưu tiêu đề").click();
    await detail(page).getByRole("heading", { name: editedTitle, exact: true }).waitFor();
    await closeDetail(page, "calendar", opener);
    assert.equal(await day.getAttribute("aria-pressed"), "true");
    assert.ok(Math.abs(await page.evaluate(() => window.scrollY) - before) <= 2, "Calendar scroll changed");
    await opener.click();
    await atRoute(page, `calendar/task/${id}`);
    await detail(page).getByRole("heading", { name: editedTitle, exact: true }).waitFor();
    await assignDue(page, 23);
    await closeDetail(page, "calendar");
    await pressedDay(page, 23);
    await opener.waitFor();
    await button(main(page), "Sprint").click();
    await atRoute(page, "sprint");
    await page.locator(`[data-schedule="${id}"]:visible`).waitFor();
  });
  await step("Backlog retains the filter across detail and Planning navigation", async () => {
    await go(page, "backlog");
    assert.equal(await backlogFilter.inputValue(), title, "Backlog lost its filter during Planning navigation");
  });
}

async function keyboardSettings(page, step) {
  await step("Keyboard command search, focus trap, input shortcut and IME guard", async () => {
    await openProduct(page);
    await setAppearance(page, { lang: "en", theme: "dark" });
    await page.keyboard.press("Control+k");
    const command = dialog(page);
    const query = command.locator('input:not([type="hidden"])');
    await query.waitFor();
    await focusIs(query);
    await query.pressSequentially(task);
    await command.getByRole("option", { name: new RegExp(task) }).first().waitFor();
    await page.keyboard.press("ArrowDown");
    await page.keyboard.press("Enter");
    await atRoute(page, `dashboard/task/${task}`);
    await detail(page).waitFor();
    await insideDialog(page, "Tab", 12);
    await insideDialog(page, "Shift+Tab", 12);
    const editor = detail(page).getByRole("textbox", { name: "Comment body" });
    await editor.focus();
    await page.keyboard.press("Control+k");
    await focusIs(editor);
    assert.equal(await dialog(page).count(), 1);
    await closeDetail(page, "dashboard");
    await go(page, "board");
    const boardQuery = main(page).getByRole("searchbox");
    await boardQuery.focus();
    await page.keyboard.press("n");
    assert.equal(await boardQuery.inputValue(), "n");
    assert.equal(await dialog(page).count(), 0);
    await boardQuery.fill("201");
    await boardQuery.blur();
    // Synthetic composing event checks shortcut guards. Native IME candidate UI needs manual verification.
    await page.evaluate(() => document.body.dispatchEvent(
      new KeyboardEvent("keydown", { key: "n", isComposing: true, bubbles: true, cancelable: true }),
    ));
    assert.equal(await dialog(page).count(), 0);
  });
  await step("Switch board and workspace without leaking tasks, notices or filters", async () => {
    const pickScope = async (trigger, label, route) => {
      await page.locator(`[${trigger}]:visible`).press("Enter");
      await page.getByRole("menuitemradio", { name: label, exact: true }).press("Enter");
      await atRoute(page, route);
    };
    const originalBadge = await unread(page);
    await pickScope("data-board-switch", "Mobile", "mobile/board");
    await card(page, "T-301").waitFor();
    assert.equal(await search(page).inputValue(), "");
    await card(page, task).waitFor({ state: "hidden" });
    assert.equal(await unread(page), 0);
    await bell(page).click();
    await page.getByText("No notifications yet.", { exact: true }).waitFor();
    assert.equal(await page.getByRole("button", { name: /CI #882.*PR #142/ }).count(), 0);
    await page.keyboard.press("Escape");
    await pickScope("data-workspace", "Studio", "studio/board");
    await main(page).getByRole("heading", { name: "Design", exact: true }).waitFor();
    await card(page, "T-301").waitFor({ state: "hidden" });
    await card(page, task).waitFor({ state: "hidden" });
    assert.equal(await unread(page), 0);
    await pickScope("data-workspace", "DevFlow", "board");
    await card(page, task).waitFor();
    assert.equal(await search(page).inputValue(), "201");
    assert.equal(await unread(page), originalBadge);
  });
  await step("Persist notification preferences, suppress and receive a mention, restrict member mutations", async () => {
    await go(page, "settings");
    const settings = page.locator("[data-settings]:visible");
    const section = (id) => settings.locator(`[data-section="${id}"]`).click();
    await section("preferences");
    const mention = settings.getByLabel(/Mention.*In-app/i);
    const initial = await unread(page);
    await mention.uncheck();
    await button(settings, "Save changes").click();
    await demo(page, "mention");
    await toast(page, /Mentions muted/).waitFor();
    assert.equal(await unread(page), initial);
    await go(page, "dashboard");
    await go(page, "settings");
    assert.equal(await mention.isChecked(), false);
    await mention.check();
    await button(settings, "Save changes").click();
    await demo(page, "mention");
    await toast(page, /New mention received/).waitFor();
    assert.equal(await unread(page), initial + 1);
    await go(page, "notifications");
    await noticeRows(page).filter({ hasText: /Xuan Le asked you to check shortcuts/ }).waitFor();
    await go(page, "settings");
    await demo(page, "role");
    await section("channels");
    await settings.getByText("Only workspace owners and admins can view these settings.").waitFor();
    assert.equal(await settings.locator("[data-webhook-panel]").count(), 0);
    await section("members");
    await button(settings, /Invite member/).waitFor({ state: "hidden" });
    await section("repos");
    await settings.getByText("Only workspace owners and admins can view these settings.").waitFor();
    assert.equal(await settings.getByTestId("b6-repo-connections").count(), 0);
    await button(settings, "Connect repository").waitFor({ state: "hidden" });
    await demo(page, "role");
    await section("members");
    await button(settings, /Invite member/).waitFor();
  });
}

async function keyboardDrag(page, step) {
  await step("Reduced motion, keyboard move, Escape cancellation and focus", async () => {
    await openProduct(page, "board");
    assert.ok(await page.evaluate(() => matchMedia("(prefers-reduced-motion: reduce)").matches));
    const drag = button(card(page, task), /Kéo thẻ T-201/);
    await drag.press("Space");
    assert.equal(await drag.getAttribute("aria-pressed"), "true");
    await drag.press("ArrowLeft");
    await drag.press("Escape");
    assert.equal(await drag.getAttribute("aria-pressed"), "false");
    await page.locator(`[data-column="review"] [data-task="${task}"]`).waitFor();
    await focusIs(drag);
    await drag.press("Space");
    await drag.press("ArrowLeft");
    await drag.press("Space");
    await page.locator(`[data-column="progress"] [data-task="${task}"]`).waitFor();
    await focusIs(drag);
    await atRoute(page, "board");
  });
}

async function touch(page, step) {
  await step("Touch opens drawer, Escape returns focus, and touch opens task", async () => {
    await openProduct(page);
    assert.ok(await page.evaluate(() => navigator.maxTouchPoints > 0));
    const trigger = drawer(page);
    await trigger.tap();
    await dialog(page).waitFor();
    await insideDialog(page, "Tab", 8);
    await page.keyboard.press("Escape");
    await dialog(page).waitFor({ state: "hidden" });
    await focusIs(trigger);
    await trigger.tap();
    await nav(page, "board").tap();
    await atRoute(page, "board");
    await dialog(page).waitFor({ state: "hidden" });
    const opener = card(page, task).locator("[data-open]");
    await opener.tap();
    await atRoute(page, `board/task/${task}`);
    await detail(page).waitFor();
    await closeDetail(page, "board", opener);
  });
  await step("Touch hold and drag the card without opening its detail", async () => {
    const handle = button(card(page, task), /Kéo thẻ T-201/);
    await handle.scrollIntoViewIfNeeded();
    const source = await handle.boundingBox();
    const lane = page.locator('[data-column="progress"]:visible');
    const target = await lane.evaluate((el) => {
      const box = el.getBoundingClientRect();
      const scroll = el.closest(".overflow-x-auto");
      const right = Math.min(innerWidth, scroll?.getBoundingClientRect().right ?? innerWidth, box.right);
      const left = Math.max(0, box.left, scroll?.getBoundingClientRect().left ?? 0);
      return { left, right, y: Math.max(box.top + 8, box.top + 40) };
    });
    assert.ok(target.right - target.left >= 12, "Progress lane needs a visible drop edge at 390px");
    const from = { x: source.x + source.width / 2, y: source.y + source.height / 2 };
    const to = { x: (target.left + target.right) / 2, y: Math.min(from.y, target.y) };
    const input = await page.context().newCDPSession(page);
    try {
      await input.send("Input.dispatchTouchEvent", { type: "touchStart", touchPoints: [from] });
      // Wait for the existing long-press sensor threshold before moving.
      await page.locator("article[inert]:visible").waitFor();
      for (let fraction = 0.1; fraction <= 1.01; fraction += 0.1) {
        const point = { x: from.x + (to.x - from.x) * fraction, y: from.y + (to.y - from.y) * fraction };
        await input.send("Input.dispatchTouchEvent", { type: "touchMove", touchPoints: [point] });
      }
      await lane.locator("[data-placeholder]").waitFor();
      await input.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] });
    } finally {
      await input.detach();
    }
    await lane.locator(`[data-task="${task}"]`).waitFor();
    await atRoute(page, "board");
  });
}

async function recovery(page, step) {
  await step("Inbox stays readable offline and retries sync on an archived link", async () => {
    await openProduct(page);
    await demo(page, "sync-error");
    await atRoute(page, "notifications");
    await main(page).getByRole("alert").filter({ hasText: /Mất kết nối/ }).waitFor();
    await noticeRows(page).filter({ hasText: /Mở liên kết lưu trữ T-208/ }).click();
    await main(page).getByRole("alert").filter({ hasText: /đã được lưu trữ/ }).waitFor();
    await button(main(page), "Thử lại").click();
    await bodyText(page, "Đã đồng bộ").waitFor();
    await main(page).getByRole("alert").filter({ hasText: /đã được lưu trữ/ }).waitFor();
  });
  await step("CI delivery failure retries and session reset restores seed", async () => {
    await demo(page, "delivery-error");
    await atRoute(page, "settings");
    await button(main(page), "Gửi thử").click();
    await bodyText(page, /HTTP 503/).waitFor();
    await button(main(page), "Thử lại").click();
    await main(page).getByRole("listitem").first().getByText(/HTTP 200/).waitFor();
    await demo(page, "reset");
    await atRoute(page, "dashboard");
    await page.locator('[data-dashboard="c"]').waitFor();
    assert.equal(await unread(page), 4);
  });
}

async function links(page, step) {
  await step("Pasted task deep link closes in place, reload restores seed, unknown link falls back", async () => {
    await openProduct(page, "dashboard/task/T-201");
    await detail(page).getByText(task, { exact: true }).first().waitFor();
    await closeDetail(page, "dashboard");
    await demo(page, "role");
    await page.reload({ waitUntil: "domcontentloaded" });
    await page.locator("[data-demo]").click();
    await button(page, "Đổi sang thành viên").waitFor();
    await page.keyboard.press("Escape");
    await page.evaluate(() => { location.hash = "#product/dashboard/task/T-999999"; });
    await toast(page, /Liên kết không còn khả dụng/).waitFor();
    await atRoute(page, "dashboard");
    await detail(page).waitFor({ state: "hidden" });
  });
}

const cases = [
  { name: "morning", execute: morning },
  { name: "planning", execute: planning },
  { name: "keyboard-search-settings", execute: keyboardSettings },
  { name: "keyboard-reduced-motion", execute: keyboardDrag, options: { reducedMotion: "reduce" } },
  { name: "touch", execute: touch, options: { viewport: mobile, hasTouch: true } },
  { name: "recovery", execute: recovery },
  { name: "deep-links", execute: links },
];
const selected = process.argv.slice(2);
assert.ok(selected.every((name) => cases.some((entry) => entry.name === name)), "Unknown journey name");
const run = await makeRun("journeys");
const report = { scenarios: [] };
try {
  await withBrowser(async (browser) => {
    for (const { name, execute, options } of cases) {
      if (selected.length && !selected.includes(name)) continue;
      const result = { name, steps: [] };
      report.scenarios.push(result);
      try {
        await withPage(browser, result, options, async (page) => {
          const step = async (label, action) => {
            const entry = { label, route: new URL(page.url()).hash };
            result.steps.push(entry);
            try {
              await action();
              entry.pass = true;
            } catch (error) {
              entry.pass = false;
              entry.failedAt = page.url();
              console.error(name, label, error.message);
              await run.screenshot(page, `${name}-failure`).catch((captureError) => {
                entry.captureError = captureError.message;
              });
              throw error;
            }
          };
          await execute(page, step);
        });
        result.browserIssues = browserIssues(result.browser);
        result.pass = !result.browserIssues.length;
      } catch (error) {
        result.error = error.stack;
        result.pass = false;
      }
      console.log(`${result.pass ? "PASS" : "FAIL"} ${name} (${result.steps.filter((step) => step.pass).length} steps)`);
    }
  });
} catch (error) {
  report.error = error.stack;
} finally {
  report.totals = {
    attempted: report.scenarios.length,
    passed: report.scenarios.filter((result) => result.pass).length,
    failed: report.scenarios.filter((result) => !result.pass).length,
  };
  if (report.error || report.totals.failed) process.exitCode = 1;
  await run.json(report);
}
