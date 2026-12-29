// Run with Vite on 4180. Sample only pixels whose glyph mask changes between white and black fills.
import assert from "node:assert/strict";
let cells = 0;
import {
  withBrowser,
  withPage,
  openProduct,
  productUrl,
  button,
  setAppearance,
  settle,
} from "../../../component-gallery/tests/product-harness.mjs";
import { createRequire } from "node:module";
const axe = createRequire(
  new URL("../../../component-gallery/package.json", import.meta.url),
).resolve("axe-core/axe.min.js");
async function measure(p, target) {
  const el = p.locator(target).first();
  await el.evaluate((n) =>
    n.scrollIntoView({
      block: "center",
      inline: "center",
      behavior: "instant",
    }),
  );
  await settle(p);
  const info = await el.evaluate((n) => {
    const r = n.getBoundingClientRect(),
      s = getComputedStyle(n);
    const ctx = document.createElement("canvas").getContext("2d");
    ctx.fillStyle = s.color;
    ctx.fillRect(0, 0, 1, 1);
    const fg = [...ctx.getImageData(0, 0, 1, 1).data];
    const original = n.getAttribute("style");
    n.style.setProperty("-webkit-text-fill-color", "transparent", "important");
    return {
      original,
      fg,
      size: parseFloat(s.fontSize),
      weight: +s.fontWeight,
      x: Math.max(0, Math.floor(r.left)),
      y: Math.max(0, Math.floor(r.top)),
      right: Math.min(innerWidth, Math.ceil(r.right)),
      bottom: Math.min(innerHeight, Math.ceil(r.bottom)),
    };
  });
  const { x, y, right, bottom } = info;
  const shot = () =>
    p
      .screenshot({
        clip: { x, y, width: right - x, height: bottom - y },
        animations: "disabled",
      })
      .then((b) => b.toString("base64"));
  const bg = await shot();
  await el.evaluate((n) =>
    n.style.setProperty("-webkit-text-fill-color", "white", "important"),
  );
  const white = await shot();
  await el.evaluate((n) =>
    n.style.setProperty("-webkit-text-fill-color", "black", "important"),
  );
  const black = await shot();
  return el.evaluate(
    async (n, { info, bg, white, black }) => {
      if (info.original === null) n.removeAttribute("style");
      else n.setAttribute("style", info.original);
      const pixels = async (src) => {
        const img = new Image();
        img.src = "data:image/png;base64," + src;
        await img.decode();
        const c = document.createElement("canvas");
        c.width = img.width;
        c.height = img.height;
        const ctx = c.getContext("2d");
        ctx.drawImage(img, 0, 0);
        return ctx.getImageData(0, 0, c.width, c.height).data;
      };
      const [b, w, k] = await Promise.all([bg, white, black].map(pixels));
      const lum = (rgb) =>
        [0.2126, 0.7152, 0.0722].reduce((v, a, i) => {
          const x = rgb[i] / 255;
          return (
            v + a * (x <= 0.04045 ? x / 12.92 : ((x + 0.055) / 1.055) ** 2.4)
          );
        }, 0.05);
      let min = Infinity,
        count = 0;
      for (let j = 0; j < b.length; j += 4)
        if (w[j] - k[j] > 30) {
          const back = b.slice(j, j + 3),
            ratio = lum(info.fg) / lum(back);
          min = Math.min(min, Math.max(ratio, 1 / ratio));
          count++;
        }
      return { min, count, size: info.size, weight: info.weight, fg: info.fg };
    },
    { info, bg, white, black },
  );
}
await withBrowser(async (browser) => {
  for (const [route, widths] of [
    ["workspaces/new", [1440, 1280, 768, 390, 360]],
    ["first-board", [768, 390, 360]],
    ["board", [768, 390]],
    ["calendar", [1280, 390]],
    ["sprint", [1440]],
    ["triage", [1440, 1280, 768, 390]],
  ]) {
    await withPage(browser, {}, { reducedMotion: "reduce" }, async (p) => {
      if (route === "first-board" || route === "workspaces/new") {
        await p.goto(productUrl("workspaces/new"));
        await p.locator("main h1").first().waitFor();
        if (route === "first-board") {
          await setAppearance(p, { lang: "en", theme: "light" });
          const ws = p.getByRole("textbox", { name: "Workspace name" });
          await ws.fill("Release Team");
          await ws.press("Enter");
          await button(p, "Create first board").click();
          const name = p.getByRole("textbox", { name: "Board name" });
          await name.fill("Launch");
          await name.press("Enter");
          await p.locator("[data-first-board]").waitFor();
        }
      } else await openProduct(p, route);
      await p.addScriptTag({ path: axe });
      for (const width of widths)
        for (const lang of ["vi", "en"])
          for (const theme of ["light", "dark"]) {
            const height = ["first-board", "workspaces/new"].includes(route)
              ? width >= 768
                ? 900
                : 800
              : { 1440: 900, 1280: 720, 768: 1024, 390: 844 }[width];
            await p.setViewportSize({ width, height });
            await setAppearance(p, { lang, theme });
            await settle(p);
            await p.evaluate(() => {
              window.scrollTo(0, 0);
              for (const n of document.querySelectorAll("*"))
                if (n.scrollLeft) n.scrollLeft = 0;
            });
            await settle(p);
            const targets = await p.evaluate(async () => {
              const result = await window.axe.run(document, {
                runOnly: ["color-contrast"],
              });
              return [...result.incomplete, ...result.violations].flatMap((v) =>
                v.nodes.map((n) => n.target[0]),
              );
            });
            const measurements = [];
            for (const target of targets)
              measurements.push({ target, ...(await measure(p, target)) });
            console.log(
              JSON.stringify({ route, width, lang, theme, measurements }),
            );
            cells++;
            for (const m of measurements) {
              assert.ok(m.count > 0 && m.fg[3] === 255, m.target);
              const large =
                m.size >= 24 || (m.weight >= 700 && m.size >= 18.67);
              assert.ok(m.min >= (large ? 3 : 4.5), JSON.stringify(m));
            }
          }
    });
  }
});

assert.equal(cells, 68);
