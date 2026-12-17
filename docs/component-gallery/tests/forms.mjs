import assert from "node:assert/strict";
import { writeFile } from "node:fs/promises";
import { chromium } from "playwright-core";

const base = new URL("http://127.0.0.1:4183/");
const output = new URL("../evidence/forms-ui.json", import.meta.url);
const evidence = { target: base.href, testedAt: new Date().toISOString(), cases: [] };

function button(scope, name) {
  return scope.getByRole("button", { name, exact: typeof name === "string" });
}

function toast(page, text, type) {
  const selector = type ? `[data-sonner-toast][data-type="${type}"]` : "[data-sonner-toast]";
  return page.locator(selector).filter({ hasText: text });
}

async function focused(page, locator) {
  await locator.and(page.locator(":focus")).waitFor({ state: "visible" });
}

async function check(result, page, name, repro, run) {
  try {
    const details = await run();
    result.checks.push({ name, passed: true, ...(details ? { details } : {}) });
  } catch (error) {
    result.checks.push({ name, passed: false, repro, url: page.url(), error: String(error).split("\n").slice(0, 9).join("\n") });
    await page.keyboard.press("Escape").catch(() => {});
  }
}

async function open(page, hash) {
  const url = new URL("#" + hash, base);
  await page.goto(url.href);
  await page.locator("#" + hash).waitFor();
}

async function shadcn(result, page, t) {
  await open(page, "shadcn");
  const section = page.locator("#shadcn");
  const release = t("Tạo bản phát hành", "Create release");
  const releaseTrigger = button(section, release);
  const releaseDialog = page.getByRole("dialog", { name: release, exact: true });
  const memberTrigger = button(section, t("Thành viên", "Members"));
  const memberSheet = page.getByRole("dialog", { name: t("Thành viên workspace", "Workspace members") });
  const cancel = t("Huỷ", "Cancel");
  const releaseField = () => releaseDialog.getByRole("textbox", { name: t("Tên bản phát hành", "Release name") });
  const email = "forms-ui@example.test";
  const due = button(section, t(/^Hạn hoàn thành:/, /^Deadline:/));

  await check(result, page, "Dialog cancel + Escape return focus", "#shadcn → create release → fill → Cancel; reopen → Escape", async () => {
    await releaseTrigger.click();
    await releaseField().fill("should-not-save");
    await button(releaseDialog, cancel).click();
    await releaseDialog.waitFor({ state: "hidden" });
    await focused(page, releaseTrigger);
    await releaseTrigger.press("Enter");
    assert.equal(await releaseField().inputValue(), "v0.24.0");
    await page.keyboard.press("Escape");
    await releaseDialog.waitFor({ state: "hidden" });
    await focused(page, releaseTrigger);
  });

  await check(result, page, "Sheet cancel returns focus and discards invite", "#shadcn → Members → invite test address → Cancel → reopen", async () => {
    await memberTrigger.click();
    await memberSheet.getByRole("textbox", { name: t("Email người được mời", "Invitee email") }).fill(email);
    await button(memberSheet, t("Mời thành viên", "Invite member")).click();
    await memberSheet.getByText(email, { exact: false }).waitFor();
    await button(memberSheet, cancel).click();
    await memberSheet.waitFor({ state: "hidden" });
    await focused(page, memberTrigger);
    await memberTrigger.press("Enter");
    assert.equal(await memberSheet.getByText(email, { exact: false }).count(), 0);
    await page.keyboard.press("Escape");
    await memberSheet.waitFor({ state: "hidden" });
    await focused(page, memberTrigger);
  });

  await check(result, page, "Create release, save invitation and create task", "#shadcn → submit release, invite/save in Members, create task, find it through palette", async () => {
    await releaseTrigger.click();
    await releaseField().fill("v0.24.0-ui-test");
    await button(releaseDialog, release).click();
    await section.getByText("v0.24.0-ui-test", { exact: true }).waitFor();
    await toast(page, "v0.24.0-ui-test").waitFor();
    await memberTrigger.click();
    await memberSheet.getByRole("textbox", { name: t("Email người được mời", "Invitee email") }).fill(email);
    await button(memberSheet, t("Mời thành viên", "Invite member")).click();
    await button(memberSheet, t("Lưu thay đổi", "Save changes")).click();
    await memberSheet.waitFor({ state: "hidden" });
    await toast(page, t("Đã lưu lời mời", "Saved invitations")).waitFor();
    await memberTrigger.click();
    await memberSheet.getByText(email, { exact: false }).waitFor();
    await button(memberSheet, cancel).click();
    const create = t("Tạo công việc", "Create task");
    await button(section, create).click();
    const dialog = page.getByRole("dialog", { name: create, exact: true });
    await dialog.getByRole("textbox", { name: t("Tiêu đề", "Title"), exact: true }).fill("Preview smoke task");
    await button(dialog, create).click();
    await toast(page, t("Đã tạo công việc", "Created a task")).waitFor();
    const paletteName = t("Bảng lệnh", "Command palette");
    await button(section, paletteName).click();
    const palette = page.getByRole("dialog", { name: paletteName, exact: true });
    await palette.getByRole("combobox").fill("Preview smoke task");
    await palette.getByRole("option", { name: /Preview smoke task/ }).waitFor();
    await page.keyboard.press("Escape");
    await palette.waitFor({ state: "hidden" });
  });

  await check(result, page, "Form validation, assignee search, save and attachment removal", "#shadcn → invalid repository → search and clear assignee → save → remove attachment", async () => {
    const repo = section.getByRole("textbox", { name: t("Kho mã", "Repository"), exact: true });
    const save = button(section, t("Lưu công việc", "Save task"));
    await repo.fill("unknown");
    await save.click();
    assert.equal(await repo.getAttribute("aria-invalid"), "true");
    await repo.fill("devflow");
    const owner = section.getByRole("textbox", { name: t("Người phụ trách", "Assignee"), exact: true });
    await owner.fill("xuan");
    await button(section, "Xuan Le").click();
    await button(section, t("Xoá tìm kiếm", "Clear search")).click();
    assert.equal(await owner.inputValue(), "");
    await focused(page, owner);
    assert.equal(await button(section, "Xuan Le").getAttribute("aria-pressed"), "true");
    await save.click();
    await toast(page, t("Đã lưu T-201", "Saved T-201")).waitFor();
    await button(section, t(/Xoá tệp đính kèm/, /Remove attachment/)).click();
    await section.getByText(t("Không có tệp đính kèm", "No attachments"), { exact: true }).waitFor();
    await focused(page, save);
  });

  await check(result, page, "Deadline 16 → 22 → clear and reopen", "#shadcn → deadline → select 22 Dec 2026 → reopen → Clear deadline → reopen", async () => {
    const grid = page.getByRole("grid");
    const day = (value) => grid.locator(`td[data-day="2026-12-${value}"]`);
    const initial = (await due.innerText()).trim();
    assert.match(initial, /\b16\b/);
    await due.click();
    assert.equal(await day("16").getAttribute("data-selected"), "true");
    await day("22").getByRole("button").click();
    await grid.waitFor({ state: "hidden" });
    const changed = (await due.innerText()).trim();
    assert.match(changed, /\b22\b/);
    await due.click();
    assert.equal(await day("22").getAttribute("data-selected"), "true");
    await button(page, t("Xoá hạn hoàn thành", "Clear deadline")).click();
    assert.match(await due.innerText(), t(/Chưa đặt/, /No date/));
    await due.click();
    await grid.waitFor();
    assert.equal(await grid.locator('td[data-selected="true"]').count(), 0);
    assert.equal(await button(page, t("Xoá hạn hoàn thành", "Clear deadline")).isDisabled(), true);
    await page.keyboard.press("Escape");
    await grid.waitFor({ state: "hidden" });
    await focused(page, due);
    return { initial, changed, cleared: (await due.innerText()).trim() };
  });

  await check(result, page, "Dropdown keyboard, checkbox and PR action", "#shadcn → More actions via keyboard → toggle closed tasks → reopen → View PR #142", async () => {
    const dropdown = button(section, t("Thêm hành động", "More actions"));
    const menu = page.getByRole("menu");
    const showClosed = menu.getByRole("menuitemcheckbox", { name: t("Tìm cả công việc đã đóng", "Search closed tasks") });
    await dropdown.press("Enter");
    assert.equal(await showClosed.getAttribute("aria-checked"), "true");
    await showClosed.press("Enter");
    await menu.waitFor({ state: "hidden" });
    await focused(page, dropdown);
    await dropdown.press("Enter");
    assert.equal(await showClosed.getAttribute("aria-checked"), "false");
    await menu.getByRole("menuitem", { name: t("Xem PR #142", "View PR #142") }).click();
    await page.waitForURL(new URL("#triage", base).href);
  });
}

async function feedback(result, page, t) {
  await open(page, "feedback");
  const section = page.locator("#feedback");
  await check(result, page, "Sonner status, progress and action", "#feedback → all status toasts → loading/success → promise → Later and Open triage", async () => {
    const samples = [
      [t("Thành công", "Success"), t("Đã lưu thay đổi", "Changes saved"), "success"],
      [t("Lỗi", "Error"), t("CI #882 thất bại", "CI #882 failed"), "error"],
      [t("Thông tin", "Info"), t("Đã kết nối lại realtime", "Realtime reconnected"), "info"],
      [t("Cảnh báo", "Warning"), t("Sắp chạm hạn mức AI", "AI usage is near the limit"), "warning"],
      [t("Thông báo thường", "Basic toast"), t("Thông báo chưa đọc", "Unread notifications"), undefined],
    ];
    for (const [label, message, type] of samples) {
      await button(section, label).click();
      await toast(page, message, type).waitFor();
    }
    await button(section, t("Đang tải → Thành công", "Loading → Success")).click();
    await toast(page, t("Đang phân tích PR #142", "Analyzing PR #142"), "loading").waitFor();
    await toast(page, t("Phân tích hoàn tất", "Analysis complete"), "success").waitFor();
    await button(section, t("Thông báo bất đồng bộ", "Promise toast")).click();
    await toast(page, t("Đang mô phỏng phân tích CI #882", "Simulating analysis of CI #882"), "loading").waitFor();
    await toast(page, t("Đã nhận kết quả phân tích CI #882", "Received the analysis for CI #882"), "success").waitFor();
    const action = button(section, t("Thông báo có nút mở", "Toast with action"));
    const actionableToast = toast(page, t("CI #882 cần xử lý", "CI #882 needs attention"));
    await action.click();
    await button(actionableToast, t("Để sau", "Later")).click();
    await actionableToast.waitFor({ state: "hidden" });
    assert.equal(new URL(page.url()).hash, "#feedback");
    await action.click();
    await button(actionableToast, t("Mở phân tích", "Open triage")).click();
    await page.waitForURL(new URL("#triage", base).href);
  });
}

async function measureDonut(page, t) {
  const section = page.locator("#mantine");
  const chart = section.locator(".mantine-DonutChart-root .recharts-surface");
  const sectors = chart.locator(".recharts-sector");
  const label = chart.locator(".mantine-DonutChart-label");
  const legend = section.getByRole("list", { name: t("Số công việc theo module", "Task count by module"), exact: true });
  await sectors.first().waitFor();
  await legend.waitFor();
  await label.waitFor();
  await page.evaluate(() => document.fonts.ready.then(() => true));
  // Read every rectangle in a single frame so layout and scroll changes cannot skew comparisons.
  const { svg, labelBox, legendBox, ring, display } = await section.evaluate((root, legendName) => {
    const chart = root.querySelector(".mantine-DonutChart-root .recharts-surface");
    const label = chart.querySelector(".mantine-DonutChart-label");
    const legend = [...root.querySelectorAll("ul[aria-label]")].find((list) => list.getAttribute("aria-label") === legendName);
    const boxes = [...chart.querySelectorAll(".recharts-sector")].map((node) => node.getBoundingClientRect());
    const x = Math.min(...boxes.map((box) => box.left));
    const y = Math.min(...boxes.map((box) => box.top));
    return {
      svg: chart.getBoundingClientRect().toJSON(),
      labelBox: label.getBoundingClientRect().toJSON(),
      legendBox: legend.getBoundingClientRect().toJSON(),
      ring: { x, y, width: Math.max(...boxes.map((box) => box.right)) - x, height: Math.max(...boxes.map((box) => box.bottom)) - y },
      display: {
        theme: document.documentElement.classList.contains("dark") ? "dark" : "light",
        width: document.documentElement.clientWidth,
      },
    };
  }, t("Số công việc theo module", "Task count by module"));
  const inside = (outer, inner) => inner.x >= outer.x - 1 && inner.y >= outer.y - 1 &&
    inner.x + inner.width <= outer.x + outer.width + 1 && inner.y + inner.height <= outer.y + outer.height + 1;
  const separate = legendBox.x >= svg.x + svg.width - 1 || legendBox.y >= svg.y + svg.height - 1 ||
    svg.x >= legendBox.x + legendBox.width - 1 || svg.y >= legendBox.y + legendBox.height - 1;
  const total = Number(await label.textContent());
  const counts = await legend.getByRole("listitem").evaluateAll((items) => items.map((item) => Number(item.lastElementChild?.textContent)));
  assert.ok(ring.width >= 150 && ring.height >= 150 && inside(svg, ring), "Full ring must fit inside the SVG");
  assert.ok(separate, "Legend must not overlap DonutChart");
  assert.ok(Math.abs(svg.x + svg.width / 2 - (labelBox.x + labelBox.width / 2)) <= 2, "Label must be centered horizontally");
  assert.ok(Math.abs(svg.y + svg.height / 2 - (labelBox.y + labelBox.height / 2)) <= 4, "Label must be centered vertically");
  assert.ok(svg.x >= 0 && svg.x + svg.width <= display.width + 1, "Donut must fit within the viewport");
  assert.equal(total, 15);
  assert.equal(counts.reduce((sum, count) => sum + count, 0), total);
  return { theme: display.theme, viewportWidth: display.width, svg, ring, label: labelBox, legend: legendBox, total, counts };
}

async function mantine(result, page, t) {
  await open(page, "mantine");
  const section = page.locator("#mantine");

  await check(result, page, "Donut geometry before and after route remount", "#mantine → measure donut and legend → #feedback → #mantine → measure again", async () => {
    const initial = await measureDonut(page, t);
    assert.equal(initial.theme, result.theme);
    await open(page, "feedback");
    await open(page, "mantine");
    const remounted = await measureDonut(page, t);
    assert.equal(remounted.theme, result.theme);
    return { initial, remounted };
  });

  await check(result, page, "Mantine has no chart dimension warnings", "Open #mantine directly or switch #feedback → #mantine and inspect browser console", async () => {
    const warnings = result.console.filter((message) => message.route === "#mantine" && /width\(-?\d+\).*height\(-?\d+\).*chart/i.test(message.text));
    assert.equal(warnings.length, 0, `${warnings.length} Recharts dimension warnings; first: ${warnings[0]?.text.split("\n")[0]}`);
  });

  await check(result, page, "Mantine DatePicker cancel, save and clear", "#mantine → pick 22 Dec → Cancel → pick 22 Dec and Save → clear and save → reopen", async () => {
    const field = button(section, t("Hạn hoàn thành", "Deadline"));
    const next = button(page, t("Tháng sau", "Next month"));
    const day22 = button(page, t(/22 tháng 12, 2026/, /22 December 2026/));
    const select22 = async () => {
      await field.click();
      await next.waitFor();
      await day22.click();
      await next.waitFor({ state: "hidden" });
      assert.match(await field.innerText(), t(/22\/12\/2026/, /22 Dec 2026/));
    };
    assert.match(await field.innerText(), t(/16\/12\/2026/, /16 Dec 2026/));
    await select22();
    await button(section, t("Huỷ", "Cancel")).click();
    assert.match(await field.innerText(), t(/16\/12\/2026/, /16 Dec 2026/));
    await select22();
    const save = button(section, t("Lưu công việc", "Save task"));
    await save.click();
    await toast(page, t("Đã lưu T-201", "Saved T-201")).waitFor();
    await field.click();
    assert.equal(await day22.getAttribute("data-selected"), "true");
    await page.keyboard.press("Escape");
    await next.waitFor({ state: "hidden" });
    await button(section, t("Xoá hạn hoàn thành", "Clear deadline")).click();
    await save.click();
    assert.match(await field.innerText(), t(/Chọn ngày/, /Choose date/));
    await field.click();
    await next.waitFor();
    assert.notEqual(await day22.getAttribute("data-selected"), "true");
    await page.keyboard.press("Escape");
  });

  const spotlightLabel = t("Tìm hành động, công việc hoặc PR", "Search actions, tasks, or PRs");
  const spotlight = page.getByRole("dialog", { name: spotlightLabel, exact: true });
  await check(result, page, "Mantine notifications and Spotlight button", "#mantine → success notification → dismiss → Spotlight button → search T-201 → Escape", async () => {
    await button(section, t("Thông báo thành công", "Success notification")).click();
    const notice = page.getByRole("alert").filter({ hasText: t("Đã đồng bộ thành viên", "Members synced") });
    await notice.waitFor();
    await button(notice, t("Đóng thông báo", "Dismiss notification")).click();
    await notice.waitFor({ state: "hidden" });
    const trigger = button(section, t("Mở Spotlight", "Open Spotlight"));
    await trigger.click();
    await spotlight.waitFor();
    await spotlight.getByRole("textbox", { name: spotlightLabel }).fill("T-201");
    await spotlight.getByText(/T-201 ·/).waitFor();
    await page.keyboard.press("Escape");
    await spotlight.waitFor({ state: "hidden" });
    await focused(page, trigger);
  });

  await check(result, page, "Global shortcut opens one Spotlight from Mantine", "Open #mantine with overlays closed → press Ctrl+K; compare with #feedback → Ctrl+K", async () => {
    await open(page, "feedback");
    await page.keyboard.press("Control+k");
    await spotlight.waitFor();
    await page.keyboard.press("Escape");
    await spotlight.waitFor({ state: "hidden" });
    await open(page, "mantine");
    const overlayRoles = await page.locator('dialog[open], [role="dialog"], [role="menu"], [role="listbox"]').evaluateAll((matches) => matches.map((element) => ({
      role: element.getAttribute("role") ?? "dialog",
      className: element.className,
      height: element.getBoundingClientRect().height,
    })));
    await page.keyboard.press("Control+k");
    try {
      await spotlight.waitFor({ timeout: 1200 });
    } catch {
      assert.fail("Spotlight opened via Ctrl+K on #feedback but not on #mantine. Overlay DOM before keypress: " + JSON.stringify(overlayRoles));
    }
    assert.equal(await spotlight.count(), 1);
    await page.keyboard.press("Escape");
    await spotlight.waitFor({ state: "hidden" });
  });
}

async function runCase(browser, width, theme, lang) {
  const height = width === 390 ? 844 : 900;
  const result = { width, height, theme, lang, assets: {}, checks: [], console: [], pageErrors: [], blockedRequests: [] };
  evidence.cases.push(result);
  const context = await browser.newContext({ viewport: { width, height }, hasTouch: width === 390, timezoneId: "Asia/Ho_Chi_Minh", serviceWorkers: "block" });
  try {
    await context.route("**/*", (route) => {
      const request = route.request();
      const url = new URL(request.url());
      if (url.origin === base.origin && request.method() === "GET" && !/^\/(?:api|sse|ws)(?:\/|$)/.test(url.pathname)) {
        return route.continue();
      }
      result.blockedRequests.push({ method: request.method(), origin: url.origin, path: url.pathname });
      return route.abort();
    });
    const t = (vi, en) => lang === "vi" ? vi : en;
    const watch = (page) => {
      page.setDefaultTimeout(5000);
      page.on("console", (entry) => {
        if (entry.type() === "warning" || entry.type() === "error") {
          result.console.push({ level: entry.type(), route: new URL(page.url()).hash, text: entry.text() });
        }
      });
      page.on("pageerror", (error) => result.pageErrors.push({ route: new URL(page.url()).hash, text: error.message }));
    };
    for (const [hash, run] of [["shadcn", shadcn], ["feedback", feedback], ["mantine", mantine]]) {
      const page = await context.newPage();
      watch(page);
      try {
        await open(page, hash);
        result.assets[hash] = await page.locator("script[type=module][src]").evaluateAll((scripts) => scripts.map((script) => new URL(script.src).pathname));
        const html = page.locator("html");
        if ((await html.getAttribute("lang")) !== lang) await button(page, "EN · Đổi sang tiếng Anh").click();
        if (await html.evaluate((element) => element.classList.contains("dark")) !== (theme === "dark")) {
          await button(page, t("Đổi giao diện", "Toggle theme")).click();
        }
        assert.equal(await html.getAttribute("lang"), lang);
        assert.equal(await html.evaluate((element) => element.classList.contains("dark")), theme === "dark");
        await run(result, page, t);
      } catch (error) {
        result.checks.push({ name: `Open ${hash}`, passed: false, repro: `Open #${hash}, switch locale/theme`, error: String(error) });
      } finally {
        await page.close();
      }
    }
  } finally {
    await context.close();
  }
}

try {
  const browser = await chromium.launch({ headless: true });
  evidence.chromium = browser.version();
  try {
    for (const width of [1440, 390]) {
      await Promise.all(["light", "dark"].flatMap((theme) => ["vi", "en"].map((lang) => runCase(browser, width, theme, lang))));
    }
  } finally {
    await browser.close();
  }
} catch (error) {
  evidence.runnerError = String(error);
} finally {
  const checks = evidence.cases.flatMap((result) => result.checks);
  evidence.summary = {
    passed: checks.filter((item) => item.passed).length,
    failed: checks.filter((item) => !item.passed).length,
    pageErrors: evidence.cases.reduce((sum, result) => sum + result.pageErrors.length, 0),
    blockedRequests: evidence.cases.reduce((sum, result) => sum + result.blockedRequests.length, 0),
  };
  await writeFile(output, JSON.stringify(evidence, null, 2) + "\n");
  console.log(JSON.stringify(evidence.summary));
  for (const result of evidence.cases) {
    for (const failure of result.checks.filter((item) => !item.passed)) {
      console.error(`${result.width} ${result.theme} ${result.lang} | ${failure.name} | ${failure.error.split("\n")[0]}`);
    }
  }
  if (evidence.runnerError) console.error(evidence.runnerError);
  process.exitCode = evidence.runnerError || evidence.summary.failed || evidence.summary.pageErrors || evidence.summary.blockedRequests ? 1 : 0;
}
