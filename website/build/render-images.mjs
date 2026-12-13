// Makes the site's raster images and commits nothing by itself: run it on a machine with
// Microsoft Edge or Google Chrome, then commit what changed under website/assets/.
//
//   npm run render:images          (EDGE_PATH or CHROME_PATH can point at the browser)
//
// - Icons and the logo come from the app icon of the design team (design/icon/telemote-icon-1024.png),
//   scaled down here in linear light, so the site shows exactly the app's icon.
// - Open Graph images (1200 x 630, one per language) are web pages screenshotted by the browser
//   in headless mode: the hero scene, the logo and the localized headline. No TV brand names:
//   those appear only as text next to the non-affiliation disclaimer.

import { execFileSync } from 'node:child_process';
import { existsSync, statSync } from 'node:fs';
import { mkdir, mkdtemp, readFile, rm, writeFile } from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import { pathToFileURL } from 'node:url';

import { languages } from '../site.config.mjs';
import { ROOT, minifyCss, themeCss } from './build.mjs';
import { html, raw } from './lib/html.mjs';
import { context, loadContent } from './lib/i18n.mjs';
import { decodePng, encodePng } from './lib/png.mjs';
import { stage } from './templates/visuals.mjs';

const ICON_SOURCE = path.resolve(ROOT, '..', 'design', 'icon', 'telemote-icon-1024.png');
const ICONS_DIR = path.join(ROOT, 'assets', 'icons');
const OG_DIR = path.join(ROOT, 'assets', 'og');
/** Corner radius of the rounded icon, as a share of its size (close to the iOS icon shape). */
const CORNER = 0.2237;

// ---------- Scaling ----------

const toLinear = Array.from({ length: 256 }, (_, i) => {
  const c = i / 255;
  return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
});
const toSrgb = (v) => {
  const c = Math.min(1, Math.max(0, v));
  return Math.round(255 * (c <= 0.0031308 ? 12.92 * c : 1.055 * c ** (1 / 2.4) - 0.055));
};

/** Box-filter weights mapping `from` source pixels onto `to` target pixels. */
function weights(from, to) {
  const scale = from / to;
  return Array.from({ length: to }, (_, t) => {
    const a = t * scale;
    const b = (t + 1) * scale;
    const list = [];
    for (let s = Math.floor(a); s < Math.ceil(b); s++) {
      const w = Math.min(b, s + 1) - Math.max(a, s);
      if (w > 1e-9) list.push([s, w / scale]);
    }
    return list;
  });
}

/** Area-averaging downscale of an RGBA image, in linear light with premultiplied alpha. */
function resize(src, width, height, size) {
  const wx = weights(width, size);
  const wy = weights(height, size);
  const rows = new Float64Array(height * size * 4);
  for (let y = 0; y < height; y++) {
    for (let tx = 0; tx < size; tx++) {
      let r = 0, g = 0, b = 0, a = 0;
      for (const [sx, w] of wx[tx]) {
        const i = (y * width + sx) * 4;
        const alpha = (src[i + 3] / 255) * w;
        r += toLinear[src[i]] * alpha;
        g += toLinear[src[i + 1]] * alpha;
        b += toLinear[src[i + 2]] * alpha;
        a += alpha;
      }
      const o = (y * size + tx) * 4;
      rows[o] = r; rows[o + 1] = g; rows[o + 2] = b; rows[o + 3] = a;
    }
  }
  const out = Buffer.alloc(size * size * 4);
  for (let ty = 0; ty < size; ty++) {
    for (let tx = 0; tx < size; tx++) {
      let r = 0, g = 0, b = 0, a = 0;
      for (const [sy, w] of wy[ty]) {
        const i = (sy * size + tx) * 4;
        r += rows[i] * w; g += rows[i + 1] * w; b += rows[i + 2] * w; a += rows[i + 3] * w;
      }
      const o = (ty * size + tx) * 4;
      out[o] = a > 0 ? toSrgb(r / a) : 0;
      out[o + 1] = a > 0 ? toSrgb(g / a) : 0;
      out[o + 2] = a > 0 ? toSrgb(b / a) : 0;
      out[o + 3] = Math.round(Math.min(1, a) * 255);
    }
  }
  return out;
}

/** Cuts the corners of a square image to a rounded square (8 x 8 samples per edge pixel). */
function roundCorners(rgba, size, fraction = CORNER) {
  const r = size * fraction;
  const inside = (x, y) => {
    const cx = Math.min(Math.max(x, r), size - r);
    const cy = Math.min(Math.max(y, r), size - r);
    return (x - cx) ** 2 + (y - cy) ** 2 <= r * r;
  };
  const out = Buffer.from(rgba);
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      if (x > r && x < size - r - 1) continue;
      if (y > r && y < size - r - 1) continue;
      let hits = 0;
      for (let sy = 0; sy < 8; sy++) for (let sx = 0; sx < 8; sx++) if (inside(x + (sx + 0.5) / 8, y + (sy + 0.5) / 8)) hits++;
      const i = (y * size + x) * 4 + 3;
      out[i] = Math.round((out[i] * hits) / 64);
    }
  }
  return out;
}

/** An .ico file holding PNG images (supported by every current browser). */
function ico(images) {
  const header = Buffer.alloc(6 + 16 * images.length);
  header.writeUInt16LE(0, 0);
  header.writeUInt16LE(1, 2);
  header.writeUInt16LE(images.length, 4);
  let offset = header.length;
  images.forEach(({ size, png }, i) => {
    const e = 6 + 16 * i;
    header[e] = size >= 256 ? 0 : size;
    header[e + 1] = size >= 256 ? 0 : size;
    header.writeUInt16LE(1, e + 4); // planes
    header.writeUInt16LE(32, e + 6); // bits per pixel
    header.writeUInt32LE(png.length, e + 8);
    header.writeUInt32LE(offset, e + 12);
    offset += png.length;
  });
  return Buffer.concat([header, ...images.map((image) => image.png)]);
}

async function renderIcons() {
  const source = decodePng(await readFile(ICON_SOURCE));
  if (source.width !== source.height) throw new Error('The app icon must be square');
  const pixels = source.rgba();
  const square = (size) => resize(pixels, source.width, source.height, size);
  const rounded = (size) => roundCorners(square(size), size);
  const png = (size, data) => encodePng(size, size, data);

  await mkdir(ICONS_DIR, { recursive: true });
  const files = {
    // iOS rounds the corners itself.
    'apple-touch-icon.png': png(180, square(180)),
    'icon-192.png': png(192, rounded(192)),
    'icon-512.png': png(512, rounded(512)),
    // Maskable icons fill the square; the app icon keeps its content in the central 80 %.
    'icon-maskable-512.png': png(512, square(512)),
    // The logo in the header (34 px) and in the download panels (88 px), at 2x and 3x.
    'logo-68.png': png(68, rounded(68)),
    'logo-102.png': png(102, rounded(102)),
    'logo-176.png': png(176, rounded(176)),
    'logo-264.png': png(264, rounded(264)),
    'favicon.ico': ico([16, 32, 48].map((size) => ({ size, png: png(size, rounded(size)) }))),
  };
  for (const [name, data] of Object.entries(files)) await writeFile(path.join(ICONS_DIR, name), data);
  return Object.keys(files);
}

// ---------- Open Graph images ----------

function findBrowser() {
  const candidates = [
    process.env.EDGE_PATH,
    process.env.CHROME_PATH,
    'C:/Program Files (x86)/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Microsoft/Edge/Application/msedge.exe',
    'C:/Program Files/Google/Chrome/Application/chrome.exe',
    '/Applications/Microsoft Edge.app/Contents/MacOS/Microsoft Edge',
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/usr/bin/microsoft-edge',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium',
  ].filter(Boolean);
  const found = candidates.find((candidate) => existsSync(candidate));
  if (!found) throw new Error('No Edge or Chrome found: set EDGE_PATH or CHROME_PATH');
  return found;
}

const OG_CSS = `
html, body { margin: 0; width: 1200px; height: 630px; overflow: hidden; background: #060A1E; }
*, *::before, *::after { animation: none !important; transition: none !important; }
.og {
  position: relative; width: 1200px; height: 630px; box-sizing: border-box; overflow: hidden;
  display: grid; grid-template-columns: 560px 1fr; align-items: center; gap: 24px; padding: 0 56px 0 72px;
  color: #EDF0F7;
  background:
    radial-gradient(50% 70% at 78% 36%, rgb(35 206 225 / 0.28), transparent 70%),
    radial-gradient(40% 60% at 8% 0%, rgb(88 112 228 / 0.30), transparent 70%),
    linear-gradient(160deg, #0F1740, #060A1E 70%);
}
[dir="rtl"] .og { padding: 0 72px 0 56px; }
.og-brand { display: flex; align-items: center; gap: 16px; font-size: 34px; font-weight: 750; letter-spacing: -0.02em; }
.og-brand img { width: 72px; height: 72px; border-radius: 16px; box-shadow: 0 16px 40px -12px rgb(35 206 225 / 0.6); }
.og-title { margin: 40px 0 0; font-size: 68px; line-height: 1.04; font-weight: 800; letter-spacing: -0.04em; color: #fff; }
[lang="ar"] .og-title { line-height: 1.3; letter-spacing: 0; }
.og-sub { margin: 22px 0 0; font-size: 27px; line-height: 1.35; color: #A8B0C7; font-weight: 600; }
.og-brands { margin: 30px 0 0; font-size: 22px; color: #23CEE1; font-weight: 700; letter-spacing: 0.01em; }
.og-url { position: absolute; bottom: 30px; inset-inline-start: 72px; font-size: 20px; color: #A8B0C7; font-weight: 600; letter-spacing: 0.02em; }
.og .stage { width: 520px; border-radius: 32px; justify-self: end; }
`;

/**
 * Waits until the browser has written a complete PNG: on Windows Edge's launcher returns at once
 * and the headless browser writes the screenshot a moment later.
 */
async function waitForPng(file, timeoutMs = 60000) {
  const deadline = Date.now() + timeoutMs;
  let lastSize = -1;
  while (Date.now() < deadline) {
    const size = statSync(file, { throwIfNoEntry: false })?.size ?? -1;
    if (size > 0 && size === lastSize) {
      const bytes = await readFile(file);
      // A PNG ends with its IEND chunk: 4 bytes of length, "IEND", 4 bytes of CRC.
      if (bytes.subarray(-8, -4).toString('latin1') === 'IEND') return decodePng(bytes);
    }
    lastSize = size;
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  throw new Error(`${file} was not written within ${timeoutMs / 1000} s`);
}

async function renderOgImages(browser, content) {
  const css = minifyCss(themeCss() + (await readFile(path.join(ROOT, 'src', 'site.css'), 'utf8')));
  const work = await mkdtemp(path.join(os.tmpdir(), 'telemote-og-'));
  const iconUrl = pathToFileURL(ICON_SOURCE).href;
  await mkdir(OG_DIR, { recursive: true });
  const written = [];
  try {
    for (const language of languages) {
      const ctx = context(language.code, content[language.code]);
      const c = ctx.content.common;
      const h = ctx.content.pages.home;
      const page = `<!DOCTYPE html>${html`<html lang="${language.code}" dir="${language.dir}"><head><meta charset="utf-8"><style>${raw(css)}${raw(OG_CSS)}</style></head>
<body><div class="og">
<div class="og-copy">
<div class="og-brand"><img src="${iconUrl}" alt="">Telemote</div>
<p class="og-title">${h.hero.title}</p>
<p class="og-sub">${h.hero.eyebrow}</p>
<p class="og-brands">${h.brands.title}</p>
</div>
${stage({ id: 'og', tvName: c.stage.tvName, status: c.stage.status, ok: c.stage.ok, ch: c.stage.ch, label: '' })}
<p class="og-url">www.telemote.help</p>
</div></body></html>`}`;
      const htmlFile = path.join(work, `og-${language.code}.html`);
      const out = path.join(OG_DIR, `og-${language.code}.png`);
      await writeFile(htmlFile, page);
      await rm(out, { force: true });
      execFileSync(browser, [
        '--headless=new',
        '--disable-gpu',
        '--hide-scrollbars',
        '--no-first-run',
        // One profile per image: a browser still running on a profile would swallow the next call.
        `--user-data-dir=${path.join(work, `profile-${language.code}`)}`,
        `--screenshot=${out}`,
        '--window-size=1200,630',
        pathToFileURL(htmlFile).href,
      ], { stdio: 'ignore' });
      const { width, height } = await waitForPng(out);
      if (width !== 1200 || height !== 630) throw new Error(`${out} is ${width}x${height}, expected 1200x630`);
      written.push(path.relative(ROOT, out));
    }
  } finally {
    // The headless browsers may still hold their profiles for a moment.
    await rm(work, { recursive: true, force: true, maxRetries: 20, retryDelay: 500 }).catch(() => {});
  }
  return written;
}

const only = process.argv[2];
if (!only || only === 'icons') console.log('Icons:', (await renderIcons()).join(', '));
if (!only || only === 'og') console.log('Open Graph images:', (await renderOgImages(findBrowser(), await loadContent())).join(', '));
