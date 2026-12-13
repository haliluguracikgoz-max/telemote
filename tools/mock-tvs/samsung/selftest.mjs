#!/usr/bin/env node
// Self-test of the mock Samsung TV and the shared fixtures.
//
// It replays every fixture in shared/protocol-fixtures/samsung/ against a fresh mock and compares
// the exact messages in both directions, checks the fixtures' decoder expectations with a
// reference decoder (the rules in the fixtures README), and covers what fixtures cannot express:
// TLS pinning, Wake-on-LAN, the standby window, the manual prompt, several clients, and the
// mock's own robustness against malformed client frames.
//
//   node tools/mock-tvs/samsung/selftest.mjs [--filter <text>] [--verbose]
//
// Exit code 0 when every test passes. Uses only 127.0.0.1 and ephemeral ports.

import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { X509Certificate, randomBytes } from 'node:crypto';
import dgram from 'node:dgram';
import { once } from 'node:events';
import { readFileSync, readdirSync } from 'node:fs';
import http from 'node:http';
import https from 'node:https';
import net from 'node:net';
import { fileURLToPath } from 'node:url';
import { parseArgs } from 'node:util';

import { buildFrameBytes, buildMagicPacket, buildPayload, decodeBase64Utf8, hexToBuffer, isPlainObject, parseMac } from './lib/generate.mjs';
import { CERT_FILE, FIXTURE_DIR, createMockSamsungTV } from './lib/mock-tv.mjs';
import { CHANNEL_PATH } from './lib/profiles.mjs';
import { OP, WebSocketConnection, connectWebSocket, encodeFrame, sha256Hex } from './lib/ws.mjs';

// SHA-256 of the mock's TEST-ONLY certificate (DER), the value an adapter pins on first use.
const MOCK_CERT_SHA256 = sha256Hex(new X509Certificate(readFileSync(CERT_FILE)).raw);
const MAX_MESSAGE_BYTES = 1048576;

const NODE_MAJOR = Number(process.versions.node.split('.')[0]);
if (NODE_MAJOR < 22) {
  console.error(`selftest needs Node >= 22 (found ${process.versions.node})`);
  process.exit(2);
}

const { values: args } = parseArgs({ options: { filter: { type: 'string' }, verbose: { type: 'boolean', default: false } } });
const log = args.verbose ? (line) => console.log(`    ${line}`) : null;

const sleep = (ms) => new Promise((resolve) => setTimeout(resolve, ms));

// ----- fixtures ------------------------------------------------------------------------------

const fixtureFiles = readdirSync(FIXTURE_DIR).filter((f) => f.endsWith('.json')).sort();
const fixtures = new Map(fixtureFiles.map((f) => [f.slice(0, -5), JSON.parse(readFileSync(`${FIXTURE_DIR}${f}`, 'utf8'))]));
const fixture = (name) => {
  const f = fixtures.get(name);
  if (!f) throw new Error(`missing fixture ${name}`);
  return f;
};

// ----- helpers -------------------------------------------------------------------------------

async function startMock(cfg = {}) {
  return createMockSamsungTV({ host: '127.0.0.1', httpPort: 0, httpsPort: 0, wolPort: null, log, ...cfg });
}

function assertSubset(actual, expected, path = '$') {
  if (Array.isArray(expected)) {
    assert.ok(Array.isArray(actual), `${path}: expected an array, got ${JSON.stringify(actual)}`);
    assert.equal(actual.length, expected.length, `${path}: length (got ${JSON.stringify(actual)})`);
    expected.forEach((e, i) => assertSubset(actual[i], e, `${path}[${i}]`));
  } else if (isPlainObject(expected)) {
    assert.ok(isPlainObject(actual), `${path}: expected an object, got ${JSON.stringify(actual)}`);
    for (const [k, v] of Object.entries(expected)) assertSubset(actual[k], v, `${path}.${k}`);
  } else {
    assert.deepStrictEqual(actual, expected, path);
  }
}

function request(port, { method = 'GET', path, headers = {}, body, secure = false, timeoutMs = 3000 }) {
  return new Promise((resolve, reject) => {
    const mod = secure ? https : http;
    const req = mod.request({ host: '127.0.0.1', port, method, path, headers, agent: false, timeout: timeoutMs, ...(secure ? { rejectUnauthorized: false } : {}) }, (res) => {
      const chunks = [];
      const fingerprint = secure ? sha256Hex(res.socket.getPeerCertificate(true).raw) : null;
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks).toString('utf8'), fingerprint }));
    });
    req.on('timeout', () => req.destroy(new Error('request timeout')));
    req.on('error', reject);
    req.end(body);
  });
}

async function control(mock, { method = 'POST', path, body }) {
  const res = await request(mock.ports.http, { method, path, body: body === undefined ? undefined : JSON.stringify(body), headers: { 'Content-Type': 'application/json' } });
  assert.equal(res.status, 200, `control ${method} ${path} -> ${res.status} ${res.body}`);
  return JSON.parse(res.body);
}

function wsUrl(mock, conn) {
  const port = conn.port === 8002 ? mock.ports.https : mock.ports.http;
  return conn.url.replace('{host}', '127.0.0.1').replace(`:${conn.port}/`, `:${port}/`);
}

function track(conn) {
  const q = { items: [], waiters: [] };
  const push = (item) => {
    const waiter = q.waiters.shift();
    if (waiter) waiter(item);
    else q.items.push(item);
  };
  conn.on('message', (text) => push({ type: 'text', text }));
  conn.on('binary', (data) => push({ type: 'binary', data }));
  conn.on('ping', (p) => push({ type: 'ping', hex: p.toString('hex') }));
  conn.on('pong', (p) => push({ type: 'pong', hex: p.toString('hex') }));
  conn.on('closeFrame', (code, reason) => push({ type: 'closeFrame', code, reason }));
  conn.on('protocolError', (e) => push({ type: 'protocolError', code: e.code, reason: e.reason }));
  conn.on('close', (info) => push({ type: 'close', ...info }));
  q.next = (timeoutMs = 2500) => new Promise((resolve, reject) => {
    if (q.items.length > 0) {
      resolve(q.items.shift());
      return;
    }
    const waiter = (item) => {
      clearTimeout(timer);
      resolve(item);
    };
    const timer = setTimeout(() => {
      q.waiters.splice(q.waiters.indexOf(waiter), 1);
      reject(new Error(`nothing received within ${timeoutMs} ms`));
    }, timeoutMs);
    q.waiters.push(waiter);
  });
  // Waits for an item of one of the given types, skipping others (returns the skipped ones too).
  q.until = async (types, timeoutMs = 2500) => {
    const skipped = [];
    const deadline = Date.now() + timeoutMs;
    for (;;) {
      const item = await q.next(Math.max(1, deadline - Date.now()));
      if (types.includes(item.type)) return { item, skipped };
      skipped.push(item);
    }
  };
  return q;
}

// ----- reference decoder (the "Decoder rules" in the fixtures README) -------------------------

const TOKEN_RE = /^[\x21-\x7e]{1,256}$/;
function normalizeToken(value) {
  if (typeof value === 'number') return Number.isSafeInteger(value) && value >= 0 ? String(value) : null;
  if (typeof value === 'string') return TOKEN_RE.test(value) ? value : null;
  return null;
}

// App names are cleaned like the TV name: control characters (Cc) become spaces, bidi controls are
// dropped and the ends are trimmed (Unicode Z* and the controls); null when nothing is left.
const BIDI_CONTROLS = /[\u061c\u200e\u200f\u202a-\u202e\u2066-\u2069]/g;
const CONTROLS = /[\u0000-\u001f\u007f-\u009f]/g;
const EDGE_SPACES = /^[ \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+|[ \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+$/g;
function displayName(text) {
  const cleaned = text.replace(BIDI_CONTROLS, '').replace(CONTROLS, ' ').replace(EDGE_SPACES, '');
  return cleaned.length > 0 ? cleaned : null;
}

function referenceDecode(text, context) {
  if (Buffer.byteLength(text, 'utf8') > MAX_MESSAGE_BYTES) return { result: 'reject-oversized' };
  let msg;
  try {
    msg = JSON.parse(text);
  } catch {
    return { result: 'ignore' };
  }
  if (!isPlainObject(msg) || typeof msg.event !== 'string') return { result: 'ignore' };
  const { event, data } = msg;
  if (context === 'handshake') {
    if (event === 'ms.channel.connect') {
      let token = null;
      if (isPlainObject(data)) {
        if (data.token !== undefined && data.token !== null) {
          token = normalizeToken(data.token);
        } else if (Array.isArray(data.clients) && data.id !== undefined) {
          const self = data.clients.find((c) => isPlainObject(c) && c.id === data.id);
          if (self && isPlainObject(self.attributes)) token = normalizeToken(self.attributes.token);
        }
      }
      return { result: 'connected', token };
    }
    if (event === 'ms.channel.unauthorized') return { result: 'denied' };
    if (event === 'ms.channel.timeOut') return { result: 'prompt-timeout' };
    return { result: 'ignore' };
  }
  switch (event) {
    case 'ms.error':
      return { result: 'error', message: isPlainObject(data) && typeof data.message === 'string' ? data.message : null };
    case 'ed.installedApp.get': {
      const list = isPlainObject(data) ? data.data : undefined;
      if (!Array.isArray(list)) return { result: 'app-list-invalid' };
      const apps = [];
      for (const e of list) {
        if (!isPlainObject(e)) continue;
        if (typeof e.appId !== 'string' || e.appId.length === 0 || e.appId.length > 128) continue;
        if (typeof e.name !== 'string' || e.name.length === 0 || e.name.length > 256) continue;
        const name = displayName(e.name);
        if (name === null) continue;
        const type = typeof e.app_type === 'number' ? e.app_type : typeof e.app_type === 'string' && /^\d+$/.test(e.app_type) ? Number(e.app_type) : null;
        apps.push({ appId: e.appId, name, launchType: type === 4 ? 'NATIVE_LAUNCH' : 'DEEP_LINK' });
      }
      return { result: 'app-list', apps };
    }
    case 'ed.apps.launch':
      return { result: 'launch-ack', ok: data === 200 || data === '200' };
    case 'ms.remote.imeUpdate': {
      const value = decodeBase64Utf8(data);
      return value === null ? { result: 'ignore' } : { result: 'ime-update', text: value };
    }
    default:
      return { result: 'ignore' };
  }
}

// Plays the TV side of a ws fixture through the reference decoder: handshake outcome + token action.
function referenceHandshake(fx) {
  const stored = new Map(fx.connection.query).get('token') ?? null;
  const unchanged = { action: stored ? 'keep' : 'none', value: stored };
  let skipped = 0;
  for (const step of fx.frames) {
    if (step.from !== 'tv') continue;
    if (step.eof) return { outcome: 'closed-before-connect', token: unchanged };
    if (step.json === undefined) continue;
    for (let i = 0; i < (step.repeat ?? 1); i++) {
      const r = referenceDecode(JSON.stringify(step.json), 'handshake');
      if (r.result === 'ignore') {
        skipped += 1;
        if (skipped > 32) return { outcome: 'failed', token: unchanged };
        continue;
      }
      if (r.result === 'denied') return { outcome: 'denied', token: unchanged };
      if (r.result === 'prompt-timeout') return { outcome: 'prompt-timeout', token: unchanged };
      let token;
      if (r.token === null) token = unchanged;
      else if (stored === null) token = { action: 'store', value: r.token };
      else if (r.token === stored) token = { action: 'keep', value: stored };
      else token = { action: 'replace', value: r.token };
      return { outcome: 'connected', token };
    }
  }
  return { outcome: 'no-terminal-event', token: unchanged };
}

function referenceDeviceInfo(body) {
  const d = isPlainObject(body) && isPlainObject(body.device) ? body.device : null;
  if (!d || (body.type !== 'Samsung SmartTV' && d.type !== 'Samsung SmartTV')) return { isSamsungTv: false };
  const flag = (v) => (typeof v === 'string' ? v.toLowerCase() === 'true' : null);
  const year = /^(\d{2})_/.exec(typeof d.model === 'string' ? d.model : '');
  const letter = typeof d.modelName === 'string' ? d.modelName[4] : undefined;
  const encrypted = letter === 'H' || letter === 'J';
  const tokenAuth = flag(d.TokenAuthSupport) === true;
  let isSupport = null;
  if (typeof body.isSupport === 'string') {
    try {
      const v = JSON.parse(body.isSupport);
      isSupport = isPlainObject(v) ? v : null;
    } catch {
      isSupport = null;
    }
  }
  const power = typeof d.PowerState === 'string' ? d.PowerState.toLowerCase() : null;
  const mac = parseMac(d.wifiMac);
  const out = {
    isSamsungTv: true,
    supported: !encrypted,
    modelYear: year ? 2000 + Number(year[1]) : null,
    tokenAuth,
    remote: encrypted ? null : tokenAuth ? { scheme: 'wss', port: 8002, useToken: true } : { scheme: 'ws', port: 8001, useToken: false },
    powerState: power === 'on' || power === 'standby' ? power : null,
    frameTV: flag(d.FrameTVSupport),
    touchPad: isSupport ? flag(isSupport.remote_touchPad) : null,
    wolMac: mac ? [...mac].map((b) => b.toString(16).padStart(2, '0')).join(':') : null,
    isSupport,
    displayName: typeof d.name === 'string' ? d.name : null,
    deviceId: typeof d.id === 'string' ? d.id : null,
  };
  if (encrypted) out.unsupportedReason = 'encrypted-pairing';
  return out;
}

function parseSsdp(raw) {
  const lines = raw.split('\r\n');
  const headers = {};
  for (const line of lines.slice(1)) {
    const i = line.indexOf(':');
    if (i > 0) headers[line.slice(0, i).trim().toLowerCase()] = line.slice(i + 1).trim();
  }
  const maxAge = /max-age\s*[=:]\s*(\d+)/i.exec(headers['cache-control'] ?? '');
  const location = headers.location ?? null;
  return {
    samsungCandidate: (headers.st ?? '').startsWith('urn:samsung.com:device:'),
    maxAgeSeconds: maxAge ? Number(maxAge[1]) : null,
    host: location ? new URL(location).hostname : null,
    location,
    deviceId: (headers.usn ?? '').split('::')[0] || null,
    st: headers.st ?? null,
  };
}

const payloadText = (c) => (c.text !== undefined ? c.text : buildPayload(c.generate));
const frameBytes = (c) => (c.hex !== undefined ? hexToBuffer(c.hex) : buildFrameBytes(c.generate));

// ----- fixture replays -----------------------------------------------------------------------

const TERMINAL_OUTCOMES = new Set(['connected', 'denied', 'prompt-timeout', 'closed-before-connect', 'failed']);

async function replayWs(fx) {
  const ref = referenceHandshake(fx);
  if (TERMINAL_OUTCOMES.has(fx.expect.outcome)) assert.equal(ref.outcome, fx.expect.outcome, 'reference handshake outcome');
  if (fx.expect.token) assert.deepEqual(ref.token, fx.expect.token, 'reference token action');

  const mock = await startMock(fx.mock);
  try {
    const conn = await connectWebSocket(wsUrl(mock, fx.connection), {
      pinSha256: fx.connection.scheme === 'wss' ? MOCK_CERT_SHA256 : null,
      autoPong: false,
    });
    const q = track(conn);
    let lastAppFrameAt = 0;
    let index = 0;
    for (const step of fx.frames) {
      index += 1;
      for (let i = 0; i < (step.repeat ?? 1); i++) {
        const where = `frame ${index}${step.repeat ? ` (#${i + 1})` : ''}`;
        if (step.from === 'mock') {
          await sleep(30);
          if (step.expectState) assertSubset(mock.snapshot(), step.expectState, `${where} mock state`);
          if (step.request) await control(mock, step.request);
        } else if (step.from === 'app') {
          if (step.delayMs) await sleep(step.delayMs);
          if (step.minGapMs) await sleep(Math.max(0, lastAppFrameAt + step.minGapMs - Date.now()));
          if (step.json !== undefined) conn.send(JSON.stringify(step.json));
          else if (step.text !== undefined) conn.send(step.text);
          else if (step.ping !== undefined) conn.ping(hexToBuffer(step.ping));
          else if (step.pong !== undefined) conn.pong(hexToBuffer(step.pong));
          else throw new Error(`${where}: unknown app step`);
          lastAppFrameAt = Date.now();
        } else if (step.from === 'tv') {
          if (step.via === 'inject') await control(mock, { path: '/__mock/inject', body: { json: step.json } });
          else if (isPlainObject(step.via) && i === 0) await control(mock, step.via);
          if (step.none) {
            await sleep(step.forMs);
            const unexpected = q.items.filter((it) => it.type !== 'ping');
            assert.equal(unexpected.length, 0, `${where}: expected silence, got ${JSON.stringify(unexpected).slice(0, 300)}`);
            q.items = q.items.filter((it) => it.type === 'ping');
            continue;
          }
          const item = await q.next();
          if (step.json !== undefined) {
            assert.equal(item.type, 'text', `${where}: expected a text frame, got ${JSON.stringify(item).slice(0, 200)}`);
            assert.deepEqual(JSON.parse(item.text), step.json, `${where}: message`);
          } else if (step.ping !== undefined) {
            assert.equal(item.type, 'ping', `${where}: expected a ping`);
            assert.equal(item.hex, step.ping, `${where}: ping payload`);
          } else if (step.eof) {
            assert.equal(item.type, 'close', `${where}: expected the connection to end, got ${JSON.stringify(item).slice(0, 200)}`);
            assert.equal(item.closeFrameReceived, false, `${where}: expected no close frame`);
          } else if (step.close) {
            assert.equal(item.type, 'closeFrame', `${where}: expected a close frame`);
            assert.equal(item.code, step.close.code, `${where}: close code`);
          } else {
            throw new Error(`${where}: unknown tv step`);
          }
        } else {
          throw new Error(`${where}: unknown step origin "${step.from}"`);
        }
      }
    }
    await sleep(40);
    const state = mock.snapshot();
    if (fx.expect.promptShown !== undefined) assert.equal(state.promptsShown > 0, fx.expect.promptShown, 'promptShown');
    if (fx.expect.mockState) assertSubset(state, fx.expect.mockState, 'expect.mockState');
    if (fx.expect.followUp) await runExchanges(mock, fixture(fx.expect.followUp));
    conn.terminate();
  } finally {
    await mock.stop();
  }
}

async function runExchanges(mock, fx) {
  for (const ex of fx.exchanges) {
    const r = ex.request;
    const secure = r.scheme === 'https';
    const res = await request(secure ? mock.ports.https : mock.ports.http, { method: r.method, path: r.path, headers: r.headers ?? {}, body: r.body, secure });
    if (secure) assert.equal(res.fingerprint, MOCK_CERT_SHA256, `${ex.id}: certificate pin`);
    assert.equal(res.status, ex.response.status, `${ex.id}: status`);
    if ('json' in ex.response) assert.deepEqual(JSON.parse(res.body), ex.response.json, `${ex.id}: body`);
  }
}

async function replayRest(fx) {
  const mock = await startMock(fx.mock);
  try {
    await runExchanges(mock, fx);
  } finally {
    await mock.stop();
  }
  if (fx.fixture.startsWith('rest-device-info-')) {
    const { privateFields, ...expected } = fx.expect;
    for (const ex of fx.exchanges) assertSubset(referenceDeviceInfo(ex.response.json), expected, `${ex.id} reference interpretation`);
    for (const field of privateFields) {
      const value = field.split('.').reduce((o, k) => (o == null ? undefined : o[k]), fx.exchanges[0].response.json);
      assert.notEqual(value, undefined, `private field ${field} exists in the sample`);
    }
  }
}

function checkKeys(fx) {
  const names = new Set();
  for (const k of fx.keys) {
    assert.match(k.key, /^KEY_[A-Za-z0-9_]+$/, `key name ${k.key}`);
    assert.ok(!names.has(k.key), `duplicate key ${k.key}`);
    names.add(k.key);
    assert.ok(['V2', 'V1', 'list-only', 'never-send'].includes(k.evidence), `${k.key}: evidence ${k.evidence}`);
  }
  for (const c of fx.canonical) {
    assert.ok(names.has(c.key), `canonical ${c.remoteKey} -> ${c.key} is in the key list`);
    assert.notEqual(fx.keys.find((k) => k.key === c.key).evidence, 'never-send', `canonical ${c.remoteKey} is sendable`);
  }
  assert.ok(fx.keys.some((k) => k.key === 'KEY_FACTORY' && k.evidence === 'never-send'), 'KEY_FACTORY is never-send');
}

function checkDiscovery(fx) {
  for (const b of fx.bonjour) {
    if (b.id === 'samsungmsf') {
      assert.equal(b.txt.se, b.expect.infoUrl);
      assert.equal(b.instanceName, b.expect.deviceId);
    } else if (b.serviceType === '_airplay._tcp') {
      assert.equal(/^samsung/i.test(b.txt.manufacturer), b.expect.samsungCandidate, `${b.id}: AirPlay vendor rule`);
    }
  }
  for (const r of fx.ssdp.responses) assertSubset(parseSsdp(r.raw), r.expect, `ssdp ${r.id}`);
}

function checkWol(fx) {
  for (const c of fx.cases) {
    if (c.error) {
      assert.equal(parseMac(c.mac), null, `${c.id}: rejected`);
    } else {
      assert.equal(buildMagicPacket(c.mac).toString('hex'), c.packetHex, `${c.id}: packet`);
      assert.equal(c.packetHex.length, fx.packet.lengthBytes * 2, `${c.id}: length`);
    }
  }
}

function checkPayloadExpectations(fx) {
  for (const c of fx.cases) {
    const text = payloadText(c);
    if (c.expectedBytes !== undefined) assert.equal(Buffer.byteLength(text, 'utf8'), c.expectedBytes, `${c.id}: generated size`);
    const got = referenceDecode(text, c.context);
    if (c.expect.result !== 'any') assert.deepEqual(got, c.expect, `${c.id}: reference decoder`);
  }
}

// Every payload goes through the mock unchanged (or is rejected as oversized by the transport).
async function deliverPayloads(fx) {
  const mock = await startMock({ profile: '2020', prompt: 'silent' });
  try {
    for (const c of fx.cases) {
      const conn = await connectWebSocket(`ws://127.0.0.1:${mock.ports.http}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D`, { autoPong: true });
      const q = track(conn);
      await sleep(5);
      await control(mock, { path: '/__mock/inject', body: { fuzzPayload: c.id } });
      const text = payloadText(c);
      if (c.expect.result === 'reject-oversized') {
        const { item } = await q.until(['protocolError']);
        assert.equal(item.code, 1009, `${c.id}: close code`);
      } else {
        const { item } = await q.until(['text', 'protocolError']);
        assert.equal(item.type, 'text', `${c.id}: delivered (got ${JSON.stringify(item).slice(0, 120)})`);
        assert.equal(item.text, text, `${c.id}: payload intact`);
      }
      conn.terminate();
    }
  } finally {
    await mock.stop();
  }
}

async function deliverFrames(fx) {
  const mock = await startMock({ profile: '2020', prompt: 'silent' });
  try {
    for (const c of fx.cases) {
      const conn = await connectWebSocket(`ws://127.0.0.1:${mock.ports.http}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D`, { autoPong: true });
      const q = track(conn);
      await sleep(5);
      mock.reset();
      await control(mock, { path: '/__mock/inject', body: { fuzzFrame: c.id } });
      const e = c.expect;
      const result = e.result === 'implementation-defined' ? e.mockClient : e.result;
      const label = `${c.id}`;
      if (result === 'deliver-text') {
        const { item } = await q.until(['text', 'protocolError', 'close']);
        assert.equal(item.type, 'text', `${label}: delivered`);
        if (e.text !== undefined) assert.equal(item.text, e.text, `${label}: text`);
        if (e.textBytes !== undefined) assert.equal(Buffer.byteLength(item.text, 'utf8'), e.textBytes, `${label}: size`);
        if (e.alsoPong) {
          await sleep(100);
          assert.deepEqual(mock.snapshot().pongs, [''], `${label}: pong for the interleaved ping`);
        }
      } else if (result === 'deliver-binary') {
        const { item } = await q.until(['binary', 'protocolError', 'close']);
        assert.equal(item.type, 'binary', `${label}: delivered`);
      } else if (result === 'pong') {
        await sleep(100);
        assert.deepEqual(mock.snapshot().pongs, [e.payloadHex], `${label}: pong payload`);
      } else if (result === 'close') {
        const { item } = await q.until(['closeFrame', 'protocolError']);
        assert.equal(item.type, 'closeFrame', `${label}: close handshake`);
        assert.equal(item.code, e.code, `${label}: close code`);
        if (e.reason !== undefined) assert.equal(item.reason, e.reason, `${label}: reason`);
      } else if (result === 'ignore') {
        await sleep(100);
        const delivered = q.items.filter((it) => it.type !== 'pong' && it.type !== 'ping');
        assert.equal(delivered.length, 0, `${label}: nothing delivered (got ${JSON.stringify(delivered).slice(0, 120)})`);
      } else if (result === 'fail') {
        const { item } = await q.until(['protocolError', 'close']);
        assert.equal(item.type, 'protocolError', `${label}: protocol error`);
        assert.equal(item.code, e.code, `${label}: close code`);
      } else if (result === 'incomplete') {
        await sleep(150);
        assert.equal(q.items.length, 0, `${label}: nothing delivered yet`);
        await control(mock, { path: '/__mock/disconnect', body: { mode: 'eof' } });
        const { item } = await q.until(['close']);
        assert.equal(item.code, 1006, `${label}: abnormal closure`);
      } else {
        throw new Error(`${label}: unknown expectation ${result}`);
      }
      conn.terminate();
    }
  } finally {
    await mock.stop();
  }
}

// ----- tests ---------------------------------------------------------------------------------

const tests = [];
const test = (name, fn, timeoutMs = 20000) => tests.push({ name, fn, timeoutMs });

test('fixtures: every file has a known kind and is listed in the README', () => {
  const readme = readFileSync(`${FIXTURE_DIR}README.md`, 'utf8');
  const kinds = new Set(['rest', 'ws-session', 'keys', 'discovery', 'wol', 'fuzz-payloads', 'fuzz-frames']);
  for (const [name, fx] of fixtures) {
    assert.equal(fx.fixture, name, `${name}: "fixture" matches the file name`);
    assert.equal(fx.schemaVersion, 1, `${name}: schemaVersion`);
    assert.ok(kinds.has(fx.kind), `${name}: kind ${fx.kind}`);
    assert.ok(['verified-multiple', 'verified-single', 'modelled', 'unverified'].includes(fx.status), `${name}: status ${fx.status}`);
    assert.ok(readme.includes(`\`${name}.json\``), `${name}.json is described in the README`);
  }
});

test('fixtures: every doc anchor and source label exists in docs/protocols/samsung.md', () => {
  const doc = readFileSync(new URL('../../../docs/protocols/samsung.md', import.meta.url), 'utf8');
  // GitHub heading slugs: lower case, punctuation dropped, spaces to hyphens.
  const anchors = new Set([...doc.matchAll(/^#{1,6} (.+)$/gm)]
    .map((m) => m[1].trim().toLowerCase().replace(/[^\p{L}\p{N}\s_-]/gu, '').replace(/\s/g, '-')));
  const labels = new Set([...doc.matchAll(/^\[([a-z0-9-]+)\]: https?:\/\//gm)].map((m) => m[1]));
  for (const [name, fx] of fixtures) {
    const [file, anchor] = fx.doc.split('#');
    assert.equal(file, 'docs/protocols/samsung.md', `${name}: doc file`);
    assert.ok(anchors.has(anchor), `${name}: anchor #${anchor} exists`);
    const used = new Set(fx.sources);
    for (const m of JSON.stringify(fx).matchAll(/\[([a-z0-9]+(?:-[a-z0-9]+)+)\]/g)) used.add(m[1]);
    for (const k of fx.keys ?? []) k.tizenUse.forEach((s) => used.add(s));
    for (const label of used) assert.ok(labels.has(label), `${name}: source label [${label}] is defined in the doc`);
  }
});

for (const [name, fx] of fixtures) {
  if (fx.kind === 'ws-session') test(`replay ${name}`, () => replayWs(fx));
  else if (fx.kind === 'rest') test(`replay ${name}`, () => replayRest(fx));
}
test('keys.json is consistent', () => checkKeys(fixture('keys')));
test('discovery.json parses as described', () => checkDiscovery(fixture('discovery')));
test('wol-magic-packet.json packets and MAC rules', () => checkWol(fixture('wol-magic-packet')));
test('fuzz-payloads.json: reference decoder agrees with every expectation', () => checkPayloadExpectations(fixture('fuzz-payloads')));
test('fuzz-payloads.json: every payload is delivered intact (or rejected as oversized)', () => deliverPayloads(fixture('fuzz-payloads')), 60000);
test('fuzz-frames.json: client reacts to every raw frame as expected', () => deliverFrames(fixture('fuzz-frames')), 60000);

test('TLS: the pin matches before the upgrade request is sent; a wrong pin sends nothing', async () => {
  const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }] });
  try {
    const url = `wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`;
    await assert.rejects(connectWebSocket(url, { pinSha256: '00'.repeat(32) }), (err) => err.code === 'PIN_MISMATCH' && err.fingerprint === MOCK_CERT_SHA256);
    await sleep(30);
    assert.equal(mock.snapshot().upgrades, 0, 'no upgrade request reached the TV');
    const conn = await connectWebSocket(url, { pinSha256: MOCK_CERT_SHA256 });
    assert.equal(conn.peerFingerprint, MOCK_CERT_SHA256);
    const q = track(conn);
    const { item } = await q.until(['text']);
    assert.equal(JSON.parse(item.text).event, 'ms.channel.connect');
    conn.terminate();
  } finally {
    await mock.stop();
  }
});

test('TLS: certificate looks like a TV certificate (CN SmartViewSDK, self-signed)', async () => {
  const mock = await startMock({ profile: '2020' });
  try {
    const res = await new Promise((resolve, reject) => {
      const req = https.request({ host: '127.0.0.1', port: mock.ports.https, path: '/api/v2/', rejectUnauthorized: false, agent: false }, (r) => {
        resolve(r.socket.getPeerCertificate(true));
        r.resume();
      });
      req.on('error', reject);
      req.end();
    });
    assert.equal(res.subject.CN, 'SmartViewSDK');
    assert.equal(res.issuer.CN, 'SmartViewSDK');
  } finally {
    await mock.stop();
  }
});

test('profile 2015: no TLS port; info over HTTP still works', async () => {
  const mock = await startMock({ profile: '2015' });
  try {
    await assert.rejects(request(mock.ports.https, { path: '/api/v2/', secure: true }));
    const res = await request(mock.ports.http, { path: '/api/v2/' });
    assert.equal(res.status, 200);
    assert.equal(JSON.parse(res.body).device.modelName, 'UE48JU6400');
  } finally {
    await mock.stop();
  }
});

test('info over HTTPS differs from HTTP only in "uri"', async () => {
  const mock = await startMock({ profile: '2020' });
  try {
    const a = JSON.parse((await request(mock.ports.http, { path: '/api/v2/' })).body);
    const b = JSON.parse((await request(mock.ports.https, { path: '/api/v2/', secure: true })).body);
    assert.match(a.uri, /^http:\/\/127\.0\.0\.1:\d+\/api\/v2\/$/);
    assert.match(b.uri, /^https:\/\/127\.0\.0\.1:\d+\/api\/v2\/$/);
    assert.deepEqual({ ...a, uri: '' }, { ...b, uri: '' });
  } finally {
    await mock.stop();
  }
});

test('Wake-on-LAN: off TV ignores TCP, wrong MAC does nothing, the fixture packet wakes it', async () => {
  const mock = await startMock({ profile: '2020', power: 'off', wolPort: 0, bootDelayMs: 50 });
  const udp = dgram.createSocket('udp4');
  try {
    await assert.rejects(request(mock.ports.http, { path: '/api/v2/', timeoutMs: 1000 }), 'off TV does not answer');
    const send = (buf) => new Promise((resolve, reject) => udp.send(buf, mock.ports.wol, '127.0.0.1', (err) => (err ? reject(err) : resolve())));
    await send(buildMagicPacket('02:00:00:65:43:21'));
    await sleep(150);
    assert.equal(mock.snapshot().power, 'off', 'wrong MAC keeps it off');
    const okCase = fixture('wol-magic-packet').cases.find((c) => c.id === 'colon-lowercase');
    await send(hexToBuffer(okCase.packetHex));
    await sleep(200);
    assert.equal(mock.snapshot().power, 'on');
    const info = JSON.parse((await request(mock.ports.http, { path: '/api/v2/' })).body);
    assert.equal(info.device.PowerState, 'on');
    assert.deepEqual(mock.snapshot().wol.map((w) => w.valid), [false, true]);
  } finally {
    udp.close();
    await mock.stop();
  }
});

test('standby window: info says "standby" after KEY_POWER, then the TV stops answering', async () => {
  const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], powerOffDelayMs: 20, standbyWindowMs: 800 });
  try {
    const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
    const q = track(conn);
    await q.until(['text']);
    conn.send(JSON.stringify({ method: 'ms.remote.control', params: { Cmd: 'Click', DataOfCmd: 'KEY_POWER', Option: 'false', TypeOfRemote: 'SendRemoteKey' } }));
    const { item } = await q.until(['close']);
    assert.equal(item.closeFrameReceived, false);
    const info = JSON.parse((await request(mock.ports.http, { path: '/api/v2/' })).body);
    assert.equal(info.device.PowerState, 'standby');
    await sleep(1000);
    assert.equal(mock.snapshot().power, 'off');
    await assert.rejects(request(mock.ports.http, { path: '/api/v2/', timeoutMs: 1000 }));
  } finally {
    await mock.stop();
  }
});

test('manual prompt: the control API answers the Allow prompt', async () => {
  const mock = await startMock({ profile: '2020', prompt: 'manual', tokens: ['11223344'] });
  try {
    const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D`, { pinSha256: MOCK_CERT_SHA256 });
    const q = track(conn);
    await sleep(50);
    assert.equal(mock.snapshot().pendingPrompts, 1);
    assert.deepEqual(await control(mock, { path: '/__mock/prompt', body: { decision: 'accept' } }), { resolved: true });
    const { item } = await q.until(['text']);
    const msg = JSON.parse(item.text);
    assert.equal(msg.event, 'ms.channel.connect');
    assert.equal(msg.data.token, '11223344');
    assert.deepEqual(await control(mock, { path: '/__mock/prompt', body: { decision: 'deny' } }), { resolved: false });
    conn.terminate();
  } finally {
    await mock.stop();
  }
});

test('two remotes: the first one sees clientConnect and clientDisconnect', async () => {
  const mock = await startMock({ profile: '2020', promptDelayMs: 10, paired: [{ name: 'Telemote', token: '48213750' }] });
  try {
    const a = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
    const qa = track(a);
    const connectA = JSON.parse((await qa.until(['text'])).item.text);
    assert.equal(connectA.data.clients.length, 1);
    const b = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=U21hcnQgVmlldw%3D%3D`, { pinSha256: MOCK_CERT_SHA256 });
    const qb = track(b);
    const connectB = JSON.parse((await qb.until(['text'])).item.text);
    assert.equal(connectB.data.clients.length, 2, 'the second remote sees both clients');
    const joined = JSON.parse((await qa.until(['text'])).item.text);
    assert.equal(joined.event, 'ms.channel.clientConnect');
    assert.equal(joined.data.deviceName, 'U21hcnQgVmlldw==');
    b.close(1000, '');
    const left = JSON.parse((await qa.until(['text'])).item.text);
    assert.equal(left.event, 'ms.channel.clientDisconnect');
    a.terminate();
  } finally {
    await mock.stop();
  }
});

test('token issuance stops after maxTokenIssues (the "about 50 requests" report)', async () => {
  const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], maxTokenIssues: 2 });
  try {
    const tokens = [];
    for (let i = 0; i < 3; i++) {
      const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D`, { pinSha256: MOCK_CERT_SHA256 });
      const q = track(conn);
      tokens.push(JSON.parse((await q.until(['text'])).item.text).data.token ?? null);
      conn.terminate();
    }
    assert.deepEqual(tokens, ['48213750', '48213750', null]);
  } finally {
    await mock.stop();
  }
});

test('connectDelayMs: a known token gets ms.channel.connect only after the delay, without a prompt', async () => {
  const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], connectDelayMs: 400 });
  try {
    const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
    const q = track(conn);
    await sleep(200);
    assert.equal(q.items.length, 0, 'nothing before the delay');
    const { item } = await q.until(['text']);
    assert.equal(JSON.parse(item.text).event, 'ms.channel.connect');
    assert.equal(mock.snapshot().promptsShown, 0, 'a known token never brings up the prompt');
    conn.terminate();
  } finally {
    await mock.stop();
  }
});

test('connectDelayMs: a client that leaves during the delay is never connected', async () => {
  const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], connectDelayMs: 150 });
  try {
    const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
    conn.terminate();
    await sleep(300);
    assert.equal(mock.clients.size, 0);
  } finally {
    await mock.stop();
  }
});

test('TV pings: every pingIntervalMs once connected, none at all with 0', async () => {
  for (const interval of [0, 60]) {
    const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], pingIntervalMs: interval });
    try {
      const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
      const q = track(conn);
      await q.until(['text']);
      await sleep(250);
      const pings = q.items.filter((i) => i.type === 'ping');
      if (interval === 0) assert.equal(pings.length, 0, 'a silent TV sends no pings');
      else assert.ok(pings.length >= 2, `pings every ${interval} ms (got ${pings.length})`);
      conn.terminate();
    } finally {
      await mock.stop();
    }
  }
});

// Raw client frames against the mock's server side.
async function rawSession(mock, requestText) {
  const socket = net.connect(mock.ports.http, '127.0.0.1');
  await once(socket, 'connect');
  socket.write(requestText);
  let head = Buffer.alloc(0);
  for (;;) {
    const [chunk] = await once(socket, 'data');
    head = Buffer.concat([head, chunk]);
    const end = head.indexOf('\r\n\r\n');
    if (end !== -1) return { socket, status: head.subarray(0, end).toString('latin1').split('\r\n')[0], rest: head.subarray(end + 4) };
  }
}
const upgradeRequest = (extra = '', key = randomBytes(16).toString('base64'), version = '13') =>
  `GET ${CHANNEL_PATH}?name=VGVsZW1vdGU%3D HTTP/1.1\r\nHost: 127.0.0.1\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n${key ? `Sec-WebSocket-Key: ${key}\r\n` : ''}Sec-WebSocket-Version: ${version}\r\n${extra}\r\n`;

test('mock server: rejects bad upgrades (400 / 426 / 404)', async () => {
  const mock = await startMock({ profile: '2016', prompt: 'silent' });
  try {
    const noKey = await rawSession(mock, upgradeRequest('', ''));
    assert.match(noKey.status, /^HTTP\/1\.1 400/);
    noKey.socket.destroy();
    const v8 = await rawSession(mock, upgradeRequest('', undefined, '8'));
    assert.match(v8.status, /^HTTP\/1\.1 426/);
    v8.socket.destroy();
    const wrongPath = await rawSession(mock, upgradeRequest().replace(CHANNEL_PATH, '/api/v2/channels/other'));
    assert.match(wrongPath.status, /^HTTP\/1\.1 404/);
    wrongPath.socket.destroy();
  } finally {
    await mock.stop();
  }
});

test('mock server: fails malformed client frames with the right close code', async () => {
  const mock = await startMock({ profile: '2016', prompt: 'silent' });
  const cases = [
    { name: 'unmasked text', bytes: encodeFrame({ opcode: OP.TEXT, payload: Buffer.from('{}') }), code: 1002 },
    { name: 'invalid UTF-8', bytes: encodeFrame({ opcode: OP.TEXT, payload: Buffer.from([0xc3, 0x28]), mask: true }), code: 1007 },
    { name: 'oversized header', bytes: Buffer.from('81ff00000000001000010a0b0c0d', 'hex'), code: 1009 },
    { name: 'reserved opcode', bytes: encodeFrame({ opcode: 0x3, mask: true }), code: 1002 },
    { name: 'fragmented ping', bytes: encodeFrame({ opcode: OP.PING, fin: false, mask: true }), code: 1002 },
    { name: 'RSV1', bytes: encodeFrame({ opcode: OP.TEXT, payload: Buffer.from('x'), rsv: 4, mask: true }), code: 1002 },
  ];
  try {
    for (const c of cases) {
      const { socket, status, rest } = await rawSession(mock, upgradeRequest());
      assert.match(status, /^HTTP\/1\.1 101/);
      const conn = new WebSocketConnection(socket, { role: 'client', head: rest });
      const q = track(conn);
      await sleep(5);
      socket.write(c.bytes);
      const { item } = await q.until(['closeFrame']);
      assert.equal(item.code, c.code, c.name);
      conn.terminate();
    }
    await sleep(30);
    assert.deepEqual(mock.snapshot().protocolErrors.map((e) => e.code), cases.map((c) => c.code));
  } finally {
    await mock.stop();
  }
});

test('mock server: answers client pings only with --answer-client-pings', async () => {
  for (const answer of [false, true]) {
    const mock = await startMock({ profile: '2020', paired: [{ name: 'Telemote', token: '48213750' }], answerClientPings: answer });
    try {
      const conn = await connectWebSocket(`wss://127.0.0.1:${mock.ports.https}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D&token=48213750`, { pinSha256: MOCK_CERT_SHA256 });
      const q = track(conn);
      await q.until(['text']);
      conn.ping(Buffer.from('ab', 'hex'));
      await sleep(100);
      const pongs = q.items.filter((i) => i.type === 'pong');
      assert.equal(pongs.length, answer ? 1 : 0, `answerClientPings=${answer}`);
      conn.terminate();
    } finally {
      await mock.stop();
    }
  }
});

// ----- command line --------------------------------------------------------------------------

const SERVER = fileURLToPath(new URL('./server.mjs', import.meta.url));

function runServer(argv, { until, timeoutMs = 5000 } = {}) {
  const child = spawn(process.execPath, [SERVER, ...argv], { stdio: ['ignore', 'pipe', 'pipe'] });
  let out = '';
  let err = '';
  child.stdout.on('data', (c) => { out += c; });
  child.stderr.on('data', (c) => { err += c; });
  const exited = new Promise((resolve) => child.on('exit', (code) => resolve(code)));
  const ready = until
    ? new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error(`server did not start: ${out}${err}`)), timeoutMs);
      const check = () => {
        if (until.test(out)) {
          clearTimeout(timer);
          resolve();
        }
      };
      child.stdout.on('data', check);
      exited.then((code) => reject(new Error(`server exited with ${code}: ${out}${err}`)));
    })
    : null;
  return { child, exited, ready, output: () => out + err };
}

test('gen-fixtures.mjs --check: the fixtures are exactly what the generator produces', async () => {
  const child = spawn(process.execPath, [fileURLToPath(new URL('./gen-fixtures.mjs', import.meta.url)), '--check'], { stdio: ['ignore', 'pipe', 'pipe'] });
  let out = '';
  child.stdout.on('data', (c) => { out += c; });
  child.stderr.on('data', (c) => { out += c; });
  const [code] = await once(child, 'exit');
  assert.equal(code, 0, out);
});

test('server.mjs: --help, bad options, and a deterministic run with the fixture values', async () => {
  const help = runServer(['--help']);
  assert.equal(await help.exited, 0);
  assert.match(help.output(), /--prompt <mode>/);
  const bad = runServer(['--prompt-delay', 'soon']);
  assert.equal(await bad.exited, 2);
  const unknown = runServer(['--no-such-option']);
  assert.equal(await unknown.exited, 2);

  const run = runServer(['--http-port', '0', '--https-port', '0', '--no-wol', '--deterministic', '--prompt-delay', '20',
    '--ping-interval', '0', '--profile', '2020'], { until: /control API/ });
  try {
    await run.ready;
    const httpPort = Number(/ws:\/\/\s+http:\/\/127\.0\.0\.1:(\d+)\//.exec(run.output())[1]);
    const httpsPort = Number(/wss:\/\/\)\s+https:\/\/127\.0\.0\.1:(\d+)\//.exec(run.output())[1]);
    const info = JSON.parse((await request(httpPort, { path: '/api/v2/' })).body);
    assert.equal(info.device.modelName, 'QE55Q80TATXXU');
    const conn = await connectWebSocket(`wss://127.0.0.1:${httpsPort}${CHANNEL_PATH}?name=VGVsZW1vdGU%3D`, { pinSha256: MOCK_CERT_SHA256 });
    const q = track(conn);
    const connect = JSON.parse((await q.until(['text'])).item.text);
    assertSubset(connect, fixture('ws-connect-token-new').frames[1].json);
    conn.terminate();
    await sleep(50);
    assert.match(run.output(), /token=<redacted>|token issued/);
    assert.doesNotMatch(run.output(), /48213750/, 'tokens never appear in the log');
  } finally {
    run.child.kill();
    await run.exited;
  }
});

// ----- runner --------------------------------------------------------------------------------

async function main() {
  const selected = tests.filter((t) => !args.filter || t.name.includes(args.filter));
  let failed = 0;
  const started = Date.now();
  for (const t of selected) {
    const t0 = Date.now();
    let timer;
    try {
      await Promise.race([
        Promise.resolve().then(t.fn),
        new Promise((_, reject) => {
          timer = setTimeout(() => reject(new Error(`timed out after ${t.timeoutMs} ms`)), t.timeoutMs);
        }),
      ]);
      console.log(`ok     ${t.name} (${Date.now() - t0} ms)`);
    } catch (err) {
      failed += 1;
      console.log(`FAIL   ${t.name}\n       ${String(err && err.stack ? err.stack : err).split('\n').slice(0, 6).join('\n       ')}`);
    } finally {
      clearTimeout(timer);
    }
  }
  console.log(`\n${selected.length - failed} passed, ${failed} failed (${selected.length} tests, ${((Date.now() - started) / 1000).toFixed(1)} s)`);
  process.exitCode = failed === 0 ? 0 : 1;
}

await main();
