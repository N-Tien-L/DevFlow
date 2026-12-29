import { mkdir, writeFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright-core';

// Historical probe for the original 10-card build. Keep the captured evidence immutable.
const evidence = new URL('../node_modules/.tmp/baseline-replay/', import.meta.url);
const servers = { dev: 'http://127.0.0.1:4182/', preview: 'http://127.0.0.1:4183/' };
const desktop = { viewport: { width: 1440, height: 1000 } };
const mobile = { viewport: { width: 390, height: 844 }, isMobile: true, hasTouch: true };
const destinations = { 'T-204': 'progress', 'T-181': 'review' };
const source = 'T-201';
const paths = [
  { steps: 16, height: 0.5 },
  { steps: 1, height: 0.5 },
  { steps: 32, height: 0.8 },
  { steps: 32, height: 0.2 },
];

function screenshot(page, name) {
  return page.screenshot({ path: fileURLToPath(new URL(`before-${name}.png`, evidence)) });
}

function save(name, data) {
  return writeFile(new URL(`before-${name}.json`, evidence), JSON.stringify(data, null, 2) + '\n');
}

function settle(page) {
  return page.evaluate(() => new Promise((resolve) =>
    requestAnimationFrame(() => requestAnimationFrame(() => resolve()))));
}

async function initialPreviewLoad(browser) {
  const context = await browser.newContext(desktop);
  try {
    const page = await context.newPage();
    const paths = [];
    page.on('request', (request) => {
      const url = new URL(request.url());
      if (url.origin === new URL(servers.preview).origin) paths.push(url.pathname);
    });
    await page.goto(servers.preview, { waitUntil: 'networkidle' });
    await page.locator('#kibo').waitFor({ state: 'attached' });
    await page.evaluate(() => document.fonts.ready.then(() => undefined));
    await page.waitForLoadState('networkidle');
    const resources = await page.evaluate(() =>
      [...performance.getEntriesByType('navigation'), ...performance.getEntriesByType('resource')]
        .map(({ name, initiatorType, transferSize, encodedBodySize, decodedBodySize }) =>
          ({ name: new URL(name), initiatorType, transferSize, encodedBodySize, decodedBodySize }))
        .filter(({ name }) => name.origin === location.origin)
        .map(({ name, ...sizes }) => ({ path: name.pathname, ...sizes })));
    const totals = { transferSize: 0, encodedBodySize: 0, decodedBodySize: 0 };
    for (const resource of resources) {
      for (const key of Object.keys(totals)) totals[key] += resource[key];
    }
    const result = {
      url: servers.preview,
      viewport: desktop.viewport,
      method: 'First navigation in a fresh browser context through network idle and font readiness. Same-origin requests and Resource Timing entries include the HTML document. All sizes are bytes.',
      requestCount: paths.length,
      resourceEntryCount: resources.length,
      totals,
      paths,
      resources,
    };
    await save('preview-load', result);
    console.log(`Preview first load: ${paths.length} requests, ${totals.encodedBodySize} encoded body bytes, ${totals.transferSize} transfer bytes`);
  } finally {
    await context.close();
  }
}

function card(page, id) {
  return page.locator('#kibo [role="button"][aria-roledescription="sortable"]')
    .filter({ has: page.getByText(id, { exact: true }) });
}

function rootState(page) {
  return page.evaluate((id) => {
    const root = document.querySelector('#root');
    const cards = [...document.querySelectorAll('#kibo [aria-roledescription="sortable"]')];
    return {
      present: Boolean(root),
      childElementCount: root?.childElementCount ?? null,
      htmlLength: root?.innerHTML.length ?? null,
      textLength: root?.textContent.trim().length ?? null,
      kanbanCardCount: cards.length,
      sourceColumns: cards.filter((card) => [...card.querySelectorAll('[data-slot="badge"]')]
        .some((badge) => badge.textContent === id))
        .map((card) => card.closest('[id]')?.id),
      announcement: document.querySelector('#kibo [role="status"]')?.textContent ?? null,
    };
  }, source);
}

async function openKibo(page, url) {
  const response = await page.goto(`${url}#kibo`, { waitUntil: 'load' });
  if (!response?.ok()) throw new Error(`Failed to open ${url}#kibo (${response?.status()})`);
  await card(page, source).waitFor({ state: 'visible' });
  await page.evaluate(() => document.fonts.ready.then(() => undefined));
  await page.locator('#kibo').evaluate((section) => section.scrollIntoView({ block: 'start', behavior: 'instant' }));
  await settle(page);
}

async function pointOnCard(locator, height = 0.5) {
  const box = await locator.boundingBox();
  if (!box) throw new Error('Missing card bounds before drag');
  const point = { x: box.x + box.width / 2, y: box.y + box.height * height };
  const hit = await locator.evaluate((element, { x, y }) =>
    element.contains(document.elementFromPoint(x, y)), point);
  if (!hit) throw new Error(`Card is obstructed at ${JSON.stringify(point)}`);
  return point;
}

async function tryDrag(browser, server, target, path) {
  const context = await browser.newContext(desktop);
  const report = { server, url: `${servers[server]}#kibo`, source, target, path, stages: {}, errors: [] };
  let stage = 'loading';
  try {
    const page = await context.newPage();
    page.on('pageerror', (error) => report.errors.push({ stage, type: 'pageerror', stack: error.stack ?? error.message }));
    page.on('console', (message) => {
      if (message.type() === 'error' && message.location().url.startsWith(servers[server])) {
        report.errors.push({ stage, type: 'console', message: message.text(), location: message.location() });
      }
    });
    await openKibo(page, servers[server]);
    if (target === 'T-204' && path === paths[0]) await screenshot(page, `${server}-desktop`);
    const start = await pointOnCard(card(page, source));
    const end = await pointOnCard(card(page, target), path.height);
    report.coordinates = { start, end };
    report.stages.before = await rootState(page);
    await page.mouse.move(start.x, start.y);
    stage = 'mouse down';
    await page.mouse.down();
    await settle(page);
    report.stages.afterMouseDown = await rootState(page);
    stage = 'mouse move';
    await page.mouse.move(end.x, end.y, { steps: path.steps });
    await settle(page);
    report.stages.afterMouseMove = await rootState(page);
    stage = 'mouse up';
    await page.mouse.up();
    await settle(page);
    report.stages.afterMouseUp = await rootState(page);
    if (report.stages.afterMouseUp.childElementCount === 0) {
      await screenshot(page, `${server}-${source}-to-${target}-blank`);
    }
    report.moved = report.stages.afterMouseUp.sourceColumns.join() === destinations[target];
  } catch (error) {
    report.errors.push({ stage, type: 'harness', stack: error.stack ?? error.message });
  } finally {
    await context.close();
  }
  return report;
}

async function probePaths(browser, server, target) {
  const runs = [];
  for (const path of paths) {
    const run = await tryDrag(browser, server, target, path);
    runs.push(run);
    const children = Object.values(run.stages).map((state) => state.childElementCount).join(' -> ');
    console.log(`${server} ${source} -> ${target} (${path.steps} steps, y=${path.height}): #root children ${children}; moved=${run.moved ?? false}`);
    for (const error of run.errors.filter(({ type }) => type !== 'console')) {
      console.log(`  ${error.stage}: ${error.stack.split('\n')[0]}`);
    }
    if (run.stages.afterMouseUp?.childElementCount === 0) break;
  }
  return runs;
}

await mkdir(evidence, { recursive: true });
const browser = await chromium.launch();
try {
  await initialPreviewLoad(browser);
  const groups = await Promise.all(Object.keys(servers).flatMap((server) =>
    Object.keys(destinations).map((target) => probePaths(browser, server, target))));
  const runs = groups.flat();
  await save('drag', runs);
  for (const server of Object.keys(servers)) {
    const context = await browser.newContext(mobile);
    try {
      const page = await context.newPage();
      await openKibo(page, servers[server]);
      await screenshot(page, `${server}-mobile`);
    } finally {
      await context.close();
    }
  }
  if (runs.some(({ errors, moved }) => !moved || errors.some(({ type }) => type !== 'console'))) {
    process.exitCode = 1;
  }
} finally {
  await browser.close();
}
