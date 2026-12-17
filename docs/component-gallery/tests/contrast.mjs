import { chromium } from "playwright-core";
import { writeFile } from "node:fs/promises";
import assert from "node:assert/strict";
const browser = await chromium.launch();
const results = [];
const url = "http://127.0.0.1:4183/";
try {
  for (const theme of ["light", "dark"]) {
    const page = await browser.newPage({ viewport: { width: 1440, height: 900 } });
    page.setDefaultTimeout(5500);
    await page.addInitScript((theme) => localStorage.setItem("devflow-gallery-theme", theme), theme);
    async function measure(label, locator) {
      const reading = await locator.first().evaluate((node) => {
        const canvas = document.createElement("canvas");
        const ctx = canvas.getContext("2d");
        function rgba(color) {
          ctx.clearRect(0, 0, 1, 1);
          ctx.fillStyle = color;
          ctx.fillRect(0, 0, 1, 1);
          return [...ctx.getImageData(0, 0, 1, 1).data].map((v) => v / 255);
        }
        const blend = ([r, g, b, a], base) => [r, g, b].map((v, i) => a * v + (1 - a) * base[i]);
        let bg = [1, 1, 1];
        const levels = [];
        for (let e = node; e; e = e.parentElement) levels.unshift(e);
        for (const el of levels) bg = blend(rgba(getComputedStyle(el).backgroundColor), bg);
        const fg = blend(
          rgba(node instanceof SVGElement ? getComputedStyle(node).fill : getComputedStyle(node).color),
          bg,
        );
        const lum = (rgb) =>
          rgb
            .map((c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4))
            .reduce((s, n, i) => s + n * [0.2126, 0.7152, 0.0722][i], 0);
        const [low, high] = [lum(fg), lum(bg)].sort((a, b) => a - b);
        const rgb = (values) => values.map((v) => Math.round(v * 255));
        return { fg: rgb(fg), bg: rgb(bg), ratio: (high + 0.05) / (low + 0.05) };
      });
      results.push({ theme, label, ...reading });
    }
    await page.goto(url + "#flow/board");
    await measure("Primary", page.getByRole("button", { name: "Tạo công việc" }));
    await measure("Card metadata", page.locator("[data-task] .text-muted-foreground"));
    await page.locator("[data-task=T-201] button").last().click();
    await page.waitForURL(url + "#flow/detail");
    await page.getByRole("button", { name: /CI #882/ }).click();
    await page.waitForURL(url + "#flow/triage");
    await page.getByRole("button", { name: "Phân tích bằng AI" }).click();
    await measure("AI confidence", page.getByText(/Độ tin cậy trung bình/));
    await page.goto(url + "#table");
    for (const name of ["Cao", "Trung bình"]) await measure(name, page.getByText(name, { exact: true }));
    await page.goto(url + "#shadcn");
    await page.getByRole("button", { name: /Hạn hoàn thành:/ }).click();
    await measure("Date popover", page.getByRole("button", { name: "Xoá hạn hoàn thành" }));
    await page.keyboard.press("Escape");
    await page.goto(url + "#mantine");
    await measure("Donut center", page.locator(".mantine-DonutChart-label"));
    await measure("Mantine action", page.getByRole("button", { name: "Mở Spotlight" }));
    await page.goto(url + "#feedback");
    await page.getByRole("button", { name: "Thành công", exact: true }).click();
    await measure("Sonner", page.locator("[data-sonner-toast] [data-title]"));
    await page.close();
  }
  console.log(results.length, Math.min(...results.map((r) => r.ratio)));
  assert.deepEqual(
    results.filter((r) => r.ratio < 4.5),
    [],
  );
} finally {
  await writeFile("evidence/contrast.json", JSON.stringify(results, null, 2));
  await browser.close();
}
