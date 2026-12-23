import assert from "node:assert/strict";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { join } from "node:path";
import { chromium } from "playwright-core";

const base = new URL("http://127.0.0.1:4180/");
const evidence = process.env.DEVFLOW_GALLERY_EVIDENCE ?? fileURLToPath(new URL("../evidence/product/qa/", import.meta.url));
export const desktop = { width: 1440, height: 900 };
export const mobile = { width: 390, height: 844 };
const liveRegion = '[role="status"], [aria-live]';

export const productUrl = (route) => new URL(`#product/${route}`, base).href;
export const nav = (page, route) => page.locator(`[data-nav="${route}"]:visible`).first();
export const button = (root, name) => root.getByRole("button", { name, exact: typeof name === "string" });
export const dialog = (page) => page.getByRole("dialog");
export const noticeRows = (page) => page.locator('[data-inbox] li > button');
export const card = (page, id) => page.locator(`[data-task="${id}"]:visible`);

export async function openProduct(page, route = "dashboard") {
  await page.goto(productUrl(route), { waitUntil: "domcontentloaded" });
  await page.locator("[data-bell]:visible").waitFor({ timeout: 20_000 });
  await atRoute(page, route);
}

export async function atRoute(page, route) {
  await page.waitForURL(productUrl(route), { waitUntil: "commit" });
}

export async function go(page, route) {
  await nav(page, route).click();
  await atRoute(page, route);
}

export async function demo(page, action) {
  const control = page.locator(`[data-demo-action="${action}"]`);
  if (!(await control.isVisible())) await page.locator("[data-demo]").click();
  await control.click();
}

export async function settle(page) {
  await page.evaluate(async () => {
    await document.fonts.ready;
    await new Promise((resolve) => requestAnimationFrame(() => requestAnimationFrame(resolve)));
  });
}

export async function focusIs(locator) {
  await settle(locator.page());
  assert.ok(await locator.evaluate((el) => document.activeElement === el), "Focus did not return to its opener");
}

export async function unread(page) {
  const label = await page.locator("[data-bell]:visible").evaluate((el) => {
    const content = [el.getAttribute("aria-label"), el.getAttribute("title"), el.textContent];
    return content.filter(Boolean).join(" ");
  });
  const count = label.match(/\d+/)?.[0];
  if (count === undefined) {
    assert.match(label, /thông báo|notifications/i, "Bell has no recognizable accessible label");
    return 0;
  }
  return Number(count);
}

export async function setAppearance(page, { lang, theme }) {
  const current = await page.evaluate(() => ({
    lang: document.documentElement.lang,
    theme: document.documentElement.classList.contains("dark") ? "dark" : "light",
  }));
  if (current.lang !== lang) await page.locator("[data-language]:visible").click();
  if (current.theme !== theme) await page.locator("[data-theme-toggle]:visible").click();
  await page.waitForFunction(({ lang, theme }) => {
    const root = document.documentElement;
    return root.lang === lang && root.classList.contains("dark") === (theme === "dark");
  }, { lang, theme });
}

export async function makeRun(prefix) {
  await mkdir(evidence, { recursive: true });
  const output = await mkdtemp(join(evidence, `${prefix}-`));
  return {
    output,
    async json(data) {
      await writeFile(join(output, "summary.json"), JSON.stringify(data, null, 2) + "\n", { flag: "wx" });
      console.log(join(output, "summary.json"));
    },
    async screenshot(page, name) {
      const buffer = await page.screenshot({ animations: "disabled", timeout: 8000 });
      await writeFile(join(output, `${name}.png`), buffer, { flag: "wx" });
    },
  };
}

function networkLocation(url) {
  const target = new URL(url);
  return target.origin + target.pathname;
}

function isLocalAsset(url) {
  const target = new URL(url);
  return target.origin === base.origin
    && !/^\/(?:api|sse|mcp|ws|webhooks?|actuator)(?:\/|$)/i.test(target.pathname);
}

export async function withPage(browser, result, options, run) {
  const context = await browser.newContext({
    viewport: desktop,
    serviceWorkers: "block",
    ...options,
  });
  const browserLog = result.browser = {
    requests: 0,
    warnings: [],
    errors: [],
    blocked: [],
    responses: [],
    failed: [],
    cancelled: [],
  };
  try {
    await context.route(/^https?:/, async (route) => {
      const request = route.request();
      if (isLocalAsset(request.url()) && ["GET", "HEAD"].includes(request.method())) {
        await route.continue();
      } else {
        browserLog.blocked.push({ method: request.method(), url: networkLocation(request.url()) });
        await route.abort("blockedbyclient");
      }
    });
    await context.routeWebSocket(/.*/, (socket) => {
      const target = new URL(socket.url());
      if (target.host === base.host && target.pathname === "/" && target.searchParams.has("token")) {
        socket.connectToServer(); // Vite HMR
      } else {
        browserLog.blocked.push({ method: "WS", url: networkLocation(socket.url()) });
        return socket.close();
      }
    });
    const page = await context.newPage();
    page.setDefaultTimeout(5000);
    page.on("console", (message) => {
      if (message.type() === "warning") browserLog.warnings.push(message.text());
      if (message.type() === "error") browserLog.errors.push(message.text());
    });
    page.on("pageerror", (error) => browserLog.errors.push(error.message));
    page.on("request", () => browserLog.requests++);
    page.on("response", (response) => {
      if (response.status() >= 400) {
        browserLog.responses.push({ status: response.status(), url: networkLocation(response.url()) });
      }
    });
    page.on("requestfailed", (request) => {
      const entry = { error: request.failure()?.errorText, url: networkLocation(request.url()) };
      const list = entry.error === "net::ERR_ABORTED" && isLocalAsset(request.url())
        ? browserLog.cancelled
        : browserLog.failed;
      list.push(entry);
    });
    await run(page);
  } finally {
    await context.close();
  }
}

export async function withBrowser(run) {
  const temp = await mkdtemp(join(evidence, "chromium-"));
  const previousTemp = process.env.TMPDIR;
  process.env.TMPDIR = temp;
  let browser;
  try {
    browser = await chromium.launch();
    await run(browser);
  } finally {
    try {
      await browser?.close();
    } finally {
      if (previousTemp === undefined) delete process.env.TMPDIR;
      else process.env.TMPDIR = previousTemp;
      await rm(temp, { recursive: true, force: true });
    }
  }
}

export const browserIssues = (log) =>
  ["errors", "blocked", "responses", "failed"].filter((key) => log[key].length);

export async function insideDialog(page, key, times = 1) {
  const modal = dialog(page);
  for (let i = 0; i < times; i++) {
    await page.keyboard.press(key);
    assert.ok(await modal.evaluate((el) => el.contains(document.activeElement)), `Focus escaped on ${key}`);
  }
}

export async function waitForStatus(page, pattern) {
  await page.locator(liveRegion).filter({ hasText: pattern }).first().waitFor();
}
