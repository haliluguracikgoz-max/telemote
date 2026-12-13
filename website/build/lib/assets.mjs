// Fingerprinted assets: every file under website/assets/ is copied to dist/assets/ with a content
// hash in its name (`site.js` -> `site.3f2a9c1b7e.js`), so it can be cached for a year. Pages ask
// for an asset by its source path and get the hashed URL.

import { createHash } from 'node:crypto';
import { readFile, readdir, mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';

async function listFiles(dir, base = dir) {
  const entries = await readdir(dir, { withFileTypes: true });
  const files = await Promise.all(
    entries.map((entry) => {
      const full = path.join(dir, entry.name);
      return entry.isDirectory() ? listFiles(full, base) : [path.relative(base, full)];
    }),
  );
  return files.flat().sort();
}

export const contentHash = (buffer) => createHash('sha256').update(buffer).digest('hex').slice(0, 10);

export class AssetRegistry {
  constructor() {
    /** Source path (posix, relative to assets/) -> { url, bytes, width?, height? } */
    this.entries = new Map();
  }

  /** Copies every asset into `outDir/assets` with hashed names. */
  async collect(srcDir, outDir) {
    for (const rel of await listFiles(srcDir)) {
      const source = rel.split(path.sep).join('/');
      if (source.endsWith('.md')) continue;
      const bytes = await readFile(path.join(srcDir, rel));
      const ext = path.posix.extname(source);
      const hashed = `${source.slice(0, -ext.length)}.${contentHash(bytes)}${ext}`;
      const target = path.join(outDir, 'assets', ...hashed.split('/'));
      await mkdir(path.dirname(target), { recursive: true });
      await writeFile(target, bytes);
      this.entries.set(source, { url: `/assets/${hashed}`, bytes, ...imageSize(bytes, ext) });
    }
    return this;
  }

  /** Adds generated content (for example the script) as an asset. */
  async add(source, bytes, outDir) {
    const ext = path.posix.extname(source);
    const hashed = `${source.slice(0, -ext.length)}.${contentHash(bytes)}${ext}`;
    const target = path.join(outDir, 'assets', ...hashed.split('/'));
    await mkdir(path.dirname(target), { recursive: true });
    await writeFile(target, bytes);
    this.entries.set(source, { url: `/assets/${hashed}`, bytes });
  }

  get(source) {
    const entry = this.entries.get(source);
    if (!entry) throw new Error(`Unknown asset "${source}"`);
    return entry;
  }

  url(source) {
    return this.get(source).url;
  }
}

/** Width and height of a PNG or SVG file (for the width/height attributes of <img>). */
export function imageSize(bytes, ext) {
  if (ext === '.png' && bytes.length > 24 && bytes.readUInt32BE(12) === 0x49484452) {
    return { width: bytes.readUInt32BE(16), height: bytes.readUInt32BE(20) };
  }
  if (ext === '.svg') {
    const head = bytes.toString('utf8', 0, Math.min(bytes.length, 2000));
    const tag = head.match(/<svg\b[^>]*>/)?.[0] ?? '';
    const viewBox = tag.match(/viewBox="([\d.\s-]+)"/)?.[1]?.trim().split(/\s+/).map(Number);
    if (viewBox?.length === 4) return { width: viewBox[2], height: viewBox[3] };
  }
  return {};
}
