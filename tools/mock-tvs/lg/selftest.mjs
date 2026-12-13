#!/usr/bin/env node
// Self-test of the LG mock TV against shared/protocol-fixtures/lg. It validates every fixture file,
// replays every replayable fixture case against a fresh in-process mock (three variants), injects
// every fuzz case and checks further mock behaviours. Loopback (127.0.0.1) and ephemeral ports
// only: it never contacts a real TV or any other device.
//
//   node tools/mock-tvs/lg/selftest.mjs [--filter <text>] [--verbose]
//
// Exit code 0 when every check passes.

import { X509Certificate } from 'node:crypto';
import dgram from 'node:dgram';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import http from 'node:http';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

import {
  FIXTURE_CLIENT_KEY, FIXTURE_HOST, FIXTURE_SCHEMA, FIXTURE_WS_PORT, FIXTURE_WSS_PORT, fuzzFrameBytes, fuzzMessageText, loadFixtures,
} from './lib/fixtures.mjs';
import { checkFixtures } from './gen-fixtures.mjs';
import { DEFAULT_CERT, DEFAULT_KEY, DEFAULT_OPTIONS, MockLgTv, PROFILES } from './lib/mock-tv.mjs';
import { encodePointerMessage, parsePointerMessage } from './lib/pointer-protocol.mjs';
import { connectWebSocket } from './lib/websocket.mjs';

const HERE = dirname(fileURLToPath(import.meta.url));
const DOC = resolve(HERE, '../../../docs/protocols/lg.md');
const args = process.argv.slice(2);
const filter = args.includes('--filter') ? args[args.indexOf('--filter') + 1] : null;
const verbose = args.includes('--verbose');

const fx = loadFixtures();
const MANIFEST = fx['manifest.json'].manifest;
const CERT_PEM = readFileSync(DEFAULT_CERT);
const KEY_PEM = readFileSync(DEFAULT_KEY);
const KEY = FIXTURE_CLIENT_KEY;

// ---------------------------------------------------------------------- tiny test runner

const results = [];
const started = Date.now();

async function test(name, fn, timeoutMs = 30000) {
  if (filter && !name.includes(filter)) return;
  const t0 = Date.now();
  let timer;
  try {
    await Promise.race([
      fn(),
      new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error(`timed out after ${timeoutMs} ms`)), timeoutMs);
      }),
    ]);
    results.push({ name, ok: true, ms: Date.now() - t0 });
    if (verbose) console.log(`ok   ${name} (${Date.now() - t0} ms)`);
  } catch (error) {
    results.push({ name, ok: false, ms: Date.now() - t0, error: error?.message ?? String(error) });
    console.log(`FAIL ${name}\n     ${error?.message ?? error}`);
  } finally {
    clearTimeout(timer);
  }
}

function check(condition, message) {
  if (!condition) throw new Error(message);
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function waitFor(predicate, timeoutMs, what) {
  const end = Date.now() + timeoutMs;
  while (Date.now() < end) {
    if (predicate()) return;
    await sleep(10);
  }
  throw new Error(`timed out waiting for ${what}`);
}

function truncate(text, max = 160) {
  return text.length > max ? `${text.slice(0, max)}... (${text.length} chars)` : text;
}

function deepEqual(a, b) {
  if (a === b) return true;
  if (typeof a !== 'object' || typeof b !== 'object' || a === null || b === null) return false;
  if (Array.isArray(a) !== Array.isArray(b)) return false;
  if (Array.isArray(a)) return a.length === b.length && a.every((x, i) => deepEqual(x, b[i]));
  const ka = Object.keys(a);
  return ka.length === Object.keys(b).length && ka.every((k) => Object.hasOwn(b, k) && deepEqual(a[k], b[k]));
}

function firstDiff(a, b, path = '') {
  if (deepEqual(a, b)) return null;
  if (a && b && typeof a === 'object' && typeof b === 'object' && Array.isArray(a) === Array.isArray(b)) {
    for (const k of new Set([...Object.keys(a), ...Object.keys(b)])) {
      const d = firstDiff(a[k], b[k], `${path}.${k}`);
      if (d) return d;
    }
  }
  return `${path || '(root)'}: expected ${truncate(JSON.stringify(a) ?? 'nothing', 100)}, got ${truncate(JSON.stringify(b) ?? 'nothing', 100)}`;
}

function getPath(obj, path) {
  return path.split('.').reduce((v, k) => (v !== null && typeof v === 'object' ? v[k] : undefined), obj);
}

function setPath(obj, path, value) {
  const keys = path.split('.');
  const last = keys.pop();
  const parent = keys.reduce((v, k) => v[k], obj);
  parent[last] = value;
}

// ---------------------------------------------------------------------- WebSocket peer

class Peer {
  constructor(conn) {
    this.conn = conn;
    this.queue = [];
    this.waiters = [];
    this.closed = null;
    this.protocolErrors = [];
    this.pongs = [];
    conn.on('message', (text) => this.#push({ kind: 'text', text }));
    conn.on('binary', (data) => this.#push({ kind: 'binary', data }));
    conn.on('pong', (payload) => this.pongs.push(payload.toString('utf8')));
    conn.on('protocol-error', (e) => this.protocolErrors.push(e));
    conn.on('close', (info) => {
      this.closed = info;
      this.#push({ kind: 'close', ...info });
    });
  }

  #push(event) {
    const waiter = this.waiters.shift();
    if (waiter) waiter(event);
    else this.queue.push(event);
  }

  /** Next event (text / binary / close) or null after timeoutMs. */
  next(timeoutMs = 3000) {
    if (this.queue.length) return Promise.resolve(this.queue.shift());
    return new Promise((resolveEvent) => {
      const waiter = (event) => {
        clearTimeout(timer);
        resolveEvent(event);
      };
      const timer = setTimeout(() => {
        const index = this.waiters.indexOf(waiter);
        if (index >= 0) this.waiters.splice(index, 1);
        resolveEvent(null);
      }, timeoutMs);
      this.waiters.push(waiter);
    });
  }

  unshift(event) {
    this.queue.unshift(event);
  }

  send(obj) {
    this.conn.send(JSON.stringify(obj));
  }

  async json(what, timeoutMs = 3000) {
    const event = await this.next(timeoutMs);
    check(event?.kind === 'text', `expected ${what}, got ${describe(event)}`);
    return JSON.parse(event.text);
  }

  async request(id, uri, payload = {}, type = 'request') {
    this.send({ type, id, uri, payload });
    return this.json(`the reply to ${uri}`);
  }

  close() {
    this.conn.terminate();
  }
}

function describe(event) {
  if (!event) return 'nothing (timeout)';
  if (event.kind === 'text') return `frame ${truncate(event.text)}`;
  if (event.kind === 'close') return `close ${event.code}${event.reason ? ` "${event.reason}"` : ''}`;
  return event.kind;
}

async function observe(peer, ms) {
  const events = [];
  const end = Date.now() + ms;
  for (;;) {
    const left = end - Date.now();
    if (left <= 0) break;
    const event = await peer.next(left);
    if (!event) break;
    events.push(event);
    if (event.kind === 'close') break;
  }
  return events;
}

// ---------------------------------------------------------------------- mock helpers

async function startMock(options = {}) {
  const mock = new MockLgTv({
    fixtures: fx, certPem: CERT_PEM, keyPem: KEY_PEM, host: '127.0.0.1', wsPort: 0, wssPort: 0,
    // Short timers keep the run fast; the pairing timeout stays long (slow CI runners) except in
    // the fixture cases that simulate it with a clock step.
    promptDelayMs: 20, promptTimeoutMs: 10000, offDelayMs: 50, wakeDelayMs: 50, ...options,
  });
  return mock.start();
}

async function withMock(options, fn) {
  const mock = await startMock(options);
  try {
    return await fn(mock);
  } finally {
    await mock.stop();
  }
}

async function connect(mock, { transport = 'wss', path = '/', headers } = {}) {
  const port = transport === 'wss' ? mock.wssPort : mock.wsPort;
  return new Peer(await connectWebSocket(`${transport}://127.0.0.1:${port}${path}`, { timeoutMs: 3000, headers }));
}

async function hello(peer) {
  peer.send({ id: 'selftest_hello', type: 'hello', payload: {} });
  const reply = await peer.json('the hello reply');
  check(reply.type === 'hello' && reply.payload?.protocolVersion === 1, `bad hello reply ${JSON.stringify(reply)}`);
  return reply;
}

async function register(peer, { manifest = MANIFEST, key = KEY, expectPrompt = false } = {}) {
  await hello(peer);
  const info = await peer.request('selftest_sysinfo', 'ssap://system/getSystemInfo');
  check(info.type === 'response' && info.payload?.returnValue === true, `getSystemInfo failed: ${JSON.stringify(info)}`);
  peer.send({ type: 'register', id: 'selftest_register', payload: { forcePairing: false, pairingType: 'PROMPT', ...(key ? { 'client-key': key } : {}), manifest } });
  let reply = await peer.json('the register reply');
  if (expectPrompt) {
    check(reply.type === 'response' && reply.payload?.pairingType === 'PROMPT', `expected the PROMPT acknowledgement, got ${JSON.stringify(reply)}`);
    reply = await peer.json('registered');
  }
  check(reply.type === 'registered' && reply.id === 'selftest_register', `registration failed: ${JSON.stringify(reply)}`);
  return reply;
}

async function openPointer(peer) {
  const reply = await peer.request('selftest_pointer', 'ssap://com.webos.service.networkinput/getPointerInputSocket');
  const socketPath = reply.payload?.socketPath;
  check(reply.type === 'response' && typeof socketPath === 'string', `no socketPath: ${JSON.stringify(reply)}`);
  const url = new URL(socketPath);
  check(url.hostname === '127.0.0.1', `socketPath host ${url.hostname} is not the mock address`);
  check(/^\/resources\/[0-9A-Za-z]+\/netinput\.pointer\.sock$/.test(url.pathname), `socketPath ${socketPath} does not match the documented pattern`);
  return new Peer(await connectWebSocket(socketPath, { timeoutMs: 3000, maxPayload: 8192 }));
}

/** Map the mock's real host:port back to the fixture address before comparing. */
function normalizer(mock) {
  const rules = [[mock.wsPort, FIXTURE_WS_PORT], [mock.wssPort, FIXTURE_WSS_PORT]]
    .map(([actual, fixture]) => [new RegExp(`127\\.0\\.0\\.1:${actual}(?!\\d)`, 'g'), `${FIXTURE_HOST}:${fixture}`]);
  const map = (v) => {
    if (typeof v === 'string') return rules.reduce((s, [re, to]) => s.replace(re, to), v);
    if (Array.isArray(v)) return v.map(map);
    if (v && typeof v === 'object') return Object.fromEntries(Object.entries(v).map(([k, x]) => [k, map(x)]));
    return v;
  };
  return map;
}

function magicPacket(mac) {
  const bytes = Buffer.from(mac.replaceAll(':', ''), 'hex');
  return Buffer.concat([Buffer.alloc(6, 0xff), ...Array.from({ length: 16 }, () => bytes)]);
}

function sendUdp(bytes, port) {
  // Loopback only: never the fixture's broadcast address.
  return new Promise((resolveSend, reject) => {
    const socket = dgram.createSocket('udp4');
    socket.send(bytes, port, '127.0.0.1', (error) => {
      socket.close();
      if (error) reject(error);
      else resolveSend();
    });
  });
}

async function expectRefused(mock) {
  let conn = null;
  try {
    conn = await connectWebSocket(`wss://127.0.0.1:${mock.wssPort}/`, { timeoutMs: 1000 });
  } catch {
    return;
  }
  conn.terminate();
  throw new Error('a connection succeeded while the TV is off');
}

function httpGet(url) {
  return new Promise((resolveGet, reject) => {
    http.get(url, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolveGet({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    }).on('error', reject);
  });
}

// ---------------------------------------------------------------------- fixture validation

const EVIDENCE = new Set(['capture', 'reference', 'synthetic']);
const TV_TYPES = new Set(['hello', 'response', 'error', 'registered']);
const CLIENT_TYPES = new Set(['hello', 'register', 'request', 'subscribe', 'unsubscribe']);
const USER_ACTIONS = new Set(['accept-prompt', 'decline-prompt', 'read-pin', 'tv-remote', 'focus-text-field', 'uninstall-app']);
const REPLAY_KEYS = new Set(['profile', 'transport', 'registered', 'afterHello', 'options', 'manifest', 'pointer', 'expectMalformed', 'wol', 'expectNoWake']);
const TV_STEP_KEYS = new Set(['from', 'on', 'json', 'dynamic', 'match', 'optional', 'unordered']);
const FUZZ_EXPECT = new Set([
  'ignore-frame', 'fail-request', 'treat-payload-as-empty', 'reject-field-values', 'refuse-to-connect', 'fail-pairing', 'cap-list',
  'sanitize-display', 'parse-deterministically', 'ignore-frame-or-parse', 'close-1002', 'close-1007', 'close-1009',
  'ignore-or-close-1003', 'accept-or-close-1002', 'connection-error', 'ignore', 'pong-same-payload',
]);
const EXPECTED_FILES = [
  'errors.json', 'fuzz-frames.json', 'fuzz-messages.json', 'handshake.json', 'manifest.json', 'pointer.json', 'ssap-apps.json',
  'ssap-audio.json', 'ssap-ime.json', 'ssap-power.json', 'ssap-system.json', 'ssap-tv.json', 'ssdp.json', 'subscriptions.json', 'wol.json',
];

function validateFixtureFiles() {
  const problems = [];
  const p = (where, text) => problems.push(`${where}: ${text}`);
  for (const file of EXPECTED_FILES) if (!fx[file]) p(file, 'missing');
  for (const [file, doc] of Object.entries(fx)) {
    if (doc.schema !== FIXTURE_SCHEMA) p(file, 'wrong schema');
    if (doc.brand !== 'lg') p(file, 'brand must be "lg"');
    if (typeof doc.area !== 'string' || typeof doc.description !== 'string' || doc.description === '') p(file, 'area / description missing');
    if (file === 'manifest.json') {
      validateManifest(doc.manifest, p);
      continue;
    }
    if (!Array.isArray(doc.cases) || doc.cases.length === 0) {
      p(file, 'no cases');
      continue;
    }
    const names = new Set();
    for (const c of doc.cases) {
      const where = `${file} / ${c.name}`;
      if (typeof c.name !== 'string' || c.name === '') p(file, 'case without a name');
      if (names.has(c.name)) p(where, 'duplicate case name');
      names.add(c.name);
      if (file.startsWith('fuzz-')) validateFuzzCase(file, c, where, p);
      else validateCase(c, where, p);
    }
  }
  return problems;
}

function validateManifest(m, p) {
  if (!m || m.manifestVersion !== 1 || typeof m.appVersion !== 'string' || !Array.isArray(m.permissions)) {
    p('manifest.json', 'malformed manifest');
    return;
  }
  for (const key of Object.keys(m)) if (!['manifestVersion', 'appVersion', 'permissions'].includes(key)) p('manifest.json', `unexpected key ${key} (no signed block, no signatures)`);
  if (new Set(m.permissions).size !== m.permissions.length) p('manifest.json', 'duplicate permission');
  for (const perm of m.permissions) if (!/^[A-Z_]+$/.test(perm) || perm.startsWith('TEST_')) p('manifest.json', `bad permission ${perm}`);
}

function validateCase(c, where, p) {
  if (typeof c.description !== 'string') p(where, 'description must be a string');
  if (!EVIDENCE.has(c.evidence)) p(where, `unknown evidence ${c.evidence}`);
  if (!Array.isArray(c.sources) || c.sources.some((u) => typeof u !== 'string' || !u.startsWith('https://'))) p(where, 'sources must be https URLs');
  if ((c.evidence === 'capture' || c.evidence === 'reference') && !c.sources?.length) p(where, `${c.evidence} without a source`);
  if (c.firmware !== undefined && typeof c.firmware !== 'string') p(where, 'firmware must be a string');
  if (!Object.hasOwn(c, 'replay')) p(where, 'replay missing (null for decode-only cases)');
  if (!Array.isArray(c.steps) || c.steps.length === 0) {
    p(where, 'no steps');
    return;
  }
  const replay = c.replay ?? null;
  if (replay) {
    for (const key of Object.keys(replay)) if (!REPLAY_KEYS.has(key)) p(where, `unknown replay key ${key}`);
    if (replay.profile !== undefined && !Object.hasOwn(PROFILES, replay.profile)) p(where, `unknown profile ${replay.profile}`);
    if (replay.transport !== undefined && !['ws', 'wss'].includes(replay.transport)) p(where, `unknown transport ${replay.transport}`);
    for (const key of Object.keys(replay.options ?? {})) if (!Object.hasOwn(DEFAULT_OPTIONS, key)) p(where, `unknown mock option ${key}`);
    if (c.steps.some((s) => s.on === 'ssdp')) p(where, 'ssdp steps cannot be replayed');
  }
  const clientIds = new Set();
  c.steps.forEach((s, i) => validateStep(s, `${where} step ${i + 1}`, p, clientIds, replay));
}

function validateStep(s, where, p, clientIds, replay) {
  switch (s.from) {
    case 'client':
      if (s.on === 'main') {
        checkFrame(s.json, CLIENT_TYPES, where, p);
        if (s.json?.id !== undefined) clientIds.add(JSON.stringify(s.json.id));
      } else if (s.on === 'pointer') {
        if (typeof s.text !== 'string') p(where, 'pointer step needs text');
      } else if (s.on === 'udp') {
        if (!/^(?:[0-9a-f]{2})+$/.test(s.hex ?? '') || !Number.isInteger(s.port)) p(where, 'udp step needs hex and port');
      } else if (s.on === 'ssdp') {
        if (typeof s.text !== 'string' || !s.text.endsWith('\r\n\r\n')) p(where, 'ssdp text must end with CRLF CRLF');
      } else {
        p(where, `unknown channel ${s.on}`);
      }
      return;
    case 'tv':
      if (s.on === 'ssdp') {
        if (typeof s.text !== 'string' || !s.text.startsWith('HTTP/1.1 200 OK\r\n') || !s.text.endsWith('\r\n\r\n')) p(where, 'bad SSDP reply');
        return;
      }
      if (s.on !== 'main') {
        p(where, `tv step on ${s.on}`);
        return;
      }
      if (s.json === undefined) {
        if (!(Number.isInteger(s.silenceMs) || s.closes === true)) p(where, 'tv step needs json, silenceMs or closes');
        return;
      }
      checkFrame(s.json, TV_TYPES, where, p);
      for (const key of Object.keys(s)) if (!TV_STEP_KEYS.has(key)) p(where, `unknown key ${key}`);
      if (s.json.type === 'error' && !/^\d{3} \S/.test(s.json.error ?? '')) p(where, 'error must be "<code> <text>"');
      if (replay && s.json.id !== undefined && !clientIds.has(JSON.stringify(s.json.id))) p(where, `TV frame id ${JSON.stringify(s.json.id)} was never sent by the client`);
      for (const path of s.dynamic ?? []) if (getPath(s.json, path) === undefined) p(where, `dynamic path ${path} is not in the frame`);
      for (const [path, pattern] of Object.entries(s.match ?? {})) {
        let matches = false;
        try {
          matches = new RegExp(pattern).test(String(getPath(s.json, path)));
        } catch {
          p(where, `invalid regex ${pattern}`);
        }
        if (!matches) p(where, `the fixture value at ${path} does not match its own regex`);
      }
      return;
    case 'user':
      if (!USER_ACTIONS.has(s.action)) p(where, `unknown user action ${s.action}`);
      return;
    case 'clock':
      if (!Number.isInteger(s.ms)) p(where, 'clock step needs ms');
      return;
    default:
      p(where, `unknown step source ${s.from}`);
  }
}

function checkFrame(json, types, where, p) {
  if (!json || typeof json !== 'object' || Array.isArray(json)) {
    p(where, 'frame must be a JSON object');
    return;
  }
  if (!types.has(json.type)) p(where, `type ${json.type} not allowed here`);
  if ((json.type === 'request' || json.type === 'subscribe') && (typeof json.uri !== 'string' || !json.uri.startsWith('ssap://'))) p(where, 'uri must start with ssap://');
  if (['request', 'subscribe', 'response', 'registered', 'error'].includes(json.type) && json.payload === undefined) p(where, 'payload missing');
}

function validateFuzzCase(file, c, where, p) {
  if (!FUZZ_EXPECT.has(c.expect)) p(where, `unknown expect ${c.expect}`);
  const inputs = ['text', 'hex', 'generator'].filter((k) => c[k] !== undefined);
  if (inputs.length !== 1) p(where, 'needs exactly one of text, hex, generator');
  try {
    if (file === 'fuzz-frames.json') {
      if (!['tv-to-client', 'client-to-tv'].includes(c.direction)) p(where, `unknown direction ${c.direction}`);
      if (fuzzFrameBytes(c).length === 0) p(where, 'no bytes');
    } else {
      fuzzMessageText(c);
    }
  } catch (error) {
    p(where, error.message);
  }
}

// ---------------------------------------------------------------------- fixture replay

async function matchGroup(peer, group, norm, where) {
  const pending = group.map((step, index) => ({ step, index, done: false }));
  const required = () => pending.filter((x) => !x.done && !x.step.optional);
  const candidates = () => {
    const firstOrdered = pending.find((x) => !x.done && !x.step.unordered && !x.step.optional);
    return pending.filter((x) => !x.done && (x.step.unordered || x.step.optional || x === firstOrdered));
  };
  const take = (json) => {
    const errors = [];
    for (const candidate of candidates()) {
      const error = matchFrame(candidate.step, json);
      if (!error) {
        candidate.done = true;
        return null;
      }
      errors.push(`vs expected #${candidate.index + 1}: ${error}`);
    }
    return errors.join('; ') || 'no frame expected';
  };
  while (required().length) {
    const event = await peer.next(3000);
    check(event !== null, `${where}: timed out waiting for ${truncate(JSON.stringify(required()[0].step.json))}`);
    check(event.kind === 'text', `${where}: expected a frame, got ${describe(event)}`);
    const error = take(norm(JSON.parse(event.text)));
    check(error === null, `${where}: unexpected frame ${truncate(event.text)} (${error})`);
  }
  while (pending.some((x) => !x.done)) {
    const event = await peer.next(150);
    if (event === null) break;
    if (event.kind === 'text' && take(norm(JSON.parse(event.text))) === null) continue;
    peer.unshift(event);
    break;
  }
}

function matchFrame(step, actualIn) {
  const actual = structuredClone(actualIn);
  for (const path of step.dynamic ?? []) {
    const expected = getPath(step.json, path);
    const value = getPath(actual, path);
    if (value === undefined) return `${path} missing`;
    if (typeof value !== typeof expected) return `${path} has type ${typeof value}`;
    const pattern = step.match?.[path];
    if (pattern && !new RegExp(pattern).test(String(value))) return `${path} ${JSON.stringify(value)} does not match /${pattern}/`;
    setPath(actual, path, expected);
  }
  return deepEqual(step.json, actual) ? null : `differs at ${firstDiff(step.json, actual)}`;
}

let userSeq = 0;
let barrierSeq = 0;

/** Frames on one connection are handled in order: once the mock answers this ping, it has processed
 * every frame sent before it (needed before acting on the mock directly, e.g. after an unsubscribe). */
async function barrier(peer) {
  const token = `barrier-${++barrierSeq}`;
  peer.conn.ping(Buffer.from(token));
  await waitFor(() => peer.pongs.includes(token), 2000, 'the mock to process the frames sent so far');
}

async function userStep(mock, control, step, where) {
  if (control) {
    const { from, ...payload } = step;
    const id = `selftest_user_${++userSeq}`;
    const reply = await control.request(id, 'ssap://mock/user', payload);
    check(reply.type === 'response' && reply.payload?.returnValue === true, `${where}: ssap://mock/user ${step.action} failed: ${JSON.stringify(reply)}`);
    if (step.action === 'read-pin') check(reply.payload.pin === step.pin, `${where}: the TV shows PIN ${reply.payload.pin}, the fixture says ${step.pin}`);
    return;
  }
  switch (step.action) {
    case 'accept-prompt':
      mock.acceptPrompt(); // may already be accepted by the automatic prompt mode
      return;
    case 'decline-prompt':
      mock.declinePrompt();
      return;
    case 'read-pin':
      check(mock.currentPin() === step.pin, `${where}: the TV shows PIN ${mock.currentPin()}, the fixture says ${step.pin}`);
      return;
    case 'tv-remote':
      mock.pressRemote(step.button);
      return;
    case 'focus-text-field':
      mock.focusTextField();
      return;
    case 'uninstall-app':
      check(mock.uninstallApp(step.appId), `${where}: unknown app ${step.appId}`);
      return;
    default:
      throw new Error(`${where}: unknown user action ${step.action}`);
  }
}

async function verifyPointer(mock, fixtureCase) {
  const sent = fixtureCase.steps.filter((s) => s.on === 'pointer');
  const pointerEvents = () => mock.events.filter((e) => e.type === 'pointer' || e.type === 'pointer-malformed');
  await waitFor(() => pointerEvents().length >= sent.length, 2000, `${sent.length} pointer events`);
  const got = pointerEvents();
  check(got.length === sent.length, `expected ${sent.length} pointer events, got ${got.length}`);
  sent.forEach((step, k) => {
    const event = got[k];
    const where = `pointer step ${k + 1}`;
    if (step.meaning?.error !== undefined) {
      check(event.type === 'pointer-malformed' && event.error === step.meaning.error, `${where}: expected malformed "${step.meaning.error}", got ${JSON.stringify(event)}`);
      check(parsePointerMessage(step.text).error === step.meaning.error, `${where}: parser disagrees with the fixture`);
    } else {
      check(!fixtureCase.replay.expectMalformed, `${where}: the case expects only malformed messages`);
      check(event.type === 'pointer' && deepEqual(event.message, step.meaning), `${where}: expected ${JSON.stringify(step.meaning)}, got ${JSON.stringify(event)}`);
      check(encodePointerMessage(step.meaning) === step.text, `${where}: the fixture text is not the canonical encoding`);
    }
  });
}

async function replayWol(mock, fixtureCase) {
  const step = fixtureCase.steps.find((s) => s.on === 'udp');
  const bytes = Buffer.from(step.hex, 'hex');
  check(bytes.length === 102, 'a magic packet has 102 bytes');
  check(bytes.equals(magicPacket(step.mac)), 'hex does not match the mac field');
  mock.powerOff();
  await expectRefused(mock);
  await sendUdp(bytes, mock.wolPort);
  if (fixtureCase.replay.expectNoWake) {
    await sleep(mock.options.wakeDelayMs + 150);
    check(mock.state.power === 'off', 'the TV woke up for a foreign MAC');
    await expectRefused(mock);
    return;
  }
  await waitFor(() => mock.state.power === 'Active', 2000, 'the TV to wake');
  const peer = await connect(mock);
  await hello(peer);
  peer.close();
}

async function replayCase(fixtureCase, variant) {
  const r = fixtureCase.replay;
  const options = { profile: r.profile ?? 'webos26', ...(r.options ?? {}) };
  if (r.registered) options.clientKeys = [...(options.clientKeys ?? []), KEY];
  if (r.wol) options.wolPort = 0;
  if (fixtureCase.steps.some((s) => s.from === 'clock')) options.promptTimeoutMs = 150;
  if (variant.fragmentSize) options.fragmentSize = variant.fragmentSize;
  const promptSteps = fixtureCase.steps.some((s) => s.from === 'user' && (s.action === 'accept-prompt' || s.action === 'decline-prompt'));
  if (variant.wire && promptSteps) options.prompt = 'manual';
  await withMock(options, async (mock) => {
    if (r.wol) {
      await replayWol(mock, fixtureCase);
      return;
    }
    const norm = normalizer(mock);
    const peer = await connect(mock, { transport: r.transport ?? 'wss' });
    const control = variant.wire ? await connect(mock) : null;
    let pointer = null;
    try {
      if (r.registered) await register(peer, { manifest: r.manifest ?? MANIFEST });
      else if (r.afterHello) await hello(peer);
      if (r.pointer) pointer = await openPointer(peer);
      const steps = fixtureCase.steps;
      for (let i = 0; i < steps.length; i++) {
        const step = steps[i];
        const where = `step ${i + 1}`;
        if (step.from === 'client' && step.on === 'main') {
          peer.send(step.json);
        } else if (step.from === 'client' && step.on === 'pointer') {
          pointer.conn.send(step.text);
        } else if (step.from === 'tv' && step.json !== undefined) {
          let j = i;
          while (j < steps.length && steps[j].from === 'tv' && steps[j].json !== undefined) j++;
          await matchGroup(peer, steps.slice(i, j), norm, where);
          i = j - 1;
        } else if (step.from === 'tv' && step.silenceMs !== undefined) {
          const event = await peer.next(Math.min(step.silenceMs, 300));
          check(event === null, `${where}: expected silence, got ${describe(event)}`);
        } else if (step.from === 'tv' && step.closes) {
          const event = await peer.next(3000);
          check(event?.kind === 'close', `${where}: expected the TV to close the connection, got ${describe(event)}`);
        } else if (step.from === 'user') {
          await barrier(peer);
          await userStep(mock, control, step, where);
        } else if (step.from === 'clock') {
          // Cases with a clock step run with promptTimeoutMs 150 ms instead of 120 s.
        } else {
          throw new Error(`${where}: step cannot be replayed: ${JSON.stringify(step)}`);
        }
      }
      if (pointer) await verifyPointer(mock, fixtureCase);
      const extra = await peer.next(50);
      check(extra === null, `unexpected ${describe(extra)} after the last step`);
    } finally {
      pointer?.close();
      control?.close();
      peer.close();
    }
  });
}

// ---------------------------------------------------------------------- tests

await test('fixtures: the JSON files match gen-fixtures.mjs (--check)', () => {
  const stale = checkFixtures();
  check(stale.length === 0, `stale: ${stale.join(', ')} (run node tools/mock-tvs/lg/gen-fixtures.mjs)`);
});

await test('fixtures: every file is well formed', () => {
  const problems = validateFixtureFiles();
  check(problems.length === 0, `${problems.length} problem(s):\n     ${problems.join('\n     ')}`);
});

await test('fixtures: every unsigned register frame embeds manifest.json exactly', () => {
  let count = 0;
  for (const [file, doc] of Object.entries(fx)) {
    for (const c of doc.cases ?? []) {
      for (const s of c.steps ?? []) {
        if (s.from !== 'client' || s.json?.type !== 'register') continue;
        const m = s.json.payload?.manifest;
        if (m && (Object.hasOwn(m, 'signatures') || Object.hasOwn(m, 'signed'))) continue;
        count++;
        check(deepEqual(m, MANIFEST), `${file} / ${c.name}: the register manifest differs from manifest.json`);
      }
    }
  }
  check(count >= 8, `only ${count} register frames found`);
});

await test('fixtures: pointer button lists are clean and cover every button step', () => {
  const doc = fx['pointer.json'];
  const all = [...doc.buttonNames, ...doc.buttonNamesExtra];
  check(new Set(all).size === all.length, 'duplicate button name');
  for (const name of all) check(parsePointerMessage(`type:button\nname:${name}\n\n`).message, `button name ${name} does not parse`);
  for (const c of doc.cases) {
    for (const s of c.steps) if (s.meaning?.type === 'button') check(all.includes(s.meaning.name), `${c.name}: ${s.meaning.name} is not in the button lists`);
  }
});

await test('doc: the manifest in lg.md section 6.4 equals manifest.json and every linked fixture exists', () => {
  const doc = readFileSync(DOC, 'utf8');
  const section = doc.slice(doc.indexOf('### 6.4'));
  const block = /```json\r?\n([\s\S]*?)```/.exec(section);
  check(block, 'no json block in section 6.4');
  check(deepEqual(JSON.parse(block[1]), MANIFEST), 'the manifest in the doc differs from manifest.json');
  for (const m of doc.matchAll(/shared\/protocol-fixtures\/lg\/([\w.-]+\.json)/g)) check(fx[m[1]], `the doc links a missing fixture ${m[1]}`);
});

const replayable = [];
for (const [file, doc] of Object.entries(fx)) for (const c of doc.cases ?? []) if (c.replay) replayable.push({ file, c });

for (const { file, c } of replayable) {
  await test(`replay ${file} / ${c.name}`, () => replayCase(c, {}));
  if (c.steps.some((s) => s.from === 'user')) await test(`replay ${file} / ${c.name} [user steps over ssap://mock/user]`, () => replayCase(c, { wire: true }));
  if (!c.replay.wol) await test(`replay ${file} / ${c.name} [server fragments of 5 bytes]`, () => replayCase(c, { fragmentSize: 5 }));
}

await test('fuzz-messages: the mock injects every case byte for byte; the client fails 9 MiB with 1009', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  let peer = null;
  let n = 0;
  for (const c of fx['fuzz-messages.json'].cases) {
    if (!peer || peer.closed) {
      peer?.close();
      peer = await connect(mock);
      await register(peer);
    }
    const id = `inject_${++n}`;
    const ack = await peer.request(id, 'ssap://mock/inject', { case: c.name });
    check(ack.type === 'response' && ack.id === id && ack.payload.returnValue === true, `${c.name}: bad ack ${JSON.stringify(ack)}`);
    if (c.expect === 'close-1009') {
      const event = await peer.next(10000);
      check(event?.kind === 'close', `${c.name}: expected the client to close, got ${describe(event)}`);
      check(peer.protocolErrors.some((e) => e.code === 1009), `${c.name}: the client did not fail with 1009`);
      continue;
    }
    const event = await peer.next(10000);
    check(event?.kind === 'text' && event.text === fuzzMessageText(c), `${c.name}: the injected frame differs (${describe(event)})`);
  }
  if (peer.closed) {
    peer = await connect(mock);
    await register(peer);
  }
  const reply = await peer.request('after_fuzz', 'ssap://com.webos.service.tvpower/power/getPowerState');
  check(reply.payload?.state === 'Active', 'the mock stopped answering after the fuzz run');
  peer.close();
}), 60000);

await test('fuzz-frames: tv-to-client frames are injected and the reference client reacts as "expect" says', () => withMock({}, async (mock) => {
  for (const c of fx['fuzz-frames.json'].cases.filter((x) => x.direction === 'tv-to-client')) {
    const peer = await connect(mock);
    const ack = await peer.request(`frame_${c.name}`, 'ssap://mock/inject', { frame: c.name });
    check(ack.type === 'response' && ack.payload.returnValue === true, `${c.name}: bad ack`);
    const firstError = () => peer.protocolErrors[0]?.code;
    if (/^close-\d{4}$/.test(c.expect)) {
      const want = Number(c.expect.slice(6));
      const events = await observe(peer, 3000);
      check(firstError() === want, `${c.name}: the client failed with ${firstError()}, expected ${want}`);
      check(events.some((e) => e.kind === 'close'), `${c.name}: the connection stayed open`);
    } else if (c.expect === 'connection-error') {
      const events = await observe(peer, 3000);
      const close = events.find((e) => e.kind === 'close');
      check(close && close.code === 1006 && !close.wasClean, `${c.name}: expected an abnormal close, got ${describe(close)}`);
      check(peer.protocolErrors.length === 0, `${c.name}: unexpected protocol error`);
    } else if (c.expect === 'ignore') {
      const events = await observe(peer, 200);
      check(events.length === 0 && peer.protocolErrors.length === 0, `${c.name}: expected nothing to happen`);
      const reply = await peer.request(`alive_${c.name}`, 'ssap://system/getSystemInfo');
      check(reply.type === 'response', `${c.name}: the connection is not usable afterwards`);
    } else if (c.expect === 'pong-same-payload') {
      await waitFor(() => mock.events.some((e) => e.type === 'pong' && e.payload === 'test'), 2000, `${c.name}: a pong with the ping payload`);
    } else if (c.expect === 'accept-or-close-1002') {
      const events = await observe(peer, 300);
      check(events.some((e) => e.kind === 'text' && e.text === '{}') || firstError() === 1002, `${c.name}: neither accepted nor closed with 1002`);
    } else if (c.expect === 'ignore-or-close-1003') {
      const events = await observe(peer, 300);
      check(events.some((e) => e.kind === 'binary') || firstError() === 1003, `${c.name}: neither ignored nor closed with 1003`);
    } else {
      throw new Error(`${c.name}: no check for expect ${c.expect}`);
    }
    peer.close();
  }
}), 60000);

await test('fuzz-frames: the mock fails client-to-tv violations with the expected close code', () => withMock({}, async (mock) => {
  for (const c of fx['fuzz-frames.json'].cases.filter((x) => x.direction === 'client-to-tv')) {
    const want = Number(c.expect.slice(6));
    const peer = await connect(mock);
    const before = mock.eventSeq;
    peer.conn.sendRaw(fuzzFrameBytes(c));
    await waitFor(() => mock.events.some((e) => e.seq > before && e.type === 'protocol-error' && e.code === want), 3000, `${c.name}: mock close code ${want}`);
    const events = await observe(peer, 3000);
    check(events.some((e) => e.kind === 'close'), `${c.name}: the mock did not close the connection`);
    peer.close();
  }
}), 60000);

await test('transport: the wss certificate is the TEST-ONLY mock certificate (TOFU pin input)', () => withMock({}, async (mock) => {
  const peer = await connect(mock);
  const expected = new X509Certificate(CERT_PEM);
  check(peer.conn.peerCertificate.fingerprint256 === expected.fingerprint256, 'served certificate differs from certs/mock-tv.cert.pem');
  check(mock.certFingerprint256 === expected.fingerprint256, 'mock reports a different fingerprint');
  check(/TEST ONLY/.test(expected.subject), 'the certificate subject must say TEST ONLY');
  peer.close();
}));

await test('transport: webos26 ws accepts TCP then closes; webos6 and legacy serve ws', async () => {
  await withMock({ profile: 'webos26' }, async (mock) => {
    let failed = false;
    try {
      (await connect(mock, { transport: 'ws' })).close();
    } catch {
      failed = true;
    }
    check(failed, 'a ws upgrade succeeded on webos26');
  });
  for (const profile of ['webos6', 'legacy']) {
    await withMock({ profile }, async (mock) => {
      const peer = await connect(mock, { transport: 'ws' });
      await hello(peer);
      peer.close();
    });
  }
});

await test('transport: an Origin header gets 1008 "invalid origin" on webos26 only', async () => {
  await withMock({}, async (mock) => {
    const peer = await connect(mock, { headers: { Origin: 'http://localhost' } });
    const event = await peer.next(2000);
    check(event?.kind === 'close' && event.code === 1008 && event.reason === 'invalid origin', `expected close 1008, got ${describe(event)}`);
  });
  await withMock({ profile: 'webos6' }, async (mock) => {
    const peer = await connect(mock, { headers: { Origin: 'http://localhost' } });
    await hello(peer);
    peer.close();
  });
});

await test('transport: unknown paths and unknown pointer hashes are refused with 404', () => withMock({}, async (mock) => {
  for (const path of ['/nope', `/resources/${'ab'.repeat(20)}/netinput.pointer.sock`]) {
    let status = null;
    try {
      (await connect(mock, { path })).close();
    } catch (error) {
      status = error.status;
    }
    check(status === 404, `${path}: expected 404, got ${status}`);
  }
}));

await test('transport: launch point icons are served over plain HTTP (webos6)', () => withMock({ profile: 'webos6', clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const reply = await peer.request('icons', 'ssap://com.webos.applicationManager/listLaunchPoints');
  const icon = reply.payload.launchPoints[0].icon;
  check(icon.startsWith(`http://127.0.0.1:${mock.wsPort}/resources/`), `icon URL ${icon} does not point at the mock`);
  const res = await httpGet(icon);
  check(res.status === 200 && res.headers['content-type'] === 'image/png', `icon fetch: ${res.status}`);
  check(res.body.subarray(0, 8).equals(Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])), 'not a PNG');
  peer.close();
}));

await test('transport: pings are answered unless noPong is set', async () => {
  for (const noPong of [false, true]) {
    await withMock({ noPong }, async (mock) => {
      const peer = await connect(mock);
      peer.conn.ping(Buffer.from('hb'));
      await sleep(200);
      check(peer.pongs.includes('hb') === !noPong, `noPong=${noPong}: pongs ${JSON.stringify(peer.pongs)}`);
      peer.close();
    });
  }
});

await test('ids: a request id reused on the same connection is ignored, like the TV', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const first = await peer.request('dup', 'ssap://com.webos.service.tvpower/power/getPowerState');
  check(first.type === 'response', 'first request failed');
  peer.send({ type: 'request', id: 'dup', uri: 'ssap://com.webos.service.tvpower/power/getPowerState', payload: {} });
  check((await peer.next(200)) === null, 'the reused id was answered');
  check(mock.events.some((e) => e.type === 'duplicate-id-ignored'), 'no duplicate-id event');
  peer.close();
}));

const PERMISSION_CASES = [
  ['ssap://audio/volumeUp', 'CONTROL_AUDIO'],
  ['ssap://audio/getVolume', 'CONTROL_AUDIO'],
  ['ssap://com.webos.service.apiadapter/audio/getSoundOutput', 'CONTROL_AUDIO'],
  ['ssap://system.launcher/launch', 'LAUNCH', { id: 'netflix' }],
  ['ssap://system.launcher/open', 'LAUNCH', { target: 'https://example.org' }],
  ['ssap://system.launcher/close', 'CLOSE', { id: 'netflix' }],
  ['ssap://com.webos.applicationManager/listLaunchPoints', 'READ_INSTALLED_APPS'],
  ['ssap://com.webos.applicationManager/listApps', 'READ_INSTALLED_APPS'],
  ['ssap://com.webos.applicationManager/getForegroundAppInfo', 'READ_RUNNING_APPS'],
  ['ssap://com.webos.media/getForegroundAppInfo', 'READ_RUNNING_APPS'],
  ['ssap://tv/switchInput', 'CONTROL_INPUT_TV', { inputId: 'HDMI_1' }],
  ['ssap://tv/channelUp', 'CONTROL_INPUT_TV'],
  ['ssap://tv/getChannelList', 'READ_TV_CHANNEL_LIST'],
  ['ssap://tv/getCurrentChannel', 'READ_CURRENT_CHANNEL'],
  ['ssap://tv/getExternalInputList', 'READ_INPUT_DEVICE_LIST'],
  ['ssap://com.webos.service.tvpower/power/getPowerState', 'READ_POWER_STATE'],
  ['ssap://com.webos.service.tvpower/power/turnOffScreen', 'CONTROL_TV_SCREEN'],
  ['ssap://com.webos.service.tvpower/power/turnOffScreen', 'CONTROL_POWER'],
  ['ssap://com.webos.service.ime/insertText', 'CONTROL_INPUT_TEXT', { text: 'a', replace: 0 }],
  ['ssap://com.webos.service.networkinput/getPointerInputSocket', 'CONTROL_MOUSE_AND_KEYBOARD'],
  ['ssap://media.controls/play', 'CONTROL_INPUT_MEDIA_PLAYBACK'],
  ['ssap://system.notifications/createToast', 'WRITE_NOTIFICATION_TOAST', { message: 'hi' }],
  ['ssap://com.webos.service.connectionmanager/getinfo', 'READ_NETWORK_STATE'],
  ['ssap://settings/getSystemSettings', 'READ_SETTINGS', { category: 'picture', keys: ['pictureMode'] }],
];

await test('permissions: the mock enforces the map of lg.md section 6.3', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const empty = { manifestVersion: 1, appVersion: '1.0', permissions: [] };
  const peer = await connect(mock);
  await register(peer, { manifest: empty });
  let n = 0;
  for (const uri of ['ssap://system/getSystemInfo', 'ssap://api/getServiceList']) {
    const reply = await peer.request(`pre_${++n}`, uri);
    check(reply.type === 'response', `${uri} needs no permission`);
  }
  for (const [uri, , payload] of PERMISSION_CASES) {
    const reply = await peer.request(`deny_${++n}`, uri, payload ?? {});
    check(reply.type === 'error' && reply.error === '401 insufficient permissions', `${uri} without permission: ${JSON.stringify(reply)}`);
  }
  peer.close();
  for (const [uri, permission, payload] of PERMISSION_CASES) {
    mock.reset(); // earlier cases change the foreground app, the screen, ...
    const granted = await connect(mock);
    await register(granted, { manifest: { ...empty, permissions: [permission] } });
    const reply = await granted.request(`allow_${++n}`, uri, payload ?? {});
    check(reply.type === 'response', `${uri} with ${permission}: ${JSON.stringify(reply)}`);
    granted.close();
  }
}), 60000);

await test('pairing: PIN, a wrong PIN, then the right PIN', () => withMock({ pin: '4321' }, async (mock) => {
  const peer = await connect(mock);
  await hello(peer);
  peer.send({ type: 'register', id: 'r0', payload: { forcePairing: false, pairingType: 'PIN', manifest: MANIFEST } });
  const ack = await peer.json('the PIN acknowledgement');
  check(ack.type === 'response' && ack.payload.pairingType === 'PIN', `bad ack ${JSON.stringify(ack)}`);
  check(mock.currentPin() === '4321', 'PIN not shown');
  const wrong = await peer.request('r1', 'ssap://pairing/setPin', { pin: '0000' });
  check(wrong.type === 'error' && wrong.id === 'r1', 'a wrong PIN was accepted');
  peer.send({ type: 'request', id: 'r2', uri: 'ssap://pairing/setPin', payload: { pin: '4321' } });
  const registered = await peer.json('registered');
  check(registered.type === 'registered' && registered.id === 'r0' && /^[0-9a-f]{32}$/.test(registered.payload['client-key']), `bad registered ${JSON.stringify(registered)}`);
  peer.close();
}));

await test('pairing: unsupported pairingType and a missing manifest are rejected', () => withMock({ profile: 'legacy' }, async (mock) => {
  const peer = await connect(mock);
  await hello(peer);
  peer.send({ type: 'register', id: 'x1', payload: { pairingType: 'COMBINED', manifest: MANIFEST } });
  const unsupported = await peer.json('the reply to COMBINED');
  check(unsupported.type === 'error' && unsupported.id === 'x1', `COMBINED on legacy: ${JSON.stringify(unsupported)}`);
  peer.send({ type: 'register', id: 'x2', payload: { pairingType: 'PROMPT' } });
  const noManifest = await peer.json('the reply to a register without manifest');
  check(noManifest.type === 'error' && noManifest.id === 'x2', `no manifest: ${JSON.stringify(noManifest)}`);
  peer.close();
}));

await test('pairing: issued keys survive a restart with --state-file', async () => {
  const dir = mkdtempSync(join(tmpdir(), 'telemote-lg-mock-'));
  try {
    const stateFile = join(dir, 'state.json');
    let key = null;
    await withMock({ stateFile }, async (mock) => {
      const peer = await connect(mock);
      const registered = await register(peer, { key: null, expectPrompt: true });
      key = registered.payload['client-key'];
      peer.close();
    });
    check(/^[0-9a-f]{32}$/.test(key ?? ''), 'no key issued');
    await withMock({ stateFile }, async (mock) => {
      const peer = await connect(mock);
      const registered = await register(peer, { key });
      check(registered.payload['client-key'] === key, 'the stored key was not accepted after the restart');
      peer.close();
    });
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

await test('power: turnOff drops the socket, refuses connections, WOL wakes the TV, the key still works', () => withMock({ clientKeys: [KEY], wolPort: 0 }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const sub = await peer.request('p1', 'ssap://com.webos.service.tvpower/power/getPowerState', {}, 'subscribe');
  check(sub.payload.state === 'Active' && sub.payload.subscribed === true, 'bad power subscription');
  peer.send({ type: 'request', id: 'p2', uri: 'ssap://system/turnOff', payload: {} });
  const events = await observe(peer, 3000);
  check(events.some((e) => e.kind === 'text' && JSON.parse(e.text).payload?.processing === 'Request Power Off'), 'no processing push');
  check(events.at(-1)?.kind === 'close', 'the TV did not drop the connection');
  await expectRefused(mock);
  await sendUdp(magicPacket('00:00:5E:00:53:02'), mock.wolPort);
  await waitFor(() => mock.state.power === 'Active', 2000, 'the TV to wake');
  const again = await connect(mock);
  await register(again);
  again.close();
}));

await test('power: Quick Start+ standby stays reachable and WOL pushes Active', () => withMock({ clientKeys: [KEY], wolPort: 0, quickStart: true }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  await peer.request('q1', 'ssap://com.webos.service.tvpower/power/getPowerState', {}, 'subscribe');
  peer.send({ type: 'request', id: 'q2', uri: 'ssap://system/turnOff', payload: {} });
  const frames = [];
  for (let i = 0; i < 3; i++) frames.push(await peer.json('turnOff frames'));
  check(frames.some((f) => f.payload?.state === 'Active Standby'), 'no Active Standby push');
  const second = await connect(mock);
  await register(second);
  second.close();
  await sendUdp(magicPacket('00:00:5E:00:53:01'), mock.wolPort);
  const push = await peer.json('the wake push');
  check(push.id === 'q1' && push.payload.state === 'Active', `bad wake push ${JSON.stringify(push)}`);
  peer.close();
}));

await test('control: ssap://mock/* configure, state, events, user, inject, reset over the wire', () => withMock({}, async (mock) => {
  const peer = await connect(mock);
  let r = await peer.request('c1', 'ssap://mock/configure', { foregroundAppId: 'netflix', booting: 1 });
  check(r.type === 'response' && r.payload.returnValue === true, `configure: ${JSON.stringify(r)}`);
  r = await peer.request('c2', 'ssap://mock/state');
  check(r.payload.state.foregroundAppId === 'netflix', 'configure did not change the foreground app');
  r = await peer.request('c3', 'ssap://mock/configure', { profile: 'legacy' });
  check(r.type === 'error' && r.error.endsWith('(mock)'), 'profile must not be changeable at run time');
  r = await peer.request('c4', 'ssap://mock/user', { action: 'nope' });
  check(r.type === 'error', 'unknown user action accepted');
  r = await peer.request('c5', 'ssap://mock/nope');
  check(r.type === 'error' && r.error === '404 no such service or method', 'unknown control URI accepted');
  r = await peer.request('c6', 'ssap://mock/events', { since: 0 });
  check(Array.isArray(r.payload.events) && r.payload.events.some((e) => e.type === 'configured'), 'events missing');
  r = await peer.request('c7', 'ssap://mock/inject', { text: '{"x":1}' });
  check(r.type === 'response', 'inject text failed');
  const injected = await peer.next(1000);
  check(injected?.kind === 'text' && injected.text === '{"x":1}', 'injected text not received');
  r = await peer.request('c8', 'ssap://mock/inject', { case: 'no-such-case' });
  check(r.type === 'error', 'unknown fuzz case accepted');
  r = await peer.request('c9', 'ssap://mock/reset');
  check(r.type === 'response' && mock.state.foregroundAppId === 'com.webos.app.livetv', 'reset did not restore the state');
  peer.close();
}));

await test('control: inject with "to":"registered" reaches the registered clients, not the requester', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const client = await connect(mock);
  await register(client);
  const control = await connect(mock);
  let r = await control.request('t1', 'ssap://mock/inject', { text: '{"x":2}', to: 'registered' });
  check(r.type === 'response' && r.payload.sentTo === 1, `inject to registered: ${JSON.stringify(r)}`);
  const reached = await client.next(1000);
  check(reached?.kind === 'text' && reached.text === '{"x":2}', `the registered client got ${describe(reached)}`);
  check((await control.next(200)) === null, 'the requester got the injected frame too');
  r = await control.request('t2', 'ssap://mock/inject', { frame: 'tv.truncated-payload', to: 'registered' });
  check(r.type === 'response' && r.payload.sentTo === 1, `frame to registered: ${JSON.stringify(r)}`);
  const ended = await observe(client, 3000);
  check(ended.some((e) => e.kind === 'close'), `the registered client stayed connected: ${ended.map(describe)}`);
  r = await control.request('t3', 'ssap://mock/inject', { text: '{}', to: 'everyone' });
  check(r.type === 'error' && r.error.endsWith('(mock)'), `an unknown "to" was accepted: ${JSON.stringify(r)}`);
  control.close();
}));

await test('control: ssap://mock/* is refused when controlUris is off', () => withMock({ controlUris: false }, async (mock) => {
  const peer = await connect(mock);
  const r = await peer.request('c1', 'ssap://mock/state');
  check(r.type === 'error' && r.error === '401 insufficient permissions (not registered)', `got ${JSON.stringify(r)}`);
  peer.close();
}));

await test('ime: insertText / deleteCharacters edit the text; focus and blur pushes', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  await peer.request('i1', 'ssap://com.webos.service.ime/insertText', { text: 'abc', replace: 0 });
  await peer.request('i2', 'ssap://com.webos.service.ime/deleteCharacters', { count: 1 });
  await peer.request('i3', 'ssap://com.webos.service.ime/insertText', { text: 'İ', replace: 0 });
  check(mock.state.imeText === 'abİ', `text is ${mock.state.imeText}`);
  await peer.request('i4', 'ssap://com.webos.service.ime/insertText', { text: 'new', replace: 1 });
  check(mock.state.imeText === 'new', 'replace did not replace');
  const bad = await peer.request('i5', 'ssap://com.webos.service.ime/insertText', { text: 5 });
  check(bad.type === 'error', 'a non-string text was accepted');
  await peer.request('i6', 'ssap://com.webos.service.ime/registerRemoteKeyboard', {}, 'subscribe');
  mock.focusTextField();
  const focus = await peer.json('the focus push');
  check(focus.id === 'i6' && focus.payload.currentWidget.focus === true, 'bad focus push');
  mock.blurTextField();
  const blur = await peer.json('the blur push');
  check(blur.id === 'i6' && blur.payload.currentWidget.focus === false, 'bad blur push');
  peer.close();
}));

await test('pointer: VOLUMEUP pushes a volume update; the pointer socket closes with the main socket', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  await peer.request('v1', 'ssap://audio/getVolume', {}, 'subscribe');
  const pointer = await openPointer(peer);
  pointer.conn.send('type:button\nname:VOLUMEUP\n\n');
  const push = await peer.json('the volume push');
  check(push.id === 'v1' && push.payload.volumeStatus.volume === 10 && push.payload.volumeStatus.cause === 'volumeUp', `bad push ${JSON.stringify(push)}`);
  peer.close();
  const event = await pointer.next(2000);
  check(event?.kind === 'close', 'the pointer socket stayed open after the main socket closed');
}));

await test('channels: channelUp and openChannel push getCurrentChannel updates', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const first = await peer.request('ch1', 'ssap://tv/getCurrentChannel', {}, 'subscribe');
  check(first.payload.channelNumber === '15', 'unexpected initial channel');
  peer.send({ type: 'request', id: 'ch2', uri: 'ssap://tv/channelUp', payload: {} });
  const frames = [await peer.json('frame 1'), await peer.json('frame 2')];
  const push = frames.find((f) => f.id === 'ch1');
  check(push && push.payload.channelNumber === '16' && push.payload.isChannelChanged === true, `bad push ${JSON.stringify(frames)}`);
  peer.send({ type: 'request', id: 'ch3', uri: 'ssap://tv/openChannel', payload: { channelNumber: '14' } });
  const frames2 = [await peer.json('frame 3'), await peer.json('frame 4')];
  check(frames2.some((f) => f.id === 'ch1' && f.payload.channelNumber === '14'), 'openChannel did not push');
  peer.close();
}));

await test('legacy: flat volume shape on subscription updates', () => withMock({ profile: 'legacy', clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const first = await peer.request('lv1', 'ssap://audio/getVolume', {}, 'subscribe');
  check(first.payload.volumeMax === 100 && first.payload.subscribed === true, 'not the flat shape');
  peer.send({ type: 'request', id: 'lv2', uri: 'ssap://audio/setVolume', payload: { volume: 20 } });
  const frames = [await peer.json('frame 1'), await peer.json('frame 2')];
  const push = frames.find((f) => f.id === 'lv1');
  check(push && push.payload.volume === 20 && push.payload.action === 'changed' && push.payload.volumeStatus === undefined, `bad push ${JSON.stringify(frames)}`);
  peer.close();
}));

await test('apps: close by sessionId; media play state push', () => withMock({ clientKeys: [KEY] }, async (mock) => {
  const peer = await connect(mock);
  await register(peer);
  const launched = await peer.request('a1', 'ssap://system.launcher/launch', { id: 'netflix' });
  const media = await peer.request('a2', 'ssap://com.webos.media/getForegroundAppInfo', {}, 'subscribe');
  check(Array.isArray(media.payload.foregroundAppInfo), 'bad media payload');
  peer.send({ type: 'request', id: 'a3', uri: 'ssap://media.controls/play', payload: {} });
  const frames = [await peer.json('frame 1'), await peer.json('frame 2')];
  check(frames.some((f) => f.id === 'a2' && f.payload.foregroundAppInfo[0]?.playState === 'playing'), `no play state push ${JSON.stringify(frames)}`);
  const closed = await peer.request('a4', 'ssap://system.launcher/close', { sessionId: launched.payload.sessionId });
  check(closed.type === 'response' && mock.state.foregroundAppId === 'com.webos.app.livetv', 'close by sessionId failed');
  peer.close();
}));

// ---------------------------------------------------------------------- summary

const failed = results.filter((r) => !r.ok);
console.log(`\nLG mock TV self-test: ${results.length - failed.length}/${results.length} checks passed${failed.length ? `, ${failed.length} FAILED` : ''} in ${Date.now() - started} ms`);
if (failed.length) for (const r of failed) console.log(`  FAIL ${r.name}`);
process.exit(failed.length ? 1 : 0);
