// Local preview of website/dist that behaves like the host: clean URLs (`/support/` serves
// support/index.html), the rules of `_redirects` (applied when no file matches), the headers of
// `_headers` (including the CSP) and /404.html for unknown paths. Run: npm run serve [port]
// With `npm run serve -- --mock-api` it also answers the account deletion endpoints itself
// (build/mock-api.mjs) and points the deletion form at them, so no request reaches our API.

import { createReadStream } from 'node:fs';
import { readFile, stat } from 'node:fs/promises';
import { createServer } from 'node:http';
import path from 'node:path';

import { site } from '../site.config.mjs';
import { DIST } from './build.mjs';
import { handleMockApi } from './mock-api.mjs';

const TYPES = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
  '.ico': 'image/x-icon',
  '.xml': 'application/xml; charset=utf-8',
  '.txt': 'text/plain; charset=utf-8',
  '.webmanifest': 'application/manifest+json; charset=utf-8',
};

/** Parses `_headers`: a path pattern, then indented `Name: value` lines. */
function parseHeaders(text) {
  const rules = [];
  for (const line of text.split('\n')) {
    if (!line.trim()) continue;
    if (!/^\s/.test(line)) rules.push({ pattern: line.trim(), headers: {} });
    else {
      const at = line.indexOf(':');
      rules.at(-1).headers[line.slice(0, at).trim()] = line.slice(at + 1).trim();
    }
  }
  return rules;
}

const matches = (pattern, urlPath) =>
  pattern.endsWith('*') ? urlPath.startsWith(pattern.slice(0, -1)) : pattern === urlPath;

async function fileFor(urlPath) {
  const target = path.join(DIST, ...decodeURIComponent(urlPath).split('/').filter(Boolean));
  if (!target.startsWith(DIST)) return null;
  try {
    const info = await stat(target);
    if (info.isFile()) return target;
    if (info.isDirectory() && urlPath.endsWith('/')) {
      const index = path.join(target, 'index.html');
      if ((await stat(index)).isFile()) return index;
    }
  } catch {
    return null;
  }
  return null;
}

const args = process.argv.slice(2);
const mockApi = args.includes('--mock-api');
const port = Number(args.find((arg) => /^\d+$/.test(arg)) ?? 4321);
const headerRules = parseHeaders(await readFile(path.join(DIST, '_headers'), 'utf8'));
const redirects = (await readFile(path.join(DIST, '_redirects'), 'utf8'))
  .split('\n')
  .filter((line) => line.trim())
  .map((line) => line.trim().split(/\s+/));

createServer(async (request, response) => {
  if (mockApi && (await handleMockApi(request, response))) return;
  const url = new URL(request.url ?? '/', `http://localhost:${port}`);
  const headers = Object.assign({}, ...headerRules.filter((r) => matches(r.pattern, url.pathname)).map((r) => r.headers));
  // Local preview over plain HTTP: HSTS and the upgrade directive would only get in the way.
  delete headers['Strict-Transport-Security'];
  if (headers['Content-Security-Policy']) {
    headers['Content-Security-Policy'] = headers['Content-Security-Policy'].replace('; upgrade-insecure-requests', '');
    if (mockApi) {
      headers['Content-Security-Policy'] = headers['Content-Security-Policy'].replace(`connect-src ${site.apiOrigin}`, "connect-src 'self'");
    }
  }

  let file = await fileFor(url.pathname);
  if (!file) {
    const rule = redirects.find(([from]) => from === url.pathname);
    if (rule) {
      response.writeHead(Number(rule[2] ?? 301), { ...headers, Location: rule[1] });
      response.end();
      return;
    }
  }
  let status = 200;
  if (!file) {
    file = path.join(DIST, '404.html');
    status = 404;
  }
  const type = TYPES[path.extname(file)] ?? 'application/octet-stream';
  if (mockApi && file.endsWith('.html')) {
    const page = (await readFile(file, 'utf8')).replaceAll(`data-api="${site.apiOrigin}"`, `data-api="http://localhost:${port}"`);
    response.writeHead(status, { ...headers, 'Content-Type': type });
    response.end(page);
    return;
  }
  response.writeHead(status, { ...headers, 'Content-Type': type });
  createReadStream(file).pipe(response);
}).listen(port, () => console.log(`Serving ${DIST} on http://localhost:${port}${mockApi ? ' with the mock API' : ''}`));
