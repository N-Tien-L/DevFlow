import assert from "node:assert/strict";
import { chromium } from "playwright-core";

const BASE = process.env.B6_URL || "http://127.0.0.1:4186";
const VIEWPORTS = [
  { name: "desktop", width: 1440, height: 900 },
  { name: "mobile", width: 390, height: 844 },
];

async function setAppearance(page, { lang, theme }) {
  await page.evaluate(({ lang, theme }) => {
    const langBtn = document.querySelector('[data-lang], [aria-label*="Ngôn ngữ"], [aria-label*="Language"]');
    if (langBtn && !document.documentElement.lang?.startsWith(lang)) {
      // handled via clicking toggle below when needed
    }
    document.documentElement.classList.toggle("dark", theme === "dark");
    document.documentElement.dataset.theme = theme;
  }, { lang, theme });
}

async function checkNoOverflow(page, label) {
  const overflow = await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth);
  assert.ok(overflow <= 2, `${label}: horizontal overflow ${overflow}px`);
}

async function run() {
  const browser = await chromium.launch({ headless: true });
  const consoleErrors = [];
  const pageErrors = [];
  const externalRequests = [];

  try {
    const context = await browser.newContext({ viewport: VIEWPORTS[0] });
    const page = await context.newPage();
    page.setDefaultTimeout(12000);
    page.on("console", (msg) => {
      if (msg.type() === "error") consoleErrors.push(msg.text());
    });
    page.on("pageerror", (err) => pageErrors.push(err.message));
    page.on("request", (req) => {
      const url = req.url();
      if (!url.startsWith("http://127.0.0.1") && !url.startsWith("http://localhost") && !url.startsWith("data:") && !url.startsWith("blob:")) {
        externalRequests.push(url);
      }
    });

    // Journey 1: Settings -> Repositories -> connect repo -> one-time secret -> dismiss -> rotate -> triage clusters
    await page.goto(`${BASE}/#product/settings`, { waitUntil: "networkidle" });
    await page.locator('[data-section="repos"]').click();
    await page.waitForSelector('[data-testid="b6-repo-connections"]');
    await checkNoOverflow(page, "settings-repos-desktop");

    await page.getByTestId("b6-repo-toggle-form").click();
    await page.getByTestId("b6-repo-name-input").fill("devflow/mobile");
    await page.getByTestId("b6-repo-submit").click();
    const secretVal = await page.getByTestId("b6-secret-value").innerText();
    assert.match(secretVal, /^df_mock_whsec_/);
    // Secret must never be in URL or localStorage
    assert.ok(!page.url().includes(secretVal), "secret leaked into URL");
    const lsDump = await page.evaluate(() => JSON.stringify(localStorage));
    assert.ok(!lsDump.includes(secretVal), "secret leaked into localStorage");

    await page.getByTestId("b6-secret-dismiss").click();
    assert.equal(await page.getByTestId("b6-secret-panel").count(), 0);

    // Rotate with confirmation
    await page.getByTestId("b6-rotate-btn-repo-web").click();
    await page.getByTestId("b6-rotate-confirm-btn-repo-web").click();
    assert.match(await page.getByTestId("b6-secret-value").innerText(), /^df_mock_whsec_/);
    await page.getByTestId("b6-secret-dismiss").click();

    // Triage -> CI failure clusters (GAP-040)
    await page.goto(`${BASE}/#product/triage`, { waitUntil: "networkidle" });
    await page.waitForSelector('[data-testid="b6-ci-clusters"]');
    await checkNoOverflow(page, "triage-clusters-desktop");
    await page.getByTestId("b6-cluster-next").click();
    await page.getByTestId("b6-cluster-sig-input").fill("e2e-sig: timeout");
    await page.getByTestId("b6-cluster-log-input").fill("Timeout in board sync");
    await page.getByTestId("b6-cluster-submit").click();
    assert.match(await page.getByTestId("b6-cluster-status").innerText(), /EMBEDDING_SIMILARITY|LEXICAL_FALLBACK/);
    await page.getByTestId("b6-cluster-retry-dup").click();
    assert.match(await page.getByTestId("b6-cluster-status").innerText(), /trùng|Duplicate/i);
    await page.getByTestId("b6-cluster-repo-select").selectOption("repo-api");
    await page.waitForSelector('[data-testid="b6-cluster-card-clu-api-flyway"]');

    // Journey 2: Board presence -> Task T-201 -> Git/CI (2 PRs, head switch, late check, blocked URL) -> Checklist 50/51 -> Watch -> Attachments fail+retry -> History paginate
    await page.goto(`${BASE}/#product/board`, { waitUntil: "networkidle" });
    const boardScope = page.locator('[data-product-page="board"]:visible');
    await boardScope.locator('[data-testid="b6-presence-bar"]').first().waitFor();
    await boardScope.getByTestId("b6-presence-disconnect").first().click();
    assert.match(await boardScope.getByTestId("b6-presence-status").first().innerText(), /Cũ|cũ|Stale|stale/);
    await boardScope.getByTestId("b6-presence-reconnect").first().click();
    assert.match(await boardScope.getByTestId("b6-presence-status").first().innerText(), /Live|Trực tuyến/);

    await page.goto(`${BASE}/#product/board/task/T-201`, { waitUntil: "networkidle" });
    await page.waitForSelector('[data-testid="b6-task-git-evidence"]');
    await page.waitForSelector('[data-testid="b6-task-collab"]');
    await checkNoOverflow(page, "task-detail-desktop");

    // Multi PR same number across repos
    assert.equal(await page.getByTestId("b6-pr-repo-web#142").count(), 1);
    assert.equal(await page.getByTestId("b6-pr-repo-api#142").count(), 1);
    // Late stale check blocked
    await page.getByTestId("b6-late-check-repo-web#142").click();
    await page.waitForSelector('[data-testid="b6-stale-dropped"]');
    // Load more commits & confirm untrusted URL blocked
    await page.getByTestId("b6-commits-more").click();
    await page.waitForSelector('[data-testid="b6-blocked-url-77e3c55"]');

    // Checklist add, fill 50, reject 51, watch toggle
    await page.getByTestId("b6-watch-toggle").click();
    await page.getByTestId("b6-checklist-fill-50").click();
    await page.getByTestId("b6-checklist-input").fill("Item 51 should fail");
    await page.getByTestId("b6-checklist-add").click();
    await page.waitForSelector('[data-testid="b6-checklist-error"]');

    // Attachments: blocked html, fail upload, retry idempotent
    await page.getByTestId("b6-tab-attachments").click();
    await page.getByTestId("b6-upload-sample-blocked").click();
    assert.match(await page.getByTestId("b6-attach-error").innerText(), /UNSUPPORTED_FILE_TYPE/);
    await page.getByTestId("b6-upload-fail-stage").selectOption("upload");
    await page.getByTestId("b6-upload-sample-ok").click();
    assert.match(await page.getByTestId("b6-attach-error").innerText(), /UPLOAD_FAILED/);
    await page.getByTestId("b6-upload-retry").click();
    await page.waitForSelector('[data-testid="b6-upload-stage"]');

    // History pagination
    await page.getByTestId("b6-tab-history").click();
    await page.getByTestId("b6-history-next").click();

    // Mobile & dark mode check
    await page.setViewportSize(VIEWPORTS[1]);
    await setAppearance(page, { lang: "vi", theme: "dark" });
    await checkNoOverflow(page, "task-detail-mobile-dark");
    await page.goto(`${BASE}/#product/triage`, { waitUntil: "networkidle" });
    await checkNoOverflow(page, "triage-mobile-dark");
    await page.goto(`${BASE}/#product/settings`, { waitUntil: "networkidle" });
    await page.locator('[data-section="repos"]').click();
    await checkNoOverflow(page, "settings-repos-mobile-dark");

    await context.close();

    assert.equal(pageErrors.length, 0, `pageErrors: ${pageErrors.join("; ")}`);
    assert.equal(consoleErrors.length, 0, `consoleErrors: ${consoleErrors.join("; ")}`);
    assert.equal(externalRequests.length, 0, `externalRequests: ${externalRequests.join("; ")}`);
    console.log("ALL BATCH-6 BROWSER E2E CHECKS PASSED");
  } finally {
    await browser.close();
  }
}

run().catch((err) => {
  console.error(err);
  process.exit(1);
});
