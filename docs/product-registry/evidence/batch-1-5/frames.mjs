import assert from "node:assert/strict";
import { createRequire } from "node:module";
const { chromium } = createRequire(
  new URL("../../../component-gallery/package.json", import.meta.url),
)("playwright-core");
const b = await chromium.launch();
for (let j = 0; j < 5; j++) {
  const p = await b.newPage();
  await p.addInitScript(() => {
    localStorage.setItem("devflow-gallery-theme", "dark");
    window.trace = [];
    function sample() {
      const n = [...document.querySelectorAll("button")].find(
        (x) =>
          x.textContent.includes("Tạo công việc") ||
          x.getAttribute("aria-label") === "Tạo công việc",
      );
      if (n)
        window.trace.push([
          getComputedStyle(n).backgroundColor,
          getComputedStyle(n).color,
        ]);
      requestAnimationFrame(sample);
    }
    requestAnimationFrame(sample);
  });
  await p.goto("http://127.0.0.1:4183/#flow/board");
  await p.waitForTimeout(600);
  const frames = await p.evaluate(() => ({
    count: trace.length,
    first: trace[0],
    colors: new Set(trace.map(String)).size,
    dark: document.documentElement.classList.contains("dark"),
  }));
  console.log(JSON.stringify(frames));
  assert.ok(frames.count > 1 && frames.dark && frames.colors === 1);
  await p.close();
}
await b.close();
