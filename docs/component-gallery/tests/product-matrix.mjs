#!/usr/bin/env node
import { createRequire } from "node:module";
import {
  atRoute, browserIssues, desktop, makeRun, mobile, openProduct, productUrl, setAppearance,
  settle, withBrowser, withPage,
} from "./product-harness.mjs";

const require = createRequire(import.meta.url);
const axe = require.resolve("axe-core/axe.min.js");
const states = [
  ["dashboard", '[data-dashboard="c"]'],
  ["board", '[data-column] [data-task="T-201"]'],
  ["dashboard/task/T-201", '[role="dialog"] [data-detail="original"]'],
  ["backlog", "main table"],
  ["calendar", "main .month-cell[aria-pressed]"],
  ["sprint", '[data-sprint] [data-schedule]'],
  ["triage", "[data-runs]"],
  ["triage/142", "[data-incident] [data-ownership]"],
  ["notifications", "[data-inbox]"],
  ["settings", "[data-settings]"],
];
const viewports = [desktop, { width: 1280, height: 720 }, { width: 768, height: 1024 }, mobile];
const screenshots = new Set([
  "dashboard-1440-vi-light",
  "dashboard-390-en-dark",
  "board-1280-en-dark",
  "detail-390-vi-light",
  "backlog-768-en-light",
  "calendar-1440-en-light",
  "sprint-390-vi-dark",
  "triage-1440-vi-dark",
  "notifications-390-en-light",
  "settings-768-vi-dark",
]);

async function inspect(page) {
  return page.evaluate(async () => {
    const root = document.documentElement;
    const overflow = Math.max(root.scrollWidth, document.body.scrollWidth) - root.clientWidth;
    const a11y = await window.axe.run(document, {
      runOnly: ["wcag2a", "wcag2aa", "wcag21a", "wcag21aa", "wcag22aa"],
      resultTypes: ["violations", "incomplete"],
    });
    const summarize = (rules) => rules.map(({ id, impact, nodes }) => ({
      id,
      impact,
      count: nodes.length,
      samples: nodes.slice(0, 4).map(({ target, failureSummary }) => ({ target, failureSummary })),
    }));
    return {
      overflow,
      viewport: [window.innerWidth, window.innerHeight],
      lang: root.lang,
      theme: root.classList.contains("dark") ? "dark" : "light",
      axeVersion: window.axe.version,
      violations: summarize(a11y.violations),
      manualReview: summarize(a11y.incomplete),
    };
  });
}

async function settleModal(page) {
  await page.getByRole("dialog").evaluate(async (element) => {
    const animations = element.getAnimations().filter((animation) =>
      Number.isFinite(animation.effect?.getComputedTiming().endTime));
    await Promise.allSettled(animations.map((animation) => animation.finished));
  });
}

const run = await makeRun("matrix");
const report = { expectedCells: states.length * viewports.length * 4, sessions: [], cells: [] };
try {
  await withBrowser(async (browser) => {
    for (const viewport of viewports) {
      for (const lang of ["vi", "en"]) {
        for (const theme of ["light", "dark"]) {
          const session = { viewport, lang, theme };
          report.sessions.push(session);
          try {
            await withPage(browser, session, { viewport, hasTouch: viewport.width <= 768 }, async (page) => {
              await openProduct(page);
              await setAppearance(page, { lang, theme });
              await page.addScriptTag({ path: axe });
              session.navigation = await page.evaluate(() => {
                const timing = performance.getEntriesByType("navigation")[0];
                return {
                  domContentLoadedMs: Math.round(timing.domContentLoadedEventEnd),
                  transferBytes: timing.transferSize,
                  loadedResources: performance.getEntriesByType("resource").length,
                };
              });
              for (const [route, marker] of states) {
                const state = route.includes("/task/") ? "detail" : route.replace("/", "-");
                const key = `${state}-${viewport.width}-${lang}-${theme}`;
                const entry = { key, route, viewport, lang, theme };
                report.cells.push(entry);
                try {
                  const started = performance.now();
                  await page.evaluate((hash) => { window.location.hash = hash; }, new URL(productUrl(route)).hash);
                  await atRoute(page, route);
                  await page.locator(`${marker}:visible`).first().waitFor();
                  await settle(page);
                  if (state === "detail") await settleModal(page);
                  entry.readyMs = Math.round(performance.now() - started);
                  entry.inspection = await inspect(page);
                  if (screenshots.has(key)) {
                    await run.screenshot(page, key);
                    entry.screenshot = `${key}.png`;
                  }
                } catch (error) {
                  entry.error = error.stack;
                }
              }
            });
          } catch (error) {
            session.error = error.stack;
          }
          console.log(`${viewport.width}×${viewport.height} ${lang} ${theme}`);
        }
      }
    }
  });
} catch (error) {
  report.error = error.stack;
} finally {
  const inspected = report.cells.filter((entry) => entry.inspection);
  report.totals = {
    attempted: report.cells.length,
    inspected: inspected.length,
    screenshots: report.cells.filter((entry) => entry.screenshot).length,
    routeOrCaptureErrors: report.cells.filter((entry) => entry.error).length,
    overflowing: inspected.filter(({ inspection }) => inspection.overflow > 1).length,
    appearanceMismatch: inspected.filter(({ inspection, lang, theme }) =>
      inspection.lang !== lang || inspection.theme !== theme).length,
    axeViolations: inspected.filter(({ inspection }) => inspection.violations.length).length,
    axeManualReview: inspected.filter(({ inspection }) => inspection.manualReview.length).length,
    browserIssues: report.sessions.filter((session) => session.error || browserIssues(session.browser).length).length,
    consoleWarnings: report.sessions.reduce((count, session) => count + (session.browser?.warnings.length ?? 0), 0),
  };
  const { totals } = report;
  if (report.error || totals.inspected !== report.expectedCells || totals.routeOrCaptureErrors
    || totals.overflowing || totals.appearanceMismatch || totals.axeViolations || totals.browserIssues) {
    process.exitCode = 1;
  }
  console.log(totals);
  await run.json(report);
}
