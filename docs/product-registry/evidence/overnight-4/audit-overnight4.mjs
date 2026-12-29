import { createRequire } from "node:module";
import { writeFile } from "node:fs/promises";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const galleryRoot = join(here, "../../../component-gallery");
const require = createRequire(join(galleryRoot, "package.json"));
const { chromium } = require("playwright-core");
const axeSource = require("axe-core").source;

const BASE = "http://127.0.0.1:4180/";
const url = (hash) => `${BASE}#product/${hash}`;

const CORE_ROUTES = [
  "dashboard",
  "my-tasks",
  "board",
  "backlog",
  "sprints",
  "calendar",
  "timeline",
  "sprint",
  "reports",
  "automation",
  "triage",
  "notifications",
  "settings",
  "settings/general",
  "settings/audit",
  "studio/board",
];

async function setAppearance(page, { lang, theme }) {
  const current = await page.evaluate(() => ({
    lang: document.documentElement.lang,
    theme: document.documentElement.classList.contains("dark") ? "dark" : "light",
  }));
  if (current.lang !== lang) {
    const btn = page.locator("[data-language]:visible").first();
    if (await btn.count()) await btn.click();
  }
  if (current.theme !== theme) {
    const btn = page.locator("[data-theme-toggle]:visible").first();
    if (await btn.count()) await btn.click();
  }
  await page.waitForTimeout(150);
}

async function settle(page) {
  await page.waitForTimeout(250);
  await page.evaluate(async () => {
    await document.fonts.ready;
    await new Promise((r) => requestAnimationFrame(() => requestAnimationFrame(r)));
  });
}

async function runAxe(page) {
  await page.evaluate((src) => {
    if (!window.axe) {
      // eslint-disable-next-line no-eval
      window.eval(src);
    }
  }, axeSource);
  return await page.evaluate(async () => {
    const res = await window.axe.run(document, {
      runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21aa"] },
    });
    return res.violations.map((v) => ({
      id: v.id,
      impact: v.impact,
      help: v.help,
      nodes: v.nodes.length,
      samples: v.nodes.slice(0, 3).map((n) => n.target.join(" ")),
    }));
  });
}

async function inspectLayout(page) {
  return await page.evaluate(() => {
    const doc = document.documentElement;
    const body = document.body;
    const hOverflow = doc.scrollWidth - doc.clientWidth;
    const bodyOverflow = body.scrollWidth - body.clientWidth;
    const h1 = document.querySelector("h1");
    const headings = Array.from(document.querySelectorAll("h1,h2,h3")).map((h) => h.tagName);
    const hasMain = !!document.querySelector("main, [role='main']");
    const emptyText = (document.body.innerText || "").trim().length < 20;
    const badImages = Array.from(document.querySelectorAll("img"))
      .filter((img) => !img.complete || img.naturalWidth === 0)
      .map((img) => img.getAttribute("src") || "<no-src>");
    const buttonsWithoutName = Array.from(document.querySelectorAll("button"))
      .filter((b) => {
        const rect = b.getBoundingClientRect();
        if (rect.width === 0 || rect.height === 0) return false;
        const text = (b.textContent || "").trim();
        const aria = (b.getAttribute("aria-label") || "").trim();
        const labelledBy = (b.getAttribute("aria-labelledby") || "").trim();
        const title = (b.getAttribute("title") || "").trim();
        return !text && !aria && !labelledBy && !title;
      })
      .map((b) => b.outerHTML.slice(0, 120));
    return {
      hOverflow,
      bodyOverflow,
      scrollWidth: doc.scrollWidth,
      clientWidth: doc.clientWidth,
      hasH1: !!h1,
      h1Text: h1?.textContent?.trim()?.slice(0, 80) ?? null,
      headingCount: headings.length,
      hasMain,
      emptyText,
      badImages,
      buttonsWithoutName: buttonsWithoutName.slice(0, 5),
      buttonsWithoutNameCount: buttonsWithoutName.length,
      lang: doc.lang,
      isDark: doc.classList.contains("dark"),
    };
  });
}

async function main() {
  const report = {
    startedAt: new Date().toISOString(),
    baseUrl: BASE,
    routeMatrix: [],
    appearanceChecks: [],
    smokeChecks: [],
    consoleErrors: [],
    pageErrors: [],
    failedRequests: [],
  };

  const browser = await chromium.launch({ headless: true });

  // Helper to attach listeners
  const attachListeners = (page, label) => {
    page.on("console", (msg) => {
      if (msg.type() === "error") {
        report.consoleErrors.push({ label, text: msg.text().slice(0, 240) });
      }
    });
    page.on("pageerror", (err) => {
      report.pageErrors.push({ label, text: String(err).slice(0, 240) });
    });
    page.on("requestfailed", (req) => {
      report.failedRequests.push({
        label,
        url: req.url(),
        reason: req.failure()?.errorText ?? "unknown",
      });
    });
  };

  // 1. Desktop 1440x900 VI/Light across all routes + axe + overflow
  {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();
    attachListeners(page, "desktop-vi-light");
    await page.goto(url("dashboard"), { waitUntil: "domcontentloaded" });
    await page.locator("[data-bell]:visible").first().waitFor({ timeout: 20_000 });
    await setAppearance(page, { lang: "vi", theme: "light" });

    for (const route of CORE_ROUTES) {
      await page.goto(url(route), { waitUntil: "domcontentloaded" });
      await settle(page);
      const layout = await inspectLayout(page);
      const axe = await runAxe(page);
      report.routeMatrix.push({
        route,
        viewport: "1440x900",
        lang: "vi",
        theme: "light",
        layout,
        axeCount: axe.length,
        axe,
      });
      console.log(`[desktop/vi/light] ${route}: overflow=${layout.hOverflow} axe=${axe.length} h1=${layout.hasH1} btnNoName=${layout.buttonsWithoutNameCount}`);
    }
    await ctx.close();
  }

  // 2. Mobile 390x844 EN/Dark across all routes + axe + overflow
  {
    const ctx = await browser.newContext({ viewport: { width: 390, height: 844 } });
    const page = await ctx.newPage();
    attachListeners(page, "mobile-en-dark");
    await page.goto(url("dashboard"), { waitUntil: "domcontentloaded" });
    await page.locator("[data-bell]:visible").first().waitFor({ timeout: 20_000 });
    await setAppearance(page, { lang: "en", theme: "dark" });

    for (const route of CORE_ROUTES) {
      await page.goto(url(route), { waitUntil: "domcontentloaded" });
      await settle(page);
      const layout = await inspectLayout(page);
      const axe = await runAxe(page);
      report.routeMatrix.push({
        route,
        viewport: "390x844",
        lang: "en",
        theme: "dark",
        layout,
        axeCount: axe.length,
        axe,
      });
      console.log(`[mobile/en/dark] ${route}: overflow=${layout.hOverflow} axe=${axe.length} h1=${layout.hasH1} btnNoName=${layout.buttonsWithoutNameCount}`);
    }
    await ctx.close();
  }

  // 3. Appearance spot-checks: VI/Dark & EN/Light on core screens
  for (const combo of [
    { lang: "vi", theme: "dark" },
    { lang: "en", theme: "light" },
  ]) {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();
    attachListeners(page, `desktop-${combo.lang}-${combo.theme}`);
    await page.goto(url("dashboard"), { waitUntil: "domcontentloaded" });
    await page.locator("[data-bell]:visible").first().waitFor({ timeout: 20_000 });
    await setAppearance(page, combo);
    for (const route of ["dashboard", "board", "triage", "notifications", "settings"]) {
      await page.goto(url(route), { waitUntil: "domcontentloaded" });
      await settle(page);
      const layout = await inspectLayout(page);
      const axe = await runAxe(page);
      report.appearanceChecks.push({
        route,
        viewport: "1440x900",
        ...combo,
        overflow: layout.hOverflow,
        axeCount: axe.length,
        axe,
      });
      console.log(`[desktop/${combo.lang}/${combo.theme}] ${route}: overflow=${layout.hOverflow} axe=${axe.length}`);
    }
    await ctx.close();
  }

  // 4. Functional Smoke, Cross-screen Persistence, Isolation, Keyboard/Focus, Permissions
  {
    const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
    const page = await ctx.newPage();
    attachListeners(page, "functional-smoke");

    // 4a. Invalid route + cross-workspace URL guard
    await page.goto(url("nonexistent-xyz"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const invalidToast = await page.locator("[data-sonner-toast]").allInnerTexts(); const invalidText = await page.locator("body").innerText();
    report.smokeChecks.push({
      id: "invalid-route-guard",
      ok: /không tìm thấy|not found|quay lại|back|invalid/i.test(invalidText) || page.url().includes("dashboard"),
      finalUrl: page.url(),
      snippet: invalidText.slice(0, 160).replace(/\s+/g, " "),
    });

    await page.goto(url("boards/devflow-core?workspace=studio"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const crossWsText = await page.locator("body").innerText();
    report.smokeChecks.push({
      id: "cross-workspace-url-guard",
      ok: /không tìm thấy|not found|không hợp lệ|invalid|mismatch|quay lại/i.test(crossWsText),
      finalUrl: page.url(),
      snippet: crossWsText.slice(0, 180).replace(/\s+/g, " "),
    });

    // 4b. Multi-assignee edit -> close -> reopen -> reload persistence
    await page.goto(url("board"), { waitUntil: "domcontentloaded" });
    await page.locator("[data-bell]:visible").first().waitFor({ timeout: 20_000 });
    await setAppearance(page, { lang: "vi", theme: "light" });
    await settle(page);

    const firstTask = page.locator("[data-task]:visible").first();
    const taskId = (await firstTask.count()) ? await firstTask.getAttribute("data-task") : null;
    if (taskId) {
      await firstTask.click();
      await settle(page);
      const openConfigBtn = page.locator("[data-open-task-config]:visible").first();
      const hasConfig = await openConfigBtn.count();
      if (hasConfig) {
        await openConfigBtn.click();
        await settle(page);
        const dialogEl = page.locator("[data-task-config-dialog]:visible").first();
        const focusInDialog = await page.evaluate(() => {
          const dlg = document.querySelector("[data-task-config-dialog]");
          return !!dlg && dlg.contains(document.activeElement);
        });
        // Check keyboard Escape closes dialog & returns focus
        await page.keyboard.press("Escape");
        await settle(page);
        const dialogClosedAfterEsc = (await page.locator("[data-task-config-dialog]:visible").count()) === 0;
        const focusReturnedToConfig = await page.evaluate(() => {
          return !!document.activeElement?.matches?.("[data-open-task-config]");
        });
        report.smokeChecks.push({
          id: "keyboard-focus-task-config-dialog",
          taskId,
          focusInDialog,
          dialogClosedAfterEsc,
          focusReturnedToConfig,
        });

        // Reopen config and save description/assignee check
        await openConfigBtn.click();
        await settle(page);
        const beforeAssignees = await page.locator("[data-task-config-dialog] [aria-pressed='true']").count();
        const memberBtns = page.locator("[data-task-config-dialog] button[aria-pressed]");
        const memberBtnCount = await memberBtns.count();
        if (memberBtnCount >= 2) {
          // ensure at least 2 selected
          for (let i = 0; i < Math.min(2, memberBtnCount); i++) {
            const pressed = await memberBtns.nth(i).getAttribute("aria-pressed");
            if (pressed !== "true") await memberBtns.nth(i).click();
          }
          const saveBtn = page.locator("[data-task-config-dialog] button").filter({ hasText: /Lưu thuộc tính|Save fields/i }).first();
          if (await saveBtn.count()) await saveBtn.click();
          await settle(page);
          await page.keyboard.press("Escape");
          await settle(page);
        }
        const metaAssignees = await page.locator("dd[data-task-assignees]").innerText().catch(() => "");
        // Close task detail via Escape
        await page.keyboard.press("Escape");
        await settle(page);
        // Reload and inspect if task detail preserves multi-assignee
        await page.reload({ waitUntil: "domcontentloaded" });
        await page.locator("[data-bell]:visible").first().waitFor({ timeout: 20_000 });
        await settle(page);
        const taskAfterReload = page.locator(`[data-task="${taskId}"]:visible`).first();
        let metaAfterReload = "";
        if (await taskAfterReload.count()) {
          await taskAfterReload.click();
          await settle(page);
          metaAfterReload = await page.locator("dd[data-task-assignees]").innerText().catch(() => "");
        }
        report.smokeChecks.push({
          id: "multi-assignee-persist-after-reload",
          taskId,
          beforeAssignees,
          memberBtnCount,
          metaBeforeReload: metaAssignees.replace(/\s+/g, " ").trim(),
          metaAfterReload: metaAfterReload.replace(/\s+/g, " ").trim(),
          persisted: metaAssignees.trim() !== "" && metaAssignees.trim() === metaAfterReload.trim(),
        });
      } else {
        report.smokeChecks.push({ id: "task-config-button-missing", taskId, ok: false });
      }
    }

    // 4c. Workspace isolation (core vs studio tasks & webhooks)
    await page.goto(url("board"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const coreTasks = await page.locator("[data-task]:visible").evaluateAll((els) => els.map((e) => e.getAttribute("data-task")));
    await page.goto(url("studio/board"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const studioTasks = await page.locator("[data-task]:visible").evaluateAll((els) => els.map((e) => e.getAttribute("data-task")));
    const overlap = coreTasks.filter((id) => id && studioTasks.includes(id));
    report.smokeChecks.push({
      id: "workspace-isolation-board-tasks",
      coreCount: coreTasks.length,
      studioCount: studioTasks.length,
      overlap,
      ok: overlap.length === 0 && coreTasks.length > 0 && studioTasks.length > 0,
    });

    // 4d. Dashboard scope note check
    await page.goto(url("dashboard"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const scopeNote = await page.locator("[data-dashboard-scope-note]").first().innerText().catch(() => null);
    report.smokeChecks.push({
      id: "dashboard-scope-note",
      ok: !!scopeNote && scopeNote.trim().length > 10,
      text: scopeNote?.replace(/\s+/g, " ").trim().slice(0, 220) ?? null,
    });

    // 4e. Settings webhooks masking & raw secret absence
    await page.goto(url("settings"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const settingsText = await page.locator("body").innerText();
    const webhookCards = await page.locator("[data-webhook-card]").count();
    const leaksRawSecret = /hooks\.slack\.com\/services\/[A-Za-z0-9]{8,}\/[A-Za-z0-9]{8,}|discord\.com\/api\/webhooks\/\d+\/[A-Za-z0-9_-]{10,}/.test(settingsText);
    report.smokeChecks.push({
      id: "settings-webhooks-masking",
      webhookCards,
      leaksRawSecret,
      ok: !leaksRawSecret,
    });

    // 4f. Inbox authoritative vs local unread
    await page.goto(url("notifications"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const inboxText = await page.locator("body").innerText();
    report.smokeChecks.push({
      id: "inbox-controls-present",
      hasLoadMore: /Tải thêm|Load more/i.test(inboxText),
      hasLocalUnread: /cục bộ|local only|local/i.test(inboxText),
    });

    // 4g. Triage / CI-AI checks
    await page.goto(url("triage"), { waitUntil: "domcontentloaded" });
    await settle(page);
    const triageText = await page.locator("body").innerText();
    report.smokeChecks.push({
      id: "triage-ci-ai-present",
      hasRunOrPr: /PR|#\d+|CI|pipeline|Suggested Fix|Đề xuất/i.test(triageText),
      length: triageText.trim().length,
    });

    await ctx.close();
  }

  await browser.close();
  report.finishedAt = new Date().toISOString();

  const outPath = join(here, "audit-overnight4-results.json");
  await writeFile(outPath, JSON.stringify(report, null, 2) + "\n");
  console.log("WROTE:", outPath);

  // Summary
  const overflowRoutes = report.routeMatrix.filter((r) => r.layout.hOverflow > 0);
  const axeRoutes = report.routeMatrix.filter((r) => r.axeCount > 0);
  const totalAxeViolations = report.routeMatrix.reduce((s, r) => s + r.axeCount, 0);
  console.log(`SUMMARY: routes=${report.routeMatrix.length}, overflowRoutes=${overflowRoutes.length}, axeRoutes=${axeRoutes.length}, totalAxe=${totalAxeViolations}, consoleErrors=${report.consoleErrors.length}, pageErrors=${report.pageErrors.length}, failedRequests=${report.failedRequests.length}`);
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
