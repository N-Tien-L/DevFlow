import { mkdir, writeFile } from "node:fs/promises";
import { createRequire } from "node:module";
import { fileURLToPath } from "node:url";
import { chromium } from "playwright-core";

const base = "http://127.0.0.1:4180/";
const origin = new URL(base).origin;
const evidence = new URL("../evidence/review/dashboard-matrix/", import.meta.url);
const axePath = createRequire(import.meta.url).resolve("axe-core/axe.min.js");
const variants = ["a", "b", "c"];
const languages = ["vi", "en"];
const themes = ["light", "dark"];
const viewports = [
  { width: 1440, height: 900 },
  { width: 1280, height: 720 },
  { width: 768, height: 1024 },
  { width: 390, height: 844 },
];
const expected = variants.length * languages.length * themes.length * viewports.length;

async function check(browser, variant, language, theme, viewport) {
  const route = `#dashboard/${variant}`;
  const selector = `[data-dashboard="${variant}"]`;
  const result = { route, selector, language, theme, viewport, console: [], blockedRequests: [], failures: [] };
  const mobile = viewport.width === 390;
  const context = await browser.newContext({
    viewport,
    isMobile: mobile,
    hasTouch: mobile,
    reducedMotion: "reduce",
    serviceWorkers: "block",
  });

  try {
    await context.route("**/*", route => {
      const url = new URL(route.request().url());
      if (url.origin === origin) return route.continue();
      result.blockedRequests.push(`${url.origin}${url.pathname}`);
      return route.abort();
    });
    await context.addInitScript(value => localStorage.setItem("devflow-gallery-theme", value), theme);
    const page = await context.newPage();
    page.setDefaultTimeout(10_000);
    page.on("console", message => {
      const type = message.type();
      if (type === "warning" || type === "error") {
        result.console.push({ type, text: message.text(), ...message.location() });
      }
    });
    page.on("pageerror", error => result.console.push({ type: "pageerror", text: error.message }));

    const response = await page.goto(base + route, { waitUntil: "load", timeout: 15_000 });
    result.httpStatus = response?.status() ?? null;
    if (!response?.ok()) throw new Error(`Gallery responded with HTTP ${result.httpStatus}`);

    const dashboard = page.locator(selector);
    await dashboard.waitFor({ state: "visible" });
    if (language === "en") {
      await page.getByRole("button", { name: "EN · Đổi sang tiếng Anh", exact: true }).click();
    }
    await page.waitForFunction(({ language, theme }) => {
      const root = document.documentElement;
      return root.lang === language && root.classList.contains("dark") === (theme === "dark");
    }, { language, theme });
    await dashboard.getByRole("status").filter({ hasText: /Đang tải|Loading/i }).first()
      .waitFor({ state: "hidden" });
    await page.evaluate(async () => {
      await document.fonts.ready;
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    });

    result.observed = await dashboard.evaluate(element => {
      const root = document.documentElement;
      const bounds = element.getBoundingClientRect();
      return {
        route: location.hash,
        variant: element.getAttribute("data-dashboard"),
        language: root.lang,
        theme: root.classList.contains("dark") ? "dark" : "light",
        windowWidth: innerWidth,
        documentWidth: root.clientWidth,
        documentScrollWidth: Math.max(root.scrollWidth, document.body.scrollWidth),
        dashboardWidth: element.clientWidth,
        dashboardScrollWidth: element.scrollWidth,
        dashboardLeft: bounds.left,
        dashboardRight: bounds.right,
      };
    });
    const observed = result.observed;
    if (observed.route !== route || observed.variant !== variant) {
      result.failures.push("Route or dashboard variant differs from the requested case");
    }
    if (observed.windowWidth !== viewport.width || observed.documentScrollWidth > observed.documentWidth + 1) {
      result.failures.push("Page has horizontal overflow or the layout viewport widened");
    }
    if (observed.dashboardScrollWidth > observed.dashboardWidth + 1 ||
        observed.dashboardLeft < -1 || observed.dashboardRight > observed.documentWidth + 1) {
      result.failures.push("Dashboard overflows its container or the page");
    }

    await page.addScriptTag({ path: axePath });
    result.axe = await page.evaluate(async () => {
      const { testEngine, passes, violations, incomplete } = await window.axe.run(document, {
        runOnly: { type: "tag", values: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22a", "wcag22aa"] },
      });
      return {
        version: testEngine.version,
        passedRules: passes.length,
        incompleteRules: incomplete.map(rule => rule.id),
        violations: violations.map(({ id, impact, help, nodes }) => ({
          id, impact, help,
          nodes: nodes.map(({ target, impact, failureSummary }) => ({ target, impact, failureSummary })),
        })),
      };
    });
    if (result.axe.violations.some(({ impact }) => ["serious", "critical"].includes(impact))) {
      result.failures.push("Serious or critical axe violations");
    }

    const representative = (viewport.width === 1440 || mobile) &&
      ((language === "vi" && theme === "light") || (language === "en" && theme === "dark"));
    if (representative) {
      const name = `dashboard-${variant}-${language}-${theme}-${viewport.width}.png`;
      await page.screenshot({ path: fileURLToPath(new URL(name, evidence)), fullPage: true, animations: "disabled" });
      result.screenshot = name;
    }
  } catch (error) {
    result.failures.push(error.message);
  } finally {
    await context.close();
  }

  if (result.console.length) result.failures.push("Browser console warnings, errors, or uncaught exceptions");
  if (result.blockedRequests.length) result.failures.push("Attempted requests outside the local gallery origin");
  const status = result.failures.length ? "FAIL" : "PASS";
  console.log(`${status} ${route} ${language} ${theme} ${viewport.width}×${viewport.height}`);
  return result;
}

await mkdir(evidence, { recursive: true });
const report = { base, chromium: null, expected, cases: [] };
let browser;
try {
  browser = await chromium.launch();
  report.chromium = browser.version();
  for (const variant of variants) {
    for (const viewport of viewports) {
      for (const language of languages) {
        for (const theme of themes) {
          report.cases.push(await check(browser, variant, language, theme, viewport));
        }
      }
    }
  }
} catch (error) {
  report.error = error.message;
} finally {
  await browser?.close();
  const failed = report.cases.filter(result => result.failures.length).length;
  report.summary = {
    passed: report.cases.length - failed,
    failed,
    missing: expected - report.cases.length,
    screenshots: report.cases.filter(result => result.screenshot).length,
  };
  const reportPath = new URL("dashboard-matrix.json", evidence);
  await writeFile(reportPath, JSON.stringify(report, null, 2) + "\n");
  console.log(`${report.summary.passed}/${expected} passed. Report: ${fileURLToPath(reportPath)}`);
  if (report.error || failed || report.summary.missing) process.exitCode = 1;
}
