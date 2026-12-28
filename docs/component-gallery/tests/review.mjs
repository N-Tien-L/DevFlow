import { chromium } from "playwright-core";
import { mkdir, writeFile } from "node:fs/promises";
const out = "evidence/review/" + (process.argv[2] || "after");
await mkdir(out, { recursive: true });
const base = process.env.GALLERY_URL || "http://127.0.0.1:4180/";
const browser = await chromium.launch();
const results = [],
  issues = [];
async function review(width, height) {
  const page = await browser.newPage({
    viewport: { width, height },
    hasTouch: width < 800,
    timezoneId: "Asia/Ho_Chi_Minh",
  });
  let id;
  page.setDefaultTimeout(6000);
  const issue = (message) => issues.push({ id, message });
  page.on("console", (m) => {
    if (["warning", "error"].includes(m.type())) issue(m.text().slice(0, 180));
  });
  page.on("pageerror", (e) => issue(e.message));
  page.on("response", (r) => {
    if (r.status() >= 400) issue(r.status() + " " + r.url());
  });
  page.on("request", (r) => {
    if (/^https?:/.test(r.url()) && !r.url().startsWith(base)) issue("external " + r.url().split("?")[0]);
  });
  for (const theme of ["light", "dark"])
    for (const language of ["vi", "en"]) {
      id = [width, theme, language].join("-");
      await page.goto("about:blank");
      await page.goto(base + "#board");
      await page.locator("[data-task=T-201]").waitFor();
      if (
        (await page.evaluate(() => document.documentElement.classList.contains("dark"))) !==
        (theme === "dark")
      )
        await page.locator("[data-theme-toggle]").click();
      // The language persists across reloads, so toggle only when it differs.
      if ((await page.evaluate(() => document.documentElement.lang)) !== language)
        await page.locator("[data-language]").click();
      for (const route of "board detail backlog calendar triage notifications settings dashboard compare/board compare/calendar compare/table shadcn flow/board".split(
        " ",
      )) {
        id = [width, theme, language, route.replace("/", "-")].join("-");
        await page.evaluate((hash) => {
          location.hash = hash;
        }, route);
        await page.waitForTimeout(route === "dashboard" ? 1300 : 300);
        await page.waitForFunction(() => !document.querySelector("main > [role=status]"));
        await page
          .getByText(/^(Đang tải|Loading)…?\.*$/)
          .first()
          .waitFor({ state: "hidden" });
        await page.evaluate(() => document.fonts.ready);
        const item = await page.evaluate(() => {
          const main = document.querySelector("main");
          const top = document.querySelector("[data-task]")?.getBoundingClientRect().top;
          return {
            lang: document.documentElement.lang,
            dark: document.documentElement.classList.contains("dark"),
            overflow: Math.max(
              main.scrollWidth - main.clientWidth,
              document.documentElement.scrollWidth - innerWidth,
            ),
            error: !!main.querySelector(":scope > [role=alert]"),
            size: main.innerText.length,
            top,
          };
        });
        if (
          item.overflow > 1 ||
          item.error ||
          item.size < 80 ||
          item.dark !== (theme === "dark") ||
          !item.lang.startsWith(language)
        )
          issue(JSON.stringify(item));
        results.push({ id, ...item });
        if (
          language === "vi" &&
          ((width === 1440 && theme === "light") ||
            (width === 390 && theme === "dark") ||
            (["board", "detail", "triage"].includes(route) && [390, 1440].includes(width)))
        ) {
          await page.screenshot({ path: out + "/" + id + ".png", animations: "disabled" });
        }
      }
    }
  await page.close();
}
try {
  await Promise.all(
    [
      [1440, 900],
      [1280, 720],
      [768, 1024],
      [390, 844],
    ].map((args) => review(...args)),
  );
  console.log(results.length, issues.length, issues.slice(0, 2));
  await writeFile(
    out + "/matrix.json",
    JSON.stringify({ base, version: browser.version(), issues, results }, null, 2),
  );
  if (issues.length) process.exitCode = 1;
} finally {
  await browser.close();
}
